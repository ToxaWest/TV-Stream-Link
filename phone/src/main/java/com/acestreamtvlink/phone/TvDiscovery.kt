package com.acestreamtvlink.phone

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ext.SdkExtensions
import com.acestreamtvlink.core.Links
import com.acestreamtvlink.core.Protocol
import java.util.ArrayDeque

internal data class TvDevice(val name: String, val address: String)

/** One main-thread discovery session, shared by the picker and worker-thread Share lookup. */
internal class TvDiscovery(
    context: Context,
    private val foreground: Boolean = false,
    private val onChanged: (List<TvDevice>) -> Unit,
    private val onError: () -> Unit = {}
) : AutoCloseable {
    private val context = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val nsd = this.context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val devices = linkedMapOf<String, TvDevice>()
    private val seen = mutableSetOf<String>()
    private val retried = mutableSetOf<String>()
    private val pending = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var listener: NsdManager.DiscoveryListener? = null
    private var multicast: WifiManager.MulticastLock? = null
    @Volatile private var closed = false

    fun start() = onMain {
        if (closed || listener != null) return@onMain
        // Modern foreground NSD manages multicast itself. Worker lookups and
        // older Android versions hold a lock only for the lifetime of this scan.
        val automatic = foreground && Build.VERSION.SDK_INT >= 33 &&
            SdkExtensions.getExtensionVersion(Build.VERSION_CODES.TIRAMISU) >= 7
        if (!automatic) try {
            multicast = (context.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
                ?.createMulticastLock("tv-link-discovery")?.apply { setReferenceCounted(false); acquire() }
        } catch (_: SecurityException) { multicast = null }
        val registration = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onServiceFound(info: NsdServiceInfo) = onMain {
                if (!closed && info.serviceType.trimEnd('.').equals(Protocol.SERVICE_TYPE.trimEnd('.'), true) && seen.add(info.serviceName)) {
                    pending.add(info); resolveNext()
                }
            }
            override fun onServiceLost(info: NsdServiceInfo) = onMain {
                if (!closed) {
                    seen.remove(info.serviceName); devices.remove(info.serviceName)
                    pending.removeAll { it.serviceName == info.serviceName }
                    onChanged(devices.values.toList())
                }
            }
            override fun onDiscoveryStopped(type: String) = onMain { close() }
            override fun onStartDiscoveryFailed(type: String, code: Int) = onMain { if (!closed) { close(); onError() } }
            override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
        }
        listener = registration
        try { nsd.discoverServices(Protocol.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, registration) }
        catch (_: Exception) { close(); onError() }
    }

    private fun resolveNext() {
        if (closed || resolving || pending.isEmpty()) return
        val info = pending.removeFirst()
        if (info.serviceName !in seen) { resolveNext(); return }
        resolving = true
        fun failed() {
            if (closed) return
            resolving = false
            // An older session may still have a non-cancellable resolve in flight.
            if (info.serviceName in seen && retried.add(info.serviceName)) {
                pending.add(info); handler.postDelayed({ resolveNext() }, 250)
            } else resolveNext()
        }
        try {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(service: NsdServiceInfo, code: Int) = onMain { failed() }
                override fun onServiceResolved(service: NsdServiceInfo) = onMain {
                    if (closed) return@onMain
                    resolving = false
                    if (service.serviceName in seen) service.host?.hostAddress?.let { host ->
                        Links.formatAddress(host, service.port)?.let { address ->
                            devices[service.serviceName] = TvDevice(service.serviceName, address)
                            onChanged(devices.values.toList())
                        }
                    }
                    resolveNext()
                }
            })
        } catch (_: Exception) { failed() }
    }

    override fun close() {
        closed = true
        onMain {
            listener?.let { try { nsd.stopServiceDiscovery(it) } catch (_: Exception) {} }
            listener = null
            handler.removeCallbacksAndMessages(null); pending.clear()
            multicast?.let { if (it.isHeld) it.release() }
            multicast = null
        }
    }
    private fun onMain(block: () -> Unit) { if (Looper.myLooper() == Looper.getMainLooper()) block() else handler.post { block() } }
}
