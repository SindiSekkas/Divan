package app.divan

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.NumberFormat
import java.util.Base64
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Subtitle size ("subs") → the scale of a video's own subtitles (inject.js). */
val SUBS = mapOf("m" to 1.0, "l" to 1.4, "xl" to 1.8)

/** Settings the phone and the TV pages may change, with their defaults. */
val DEFAULTS: Map<String, Any> = linkedMapOf(
    "search" to "google", "startup" to "home", "showRecent" to true, "history" to true, "popups" to true,
    "arrows" to "cursor", "cursorSpeed" to 3, "tvKeyboard" to "nophone", "videoPrompt" to true, "hints" to true,
    "welcomed" to false, "lang" to "system", "darkSites" to false, "subs" to "m",
)
private val CHOICES = mapOf(
    "search" to SEARCH.keys, "startup" to setOf("home", "last"), "arrows" to setOf("cursor", "scroll"),
    "tvKeyboard" to setOf("nophone", "always", "never"), "lang" to setOf("system", "en", "ru"), "subs" to SUBS.keys,
)

/** The value to store for setting [k], or null when there is no such setting or [v] doesn't fit it. */
fun setting(k: String, v: Any?): Any? = when (DEFAULTS[k]) {
    is Boolean -> v as? Boolean
    is Int -> (v as? Number)?.toInt()?.takeIf { it in 1..5 }
    is String -> (v as? String)?.takeIf { it in CHOICES[k].orEmpty() }
    else -> null
}

/** cursorSpeed 1..5 → multiplier for the cursor's moves. */
fun cursorGain(speed: Int) = floatArrayOf(0.6f, 0.8f, 1f, 1.3f, 1.7f)[speed.coerceIn(1, 5) - 1]

/** What the phones list shows: "iPhone", "iPad", "Android · Chrome" … from the WebSocket handshake's User-Agent;
 *  "" when it's no telling (the pages then say "Phone" in their language). */
fun phoneName(ua: String?): String {
    val u = ua.orEmpty()
    val device = when {
        "iPad" in u -> return "iPad"
        "iPhone" in u -> return "iPhone"
        "Android" in u -> "Android"
        "Macintosh" in u -> "Mac"
        "Windows" in u -> "Windows"
        "Linux" in u -> "Linux"
        else -> return ""
    }
    val browser = when {
        "YaBrowser" in u -> "Yandex Browser"
        "SamsungBrowser" in u -> "Samsung Internet"
        "Firefox" in u -> "Firefox"
        "OPR/" in u -> "Opera"
        "Edg" in u -> "Edge"
        "Chrome" in u -> "Chrome"
        "Safari" in u -> "Safari"
        else -> return device
    }
    return "$device · $browser"
}

/** Video height → "1080p", "4K"; 0 → "". */
fun quality(h: Int) = when {
    h >= 2000 -> "4K"
    h > 0 -> "${h}p"
    else -> ""
}

private val RATES = listOf(1.0, 1.25, 1.5, 2.0, 0.75)
fun nextRate(r: Double) = RATES[(RATES.indexOfFirst { abs(it - r) < 0.01 } + 1) % RATES.size]
/** How far one press of left/right moves along a [dur]-second timeline: 10 s, growing while the key is held
 *  ([repeat] = the key's repeat count), up to 1/40 of the video per step. */
fun seekStep(repeat: Int, dur: Double) = minOf(10.0 * (1 + repeat / 3.0), maxOf(10.0, dur / 40))

/** 1.25 → "1.25×" ("1,25×" in Russian). */
fun rateLabel(r: Double, locale: Locale = Locale.getDefault()) = NumberFormat.getNumberInstance(locale).format(r) + "×"

private val ZOOMS = listOf(0.5, 0.67, 0.75, 0.8, 0.9, 1.0, 1.1, 1.25, 1.5, 1.75, 2.0)
/** One step of the page zoom from [z] in direction [d] (−1 / +1). */
fun zoomStep(z: Double, d: Int): Double {
    val i = ZOOMS.indices.minBy { abs(ZOOMS[it] - z) }
    return ZOOMS[(i + d).coerceIn(0, ZOOMS.size - 1)]
}

