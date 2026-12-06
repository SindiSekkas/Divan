package app.divan

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/** A proxy failure the user gets to read: string resource [res] with [args]. */
class ProxyError(val res: Int, vararg val args: Any) : java.io.IOException()

private fun fail(res: Int, vararg args: Any): Nothing = throw ProxyError(res, *args)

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

/** An outside SOCKS5 or HTTP proxy all of divan's page traffic goes through (the "VPN without a VPN"). */
data class Upstream(val socks: Boolean, val host: String, val port: Int, val user: String, val pass: String) {
    /** What we show on the phone: no password. */
    val label get() = "${if (socks) "socks5" else "http"}://${if (user.isNotEmpty()) "$user@" else ""}$host:$port"

    /** A TCP tunnel to host:port through this proxy. The proxy resolves the name, so DNS doesn't leak around it. */
    fun open(host: String, port: Int): Socket {
        val s = Socket()
        try {
            s.connect(InetSocketAddress(this.host, this.port), 10_000)
            s.tcpNoDelay = true
            s.soTimeout = 15_000
            if (socks) socks5(s, host, port) else connect(s, host, port)
            s.soTimeout = 0
            return s
        } catch (e: Exception) {
            runCatching { s.close() }
            throw e
        }
    }

    private fun socks5(s: Socket, host: String, port: Int) {
        val o = s.getOutputStream()
        val i = DataInputStream(s.getInputStream()) // unbuffered: nothing past the handshake gets swallowed
        o.write(if (user.isNotEmpty()) byteArrayOf(5, 2, 0, 2) else byteArrayOf(5, 1, 0))
        if (i.readUnsignedByte() != 5) fail(R.string.proxy_not_socks)
        when (i.readUnsignedByte()) {
            0 -> {}
            2 -> {
                val u = user.toByteArray()
                val p = pass.toByteArray()
                o.write(byteArrayOf(1, u.size.toByte()) + u + byteArrayOf(p.size.toByte()) + p)
                i.readUnsignedByte()
                if (i.readUnsignedByte() != 0) fail(R.string.proxy_bad_login)
            }
            else -> fail(R.string.proxy_needs_login)
        }
        val h = host.toByteArray()
        o.write(byteArrayOf(5, 1, 0, 3, h.size.toByte()) + h + byteArrayOf((port shr 8).toByte(), port.toByte()))
        if (i.readUnsignedByte() != 5) fail(R.string.proxy_odd_reply)
        val rep = i.readUnsignedByte()
        i.readUnsignedByte()
        val addr = when (i.readUnsignedByte()) { 1 -> 4; 4 -> 16; 3 -> i.readUnsignedByte(); else -> fail(R.string.proxy_odd_reply) }
        i.readFully(ByteArray(addr + 2))
        if (rep != 0) fail(R.string.proxy_no_route, host, rep)
    }

    private fun connect(s: Socket, host: String, port: Int) {
        val target = if (':' in host) "[$host]:$port" else "$host:$port"
        s.getOutputStream().write("CONNECT $target HTTP/1.1\r\nHost: $target\r\n${authHeader()}\r\n".toByteArray())
        val head = readHead(s.getInputStream()) ?: fail(R.string.proxy_closed)
        val status = head.lineSequence().first()
        when (status.split(' ').getOrNull(1)) {
            "200" -> {}
            "407" -> fail(R.string.proxy_bad_login)
            else -> fail(R.string.proxy_replied, status)
        }
    }

    fun authHeader() =
        if (user.isEmpty()) "" else "Proxy-Authorization: Basic ${Base64.getEncoder().encodeToString("$user:$pass".toByteArray())}\r\n"

    companion object {
        /** "socks5://user:pass@host:1080", "http://host:3128", or just "host:1080" (SOCKS5). */
        fun parse(input: String): Upstream? {
            val s = input.trim().let { if ("://" in it) it else "socks5://$it" }
            val u = runCatching { URI(s) }.getOrNull() ?: return null
            val socks = when (u.scheme?.lowercase()) {
                "socks5", "socks5h", "socks" -> true
                "http" -> false
                else -> return null
            }
            val host = u.host?.removePrefix("[")?.removeSuffix("]") ?: return null
            val port = if (u.port > 0) u.port else if (socks) 1080 else 8080
            val info = u.rawUserInfo?.split(":", limit = 2)?.map { URLDecoder.decode(it, "UTF-8") }
            return Upstream(socks, host, port, info?.getOrNull(0).orEmpty(), info?.getOrNull(1).orEmpty())
        }
    }
}

/**
 * HTTP proxy on 127.0.0.1 that the WebView is pointed at. Every connection then goes either through [upstream]
 * (when set — and never around it), or straight out with names resolved by [resolve] (own DNS).
 * HTTPS goes through CONNECT tunnels untouched; plain HTTP is forwarded one request per connection.
 */
class LocalProxy(private val resolve: (String) -> List<InetAddress>) {
    @Volatile var upstream: Upstream? = null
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
            val up = dial(host, port) ?: return out.write(BAD_GATEWAY)
            out.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
            out.flush()
            return pipe(client, inp, up)
        }
        val uri = runCatching { URI(target) }.getOrNull() ?: return out.write(BAD_GATEWAY)
        val host = uri.host ?: return out.write(BAD_GATEWAY)
        val headers = lines.drop(1).filter {
            it.isNotEmpty() && !it.startsWith("Proxy-", true) && !it.startsWith("Connection:", true)
        }.joinToString("") { "$it\r\n" }
        val u = upstream
        val (up, req) = if (u != null && !u.socks) {
            // an HTTP upstream takes the request as is (many refuse CONNECT to port 80)
            val s = runCatching { Socket().apply { connect(InetSocketAddress(u.host, u.port), 10_000) } }.getOrNull()
            s to "$method $target $version\r\n$headers${u.authHeader()}Connection: close\r\n\r\n"
        } else {
            val path = (uri.rawPath?.ifEmpty { null } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
            dial(host, if (uri.port > 0) uri.port else 80) to "$method $path $version\r\n${headers}Connection: close\r\n\r\n"
        }
        if (up == null) return out.write(BAD_GATEWAY)
        up.getOutputStream().write(req.toByteArray(Charsets.ISO_8859_1))
        pipe(client, inp, up)
    }

    private fun dial(host: String, port: Int): Socket? {
        val u = upstream ?: return direct(host, port)
        return runCatching { u.open(host, port) }.getOrNull() // no fallback to direct: that would leak around the proxy
    }

    private fun direct(host: String, port: Int): Socket? {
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

    private fun hostPort(target: String): Pair<String, Int> {
        val i = target.lastIndexOf(':')
        val host = target.substring(0, i).removePrefix("[").removeSuffix("]")
        return host to target.substring(i + 1).toInt()
    }

    private companion object {
        val BAD_GATEWAY = "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()
    }
}

/** Reads an HTTP head byte by byte (so nothing after it is consumed), without the final blank line. */
fun readHead(inp: InputStream): String? {
    val b = StringBuilder()
    while (b.length < 65_536) {
        val c = inp.read()
        if (c < 0) return null
        b.append(c.toChar())
        if (b.endsWith("\r\n\r\n")) return b.substring(0, b.length - 4)
    }
    return null
}
