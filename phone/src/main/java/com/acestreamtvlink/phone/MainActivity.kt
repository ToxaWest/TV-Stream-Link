package com.acestreamtvlink.phone

import android.app.Activity
import android.app.Dialog
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import com.acestreamtvlink.core.Links
import com.acestreamtvlink.core.Protocol
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.view.animation.DecelerateInterpolator
import android.widget.*
import androidx.core.view.doOnPreDraw
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var input: EditText
    private lateinit var source: EditText
    private lateinit var status: TextView
    private lateinit var sendButton: Button
    private var sourceExpanded = false
    private var restoringFields = false
    private var sending = false
    private var sheetDialog: Dialog? = null
    private var deviceRows: LinearLayout? = null
    private val devices = linkedMapOf<String, TvDevice>()
    private var discovery: TvDiscovery? = null
    private var generation = 0
    private var searching = false
    private val autoSelect = Runnable {
        if (prefs.getString("tv", "").isNullOrBlank()) devices.values.singleOrNull()?.let { selectTv(it) }
    }
    private val searchSettled = Runnable { searching = false; renderTv(); renderDevices() }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.activity_main)
        input = findViewById(R.id.link_input)
        source = findViewById(R.id.source_input)
        status = findViewById(R.id.status)
        sendButton = findViewById(R.id.send)
        sourceExpanded = state?.getBoolean("sourceExpanded") ?: false
        findViewById<View>(R.id.settings).setOnClickListener { showSettings() }
        findViewById<View>(R.id.device_button).setOnClickListener { showDevices() }
        findViewById<View>(R.id.source_toggle).setOnClickListener {
            sourceExpanded = !sourceExpanded; renderSource()
            if (sourceExpanded) source.requestFocus()
        }
        findViewById<View>(R.id.clear_link).setOnClickListener { input.text.clear(); input.requestFocus() }
        findViewById<View>(R.id.paste_link).setOnClickListener {
            val clip = (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
            if (clip != null && clip.itemCount > 0) setSource(clip.getItemAt(0).coerceToText(this).toString())
        }
        input.addTextChangedListener(object : TextWatcher {
            private var previousValue = ""
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                previousValue = s.toString().trim()
            }
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val value = s.toString().trim()
                if (!restoringFields && value != previousValue) {
                    source.text.clear()
                    source.error = null
                    sourceExpanded = false
                    renderSource()
                }
                findViewById<View>(R.id.clear_link).visibility = if (value.isEmpty()) View.GONE else View.VISIBLE
                status.visibility = View.GONE; renderSend()
            }
        })
        sendButton.setOnClickListener { send() }
        renderSource(); renderSend(); receiveIntent(intent)
    }

    override fun onStart() { super.onStart(); discoverTv() }
    override fun onResume() { super.onResume(); renderSource(); renderTv() }
    override fun onStop() { stopDiscovery(); super.onStop() }
    override fun onDestroy() { sheetDialog?.dismiss(); executor.shutdownNow(); super.onDestroy() }
    override fun onSaveInstanceState(state: Bundle) { state.putBoolean("sourceExpanded", sourceExpanded); super.onSaveInstanceState(state) }
    override fun onRestoreInstanceState(state: Bundle) {
        restoringFields = true
        try { super.onRestoreInstanceState(state) }
        finally { restoringFields = false }
        sourceExpanded = state.getBoolean("sourceExpanded")
        renderSource()
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); receiveIntent(intent) }

    private fun receiveIntent(intent: Intent) {
        val raw = if (intent.action == Intent.ACTION_SEND) intent.getStringExtra(Intent.EXTRA_TEXT) else intent.dataString
        if (!raw.isNullOrBlank()) setSource(raw)
    }
    private fun setSource(raw: String) {
        val value = Regex("(?:https?://|acestream://)\\S+", RegexOption.IGNORE_CASE).find(raw)?.value
            ?.trimEnd('.', ',', ';', ')', ']', '}') ?: raw.trim()
        input.setText(value); input.setSelection(input.length())
    }
    private fun renderSource() {
        source.visibility = if (sourceExpanded) View.VISIBLE else View.GONE
    }
    private fun renderSend() {
        sendButton.isEnabled = !sending && input.text.isNotBlank()
        sendButton.alpha = if (sendButton.isEnabled || sending) 1f else .45f
        sendButton.text = if (sending) getString(R.string.sending) else getString(R.string.send_tv)
    }
    private fun tvName(): String = prefs.getString("tvService", "").orEmpty().removePrefix("TV Link ").ifBlank {
        prefs.getString("tv", "").orEmpty().ifBlank { getString(if (searching) R.string.searching else R.string.choose_tv) }
    }
    private fun renderTv() {
        findViewById<TextView>(R.id.device_name).text = tvName()
        val address = StreamLink.receiver(prefs.getString("tv", "").orEmpty())
        findViewById<View>(R.id.device_status).isActivated = devices.values.any { it.address == address }
    }
    private fun showStatus(message: String, error: Boolean = false) {
        status.text = message
        status.setTextColor(getColor(if (error) R.color.error else R.color.text_secondary))
        status.visibility = View.VISIBLE
    }
    private fun isPageUrl(value: String) = Links.isHttpUrl(value)
    private fun send() {
        if (sending) return
        val value = input.text.toString().trim()
        val url = StreamLink.build(value, prefs) ?: run { input.error = getString(R.string.error_link_engine); return }
        val referer = if (sourceExpanded) source.text.toString().trim() else ""
        if (referer.isNotEmpty() && !isPageUrl(referer)) { source.error = getString(R.string.error_http_url); return }
        val body = JSONObject().put("url", url)
        if (referer.isNotEmpty()) body.put("referer", referer)
        sending = true; status.visibility = View.GONE; renderSend()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
        executor.execute {
            var connection: HttpURLConnection? = null
            try {
                val address = TvReceiver.address(applicationContext, prefs)
                if (address == null) { onUi { showStatus(getString(R.string.error_tv_not_found), true) }; return@execute }
                val endpoint = Protocol.OPEN
                val request = (URL("http://$address$endpoint").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"; connectTimeout = 5000; readTimeout = 8000
                    doOutput = true; setRequestProperty("Content-Type", "application/json")
                }
                connection = request
                request.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(body.toString()) }
                val code = request.responseCode
                onUi { renderTv(); showStatus(if (code in 200..299) getString(R.string.sent_to, tvName())
                    else getString(R.string.tv_http_error, code), code !in 200..299) }
            } catch (_: Exception) { onUi { showStatus(getString(R.string.error_tv_connection), true) } }
            finally { connection?.disconnect(); onUi { sending = false; renderSend() } }
        }
    }

    private fun showSettings() {
        val (dialog, body) = sheet(getString(R.string.settings))
        row(body, getString(R.string.tv), tvName()) { showDevices() }
        row(body, getString(R.string.ace_stream), prefs.getString("engineHost", "192.168.0.104").orEmpty()) { showEngine() }
        dialog.show()
    }
    private fun showDevices() {
        val (dialog, body) = sheet(getString(R.string.choose_tv))
        deviceRows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(deviceRows); renderDevices()
        row(body, getString(R.string.search_again)) { discoverTv() }
        row(body, getString(R.string.enter_address)) { showManualTv() }
        dialog.show()
    }
    private fun renderDevices() {
        val rows = deviceRows ?: return
        rows.removeAllViews()
        if (devices.isEmpty()) rows.addView(text(if (searching) getString(R.string.searching) else getString(R.string.no_tvs), 14f, true).apply { setPadding(0, dp(10), 0, dp(18)) })
        for (device in devices.values) row(rows, device.name.removePrefix("TV Link "), device.address) { selectTv(device); sheetDialog?.dismiss() }
    }
    private fun selectTv(device: TvDevice) {
        prefs.edit().putString("tv", device.address).putString("tvService", device.name).apply(); renderTv()
    }
    private fun showManualTv() {
        val (dialog, body) = sheet(getString(R.string.tv_address))
        val address = field(getString(R.string.tv_address_hint, Protocol.PORT), prefs.getString("tv", "").orEmpty())
        body.addView(address)
        body.addView(action(getString(R.string.save)) {
            val normalized = StreamLink.receiver(address.text.toString())
            if (normalized == null) { address.error = getString(R.string.error_tv_address); return@action }
            val found = devices.values.firstOrNull { it.address == normalized }
            if (found != null) selectTv(found)
            else { prefs.edit().putString("tv", normalized).remove("tvService").apply(); renderTv() }
            dialog.dismiss()
        })
        dialog.show()
    }
    private fun showEngine() {
        val (dialog, body) = sheet(getString(R.string.ace_stream))
        val host = field(getString(R.string.engine_host), prefs.getString("engineHost", "192.168.0.104").orEmpty())
        val port = field(getString(R.string.port), prefs.getString("enginePort", "6878").orEmpty()).apply { inputType = InputType.TYPE_CLASS_NUMBER }
        body.addView(text(getString(R.string.engine_host), 13f, true)); body.addView(host)
        body.addView(text(getString(R.string.port), 13f, true)); body.addView(port)
        val format = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, resources.getStringArray(R.array.stream_formats))
            setSelection(prefs.getInt("output", 0).coerceIn(0, 1)); layoutParams = LinearLayout.LayoutParams(-1, dp(52))
        }
        body.addView(format)
        val advanced = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val hlc = check(getString(R.string.hlc), prefs.getBoolean("hlc", true))
        val audio = check(getString(R.string.transcode_audio), prefs.getBoolean("audio", false))
        val mp3 = check(getString(R.string.keep_mp3), prefs.getBoolean("mp3", false))
        val ac3 = check(getString(R.string.only_ac3), prefs.getBoolean("ac3", false))
        val language = field(getString(R.string.audio_language), prefs.getString("language", "ukr").orEmpty())
        listOf(hlc, audio, mp3, ac3, language).forEach { advanced.addView(it) }
        row(body, getString(R.string.audio_options)) { advanced.visibility = if (advanced.visibility == View.GONE) View.VISIBLE else View.GONE }
        body.addView(advanced)
        body.addView(action(getString(R.string.save)) {
            if (host.text.isBlank()) { host.error = getString(R.string.error_engine_host); return@action }
            if ((port.text.toString().toIntOrNull() ?: 0) !in 1..65535) { port.error = getString(R.string.error_port); return@action }
            val lang = language.text.toString().trim()
            if (lang.isNotEmpty() && (lang.length != 3 || !lang.all { it.isLetter() })) { language.error = getString(R.string.error_language); return@action }
            prefs.edit().putString("engineHost", host.text.toString().trim()).putString("enginePort", port.text.toString())
                .putInt("output", format.selectedItemPosition).putBoolean("hlc", hlc.isChecked).putBoolean("audio", audio.isChecked)
                .putBoolean("mp3", mp3.isChecked).putBoolean("ac3", ac3.isChecked).putString("language", lang).apply()
            dialog.dismiss()
        })
        dialog.show()
    }

    private fun discoverTv() {
        stopDiscovery()
        val current = generation
        devices.clear(); searching = true
        renderTv(); renderDevices()
        discovery = TvDiscovery(this, foreground = true, onChanged = { found ->
            if (current == generation) {
                devices.clear(); found.forEach { devices[it.name] = it }
                val selected = prefs.getString("tvService", "").orEmpty()
                val saved = StreamLink.receiver(prefs.getString("tv", "").orEmpty())
                found.firstOrNull { it.name == selected || (selected.isEmpty() && it.address == saved) }?.let { selectTv(it) }
                handler.removeCallbacks(autoSelect); handler.postDelayed(autoSelect, 1000)
                renderTv(); renderDevices()
            }
        }, onError = { if (current == generation) searchSettled.run() }).also { it.start() }
        handler.postDelayed(searchSettled, 4500)
    }
    private fun stopDiscovery() {
        generation++; handler.removeCallbacks(autoSelect); handler.removeCallbacks(searchSettled)
        discovery?.close(); discovery = null
    }

    private fun sheet(title: String): Pair<Dialog, LinearLayout> {
        sheetDialog?.dismiss()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(24), dp(24), dp(28))
            addView(text(title, 24f).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); setPadding(0, 0, 0, dp(18)) })
        }
        val content = ScrollView(this).apply { setBackgroundResource(R.drawable.bg_sheet); addView(column) }
        val dialog = Dialog(this).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE); setContentView(content)
            window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setGravity(Gravity.BOTTOM); setDimAmount(.4f)
                setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                setWindowAnimations(0)
            }
        }
        // Start only once the sheet has its final size, rather than during window creation.
        content.doOnPreDraw {
            content.translationY = content.height.toFloat()
            content.animate().translationY(0f).setDuration(220L)
                .setInterpolator(DecelerateInterpolator()).withLayer().start()
        }
        sheetDialog = dialog
        dialog.setOnDismissListener {
            content.animate().cancel()
            if (sheetDialog === dialog) { sheetDialog = null; deviceRows = null }
        }
        return dialog to column
    }
    private fun row(parent: LinearLayout, label: String, value: String? = null, click: () -> Unit) {
        parent.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(60); setPadding(dp(4), dp(10), dp(4), dp(10))
            setBackgroundResource(R.drawable.bg_touch); isFocusable = true; setOnClickListener { click() }
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                addView(text(label, 16f))
                if (!value.isNullOrBlank()) addView(text(value, 13f, true).apply { setPadding(0, dp(4), 0, 0) })
            })
            addView(ImageView(context).apply { setImageResource(R.drawable.ic_chevron); imageTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.text_secondary)); rotation = 270f }, LinearLayout.LayoutParams(dp(20), dp(20)))
        })
    }
    private fun text(value: String, size: Float, secondary: Boolean = false) = TextView(this).apply {
        text = value; textSize = size; setTextColor(getColor(if (secondary) R.color.text_secondary else R.color.text_primary))
    }
    private fun field(hint: String, value: String) = EditText(this).apply {
        this.hint = hint; setText(value); isSingleLine = true; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        textSize = 16f; setTextColor(getColor(R.color.text_primary)); setHintTextColor(getColor(R.color.text_secondary))
        setBackgroundResource(R.drawable.bg_chip); backgroundTintList = null; setPadding(dp(16), dp(14), dp(16), dp(14))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8); bottomMargin = dp(12) }
    }
    private fun action(label: String, click: () -> Unit) = Button(this, null, 0, R.style.ActionButton).apply {
        text = label; layoutParams = LinearLayout.LayoutParams(-1, dp(54)).apply { topMargin = dp(18) }; setOnClickListener { click() }
    }
    private fun check(label: String, selected: Boolean) = CheckBox(this).apply { text = label; isChecked = selected; minHeight = dp(48); setTextColor(getColor(R.color.text_primary)) }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun onUi(block: () -> Unit) = runOnUiThread { if (!isFinishing && !isDestroyed) block() }
}
