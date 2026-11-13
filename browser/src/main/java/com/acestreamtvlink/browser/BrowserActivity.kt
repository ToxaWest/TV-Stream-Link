package com.acestreamtvlink.browser

import android.app.Activity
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
import androidx.media3.common.MediaItem
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.ui.PlayerView
import org.json.JSONObject
import org.mozilla.geckoview.*

/** A TV-only Gecko session: web page and its iframe keep the same cookie/origin context. */
class BrowserActivity : Activity() {
    companion object {
        const val ACTION_CLOSE = "com.acestreamtvlink.browser.CLOSE"
        @Volatile private var sharedRuntime: GeckoRuntime? = null
        private fun runtime(context: android.content.Context): GeckoRuntime = synchronized(this) {
            sharedRuntime ?: GeckoRuntime.create(context.applicationContext).also { sharedRuntime = it }
        }
    }
    private data class StreamCandidate(val url: String, val referer: String?, val cookie: String? = null)
    private lateinit var view: GeckoView
    private lateinit var cursor: TextView
    private lateinit var nativePlayerView: PlayerView
    private var nativePlayer: ExoPlayer? = null
    private var extensionPort: WebExtension.Port? = null
    private val candidates = mutableListOf<StreamCandidate>()
    private val recovery = PlaybackRecovery()
    private val playbackHandler = Handler(Looper.getMainLooper())
    private var pendingRetry: Runnable? = null
    private var stopped = false
    private var webFallback = false
    private var currentCandidate = -1
    private var exiting = false
    private var cursorX = 0f
    private var cursorY = 0f
    private var media: MediaSession? = null
    private var pagePlaying = false
    private val runtime by lazy { runtime(applicationContext) }
    private lateinit var session: GeckoSession

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this)
        view = GeckoView(this).apply { isFocusableInTouchMode = true; requestFocus() }; root.addView(view, FrameLayout.LayoutParams(-1, -1))
        cursor = TextView(this).apply {
            text = "+"; textSize = 28f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x88000000.toInt()); setStroke(3, Color.WHITE) }
        }
        root.addView(cursor, FrameLayout.LayoutParams(dp(48), dp(48)))
        nativePlayerView = PlayerView(this).apply {
            visibility = View.GONE; useController = true; controllerShowTimeoutMs = 3500
            setShowPreviousButton(true); setShowNextButton(true)
            isFocusable = true; isFocusableInTouchMode = true
        }
        root.addView(nativePlayerView, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        view.post { moveCursorTo(view.width / 2f, view.height / 2f) }
        session = GeckoSession(GeckoSessionSettings.Builder().suspendMediaWhenInactive(false).build())
        session.setMediaSessionDelegate(object : MediaSession.Delegate {
            override fun onActivated(s: GeckoSession, active: MediaSession) { media = active }
            override fun onPlay(s: GeckoSession, active: MediaSession) { media = active; fullscreen() }
            override fun onPause(s: GeckoSession, active: MediaSession) { media = active }
            override fun onFullscreen(s: GeckoSession, active: MediaSession, enabled: Boolean, meta: MediaSession.ElementMetadata?) { if (enabled) fullscreen() }
        })
        session.setNavigationDelegate(object : GeckoSession.NavigationDelegate {
            private fun decision(request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny> {
                // Never hand a player iframe or popup to another TV browser.
                // HTTP(S) always stays in this Gecko session; intent:/market: etc. are denied.
                val allow = request.uri.startsWith("https://") || request.uri.startsWith("http://") || request.uri == "about:blank"
                return GeckoResult.fromValue(if (allow) AllowOrDeny.ALLOW else AllowOrDeny.DENY)
            }
            override fun onLoadRequest(s: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest) = decision(request)
            override fun onSubframeLoadRequest(s: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest) = decision(request)
            // A popup has no place in a one-screen TV player. Returning null
            // rejects it; importantly, do not return the already-open session.
            override fun onNewSession(s: GeckoSession, uri: String): GeckoResult<GeckoSession>? = null
        })
        // Content scripts also run in nested, cross-origin iframes. They remove
        // click-stealing ad layers and make an HTML5 player usable from a TV remote.
        runtime.webExtensionController
            .ensureBuiltIn("resource://android/assets/tv_controls/", "tv-controls@acestreamtvlink")
            .accept({ extension ->
                if (extension != null) {
                    fun handleExtensionMessage(message: Any) {
                        val payload = message as? JSONObject ?: return
                        val type = payload.optString("type")
                            runOnUiThread {
                                when (type) {
                                    "playing", "fullscreen" -> { pagePlaying = true; cursor.visibility = View.GONE; fullscreen() }
                                    "paused", "windowed" -> { pagePlaying = false; if (nativePlayerView.visibility != View.VISIBLE) cursor.visibility = View.VISIBLE }
                                    "candidate" -> {
                                        val area = payload.optDouble("area")
                                        // Ignore icons/ad clips even if a page exposes them as video elements.
                                        if (area >= 160_000) openNativePlayer(payload.optString("url"), payload.optString("frame"))
                                    }
                                    "networkCandidate" -> openNativePlayer(payload.optString("url"), payload.optString("frame"), payload.optString("cookie"))
                                }
                            }
                    }
                    val messageDelegate = object : WebExtension.MessageDelegate {
                        override fun onMessage(nativeApp: String, message: Any, sender: WebExtension.MessageSender): GeckoResult<Any>? {
                            handleExtensionMessage(message)
                            return null
                        }
                        override fun onConnect(port: WebExtension.Port) {
                            extensionPort = port
                            port.setDelegate(object : WebExtension.PortDelegate {
                                override fun onPortMessage(message: Any, port: WebExtension.Port) = handleExtensionMessage(message)
                                override fun onDisconnect(port: WebExtension.Port) { if (extensionPort === port) extensionPort = null }
                            })
                        }
                    }
                    // Background scripts have no GeckoSession; content scripts do.
                    extension.setMessageDelegate(messageDelegate, "tvcontrols")
                    session.webExtensionController.setMessageDelegate(extension, messageDelegate, "tvcontrols")
                }
                Log.i("TvControls", "WebExtension ready: ${extension?.id}")
            }, { error -> Log.e("TvControls", "Cannot install WebExtension", error) })
        session.open(runtime); session.setActive(true); session.setFocused(true); view.setSession(session)
        loadUrl(intent?.dataString)
    }
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == ACTION_CLOSE) {
            exitCompletely()
            return
        }
        pauseAllMedia()
        cancelNativeRetry()
        closeNativePlayer(showCursor = false)
        candidates.clear()
        recovery.clear()
        currentCandidate = -1
        webFallback = false
        media = null
        pagePlaying = false
        loadUrl(intent.dataString)
    }
    private fun loadUrl(url: String?) { url?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }?.let { session.loadUri(it) } ?: finish() }
    private fun toggle() { media?.let { if (it.isActive) it.pause() else it.play() } }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun moveCursorTo(x: Float, y: Float) {
        val size = dp(48)
        cursorX = x.coerceIn(size / 2f, (view.width - size / 2f).coerceAtLeast(size / 2f))
        cursorY = y.coerceIn(size / 2f, (view.height - size / 2f).coerceAtLeast(size / 2f))
        (cursor.layoutParams as FrameLayout.LayoutParams).apply { leftMargin = (cursorX - size / 2).toInt(); topMargin = (cursorY - size / 2).toInt(); cursor.layoutParams = this }
        cursor.visibility = View.VISIBLE
    }
    private fun moveCursor(dx: Float, dy: Float) = moveCursorTo(cursorX + dx, cursorY + dy)
    private fun tapAtCursor() {
        if (view.width == 0 || view.height == 0) return
        val time = SystemClock.uptimeMillis()
        fun touch(action: Int, at: Long) = MotionEvent.obtain(time, at, action, cursorX, cursorY, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        val down = touch(MotionEvent.ACTION_DOWN, time)
        val up = touch(MotionEvent.ACTION_UP, time + 70)
        try { view.dispatchTouchEvent(down); view.dispatchTouchEvent(up) }
        finally { down.recycle(); up.recycle() }
    }
    private fun fullscreen() { window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY }
    private fun openNativePlayer(url: String?, referer: String?, cookie: String? = null) {
        if (url.isNullOrBlank() || !(url.startsWith("http://", true) || url.startsWith("https://", true))) return
        var candidate = StreamCandidate(url, referer, cookie)
        val existing = candidates.indexOfFirst { it.url == url }
        val isNew = existing == -1
        var headersChanged = false
        if (isNew) candidates += candidate
        else {
            val old = candidates[existing]
            candidate = old.copy(
                referer = referer?.takeIf { it.isNotBlank() } ?: old.referer,
                cookie = cookie?.takeIf { it.isNotBlank() } ?: old.cookie
            )
            headersChanged = candidate != old
            candidates[existing] = candidate
            if (headersChanged) recovery.refreshed(url)
        }
        if (isNew || headersChanged) webFallback = false
        if (stopped || webFallback) return
        if (nativePlayerView.visibility == View.VISIBLE) {
            if (isNew) nativePlayer?.addMediaSource(mediaSource(candidate))
            else if (headersChanged && existing == currentCandidate && nativePlayer?.playbackState != Player.STATE_READY) {
                // A DOM source may arrive before its cookies. Retry the pending
                // stream with the updated headers instead of exhausting a stale request.
                closeNativePlayer(showCursor = false)
                scheduleNativeRetry(existing)
            }
            else if (headersChanged && existing != currentCandidate) {
                // Each item needs its own factory so cookies/referrer never
                // leak from the first stream into another host's requests.
                nativePlayer?.removeMediaItem(existing)
                nativePlayer?.addMediaSource(existing, mediaSource(candidates[existing]))
            }
            return
        }
        if (pendingRetry != null || !recovery.canTry(url)) return
        currentCandidate = candidates.indexOfFirst { it.url == url }
        playCandidate()
    }
    private fun cancelNativeRetry() {
        pendingRetry?.let { playbackHandler.removeCallbacks(it) }
        pendingRetry = null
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
        extensionPort?.postMessage(JSONObject().put("type", "resumePage"))
        view.requestFocus()
    }
    private fun mediaSource(candidate: StreamCandidate): MediaSource {
        val headers = mutableMapOf("User-Agent" to GeckoSession.getDefaultUserAgent())
        if (!candidate.referer.isNullOrBlank()) headers["Referer"] = candidate.referer
        if (!candidate.cookie.isNullOrBlank()) headers["Cookie"] = candidate.cookie
        val factory = DefaultMediaSourceFactory(DefaultHttpDataSource.Factory().setDefaultRequestProperties(headers))
        return factory.createMediaSource(MediaItem.fromUri(candidate.url))
    }
    private fun playCandidate() {
        cancelNativeRetry()
        val player = ExoPlayer.Builder(this).build()
        nativePlayer = player
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (nativePlayer !== player || stopped) return
                if (playbackState == Player.STATE_READY) {
                    // Keep the page available for recovery. Merely finding a URL
                    // does not mean ExoPlayer can replace the site's own player.
                    media?.pause()
                    extensionPort?.postMessage(JSONObject().put("type", "pausePage"))
                }
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (nativePlayer === player) currentCandidate = player.currentMediaItemIndex
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                if (nativePlayer !== player) return
                Log.w("TvPlayback", "Native stream failed: ${error.errorCodeName}")
                candidates.getOrNull(currentCandidate)?.let { recovery.failed(it.url) }
                closeNativePlayer()
                resumeWebPlayback()
                val next = recovery.nextIndex(candidates.map { it.url }, currentCandidate)
                if (next != null) scheduleNativeRetry(next)
                else {
                    // Some streams work only in the web player. Leave it running
                    // instead of treating a native-player failure as a page failure.
                    webFallback = true
                }
            }
        })
        nativePlayerView.player = player
        nativePlayerView.visibility = View.VISIBLE
        nativePlayerView.requestFocus()
        cursor.visibility = View.GONE
        fullscreen()
        player.setMediaSources(candidates.map { mediaSource(it) }, currentCandidate, C.TIME_UNSET)
        player.prepare()
        player.play()
    }
    private fun closeNativePlayer(showCursor: Boolean = true) {
        val oldPlayer = nativePlayer
        nativePlayer = null
        nativePlayerView.player = null
        oldPlayer?.release()
        nativePlayerView.visibility = View.GONE
        if (showCursor && !pagePlaying) cursor.visibility = View.VISIBLE
    }
    private fun pauseAllMedia() {
        nativePlayer?.pause()
        media?.pause()
        extensionPort?.postMessage(JSONObject().put("type", "pausePage"))
    }
    private fun showNativeControls() {
        nativePlayerView.showController()
        // This is Exo's own control, not an extra Android button. It receives
        // ordinary D-pad focus, so left/right and OK work exactly as expected.
        nativePlayerView.post {
            nativePlayerView.findViewById<View>(androidx.media3.ui.R.id.exo_play_pause)?.requestFocus()
        }
    }
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // ExoPlayer owns the complete D-pad UX. No custom buttons sit above it.
        if (nativePlayerView.visibility == View.VISIBLE) {
            if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_BACK) {
                exitCompletely()
                return true
            }
            // GeckoView used to retain focus behind Exo. Down reveals Exo's own
            // controller and focuses its Play/Pause button.
            if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                showNativeControls()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
        // Until Gecko reports active media, let GeckoView receive both DOWN and UP.
        // Forwarding only onKeyDown makes many iframe players ignore the remote as an
        // incomplete click/keyboard gesture.
        val active = media?.isActive == true || pagePlaying
        if (!active && event.action == KeyEvent.ACTION_DOWN) {
            val step = dp(56).toFloat()
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER -> { tapAtCursor(); return true }
                KeyEvent.KEYCODE_DPAD_LEFT -> { moveCursor(-step, 0f); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { moveCursor(step, 0f); return true }
                KeyEvent.KEYCODE_DPAD_UP -> { moveCursor(0f, -step); return true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { moveCursor(0f, step); return true }
            }
        }
        if (!active && event.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)

        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)
        return when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER -> { toggle(); true }
            KeyEvent.KEYCODE_BACK -> when {
                nativePlayerView.visibility == View.VISIBLE -> { closeNativePlayer(); true }
                else -> super.dispatchKeyEvent(event)
            }
            else -> super.dispatchKeyEvent(event)
        }
    }
    override fun onStart() {
        super.onStart()
        stopped = false
        if (nativePlayer == null) resumeWebPlayback()
    }
    override fun onStop() {
        stopped = true
        cancelNativeRetry()
        pauseAllMedia()
        super.onStop()
    }
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        exitCompletely()
    }
    private fun exitCompletely() {
        if (exiting) return
        exiting = true
        cancelNativeRetry()
        pauseAllMedia()
        closeNativePlayer(showCursor = false)
        if (::session.isInitialized) session.close()
        synchronized(BrowserActivity::class.java) {
            sharedRuntime?.shutdown()
            sharedRuntime = null
        }
        finishAndRemoveTask()
        // This app has no launcher and no useful background work. Gecko allocates
        // a large native heap, so remove the otherwise-cacheable process as well.
        // Do this synchronously. Once the task is removed Android TV may cache
        // the app and stop dispatching delayed callbacks, leaving Gecko's tab/GPU
        // processes resident indefinitely.
        Process.killProcess(Process.myPid())
    }
    override fun onDestroy() { cancelNativeRetry(); closeNativePlayer(); if (::session.isInitialized && !exiting) session.close(); super.onDestroy() }
}
