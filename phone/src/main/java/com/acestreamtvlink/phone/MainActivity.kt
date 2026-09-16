package com.acestreamtvlink.phone

import android.app.*
import android.content.*
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Bundle
import android.text.InputType
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.*
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var input: EditText
    private lateinit var tvAddress: EditText
    private lateinit var engineHost: EditText
    private lateinit var enginePort: EditText
    private lateinit var language: EditText
    private lateinit var player: Spinner
    private lateinit var output: Spinner
    private lateinit var discovered: Spinner
    private lateinit var status: TextView
    private lateinit var hlc: CheckBox
    private lateinit var audio: CheckBox
    private lateinit var mp3: CheckBox
    private lateinit var ac3: CheckBox
    private val services = mutableListOf<Device>()
    private lateinit var servicesAdapter: ArrayAdapter<String>
    private var nsd: NsdManager? = null
    private var discovery: NsdManager.DiscoveryListener? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        receiveIntent(intent)
        discoverTv()
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); receiveIntent(intent) }
    override fun onPause() { if (::player.isInitialized) save(); super.onPause() }
    override fun onDestroy() { discovery?.let { try { nsd?.stopServiceDiscovery(it) } catch (_: Exception) {} }; executor.shutdownNow(); super.onDestroy() }

    private fun buildUi() {
        val scroll = ScrollView(this).apply { setBackgroundColor(Color.rgb(11, 18, 32)) }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(24), dp(20), dp(32)) }
        scroll.addView(box); setContentView(scroll)
        box.addView(title("TV Stream Link"))
        box.addView(note("Send any stream link or AceStream Content ID to your TV."))

        input = field("AceStream link, Content ID, or HTTP URL", "")
        input.minLines = 3; input.gravity = Gravity.TOP; box.addView(input)
        box.addView(primaryButton("Play on TV") { send() })
        box.addView(space())
        val receiver = card()
        receiver.addView(title("TV receiver"))
        discovered = Spinner(this); servicesAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, mutableListOf("Searching for TVs…")); discovered.adapter = servicesAdapter
        discovered.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener { override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {} ; override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) { if (position > 0 && position - 1 < services.size) tvAddress.setText(services[position - 1].address) } }
        receiver.addView(labeled("Discovered TVs", discovered))
        receiver.addView(button("Refresh discovery") { discoverTv() })
        tvAddress = field("TV receiver IP or host", prefs.getString("tv", "") ?: ""); receiver.addView(tvAddress)
        player = spinner(arrayOf("Vimu Player", "VLC", "Just Player", "Automatic"), prefs.getInt("player", 3)); receiver.addView(labeled("TV player", player))
        player.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                // Share targets run without MainActivity; persist the choice now.
                prefs.edit().putInt("player", position).apply()
            }
        }
        box.addView(receiver)

        val settings = card().apply { visibility = View.GONE }
        settings.addView(title("AceStream engine"))
        settings.addView(note("The engine must be reachable by the TV on your local network."))
        engineHost = field("Engine IP or hostname", prefs.getString("engineHost", "192.168.0.104") ?: "192.168.0.104"); settings.addView(engineHost)
        enginePort = field("Port", prefs.getString("enginePort", "6878") ?: "6878"); enginePort.inputType = InputType.TYPE_CLASS_NUMBER; settings.addView(enginePort)
        output = spinner(arrayOf("HLS (.m3u8) — recommended", "HTTP stream (getstream)"), prefs.getInt("output", 0)); settings.addView(labeled("Stream format", output))
        hlc = check("HLC", prefs.getBoolean("hlc", true)); audio = check("Transcode audio to AAC", prefs.getBoolean("audio", false)); mp3 = check("Do not transcode MP3", prefs.getBoolean("mp3", false)); ac3 = check("Transcode AC3 only", prefs.getBoolean("ac3", false))
        settings.addView(hlc); settings.addView(audio); settings.addView(mp3); settings.addView(ac3)
        language = field("Preferred audio language (3 letters)", prefs.getString("language", "ukr") ?: "ukr"); settings.addView(language)
        val expander = button("AceStream settings") { settings.visibility = if (settings.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        box.addView(expander); box.addView(settings)
        status = note("Searching for TV receivers…"); status.setPadding(0, dp(16), 0, 0); box.addView(status)
    }

    private fun receiveIntent(intent: Intent?) {
        val value = when (intent?.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> intent.dataString
            else -> null
        }?.trim()
        if (!value.isNullOrEmpty() && ::input.isInitialized) input.setText(value)
    }

    private fun send() {
        val source = input.text.toString().trim()
        if (source.isEmpty()) return show("Enter a link or Content ID.")
        save()
        val target = StreamLink.receiver(tvAddress.text.toString()) ?: return show("Enter the TV receiver IP or host.")
        val url = StreamLink.build(source, prefs) ?: return show("Could not recognise the AceStream Content ID or URL.")
        show("Sending…")
        val playerValue = StreamLink.player(prefs)
        executor.execute {
            try {
                val connection = (URL("http://$target/play").openConnection() as HttpURLConnection).apply { requestMethod = "POST"; connectTimeout = 5000; readTimeout = 8000; doOutput = true; setRequestProperty("Content-Type", "application/json") }
                val payload = JSONObject().put("url", url).put("player", playerValue).put("title", if (source.startsWith("http")) "Shared stream" else "TV Stream Link")
                OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
                val code = connection.responseCode
                connection.disconnect()
                runOnUiThread { show(if (code in 200..299) "Sent — TV is starting the player." else "TV returned HTTP $code") }
            } catch (e: Exception) { runOnUiThread { show("Could not connect to TV: ${e.message}") } }
        }
    }

    private fun streamUrl(source: String): String? {
        if (source.startsWith("http://", true) || source.startsWith("https://", true)) return source
        val id = extractContentId(source) ?: return null
        val host = engineHost.text.toString().trim().removePrefix("http://").removePrefix("https://").trimEnd('/')
        val port = enginePort.text.toString().toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        if (host.isEmpty()) return null
        val path = if (output.selectedItemPosition == 0) "/ace/manifest.m3u8" else "/ace/getstream"
        return Uri.Builder().scheme("http").encodedAuthority("$host:$port").path(path).appendQueryParameter("id", id)
            .apply { if (hlc.isChecked) appendQueryParameter("hlc", "1"); appendQueryParameter("transcode_audio", if (audio.isChecked) "1" else "0"); appendQueryParameter("transcode_mp3", if (mp3.isChecked) "1" else "0"); appendQueryParameter("transcode_ac3", if (ac3.isChecked) "1" else "0"); language.text.toString().trim().takeIf { it.length == 3 }?.let { appendQueryParameter("preferred_audio_language", it.lowercase()) } }.build().toString()
    }

    private fun extractContentId(source: String): String? {
        val plain = source.trim()
        val candidate = if (plain.startsWith("acestream:", true)) Uri.parse(plain).schemeSpecificPart.removePrefix("//").substringBefore('?').substringBefore('/') else plain
        return candidate.takeIf { it.matches(Regex("[A-Za-z0-9]{20,128}")) }
    }

    private fun normalizeTvAddress(value: String): String? {
        var address = value.trim().removePrefix("http://").removePrefix("https://").trimEnd('/')
        if (address.isBlank() || address.contains('/') || address.contains('?')) return null
        if (address.contains(':')) {
            val port = address.substringAfterLast(':').toIntOrNull() ?: return null
            if (port !in 1..65535) return null
        } else address += ":8765"
        return address
    }

    private fun discoverTv() {
        discovery?.let { try { nsd?.stopServiceDiscovery(it) } catch (_: Exception) {} }
        services.clear(); refreshServices()
        nsd = getSystemService(NSD_SERVICE) as NsdManager
        discovery = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) { runOnUiThread { show("Searching for TV receivers…") } }
            override fun onServiceFound(info: NsdServiceInfo) { if (info.serviceType != "_acestream-tv-link._tcp.") return; nsd?.resolveService(info, resolver()) }
            override fun onServiceLost(info: NsdServiceInfo) { services.removeAll { it.name == info.serviceName }; refreshServices() }
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, code: Int) { runOnUiThread { show("mDNS is unavailable — enter the TV IP manually.") } }
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
        }
        try { nsd?.discoverServices("_acestream-tv-link._tcp.", NsdManager.PROTOCOL_DNS_SD, discovery) } catch (_: Exception) { show("Enter the TV IP manually.") }
    }

    private fun resolver() = object : NsdManager.ResolveListener {
        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        override fun onServiceResolved(info: NsdServiceInfo) {
            val address = "${info.host.hostAddress}:${info.port}"
            if (services.none { it.address == address }) { services.add(Device(info.serviceName, address)); refreshServices(); runOnUiThread { show("TV found: ${info.serviceName}") } }
        }
    }

    private fun refreshServices() = runOnUiThread { servicesAdapter.clear(); servicesAdapter.add("Discovered TVs (${services.size})"); services.forEach { servicesAdapter.add("${it.name} — ${it.address}") }; servicesAdapter.notifyDataSetChanged() }
    private fun save() = prefs.edit().putString("tv", tvAddress.text.toString().trim()).putInt("player", player.selectedItemPosition).putString("engineHost", engineHost.text.toString().trim()).putString("enginePort", enginePort.text.toString().trim()).putInt("output", output.selectedItemPosition).putBoolean("hlc", hlc.isChecked).putBoolean("audio", audio.isChecked).putBoolean("mp3", mp3.isChecked).putBoolean("ac3", ac3.isChecked).putString("language", language.text.toString().trim()).apply()
    private fun field(hint: String, value: String) = EditText(this).apply {
        this.hint = hint; setText(value); setTextColor(Color.WHITE); setHintTextColor(0xFF94A3B8.toInt())
        background = rounded(0xFF1E293B.toInt(), 10)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
    }
    private fun button(text: String, click: () -> Unit) = Button(this).apply {
        this.text = text; setTextColor(Color.WHITE); setOnClickListener { click() }
        background = rounded(0xFF334155.toInt(), 10)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
    }
    private fun primaryButton(text: String, click: () -> Unit) = button(text, click).apply { background = rounded(0xFF0D9488.toInt(), 12) }
    private fun title(text: String) = TextView(this).apply { this.text = text; textSize = 22f; setTextColor(Color.WHITE); setPadding(0, dp(8), 0, dp(6)) }
    private fun note(text: String) = TextView(this).apply { this.text = text; textSize = 14f; setTextColor(0xFFCBD5E1.toInt()) }
    private fun check(text: String, checked: Boolean) = CheckBox(this).apply { this.text = text; isChecked = checked; setTextColor(Color.WHITE) }
    private fun spinner(items: Array<String>, selected: Int) = Spinner(this).apply { adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, items); setSelection(selected.coerceIn(0, items.lastIndex)) }
    private fun labeled(text: String, view: View) = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(note(text)); addView(view) }
    private fun space() = Space(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(8)) }
    private fun show(text: String) { if (::status.isInitialized) status.text = text }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(16)); background = rounded(0xFF162033.toInt(), 16)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) }
    }
    private data class Device(val name: String, val address: String)
}
