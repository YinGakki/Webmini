package com.webmini.app

import android.content.Context
import android.util.Base64
import android.util.Log
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger

/** Proxy settings saved in SharedPreferences. Changes apply live via LocalProxy.start + WebViewProxy.apply. */
object ProxySettings {
    const val PREF_PROXY_ENABLED = "proxy_enabled"
    const val PREF_PROXY_HOST = "proxy_host"
    const val PREF_PROXY_PORT = "proxy_port"
    const val PREF_PROXY_USER = "proxy_user"
    const val PREF_PROXY_PASS = "proxy_pass"

    data class Config(
        val enabled: Boolean,
        val host: String,
        val port: Int,
        val user: String,
        val password: String,
    ) {
        val usable: Boolean
            get() = enabled && host.isNotBlank() && port in 1..65535
    }

    fun read(context: Context): Config {
        val prefs = context.appPrefs
        return Config(
            enabled = prefs.getBoolean(PREF_PROXY_ENABLED, false),
            host = prefs.getString(PREF_PROXY_HOST, "").orEmpty().trim(),
            port = prefs.getString(PREF_PROXY_PORT, "7890").orEmpty().trim().toIntOrNull() ?: 0,
            user = prefs.getString(PREF_PROXY_USER, "").orEmpty().trim(),
            password = prefs.getString(PREF_PROXY_PASS, "").orEmpty(),
        )
    }
}

/**
 * A loopback-only HTTP proxy that forwards to the user's upstream HTTP proxy and adds
 * Proxy-Authorization when a username is configured. WebView's ProxyConfig cannot carry
 * credentials, so WebView and the app's own HttpURLConnection requests point at this
 * local listener instead. It never touches the VPN slot.
 */
object LocalProxy {
    private const val TAG = SiteConfig.LOG_TAG
    private const val CONNECT_TIMEOUT_MS = 15_000

    private val threadCounter = AtomicInteger(1)
    private val pool = Executors.newCachedThreadPool(ThreadFactory { r ->
        Thread(r, "webmini-proxy-${threadCounter.getAndIncrement()}").apply { isDaemon = true }
    })

    @Volatile
    private var server: ServerSocket? = null

    @Volatile
    private var upstream: Upstream? = null

    @Volatile
    var port: Int = 0
        private set

    private data class Upstream(val host: String, val port: Int, val auth: String?)

