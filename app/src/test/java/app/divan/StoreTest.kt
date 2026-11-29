package app.divan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StoreTest {
    @Test
    fun settings() {
        assertEquals("bing", setting("search", "bing"))
        assertNull(setting("search", "yahoo")) // not one of ours
        assertEquals(true, setting("history", true))
        assertNull(setting("history", "true")) // types must match
        assertEquals(5, setting("cursorSpeed", 5))
        assertEquals(2, setting("cursorSpeed", 2.0)) // JSON numbers may come as doubles
        assertNull(setting("cursorSpeed", 6))
        assertNull(setting("key", "x")) // only known settings, never other prefs
        assertEquals(1f, cursorGain(3))
        assertEquals(1.7f, cursorGain(9))
    }

    @Test
    fun phoneNames() {
        assertEquals("iPhone", phoneName("Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1"))
        assertEquals("iPad", phoneName("Mozilla/5.0 (iPad; CPU OS 16_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) CriOS/120.0 Mobile/15E148 Safari/604.1"))
        assertEquals("Android · Chrome", phoneName("Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"))
        assertEquals("Android · Samsung Internet", phoneName("Mozilla/5.0 (Linux; Android 14; SM-S918B) AppleWebKit/537.36 (KHTML, like Gecko) SamsungBrowser/25.0 Chrome/121.0.0.0 Mobile Safari/537.36"))
        assertEquals("Android · Яндекс Браузер", phoneName("Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 YaBrowser/24.4.0 Mobile Safari/537.36"))
        assertEquals("Android · Firefox", phoneName("Mozilla/5.0 (Android 14; Mobile; rv:133.0) Gecko/133.0 Firefox/133.0"))
        assertEquals("Телефон", phoneName(null))
    }

    @Test
    fun video() {
        assertEquals("1080p", quality(1080))
        assertEquals("4K", quality(2160))
        assertEquals("", quality(0))
        assertEquals(1.25, nextRate(1.0), 0.0)
        assertEquals(1.0, nextRate(0.75), 0.0)
        assertEquals(1.0, nextRate(3.0), 0.0) // a rate the site set itself → back to the start
        assertEquals("1,25×", rateLabel(1.25))
        assertEquals("2×", rateLabel(2.0))
    }

    @Test
    fun zoom() {
        assertEquals(1.1, zoomStep(1.0, 1), 0.0)
        assertEquals(0.9, zoomStep(1.0, -1), 0.0)
        assertEquals(2.0, zoomStep(2.0, 1), 0.0) // stays at the ends
        assertEquals(0.5, zoomStep(0.5, -1), 0.0)
    }

    @Test
    fun progress() {
        assertEquals("осталось 11 мин" to 768.0 / 1456, progressNote(768.0, 1456.0, 0.0))
        assertEquals("осталось 1 ч 5 мин", progressNote(60.0, 3960.0, 0.0).first)
        assertEquals("осталось 2 ч", progressNote(10.0, 7210.0, 0.0).first)
        assertEquals("осталось 1 мин", progressNote(1450.0, 1456.0, 0.0).first)
        assertEquals("прочитано 34%" to 0.34, progressNote(0.0, 0.0, 0.34))
        assertEquals("" to null, progressNote(2.0, 1456.0, 0.0)) // barely started
        assertEquals("" to null, progressNote(0.0, 0.0, 0.0))
    }
}
