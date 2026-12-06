package app.divan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// parseRelease itself runs on org.json, which is only a stub in JVM tests; the emulator run covers it.
class UpdateTest {
    private val r = Release(5, "0.5.0", "https://example.org/divan_0.5.0.apk", listOf("Faster"), listOf("Быстрее"))
    private val now = 1_000_000_000_000L
    private val hour = 3600_000L

    @Test
    fun offered() {
        assertTrue(offered(r, 4, 0, 0, now)) // newer
        assertFalse(offered(r, 5, 0, 0, now)) // the one running
        assertFalse(offered(r, 6, 0, 0, now)) // older than the one running
        assertFalse(offered(null, 4, 0, 0, now)) // nothing found
        assertFalse(offered(r, 4, 5, now - 23 * hour, now)) // "Later" on this version today
        assertTrue(offered(r, 4, 5, now - 25 * hour, now)) // … asks again the next day
        assertTrue(offered(r, 4, 4, now - hour, now)) // "Later" was for an older version
    }

    @Test
    fun changes() {
        assertEquals(listOf("Быстрее"), r.changes("ru"))
        assertEquals(listOf("Faster"), r.changes("en"))
        assertEquals(listOf("Faster"), r.copy(changesRu = emptyList()).changes("ru")) // no Russian notes: English ones
    }
}
