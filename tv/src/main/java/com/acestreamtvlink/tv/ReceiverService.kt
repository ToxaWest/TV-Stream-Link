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
import android.util.Log
import android.view.KeyEvent
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Hidden LAN receiver. Public API: GET /health, POST /play, POST /open. */
class ReceiverService : Service() {
    private val port = 8765
    private val executor = ThreadPoolExecutor(4, 4, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue<Runnable>(16))
    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var server: ServerSocket? = null
    @Volatile private var stopping = false
    private var nsd: NsdManager? = null
    private var registration: NsdManager.RegistrationListener? = null
    private var playbackGeneration = 0L
    private var focusRequest: AudioFocusRequest? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(1, notification())
        startServer()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY
    override fun onBind(intent: Intent?) = null

    private fun startServer() {
        Thread {
            try {
                val listener = ServerSocket(port)
                server = listener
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

    private fun handle(socket: Socket) = socket.use { client ->
        try {
            val input = BufferedInputStream(client.getInputStream())
            val requestLine = readHttpLine(input)
            val parts = requestLine.split(" ")
            if (parts.size != 3) return respond(client, 400, "{\"error\":\"Invalid request line\"}")
            var length: Int? = null
            var headerBytes = requestLine.length + 2
            while (true) {
                val header = readHttpLine(input)
                headerBytes += header.length + 2
                require(headerBytes <= 16384) { "Headers too large" }
                if (header.isEmpty()) break
                require(':' in header) { "Invalid header" }
                val name = header.substringBefore(':').trim()
                require(!name.equals("Transfer-Encoding", true)) { "Transfer-Encoding is not supported" }
                if (name.equals("Content-Length", true)) {
                    require(length == null) { "Duplicate Content-Length" }
                    length = header.substringAfter(':').trim().toIntOrNull()
                        ?: throw IllegalArgumentException("Invalid Content-Length")
                }
            }
            when {
                parts[0] == "GET" && parts[1] == "/health" -> respond(client, 200, "{\"ok\":true,\"name\":\"${jsonEscape(Build.MODEL)}\"}")
                parts[0] == "POST" && parts[1] == "/play" -> {
                    val body = readJsonBody(input, length)
                    val url = body.optString("url").trim()
                    if (!isHttpUrl(url)) return respond(client, 422, "{\"error\":\"Only valid HTTP(S) URLs are supported\"}")
                    val player = body.optString("player", "auto")
                    val title = body.optString("title", "Ace Stream")
                    if (playerPackages(player) == null) return respond(client, 422, "{\"error\":\"Unknown player\"}")
                    if (resolvePlayer(player) == null) return respond(client, 409, "{\"error\":\"Requested player is not installed\"}")
                    main.post { if (!stopping) replacePlayback(closeBrowserBefore = true, clearBrowserAfter = true) { launch(url, player, title) } }
                    respond(client, 202, "{\"accepted\":true}")
                }
                parts[0] == "POST" && parts[1] == "/open" -> {
                    val url = readJsonBody(input, length).optString("url").trim()
                    if (!isHttpUrl(url)) return respond(client, 422, "{\"error\":\"Only valid HTTP(S) URLs are supported\"}")
                    if (!isInstalled("com.acestreamtvlink.browser")) return respond(client, 409, "{\"error\":\"TV Link Browser is not installed\"}")
                    // BrowserActivity is singleTask: sending it a new VIEW intent
                    // replaces the page. Do not close Gecko first, otherwise the
                    // delayed close can kill the freshly opened page.
                    main.post { if (!stopping) replacePlayback(closeBrowserBefore = false, clearBrowserAfter = false) { openBrowser(url) } }; respond(client, 202, "{\"accepted\":true}")
                }
                else -> respond(client, 404, "{\"error\":\"Not found\"}")
            }
        } catch (e: Exception) { respond(client, 400, "{\"error\":\"${jsonEscape(e.message ?: "Invalid request")}\"}") }
    }

    private fun readHttpLine(input: BufferedInputStream): String {
        val line = ByteArrayOutputStream()
        while (line.size() < 8192) {
            val byte = input.read()
            require(byte != -1) { "Incomplete HTTP headers" }
            if (byte == 10) return line.toString("ISO-8859-1").removeSuffix("\r")
            line.write(byte)
        }
        throw IllegalArgumentException("HTTP line too long")
    }

    private fun readJsonBody(input: BufferedInputStream, length: Int?): JSONObject {
        require(length != null && length in 2..16384) { "Invalid body length" }
        // Content-Length measures UTF-8 bytes, not characters (e.g. Ukrainian titles).
        val bytes = ByteArray(length)
        var read = 0
        while (read < bytes.size) {
            val count = input.read(bytes, read, bytes.size - read)
            require(count != -1) { "Incomplete body" }
            read += count
        }
        return JSONObject(String(bytes, Charsets.UTF_8))
    }

    private fun isHttpUrl(value: String): Boolean {
        val uri = Uri.parse(value)
        return (uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) &&
            !uri.host.isNullOrBlank() && value.none { it.isWhitespace() || it.isISOControl() }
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
        try { startActivity(intent) } catch (e: ActivityNotFoundException) { Log.e("TVLinkReceiver", "Cannot launch $packageName", e) }
    }
    private fun openBrowser(url: String) { try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setClassName("com.acestreamtvlink.browser", "com.acestreamtvlink.browser.BrowserActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: ActivityNotFoundException) {} }

    /**
     * A LAN request always replaces, rather than joins, the prior session.
     * We can explicitly close our Gecko browser. Android does not permit a
     * normal app to force-stop external players, so we also issue a standard
     * media pause and take transient audio focus before opening the next player.
     */
    private fun replacePlayback(closeBrowserBefore: Boolean, clearBrowserAfter: Boolean, startNext: () -> Unit) {
        val generation = ++playbackGeneration
        if (closeBrowserBefore) closeLinkBrowser()
        pauseActivePlayer()
        main.postDelayed({
            if (generation != playbackGeneration) return@postDelayed
            try { startNext() } finally { releaseAudioFocus() }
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
        releaseAudioFocus()
        try {
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
        } catch (_: Exception) { }
        focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE).build()
        audio.requestAudioFocus(focusRequest!!)
    }

    private fun releaseAudioFocus() {
        focusRequest?.let { (getSystemService(AUDIO_SERVICE) as AudioManager).abandonAudioFocusRequest(it) }
        focusRequest = null
    }

    private fun playerPackages(requested: String): List<String>? =
        when (requested.trim().lowercase(java.util.Locale.ROOT)) {
            "vimu" -> VIMU_PACKAGES.toList()
            "vlc" -> listOf("org.videolan.vlc")
            "just", "justplayer", "just_player" -> listOf("com.brouken.player")
            "ua", "uaplayer", "ua_player", "lampaua", "lampaua-player", "com.lampaua.player" -> listOf("com.lampaua.player")
            // Preserve the existing priority; UA Player is the next fallback.
            "auto" -> VIMU_PACKAGES.toList() + listOf("org.videolan.vlc", "com.brouken.player", "com.lampaua.player")
            else -> null
        }

    private fun resolvePlayer(requested: String): String? = playerPackages(requested)?.firstOrNull { isInstalled(it) }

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
    override fun onDestroy() {
        stopping = true
        main.removeCallbacksAndMessages(null)
        releaseAudioFocus()
        try { server?.close() } catch (_: Exception) { }
        clients.forEach { try { it.close() } catch (_: Exception) { } }
        try { registration?.let { nsd?.unregisterService(it) } } catch (_: Exception) { }
        executor.shutdownNow()
        super.onDestroy()
    }
    private fun jsonEscape(value: String) = JSONObject.quote(value).let { it.substring(1, it.length - 1) }
    companion object { private val VIMU_PACKAGES = linkedSetOf("net.gtvbox.videoplayer", "net.gtvbox.vimuhd", "net.gtvbox.vimu") }
}
