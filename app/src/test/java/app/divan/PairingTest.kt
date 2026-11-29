package app.divan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingTest {
    private val search = "https://www.google.com/search?q="

    @Test
    fun urls() {
        assertEquals("https://ya.ru", toUrl(" ya.ru "))
        assertEquals("https://кц.рф/путь", toUrl("кц.рф/путь"))
        assertEquals("http://a.b/c?d=1", toUrl("http://a.b/c?d=1"))
        assertTrue(toUrl("котики смешные").startsWith(search))
        // nothing but http(s) may reach the WebView
        assertTrue(toUrl("javascript:alert(1)").startsWith(search))
        assertTrue(toUrl("file:///etc/hosts").startsWith(search))
        assertTrue(toUrl("intent://x#Intent;end").startsWith(search))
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
    }
}