/** The "Continue" card's lime [bar] and the numbers its note is made of (home.html words it): minutes [left] in a
 *  video, or the percent of a page [read]. 0 = not that kind of note. */
data class Progress(val left: Int = 0, val read: Int = 0, val bar: Double? = null)

fun progress(time: Double, dur: Double, read: Double): Progress = when {
    dur > 60 && time > 5 -> Progress(left = ((dur - time) / 60).roundToInt().coerceAtLeast(1), bar = (time / dur).coerceIn(0.0, 1.0))
    read >= 0.02 -> Progress(read = (read * 100).roundToInt(), bar = read.coerceIn(0.0, 1.0))
    else -> Progress()
}

/** "Continue" on a video saved at [savedTime] of [savedDur]: where to seek the one now playing ([dur], at [time]).
 *  null: not that video (an ad before it?), keep waiting. 0: that video, but leave it be: the site picked it up itself,
 *  or it was saved near the start or the end. */
fun resumeTime(dur: Double, time: Double, savedTime: Double, savedDur: Double): Double? = when {
    abs(dur - savedDur) > 2 -> null
    time < 5 && savedTime > 30 && savedTime < savedDur - 30 -> savedTime
    else -> 0.0
}

fun hostOf(url: String?) = url?.let { Uri.parse(it).host?.removePrefix("www.") } ?: ""

private fun same(a: String, b: String) = a.trimEnd('/') == b.trimEnd('/')

private const val MAX_FAVS = 12
private const val MAX_RECENT = 6

/** What divan keeps on the TV: settings, favourites, recent pages with their thumbnails and progress, zoom per site. */
class Store(private val ctx: Context) {
    val prefs: SharedPreferences = ctx.getSharedPreferences("divan", Context.MODE_PRIVATE)
    private val thumbs = File(ctx.filesDir, "thumbs").apply { mkdirs() }
    private val thumbData = HashMap<String, String>()
    private val favs = prefs.getString("favs", null)?.let(::JSONArray) ?: JSONArray(listOf(
        "https://www.youtube.com" to "YouTube", "https://www.twitch.tv" to "Twitch", "https://megogo.net" to "MEGOGO",
        "https://www.wikipedia.org" to ctx.getString(R.string.wikipedia),
    ).map { (u, t) -> JSONObject().put("u", u).put("t", t) })
    private var recent = JSONArray(prefs.getString("recent", "[]"))
    private val zooms = JSONObject(prefs.getString("zoom", "{}")!!)
    private var savedAt = 0L

    // --- settings

    /** A stored value that is no longer valid (say, a search engine divan dropped) reads as the default. */
    operator fun get(k: String): Any {
        val d = DEFAULTS.getValue(k)
        val v = runCatching {
            when (d) {
                is Boolean -> prefs.getBoolean("s.$k", d)
                is Int -> prefs.getInt("s.$k", d)
                else -> prefs.getString("s.$k", d as String)
            }
        }.getOrNull()
        return setting(k, v) ?: d
    }

    fun on(k: String) = get(k) as Boolean
    fun str(k: String) = get(k) as String
    fun int(k: String) = get(k) as Int

    /** false when [k] isn't a setting or [v] doesn't fit it. */
    fun set(k: String, v: Any?): Boolean {
        val ok = setting(k, v) ?: return false
        prefs.edit().apply {
            when (ok) {
                is Boolean -> putBoolean("s.$k", ok)
                is Int -> putInt("s.$k", ok)
                is String -> putString("s.$k", ok)
            }
        }.apply()
        return true
    }

    fun settings() = JSONObject().apply { DEFAULTS.keys.forEach { put(it, this@Store[it]) } }

    // --- favourites