    @Synchronized
    fun start(context: Context): Int {
        val cfg = ProxySettings.read(context)
        if (!cfg.usable) {
            stopLocked()
            return 0
        }
        val auth = if (cfg.user.isNotEmpty()) {
            "Basic " + Base64.encodeToString(
                "${cfg.user}:${cfg.password}".toByteArray(Charsets.UTF_8),
                Base64.NO_WRAP,
            )
        } else {
            null
        }
        val desired = Upstream(cfg.host, cfg.port, auth)
        val existing = server
        if (existing != null && !existing.isClosed && upstream == desired && port > 0) {
            return port
        }

        stopLocked()
        return try {
            val socket = ServerSocket()
            socket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 50)
            server = socket
            upstream = desired
            port = socket.localPort
            pool.execute { acceptLoop(socket, desired) }
            Log.i(TAG, "Local proxy 127.0.0.1:$port -> ${cfg.host}:${cfg.port}")
            port
        } catch (t: Throwable) {
            Log.e(TAG, "Local proxy start failed", t)
            port = 0
            0
        }
    }

    @Synchronized
    fun stop() = stopLocked()

    private fun stopLocked() {
        try {
            server?.close()
        } catch (_: Throwable) {
        }
        server = null
        upstream = null
        port = 0
    }

    /** The Java proxy for URL.openConnection, or NO_PROXY when the local listener is off. */
    fun javaProxy(): Proxy {
        val p = port
        return if (p > 0) Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", p)) else Proxy.NO_PROXY
    }

    private fun acceptLoop(socket: ServerSocket, up: Upstream) {
        while (!socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (_: Throwable) {
                break
            }
            pool.execute { handle(client, up) }
        }
    }

    private fun handle(client: Socket, up: Upstream) {
        var upSocket: Socket? = null
        try {
            client.soTimeout = 30_000
            val cin = BufferedInputStream(client.getInputStream())
            val cout = client.getOutputStream()
            val head = readHead(cin) ?: return
            val lines = head.split("\r\n")
            val requestLine = lines.firstOrNull() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 3) return
            val method = parts[0]
            val target = parts[1]

            if (method.equals("CONNECT", ignoreCase = true)) {
                upSocket = connect(up)
                val uout = upSocket.getOutputStream()
                val uin = BufferedInputStream(upSocket.getInputStream())
                val sb = StringBuilder()
                sb.append("CONNECT ").append(target).append(" HTTP/1.1\r\n")
                sb.append("Host: ").append(target).append("\r\n")
                up.auth?.let { sb.append("Proxy-Authorization: $it\r\n") }
                sb.append("\r\n")
                uout.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
                uout.flush()
                val resp = readHead(uin) ?: return
                if (!resp.startsWith("HTTP/1.1 200") && !resp.startsWith("HTTP/1.0 200")) {
                    cout.write((resp + "\r\n\r\n").toByteArray(Charsets.ISO_8859_1))
                    cout.flush()
                    return
                }
                cout.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                cout.flush()
                client.soTimeout = 0
                upSocket.soTimeout = 0
                val upstreamSocket = upSocket
                val upTask = pool.submit {
                    pump(cin, uout)
                    runCatching { upstreamSocket.shutdownOutput() }
                }
                pump(uin, cout)
                runCatching { client.shutdownOutput() }
                runCatching { upTask.get(500, java.util.concurrent.TimeUnit.MILLISECONDS) }
                upTask.cancel(true)
            } else {
                // Plain HTTP through an HTTP proxy: keep the absolute-form request line and add auth.
                upSocket = connect(up)
                val uout = upSocket.getOutputStream()
                val uin = BufferedInputStream(upSocket.getInputStream())
                val firstLine = if (target.startsWith("/")) {
                    val host = lines.drop(1)
                        .firstOrNull { it.lowercase().startsWith("host:") }
                        ?.substringAfter(":")?.trim()
                    if (host != null) "$method http://$host$target ${parts[2]}" else requestLine
                } else {
                    requestLine
                }
                val sb = StringBuilder()
                sb.append(firstLine).append("\r\n")
                for (i in 1 until lines.size) {
                    val line = lines[i]
                    val lower = line.lowercase()
                    if (lower.startsWith("proxy-authorization:")) continue
                    if (lower.startsWith("proxy-connection:")) continue
                    if (lower.startsWith("connection:")) continue
                    sb.append(line).append("\r\n")
                }
                up.auth?.let { sb.append("Proxy-Authorization: $it\r\n") }
                sb.append("Connection: close\r\n\r\n")
                uout.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
                uout.flush()
                if (isChunked(lines)) {
                    forwardChunkedBody(cin, uout)
                } else {
                    val bodyLength = contentLength(lines)
                    if (bodyLength > 0) {
                        val buf = ByteArray(8192)
                        var remaining = bodyLength
                        while (remaining > 0) {
                            val n = cin.read(buf, 0, minOf(buf.size, remaining))
                            if (n <= 0) break
                            uout.write(buf, 0, n)
                            remaining -= n
                        }
                        uout.flush()
                    }
                }
                pump(uin, cout)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "proxy connection error: ${t.message}")
        } finally {
            try {
                client.close()
            } catch (_: Throwable) {
            }
            try {
                upSocket?.close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun connect(up: Upstream): Socket {
        val socket = Socket()
        socket.connect(InetSocketAddress(up.host, up.port), CONNECT_TIMEOUT_MS)
        socket.soTimeout = 0
        return socket
    }

    private fun contentLength(lines: List<String>): Int =
        lines.drop(1)
            .firstOrNull { it.lowercase().startsWith("content-length:") }
            ?.substringAfter(":")?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0

    private fun isChunked(lines: List<String>): Boolean =
        lines.drop(1).any {
            val lower = it.lowercase()
            lower.startsWith("transfer-encoding:") && lower.contains("chunked")
        }

    private fun forwardChunkedBody(input: InputStream, output: OutputStream) {
        while (true) {
            val sizeLine = readLineCrlf(input) ?: break
            output.write(sizeLine)
            output.write("\r\n".toByteArray(Charsets.ISO_8859_1))
            val hex = String(sizeLine, Charsets.ISO_8859_1).substringBefore(';').trim()
            val chunkSize = hex.toIntOrNull(16) ?: break
            if (chunkSize == 0) {
                // Forward trailing headers up to the final empty line.
                while (true) {
                    val trailer = readLineCrlf(input) ?: break
                    output.write(trailer)
                    output.write("\r\n".toByteArray(Charsets.ISO_8859_1))
                    if (trailer.isEmpty()) break
                }
                output.flush()
                break
            }
            val buf = ByteArray(8192)
            var remaining = chunkSize
            while (remaining > 0) {
                val n = input.read(buf, 0, minOf(buf.size, remaining))
                if (n <= 0) return
                output.write(buf, 0, n)
                remaining -= n
            }
            val cr = input.read()
            val lf = input.read()
            if (cr >= 0) output.write(cr)
            if (lf >= 0) output.write(lf)
            output.flush()
        }
    }

    private fun readLineCrlf(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        var prev = -1
        while (out.size() < 8192) {
            val b = input.read()
            if (b < 0) return if (out.size() == 0) null else out.toByteArray()
            if (prev == 13 && b == 10) {
                val bytes = out.toByteArray()
                return bytes.copyOf(bytes.size - 1)
            }
            out.write(b)
            prev = b
        }
        return out.toByteArray()
    }

    /** Reads request/response headers up to the blank line and returns them without the final CRLFCRLF. */
    private fun readHead(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        var state = 0
        while (out.size() < 65_536) {
            val b = input.read()
            if (b < 0) return if (out.size() == 0) null else String(out.toByteArray(), Charsets.ISO_8859_1)
            out.write(b)
            state = when (state) {
                0 -> if (b == 13) 1 else 0
                1 -> if (b == 10) 2 else if (b == 13) 1 else 0
                2 -> if (b == 13) 3 else 0
                3 -> if (b == 10) {
                    val text = String(out.toByteArray(), Charsets.ISO_8859_1)
                    return text.dropLast(4)
                } else if (b == 13) 1 else 0
                else -> 0
            }
        }
        return null
    }

    private fun pump(input: InputStream, output: OutputStream) {
        try {
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                output.write(buf, 0, n)
                output.flush()
            }
        } catch (_: Throwable) {
        }
    }
}

