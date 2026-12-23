package com.acestreamtvlink.tv

import android.app.*
import android.content.*
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.*
import android.provider.Settings
import android.util.Log
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.OutputStream
import com.acestreamtvlink.core.HttpRequest
import com.acestreamtvlink.core.LanRequestPolicy
import com.acestreamtvlink.core.Links
import com.acestreamtvlink.core.Protocol
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Hidden LAN receiver. Public API: GET /health, POST /play, POST /open. */
class ReceiverService : Service() {
    private val port = Protocol.PORT
    private val executor = ThreadPoolExecutor(4, 4, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue<Runnable>(16))
    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var server: ServerSocket? = null
    @Volatile private var stopping = false
    private var nsd: NsdManager? = null
    private var registration: NsdManager.RegistrationListener? = null
    private var serverThread: Thread? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(1, notification())
        startServer()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY
    override fun onBind(intent: Intent?) = null

    private fun startServer() {
        serverThread = Thread {
            try {
                val listener = bindServer() ?: return@Thread
                if (stopping) { listener.close(); return@Thread }
                main.post { if (!stopping) advertise() }
                while (!stopping) {
                    val socket = listener.accept()
                    socket.soTimeout = 5000
                    clients.add(socket)
                    try {
                        executor.execute { try { handle(socket) } finally { clients.remove(socket) } }
                    } catch (_: RejectedExecutionException) {
                        clients.remove(socket)
                        socket.close()
                    }
                }
            } catch (e: Exception) {
                if (!stopping) { Log.e("TVLinkReceiver", "LAN receiver stopped", e); stopSelf() }
            }
        }.apply { name = "tv-link-listener"; start() }
    }

    private fun bindServer(): ServerSocket? {
        repeat(3) { attempt ->
            if (stopping) return null
            val listener = ServerSocket()
            server = listener
            try {
                listener.reuseAddress = true
                listener.bind(InetSocketAddress(port))
                return listener
            } catch (error: java.io.IOException) {
                try { listener.close() } catch (_: Exception) {}
                if (stopping) return null
                if (attempt == 2) throw error
                try { Thread.sleep(250L * (attempt + 1)) }
                catch (_: InterruptedException) { Thread.currentThread().interrupt(); return null }
            }
        }
        return null
    }

    private fun handle(socket: Socket) = socket.use { client ->
        try {
            val request = HttpRequest.read(BufferedInputStream(client.getInputStream()))
            if (!LanRequestPolicy.allowed(request, setOf(client.localAddress.hostAddress.orEmpty()), port))
                return respond(client, 403, "{\"error\":\"Host or Origin is not allowed\"}")
            if (request.method == "POST" && !LanRequestPolicy.jsonBody(request))
                return respond(client, 415, "{\"error\":\"Content-Type must be application/json\"}")
            when {
                request.method == "GET" && request.path == Protocol.HEALTH -> respond(client, 200, "{\"ok\":true,\"name\":\"${jsonEscape(Build.MODEL)}\"}")
                request.method == "POST" && (request.path == Protocol.OPEN || request.path == Protocol.PLAY) -> {
                    val body = JSONObject(String(request.body, Charsets.UTF_8))
                    val url = body.optString("url").trim()
                    val title = body.optString("title").trim().take(300)
                    val direct = request.path == Protocol.PLAY || Links.isDirectMedia(url)
                    val referer = body.optString("referer").trim()
                    if (!Links.isHttpUrl(url)) return respond(client, 422, "{\"error\":\"Only valid HTTP(S) URLs are supported\"}")
                    if (referer.isNotEmpty() && !Links.isHttpUrl(referer)) return respond(client, 422, "{\"error\":\"Referer must be a valid HTTP(S) URL\"}")
                    val allowed = canOpenWindow()
                    main.post { if (!stopping) openBrowser(url, referer, title, direct) }
                    if (allowed) respond(client, 202, "{\"accepted\":true}")
                    else respond(client, Protocol.NOT_ALLOWED, "{\"error\":\"Allow the TV app to display over other apps\"}")
                }
                else -> respond(client, 404, "{\"error\":\"Not found\"}")
            }
        } catch (e: Exception) { respond(client, 400, "{\"error\":\"${jsonEscape(e.message ?: "Invalid request")}\"}") }
    }

    /** Android 10 and later silently ignore windows opened from the background without the permission. */
    private fun canOpenWindow(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || Settings.canDrawOverlays(this)) return true
        // While our own browser is on the screen it can still receive the next link.
        return (getSystemService(ACTIVITY_SERVICE) as ActivityManager).runningAppProcesses.orEmpty().any {
            it.processName == "$packageName:browser" && it.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
        }
    }

    private fun openBrowser(url: String, referer: String, title: String, direct: Boolean) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .setClassName(packageName, BROWSER_CLASS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("title", title)
            .putExtra("direct", direct)
        if (referer.isNotEmpty()) intent.putExtra("referer", referer)
        try { startActivity(intent) } catch (_: ActivityNotFoundException) {}
    }

    private fun respond(socket: Socket, code: Int, body: String) {
        try {
            val status = when (code) { 200 -> "OK"; 202 -> "Accepted"; 400 -> "Bad Request"; 403 -> "Forbidden"; 415 -> "Unsupported Media Type"; 404 -> "Not Found"; 409 -> "Conflict"; 422 -> "Unprocessable Entity"; else -> "Error" }
            val bytes = body.toByteArray(Charsets.UTF_8)
            val output: OutputStream = socket.getOutputStream()
            output.write("HTTP/1.1 $code $status\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
            output.write(bytes); output.flush()
        } catch (_: Exception) { }
    }

    private fun advertise() {
        val info = NsdServiceInfo().apply { serviceName = "TV Link ${Build.MODEL}"; serviceType = Protocol.SERVICE_TYPE; port = this@ReceiverService.port }
        nsd = getSystemService(NSD_SERVICE) as NsdManager
        registration = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        }
        try { nsd?.registerService(info, NsdManager.PROTOCOL_DNS_SD, registration) } catch (_: Exception) { }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(NotificationChannel("receiver", getString(R.string.channel_name), NotificationManager.IMPORTANCE_MIN))
    }
    private fun notification(): Notification = Notification.Builder(this, "receiver").setContentTitle(getString(R.string.app_name)).setContentText(getString(R.string.notification_text)).setSmallIcon(android.R.drawable.stat_sys_download_done).build()
    override fun onDestroy() {
        stopping = true
        main.removeCallbacksAndMessages(null)
        try { server?.close() } catch (_: Exception) { }
        serverThread?.interrupt()
        clients.forEach { try { it.close() } catch (_: Exception) { } }
        try { registration?.let { nsd?.unregisterService(it) } } catch (_: Exception) { }
        executor.shutdownNow()
        super.onDestroy()
    }
    private fun jsonEscape(value: String) = JSONObject.quote(value).let { it.substring(1, it.length - 1) }
    companion object {
        private const val BROWSER_CLASS = "com.acestreamtvlink.browser.BrowserActivity"
    }
}
