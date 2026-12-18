package com.acestreamtvlink.core

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.URI
import java.util.Locale

object HttpHeaders {
    fun merge(vararg sources: Map<String, String>): MutableMap<String, String> = linkedMapOf<String, String>().apply {
        sources.forEach { source -> source.forEach { (key, value) -> put(key.lowercase(Locale.ROOT), value) } }
    }
}

data class HttpRequest(val method: String, val path: String, val headers: Map<String, String>, val body: ByteArray) {
    companion object {
        fun read(input: InputStream): HttpRequest {
            var headerBytes = 0
            fun line(): String {
                val bytes = ByteArrayOutputStream()
                while (true) {
                    val next = input.read()
                    require(next != -1) { "Incomplete HTTP headers" }
                    require(++headerBytes <= 16384 && bytes.size() < 8192) { "Headers too large" }
                    if (next == 10) return bytes.toString("ISO-8859-1").removeSuffix("\r")
                    bytes.write(next)
                }
            }
            val parts = line().split(' ')
            require(parts.size == 3 && parts[0].matches(Regex("[A-Z]+")) && parts[1].startsWith('/') &&
                parts[2] in listOf("HTTP/1.0", "HTTP/1.1")) { "Invalid request line" }
            val headers = linkedMapOf<String, String>()
            while (true) {
                val entry = line()
                if (entry.isEmpty()) break
                val key = entry.substringBefore(':')
                require(':' in entry && key.matches(Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+"))) { "Invalid header" }
                val name = key.lowercase(Locale.ROOT)
                val value = entry.substringAfter(':').trim()
                require(value.none { (it.code < 32 && it != '\t') || it.code == 127 }) { "Invalid header value" }
                require(name != "transfer-encoding") { "Transfer-Encoding is not supported" }
                val previous = headers[name]
                require(previous == null || name !in setOf("host", "content-length", "origin", "content-type")) { "Duplicate $name" }
                headers[name] = if (previous == null) value else previous + (if (name == "cookie") "; " else ", ") + value
            }
            require(!headers["host"].isNullOrBlank()) { "Missing Host" }
            val rawLength = headers["content-length"]
            require(rawLength == null || rawLength.matches(Regex("[0-9]+"))) { "Invalid Content-Length" }
            val length = if (rawLength == null) 0 else rawLength.toIntOrNull() ?: throw IllegalArgumentException("Invalid Content-Length")
            require(length in 0..16384 && (parts[0] != "POST" || (rawLength != null && length >= 2))) { "Invalid body length" }
            val body = ByteArray(length)
            var offset = 0
            while (offset < body.size) {
                val count = input.read(body, offset, body.size - offset)
                require(count > 0) { "Incomplete body" }
                offset += count
            }
            return HttpRequest(parts[0], parts[1], headers, body)
        }
    }
}

object LanRequestPolicy {
    private fun hostKey(value: String): String {
        val host = value.removeSurrounding("[", "]").substringBefore('%').lowercase(Locale.ROOT).trimEnd('.')
        return if (':' in host || host.matches(Regex("[0-9.]+"))) {
            try { InetAddress.getByName(host).hostAddress.orEmpty() } catch (_: Exception) { host }
        } else host
    }

    fun allowed(request: HttpRequest, localAddresses: Set<String>, port: Int = Protocol.PORT): Boolean {
        val host = Links.address(request.headers["host"].orEmpty(), 80) ?: return false
        if (host.port != port) return false
        val key = hostKey(host.host)
        val local = localAddresses.map(::hostKey) + listOf("localhost", "127.0.0.1", hostKey("::1"))
        // Keep ordinary LAN hostnames and mDNS clients working; arbitrary public
        // DNS names cannot pass just because they currently resolve to the TV.
        val lanName = key.matches(Regex("[a-z][a-z0-9-]*")) || key.endsWith(".local")
        if (key !in local && !lanName) return false
        request.headers["origin"]?.let {
            val origin = try { URI(it) } catch (_: Exception) { return false }
            if (!origin.scheme.equals("http", true) || origin.host == null || origin.rawUserInfo != null ||
                hostKey(origin.host) != key || (if (origin.port == -1) 80 else origin.port) != host.port ||
                !origin.rawPath.isNullOrEmpty() || origin.rawQuery != null || origin.rawFragment != null) return false
        }
        return true
    }

    fun jsonBody(request: HttpRequest): Boolean =
        request.headers["content-type"]?.substringBefore(';')?.trim()?.equals("application/json", true) == true
}
