package com.acestreamtvlink.browser

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.*
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.*
import android.widget.*
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import com.acestreamtvlink.core.HttpHeaders
import com.acestreamtvlink.core.Links
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.ui.PlayerView
import org.json.JSONObject

/** A TV-only WebView with D-pad controls and optional native stream playback. */
class BrowserActivity : Activity() {
    private data class StreamCandidate(
        val url: String, val referer: String?, val cookie: String? = null,
        val headers: Map<String, String> = emptyMap()
    )
    private enum class WebPlayback { ACTIVE, RELEASING, RELEASED }
    private var webPlayback = WebPlayback.ACTIVE
    private var pageUrl: String? = null
    private var pageTitle = ""
    private var restoringPage = false
    private lateinit var view: WebView
    private lateinit var root: FrameLayout
    private lateinit var controlsScript: String
    private var browserUserAgent = "TVStreamLink/Android"
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    @Volatile private var pageGeneration = 0
    private var documentStartScript = false
    private lateinit var cursor: TextView
    private lateinit var nativePlayerView: PlayerView
    private lateinit var streamsButton: Button
    private lateinit var playerStreamsButton: Button
    private lateinit var qualityButton: Button
    private lateinit var playerActions: LinearLayout
    private var streamsDialog: AlertDialog? = null
    private var streamsAdapter: ArrayAdapter<String>? = null
    private lateinit var titleView: TextView
    private var playerDialog: AlertDialog? = null
    private val direct get() = intent.getBooleanExtra("direct", false)
    private var nativePlayer: ExoPlayer? = null
    private val candidates = mutableListOf<StreamCandidate>()
    private var previousScan = emptyMap<String, StreamCandidate>()
    private val recovery = PlaybackRecovery()
    private val playbackHandler = Handler(Looper.getMainLooper())
    private var pendingRetry: Runnable? = null
    // Where to continue after a playback failure; TIME_UNSET starts from the default position.
    private var resumePosition = C.TIME_UNSET
    private var lastRendererCrash = 0L
    // A stream that has played for a while gets its full number of retries back.
    private val playbackStable = Runnable {
        candidates.getOrNull(currentCandidate)?.let { recovery.refreshed(it.url) }
    }
    private var stopped = false
    private var webFallback = false
    private var currentCandidate = -1
    private var exiting = false
    private var cursorX = 0f
    private var cursorY = 0f
    private var pagePlaying = false
    private var pageScrollY = 0
    private var backLongHandled = false
    private var resumeNativeOnStart = false
    private val longBack = Runnable {
        if (!stopped && !exiting) { backLongHandled = true; showStreams() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        cursor = TextView(this).apply {
            text = "+"; textSize = 14f; includeFontPadding = false; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x66000000); setStroke(dp(1), Color.WHITE) }
        }
        root.addView(cursor, FrameLayout.LayoutParams(dp(20), dp(20)))
        nativePlayerView = PlayerView(this).apply {
            visibility = View.GONE; useController = true; controllerShowTimeoutMs = 3500
            setShowPreviousButton(false); setShowNextButton(false)
            setShowRewindButton(false); setShowFastForwardButton(false)
            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
            setShowSubtitleButton(true)
            setBackgroundColor(Color.BLACK); setShutterBackgroundColor(Color.BLACK)
            isFocusable = true; isFocusableInTouchMode = true
        }
        root.addView(nativePlayerView, FrameLayout.LayoutParams(-1, -1))
        titleView = TextView(this).apply {
            textSize = 20f
            setTextColor(Color.WHITE)
            setSingleLine()
            ellipsize = android.text.TextUtils.TruncateAt.END
            visibility = View.GONE
        }
        streamsButton = actionButton { showStreams() }
        playerStreamsButton = playerButton { showStreams() }
        qualityButton = playerButton { showQuality() }.apply { text = getString(R.string.browser_quality) }
        // The player's own row, next to its settings button.
        nativePlayerView.findViewById<ViewGroup>(androidx.media3.ui.R.id.exo_basic_controls).apply {
            addView(playerStreamsButton, 0)
            addView(qualityButton, 1)
        }
        playerActions = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            setPadding(dp(28), dp(18), dp(28), dp(28))
            addView(titleView, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(16) })
            addView(streamsButton)
        }
        root.addView(playerActions, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        nativePlayerView.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
            updateStreamsButton(visibility == View.VISIBLE)
        })
        setContentView(root)
        fullscreen()
        openRequest()
    }

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    private fun createWebView() {
        view = WebView(this).apply { isFocusableInTouchMode = true; requestFocus() }
        root.addView(view, 0, FrameLayout.LayoutParams(-1, -1))
        browserUserAgent = WebSettings.getDefaultUserAgent(this)
            .replace("; wv", "").replace(" Version/4.0", "")
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            userAgentString = browserUserAgent
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = false
            allowFileAccess = false
            allowContentAccess = false
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(view, true)
        }
        WebView.setWebContentsDebuggingEnabled((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
        controlsScript = assets.open("tv_controls/controls.js").bufferedReader().use { it.readText() }
        view.addJavascriptInterface(PageBridge(), "TVLink")
        documentStartScript = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        if (documentStartScript) WebViewCompat.addDocumentStartJavaScript(view, controlsScript, setOf("*"))
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(webView: WebView, request: WebResourceRequest): Boolean =
                !isHttp(request.url.toString()) && request.url.toString() != "about:blank"
            override fun onPageStarted(webView: WebView, url: String, favicon: Bitmap?) {
                if (direct || url == "about:blank" || webPlayback != WebPlayback.ACTIVE) return
                pageUrl = url
                streamsDialog?.dismiss()
                pageGeneration++
                cancelNativeRetry()
                closeNativePlayer(showCursor = false)
                if (!restoringPage) {
                    candidates.clear(); recovery.clear(); currentCandidate = -1
                    previousScan = emptyMap()
                    renderStreamCount()
                    webFallback = false
                }
                webPlayback = WebPlayback.ACTIVE
                view.visibility = View.VISIBLE
                updateStreamsButton()
                pagePlaying = false
                cursor.visibility = View.VISIBLE
                Log.i("TVWebView", "Page started: ${Uri.parse(url).host}")
            }
            override fun onPageFinished(webView: WebView, url: String) {
                if (url == "about:blank") {
                    if (webPlayback == WebPlayback.RELEASING) {
                        webPlayback = WebPlayback.RELEASED
                        Log.i("TvPlayback", "Web page unloaded; starting selected player")
                        playCandidate()
                    }
                    return
                }
                if (webPlayback != WebPlayback.ACTIVE) return
                if (restoringPage) webView.post { webView.scrollTo(0, pageScrollY) }
                restoringPage = false
                if (!documentStartScript) webView.evaluateJavascript(controlsScript, null)
                Log.i("TVWebView", "Page finished: ${Uri.parse(url).host}")
            }
            override fun shouldInterceptRequest(webView: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url.toString()
                if (Regex("\\.(m3u8|mpd|mp4)(?:$|[?#])", RegexOption.IGNORE_CASE).containsMatchIn(url)) {
                    val generation = pageGeneration
                    val headers = request.requestHeaders.filterKeys { key ->
                        key.lowercase() in setOf("user-agent", "referer", "origin", "cookie", "authorization")
                    }
                    Log.i("TVWebView", "Media request: ${request.url.host}")
                    runOnUiThread {
                        if (!exiting && webPlayback == WebPlayback.ACTIVE && generation == pageGeneration && !intent.getBooleanExtra("web_only", false)) {
                            val referer = headers.entries.firstOrNull { it.key.equals("Referer", true) }?.value
                            recordStream(url, referer, CookieManager.getInstance().getCookie(url), headers)
                        }
                    }
                }
                return null
            }
            override fun onRenderProcessGone(webView: WebView, detail: RenderProcessGoneDetail): Boolean {
                Log.w("TVWebView", "Renderer gone; crashed: ${detail.didCrash()}")
                if (webView === view && !exiting) recoverWebView()
                return true
            }
            override fun onReceivedHttpError(webView: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                Log.w("TVWebView", "HTTP ${response.statusCode}: ${request.url.host}")
            }
            override fun onReceivedError(webView: WebView, request: WebResourceRequest, error: WebResourceError) {
                Log.w("TVWebView", "Load error ${error.errorCode}: ${request.url.host}")
                if (request.isForMainFrame) Toast.makeText(this@BrowserActivity, getString(R.string.browser_load_error), Toast.LENGTH_LONG).show()
            }
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(fullscreenView: View, callback: CustomViewCallback) {
                if (customView != null || webPlayback != WebPlayback.ACTIVE || nativePlayer != null) { callback.onCustomViewHidden(); return }
                customView = fullscreenView; customViewCallback = callback
                root.addView(fullscreenView, FrameLayout.LayoutParams(-1, -1))
                playerActions.bringToFront()
                cursor.bringToFront()
                fullscreen()
            }
            override fun onHideCustomView() { hideWebFullscreen() }
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) Log.w("TVWebView", "Page JavaScript error")
                return false
            }
            override fun onCreateWindow(webView: WebView, dialog: Boolean, gesture: Boolean, message: android.os.Message): Boolean = false
        }
        Log.i("TVWebView", "Provider: ${WebView.getCurrentWebViewPackage()?.versionName}; document-start: $documentStartScript")
        view.post { if (!exiting && webPlayback == WebPlayback.ACTIVE) moveCursorTo(view.width / 2f, view.height / 2f) }
    }

    /** The page process can crash or be killed for memory. Replace the view and keep the found streams. */
    private fun recoverWebView() {
        val now = SystemClock.elapsedRealtime()
        val repeated = !stopped && lastRendererCrash != 0L && now - lastRendererCrash < 30_000
        lastRendererCrash = now
        hideWebFullscreen()
        if (repeated && webPlayback == WebPlayback.ACTIVE) {
            Toast.makeText(applicationContext, getString(R.string.browser_load_error), Toast.LENGTH_LONG).show()
            exitCompletely()
            return
        }
        val state = webPlayback
        if (state == WebPlayback.ACTIVE) pageScrollY = view.scrollY
        root.removeView(view)
        view.destroy()
        pageGeneration++
        pagePlaying = false
        webPlayback = WebPlayback.RELEASED
        createWebView()
        view.visibility = View.INVISIBLE
        when (state) {
            WebPlayback.ACTIVE -> { webFallback = true; resumeWebPlayback() }
            WebPlayback.RELEASING -> playCandidate()
            WebPlayback.RELEASED -> if (nativePlayer != null) showNativeControls()
        }
    }

    private inner class PageBridge {
        @JavascriptInterface fun postMessage(message: String) {
            if (message.length > 32768) return
            val payload = try { JSONObject(message) } catch (_: Exception) { return }
            runOnUiThread {
                if (exiting || isDestroyed || webPlayback != WebPlayback.ACTIVE) return@runOnUiThread
                when (val type = payload.optString("type")) {
                    "playing" -> { Log.i("TVWebView", "Web playback started"); pagePlaying = true; fullscreen() }
                    "paused" -> { pagePlaying = false }
                    "candidate", "resource" -> if (!intent.getBooleanExtra("web_only", false) && (type == "resource" || payload.optDouble("area") >= 160_000)) {
                        val url = payload.optString("url")
                        if (isHttp(url)) recordStream(url, payload.optString("frame"), CookieManager.getInstance().getCookie(url))
                    }
                }
            }
        }
    }
    private fun isHttp(url: String) = Links.isHttpUrl(url)
    private fun command(type: String) {
        if (::view.isInitialized && !exiting) view.evaluateJavascript("window.__tvControl && window.__tvControl(${JSONObject.quote(type)})", null)
    }
    private fun hideWebFullscreen() {
        customView?.let { root.removeView(it) }
        customView = null
        val callback = customViewCallback; customViewCallback = null
        callback?.onCustomViewHidden()
    }
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        playerDialog?.dismiss()
        playerDialog = null
        playbackHandler.removeCallbacks(longBack)
        hideWebFullscreen()
        pauseAllMedia()
        streamsDialog?.dismiss()
        cancelNativeRetry()
        closeNativePlayer(showCursor = false)
        candidates.clear()
        previousScan = emptyMap()
        recovery.clear()
        resumePosition = C.TIME_UNSET
        currentCandidate = -1
        webFallback = false
        restoringPage = false
        pageUrl = null
        pageTitle = ""
        pageScrollY = 0
        pageGeneration++
        pagePlaying = false
        openRequest()
    }

    private fun openRequest() {
        val url = intent.dataString ?: return finish()
        pageTitle = intent.getStringExtra("title").orEmpty()
        if (direct) {
            streamsButton.visibility = View.GONE
            cursor.visibility = View.GONE
            if (!::view.isInitialized) webPlayback = WebPlayback.RELEASED
            candidates += StreamCandidate(url, intent.getStringExtra("referer"))
            currentCandidate = 0
            playCandidate()
        } else {
            if (!::view.isInitialized) createWebView()
            webPlayback = WebPlayback.ACTIVE
            view.visibility = View.VISIBLE
            cursor.visibility = View.VISIBLE
            view.requestFocus()
            updateStreamsButton()
            loadUrl(url)
        }
    }
    private fun loadUrl(url: String?) {
        if (url == null || !isHttp(url)) { finish(); return }
        val referer = intent.getStringExtra("referer")?.trim()?.takeIf {
            isHttp(it) && !Uri.parse(it).host.isNullOrBlank() && it.none { char -> char.isWhitespace() || char.isISOControl() }
        }
        // Apply only to this page load; let WebView manage iframe/subresource referrers.
        if (referer == null) view.loadUrl(url)
        else view.loadUrl(url, mapOf("Referer" to referer))
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun moveCursorTo(x: Float, y: Float) {
        val size = dp(20)
        cursorX = x.coerceIn(size / 2f, (view.width - size / 2f).coerceAtLeast(size / 2f))
        cursorY = y.coerceIn(size / 2f, (view.height - size / 2f).coerceAtLeast(size / 2f))
        (cursor.layoutParams as FrameLayout.LayoutParams).apply { leftMargin = (cursorX - size / 2).toInt(); topMargin = (cursorY - size / 2).toInt(); cursor.layoutParams = this }
        cursor.visibility = View.VISIBLE
    }
    private fun moveCursor(dx: Float, dy: Float) {
        val scrollUp = dy < 0 && cursorY + dy < dp(64) && !underStreamsButton()
        val scrollDown = dy > 0 && cursorY + dy > view.height - dp(64)
        if (scrollUp || scrollDown) {
            val point = MotionEvent.PointerCoords().apply {
                x = cursorX; y = cursorY
                setAxisValue(MotionEvent.AXIS_VSCROLL, if (dy > 0) -1f else 1f)
            }
            val pointer = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
            val now = SystemClock.uptimeMillis()
            val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1, arrayOf(pointer), arrayOf(point),
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
            try { (customView ?: view).dispatchGenericMotionEvent(event) } finally { event.recycle() }
        } else moveCursorTo(cursorX + dx, cursorY + dy)
        cursor.visibility = View.VISIBLE
        cursor.bringToFront()
    }
    /** The cursor may leave the page only to reach the button above it. */
    private fun underStreamsButton() = streamsButton.isShown &&
        cursorX >= playerActions.left + streamsButton.left
    private fun tapAtCursor() {
        if (view.width == 0 || view.height == 0) return
        if (underStreamsButton() && cursorY.toInt() in
            (playerActions.top + streamsButton.top)..(playerActions.top + streamsButton.bottom)) { showStreams(); return }
        val time = SystemClock.uptimeMillis()
        fun touch(action: Int, at: Long) = MotionEvent.obtain(time, at, action, cursorX, cursorY, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        val down = touch(MotionEvent.ACTION_DOWN, time)
        val up = touch(MotionEvent.ACTION_UP, time + 70)
        try { (customView ?: view).dispatchTouchEvent(down); (customView ?: view).dispatchTouchEvent(up) }
        finally { down.recycle(); up.recycle() }
    }
    private fun fullscreen() { window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY }
    private fun recordStream(url: String?, referer: String?, cookie: String? = null, headers: Map<String, String> = emptyMap()) {
        if (url.isNullOrBlank() || !(url.startsWith("http://", true) || url.startsWith("https://", true))) return
        val existing = candidates.indexOfFirst { it.url == url }
        val old = candidates.getOrNull(existing) ?: previousScan[url]
        val candidate = StreamCandidate(url,
            referer?.takeIf { it.isNotBlank() } ?: old?.referer,
            cookie?.takeIf { it.isNotBlank() } ?: old?.cookie,
            HttpHeaders.merge(old?.headers.orEmpty(), headers))
        if (existing == -1) {
            candidates += candidate
            renderStreamCount()
            updateStreamsButton()
            streamsAdapter?.add(streamLabel(candidates.lastIndex, url))
            streamsDialog?.setTitle(getString(R.string.browser_found, candidates.size))
            Log.i("TVWebView", "Found streams: ${candidates.size}")
        }
        else {
            candidates[existing] = candidate
        }
    }
    private fun streamLabel(index: Int, url: String): String {
        val uri = Uri.parse(url)
        return "${index + 1}. ${uri.host}\n${uri.path.orEmpty().takeLast(100)}"
    }
    private fun actionButton(click: () -> Unit) = Button(this).apply {
        id = View.generateViewId()
        visibility = View.GONE
        isAllCaps = false
        textSize = 15f
        minHeight = dp(44)
        setPadding(dp(18), 0, dp(18), 0)
        backgroundTintList = null
        fun style(focused: Boolean) {
            setTextColor(if (focused) Color.BLACK else Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = dp(22).toFloat()
                setColor(if (focused) 0xff79ead1.toInt() else 0xdc20242a.toInt())
                setStroke(dp(1), if (focused) Color.WHITE else 0x55ffffff)
            }
        }
        style(false)
        setOnFocusChangeListener { _, focused -> style(focused) }
        setOnClickListener { click() }
    }

    /** A flat text button that looks like the other controls of the Media3 player. */
    private fun playerButton(click: () -> Unit) = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
        id = View.generateViewId()
        visibility = View.GONE
        isAllCaps = false
        textSize = 14f
        minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        setPadding(dp(12), 0, dp(12), 0)
        layoutParams = LinearLayout.LayoutParams(-2, dp(36)).apply { gravity = Gravity.CENTER_VERTICAL; marginEnd = dp(4) }
        fun style(focused: Boolean) {
            setTextColor(if (focused) Color.BLACK else Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(if (focused) Color.WHITE else Color.TRANSPARENT)
            }
        }
        style(false)
        setOnFocusChangeListener { _, focused -> style(focused) }
        setOnClickListener { click() }
    }
    private fun renderStreamCount() {
        val label = getString(R.string.browser_streams, candidates.size)
        streamsButton.text = label
        playerStreamsButton.text = label
    }

    private fun updateStreamsButton(controllerVisible: Boolean = nativePlayerView.isControllerFullyVisible) {
        val player = nativePlayer
        val controls = player != null && nativePlayerView.visibility == View.VISIBLE && controllerVisible
        val hasStreams = !direct && candidates.isNotEmpty()
        val showStreams = hasStreams && player == null && webPlayback == WebPlayback.ACTIVE
        playerStreamsButton.visibility = if (hasStreams) View.VISIBLE else View.GONE
        streamsButton.visibility = if (showStreams) View.VISIBLE else View.GONE
        playerActions.visibility = if (showStreams || controls) View.VISIBLE else View.GONE
        titleView.visibility = if (controls) View.VISIBLE else View.GONE
        if (!controls || player == null) {
            if (player == null) qualityButton.visibility = View.GONE
            playerActions.background = null
            return
        }
        playerActions.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xe6000000.toInt(), Color.TRANSPARENT))
        val uri = Uri.parse(candidates.getOrNull(currentCandidate)?.url.orEmpty())
        val name = pageTitle.ifBlank {
            uri.lastPathSegment?.takeIf { it.contains('.') && !it.endsWith(".m3u8", true) && !it.endsWith(".mpd", true) }
                ?: uri.host ?: getString(R.string.browser_video)
        }
        val height = player.videoFormat?.height ?: 0
        titleView.text = listOfNotNull(if (player.isCurrentMediaItemLive) getString(R.string.browser_live) else null,
            name, if (height > 0) "${height}p" else null).joinToString("  ·  ")
        val tracks = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
            .sumOf { group -> (0 until group.length).count { group.isTrackSupported(it) } }
        qualityButton.visibility = if (tracks > 1) View.VISIBLE else View.GONE
    }

    private fun cancelNativeRetry() {
        pendingRetry?.let { playbackHandler.removeCallbacks(it) }
        pendingRetry = null
    }
    private fun showStreams() {
        if (direct || streamsDialog?.isShowing == true) return
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_single_choice,
            candidates.mapIndexed { index, candidate -> streamLabel(index, candidate.url) }.toMutableList())
        streamsAdapter = adapter
        streamsDialog = AlertDialog.Builder(this).setTitle(getString(R.string.browser_found, candidates.size))
            .setSingleChoiceItems(adapter, currentCandidate) { dialog, index ->
                candidates.getOrNull(index)?.let { candidate ->
                    recovery.refreshed(candidate.url)
                    webFallback = false
                    closeNativePlayer(showCursor = false)
                    currentCandidate = index
                    resumePosition = C.TIME_UNSET
                    playCandidate()
                }
                dialog.dismiss()
            }
            .setNegativeButton(getString(R.string.browser_close), null)
            .setNeutralButton(getString(R.string.browser_refresh_streams), null)
            .setPositiveButton(getString(R.string.browser_refresh_page)) { _, _ -> refreshStreams(reloadPage = true) }
            .setOnKeyListener { _, key, event ->
                if (key == KeyEvent.KEYCODE_BACK && backLongHandled) {
                    if (event.action == KeyEvent.ACTION_UP) backLongHandled = false
                    true
                } else false
            }
            .create().also { dialog ->
                dialog.setOnDismissListener {
                    if (streamsDialog === dialog) {
                        streamsDialog = null; streamsAdapter = null
                    }
                }
                dialog.show()
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { refreshStreams(reloadPage = false) }
            }
    }
    private fun refreshStreams(reloadPage: Boolean) {
        cancelNativeRetry()
        closeNativePlayer(showCursor = false)
        previousScan = candidates.associateBy { it.url }
        candidates.clear(); recovery.clear(); currentCandidate = -1
        streamsAdapter?.clear()
        streamsDialog?.setTitle(getString(R.string.browser_found, 0))
        renderStreamCount()
        pageGeneration++
        if (webPlayback != WebPlayback.ACTIVE) {
            webFallback = true
            resumeWebPlayback()
        } else if (reloadPage) {
            val url = pageUrl ?: intent.dataString ?: return
            pageScrollY = view.scrollY
            hideWebFullscreen()
            restoringPage = true
            loadUrl(url)
        } else command("scanSources")
        updateStreamsButton()
    }
    private fun showQuality() {
        val player = nativePlayer ?: return
        val choices = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }.flatMap { group ->
            (0 until group.length).filter { group.isTrackSupported(it) }.map { group to it }
        }.sortedByDescending { (group, index) -> group.getTrackFormat(index).height }
        val labels = listOf(getString(R.string.browser_auto)) + choices.map { (group, index) ->
            val format = group.getTrackFormat(index)
            val name = if (format.height > 0) "${format.height}p" else format.label ?: getString(R.string.browser_video)
            if (format.bitrate > 0) getString(R.string.browser_bitrate, name, format.bitrate / 1000) else name
        }
        val selected = choices.indexOfFirst { (group, index) ->
            player.trackSelectionParameters.overrides[group.mediaTrackGroup]?.trackIndices?.contains(index) == true
        } + 1
        playerDialog = AlertDialog.Builder(this).setTitle(getString(R.string.browser_quality_title))
            .setSingleChoiceItems(labels.toTypedArray(), selected) { dialog, index ->
                if (nativePlayer === player) {
                    val builder = player.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                    if (index > 0) {
                        val (group, track) = choices[index - 1]
                        builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, listOf(track)))
                    }
                    player.trackSelectionParameters = builder.build()
                }
                dialog.dismiss()
            }.setNegativeButton(getString(R.string.browser_close), null).show()
    }
    private fun scheduleNativeRetry(index: Int) {
        cancelNativeRetry()
        pendingRetry = Runnable {
            pendingRetry = null
            if (!stopped && !exiting && !webFallback && nativePlayer == null) {
                currentCandidate = index
                playCandidate()
            }
        }.also { playbackHandler.postDelayed(it, 1000) }
    }
    private fun resumeWebPlayback() {
        if (direct || !::view.isInitialized || stopped || exiting) return
        if (webPlayback == WebPlayback.ACTIVE) command("resumePage")
        else {
            // A detached MSE/blob player cannot be restored reliably by setting src.
            // Reload the original page, retaining the request's explicit Referer.
            val url = pageUrl ?: intent.dataString ?: return
            restoringPage = true
            webPlayback = WebPlayback.ACTIVE
            view.visibility = View.VISIBLE
            Log.i("TvPlayback", "Restoring web page")
            loadUrl(url)
        }
        view.requestFocus()
    }
    private fun playbackHeaders(candidate: StreamCandidate): Map<String, String> {
        val headers = HttpHeaders.merge(mapOf("user-agent" to browserUserAgent), candidate.headers)
        if (!candidate.referer.isNullOrBlank()) headers.putIfAbsent("referer", candidate.referer)
        if (!candidate.cookie.isNullOrBlank()) headers["cookie"] = candidate.cookie
        return headers
    }
    private fun mediaSource(candidate: StreamCandidate): MediaSource {
        val factory = DefaultMediaSourceFactory(DefaultHttpDataSource.Factory()
            // Only the upgrade to HTTPS is allowed, so captured headers never leave an encrypted connection.
            .setAllowCrossProtocolRedirects(candidate.url.startsWith("http://", true))
            .setDefaultRequestProperties(playbackHeaders(candidate)))
        val item = MediaItem.Builder().setUri(candidate.url)
        when (Uri.parse(candidate.url).path?.trimEnd('/')?.substringAfterLast('.')?.lowercase()) {
            "m3u8" -> item.setMimeType(androidx.media3.common.MimeTypes.APPLICATION_M3U8)
            "mpd" -> item.setMimeType(androidx.media3.common.MimeTypes.APPLICATION_MPD)
        }
        return factory.createMediaSource(item.build())
    }
    private fun releaseWebPage(): Boolean {
        if (webPlayback == WebPlayback.RELEASING) return false
        if (webPlayback == WebPlayback.ACTIVE) {
            // pause() alone leaves MSE downloads and the hardware decoder alive.
            // Navigating away releases the whole frame tree before Exo is created.
            webPlayback = WebPlayback.RELEASING
            pageScrollY = view.scrollY
            if (!direct) pageTitle = view.title?.takeIf { it.isNotBlank() } ?: pageTitle
            view.visibility = View.INVISIBLE
            updateStreamsButton()
            pageGeneration++
            pagePlaying = false
            hideWebFullscreen()
            view.stopLoading()
            view.loadUrl("about:blank")
            Log.i("TvPlayback", "Unloading web page before native playback")
            return false
        }
        return true
    }
    private fun playCandidate() {
        cancelNativeRetry()
        playerDialog = null
        if (stopped || exiting || currentCandidate !in candidates.indices || !releaseWebPage()) return
        hideWebFullscreen()
        val player = ExoPlayer.Builder(this)
            .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000)
            .setAudioAttributes(AudioAttributes.DEFAULT, true).build()
        nativePlayer = player
        player.addListener(object : Player.Listener {
            override fun onEvents(source: Player, events: Player.Events) {
                if (nativePlayer === player && events.containsAny(Player.EVENT_TRACKS_CHANGED,
                        Player.EVENT_VIDEO_SIZE_CHANGED, Player.EVENT_TIMELINE_CHANGED)) updateStreamsButton()
                if (nativePlayer === player) keepScreenOn(player.playWhenReady &&
                    (player.playbackState == Player.STATE_BUFFERING || player.playbackState == Player.STATE_READY))
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playbackHandler.removeCallbacks(playbackStable)
                if (isPlaying && nativePlayer === player) playbackHandler.postDelayed(playbackStable, 30_000)
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                if (nativePlayer !== player) return
                Log.w("TvPlayback", "Native stream failed: ${error.errorCodeName}")
                candidates.getOrNull(currentCandidate)?.let { recovery.failed(it.url) }
                rememberPosition(player)
                closeNativePlayer(showCursor = false)
                val next = currentCandidate.takeIf { index ->
                    candidates.getOrNull(index)?.let { recovery.canTry(it.url) } == true
                }
                if (next != null) scheduleNativeRetry(next)
                else if (direct) {
                    playerDialog = AlertDialog.Builder(this@BrowserActivity)
                        .setMessage(R.string.browser_playback_failed)
                        .setPositiveButton(R.string.browser_retry) { _, _ ->
                            recovery.clear()
                            playCandidate()
                        }
                        .setNegativeButton(R.string.browser_close) { _, _ -> exitCompletely() }
                        .setOnCancelListener { exitCompletely() }.show()
                }
                else {
                    webFallback = true
                    resumeWebPlayback()
                }
            }
        })
        nativePlayerView.player = player
        nativePlayerView.visibility = View.VISIBLE
        updateStreamsButton()
        nativePlayerView.requestFocus()
        cursor.visibility = View.GONE
        fullscreen()
        player.setMediaSource(mediaSource(candidates[currentCandidate]), resumePosition)
        player.prepare()
        player.play()
        showNativeControls()
    }
    private fun keepScreenOn(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    private fun rememberPosition(player: Player) {
        val timeline = player.currentTimeline
        if (timeline.isEmpty) return
        val window = timeline.getWindow(player.currentMediaItemIndex, Timeline.Window())
        // Before the stream is prepared there is nothing newer than the position being restored.
        if (window.isPlaceholder) return
        resumePosition = if (window.isSeekable && !window.isLive()) player.currentPosition else C.TIME_UNSET
    }
    private fun closeNativePlayer(showCursor: Boolean = true) {
        val oldPlayer = nativePlayer
        nativePlayer = null
        playbackHandler.removeCallbacks(playbackStable)
        keepScreenOn(false)
        playerDialog?.dismiss()
        playerDialog = null
        nativePlayerView.player = null
        oldPlayer?.release()
        nativePlayerView.visibility = View.GONE
        updateStreamsButton()
        if (showCursor && !pagePlaying) cursor.visibility = View.VISIBLE
    }
    private fun pauseAllMedia() {
        nativePlayer?.pause()
        command("pausePage")
    }
    private fun showNativeControls() {
        nativePlayerView.showController()
        nativePlayerView.post {
            if (!exiting && nativePlayer != null) nativePlayerView.findViewById<View>(androidx.media3.ui.R.id.exo_play_pause)?.requestFocus()
        }
    }
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (direct && event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) exitCompletely()
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                backLongHandled = false
                playbackHandler.postDelayed(longBack, ViewConfiguration.getLongPressTimeout().toLong())
            } else if (event.action == KeyEvent.ACTION_DOWN && event.isLongPress && !backLongHandled) {
                playbackHandler.removeCallbacks(longBack)
                longBack.run()
            } else if (event.action == KeyEvent.ACTION_UP) {
                playbackHandler.removeCallbacks(longBack)
                if (!backLongHandled && !event.isCanceled) goBack()
                backLongHandled = false
            }
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_MENU) {
            showStreams()
            return true
        }
        if (nativePlayerView.visibility == View.VISIBLE) {
            val player = nativePlayer ?: return super.dispatchKeyEvent(event)
            val key = event.keyCode
            val down = event.action == KeyEvent.ACTION_DOWN
            val playFocused = currentFocus?.id == androidx.media3.ui.R.id.exo_play_pause
            val hidden = !nativePlayerView.isControllerFullyVisible
            if (hidden || playFocused || currentFocus == nativePlayerView) {
                when (key) {
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        if (down && event.repeatCount == 0) {
                            when {
                                player.playbackState == Player.STATE_ENDED -> {
                                    player.seekToDefaultPosition()
                                    player.play()
                                }
                                player.playWhenReady -> player.pause()
                                else -> player.play()
                            }
                            showNativeControls()
                        }
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (down) {
                            if (player.isCurrentMediaItemSeekable && event.repeatCount % 3 == 0) {
                                if (key == KeyEvent.KEYCODE_DPAD_LEFT) player.seekBack() else player.seekForward()
                            }
                            showNativeControls()
                        }
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        if (down) showNativeControls()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (down && event.repeatCount == 0) {
                            if (hidden) showNativeControls()
                            else listOf(playerStreamsButton, qualityButton,
                                nativePlayerView.findViewById<View>(androidx.media3.ui.R.id.exo_settings))
                                .firstOrNull { it?.visibility == View.VISIBLE }?.requestFocus()
                        }
                        return true
                    }
                }
            }
            if (down && key == KeyEvent.KEYCODE_DPAD_UP) {
                showNativeControls()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
        if (direct || webPlayback != WebPlayback.ACTIVE) return super.dispatchKeyEvent(event)
        // Web playback never takes navigation keys away from the page cursor.
        if (event.action == KeyEvent.ACTION_DOWN) {
            val step = dp(when {
                event.repeatCount >= 16 -> 24
                event.repeatCount >= 6 -> 16
                else -> 8
            }).toFloat()
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER -> { if (event.repeatCount == 0) tapAtCursor(); return true }
                KeyEvent.KEYCODE_DPAD_LEFT -> { moveCursor(-step, 0f); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { moveCursor(step, 0f); return true }
                KeyEvent.KEYCODE_DPAD_UP -> { moveCursor(0f, -step); return true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { moveCursor(0f, step); return true }
            }
        }
        return super.dispatchKeyEvent(event)
    }
    private fun goBack() {
        if (direct) { exitCompletely(); return }
        if (webPlayback != WebPlayback.ACTIVE || nativePlayer != null || pendingRetry != null) {
            cancelNativeRetry()
            closeNativePlayer(showCursor = false)
            webFallback = true
            resumeWebPlayback()
        } else exitCompletely()
    }
    override fun onStart() {
        super.onStart()
        stopped = false
        if (::view.isInitialized) { view.onResume(); view.resumeTimers() }
        if (resumeNativeOnStart) nativePlayer?.play()
        resumeNativeOnStart = false
        if (nativePlayer == null && playerDialog?.isShowing != true && webPlayback != WebPlayback.RELEASING) {
            if (direct || (webPlayback == WebPlayback.RELEASED && !webFallback)) playCandidate()
            else resumeWebPlayback()
        }
    }
    override fun onStop() {
        stopped = true
        playbackHandler.removeCallbacks(longBack)
        resumeNativeOnStart = nativePlayer?.playWhenReady == true
        cancelNativeRetry()
        pauseAllMedia()
        if (::view.isInitialized) { view.onPause(); view.pauseTimers() }
        super.onStop()
    }
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        goBack()
    }
    private fun exitCompletely() {
        if (exiting) return
        exiting = true
        playerDialog?.dismiss()
        try {
            playbackHandler.removeCallbacks(longBack)
            streamsDialog?.dismiss()
            cancelNativeRetry()
            pauseAllMedia()
            if (::nativePlayerView.isInitialized) closeNativePlayer(showCursor = false)
            hideWebFullscreen()
            if (::view.isInitialized) {
                view.stopLoading(); view.removeJavascriptInterface("TVLink")
                root.removeView(view); view.destroy()
            }
        } finally {
            try { finishAndRemoveTask() } finally { terminateBrowserProcess() }
        }
    }
    private fun terminateBrowserProcess() {
        // Never terminate the foreground receiver if a manifest is misconfigured.
        if (android.app.Application.getProcessName() == "$packageName:browser") Process.killProcess(Process.myPid())
    }
    override fun onDestroy() {
        playbackHandler.removeCallbacks(longBack)
        streamsDialog?.dismiss()
        cancelNativeRetry(); if (::nativePlayerView.isInitialized) closeNativePlayer()
        if (::view.isInitialized && !exiting) { view.stopLoading(); view.removeJavascriptInterface("TVLink"); view.destroy() }
        playerDialog?.dismiss()
        super.onDestroy()
    }
}
