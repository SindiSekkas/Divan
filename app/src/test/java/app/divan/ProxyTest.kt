package app.divan

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import kotlin.concurrent.thread

class ProxyTest {
    @Test
    fun parse() {
        assertEquals(Upstream(true, "h.com", 1080, "u", "p@ss"), Upstream.parse("socks5://u:p%40ss@h.com:1080"))
        assertEquals(Upstream(true, "1.2.3.4", 1080, "", ""), Upstream.parse(" 1.2.3.4 "))
        assertEquals(Upstream(false, "h.com", 3128, "", ""), Upstream.parse("http://h.com:3128"))
        assertNull(Upstream.parse("https://h.com")) // TLS to the proxy isn't supported
        assertNull(Upstream.parse("ftp://h.com"))
        assertEquals("socks5://u@h.com:1080", Upstream.parse("socks5://u:secret@h.com")!!.label) // password never shown
    }

    /** Serves one connection on a throwaway local port with [server]; any mismatch there breaks the client side. */
    private fun fake(server: (Socket) -> Unit): Int {
        val ss = ServerSocket(0)
        thread { ss.accept().use(server); ss.close() }
        return ss.localPort
    }

    @Test
    fun socks5WithLogin() {
        val port = fake { s ->
            val i = DataInputStream(s.getInputStream())
            val o = s.getOutputStream()
            assertArrayEquals(byteArrayOf(5, 2, 0, 2), ByteArray(4).also(i::readFully))
            o.write(byteArrayOf(5, 2))
            assertEquals(1, i.read())
            val u = ByteArray(i.read()).also(i::readFully)
            val p = ByteArray(i.read()).also(i::readFully)
            assertEquals("u:p", "${String(u)}:${String(p)}")
            o.write(byteArrayOf(1, 0))
            val req = ByteArray(5).also(i::readFully) // 5 1 0 3 len
            val host = ByteArray(req[4].toInt()).also(i::readFully)
            assertEquals("example.com:443", "${String(host)}:${i.readUnsignedShort()}")
            o.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
            o.write("hello".toByteArray()) // tunnel bytes right after the reply must reach the caller intact
        }
        Upstream(true, "127.0.0.1", port, "u", "p").open("example.com", 443).use {
            assertEquals("hello", String(it.getInputStream().readNBytes(5)))
        }
    }

    @Test
    fun httpConnectWrongLogin() {
        val port = fake { s ->
            val head = readHead(s.getInputStream())!!
            assertTrue(head.startsWith("CONNECT example.com:443 HTTP/1.1"))
            assertTrue(head.contains("Proxy-Authorization: Basic " + Base64.getEncoder().encodeToString("u:bad".toByteArray())))
            s.getOutputStream().write("HTTP/1.1 407 Proxy Authentication Required\r\n\r\n".toByteArray())
        }
        val e = runCatching { Upstream(false, "127.0.0.1", port, "u", "bad").open("example.com", 443) }.exceptionOrNull()
        assertEquals(R.string.proxy_bad_login, (e as ProxyError).res)
    }
}
