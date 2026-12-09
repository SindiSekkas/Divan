package app.divan

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

private const val DAY = 24 * 3600_000L

/** A release as divan.json describes it. The release build writes that file next to the APK (app/build.gradle.kts). */
data class Release(val code: Int, val name: String, val apk: String, val changes: List<String>, val changesRu: List<String>) {
    fun changes(lang: String) = if (lang == "ru" && changesRu.isNotEmpty()) changesRu else changes
}

/** null when [json] isn't a usable divan.json. */
fun parseRelease(json: String?): Release? = runCatching {
    val o = JSONObject(json!!)
    fun list(k: String) = o.optJSONArray(k)?.let { a -> List(a.length(), a::getString) }.orEmpty()
    Release(o.getInt("versionCode"), o.getString("versionName"), o.getString("apk"), list("changelog"), list("changelog_ru"))
}.getOrNull()

/** Home offers [r] when it is newer than [current] and wasn't put off with "Later" ([laterCode] at [laterAt]) within a day. */
fun offered(r: Release?, current: Int, laterCode: Int, laterAt: Long, now: Long) =
    r != null && r.code > current && !(r.code == laterCode && now - laterAt < DAY)

const val APK_MIME = "application/vnd.android.package-archive"

private fun get(url: String) = (URL(url).openConnection() as HttpURLConnection).apply { // follows redirects
    connectTimeout = 10_000
    readTimeout = 20_000
}

/** Writes the response into [file]. [progress] hears each new whole percent, when the size is known. */
fun HttpURLConnection.saveTo(file: File, progress: (Int) -> Unit) {
    if (responseCode !in 200..299) throw IOException("HTTP $responseCode") // a redirect it won't follow (http → https)
    val total = contentLengthLong
    inputStream.use { inp ->
        file.outputStream().use { out ->
            val buf = ByteArray(65_536)
            var done = 0L
            var shown = 0
            while (true) {
                val n = inp.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                done += n
                val p = if (total > 0) (done * 100 / total).toInt() else 0
                if (p != shown) { shown = p; progress(p) }
            }
        }
    }
}

/** Hands [apk] to the system installer. false: divan may not install apps yet, so Android's switch for that opens. */
fun Activity.installApk(apk: File): Boolean {
    if (!packageManager.canRequestPackageInstalls()) {
        // a system toast: it shows over the settings screen, where the reason is needed
        Toast.makeText(this, R.string.install_allow, Toast.LENGTH_LONG).show()
        runCatching { startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))) }
        return false
    }
    startActivity(Intent(Intent.ACTION_VIEW)
        .setDataAndType(FileProvider.getUriForFile(this, "$packageName.files", apk), APK_MIME)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    return true
}

/**
 * Updates from GitHub releases: the check (on start at most once a day, or from Settings → About), the offer on home,
 * the download into the cache and the system installer. [changed] runs on the main thread whenever [json] changes.
 */
class Updates(private val act: Activity, private val prefs: SharedPreferences, private val changed: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val apk = File(act.cacheDir, "update.apk")
    private var release = parseRelease(prefs.getString("upd.json", null)) // the last one found: the offer outlives a restart
    private var state = "" // checking, latest, failed (a check from Settings); downloading, allow, broken (updating)
    private var progress = 0
    private val newer get() = release?.takeIf { it.code > BuildConfig.VERSION_CODE }

    /** What home.html and settings.html draw, as their state's "update". */
    fun json(): JSONObject = JSONObject().put("state", state).put("progress", progress).apply {
        val r = newer ?: return@apply
        put("version", r.name).put("changes", JSONArray(r.changes(act.getString(R.string.lang))))
        put("offer", offered(r, BuildConfig.VERSION_CODE, prefs.getInt("upd.later", 0), prefs.getLong("upd.laterAt", 0), System.currentTimeMillis()))
    }

    /** [manual]: from Settings, which shows how it went. The one on start stays quiet and runs at most once a day. */
    fun check(manual: Boolean) {
        if (state == "checking" || state == "downloading") return
        if (!manual && System.currentTimeMillis() - prefs.getLong("upd.checked", 0) < DAY) return
        if (manual) set("checking")
        thread {
            val text = runCatching { get(BuildConfig.UPDATE_URL).inputStream.use { it.readBytes().decodeToString() } }.getOrNull()
            val r = parseRelease(text)
            main.post {
                if (r != null) {
                    release = r
                    prefs.edit().putString("upd.json", text).putLong("upd.checked", System.currentTimeMillis()).apply()
                }
                if (manual) set(if (r == null) "failed" else if (newer == null) "latest" else "") else if (r != null) set()
            }
        }
    }

    fun later() {
        val r = newer ?: return
        prefs.edit().putInt("upd.later", r.code).putLong("upd.laterAt", System.currentTimeMillis()).apply()
        set()
    }

    /** Update: download the APK (unless it's already here), make sure it's a newer divan, hand it to the system installer. */
    fun install() {
        val r = newer ?: return
        if (state == "downloading") return
        if (ready(r)) return installNow()
        set("downloading", 0)
        thread {
            runCatching { get(r.apk).saveTo(apk) { p -> main.post { set("downloading", p) } } }
            main.post { if (ready(r)) installNow() else set("broken") }
        }
    }

    /** Back from "Install unknown apps": carry on once divan may install. */
    fun resumed() {
        if (state == "allow" && act.packageManager.canRequestPackageInstalls()) install()
    }

    private fun ready(r: Release) = act.packageManager.getPackageArchiveInfo(apk.path, 0)
        ?.let { it.packageName == act.packageName && it.longVersionCode >= r.code } == true

    private fun installNow() = set(if (act.installApk(apk)) "" else "allow")

    // ponytail: the state lives with the activity, so a language change mid-download drops the progress;
    // the APK still lands in the cache and the next Update installs it from there.
    private fun set(s: String = state, p: Int = progress) {
        state = s
        progress = p
        if (!act.isDestroyed) changed()
    }
}
