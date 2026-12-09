package app.divan

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognizerIntent
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor
import kotlin.concurrent.thread
import kotlin.math.hypot

private const val HOME = "https://divan.home/"
private const val SETTINGS = "https://divan.home/settings"
private val TRUSTED = setOf("https://divan.home")
/** Fonts of home and settings, served at divan.home/f/<name>. Both pages are on one origin, so WebView keeps the
 *  decoded fonts in memory between them: a page switch draws its first frame in our fonts, not a system one. */
private val FONTS = mapOf("manrope" to R.font.manrope, "unbounded" to R.font.unbounded,
    "jetbrains_mono" to R.font.jetbrains_mono, "jetbrains_mono_medium" to R.font.jetbrains_mono_medium)
/** What divan's own pages may ask for. Any other page sending these is ignored. */
private val PAGE_ASKS = setOf("open", "fav", "set", "dns", "proxy", "vpn", "vpnping", "revoke", "clear", "ui", "update")
private val SECTIONS = setOf("phones", "network", "home", "control", "about")
private const val REQ_VPN = 7
private const val REQ_VOICE = 8

// ponytail: hand-tuned for a ~350 px phone pad driving a 960 dp wide TV; the "Cursor speed" setting scales them.
private const val CURSOR_GAIN = 2.2f
private const val CURSOR_ACCEL = 0.12f
private const val SCROLL_GAIN = 3f

private const val OK = KeyEvent.KEYCODE_DPAD_CENTER
private const val BACK = KeyEvent.KEYCODE_BACK
private const val MENU = KeyEvent.KEYCODE_MENU
private val OK_KEYS = setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)
private val ARROWS = setOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT)
private val MEDIA_KEYS = setOf(
    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
    KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
)
private val PHONE_KEYS = mapOf(
    "up" to KeyEvent.KEYCODE_DPAD_UP, "down" to KeyEvent.KEYCODE_DPAD_DOWN, "left" to KeyEvent.KEYCODE_DPAD_LEFT,
    "right" to KeyEvent.KEYCODE_DPAD_RIGHT, "ok" to OK, "back" to BACK, "menu" to MENU,
)

private const val LANG_MS = 300L // the language change: dissolve out, then form back in

private fun isDivan(url: String?) = url != null && (url == HOME || url.startsWith(SETTINGS))
/** Back/forward entries of divan's own pages show their data: URL, not the base URL they were loaded with. */
private fun ownEntry(url: String?) = url == null || url.startsWith("data:") || isDivan(url)

