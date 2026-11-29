package app.divan

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.concurrent.thread

data class Preset(val name: String, val url: String, val bootstrap: List<String>)

val PRESETS = mapOf(
    "cf" to Preset("Cloudflare", "https://cloudflare-dns.com/dns-query", listOf("1.1.1.1", "1.0.0.1")),
    "ag" to Preset("AdGuard", "https://dns.adguard-dns.com/dns-query", listOf("94.140.14.14", "94.140.15.15")),
    "q9" to Preset("Quad9", "https://dns.quad9.net/dns-query", listOf("9.9.9.9", "149.112.112.112")),
)

/** What the user typed for a custom server → DoH endpoint. "1.2.3.4" and "dns.host" get the standard /dns-query path. */
fun dohUrl(input: String): String? {
    val s = input.trim()
    val u = when {
        s.isEmpty() -> return null
        s.startsWith("https://", ignoreCase = true) -> s
        s.contains("://") -> return null // plain-text DNS isn't supported, only DNS-over-HTTPS
        s.contains('/') -> "https://$s"
        else -> "https://$s/dns-query"
    }
    return runCatching { u.toHttpUrl().toString() }.getOrNull()
}

private val ipLiteral = Regex("^[\\d.]+$|:")

/** Resolves names for divan's own traffic: the system resolver, or DNS-over-HTTPS when [use] got a URL. */
class Resolver {
    @Volatile private var doh: DnsOverHttps? = null
    private val cache = ConcurrentHashMap<String, Pair<List<InetAddress>, Long>>()
    private val client by lazy { OkHttpClient() }

    fun use(url: String?, bootstrap: List<String> = emptyList()) {
        doh = url?.let {
            DnsOverHttps.Builder().client(client).url(it.toHttpUrl()).includeIPv6(false)
                .apply { if (bootstrap.isNotEmpty()) bootstrapDnsHosts(bootstrap.map(InetAddress::getByName)) }
                .build()
        }
        cache.clear()
    }

    fun lookup(host: String): List<InetAddress> {
        val d = doh
        if (d == null || ipLiteral.containsMatchIn(host)) return InetAddress.getAllByName(host).toList()
        val now = System.currentTimeMillis()
        cache[host]?.let { (addrs, until) -> if (until > now) return addrs }
        // ponytail: fixed 5-minute cache instead of record TTLs; fine for browsing, revisit if CDNs misbehave
        return d.lookup(host).also { cache[host] = it to now + 300_000 }
    }
}

/**
 * HTTP proxy on 127.0.0.1 that the WebView is pointed at, so every name it visits goes through [resolve].
 * HTTPS goes through CONNECT tunnels untouched; plain HTTP is forwarded one request per connection.
 */
class LocalProxy(private val resolve: (String) -> List<InetAddress>) {
    private val server = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
    private val pool = Executors.newCachedThreadPool()
    val port: Int get() = server.localPort

    init {
        thread(isDaemon = true, name = "divan-proxy") {
            while (!server.isClosed) {
                val c = runCatching { server.accept() }.getOrNull() ?: break
                pool.execute { runCatching { handle(c) }; runCatching { c.close() } }
            }
        }
    }

    private fun handle(client: Socket) {
        val inp = BufferedInputStream(client.getInputStream())
        val head = readHead(inp) ?: return
        val lines = head.split("\r\n")
        val (method, target, version) = lines[0].split(" ").takeIf { it.size == 3 } ?: return
        val out = client.getOutputStream()
        if (method == "CONNECT") {
            val (host, port) = hostPort(target)
            val up = connect(host, port) ?: return out.write(BAD_GATEWAY)
            out.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
            out.flush()
            pipe(client, inp, up)
        } else {
            val uri = runCatching { URI(target) }.getOrNull() ?: return out.write(BAD_GATEWAY)
            val host = uri.host ?: return out.write(BAD_GATEWAY)
            val up = connect(host, if (uri.port > 0) uri.port else 80) ?: return out.write(BAD_GATEWAY)
            val path = (uri.rawPath?.ifEmpty { null } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
            val headers = lines.drop(1).filter {
                it.isNotEmpty() && !it.startsWith("Proxy-", true) && !it.startsWith("Connection:", true)
            }
            val req = "$method $path $version\r\n" + headers.joinToString("") { "$it\r\n" } + "Connection: close\r\n\r\n"
            up.getOutputStream().write(req.toByteArray(Charsets.ISO_8859_1))
            pipe(client, inp, up)
        }
    }

    private fun connect(host: String, port: Int): Socket? {
        val addrs = runCatching { resolve(host) }.getOrNull().orEmpty().sortedBy { it.address.size } // IPv4 first
        for (a in addrs) {
            if (a.isAnyLocalAddress) continue // blocklist answers like 0.0.0.0
            val s = Socket()
            try {
                s.connect(InetSocketAddress(a, port), 10_000)
                s.tcpNoDelay = true
                return s
            } catch (_: Exception) {
                runCatching { s.close() }
            }
        }
        return null
    }

    /** Copies both ways until either side closes, then closes both. */
    private fun pipe(client: Socket, clientIn: InputStream, up: Socket) {
        val back = thread(isDaemon = true) {
            runCatching { up.getInputStream().copyTo(client.getOutputStream()) }
            runCatching { client.close() }
            runCatching { up.close() }
        }
        runCatching { clientIn.copyTo(up.getOutputStream()) }
        runCatching { up.close() }
        runCatching { client.close() }
        back.join()
    }

    private fun readHead(inp: InputStream): String? {
        val b = StringBuilder()
        while (b.length < 65_536) {
            val c = inp.read()
            if (c < 0) return null
            b.append(c.toChar())
            if (b.endsWith("\r\n\r\n")) return b.substring(0, b.length - 4)
        }
        return null
    }

    private fun hostPort(target: String): Pair<String, Int> {
        val i = target.lastIndexOf(':')
        val host = target.substring(0, i).removePrefix("[").removeSuffix("]")
        return host to target.substring(i + 1).toInt()
    }

    private companion object {
        val BAD_GATEWAY = "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()
    }
}
