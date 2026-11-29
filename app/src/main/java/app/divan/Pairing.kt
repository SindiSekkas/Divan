package app.divan

import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Who may drive the TV. The QR link carries [key] (kept by the phone afterwards);
 * the 4-digit [code] is for typing by hand and stops working after 5 misses until the app restarts.
 */
class Pairing(val key: String, val code: String) {
    private var misses = 0

    @Synchronized
    fun check(k: String?, c: String?): Boolean {
        if (k != null && MessageDigest.isEqual(k.toByteArray(), key.toByteArray())) return true
        if (c == null || misses >= 5) return false
        if (c == code) return true
        misses++
        return false
    }

    companion object {
        private val rnd = SecureRandom()
        fun newKey(): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(18).also(rnd::nextBytes))
        fun newCode(): String = "%04d".format(rnd.nextInt(10_000))
    }
}

private const val SEARCH = "https://www.google.com/search?q="
private val withScheme = Regex("^https?://", RegexOption.IGNORE_CASE)
private val bareHost = Regex("^[^\\s/:]+(\\.[^\\s/:.]+)+(:\\d+)?(/\\S*)?$")

/** What the phone sent → something safe to load: http(s) as is, a bare domain → https, anything else → search. */
fun toUrl(input: String): String {
    val s = input.trim()
    return when {
        withScheme.containsMatchIn(s) -> s
        bareHost.matches(s) -> "https://$s"
        else -> SEARCH + URLEncoder.encode(s, "UTF-8")
    }
}
