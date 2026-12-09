package uk.noammm.kav.data

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Calls to Kav's relay (a `workers.dev` address) that still work where the phone's DNS won't look
 * that address up: some mobile networks and DNS filters refuse `workers.dev` names, and every
 * request then died with "unknown host" (business search and the Claude button both, Dec 2026).
 *
 * The normal way first. If the name doesn't resolve within a moment, its address is asked of a public
 * resolver over HTTPS (Cloudflare's 1.1.1.1, then Google's 8.8.8.8, reached by number, so no lookup
 * is needed), and the request goes straight to that address, with the certificate still checked
 * against the relay's real name.
 */
object RelayNet {
    class Response(val code: Int, val body: ByteArray) {
        val text: String get() = String(body, Charsets.UTF_8)
    }

    private const val DNS_WAIT_MS = 1500L
    private const val REMEMBER_MS = 10 * 60_000L

    private val dnsBadUntil = ConcurrentHashMap<String, Long>()
    private val resolved = ConcurrentHashMap<String, Pair<Long, List<String>>>()
    private val lookups = Executors.newCachedThreadPool { r -> Thread(r, "kav-dns").apply { isDaemon = true } }

    fun call(
        url: String, method: String = "GET", headers: Map<String, String> = emptyMap(), body: ByteArray? = null,
        connectMs: Int = 4000, readMs: Int = 4000,
    ): Response {
        val u = URL(url)
        if (systemDns(u.host)) {
            try {
                return direct(u, method, headers, body, connectMs, readMs)
            } catch (e: UnknownHostException) {
                dnsBadUntil[u.host] = System.currentTimeMillis() + REMEMBER_MS
            }
        }
        var last: Exception = UnknownHostException(u.host)
        for (ip in addresses(u.host).take(2)) {
            try {
                return byAddress(ip, u, method, headers, body, connectMs, readMs).also {
                    uk.noammm.kav.Beta.log("relay_net", "via" to "doh", "code" to it.code)
                }
            } catch (e: Exception) {
                last = e
            }
        }
        uk.noammm.kav.Beta.log("relay_net", "via" to "doh", "error" to "${last.javaClass.simpleName}: ${last.message}")
        throw last
    }

    /** Works out now, off the screen's time, how the relay can be reached, so the first search is quick. */
    fun warm(url: String) {
        runCatching { val h = URL(url).host; if (!systemDns(h)) addresses(h) }
    }

    /** Does the phone's own DNS know [host]? Asked with a short wait; a "no" is remembered for 10 minutes. */
    private fun systemDns(host: String): Boolean {
        if (System.currentTimeMillis() < (dnsBadUntil[host] ?: 0L)) return false
        val ok = try {
            lookups.submit<InetAddress> { InetAddress.getByName(host) }.get(DNS_WAIT_MS, TimeUnit.MILLISECONDS) != null
        } catch (e: Exception) {
            false
        }
        if (!ok) dnsBadUntil[host] = System.currentTimeMillis() + REMEMBER_MS
        return ok
    }

    private fun direct(u: URL, method: String, headers: Map<String, String>, body: ByteArray?, connectMs: Int, readMs: Int): Response {
        val c = (u.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = connectMs; readTimeout = readMs
            for ((k, v) in headers) setRequestProperty(k, v)
            if (body != null) { doOutput = true; setFixedLengthStreamingMode(body.size) }
        }
        body?.let { b -> c.outputStream.use { it.write(b) } }
        val code = c.responseCode
        val bytes = (if (code in 200..299) c.inputStream else c.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
        return Response(code, bytes)
    }

    /** [host]'s IPv4 addresses from a public resolver over HTTPS; kept 10 minutes. */
    private fun addresses(host: String): List<String> {
        resolved[host]?.takeIf { System.currentTimeMillis() - it.first < REMEMBER_MS }?.let { return it.second }
        for (q in listOf(
            "https://1.1.1.1/dns-query?name=$host&type=A",
            "https://8.8.8.8/resolve?name=$host&type=A",
            "https://1.0.0.1/dns-query?name=$host&type=A",
        )) {
            val ips = runCatching {
                val c = (URL(q).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 3000; readTimeout = 3000
                    setRequestProperty("accept", "application/dns-json")
                }
                if (c.responseCode != 200) return@runCatching emptyList<String>()
                val answers = JSONObject(c.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }).optJSONArray("Answer")
                    ?: return@runCatching emptyList<String>()
                (0 until answers.length()).map { answers.getJSONObject(it) }
                    .filter { it.optInt("type") == 1 }.map { it.optString("data") }
                    .filter { Regex("""\d{1,3}(\.\d{1,3}){3}""").matches(it) }
            }.getOrDefault(emptyList())
            if (ips.isNotEmpty()) {
                resolved[host] = System.currentTimeMillis() to ips
                return ips
            }
        }
        throw UnknownHostException("$host (also through 1.1.1.1 and 8.8.8.8)")
    }

