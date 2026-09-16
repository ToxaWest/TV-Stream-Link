package com.acestreamtvlink.tv

import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.*
import android.view.KeyEvent
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/** Hidden LAN receiver. Public API: GET /health, POST /play, POST /open. */
class ReceiverService : Service() {
    private val port = 8765
    private val executor = Executors.newCachedThreadPool()
    private val main = Handler(Looper.getMainLooper())
    private var server: ServerSocket? = null
    private var nsd: NsdManager? = null
    private var registration: NsdManager.RegistrationListener? = null
    private var playbackGeneration = 0L
    private var focusRequest: AudioFocusRequest? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(1, notification())
        startServer()
        advertise()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY
    override fun onBind(intent: Intent?) = null

    private fun startServer() {
        executor.execute {
            try {
                server = ServerSocket(port)
                while (!Thread.currentThread().isInterrupted) {
                    val socket = server?.accept() ?: break
                    executor.execute { handle(socket) }
                }
            } catch (_: Exception) { /* Service will be restarted by Android. */ }
        }
    }

    private fun handle(socket: Socket) = socket.use { client ->
        try {
            val input = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.UTF_8))
            val requestLine = input.readLine() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return respond(client, 400, "Bad request")
            var length = 0
            while (true) {
                val header = input.readLine() ?: return respond(client, 400, "Bad request")
                if (header.isEmpty()) break
                if (header.startsWith("Content-Length:", true)) length = header.substringAfter(':').trim().toIntOrNull() ?: 0
            }
            when {
                parts[0] == "GET" && parts[1] == "/health" -> respond(client, 200, "{\"ok\":true,\"name\":\"${jsonEscape(Build.MODEL)}\"}")
                parts[0] == "POST" && parts[1] == "/play" -> {
                    if (length !in 2..16384) return respond(client, 400, "{\"error\":\"Invalid body\"}")
                    val chars = CharArray(length)
                    var read = 0
                    while (read < length) { val n = input.read(chars, read, length - read); if (n < 0) break; read += n }
                    val body = JSONObject(String(chars, 0, read))
                    val url = body.optString("url").trim()
                    if (!url.startsWith("http://") && !url.startsWith("https://")) return respond(client, 422, "{\"error\":\"Only HTTP(S) URLs are supported\"}")
                    val player = body.optString("player", "auto")
                    val title = body.optString("title", "Ace Stream")
                    if (resolvePlayer(player) == null) return respond(client, 409, "{\"error\":\"Requested player is not installed\"}")
                    main.post { replacePlayback(closeBrowserBefore = true, clearBrowserAfter = true) { launch(url, player, title) } }
                    respond(client, 202, "{\"accepted\":true}")
                }
                parts[0] == "POST" && parts[1] == "/open" -> {
                    if (length !in 2..16384) return respond(client, 400, "{\"error\":\"Invalid body\"}")
                    val chars = CharArray(length); var read = 0
                    while (read < length) { val n = input.read(chars, read, length - read); if (n < 0) break; read += n }
                    val url = JSONObject(String(chars, 0, read)).optString("url").trim()
                    if (!url.startsWith("http://") && !url.startsWith("https://")) return respond(client, 422, "{\"error\":\"Only HTTP(S) URLs are supported\"}")
                    if (!isInstalled("com.acestreamtvlink.browser")) return respond(client, 409, "{\"error\":\"TV Link Browser is not installed\"}")
                    // BrowserActivity is singleTask: sending it a new VIEW intent
                    // replaces the page. Do not close Gecko first, otherwise the
                    // delayed close can kill the freshly opened page.
                    main.post { replacePlayback(closeBrowserBefore = false, clearBrowserAfter = false) { openBrowser(url) } }; respond(client, 202, "{\"accepted\":true}")
                }
                else -> respond(client, 404, "{\"error\":\"Not found\"}")
            }
        } catch (e: Exception) { respond(client, 400, "{\"error\":\"${jsonEscape(e.message ?: "Invalid request")}\"}") }
    }

    private fun launch(url: String, requestedPlayer: String, title: String) {
        val packageName = resolvePlayer(requestedPlayer) ?: return
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(url), "video/*")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra("title", title)
        }
        when (packageName) {
            in VIMU_PACKAGES -> intent.apply { setPackage(packageName); putExtra("forcename", title); putExtra("forcelive", true) }
            "org.videolan.vlc" -> if (Build.VERSION.SDK_INT <= 32) intent.component = android.content.ComponentName(packageName, "$packageName.gui.video.VideoPlayerActivity") else intent.setPackage(packageName)
            else -> intent.setPackage(packageName)
        }
        try { startActivity(intent) } catch (_: ActivityNotFoundException) { }
    }
    private fun openBrowser(url: String) { try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setClassName("com.acestreamtvlink.browser", "com.acestreamtvlink.browser.BrowserActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: ActivityNotFoundException) {} }

    /**
     * A LAN request always replaces, rather than joins, the prior session.
     * We can explicitly close our Gecko browser. Android does not permit a
     * normal app to force-stop Vimu/VLC/JustPlayer, so we also issue a standard
     * media pause and take transient audio focus before opening the next player.
     */
    private fun replacePlayback(closeBrowserBefore: Boolean, clearBrowserAfter: Boolean, startNext: () -> Unit) {
        val generation = ++playbackGeneration
        if (closeBrowserBefore) closeLinkBrowser()
        pauseActivePlayer()
        main.postDelayed({
            if (generation != playbackGeneration) return@postDelayed
            startNext()
            // On this Android TV build an explicit close intent cannot always
            // foreground a hidden singleTask activity. Once the new external
            // player is foreground, Gecko is background-only and can be safely
            // removed with the normal Android 9 background-process API.
            if (clearBrowserAfter) main.postDelayed({
                if (generation == playbackGeneration) clearBrowserProcess()
            }, 750)
        }, 280)
    }

    private fun closeLinkBrowser() {
        try {
            startActivity(Intent("com.acestreamtvlink.browser.CLOSE")
                .setClassName("com.acestreamtvlink.browser", "com.acestreamtvlink.browser.BrowserActivity")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        } catch (_: ActivityNotFoundException) { }
    }

    private fun clearBrowserProcess() {
        try {
            (getSystemService(ACTIVITY_SERVICE) as ActivityManager)
                .killBackgroundProcesses("com.acestreamtvlink.browser")
        } catch (_: Exception) { }
    }

    private fun pauseActivePlayer() {
        val audio = getSystemService(AUDIO_SERVICE) as AudioManager
        try {
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
        } catch (_: Exception) { }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE).build()
            audio.requestAudioFocus(focusRequest!!)
        } else {
            @Suppress("DEPRECATION") audio.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        }
    }

    private fun resolvePlayer(requested: String): String? {
        val choices = when (requested.lowercase()) {
            "vimu" -> VIMU_PACKAGES.toList()
            "vlc" -> listOf("org.videolan.vlc")
            "just", "justplayer", "just_player" -> listOf("com.brouken.player")
            else -> VIMU_PACKAGES.toList() + listOf("org.videolan.vlc", "com.brouken.player")
        }
        return choices.firstOrNull { isInstalled(it) }
    }

    private fun isInstalled(pkg: String) = try { packageManager.getPackageInfo(pkg, 0); true } catch (_: PackageManager.NameNotFoundException) { false }

    private fun respond(socket: Socket, code: Int, body: String) {
        try {
            val status = when (code) { 200 -> "OK"; 202 -> "Accepted"; 400 -> "Bad Request"; 404 -> "Not Found"; 409 -> "Conflict"; 422 -> "Unprocessable Entity"; else -> "Error" }
            val bytes = body.toByteArray(Charsets.UTF_8)
            val output: OutputStream = socket.getOutputStream()
            output.write("HTTP/1.1 $code $status\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
            output.write(bytes); output.flush()
        } catch (_: Exception) { }
    }

    private fun advertise() {
        val info = NsdServiceInfo().apply { serviceName = "TV Link ${Build.MODEL}"; serviceType = "_acestream-tv-link._tcp."; port = this@ReceiverService.port }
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
    override fun onDestroy() { try { server?.close() } catch (_: Exception) {}; try { registration?.let { nsd?.unregisterService(it) } } catch (_: Exception) {}; executor.shutdownNow(); super.onDestroy() }
    private fun jsonEscape(value: String) = value.replace("\\", "\\\\").replace("\"", "\\\"")
    companion object { private val VIMU_PACKAGES = linkedSetOf("net.gtvbox.videoplayer", "net.gtvbox.vimuhd", "net.gtvbox.vimu") }
}
