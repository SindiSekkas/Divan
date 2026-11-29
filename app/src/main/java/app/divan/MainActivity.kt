package app.divan

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.Executor
import kotlin.concurrent.thread
import kotlin.math.hypot

private const val HOME = "https://divan.home/"
private const val REQ_VPN = 7

// ponytail: hand-tuned for a ~350 px phone pad driving a 960 dp wide TV; move to phone settings if they feel off.
private const val CURSOR_GAIN = 2.2f
private const val CURSOR_ACCEL = 0.12f
private const val SCROLL_GAIN = 3f

private const val OK = KeyEvent.KEYCODE_DPAD_CENTER
private val OK_KEYS = setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)
private val ARROWS = setOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT)
private val MEDIA_KEYS = setOf(
    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
    KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
)
private val PHONE_KEYS = mapOf(
    "up" to KeyEvent.KEYCODE_DPAD_UP, "down" to KeyEvent.KEYCODE_DPAD_DOWN, "left" to KeyEvent.KEYCODE_DPAD_LEFT,
    "right" to KeyEvent.KEYCODE_DPAD_RIGHT, "ok" to OK, "back" to KeyEvent.KEYCODE_BACK,
)

class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: SharedPreferences
    private lateinit var root: FrameLayout
    private lateinit var web: TvWebView
    private lateinit var cursor: CursorView
    private lateinit var toast: TextView
    private lateinit var prompt: PromptView
    private lateinit var hud: Hud
    private lateinit var loadBar: LoadBar
    private var loadSent = -1
    private var opening = false // the phone asked to open a page and the "Открываю…" toast is up
    private lateinit var pairing: Pairing
    private var server: RemoteServer? = null
    private val resolver = Resolver()
    private val proxy = LocalProxy(resolver::lookup)
    private var phones = 0

    // the page's own fullscreen button
    private var fullscreen: View? = null
    private var fullscreenCb: WebChromeClient.CustomViewCallback? = null

    // what inject.js reports
    private var video: JSONObject? = null
    private var videoFrame: JavaScriptReplyProxy? = null
    private var inputFrame: JavaScriptReplyProxy? = null
    private var videoFull = false
    private var promptedFor = ""

    private var vpnOn = false
    private var vpnText = "Выключен"

    private var dragging = false
    private var dragDown = 0L
    private var dragX = 0f
    private var dragY = 0f
    private var lastPage = ""
    private val scale get() = resources.displayMetrics.density / 2f // tuned at xhdpi (1080p TV)
    private val releaseScreen = Runnable { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    private val hideToast = Runnable { toast.animate().alpha(0f).setDuration(300) }
    private val onHome get() = web.url == HOME

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        prefs = getSharedPreferences("divan", MODE_PRIVATE)
        val key = prefs.getString("key", null) ?: Pairing.newKey().also { prefs.edit().putString("key", it).apply() }
        pairing = Pairing(key, Pairing.newCode())

        root = FrameLayout(this)
        web = TvWebView(this)
        cursor = CursorView(this)
        prompt = PromptView(this)
        hud = Hud(this)
        toast = label(13f, 600).apply {
            setPadding(dp(16f), dp(9f), dp(16f), dp(9f))
            background = rounded(0xE60D0E10.toInt(), dp(20f).toFloat())
            alpha = 0f
        }
        root.addView(web, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        loadBar = LoadBar(this)
        root.addView(loadBar, FrameLayout.LayoutParams(MATCH_PARENT, dp(3f), Gravity.TOP))
        root.addView(hud, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        root.addView(prompt, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            .apply { bottomMargin = dp(24f) })
        root.addView(cursor, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(toast, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            .apply { topMargin = dp(20f) })
        setContentView(root)
        setupWeb()
        applyNet()
        Vpn.listen { on, text -> main.post { vpnChanged(on, text) } }

        server = RemoteServer.start(assets, pairing, Build.MODEL.replace('_', ' '),
            handler = { m -> main.post { handle(m) } },
            phonesChanged = { n -> main.post { phonesChanged(n) } })
        goHome()
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
    }

    override fun onPause() {
        web.onPause()
        super.onPause()
    }

    override fun onDestroy() {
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
        // Desktop UA: phone layouts look silly on a TV, and the "wv" token makes some sites refuse service.
        settings.userAgentString = settings.userAgentString
            .replace(Regex("\\([^)]*Android[^)]*\\)"), "(X11; Linux x86_64)")
            .replace(" Mobile", "")
            .replace("Version/4.0 ", "")
        setBackgroundColor(Color.parseColor("#0D0E10"))

        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(this, "divan", setOf("*")) { _, msg, _, _, frame ->
                msg.data?.let { runCatching { onPageMessage(JSONObject(it), frame) } }
            }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            val token = Pairing.newKey()
            val js = assets.open("inject.js").bufferedReader().use { it.readText() }.replace("%TOKEN%", token)
            WebViewCompat.addDocumentStartJavaScript(this, js, setOf("*"))
        }

        webViewClient = object : WebViewClient() {
            // intent:, market:, tel: … lead nowhere on a TV
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) =
                r.url.scheme !in setOf("http", "https", "about")

            override fun onPageStarted(v: WebView, url: String, favicon: android.graphics.Bitmap?) {
                if (videoFull) hud.hide()
                video = null; videoFrame = null; inputFrame = null; videoFull = false; promptedFor = ""
                prompt.hide()
                server?.broadcast("""{"t":"video","gone":true}""")
                loadSent = -1
                if (url != HOME) loadProgress(5)
            }

            override fun onReceivedError(v: WebView, r: WebResourceRequest, e: WebResourceError) {
                if (!r.isForMainFrame) return
                opening = false
                loadBar.progress(100)
                showToast("Не открылось: ${e.description}", 5000)
                server?.broadcast(JSONObject().put("t", "load").put("err", e.description.toString()).toString())
            }

            override fun onPageFinished(v: WebView, url: String) {
                if (url == HOME) renderHome() else remember(url, v.title)
                pushPage()
            }

            override fun doUpdateVisitedHistory(v: WebView, url: String, isReload: Boolean) = pushPage()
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
                v.url?.takeIf { it != HOME }?.let { remember(it, title) }
                pushPage()
            }

            override fun onProgressChanged(v: WebView, p: Int) {
                if (v.url != HOME) loadProgress(p)
            }
        }
        requestFocus()
    }

    // --- phone messages -------------------------------------------------------------------------------------

    private fun handle(m: JSONObject) {
        keepScreenOn()
        val x = m.optDouble("x", 0.0).toFloat()
        val y = m.optDouble("y", 0.0).toFloat()
        when (m.optString("t")) {
            "move" -> if (videoFull) hud.flash(video) else {
                val g = (CURSOR_GAIN + hypot(x, y) * CURSOR_ACCEL) * scale
                moveCursor(x * g, y * g)
            }
            "tap" -> if (videoFull) media("toggle") else tap()
            "drag" -> if (!videoFull) drag(m.optInt("p"), x, y)
            "open" -> m.optString("u").takeIf { it.isNotBlank() }?.let {
                val url = toUrl(it)
                opening = true
                showToast("Открываю ${host(url).ifEmpty { url }}…", 30_000)
                server?.broadcast(JSONObject().put("t", "load").put("p", 0).put("host", host(url)).toString())
                web.loadUrl(url)
            }
            "text" -> insertText(m.optString("s"))
            "key" -> when (val k = m.optString("k")) {
                "home" -> goHome()
                "enter" -> key(KeyEvent.KEYCODE_ENTER)
                "del" -> key(KeyEvent.KEYCODE_DEL)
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
            "vpnconf" -> saveVpn(m)
            "vpn" -> if (m.optBoolean("on")) startVpn() else Vpn.stop(this)
        }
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

    // --- keys: TV remote and the phone's arrows end up here ----------------------------------------------------

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val code = e.keyCode
        val ours = code in ARROWS || code in OK_KEYS || code in MEDIA_KEYS || code == KeyEvent.KEYCODE_BACK
        val busy = videoFull || prompt.shown || fullscreen != null
        if (!ours) return super.dispatchKeyEvent(e)
        // On the home screen the tiles take arrows/OK themselves (focus navigation in home.html). Hand the key to the
        // page and consume it: when the page has nowhere to go (Up from the top row) Android would otherwise run its
        // own focus search and the focus would jump sideways.
        if (!busy && onHome && code != KeyEvent.KEYCODE_BACK) {
            web.dispatchKeyEvent(e)
            return true
        }
        if (code == KeyEvent.KEYCODE_BACK && !busy && onHome && !web.canGoBack()) return super.dispatchKeyEvent(e)
        if (e.action == KeyEvent.ACTION_DOWN && (e.repeatCount == 0 || code in ARROWS)) press(code, e.repeatCount)
        return true
    }

    private fun press(code: Int, repeat: Int) {
        keepScreenOn()
        val c = if (code in OK_KEYS) OK else code
        if (prompt.shown) {
            when (c) {
                OK -> return enterFull()
                KeyEvent.KEYCODE_BACK -> return prompt.hide()
                else -> prompt.hide()
            }
        }
        if (videoFull) {
            when (c) {
                OK, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> media("toggle")
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> media("seek") { put("d", -10) }
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> media("seek") { put("d", 10) }
                KeyEvent.KEYCODE_BACK -> exitFull()
                else -> hud.flash(video)
            }
            return
        }
        if (c in MEDIA_KEYS) return media(if (c == KeyEvent.KEYCODE_MEDIA_REWIND || c == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) "seek" else "toggle") {
            if (c == KeyEvent.KEYCODE_MEDIA_REWIND) put("d", -10)
            if (c == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) put("d", 10)
        }
        if (onHome && fullscreen == null && c != KeyEvent.KEYCODE_BACK) return key(c) // phone arrows on the home tiles
        val dx = when (c) { KeyEvent.KEYCODE_DPAD_LEFT -> -1; KeyEvent.KEYCODE_DPAD_RIGHT -> 1; else -> 0 }
        val dy = when (c) { KeyEvent.KEYCODE_DPAD_UP -> -1; KeyEvent.KEYCODE_DPAD_DOWN -> 1; else -> 0 }
        when {
            c == OK -> tap()
            c == KeyEvent.KEYCODE_BACK -> back()
            else -> {
                val step = (14 + repeat.coerceAtMost(25) * 4) * scale * 2
                val atEdge = (dy < 0 && cursor.cy <= 0f) || (dy > 0 && cursor.cy >= root.height - 1)
                if (atEdge) web.evaluateJavascript("scrollBy({top:${dy * 400},behavior:'smooth'})", null)
                else moveCursor(dx * step, dy * step)
            }
        }
    }

    // --- video ------------------------------------------------------------------------------------------------

    private fun onPageMessage(m: JSONObject, frame: JavaScriptReplyProxy) {
        when (m.optString("t")) {
            "video" -> {
                video = m
                videoFrame = frame
                val dur = m.optDouble("dur", 0.0)
                // a real video, not a muted preview or a 10-second clip
                val worth = m.optBoolean("playing") && !m.optBoolean("muted") && (dur == 0.0 || dur > 45) && m.optInt("w") >= 320
                val src = m.optString("src")
                if (worth && !videoFull && fullscreen == null && src != promptedFor) {
                    promptedFor = src
                    prompt.show()
                }
                if (videoFull) hud.update(m)
                server?.broadcast(JSONObject(m.toString()).put("full", videoFull).toString())
            }
            "focus" -> {
                if (m.optBoolean("editable")) inputFrame = frame
                server?.broadcast(JSONObject().put("t", "focus").put("editable", m.optBoolean("editable")).toString())
            }
        }
    }

    private fun media(c: String, extra: JSONObject.() -> Unit = {}) {
        val frame = videoFrame ?: return
        frame.postMessage(JSONObject().put("c", c).apply(extra).toString())
        if (videoFull) hud.flash(video)
    }

    private fun enterFull() {
        prompt.hide()
        val frame = videoFrame ?: return
        frame.postMessage("""{"c":"full"}""")
        videoFull = true
        cursor.hide()
        hud.flash(video)
        video?.let { server?.broadcast(JSONObject(it.toString()).put("full", true).toString()) }
    }

    private fun exitFull() {
        videoFrame?.postMessage("""{"c":"exit"}""")
        videoFull = false
        hud.hide()
        video?.let { server?.broadcast(JSONObject(it.toString()).put("full", false).toString()) }
    }

    // --- DNS and VPN ------------------------------------------------------------------------------------------

    /** Points the WebView at the local proxy whenever that has a job: own DNS and/or an outside proxy. */
    private fun applyNet() {
        val id = prefs.getString("dns", "sys")!!
        val doh = if (id == "sys") null else PRESETS[id]?.url ?: prefs.getString("dnsUrl", null)
        resolver.use(doh, PRESETS[id]?.bootstrap.orEmpty())
        proxy.upstream = if (prefs.getBoolean("proxyOn", false)) Upstream.parse(prefs.getString("proxy", "")!!) else null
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
            else -> dohUrl(custom) ?: return reply("dnsres", false, "Нужен адрес DNS-over-HTTPS или IP")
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
                    reply("dnsres", true, "Работает · ответ за $ms мс")
                    showToast("DNS: ${dnsName()}")
                } else {
                    reply("dnsres", false, "Сервер не ответил: ${r.exceptionOrNull()?.message ?: "ошибка"}")
                }
                pushState()
            }
        }
    }

    /** Checks the proxy first (opens a tunnel to example.com:443 through it) and only switches when that works. */
    private fun setProxy(on: Boolean, input: String) {
        if (!on) {
            prefs.edit().putBoolean("proxyOn", false).apply()
            applyNet()
            reply("proxyres", true, "Прокси выключен")
            showToast("Прокси выключен")
            return pushState()
        }
        val raw = input.ifBlank { prefs.getString("proxy", "")!! }
        val up = Upstream.parse(raw) ?: return reply("proxyres", false, "Нужен адрес вида socks5://логин:пароль@host:1080")
        thread {
            val t0 = SystemClock.elapsedRealtime()
            val r = runCatching { up.open("example.com", 443).close() }
            val ms = SystemClock.elapsedRealtime() - t0
            main.post {
                if (r.isSuccess) {
                    prefs.edit().putString("proxy", raw).putBoolean("proxyOn", true).apply()
                    applyNet()
                    reply("proxyres", true, "Работает · соединение за $ms мс")
                    showToast("Прокси включён")
                } else {
                    reply("proxyres", false, "Не работает: ${r.exceptionOrNull()?.message ?: "прокси оборвал соединение"}")
                }
                pushState()
            }
        }
    }

    private fun dnsName() = when (val id = prefs.getString("dns", "sys")) {
        "sys", null -> "как в системе"
        "custom" -> Uri.parse(prefs.getString("dnsUrl", "")).host ?: "свой"
        else -> PRESETS[id]?.name ?: id
    }

    private fun saveVpn(m: JSONObject) {
        val text = m.optString("text")
        val user = m.optString("user")
        val pass = m.optString("pass")
        val err = Vpn.check(this, text, user, pass)
        if (err != null) return reply("vpnres", false, err)
        prefs.edit().putString("ovpn", text).putString("ovpnName", m.optString("name").ifBlank { "профиль" })
            .putString("ovpnUser", user).putString("ovpnPass", pass).apply()
        reply("vpnres", true, "Профиль сохранён")
        pushState()
    }

    private fun startVpn() {
        val text = prefs.getString("ovpn", null) ?: return reply("vpnres", false, "Сначала загрузите файл .ovpn")
        val ask = VpnService.prepare(this)
        if (ask != null) {
            vpnText = "Подтвердите на телевизоре"
            pushState()
            @Suppress("DEPRECATION")
            return startActivityForResult(ask, REQ_VPN)
        }
        runCatching { Vpn.start(this, text, prefs.getString("ovpnUser", "")!!, prefs.getString("ovpnPass", "")!!) }
            .onFailure { reply("vpnres", false, it.message ?: "Не удалось запустить") }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_VPN) return
        if (resultCode == RESULT_OK) startVpn() else vpnChanged(false, "Разрешение не дано")
    }

    private fun vpnChanged(on: Boolean, text: String) {
        if (on != vpnOn) showToast(if (on) "VPN включён" else "VPN выключен")
        vpnOn = on
        vpnText = text
        pushState()
    }

    private fun reply(t: String, ok: Boolean, text: String) {
        server?.broadcast(JSONObject().put("t", t).put("ok", ok).put("text", text).toString())
    }

    private fun pushState() {
        val s = JSONObject().put("t", "state")
            .put("dns", JSONObject().put("id", prefs.getString("dns", "sys")).put("url", prefs.getString("dnsUrl", "")).put("name", dnsName()))
            .put("vpn", JSONObject().put("has", prefs.contains("ovpn")).put("name", prefs.getString("ovpnName", ""))
                .put("user", prefs.getString("ovpnUser", "")).put("on", vpnOn).put("text", vpnText))
            .put("proxy", JSONObject().put("on", proxy.upstream != null)
                .put("label", Upstream.parse(prefs.getString("proxy", "")!!)?.label ?: ""))
        server?.broadcast(s.toString())
        if (onHome) renderHome()
    }

    // --- home screen ----------------------------------------------------------------------------------------

    private fun goHome() {
        val ip = lanIp()
        val url = if (ip != null && server != null) "http://$ip:${server!!.listeningPort}" else null
        var html = assets.open("home.html").bufferedReader().use { it.readText() }
            .replace("{{URL}}", url ?: "нет сети")
            .replace("{{CODE}}", pairing.code)
            .replace("{{CODE_BOXES}}", pairing.code.map { "<span>$it</span>" }.joinToString(""))
            .replace("{{RECENT}}", recentHtml())
        if (url != null) {
            val m = QRCodeWriter().encode("$url/#k=${pairing.key}", BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0))
            val path = StringBuilder()
            for (y in 0 until m.height) for (x in 0 until m.width) if (m[x, y]) path.append("M$x ${y}h1v1h-1z")
            html = html.replace("{{QRN}}", m.width.toString()).replace("{{QR}}", path.toString())
        }
        web.loadDataWithBaseURL(HOME, html, "text/html", "utf-8", HOME)
    }

    private fun renderHome() {
        val s = JSONObject().put("phones", phones).put("dns", if (prefs.getString("dns", "sys") == "sys") "" else dnsName())
            .put("vpn", vpnOn).put("proxy", proxy.upstream != null)
        web.evaluateJavascript("setState($s)", null)
    }

    private fun remember(url: String, title: String?) {
        if (!url.startsWith("http")) return
        val old = JSONArray(prefs.getString("recent", "[]"))
        val list = JSONArray().put(JSONObject().put("u", url).put("t", title?.takeIf { it.isNotBlank() } ?: url))
        for (i in 0 until old.length()) {
            val o = old.getJSONObject(i)
            if (o.getString("u") != url && list.length() < 6) list.put(o)
        }
        prefs.edit().putString("recent", list.toString()).apply()
    }

    private fun recentHtml(): String {
        val list = JSONArray(prefs.getString("recent", "[]"))
        if (list.length() == 0) return ""
        val e = TextUtils::htmlEncode
        val items = (0 until minOf(3, list.length())).joinToString("") { i ->
            val o = list.getJSONObject(i)
            val u = o.getString("u")
            val host = Uri.parse(u).host?.removePrefix("www.") ?: u
            """<a href="${e(u)}"><b>${e(o.optString("t", host))}</b><small>${e(host)}</small></a>"""
        }
        return """<h2>Недавние</h2><nav class="recent">$items</nav>"""
    }

    private fun phonesChanged(n: Int) {
        if (n > phones) showToast("Телефон подключён")
        phones = n
        if (onHome) renderHome()
        pushPage(force = true) // a phone that just joined needs to hear it too
        pushState()
        video?.let { server?.broadcast(JSONObject(it.toString()).put("full", videoFull).toString()) }
    }

    private fun pushPage(force: Boolean = false) {
        val url = web.url.takeUnless { it == HOME } ?: ""
        val msg = JSONObject().put("t", "page").put("url", url).put("title", if (url.isEmpty()) "" else web.title).toString()
        if (msg == lastPage && !force) return // WebView reports the same page many times over
        lastPage = msg
        server?.broadcast(msg)
    }

    private fun showToast(text: String, ms: Long = 2500) {
        toast.text = text
        toast.animate().cancel()
        toast.alpha = 1f
        main.removeCallbacks(hideToast)
        main.postDelayed(hideToast, ms)
    }

    private fun host(url: String?) = url?.let { Uri.parse(it).host?.removePrefix("www.") } ?: ""

    /** Lime line on the TV, plus the phone's "Открывается на ТВ" bar (every 10 % is plenty). */
    private fun loadProgress(p: Int) {
        loadBar.progress(p)
        if (p == 100 || p - loadSent >= 10 || p < loadSent) {
            loadSent = p
            server?.broadcast(JSONObject().put("t", "load").put("p", p).put("host", host(web.url)).toString())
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