/** Points WebView at the local proxy (or clears the override when no proxy is configured). */
object WebViewProxy {
    private const val TAG = SiteConfig.LOG_TAG

    fun apply() {
        try {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                Log.w(TAG, "WebView does not support PROXY_OVERRIDE")
                return
            }
            val executor = Executor { it.run() }
            val controller = ProxyController.getInstance()
            val p = LocalProxy.port
            if (p > 0) {
                val config = ProxyConfig.Builder()
                    .addProxyRule("127.0.0.1:$p")
                    .build()
                controller.setProxyOverride(config, executor) {
                    Log.i(TAG, "WebView proxy set to 127.0.0.1:$p")
                }
            } else {
                controller.clearProxyOverride(executor) {
                    Log.i(TAG, "WebView proxy cleared")
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "WebView proxy setup failed", t)
        }
    }
}

/** Tests the upstream HTTP proxy by opening a CONNECT tunnel to www.google.com:443. */
object ProxyTester {
    fun test(host: String, port: Int, user: String, password: String, callback: (Boolean, String) -> Unit) {
        Thread({
            var socket: Socket? = null
            try {
                socket = Socket()
                socket.connect(InetSocketAddress(host, port), 8000)
                socket.soTimeout = 8000
                val auth = if (user.isNotEmpty()) {
                    "Proxy-Authorization: Basic " + Base64.encodeToString(
                        "$user:$password".toByteArray(Charsets.UTF_8), Base64.NO_WRAP
                    ) + "\r\n"
                } else {
                    ""
                }
                val req = "CONNECT www.google.com:443 HTTP/1.1\r\nHost: www.google.com:443\r\n$auth\r\n"
                socket.getOutputStream().write(req.toByteArray(Charsets.ISO_8859_1))
                socket.getOutputStream().flush()
                val line = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1).readLine().orEmpty()
                val ok = line.contains(" 200")
                callback(ok, line)
            } catch (t: Throwable) {
                callback(false, t.message ?: t.javaClass.simpleName)
            } finally {
                try { socket?.close() } catch (_: Throwable) {}
            }
        }, "webmini-proxy-test").apply { isDaemon = true }.start()
    }
}