class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var store: Store
    private val prefs: SharedPreferences get() = store.prefs
    private lateinit var root: FrameLayout
    private lateinit var web: TvWebView
    private lateinit var cursor: CursorView
    private lateinit var toast: TextView
    private lateinit var loadBar: LoadBar
    private lateinit var urlPill: UrlPill
    private lateinit var rail: ScrollRail
    private lateinit var hint: HintPill
    private lateinit var card: AskCard // "Watch full screen?"
    private lateinit var vpnCard: AskCard // "Websites don't open": the VPN is on but no good
    private lateinit var mediaToast: View
    private lateinit var player: Player
    private lateinit var menu: PageMenu
    private var loadSent = -1
    private var opening = false // the phone asked to open a page and the "Opening…" toast is up
    private lateinit var pairing: Pairing
    private lateinit var updates: Updates
    private var server: RemoteServer? = null
    private val resolver = Resolver()
    private val proxy = LocalProxy(resolver::lookup)
    private var phoneNames = emptyList<String>()
    private val phones get() = phoneNames.size

    // the page's own fullscreen button
    private var fullscreen: View? = null
    private var fullscreenCb: WebChromeClient.CustomViewCallback? = null

    // what inject.js reports
    private var video: JSONObject? = null
    private var videoFrame: JavaScriptReplyProxy? = null
    private var bare = false // the page paints no background of its own (inject.js)
    private var cueFrame: JavaScriptReplyProxy? = null // the frame that has the subtitle size already
    private var inputFrame: JavaScriptReplyProxy? = null
    private var topFrame: JavaScriptReplyProxy? = null
    private var videoFull = false
    private var promptedFor = ""
    private var editable = false
    private var failed = false // the page didn't load: don't keep it in "Continue"
    private var crashedAt = -60_000L // when the page's process last died (uptime)
    private var resume: JSONObject? = null // "Continue" opened this page: where it was left (Store.entry), until used
    private var viaProxy = false // the WebView goes through the local proxy (own DNS, outside proxy), so do downloads
    private var downloading = false
    private var waitingApk: File? = null // downloaded, waiting for "Install unknown apps"
    private var navUrl = "" // where the page last went by itself (a link, a redirect): its certificate errors are ours

    private lateinit var vpn: VpnControl
    private var dnsStatus: JSONObject? = null
    private var proxyStatus: JSONObject? = null

    private var dragging = false
    private var dragDown = 0L
    private var dragX = 0f
    private var dragY = 0f
    private var lastPage = ""
    private var loads = 0 // page loads since start, for the first-visit hints
    private var section: String? = null // settings section asked for, handed to settings.html with its first state
    private var tutorial = false // home.html shows its tutorial when its first state says so
    private var settingsFromHome = false
    private var langChanged = false
    private var langFocus: String? = null // the page's language row to focus after a language change
    private var dissolved = false // after a language change the page is hidden until it can form back in
    private var lastThumb: JSONObject? = null
    private var qrCache: Pair<String, JSONObject>? = null
    private var okDown = false
    private val version by lazy { packageManager.getPackageInfo(packageName, 0).versionName.orEmpty() }
    private val scale get() = resources.displayMetrics.density / 2f // tuned at xhdpi (1080p TV)
    private val releaseScreen = Runnable { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    private val hideToast = Runnable { toast.animate().alpha(0f).setDuration(300) }
    private val longOk = Runnable { okDown = false; openMenu() }
    private val capture = Runnable { captureThumb() }
    private val hideKeyboard = Runnable {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(web.windowToken, 0)
    }
    private val tick = object : Runnable {
        override fun run() {
            if (onDivan) setState()
            main.postDelayed(this, 60_000 - System.currentTimeMillis() % 60_000)
        }
    }
    private val onHome get() = web.url == HOME
    private val onSettings get() = web.url?.startsWith(SETTINGS) == true
    private val onDivan get() = isDivan(web.url)

    /** divan's own language setting ("lang"): English or Russian, or "system" = the TV's. */
    override fun attachBaseContext(base: Context) {
        val lang = base.getSharedPreferences("divan", MODE_PRIVATE).getString("s.lang", null)
        val locale = if (lang == "en" || lang == "ru") Locale.forLanguageTag(lang) else Resources.getSystem().configuration.locales[0]
        Locale.setDefault(locale) // number formats (rateLabel) follow it too
        if (locale == Resources.getSystem().configuration.locales[0]) return super.attachBaseContext(base)
        super.attachBaseContext(base.createConfigurationContext(Configuration(base.resources.configuration).apply { setLocale(locale) }))
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        if (langChanged) out.putString("langFrom", if (onSettings) "settings" else "home")
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        store = Store(this)
        updates = Updates(this, prefs) { if (onDivan) web.evaluateJavascript("window.setUpdate&&setUpdate(${updates.json()})", null) }
        val key = prefs.getString("key", null) ?: Pairing.newKey().also { prefs.edit().putString("key", it).apply() }
        pairing = Pairing(key, Pairing.newCode())

        root = FrameLayout(this)
        web = TvWebView(this).apply { keyboard = ::tvKeyboard }
        cursor = CursorView(this)
        toast = label(13f, 600).apply {
            setPadding(dp(16f), dp(9f), dp(16f), dp(9f))
            background = rounded(0xE60D0E10.toInt(), dp(20f).toFloat())
            alpha = 0f
        }
        loadBar = LoadBar(this)
        urlPill = UrlPill(this)
        rail = ScrollRail(this)
        hint = HintPill(this)
        mediaToast = chip(R.drawable.ic_phone, getString(R.string.media_toast), CARD, true).apply { alpha = 0f }
        card = AskCard(this, R.drawable.ic_full, ACCENT, 8000) { button ->
            spot(false)
            mediaToast.animate().alpha(0f).setDuration(250)
            if (button == 0) enterFull()
        }
        vpnCard = AskCard(this, R.drawable.ic_alert, ALERT, 0) { button ->
            when (button) {
                0 -> lastGood(store.vpns, store.vpnCur)?.let { startVpn(it.id) } ?: vpn.stop()
                1 -> { vpn.ping(); openSettings("network") }
            }
        }
        player = Player(this, ::playerAct) { at -> media("to") { put("at", at) } }
        menu = PageMenu(this, ::menuAct)
        fun at(g: Int, w: Int = WRAP_CONTENT, h: Int = WRAP_CONTENT) = FrameLayout.LayoutParams(w, h, g)
        root.addView(web, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(loadBar, at(Gravity.TOP, MATCH_PARENT, dp(3f)))
        root.addView(urlPill, at(Gravity.TOP or Gravity.CENTER_HORIZONTAL, h = dp(40f)).apply { topMargin = dp(16f) })
        root.addView(rail, at(Gravity.TOP or Gravity.END, dp(80f), dp(380f)).apply { topMargin = dp(80f); rightMargin = dp(14f) })
        root.addView(hint, at(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, h = dp(40f)).apply { bottomMargin = dp(24f) })
        root.addView(card, at(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, dp(520f), dp(84f)).apply { bottomMargin = dp(20f) })
        root.addView(vpnCard, at(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, dp(760f), dp(88f)).apply { bottomMargin = dp(28f) })
        root.addView(mediaToast, at(Gravity.TOP or Gravity.END, h = dp(32f)).apply { topMargin = dp(20f); rightMargin = dp(24f) })
        root.addView(player, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(menu, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(cursor, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(toast, at(Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(20f) })
        window.setBackgroundDrawable(ColorDrawable(Color.parseColor("#0D0E10"))) // the pages' background, between two of them
        setContentView(root)
        if (state?.getString("langFrom") != null) { // a language change: the page stays hidden until formIn
            dissolved = true
            web.alpha = 0f
            if (Build.VERSION.SDK_INT >= 31) web.setRenderEffect(RenderEffect.createBlurEffect(langBlur, langBlur, Shader.TileMode.CLAMP))
            main.postDelayed(::formIn, 3000) // even if the page never says it's drawn
        }
        setupWeb()
        applyNet()
        vpn = VpnControl(this, store, proxy.port, ::vpnChanged)

        server = RemoteServer.start(assets, pairing, Build.MODEL.replace('_', ' '),
            handler = { m -> main.post { handle(m) } },
            phonesChanged = { names -> main.post { phonesChanged(names) } })
        val last = store.lastPage().takeIf { store.str("startup") == "last" }
        when (state?.getString("langFrom")) { // a new language: back where it was picked, on its row
            "settings" -> { langFocus = "s-lang"; openSettings("home") }
            "home" -> { langFocus = "w-lang"; goHome() }
            else -> if (last != null) { resume = saved(last); web.loadUrl(last) } else goHome()
        }
        tick.run()
        updates.check(manual = false)
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
        vpn.resume()
        updates.resumed()
        waitingApk?.takeIf { packageManager.canRequestPackageInstalls() }?.let { waitingApk = null; installApk(it) }
    }

    override fun onPause() {
        store.save(force = true)
        vpn.pause()
        web.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        vpn.close()
        server?.stop()
        web.destroy()
        super.onDestroy()
    }

    private fun setupWeb() = with(web) {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.javaScriptCanOpenWindowsAutomatically = !store.on("popups")
        // Desktop UA: phone layouts look silly on a TV, and the "wv" token makes some sites refuse service.
        settings.userAgentString = settings.userAgentString
            .replace(Regex("\\([^)]*Android[^)]*\\)"), "(X11; Linux x86_64)")
            .replace(" Mobile", "")
            .replace("Version/4.0 ", "")
        pageBackground()
        darkSites()
        setDownloadListener { url, ua, disposition, mime, _ -> download(url, ua, disposition, mime) }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(this, "divan", setOf("*")) { _, msg, origin, isMain, frame ->
                msg.data?.let { runCatching { onPageMessage(JSONObject(it), frame, origin.toString(), isMain) } }
            }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            val token = Pairing.newKey()
            val js = asset("inject.js").replace("%TOKEN%", token)
            WebViewCompat.addDocumentStartJavaScript(this, js, setOf("*"))
        }

        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? {
                val font = FONTS[r.url.toString().removePrefix(HOME + "f/")] ?: return null
                return WebResourceResponse("font/ttf", null, 200, "OK", mapOf("Cache-Control" to "max-age=31536000"),
                    resources.openRawResource(font))
            }

            // intent:, market:, tel: … lead nowhere on a TV
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                if (r.isForMainFrame) navUrl = r.url.toString()
                return r.url.scheme !in setOf("http", "https", "about")
            }

            // WebView refuses a bad certificate by itself and shows nothing, so say why. Only for the page, not its ads.
            override fun onReceivedSslError(v: WebView, h: SslErrorHandler, e: SslError) {
                h.cancel()
                val host = hostOf(e.url)
                if (host != hostOf(v.url) && host != hostOf(navUrl)) return
                val date = e.primaryError in setOf(SslError.SSL_EXPIRED, SslError.SSL_NOTYETVALID, SslError.SSL_DATE_INVALID)
                loadFailed(getString(if (date) R.string.ssl_date else R.string.ssl_bad))
            }

            // A heavy site on a weak TV can take the page's process down. Unhandled, that closes divan too.
            override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean {
                if (v === web) main.post { reviveWeb(v.url) }
                return true
            }

            override fun onPageStarted(v: WebView, url: String, favicon: Bitmap?) {
                if (videoFull) player.close()
                card.hide(); vpnCard.hide()
                video = null; videoFrame = null; cueFrame = null; inputFrame = null; topFrame = null; videoFull = false; promptedFor = ""
                editable = false
                failed = false
                if (url != resume?.optString("u")) resume = null
                bare = false
                pageBackground()
                urlPill.hide(); rail.hide(); hint.hide()
                if (menu.shown && !menu.editing) menu.setUrl(url)
                server?.broadcast("""{"t":"video","gone":true}""")
                loadSent = -1
                if (!isDivan(url)) loadProgress(5)
            }

            override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
                if (!r.isForMainFrame) return
                loadFailed(e.description.toString())
                vpn.check() // the VPN's doing?
                warnVpn()
            }

            override fun onPageFinished(v: WebView, url: String) {
                if (isDivan(url)) { setState(first = true); formIn() } else {
                    pageSeen(url, v.title)
                    pageLoaded(url)
                    resumeReading(url)
                }
                pushPage()
            }

            override fun doUpdateVisitedHistory(v: WebView, url: String, isReload: Boolean) {
                if (menu.shown && !menu.editing) menu.setUrl(url)
                pushPage()
            }
        }
        webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, cb: CustomViewCallback) {
                fullscreen = view
                fullscreenCb = cb
                root.addView(view, 1, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) // under the cursor
            }

            override fun onHideCustomView() {
                root.removeView(fullscreen)
                fullscreen = null
                fullscreenCb = null
            }

            override fun onReceivedTitle(v: WebView, title: String?) {
                // sites like YouTube set the real title after the page has loaded
                v.url?.takeUnless(::isDivan)?.let { pageSeen(it, title) }
                pushPage()
            }

            override fun onProgressChanged(v: WebView, p: Int) {
                if (!isDivan(v.url)) loadProgress(p)
            }

            // Protected video (Widevine) plays only when the page's ask is granted. Camera, microphone and the rest stay off.
            override fun onPermissionRequest(r: PermissionRequest) {
                val drm = PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
                if (drm in r.resources) r.grant(arrayOf(drm)) else r.deny()
            }
        }
        requestFocus()
    }

    /** A new WebView in place of one whose page process died, back on the page it showed. If that page brings it
     *  down again within half a minute, home instead: no endless crash and reload. */
    private fun reviveWeb(url: String?) {
        val again = SystemClock.uptimeMillis() - crashedAt < 30_000
        crashedAt = SystemClock.uptimeMillis()
        fullscreen?.let(root::removeView) // the page's own fullscreen view died with it
        fullscreen = null
        fullscreenCb = null
        val old = web
        web = TvWebView(this).apply { keyboard = ::tvKeyboard }
        root.removeView(old)
        old.destroy()
        root.addView(web, 0, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setupWeb()
        if (url == null || again || isDivan(url)) goHome() else web.loadUrl(url)
        showToast(getString(if (again) R.string.crashed_again else R.string.crashed), 5000)
    }

    private fun asset(name: String) = assets.open(name).bufferedReader().use { it.readText() }

    /**
     * Another language: every native label and divan's pages are drawn anew by recreating the activity. So that no
     * text visibly swaps or jumps, the page dissolves into its background (fade, plus blur on Android 12+), the
     * restart happens on the empty background, and the new page forms back in (formIn). Native view animation, not
     * CSS: a WebView may skip the frames of a whole-page CSS blur and just cut to the end.
     */
    private fun changeLanguage() {
        blurWeb(0f, langBlur)
        web.animate().alpha(0f).setDuration(LANG_MS).withEndAction { langChanged = true; recreate() }
    }

    /** After a language change: the new page, laid out but hidden, goes from blurred and see-through to sharp. */
    private fun formIn() {
        if (!dissolved) return
        dissolved = false
        web.postVisualStateCallback(0, object : WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) {
                web.animate().alpha(1f).setDuration(LANG_MS)
                blurWeb(langBlur, 0f)
            }
        })
    }

    private val langBlur get() = 12 * resources.displayMetrics.density

    private fun blurWeb(from: Float, to: Float) {
        if (Build.VERSION.SDK_INT < 31) return // older TVs only fade
        ValueAnimator.ofFloat(from, to).setDuration(LANG_MS).apply {
            addUpdateListener {
                val r = it.animatedValue as Float
                web.setRenderEffect(if (r < 0.5f) null else RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP))
            }
        }.start()
    }

    // --- phone messages (and the trusted ones from divan's own pages) -----------------------------------------

    private fun handle(m: JSONObject) {
        keepScreenOn()
        val x = m.optDouble("x", 0.0).toFloat()
        val y = m.optDouble("y", 0.0).toFloat()
        when (m.optString("t")) {
            "move" -> when {
                menu.shown -> {}
                videoFull -> player.flash()
                else -> {
                    val g = (CURSOR_GAIN + hypot(x, y) * CURSOR_ACCEL) * scale * cursorGain(store.int("cursorSpeed"))
                    moveCursor(x * g, y * g)
                }
            }
            "tap" -> when {
                menu.shown -> press(OK, 0)
                videoFull -> media("toggle")
                card.tap(cursor.cx, cursor.cy) || vpnCard.tap(cursor.cx, cursor.cy) -> cursor.pulse()
                else -> tap()
            }
            "drag" -> if (!videoFull && !menu.shown) drag(m.optInt("p"), x, y)
            "open" -> m.optString("u").takeIf { it.isNotBlank() }?.let { open(it, m.optBoolean("resume")) }
            "text" -> if (menu.editing) menu.type(m.optString("s")) else insertText(m.optString("s"))
            "key" -> when (val k = m.optString("k")) {
                "home" -> { closeMenu(); goHome() }
                "enter" -> if (menu.editing) menuAct("go") else key(KeyEvent.KEYCODE_ENTER)
                "del" -> if (menu.editing) menu.erase() else key(KeyEvent.KEYCODE_DEL)
                else -> PHONE_KEYS[k]?.let { press(it, 0) }
            }
            "media" -> when (val c = m.optString("c")) {
                "full" -> if (videoFull) exitFull() else enterFull()
                else -> media(c) {
                    if (m.has("d")) put("d", m.optDouble("d"))
                    if (m.has("at")) put("at", m.optDouble("at"))
                    if (m.has("r")) put("r", m.optDouble("r"))
                }
            }
            "dns" -> setDns(m.optString("id"), m.optString("url"))
            "proxy" -> setProxy(m.optBoolean("on"), m.optString("url"))
            "vpnconf" -> addVpn(m)
            "vpn" -> if (m.optBoolean("on")) startVpn(m.optString("id")) else vpn.stop()
            "vpnrm" -> removeVpn(m.optString("id"))
            "vpnping" -> { vpn.ping(); vpn.check() }
            "fav" -> fav(m)
            "set" -> set(m.optString("k"), m.opt("v"))
            "revoke" -> revoke()
            "clear" -> clear(m.optString("what"))
            "update" -> when (m.optString("a")) {
                "check" -> updates.check(manual = true)
                "install" -> updates.install()
                "later" -> updates.later()
            }
            "ui" -> when (m.optString("a")) {
                "settings" -> openSettings(m.optString("section"))
                "home" -> leaveSettings()
                "tutorial" -> { tutorial = true; goHome() }
            }
        }
    }

    /** [resume]: from "Continue", so the page picks up where it was left. */
    private fun open(input: String, resume: Boolean = false) {
        closeMenu()
        val url = toUrl(input, store.str("search"))
        this.resume = if (resume) saved(url) else null
        opening = true
        showToast(getString(R.string.opening, hostOf(url).ifEmpty { url }), 30_000)
        server?.broadcast(JSONObject().put("t", "load").put("p", 0).put("host", hostOf(url)).toString())
        web.loadUrl(url)
    }

    private fun target(): View = fullscreen ?: web

    private fun pointer(action: Int, x: Float, y: Float, down: Long, mouse: Boolean) {
        val t = SystemClock.uptimeMillis()
        val p = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = if (mouse) MotionEvent.TOOL_TYPE_MOUSE else MotionEvent.TOOL_TYPE_FINGER
        }
        val c = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f; size = 1f }
        val source = if (mouse) InputDevice.SOURCE_MOUSE else InputDevice.SOURCE_TOUCHSCREEN
        val e = MotionEvent.obtain(down, t, action, 1, arrayOf(p), arrayOf(c), 0, 0, 1f, 1f, 0, 0, source, 0)
        if (mouse) target().dispatchGenericMotionEvent(e) else target().dispatchTouchEvent(e)
        e.recycle()
    }

    private fun moveCursor(dx: Float, dy: Float) {
        cursor.moveBy(dx, dy)
        // a real mouse hover, so menus and players' hover controls react
        pointer(MotionEvent.ACTION_HOVER_MOVE, cursor.cx, cursor.cy, SystemClock.uptimeMillis(), mouse = true)
    }

    private fun tap() {
        cursor.pulse()
        val t = SystemClock.uptimeMillis()
        val x = cursor.cx
        val y = cursor.cy
        pointer(MotionEvent.ACTION_DOWN, x, y, t, mouse = false)
        main.postDelayed({ pointer(MotionEvent.ACTION_UP, x, y, t, mouse = false) }, 30)
        // A tap on a field makes Chromium ask for the TV keyboard even when TvWebView gives it no input connection
        if (!tvKeyboard()) main.postDelayed(hideKeyboard, 150)
    }

    /** Two-finger scroll = a finger drag at the cursor, so flings, carousels and inner scroll boxes all just work. */
    private fun drag(phase: Int, dx: Float, dy: Float) {
        when (phase) {
            0 -> { dragging = false; dragDown = 0L; dragX = cursor.cx; dragY = cursor.cy }
            1 -> {
                if (dragDown == 0L) { // touch down only once the fingers move, so a still two-finger touch isn't a click
                    dragDown = SystemClock.uptimeMillis()
                    dragging = true
                    pointer(MotionEvent.ACTION_DOWN, dragX, dragY, dragDown, mouse = false)
                }
                dragX += dx * SCROLL_GAIN * scale
                dragY += dy * SCROLL_GAIN * scale
                pointer(MotionEvent.ACTION_MOVE, dragX, dragY, dragDown, mouse = false)
            }
            else -> {
                if (dragging) pointer(MotionEvent.ACTION_UP, dragX, dragY, dragDown, mouse = false)
                dragging = false
                dragDown = 0L
            }
        }
    }

    private fun insertText(s: String) {
        val frame = inputFrame
        if (frame != null) frame.postMessage(JSONObject().put("c", "text").put("s", s).toString())
        else web.evaluateJavascript("document.execCommand('insertText',false,${JSONObject.quote(s)})", null)
    }

    private fun key(code: Int) {
        web.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        web.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun back() {
        when {
            fullscreen != null -> fullscreenCb?.onCustomViewHidden()
            web.canGoBack() -> web.goBack()
            !onHome -> goHome()
        }
    }

    /** Back on home / settings: the page may close something of its own first (a popover, a sub-screen). */
    private fun divanBack() {
        web.evaluateJavascript("!!(window.onBack&&window.onBack())") { closed ->
            when {
                closed == "true" -> {}
                onSettings -> leaveSettings()
                else -> {
                    // back to the last site, skipping divan's own pages; none → leave the app
                    val list = web.copyBackForwardList()
                    val i = (list.currentIndex - 1 downTo 0).firstOrNull { !ownEntry(list.getItemAtIndex(it).url) }
                    @Suppress("DEPRECATION")
                    if (i != null) web.goBackOrForward(i - list.currentIndex) else onBackPressed()
                }
            }
        }
    }

    // --- keys: TV remote and the phone's arrows end up here ----------------------------------------------------

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val code = e.keyCode
        if (code == KeyEvent.KEYCODE_SEARCH || code == KeyEvent.KEYCODE_VOICE_ASSIST) { // the remote's mic button
            if (e.action == KeyEvent.ACTION_UP) voiceSearch()
            return true
        }
        if (menu.editing) return editKey(e)
        val ours = code in ARROWS || code in OK_KEYS || code in MEDIA_KEYS || code == BACK || code == MENU
        if (!ours) return super.dispatchKeyEvent(e)
        val busy = videoFull || card.shown || vpnCard.shown || menu.shown || fullscreen != null
        // On divan's own pages the page moves its focus itself (home.html, settings.html). Hand it the key and consume
        // it: when the page has nowhere to go Android would otherwise run its own focus search and jump sideways.
        if (!busy && onDivan && code != BACK && code != MENU) {
            web.dispatchKeyEvent(e)
            if (code in OK_KEYS && e.action == KeyEvent.ACTION_UP && editable && tvKeyboard()) showKeyboard()
            return true
        }
        // OK held for 600 ms opens the page menu, so on a site the click happens on release
        if (code in OK_KEYS && okDown && e.action == KeyEvent.ACTION_UP) {
            okDown = false
            main.removeCallbacks(longOk)
            press(code, 0)
            return true
        }
        if (code in OK_KEYS && !busy && !onDivan) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) {
                okDown = true
                main.postDelayed(longOk, 600)
            }
            return true
        }
        if (e.action == KeyEvent.ACTION_DOWN && (e.repeatCount == 0 || code in ARROWS)) press(code, e.repeatCount)
        if (e.action == KeyEvent.ACTION_UP && videoFull && code in ARROWS) player.seekNow() // let go of a held arrow
        return true
    }

    /** While the address is typed in the page menu the EditText (and the TV keyboard) get the keys. */
    private fun editKey(e: KeyEvent): Boolean {
        when (e.keyCode) {
            BACK -> { if (e.action == KeyEvent.ACTION_UP) stopEdit(); return true }
            MENU -> { if (e.action == KeyEvent.ACTION_UP) closeMenu(); return true }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> return true
        }
        return super.dispatchKeyEvent(e)
    }

    private fun press(code: Int, repeat: Int) {
        keepScreenOn()
        val c = if (code in OK_KEYS) OK else code
        if (menu.shown) return menuKey(c)
        if (card.shown && card.key(c)) return
        if (vpnCard.shown && vpnCard.key(c)) return
        if (videoFull) {
            when (c) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> media("toggle")
                KeyEvent.KEYCODE_MEDIA_REWIND -> media("seek") { put("d", -10) }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> media("seek") { put("d", 10) }
                BACK -> exitFull()
                MENU -> {}
                else -> player.key(c, repeat)
            }
            return
        }
        if (c in MEDIA_KEYS) return media(if (c == KeyEvent.KEYCODE_MEDIA_REWIND || c == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) "seek" else "toggle") {
            if (c == KeyEvent.KEYCODE_MEDIA_REWIND) put("d", -10)
            if (c == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) put("d", 10)
        }
        if (c == MENU) return openMenu()
        if (onDivan && fullscreen == null) return if (c == BACK) divanBack() else key(c) // phone arrows on home/settings
        val dx = when (c) { KeyEvent.KEYCODE_DPAD_LEFT -> -1; KeyEvent.KEYCODE_DPAD_RIGHT -> 1; else -> 0 }
        val dy = when (c) { KeyEvent.KEYCODE_DPAD_UP -> -1; KeyEvent.KEYCODE_DPAD_DOWN -> 1; else -> 0 }
        when {
            c == OK -> tap()
            c == BACK -> back()
            dy != 0 && store.str("arrows") == "scroll" -> if (repeat % 3 == 0) scrollPage(dy)
            else -> {
                val step = (14 + repeat.coerceAtMost(25) * 4) * scale * 2 * cursorGain(store.int("cursorSpeed"))
                val atEdge = (dy < 0 && cursor.cy <= 0f) || (dy > 0 && cursor.cy >= root.height - 1)
                if (atEdge) web.evaluateJavascript("scrollBy({top:${dy * 400},behavior:'smooth'})", null)
                else moveCursor(dx * step, dy * step)
            }
        }
    }

    /** Arrows "scroll" mode: up/down move the page by ~40 % of the screen. */
    private fun scrollPage(dy: Int) {
        val f = 0.4 * dy
        topFrame?.postMessage(JSONObject().put("c", "scroll").put("d", f).toString())
            ?: web.evaluateJavascript("scrollBy({top:innerHeight*$f,behavior:'smooth'})", null)
    }

    private fun tvKeyboard() = when (store.str("tvKeyboard")) {
        "always" -> true
        "never" -> false
        else -> phones == 0
    }

    private fun keyboardChanged() {
        val imm = getSystemService(InputMethodManager::class.java)
        imm.restartInput(web)
        if (!tvKeyboard() && !menu.editing) hideKeyboard.run()
    }

    private fun showKeyboard() = getSystemService(InputMethodManager::class.java).showSoftInput(web, 0)

    // --- page menu ------------------------------------------------------------------------------------------

    private fun openMenu() {
        if (onDivan || videoFull || fullscreen != null || menu.shown) return
        card.hide(); vpnCard.hide(); urlPill.hide(); hint.hide(); rail.hide(); cursor.hide()
        menu.update(store.isFav(web.url), store.zoom(hostOf(web.url)), store.str("arrows"))
        menu.show(web.url.orEmpty())
    }

    private fun closeMenu() {
        if (!menu.shown) return
        if (menu.editing) stopEdit()
        menu.hide()
        web.requestFocus()
    }

    private fun stopEdit() {
        menu.stopEdit()
        web.requestFocus()
        server?.broadcast("""{"t":"focus","editable":false}""")
    }

    private fun menuKey(c: Int) {
        if (menu.editing) {
            when (c) {
                BACK -> stopEdit()
                OK -> menuAct("go")
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    menu.edit.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, c))
                    menu.edit.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, c))
                }
            }
            return
        }
        if (c == BACK || c == MENU) closeMenu() else menu.key(c)
    }

    private fun menuAct(a: String) {
        when (a) {
            "address" -> {
                menu.startEdit(ime = tvKeyboard() || phones == 0)
                server?.broadcast("""{"t":"focus","editable":true}""") // the phone opens its keyboard too
            }
            "go" -> menu.typed.takeIf { it.isNotBlank() }?.let(::open)
            "back" -> { closeMenu(); back() }
            "forward" -> { closeMenu(); if (web.canGoForward()) web.goForward() }
            "reload" -> { closeMenu(); web.reload() }
            "home" -> { closeMenu(); goHome() }
            "fav" -> toggleFav()
            "zoom-", "zoom+" -> zoom(if (a == "zoom+") 1 else -1)
            "arrows" -> set("arrows", if (store.str("arrows") == "scroll") "cursor" else "scroll")
            "settings" -> { closeMenu(); openSettings(null) }
        }
        if (menu.shown) menu.update(store.isFav(web.url), store.zoom(hostOf(web.url)), store.str("arrows"))
    }

    private fun toggleFav() {
        val url = web.url?.takeIf { it.startsWith("http") } ?: return
        if (store.isFav(url)) {
            store.removeFav(url)
            showToast(getString(R.string.fav_removed))
        } else {
            showToast(store.addFav(url, web.title.orEmpty().ifBlank { hostOf(url) }.take(200)).second)
        }
        sendFavs()
    }

    private fun zoom(d: Int) {
        val host = hostOf(web.url)
        val z = zoomStep(store.zoom(host), d)
        store.setZoom(host, z)
        topFrame?.postMessage(JSONObject().put("c", "zoom").put("z", z).toString())
    }

    // --- what inject.js reports -------------------------------------------------------------------------------

    private fun onPageMessage(m: JSONObject, frame: JavaScriptReplyProxy, origin: String, isMain: Boolean) {
        val t = m.optString("t")
        if (t in PAGE_ASKS) {
            if (isMain && origin in TRUSTED && onDivan) handle(m)
            return
        }
        when (t) {
            "video" -> onVideo(m, frame)
            "focus" -> {
                editable = m.optBoolean("editable")
                if (editable) inputFrame = frame
                if (!menu.editing) server?.broadcast(JSONObject().put("t", "focus").put("editable", editable).toString())
            }
            "bare" -> if (isMain) { bare = m.optBoolean("on"); pageBackground() }
            "top" -> if (isMain) {
                topFrame = frame
                val z = store.zoom(m.optString("host").removePrefix("www."))
                if (z != 1.0) frame.postMessage(JSONObject().put("c", "zoom").put("z", z).toString())
            }
            "scroll" -> if (isMain) {
                val y = m.optDouble("y", 0.0)
                val max = m.optDouble("max", 0.0)
                if (max < 100) return
                if (!menu.shown && !videoFull && fullscreen == null) rail.show(y, max)
                if (store.on("history")) web.url?.let { store.readProgress(it, y / max) }
            }
        }
    }

    private fun onVideo(m: JSONObject, frame: JavaScriptReplyProxy) {
        video = m
        videoFrame = frame
        if (frame !== cueFrame) subs(frame)
        val dur = m.optDouble("dur", 0.0)
        // a real video, not a muted preview or a 10-second clip
        val worth = m.optBoolean("playing") && !m.optBoolean("muted") && (dur == 0.0 || dur > 45) && m.optInt("w") >= 320
        val src = m.optString("src")
        if (worth && !videoFull && fullscreen == null && !menu.shown && !vpnCard.shown && src != promptedFor) {
            promptedFor = src
            if (store.on("videoPrompt")) {
                hint.hide()
                card.show(getString(R.string.video_ask), listOf(videoTitle(m), if (dur > 0) clock(dur) else "").filter { it.isNotEmpty() }.joinToString(" · "),
                    getString(R.string.video_full), getString(R.string.video_not_now))
                spot(true)
                if (phones > 0) mediaToast.animate().alpha(1f).setDuration(200)
            }
        }
        if (videoFull) player.update(m, hostOf(web.url), videoTitle(m), phones > 0)
        resume?.takeIf { it.optString("u") == web.url && dur > 0 }?.let { r ->
            val at = resumeTime(dur, m.optDouble("time", 0.0), r.optDouble("vt", 0.0), r.optDouble("vd", 0.0)) ?: return@let
            resume = null
            if (at > 0) frame.postMessage(JSONObject().put("c", "to").put("at", at).toString())
        }
        if (store.on("history") && dur > 0) web.url?.let { store.videoProgress(it, m.optDouble("time", 0.0), dur) }
        server?.broadcast(JSONObject(m.toString()).put("full", videoFull).toString())
    }

    private fun saved(url: String) = store.entry(url)?.let { JSONObject(it.toString()) } // a copy: the entry moves on

    /** "Continue" on a page that was being read: back to where the reading stopped. A video waits for onVideo. */
    private fun resumeReading(url: String) {
        val r = resume?.takeIf { it.optString("u") == url } ?: return
        val p = progress(r.optDouble("vt", 0.0), r.optDouble("vd", 0.0), r.optDouble("rp", 0.0))
        if (p.left > 0) return
        resume = null
        if (p.read in 3..95) topFrame?.postMessage(JSONObject().put("c", "scrollTo").put("f", r.optDouble("rp")).toString())
    }

    private fun subs(frame: JavaScriptReplyProxy) {
        cueFrame = frame
        frame.postMessage(JSONObject().put("c", "cue").put("z", SUBS[store.str("subs")]).toString())
    }

    /** Under the page: divan's ink, so nothing flashes white between pages. A page with no background of its own
     *  expects a browser's white there, or its dark text sits on ink. "Dark sites" lightens that text, so ink stays. */
    private fun pageBackground() = web.setBackgroundColor(if (bare && !store.on("darkSites")) Color.WHITE else INK)

    /** Light pages drawn dark. Sites with a dark theme of their own get it either way: divan's theme is dark. */
    private fun darkSites() {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING))
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(web.settings, store.on("darkSites"))
    }

    private fun videoTitle(m: JSONObject) = web.title?.takeIf { it.isNotBlank() && it != web.url } ?: m.optString("title")

    /** Dims the page around the video, with lime brackets and a "Video · 1080p" chip (inject.js draws it). */
    private fun spot(on: Boolean) {
        val msg = JSONObject().put("c", "spot").put("on", on)
        if (on) msg.put("label", listOf(getString(R.string.video), quality(video?.optInt("h") ?: 0)).filter { it.isNotEmpty() }.joinToString(" · "))
        videoFrame?.postMessage(msg.toString())
    }

    private fun media(c: String, extra: JSONObject.() -> Unit = {}) {
        val frame = videoFrame ?: return
        frame.postMessage(JSONObject().put("c", c).apply(extra).toString())
        if (videoFull) player.flash()
    }

    private fun enterFull() {
        card.hide(); vpnCard.hide()
        val frame = videoFrame ?: return
        frame.postMessage("""{"c":"full"}""")
        videoFull = true
        closeMenu()
        cursor.hide(); urlPill.hide(); hint.hide(); rail.hide()
        video?.let { player.update(it, hostOf(web.url), videoTitle(it), phones > 0) }
        player.flash()
        video?.let { server?.broadcast(JSONObject(it.toString()).put("full", true).toString()) }
    }

    private fun exitFull() {
        videoFrame?.postMessage("""{"c":"exit"}""")
        videoFull = false
        player.close()
        video?.let { server?.broadcast(JSONObject(it.toString()).put("full", false).toString()) }
    }

    private fun playerAct(a: String) {
        when (a) {
            "back10" -> media("seek") { put("d", -10) }
            "fwd10" -> media("seek") { put("d", 10) }
            "toggle" -> media("toggle")
            "rate" -> media("rate") { put("r", nextRate(video?.optDouble("rate", 1.0) ?: 1.0)) }
            "subs" -> media("subs")
            "exit" -> exitFull()
        }
    }

    // --- DNS and VPN ------------------------------------------------------------------------------------------

    /** Points the WebView at the local proxy whenever that has a job: own DNS and/or an outside proxy. */
    private fun applyNet() {
        val id = prefs.getString("dns", "sys")!!
        val doh = if (id == "sys") null else PRESETS[id]?.url ?: prefs.getString("dnsUrl", null)
        resolver.use(doh, PRESETS[id]?.bootstrap.orEmpty())
        proxy.upstream = if (prefs.getBoolean("proxyOn", false)) Upstream.parse(prefs.getString("proxy", "")!!) else null
        viaProxy = doh != null || proxy.upstream != null
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) return
        val run = Executor { it.run() }
        if (doh != null || proxy.upstream != null) {
            ProxyController.getInstance().setProxyOverride(
                ProxyConfig.Builder().addProxyRule("127.0.0.1:${proxy.port}").build(), run
            ) {}
        } else {
            ProxyController.getInstance().clearProxyOverride(run) {}
        }
    }

    /** Tries the server first (resolves example.com through it) and only switches when it answers. */
    private fun setDns(id: String, custom: String) {
        val url = when {
            id == "sys" -> null
            PRESETS[id] != null -> PRESETS[id]!!.url
            else -> dohUrl(custom) ?: return dnsReply(false, getString(R.string.dns_need_url))
        }
        thread {
            val test = Resolver().apply { use(url, PRESETS[id]?.bootstrap.orEmpty()) }
            val t0 = SystemClock.elapsedRealtime()
            val r = runCatching { test.lookup("example.com") }
            val ms = SystemClock.elapsedRealtime() - t0
            main.post {
                if (r.isSuccess) {
                    prefs.edit().putString("dns", id).putString("dnsUrl", url).apply()
                    applyNet()
                    dnsReply(true, getString(R.string.dns_works, ms))
                    showToast("DNS: ${dnsName()}")
                } else {
                    dnsReply(false, getString(R.string.dns_failed, r.exceptionOrNull()?.message ?: getString(R.string.dns_error)))
                }
            }
        }
    }

    private fun dnsReply(ok: Boolean, text: String) {
        dnsStatus = JSONObject().put("ok", ok).put("text", text)
        reply("dnsres", ok, text)
        pushState()
    }

    /** Checks the proxy first (opens a tunnel to example.com:443 through it) and only switches when that works. */
    private fun setProxy(on: Boolean, input: String) {
        if (!on) {
            prefs.edit().putBoolean("proxyOn", false).apply()
            applyNet()
            proxyReply(true, getString(R.string.proxy_off))
            return showToast(getString(R.string.proxy_off))
        }
        val raw = input.ifBlank { prefs.getString("proxy", "")!! }
        val up = Upstream.parse(raw) ?: return proxyReply(false, getString(R.string.proxy_need_url))
        thread {
            val t0 = SystemClock.elapsedRealtime()
            val r = runCatching { up.open("example.com", 443).close() }
            val ms = SystemClock.elapsedRealtime() - t0
            main.post {
                if (r.isSuccess) {
                    prefs.edit().putString("proxy", raw).putBoolean("proxyOn", true).apply()
                    applyNet()
                    proxyReply(true, getString(R.string.proxy_works, ms))
                    showToast(getString(R.string.proxy_on))
                } else {
                    val e = r.exceptionOrNull()
                    val why = if (e is ProxyError) getString(e.res, *e.args) else e?.message ?: getString(R.string.proxy_dropped)
                    proxyReply(false, getString(R.string.proxy_failed, why))
                }
            }
        }
    }

    private fun proxyReply(ok: Boolean, text: String) {
        proxyStatus = JSONObject().put("ok", ok).put("text", text)
        reply("proxyres", ok, text)
        pushState()
    }

    private fun dnsName() = when (val id = prefs.getString("dns", "sys")) {
        "sys", null -> getString(R.string.dns_system)
        "custom" -> Uri.parse(prefs.getString("dnsUrl", "")).host ?: getString(R.string.dns_custom)
        else -> PRESETS[id]?.name ?: id
    }

    /** An .ovpn file from the phone, or the login ("id") of one that's here already. Turned on right away. */
    private fun addVpn(m: JSONObject) {
        val text = m.optString("text")
        val id = m.optString("id").ifEmpty { vpnId(text) }
        val old = store.vpn(id) ?: SavedVpn(id, m.optString("name").ifBlank { getString(R.string.vpn_profile) }.take(80), text)
        val v = old.copy(user = m.optString("user").ifEmpty { old.user }, pass = m.optString("pass").ifEmpty { old.pass })
        Vpn.check(this, v)?.let { return vpnReply(it) }
        if (Vpn.needsLogin(this, v)) return vpnReply(getString(R.string.vpn_needs_login), login = true)
        store.putVpn(v)
        startVpn(id)
    }

    private fun vpnReply(text: String, login: Boolean = false) {
        server?.broadcast(JSONObject().put("t", "vpnres").put("ok", false).put("text", text).put("login", login).toString())
    }

    /** [id] "" = the one that was on last. */
    private fun startVpn(id: String) {
        val v = (if (id.isEmpty()) store.vpn(store.vpnCur) ?: store.vpns.firstOrNull() else store.vpn(id)) ?: return
        val ask = VpnService.prepare(this) ?: return vpn.start(v)
        store.vpnCur = v.id
        vpn.asking()
        @Suppress("DEPRECATION")
        runCatching { startActivityForResult(ask, REQ_VPN) }.onFailure { vpnDenied() } // some TVs have no such dialog
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_VOICE && resultCode == RESULT_OK) {
            data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let(::open)
        }
        if (requestCode != REQ_VPN) return
        if (resultCode == RESULT_OK) startVpn("") else vpnDenied()
    }

    /** What's said opens like what's typed: an address, or a search. The TV's own voice input listens. */
    private fun voiceSearch() {
        val ask = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
        @Suppress("DEPRECATION")
        runCatching { startActivityForResult(ask, REQ_VOICE) }.onFailure { showToast(getString(R.string.voice_none), 4000) }
    }

    private fun vpnDenied() {
        vpn.denied()
        vpnReply(getString(R.string.vpn_denied))
    }

    private fun removeVpn(id: String) {
        if (id == store.vpnCur && vpn.phase != VpnPhase.OFF) vpn.stop()
        store.removeVpn(id)
        pushState()
    }

    private fun vpnChanged(from: VpnPhase) {
        val now = vpn.phase
        if (now != from) when {
            now == VpnPhase.OK -> showToast(getString(R.string.vpn_on_toast, vpnName(store.vpn(store.vpnCur))))
            now == VpnPhase.OFF && from != VpnPhase.ASK -> showToast(getString(R.string.vpn_off_toast))
            now.failed -> warnVpn()
        }
        if (!now.failed) vpnCard.hide()
        pushState()
    }

    /** The VPN is on but no good: a card on a site, elsewhere a toast (home and settings say the rest themselves). */
    private fun warnVpn() {
        val p = vpn.phase
        if (!p.failed) return
        val title = getString(if (p == VpnPhase.BAD) R.string.vpn_bad else R.string.vpn_dead)
        if (onDivan || videoFull || fullscreen != null || menu.shown) return showToast(title, 5000)
        val why = when {
            p == VpnPhase.BAD -> R.string.vpn_bad_why
            vpn.why == "auth" -> R.string.vpn_dead_auth
            vpn.why == "net" -> R.string.vpn_dead_net
            else -> R.string.vpn_dead_why
        }
        val name = vpnName(store.vpn(store.vpnCur))
        val back = lastGood(store.vpns, store.vpnCur)?.let { if (vpnName(it) == name) it.name else vpnName(it) } // two in one country
        card.hide(); hint.hide()
        vpnCard.show(title, getString(why, name) + if (vpnMissing()) " · " + getString(R.string.vpn_missing) else "",
            back?.let { getString(R.string.vpn_back, it) } ?: getString(R.string.vpn_turn_off), getString(R.string.vpn_others))
    }

    /** It should be on, but can't connect, and divan's traffic goes out without it. */
    private fun vpnMissing(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java)
        return vpn.phase == VpnPhase.DEAD && cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == false
    }

    private fun vpnName(v: SavedVpn?) = when {
        v == null -> ""
        v.cc.isEmpty() -> v.name
        else -> Locale("", v.cc).getDisplayCountry(resources.configuration.locales[0])
    }

    private fun reply(t: String, ok: Boolean, text: String) {
        server?.broadcast(JSONObject().put("t", t).put("ok", ok).put("text", text).toString())
    }

    // --- settings, favourites, phones -------------------------------------------------------------------------

    private fun set(k: String, v: Any?) {
        if (!store.set(k, v)) return
        when (k) {
            "popups" -> web.settings.javaScriptCanOpenWindowsAutomatically = !store.on("popups")
            "tvKeyboard" -> keyboardChanged()
            "lang" -> return changeLanguage()
            "darkSites" -> { darkSites(); pageBackground() }
            "subs" -> videoFrame?.let(::subs)
        }
        pushState()
    }

    private fun fav(m: JSONObject) {
        when (m.optString("op")) {
            "add" -> {
                val typed = m.optString("u").trim()
                val here = web.url?.takeIf { it.startsWith("http") }
                val url = if (typed.isEmpty()) here ?: return reply("favres", false, getString(R.string.fav_no_site))
                    else asUrl(typed) ?: return reply("favres", false, getString(R.string.fav_bad_url))
                val title = m.optString("title").trim().ifEmpty { if (url == here) web.title.orEmpty() else "" }
                    .ifBlank { hostOf(url) }.take(200)
                val (ok, text) = store.addFav(url, title)
                reply("favres", ok, text)
            }
            "remove" -> store.removeFav(m.optInt("i", -1))
            "move" -> store.moveFav(m.optInt("i", -1), m.optInt("d"))
            else -> return
        }
        sendFavs()
    }

    /** New pairing key and code: every phone is disconnected and has to pair again. */
    private fun revoke() {
        pairing.renew()
        prefs.edit().putString("key", pairing.key).apply()
        server?.dropAll()
        showToast(getString(R.string.phones_dropped))
        pushState()
    }

    private fun clear(what: String) {
        if (what != "history" && what != "all") return
        store.clearHistory()
        web.clearHistory()
        lastThumb = null
        if (what == "all") {
            CookieManager.getInstance().apply { removeAllCookies(null); flush() }
            WebStorage.getInstance().deleteAllData()
            web.clearCache(true)
            web.clearFormData()
        }
        showToast(getString(if (what == "all") R.string.site_data_cleared else R.string.history_cleared))
        sendRecent()
    }

    private fun phonesChanged(names: List<String>) {
        if (names.size > phones) showToast(getString(R.string.phone_connected))
        phoneNames = names
        keyboardChanged()
        pushPage(force = true) // a phone that just joined needs to hear it too
        pushState()
        video?.let { server?.broadcast(JSONObject(it.toString()).put("full", videoFull).toString()) }
        server?.broadcast(JSONObject().put("t", "favs").put("list", store.favList()).toString())
        server?.broadcast(JSONObject().put("t", "recent").put("list", store.recentList()).toString())
        lastThumb?.let { server?.broadcast(it.toString()) }
    }

    private fun sendFavs() {
        server?.broadcast(JSONObject().put("t", "favs").put("list", store.favList()).toString())
        if (onDivan) setState()
    }

    private fun sendRecent() {
        server?.broadcast(JSONObject().put("t", "recent").put("list", store.recentList()).toString())
        if (onDivan) setState()
    }

    private fun phonesJson() = JSONArray(phoneNames.map { JSONObject().put("name", it) })
    private fun dnsJson() = JSONObject().put("id", prefs.getString("dns", "sys")).put("url", prefs.getString("dnsUrl", "")).put("name", dnsName())
    private fun vpnJson() = JSONObject().put("phase", vpn.phase.name.lowercase(Locale.ROOT)).put("why", vpn.why).put("missing", vpnMissing())
        .put("cur", store.vpnCur).put("back", lastGood(store.vpns, store.vpnCur)?.id ?: "")
        .put("list", JSONArray(store.vpns.map {
            JSONObject().put("id", it.id).put("name", it.name).put("cc", it.cc).put("user", it.user).put("ms", it.ms)
                .put("okAt", it.okAt).put("badAt", it.badAt).put("ping", vpn.pings[it.id] ?: 0)
        }))
    private fun proxyJson() = JSONObject().put("on", proxy.upstream != null)
        .put("label", Upstream.parse(prefs.getString("proxy", "")!!)?.label ?: "")

    private fun pushState() {
        val s = JSONObject().put("t", "state").put("dns", dnsJson()).put("vpn", vpnJson())
            .put("proxy", proxyJson()).put("settings", store.settings()).put("phones", phonesJson())
        server?.broadcast(s.toString())
        if (onDivan) setState()
    }

    // --- divan's own pages: home and settings ------------------------------------------------------------------

    private fun goHome() {
        web.loadDataWithBaseURL(HOME, page("home.html"), "text/html", "utf-8", HOME)
    }

    /** Our page with the current state already inside, so its first frame shows real data rather than placeholders
     *  until onPageFinished's setState. A page restored from history has its old state until then. */
    private fun page(name: String) = assets.page(name).replaceFirst("<head>",
        "<head><script>window.__state=${stateJson().toString().replace("<", "\\u003c")}</script>") // no "</script>" from titles

    private fun openSettings(sec: String?) {
        val html = runCatching { page("settings.html") }.getOrElse { return showToast(getString(R.string.settings_unavailable)) }
        settingsFromHome = onHome
        section = sec?.takeIf { it in SECTIONS }
        val url = SETTINGS + (section?.let { "#$it" } ?: "")
        web.loadDataWithBaseURL(url, html, "text/html", "utf-8", url)
    }

    /** Settings → home: back to the home page it was opened from, without piling up history. */
    private fun leaveSettings() {
        val list = web.copyBackForwardList()
        val prev = list.getItemAtIndex(list.currentIndex - 1)?.url
        if (onSettings && settingsFromHome && prev != null && ownEntry(prev)) web.goBack() else goHome()
    }

    /** Everything home.html / settings.html draw, see the spec's window.setState. */
    private fun setState(first: Boolean = false) = web.evaluateJavascript("window.setState&&setState(${stateJson(first)})", null)

    private fun stateJson(first: Boolean = false): JSONObject {
        val phoneUrl = lanIp()?.let { ip -> server?.let { "http://$ip:${it.listeningPort}" } }
        val s = JSONObject()
            .put("phones", phonesJson())
            .put("phoneUrl", phoneUrl ?: "")
            .put("code", pairing.code)
            .put("qr", phoneUrl?.let { qr("$it/#k=${pairing.key}") } ?: JSONObject.NULL)
            .put("dns", dnsJson())
            .put("dnsStatus", dnsStatus ?: JSONObject.NULL)
            .put("proxy", proxyJson())
            .put("proxyStatus", proxyStatus ?: JSONObject.NULL)
            .put("vpn", vpnJson())
            .put("settings", store.settings())
            .put("favs", store.favList())
            .put("recent", store.recentCards())
            .put("version", version)
            .put("update", updates.json())
            .put("clock", SimpleDateFormat("HH:mm", Locale.US).format(Date()))
            .put("lang", getString(R.string.lang))
        if (first) section?.let { s.put("section", it); section = null }
        if (first && tutorial && onHome) { s.put("tutorial", true); tutorial = false }
        if (first) langFocus?.let { s.put("focus", it); langFocus = null }
        return s
    }

    private fun qr(text: String): JSONObject {
        qrCache?.let { (t, j) -> if (t == text) return j }
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0))
        val path = StringBuilder()
        for (y in 0 until m.height) for (x in 0 until m.width) if (m[x, y]) path.append("M$x ${y}h1v1h-1z")
        return JSONObject().put("n", m.width).put("path", path.toString()).also { qrCache = text to it }
    }

    // --- sites: recent pages, thumbnails, the URL pill and hints ------------------------------------------------

    private fun pageSeen(url: String, title: String?) {
        if (!url.startsWith("http") || failed) return
        if (store.on("history") && store.remember(url, title)) sendRecent()
        main.removeCallbacks(capture)
        main.postDelayed(capture, 1500)
    }

    private fun pageLoaded(url: String) {
        if (!url.startsWith("http") || menu.shown || videoFull) return
        urlPill.show(url, store.zoom(hostOf(url)))
        if (++loads <= 3 && store.on("hints") && !card.shown && !vpnCard.shown) hint.show(phones > 0)
    }

    /** A ~320×180 picture of the page for "Continue" and the phone. */
    private fun captureThumb() {
        val url = web.url?.takeIf { it.startsWith("http") } ?: return
        if (web.width == 0 || web.height == 0) return
        val bmp = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale(320f / web.width, 180f / web.height)
        c.translate(-web.scrollX.toFloat(), -web.scrollY.toFloat())
        if (runCatching { web.draw(c) }.isFailure) return bmp.recycle()
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 70, out)
        bmp.recycle()
        val data = store.saveThumb(url, out.toByteArray())
        lastThumb = JSONObject().put("t", "thumb").put("url", url).put("data", data)
        server?.broadcast(lastThumb.toString())
        if (onDivan) setState()
    }

    private fun pushPage(force: Boolean = false) {
        val url = web.url.takeUnless(::isDivan) ?: ""
        val msg = JSONObject().put("t", "page").put("url", url).put("title", if (url.isEmpty()) "" else web.title).toString()
        if (msg == lastPage && !force) return // WebView reports the same page many times over
        lastPage = msg
        server?.broadcast(msg)
    }

    /** A link to a file. On a TV that's an app: divan fetches the APK as the page would (its cookies, DNS, proxy)
     *  and hands it to the system installer. Other files have nowhere to go. */
    private fun download(url: String, ua: String, disposition: String?, mime: String?) {
        opening = false
        val name = URLUtil.guessFileName(url, disposition, mime)
        if (mime != APK_MIME && !name.endsWith(".apk", ignoreCase = true)) return showToast(getString(R.string.dl_not_app), 4000)
        if (downloading) return
        downloading = true
        showToast(getString(R.string.dl_start, name), 60_000)
        val apk = File(cacheDir, "download.apk")
        val cookie = CookieManager.getInstance().getCookie(url)
        val referer = web.url?.takeIf { it.startsWith("http") }
        val net = if (viaProxy) Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", proxy.port)) else Proxy.NO_PROXY
        thread {
            val got = runCatching {
                (URL(url).openConnection(net) as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 20_000
                    setRequestProperty("User-Agent", ua)
                    cookie?.let { setRequestProperty("Cookie", it) }
                    referer?.let { setRequestProperty("Referer", it) }
                }.saveTo(apk) { p -> main.post { showToast(getString(R.string.dl_progress, name, p), 60_000) } }
            }.isSuccess
            val app = got && packageManager.getPackageArchiveInfo(apk.path, 0) != null
            main.post {
                downloading = false
                when {
                    !got -> showToast(getString(R.string.dl_failed, name), 5000)
                    !app -> showToast(getString(R.string.dl_bad_apk, name), 5000)
                    else -> {
                        main.removeCallbacks(hideToast)
                        hideToast.run()
                        if (!installApk(apk)) waitingApk = apk
                    }
                }
            }
        }
    }

    private fun loadFailed(why: String) {
        failed = true
        opening = false
        loadBar.progress(100)
        showToast(getString(R.string.load_failed, why), 5000)
        server?.broadcast(JSONObject().put("t", "load").put("err", why).toString())
    }

    private fun showToast(text: String, ms: Long = 2500) {
        toast.text = text
        toast.animate().cancel()
        toast.alpha = 1f
        main.removeCallbacks(hideToast)
        main.postDelayed(hideToast, ms)
    }

    /** Lime line on the TV, plus the phone's "Opening on TV" bar (every 10 % is plenty). */
    private fun loadProgress(p: Int) {
        if (failed && p < 100) return // a refused certificate leaves the load hanging at its last step
        loadBar.progress(p)
        if (p == 100 || p - loadSent >= 10 || p < loadSent) {
            loadSent = p
            server?.broadcast(JSONObject().put("t", "load").put("p", p).put("host", hostOf(web.url)).toString())
        }
        if (p == 100 && opening) {
            opening = false
            main.removeCallbacks(hideToast)
            hideToast.run()
        }
    }

    /** Injected input isn't "user activity" for the screensaver, so hold the screen on for a while after each command. */
    private fun keepScreenOn() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        main.removeCallbacks(releaseScreen)
        main.postDelayed(releaseScreen, 10 * 60_000L)
    }

    private fun lanIp(): String? = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        .filter { it.isUp && !it.isLoopback && !it.name.startsWith("tun") }
        .flatMap { it.inetAddresses.toList() }
        .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress
}
