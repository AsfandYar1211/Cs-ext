package com.telegramstream

import android.util.Base64
import okhttp3.Request
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Tiny HTTP forwarder bound to 127.0.0.1.
 *
 * The video player (ExoPlayer) cannot be told to use an HTTP/SOCKS proxy, so when the user enables
 * a proxy the provider hands the player  http://127.0.0.1:<port>/<token>/<base64(real url)>  instead.
 * This server fetches the real URL through TelegramNet.client() (which uses the proxy) and streams the
 * answer back, including Range requests so seeking works.
 *
 * Only reachable from the device itself, and every request must carry a random per-run token.
 */
object LocalStreamProxy {
    private val token: String = UUID.randomUUID().toString().replace("-", "").take(20)
    private val pool = Executors.newCachedThreadPool { r ->
        Thread(r, "tg-local-proxy").apply { isDaemon = true }
    }

    @Volatile private var server: ServerSocket? = null

    @Synchronized
    private fun ensureStarted(): Int? {
        server?.let { if (!it.isClosed) return it.localPort }
        return try {
            val ss = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
            server = ss
            pool.execute {
                while (!ss.isClosed) {
                    try {
                        val client = ss.accept()
                        pool.execute { handle(client) }
                    } catch (e: IOException) {
                        break
                    }
                }
            }
            ss.localPort
        } catch (e: Exception) {
            null
        }
    }

    /** Returns the local URL for [target], or [target] itself if the local server could not start. */
    fun urlFor(target: String): String {
        val port = ensureStarted() ?: return target
        val enc = Base64.encodeToString(
            target.toByteArray(Charsets.UTF_8),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
        return "http://127.0.0.1:$port/$token/$enc"
    }

    // ------------------------------------------------------------------ request handling

    private fun handle(sock: Socket) {
        try {
            sock.soTimeout = 60_000
            val input = sock.getInputStream()
            val out = BufferedOutputStream(sock.getOutputStream())

            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val path = parts[1]

            var range: String? = null
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val i = line.indexOf(':')
                if (i > 0 && line.substring(0, i).trim().equals("range", ignoreCase = true)) {
                    range = line.substring(i + 1).trim()
                }
            }

            val segs = path.trim('/').split("/")
            if (segs.size < 2 || segs[0] != token) {
                simple(out, 403, "Forbidden")
                return
            }
            val target = try {
                String(Base64.decode(segs[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING), Charsets.UTF_8)
            } catch (e: Exception) {
                simple(out, 400, "Bad Request")
                return
            }
            if (!target.startsWith("http://") && !target.startsWith("https://")) {
                simple(out, 400, "Bad Request")
                return
            }

            val rb = Request.Builder()
                .url(target)
                .header("User-Agent", TelegramNet.UA)
                .header("Referer", "https://t.me/")
            if (range != null) rb.header("Range", range)
            if (method == "HEAD") rb.head()

            TelegramNet.client().newCall(rb.build()).execute().use { resp ->
                val sb = StringBuilder()
                sb.append("HTTP/1.1 ").append(resp.code).append(' ')
                    .append(resp.message.ifBlank { "OK" }).append("\r\n")
                for (h in listOf("Content-Type", "Content-Length", "Content-Range", "Accept-Ranges", "Last-Modified", "ETag")) {
                    resp.header(h)?.let { sb.append(h).append(": ").append(it).append("\r\n") }
                }
                if (resp.header("Accept-Ranges") == null) sb.append("Accept-Ranges: bytes\r\n")
                sb.append("Connection: close\r\n\r\n")
                out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
                out.flush()

                if (method != "HEAD") {
                    resp.body?.byteStream()?.use { it.copyTo(out, 64 * 1024) }
                }
                out.flush()
            }
        } catch (e: IOException) {
            // player closed the connection (seek / stop) - normal
        } catch (e: Exception) {
            // never crash the app because of a streaming hiccup
        } finally {
            try { sock.close() } catch (ignored: Exception) {}
        }
    }

    private fun simple(out: OutputStream, code: Int, msg: String) {
        out.write("HTTP/1.1 $code $msg\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
        out.flush()
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString()
            if (b != '\r'.code) sb.append(b.toChar())
            if (sb.length > 8192) return null
        }
    }
}
