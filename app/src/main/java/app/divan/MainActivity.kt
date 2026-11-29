package app.divan

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.math.hypot

private const val HOME = "https://divan.home/"

// ponytail: hand-tuned for a ~350 px phone pad driving a 960 dp wide TV; move to phone settings if they feel off.
private const val CURSOR_GAIN = 2.2f
private const val CURSOR_ACCEL = 0.12f
private const val SCROLL_GAIN = 3f

class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var web: TvWebView
    private lateinit var cursor: CursorView
    private lateinit var toast: TextView
    private lateinit var pairing: Pairing
    private var server: RemoteServer? = null
    private var phones = 0
    private var fullscreen: View? = null
    private var fullscreenCb: WebChromeClient.CustomViewCallback? = null
    private var dragging = false
    private var dragDown = 0L
    private var dragX = 0f
    private var dragY = 0f
    private val scale get() = resources.displayMetrics.density / 2f // tuned at xhdpi (1080p TV)
    private val releaseScreen = Runnable { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    private val hideToast = Runnable { toast.animate().alpha(0f).setDuration(300) }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val prefs = getSharedPreferences("divan", MODE_PRIVATE)
        val key = prefs.getString("key", null) ?: Pairing.newKey().also { prefs.edit().putString("key", it).apply() }
        pairing = Pairing(key, Pairing.newCode())

        val d = resources.displayMetrics.density
        root = FrameLayout(this)
        web = TvWebView(this)
        cursor = CursorView(this)
        toast = TextView(this).apply {
            setTextColor(Color.parseColor("#F2F2EE"))
            textSize = 12f
            setPadding((14 * d).toInt(), (8 * d).toInt(), (14 * d).toInt(), (8 * d).toInt())
            background = GradientDrawable().apply { setColor(Color.parseColor("#E60D0E10")); cornerRadius = 20 * d }
            alpha = 0f
        }
        root.addView(web, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(cursor, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.addView(toast, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            .apply { topMargin = (20 * d).toInt() })
        setContentView(root)
        setupWeb()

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
        webViewClient = object : WebViewClient() {
            // intent:, market:, tel: … lead nowhere on a TV
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) =
                r.url.scheme !in setOf("http", "https", "about")

            override fun onPageFinished(v: WebView, url: String) {
                if (url == HOME) renderHome()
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

            override fun onReceivedTitle(v: WebView, title: String?) = pushPage()
        }
    }

    // --- phone messages -------------------------------------------------------------------------------------

    private fun handle(m: JSONObject) {
        keepScreenOn()
        val x = m.optDouble("x", 0.0).toFloat()
        val y = m.optDouble("y", 0.0).toFloat()
        when (m.optString("t")) {
            "move" -> {
                val g = (CURSOR_GAIN + hypot(x, y) * CURSOR_ACCEL) * scale
                moveCursor(x * g, y * g)
            }
            "tap" -> tap()
            "drag" -> drag(m.optInt("p"), x, y)
            "open" -> m.optString("u").takeIf { it.isNotBlank() }?.let { web.loadUrl(toUrl(it)) }
            "text" -> insertText(m.optString("s"))
            "key" -> when (m.optString("k")) {
                "back" -> back()
                "home" -> goHome()
                "enter" -> key(KeyEvent.KEYCODE_ENTER)
                "del" -> key(KeyEvent.KEYCODE_DEL)
            }
        }
    }

    private fun target(): View = fullscreen ?: web

    private fun moveCursor(dx: Float, dy: Float) {
        cursor.moveBy(dx, dy)
        val t = SystemClock.uptimeMillis()
        val e = MotionEvent.obtain(t, t, MotionEvent.ACTION_HOVER_MOVE, cursor.cx, cursor.cy, 0)
        e.source = InputDevice.SOURCE_MOUSE // lets hover menus and players' hover controls work
        target().dispatchGenericMotionEvent(e)
        e.recycle()
    }

    private fun touch(action: Int, x: Float, y: Float, down: Long) {
        val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
        e.source = InputDevice.SOURCE_TOUCHSCREEN
        target().dispatchTouchEvent(e)
        e.recycle()
    }

    private fun tap() {
        cursor.pulse()
        val t = SystemClock.uptimeMillis()
        val x = cursor.cx
        val y = cursor.cy
        touch(MotionEvent.ACTION_DOWN, x, y, t)
        main.postDelayed({ touch(MotionEvent.ACTION_UP, x, y, t) }, 30)
    }

    /** Two-finger scroll = a finger drag at the cursor, so flings, carousels and inner scroll boxes all just work. */
    private fun drag(phase: Int, dx: Float, dy: Float) {
        when (phase) {
            0 -> { dragging = false; dragDown = 0L; dragX = cursor.cx; dragY = cursor.cy }
            1 -> {
                if (dragDown == 0L) { // touch down only once the fingers move, so a still two-finger touch isn't a click
                    dragDown = SystemClock.uptimeMillis()
                    dragging = true
                    touch(MotionEvent.ACTION_DOWN, dragX, dragY, dragDown)
                }
                dragX += dx * SCROLL_GAIN * scale
                dragY += dy * SCROLL_GAIN * scale
                touch(MotionEvent.ACTION_MOVE, dragX, dragY, dragDown)
            }
            else -> {
                if (dragging) touch(MotionEvent.ACTION_UP, dragX, dragY, dragDown)
                dragging = false
                dragDown = 0L
            }
        }
    }

    private fun insertText(s: String) = web.evaluateJavascript(
        "(()=>{let d=document;while(d.activeElement&&d.activeElement.contentDocument)d=d.activeElement.contentDocument;" +
            "d.execCommand('insertText',false,${JSONObject.quote(s)})})()", null
    )

    private fun key(code: Int) {
        web.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        web.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun back() {
        when {
            fullscreen != null -> fullscreenCb?.onCustomViewHidden()
            web.canGoBack() -> web.goBack()
            web.url != HOME -> goHome()
        }
    }

    // --- TV remote: D-pad moves the cursor, OK clicks, pushing past the top/bottom edge scrolls ------------------

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val dx = when (e.keyCode) { KeyEvent.KEYCODE_DPAD_LEFT -> -1; KeyEvent.KEYCODE_DPAD_RIGHT -> 1; else -> 0 }
        val dy = when (e.keyCode) { KeyEvent.KEYCODE_DPAD_UP -> -1; KeyEvent.KEYCODE_DPAD_DOWN -> 1; else -> 0 }
        val ok = e.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || e.keyCode == KeyEvent.KEYCODE_ENTER
        val isBack = e.keyCode == KeyEvent.KEYCODE_BACK
        val exits = isBack && fullscreen == null && !web.canGoBack() && web.url == HOME
        if ((dx == 0 && dy == 0 && !ok && !isBack) || exits) return super.dispatchKeyEvent(e)
        if (e.action == KeyEvent.ACTION_DOWN) {
            keepScreenOn()
            when {
                ok -> if (e.repeatCount == 0) tap()
                isBack -> if (e.repeatCount == 0) back()
                else -> {
                    val step = (14 + e.repeatCount.coerceAtMost(25) * 4) * scale * 2
                    val atEdge = (dy < 0 && cursor.cy <= 0f) || (dy > 0 && cursor.cy >= root.height - 1)
                    if (atEdge) web.evaluateJavascript("scrollBy({top:${dy * 400},behavior:'smooth'})", null)
                    else moveCursor(dx * step, dy * step)
                }
            }
        }
        return true
    }

    // --- home screen ----------------------------------------------------------------------------------------

    private fun goHome() {
        val ip = lanIp()
        val url = if (ip != null && server != null) "http://$ip:${server!!.listeningPort}" else null
        var html = assets.open("home.html").bufferedReader().use { it.readText() }
            .replace("{{URL}}", url ?: "нет сети")
            .replace("{{CODE}}", pairing.code)
            .replace("{{CODE_BOXES}}", pairing.code.map { "<span>$it</span>" }.joinToString(""))
        if (url != null) {
            val m = QRCodeWriter().encode("$url/#k=${pairing.key}", BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0))
            val path = StringBuilder()
            for (y in 0 until m.height) for (x in 0 until m.width) if (m[x, y]) path.append("M$x ${y}h1v1h-1z")
            html = html.replace("{{QRN}}", m.width.toString()).replace("{{QR}}", path.toString())
        }
        web.loadDataWithBaseURL(HOME, html, "text/html", "utf-8", HOME)
    }

    private fun renderHome() = web.evaluateJavascript("setPhones($phones)", null)

    private fun phonesChanged(n: Int) {
        if (n > phones) showToast("Телефон подключён")
        phones = n
        if (web.url == HOME) renderHome()
        pushPage(force = true) // a phone that just joined needs to hear it too
    }

    private var lastPage = ""

    private fun pushPage(force: Boolean = false) {
        val url = web.url.takeUnless { it == HOME } ?: ""
        val msg = JSONObject().put("t", "page").put("url", url).put("title", if (url.isEmpty()) "" else web.title).toString()
        if (msg == lastPage && !force) return // WebView reports the same page many times over
        lastPage = msg
        server?.broadcast(msg)
    }

    private fun showToast(text: String) {
        toast.text = text
        toast.animate().cancel()
        toast.alpha = 1f
        main.removeCallbacks(hideToast)
        main.postDelayed(hideToast, 2500)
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