    fun favList() = JSONArray().apply {
        for (i in 0 until favs.length()) {
            val o = favs.getJSONObject(i)
            put(JSONObject().put("u", o.getString("u")).put("t", o.getString("t")).put("host", hostOf(o.getString("u"))))
        }
    }

    fun isFav(url: String?) = url != null && favAt(url) >= 0
    private fun favAt(url: String) = (0 until favs.length()).firstOrNull { same(favs.getJSONObject(it).getString("u"), url) } ?: -1

    /** (ok, what to tell the user) */
    fun addFav(url: String, title: String): Pair<Boolean, String> {
        if (favAt(url) >= 0) return false to ctx.getString(R.string.fav_exists)
        if (favs.length() >= MAX_FAVS) return false to ctx.getString(R.string.fav_full, MAX_FAVS)
        favs.put(JSONObject().put("u", url).put("t", title))
        saveFavs()
        return true to ctx.getString(R.string.fav_added)
    }

    fun removeFav(url: String) = removeFav(favAt(url))
    fun removeFav(i: Int) {
        if (i !in 0 until favs.length()) return
        favs.remove(i)
        saveFavs()
    }

    fun moveFav(i: Int, d: Int) {
        val j = i + d
        if (i !in 0 until favs.length() || j !in 0 until favs.length()) return
        val a = favs.get(i)
        favs.put(i, favs.get(j)).put(j, a)
        saveFavs()
    }

    private fun saveFavs() = prefs.edit().putString("favs", favs.toString()).apply()

    // --- recent pages

    fun lastPage(): String? = recent.optJSONObject(0)?.optString("u")?.ifEmpty { null }

    /** For the phone: [{u,t,host}]. */
    fun recentList() = JSONArray().apply {
        for (i in 0 until recent.length()) {
            val o = recent.getJSONObject(i)
            put(JSONObject().put("u", o.getString("u")).put("t", o.optString("t")).put("host", hostOf(o.getString("u"))))
        }
    }

    /** For the TV home: [{u,t,host,thumb,left,read,progress}]. */
    fun recentCards() = JSONArray().apply {
        for (i in 0 until recent.length()) {
            val o = recent.getJSONObject(i)
            val u = o.getString("u")
            val p = progress(o.optDouble("vt", 0.0), o.optDouble("vd", 0.0), o.optDouble("rp", 0.0))
            put(JSONObject().put("u", u).put("t", o.optString("t")).put("host", hostOf(u)).put("thumb", thumb(u))
                .put("left", p.left).put("read", p.read).put("progress", p.bar ?: JSONObject.NULL))
        }
    }

    /** Puts [url] first. Returns true when the list changed. */
    fun remember(url: String, title: String?): Boolean {
        val t = title?.takeIf { it.isNotBlank() } ?: url
        val i = at(url)
        val old = if (i >= 0) recent.getJSONObject(i) else null
        if (i == 0 && old?.optString("t") == t) return false
        val list = JSONArray().put((old ?: JSONObject().put("u", url)).put("t", t))
        for (k in 0 until recent.length()) if (k != i && list.length() < MAX_RECENT) list.put(recent.get(k))
        recent = list
        save(force = true)
        pruneThumbs()
        return true
    }

    /** [url]'s entry in recent pages: u, t, and where it was left (vt, vd: video time and duration; rp: read fraction). */
    fun entry(url: String): JSONObject? = at(url).takeIf { it >= 0 }?.let(recent::optJSONObject)

    fun videoProgress(url: String, time: Double, dur: Double) {
        val o = entry(url) ?: return
        o.put("vt", time).put("vd", dur)
        save()
    }

    fun readProgress(url: String, f: Double) {
        val o = entry(url) ?: return
        o.put("rp", f)
        save()
    }

    private fun at(url: String) = (0 until recent.length()).firstOrNull { recent.getJSONObject(it).getString("u") == url } ?: -1

