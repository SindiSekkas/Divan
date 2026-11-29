package app.divan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingTest {
    private val search = "https://www.google.com/search?q="

    @Test
    fun urls() {
        assertEquals("https://example.org", toUrl(" example.org "))
        assertEquals("https://кц.рф/путь", toUrl("кц.рф/путь"))
        assertEquals("http://a.b/c?d=1", toUrl("http://a.b/c?d=1"))
        assertTrue(toUrl("котики смешные").startsWith(search))
        // nothing but http(s) may reach the WebView
        assertTrue(toUrl("javascript:alert(1)").startsWith(search))
        assertTrue(toUrl("file:///etc/hosts").startsWith(search))
        assertTrue(toUrl("intent://x#Intent;end").startsWith(search))
    }

    @Test
    fun searchEngines() {
        assertEquals("https://www.bing.com/search?q=%D0%BA%D0%BE%D1%82", toUrl("кот", "bing"))
        assertEquals("https://duckduckgo.com/?q=a+b", toUrl(" a b ", "ddg"))
        assertEquals(search + "a", toUrl("a", "old")) // an engine divan no longer has → Google
        assertEquals("https://example.org", toUrl("example.org", "ddg")) // addresses are never searched
        assertEquals(null, asUrl("котики смешные"))
        assertEquals("https://megogo.net", asUrl("megogo.net"))
    }

    @Test
    fun customDns() {
        assertEquals("https://1.1.1.1/dns-query", dohUrl("1.1.1.1"))
        assertEquals("https://dns.example.com/dns-query", dohUrl(" dns.example.com "))
        assertEquals("https://dns.example.com/q", dohUrl("dns.example.com/q"))
        assertEquals("https://dns.example.com/dns-query", dohUrl("https://dns.example.com/dns-query"))
        assertEquals(null, dohUrl("http://dns.example.com/dns-query")) // unencrypted is refused
        assertEquals(null, dohUrl(""))
    }

    @Test
    fun pairing() {
        val p = Pairing("secret", "1234")
        assertTrue(p.check("secret", null))
        assertFalse(p.check("nope", null))
        assertTrue(p.check(null, "1234"))
        repeat(5) { assertFalse(p.check(null, "0000")) }
        assertFalse(p.check(null, "1234")) // locked after 5 misses
        assertTrue(p.check("secret", null)) // the QR key still works
        p.renew()
        assertFalse(p.check("secret", null)) // revoked: the old key is gone
        assertTrue(p.check(p.key, null))
        assertTrue(p.check(null, p.code)) // and the misses start over
    }
}