    /** One HTTPS request straight to [ip], as [u]'s host: its name in the TLS hello and the certificate checked against it. */
    private fun byAddress(
        ip: String, u: URL, method: String, headers: Map<String, String>, body: ByteArray?, connectMs: Int, readMs: Int,
    ): Response {
        val host = u.host
        val plain = Socket()
        try {
            plain.connect(InetSocketAddress(InetAddress.getByName(ip), 443), connectMs)   // a number: no lookup
            plain.soTimeout = readMs
            val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(plain, host, 443, true) as SSLSocket
            tls.use { s ->
                s.startHandshake()
                if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, s.session))
                    throw SSLPeerUnverifiedException("certificate isn't for $host")
                val head = StringBuilder()
                    .append(method).append(' ').append(u.file.ifEmpty { "/" }).append(" HTTP/1.1\r\n")
                    .append("Host: ").append(host).append("\r\n")
                    .append("Connection: close\r\nAccept-Encoding: identity\r\nUser-Agent: Kav\r\n")
                for ((k, v) in headers) head.append(k).append(": ").append(v).append("\r\n")
                if (body != null) head.append("Content-Length: ").append(body.size).append("\r\n")
                head.append("\r\n")
                val out = s.outputStream
                out.write(head.toString().toByteArray(Charsets.ISO_8859_1))
                body?.let { out.write(it) }
                out.flush()
                return parse(s.inputStream.readBytes())
            }
        } finally {
            runCatching { plain.close() }
        }
    }

    /** A whole HTTP/1.1 response (the connection was closed after it) into its status and body. */
    internal fun parse(all: ByteArray): Response {
        var split = -1
        for (i in 0..all.size - 4) {
            if (all[i] == '\r'.code.toByte() && all[i + 1] == '\n'.code.toByte() && all[i + 2] == '\r'.code.toByte() && all[i + 3] == '\n'.code.toByte()) { split = i; break }
        }
        if (split < 0) throw java.io.IOException("no HTTP response")
        val headLines = String(all, 0, split, Charsets.ISO_8859_1).split("\r\n")
        val code = headLines.first().split(' ').getOrNull(1)?.toIntOrNull() ?: throw java.io.IOException("bad status line")
        val heads = headLines.drop(1).mapNotNull { l ->
            val c = l.indexOf(':'); if (c <= 0) null else l.substring(0, c).trim().lowercase() to l.substring(c + 1).trim()
        }.toMap()
        val start = split + 4
        val body = when {
            heads["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true -> dechunk(all, start)
            heads["content-length"]?.toIntOrNull() != null ->
                all.copyOfRange(start, minOf(all.size, start + heads.getValue("content-length").toInt()))
            else -> all.copyOfRange(start, all.size)
        }
        return Response(code, body)
    }

    private fun dechunk(all: ByteArray, from: Int): ByteArray {
        val out = ByteArrayOutputStream()
        var p = from
        while (p < all.size) {
            var e = p
            while (e + 1 < all.size && !(all[e] == '\r'.code.toByte() && all[e + 1] == '\n'.code.toByte())) e++
            if (e + 1 >= all.size) break
            val size = String(all, p, e - p, Charsets.ISO_8859_1).substringBefore(';').trim().toIntOrNull(16) ?: break
            if (size == 0) break
            val dataAt = e + 2
            val n = minOf(size, all.size - dataAt)
            out.write(all, dataAt, n)
            p = dataAt + size + 2
        }
        return out.toByteArray()
    }
}