    // ponytail: progress is written at most every 5 s; a crash loses those seconds, fine for "Continue".
    fun save(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - savedAt < 5000) return
        savedAt = now
        prefs.edit().putString("recent", recent.toString()).apply()
    }

    fun clearHistory() {
        recent = JSONArray()
        save(force = true)
        thumbs.listFiles()?.forEach { it.delete() }
        thumbData.clear()
    }

    // --- thumbnails: one small JPEG per recent page

    private fun file(url: String) = File(thumbs, Integer.toHexString(url.hashCode()) + ".jpg")

    /** Saves the picture when [url] is one of the recent pages; returns it as a data URL either way. */
    fun saveThumb(url: String, jpeg: ByteArray): String {
        val data = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(jpeg)
        if (at(url) >= 0) {
            runCatching { file(url).writeBytes(jpeg) }
            thumbData[url] = data
        }
        return data
    }

    fun thumb(url: String): String = thumbData.getOrPut(url) {
        runCatching { file(url).takeIf { it.exists() }?.readBytes() }.getOrNull()
            ?.let { "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(it) } ?: return ""
    }

    private fun pruneThumbs() {
        val keep = (0 until recent.length()).map { recent.getJSONObject(it).getString("u") }
        thumbData.keys.retainAll(keep.toSet())
        val names = keep.map { file(it).name }.toSet()
        thumbs.listFiles()?.filter { it.name !in names }?.forEach { it.delete() }
    }

    // --- VPNs, the newest first

    var vpns = loadVpns()
        private set
    /** The VPN that's on, or was last. */
    var vpnCur: String
        get() = prefs.getString("vpnCur", "")!!
        set(id) = prefs.edit().putString("vpnCur", id).apply()

    fun vpn(id: String) = vpns.firstOrNull { it.id == id }

    /** A new VPN goes first, one that's here stays in its place. */
    fun putVpn(v: SavedVpn) = saveVpns(if (vpn(v.id) == null) listOf(v) + vpns else vpns.map { if (it.id == v.id) v else it })

    fun removeVpn(id: String) = saveVpns(vpns.filter { it.id != id })

    /** What a check of VPN [id] found. */
    fun vpnChecked(id: String, r: Reach?) {
        val v = vpn(id) ?: return
        val now = System.currentTimeMillis()
        putVpn(if (r == null) v.copy(badAt = now) else v.copy(okAt = now, ms = r.ms, cc = r.cc.ifEmpty { v.cc }))
    }

    private fun saveVpns(list: List<SavedVpn>) {
        vpns = list
        prefs.edit().putString("vpns", JSONArray(list.map {
            JSONObject().put("id", it.id).put("name", it.name).put("conf", it.conf).put("user", it.user).put("pass", it.pass)
                .put("cc", it.cc).put("ms", it.ms).put("okAt", it.okAt).put("badAt", it.badAt)
        }).toString()).remove("ovpn").remove("ovpnName").remove("ovpnUser").remove("ovpnPass").apply()
    }

    private fun loadVpns(): List<SavedVpn> {
        val a = JSONArray(prefs.getString("vpns", null) ?: return oldVpn())
        return (0 until a.length()).map(a::getJSONObject).map {
            SavedVpn(it.getString("id"), it.getString("name"), it.getString("conf"), it.optString("user"), it.optString("pass"),
                it.optString("cc"), it.optInt("ms"), it.optLong("okAt"), it.optLong("badAt"))
        }
    }

    /** divan 0.4 and older kept a single VPN. */
    private fun oldVpn(): List<SavedVpn> {
        val conf = prefs.getString("ovpn", null) ?: return emptyList()
        return listOf(SavedVpn(vpnId(conf), prefs.getString("ovpnName", "")!!, conf, prefs.getString("ovpnUser", "")!!, prefs.getString("ovpnPass", "")!!))
    }

    // --- page zoom per site

    fun zoom(host: String) = zooms.optDouble(host, 1.0)

    fun setZoom(host: String, z: Double) {
        if (host.isEmpty()) return
        if (z == 1.0) zooms.remove(host) else zooms.put(host, z)
        prefs.edit().putString("zoom", zooms.toString()).apply()
    }
}
