package app.divan

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.LinearInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import kotlin.math.roundToInt

// Native overlays drawn over the page. Sizes are the design's px / 2 (the TV is 1920×1080 at density 2).

private const val LEFT = KeyEvent.KEYCODE_DPAD_LEFT
private const val RIGHT = KeyEvent.KEYCODE_DPAD_RIGHT
private const val UP = KeyEvent.KEYCODE_DPAD_UP
private const val DOWN = KeyEvent.KEYCODE_DPAD_DOWN
private const val OK = KeyEvent.KEYCODE_DPAD_CENTER
private const val BACK = KeyEvent.KEYCODE_BACK
private const val WHITE12 = 0x1FFFFFFF
private const val SOFT = 0xFFC9CCD1.toInt()

private fun lp(w: Int, h: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)

private fun View.fadeIn() {
    animate().cancel()
    animate().alpha(1f).setDuration(200)
}

private fun View.fadeOut() {
    animate().cancel()
    animate().alpha(0f).setDuration(250)
}

private fun TextView.mono() = apply { typeface = Typeface.MONOSPACE }

/** "host/path" with the host bright and the rest muted, as in the design's URL bars. */
fun prettyUrl(url: String?): CharSequence {
    val u = Uri.parse(url ?: return "")
    val host = u.host?.removePrefix("www.") ?: return url
    val rest = u.path.orEmpty().let { if (it == "/") "" else it } + (u.query?.let { "?$it" } ?: "")
    return SpannableStringBuilder(host).append(rest, ForegroundColorSpan(MUTED), 0)
}

/** Icon + text pill: the "Controlled from your phone" chip and the top-right media toast. */
fun Context.chip(iconRes: Int, text: String, bg: Int, border: Boolean) = LinearLayout(this).apply {
    gravity = Gravity.CENTER_VERTICAL
    background = rounded(bg, dp(16f).toFloat(), if (border) maxOf(1, dp(0.5f)) else 0, LINE)
    setPadding(dp(10f), 0, dp(12f), 0)
    addView(icon(iconRes, ACCENT), lp(dp(11f), dp(11f)))
    addView(label(10f, 500).apply { this.text = text }, lp(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = dp(6f) })
}

/** A dark circle with an icon: the back and reload buttons of the URL pill. */
private fun Context.roundIcon(res: Int, size: Float) = FrameLayout(this).apply {
    background = rounded(RAISED, dp(14f).toFloat())
    addView(icon(res), FrameLayout.LayoutParams(dp(size), dp(size), Gravity.CENTER))
}

/** URL pill at the top for 3 s after a page loads (design Browse). Display only. */
class UrlPill(ctx: Context) : LinearLayout(ctx) {
    private val lock = ctx.icon(R.drawable.ic_lock, MUTED)
    private val url = ctx.label(12f, 400).mono().apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        maxWidth = ctx.dp(560f)
    }
    private val zoom = ctx.label(11f, 600, TEXT2)
    private val hide = Runnable { fadeOut() }

    init {
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(GLASS, ctx.dp(20f).toFloat())
        setPadding(ctx.dp(6f), 0, ctx.dp(6f), 0)
        addView(ctx.roundIcon(R.drawable.ic_back, 13f), lp(ctx.dp(28f), ctx.dp(28f)))
        addView(lock, lp(ctx.dp(11f), ctx.dp(11f)).apply { leftMargin = ctx.dp(11f) })
        addView(url, lp(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = ctx.dp(6f); rightMargin = ctx.dp(10f) })
        addView(View(ctx).apply { setBackgroundColor(LINE) }, lp(maxOf(1, ctx.dp(0.5f)), ctx.dp(16f)))
        addView(zoom, lp(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = ctx.dp(8f); rightMargin = ctx.dp(8f) })
        addView(ctx.roundIcon(R.drawable.ic_reload, 12f), lp(ctx.dp(28f), ctx.dp(28f)))
        alpha = 0f
    }

    fun show(u: String, z: Double) {
        lock.visibility = if (u.startsWith("https:")) VISIBLE else GONE
        url.text = prettyUrl(u)
        zoom.text = "${(z * 100).roundToInt()}%"
        fadeIn()
        removeCallbacks(hide)
        postDelayed(hide, 3000)
    }

    fun hide() {
        removeCallbacks(hide)
        fadeOut()
    }
}

/** Scroll position on the right edge with a % chip, while the page scrolls (design Browse). */
class ScrollRail(ctx: Context) : View(ctx) {
    private var f = 0f
    private val d = resources.displayMetrics.density
    // the design's track and thumb are for a light page; a grey track and an outlined thumb show on dark ones too
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40808080 }
    private val thumb = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = INK }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = d; color = 0x55F2F2EE }
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = INK }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ACCENT
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10f, resources.displayMetrics)
        typeface = ctx.font(false, 700)
        fontVariationSettings = "'wght' 700"
        textAlign = Paint.Align.CENTER
    }
    private val fade = Runnable { fadeOut() }

    init {
        alpha = 0f
    }

    fun show(y: Double, max: Double) {
        f = (y / max).toFloat().coerceIn(0f, 1f)
        invalidate()
        animate().cancel()
        alpha = 1f
        removeCallbacks(fade)
        postDelayed(fade, 1200)
    }

    fun hide() {
        removeCallbacks(fade)
        animate().cancel()
        alpha = 0f
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val rw = 5 * d
        val x0 = w - rw
        c.drawRoundRect(x0, 0f, w, height.toFloat(), rw / 2, rw / 2, track)
        val th = 75 * d
        val top = (height - th) * f
        c.drawRoundRect(x0, top, w, top + th, rw / 2, rw / 2, thumb)
        c.drawRoundRect(x0, top, w, top + th, rw / 2, rw / 2, edge)
        val label = "${(f * 100).roundToInt()}%"
        val cw = text.measureText(label) + 16 * d
        val ch = 24 * d
        val right = x0 - 12 * d
        val y = top + 25.5f * d
        c.drawRoundRect(right - cw, y, right, y + ch, ch / 2, ch / 2, chip)
        c.drawText(label, right - cw / 2, y + ch / 2 - (text.ascent() + text.descent()) / 2, text)
    }
}

/** Gesture hints at the bottom on the first page loads (design Browse). */
class HintPill(ctx: Context) : LinearLayout(ctx) {
    private val hide = Runnable { fadeOut() }

    init {
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(GLASS, ctx.dp(20f).toFloat())
        setPadding(ctx.dp(18f), 0, ctx.dp(18f), 0)
        alpha = 0f
    }

    fun show(phone: Boolean) {
        removeAllViews()
        val items = if (phone) listOf(
            R.drawable.ic_cursor to R.string.hint_swipe,
            R.drawable.ic_updown to R.string.hint_two_fingers,
            R.drawable.ic_keyboard to R.string.hint_type,
        ) else listOf(
            R.drawable.ic_cursor to R.string.hint_arrows,
            R.drawable.ic_full to R.string.hint_ok,
            R.drawable.ic_sliders to R.string.hint_menu,
        )
        items.forEachIndexed { i, (res, text) ->
            addView(context.icon(res, ACCENT), lp(context.dp(13f), context.dp(13f)).apply { if (i > 0) leftMargin = context.dp(20f) })
            addView(context.label(11f, 500).apply { setText(text) }, lp(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = context.dp(6f) })
        }
        fadeIn()
        removeCallbacks(hide)
        postDelayed(hide, 6000)
    }

    fun hide() {
        removeCallbacks(hide)
        fadeOut()
    }
}

/** A question at the bottom of a site: "Watch full screen?" (design VideoFound), "Websites don't open" (VPN). It goes
 *  away by itself after [ms] (0 = it stays). [done] runs once when it's gone: 0 = the first button, 1 = the second,
 *  −1 = neither. */
class AskCard(ctx: Context, iconRes: Int, iconBg: Int, private val ms: Long, private val done: (Int) -> Unit) : FrameLayout(ctx) {
    var shown = false
        private set
    private val title = ctx.label(16f, 700).apply { maxLines = 2; setLineSpacing(0f, 0.95f) }
    private val sub = ctx.label(11f, 500, MUTED).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
    private val yesText = ctx.label(12f, 700).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; maxWidth = ctx.dp(180f) }
    private val yes = LinearLayout(ctx).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.dp(21f), 0, ctx.dp(13f), 0)
        addView(yesText)
        addView(ctx.label(9f, 600, ACCENT, display = true).apply {
            text = "OK"
            gravity = Gravity.CENTER
            minWidth = ctx.dp(28f)
            setPadding(ctx.dp(6f), 0, ctx.dp(6f), 0)
            background = rounded(INK, ctx.dp(12f).toFloat())
        }, lp(WRAP_CONTENT, ctx.dp(24f)).apply { leftMargin = ctx.dp(8f) })
    }
    private val no = ctx.label(12f, 600).apply {
        gravity = Gravity.CENTER
        setPadding(ctx.dp(21f), 0, ctx.dp(21f), 0)
    }
    private val line = View(ctx).apply { setBackgroundColor(ACCENT); pivotX = 0f }
    private var at = 0
    private val timeout = Runnable { hide() }

    init {
        background = rounded(CARD, ctx.dp(20f).toFloat(), maxOf(1, ctx.dp(0.5f)), LINE)
        clipToOutline = true
        val row = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(20f), 0, ctx.dp(15f), 0)
            addView(FrameLayout(ctx).apply {
                background = rounded(iconBg, ctx.dp(14f).toFloat())
                addView(ctx.icon(iconRes, INK), LayoutParams(ctx.dp(20f), ctx.dp(20f), Gravity.CENTER))
            }, lp(ctx.dp(44f), ctx.dp(44f)))
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(title)
                addView(sub, lp(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = ctx.dp(4f) })
            }, lp(0, WRAP_CONTENT, 1f).apply { leftMargin = ctx.dp(14f) })
            addView(yes, lp(WRAP_CONTENT, ctx.dp(50f)).apply { leftMargin = ctx.dp(9f) })
            addView(no, lp(WRAP_CONTENT, ctx.dp(50f)).apply { leftMargin = ctx.dp(4f) })
        }
        addView(row, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(line, LayoutParams(MATCH_PARENT, ctx.dp(2f), Gravity.BOTTOM))
        alpha = 0f
    }

    fun show(ask: String, text: String, first: String, second: String) {
        title.text = ask
        sub.text = text
        yesText.text = first
        no.text = second
        at = 0
        render()
        shown = true
        fadeIn()
        line.animate().cancel()
        line.scaleX = if (ms > 0) 1f else 0f
        removeCallbacks(timeout)
        if (ms == 0L) return
        line.animate().scaleX(0f).setDuration(ms).setInterpolator(LinearInterpolator())
        postDelayed(timeout, ms)
    }

    fun hide(button: Int = -1) {
        if (!shown) return
        shown = false
        removeCallbacks(timeout)
        fadeOut()
        done(button)
    }

    /** A tap of the phone's cursor at [x], [y] on the screen: true when the card is there, and so the tap isn't the page's. */
    fun tap(x: Float, y: Float): Boolean {
        fun hit(v: View) = Rect().also(v::getGlobalVisibleRect).contains(x.toInt(), y.toInt())
        if (!shown || !hit(this)) return false
        if (hit(yes)) hide(0) else if (hit(no)) hide(1)
        return true
    }

    /** true when the card used the key; any other key closes it and goes on to the page. */
    fun key(c: Int): Boolean {
        when (c) {
            LEFT, RIGHT -> { at = if (c == LEFT) 0 else 1; render() }
            OK -> hide(at)
            BACK -> hide()
            else -> { hide(); return false }
        }
        return true
    }

    private fun render() {
        yes.background = context.ringed(if (at == 0) ACCENT else RAISED, 20f, at == 0)
        yesText.setTextColor(if (at == 0) INK else PAPER)
        no.background = context.ringed(if (at == 1) ACCENT else RAISED, 20f, at == 1)
        no.setTextColor(if (at == 1) INK else PAPER)
    }
}

/** The page menu (design TvMenu): address bar on top, actions at the bottom. [act] gets the chosen action's name. */
class PageMenu(ctx: Context, private val act: (String) -> Unit) : FrameLayout(ctx) {
    var shown = false
        private set
    var editing = false
        private set
    private var url = ""
    private var at = 0 // -1 = the address bar
    private var lastAt = 0
    private val imm = ctx.getSystemService(InputMethodManager::class.java)
    private val items = ArrayList<Pair<String, (Boolean) -> Unit>>()

    private val urlText = ctx.label(14f, 400).mono().apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
    private val lock = ctx.icon(R.drawable.ic_lock, MUTED)
    val edit = EditText(ctx).apply {
        textSize = 14f
        setTextColor(PAPER)
        typeface = Typeface.MONOSPACE
        background = null
        setPadding(0, 0, 0, 0)
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        highlightColor = 0x66D7FF3F
        visibility = GONE
        setOnEditorActionListener { _, _, _ -> act("go"); true }
    }
    private val chip = ctx.label(10.5f, 600, TEXT2).apply {
        setText(R.string.menu_address)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.dp(13f), 0, ctx.dp(13f), 0)
    }
    private val bar = LinearLayout(ctx).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.dp(16f), 0, ctx.dp(8f), 0)
        addView(lock, lp(ctx.dp(13f), ctx.dp(13f)).apply { rightMargin = ctx.dp(9f) })
        addView(urlText, lp(0, WRAP_CONTENT, 1f))
        addView(edit, lp(0, WRAP_CONTENT, 1f))
        addView(chip, lp(WRAP_CONTENT, ctx.dp(32f)).apply { leftMargin = ctx.dp(9f) })
    }
    private val favIcon: ImageView
    private val favLabel: TextView
    private val arrowsIcon: ImageView
    private val arrowsLabel: TextView
    private val zoomText = ctx.label(12f, 700).apply { gravity = Gravity.CENTER; fontFeatureSettings = "tnum" }
    private val zoomLabel = ctx.label(10f, 600).apply { setText(R.string.menu_zoom); gravity = Gravity.CENTER }

    init {
        setBackgroundColor(0x9E0D0E10.toInt()) // rgba(13,14,16,.62)
        addView(bar, LayoutParams(MATCH_PARENT, ctx.dp(48f), Gravity.TOP).apply {
            leftMargin = ctx.dp(56f); rightMargin = ctx.dp(56f); topMargin = ctx.dp(24f)
        })
        val nav = LinearLayout(ctx).apply {
            background = rounded(SURFACE, ctx.dp(22f).toFloat(), maxOf(1, ctx.dp(0.5f)), LINE)
            setPadding(ctx.dp(18f), ctx.dp(9f), ctx.dp(18f), ctx.dp(14f))
        }
        fun add(v: View, w: Float) = nav.addView(v, lp(ctx.dp(w), WRAP_CONTENT).apply { if (nav.childCount > 0) leftMargin = ctx.dp(9f) })
        add(circle("back", R.drawable.ic_back, R.string.menu_back).first, 66f)
        add(circle("forward", R.drawable.ic_forward, R.string.menu_forward).first, 66f)
        add(circle("reload", R.drawable.ic_reload, R.string.menu_reload).first, 66f)
        add(circle("home", R.drawable.ic_home, R.string.menu_home).first, 66f)
        circle("fav", R.drawable.ic_star, R.string.menu_fav).let { (v, i, l) -> favIcon = i; favLabel = l; add(v, 66f) }
        add(zoom(), 115f)
        circle("arrows", R.drawable.ic_cursor, R.string.menu_cursor).let { (v, i, l) -> arrowsIcon = i; arrowsLabel = l; add(v, 66f) }
        add(circle("settings", R.drawable.ic_sliders, R.string.menu_settings).first, 66f)
        addView(nav, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = ctx.dp(36f)
        })
        alpha = 0f
        visibility = GONE
    }

    private fun circle(name: String, res: Int, text: Int): Triple<View, ImageView, TextView> {
        val c = context
        val img = c.icon(res)
        val ring = FrameLayout(c).apply { addView(img, LayoutParams(c.dp(18f), c.dp(18f), Gravity.CENTER)) }
        val lbl = c.label(10f, 600).apply { setText(text); gravity = Gravity.CENTER; maxLines = 1 }
        val col = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(ring, lp(c.dp(58f), c.dp(58f)))
            addView(lbl, lp(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = c.dp(1f) })
        }
        items += name to { f ->
            ring.background = c.ringed(if (f) ACCENT else RAISED, 24f, f)
            img.imageTintList = ColorStateList.valueOf(if (f) INK else PAPER)
            lbl.setTextColor(if (f) ACCENT else PAPER)
            lbl.weight(if (f) 700 else 600)
        }
        return Triple(col, img, lbl)
    }

    private fun zoom(): View {
        val c = context
        fun sign(s: String, name: String) = c.label(18f, 500).apply {
            text = s
            gravity = Gravity.CENTER
            items += name to { f ->
                background = if (f) rounded(ACCENT, c.dp(16f).toFloat()) else null
                setTextColor(if (f) INK else PAPER)
            }
        }
        val pill = LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(RAISED, c.dp(24f).toFloat())
            setPadding(c.dp(5f), 0, c.dp(5f), 0)
            addView(sign("−", "zoom-"), lp(c.dp(32f), c.dp(32f)))
            addView(zoomText, lp(0, WRAP_CONTENT, 1f))
            addView(sign("+", "zoom+"), lp(c.dp(32f), c.dp(32f)))
        }
        return LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(pill, lp(MATCH_PARENT, c.dp(48f)).apply { topMargin = c.dp(5f); bottomMargin = c.dp(5f) })
            addView(zoomLabel, lp(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = c.dp(1f) })
        }
    }

    fun show(url: String) {
        setUrl(url)
        at = 0
        render()
        shown = true
        visibility = VISIBLE
        fadeIn()
    }

    fun hide() {
        stopEdit()
        shown = false
        animate().cancel()
        animate().alpha(0f).setDuration(200).withEndAction { if (!shown) visibility = GONE }
    }

    fun setUrl(u: String) {
        url = u
        urlText.text = prettyUrl(u)
        lock.visibility = if (u.startsWith("https:")) VISIBLE else GONE
    }

    fun update(fav: Boolean, zoom: Double, arrows: String) {
        favIcon.setImageResource(if (fav) R.drawable.ic_star_fill else R.drawable.ic_star)
        favLabel.setText(if (fav) R.string.menu_faved else R.string.menu_fav)
        zoomText.text = "${(zoom * 100).roundToInt()}%"
        val scroll = arrows == "scroll"
        arrowsIcon.setImageResource(if (scroll) R.drawable.ic_updown else R.drawable.ic_cursor)
        arrowsLabel.setText(if (scroll) R.string.menu_scroll else R.string.menu_cursor)
    }

    fun key(c: Int) {
        when (c) {
            LEFT -> if (at >= 0) at = (at - 1).coerceAtLeast(0)
            RIGHT -> if (at >= 0) at = (at + 1).coerceAtMost(items.size - 1)
            UP -> if (at >= 0) { lastAt = at; at = -1 }
            DOWN -> if (at < 0) at = lastAt
            OK -> return act(if (at < 0) "address" else items[at].first)
        }
        render()
    }

    private fun render() {
        items.forEachIndexed { i, (_, look) -> look(i == at) }
        zoomLabel.setTextColor(if (at >= 0 && items[at].first.startsWith("zoom")) ACCENT else PAPER)
        val onBar = at < 0
        bar.background = rounded(SURFACE, context.dp(24f).toFloat(), if (onBar) context.dp(2f) else maxOf(1, context.dp(0.5f)), if (onBar) ACCENT else LINE)
        chip.background = rounded(if (onBar) ACCENT else RAISED, context.dp(16f).toFloat())
        chip.setTextColor(if (onBar) INK else TEXT2)
    }

    // --- typing an address: the TV keyboard ([ime]) and/or the phone's live text

    fun startEdit(ime: Boolean) {
        editing = true
        at = -1
        render()
        edit.setText(url)
        urlText.visibility = GONE
        chip.visibility = GONE
        edit.visibility = VISIBLE
        edit.requestFocus()
        edit.selectAll()
        if (ime) edit.post { imm.showSoftInput(edit, 0) }
    }

    fun stopEdit() {
        if (!editing) return
        editing = false
        imm.hideSoftInputFromWindow(edit.windowToken, 0)
        edit.clearFocus()
        edit.visibility = GONE
        urlText.visibility = VISIBLE
        chip.visibility = VISIBLE
    }

    val typed get() = edit.text.toString()

    fun type(s: String) {
        val a = minOf(edit.selectionStart, edit.selectionEnd).coerceAtLeast(0)
        val b = maxOf(edit.selectionStart, edit.selectionEnd).coerceAtLeast(0)
        edit.text.replace(a, b, s)
    }

    fun erase() {
        val a = minOf(edit.selectionStart, edit.selectionEnd).coerceAtLeast(0)
        val b = maxOf(edit.selectionStart, edit.selectionEnd).coerceAtLeast(0)
        if (a != b) edit.text.delete(a, b) else if (a > 0) edit.text.delete(a - 1, a)
    }
}

/**
 * Controls over a full-screen video (design Player). [act] gets the chosen control's name, [seek] a position in
 * seconds picked on the timeline. The timeline has the focus when the controls come up: left/right move along it
 * (a press 10 s, faster while held) and it seeks on release, OK plays/pauses, down goes to the buttons.
 */
class Player(ctx: Context, private val act: (String) -> Unit, private val seek: (Double) -> Unit) : FrameLayout(ctx) {
    var hud = false
        private set
    private val site = ctx.label(11f, 400, SOFT).mono()
    private val title = ctx.label(22f, 500, display = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
    private val phoneChip = ctx.chip(R.drawable.ic_phone, ctx.getString(R.string.player_phone), 0xB30D0E10.toInt(), false)
    private val bar = Bar(ctx)
    private val elapsed = ctx.label(11f, 600, SOFT).apply { fontFeatureSettings = "tnum" }
    private val remaining = ctx.label(11f, 600, SOFT).apply { fontFeatureSettings = "tnum" }
    private val playIcon = ctx.icon(R.drawable.ic_pause, INK)
    private val rate = ctx.label(12f, 600)
    private val qualityText = ctx.label(12f, 600)
    private val subsLabel = ctx.label(12f, 600).apply { setText(R.string.player_subs) }
    private val subsIcon = ctx.icon(R.drawable.ic_subs)
    private val controls = ArrayList<Triple<String, View, (Boolean) -> Unit>>()
    private var at = 1
    private var playing = true
    private var subsOn = false
    private var time = 0.0
    private var dur = 0.0 // 0 = live or unknown: no timeline, left/right jump 10 s
    private var onBar = false // the timeline has the focus
    private var target = -1.0 // where left/right moved to, not seeked yet; -1 = nowhere
    private val fade = Runnable { hideHud() }
    private val seekLater = Runnable { seekNow() }

    init {
        addView(View(ctx).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xD90D0E10.toInt(), 0))
        }, LayoutParams(MATCH_PARENT, ctx.dp(130f), Gravity.TOP))
        addView(View(ctx).apply {
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(GLASS, 0))
        }, LayoutParams(MATCH_PARENT, ctx.dp(210f), Gravity.BOTTOM))

        val header = LinearLayout(ctx).apply {
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(site)
                addView(title, lp(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = ctx.dp(6f) })
            }, lp(0, WRAP_CONTENT, 1f))
            addView(phoneChip, lp(WRAP_CONTENT, ctx.dp(28f)).apply { leftMargin = ctx.dp(24f) })
        }
        addView(header, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP).apply {
            leftMargin = ctx.dp(56f); rightMargin = ctx.dp(56f); topMargin = ctx.dp(32f)
        })

        val row = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(round("back10", R.drawable.ic_rewind), lp(ctx.dp(50f), ctx.dp(50f)))
            addView(play(), lp(ctx.dp(68f), ctx.dp(68f)).apply { leftMargin = ctx.dp(3f) })
            addView(round("fwd10", R.drawable.ic_reload), lp(ctx.dp(50f), ctx.dp(50f)).apply { leftMargin = ctx.dp(3f) })
            addView(View(ctx), lp(0, 1, 1f))
            addView(pill("rate", rate, null), lp(WRAP_CONTENT, ctx.dp(42f)))
            addView(pill(null, qualityText, null), lp(WRAP_CONTENT, ctx.dp(42f)))
            addView(pill("subs", subsLabel, subsIcon), lp(WRAP_CONTENT, ctx.dp(42f)))
            addView(pill("exit", ctx.label(12f, 600).apply { setText(R.string.player_exit) }, ctx.icon(R.drawable.ic_unfull)), lp(WRAP_CONTENT, ctx.dp(42f)))
        }
        val bottom = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(bar, lp(MATCH_PARENT, ctx.dp(20f)))
            addView(LinearLayout(ctx).apply {
                addView(elapsed)
                addView(View(ctx), lp(0, 1, 1f))
                addView(remaining)
            }, lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.dp(1f) })
            addView(row, lp(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.dp(12f) })
        }
        addView(bottom, LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply {
            leftMargin = ctx.dp(56f); rightMargin = ctx.dp(56f); bottomMargin = ctx.dp(30f)
        })
        alpha = 0f
    }

    private fun round(name: String, res: Int): View {
        val c = context
        val img = c.icon(res)
        val ten = c.label(6.5f, 700).apply { text = "10"; gravity = Gravity.CENTER }
        val v = FrameLayout(c).apply {
            addView(img, LayoutParams(c.dp(20f), c.dp(20f), Gravity.CENTER))
            addView(ten, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER).apply { topMargin = c.dp(1f) })
        }
        controls += Triple(name, v) { f ->
            v.background = c.ringed(if (f) ACCENT else WHITE12, 20f, f)
            img.imageTintList = ColorStateList.valueOf(if (f) INK else PAPER)
            ten.setTextColor(if (f) INK else PAPER)
        }
        return v
    }

    private fun play(): View {
        val c = context
        val v = FrameLayout(c).apply { addView(playIcon, LayoutParams(c.dp(22f), c.dp(22f), Gravity.CENTER)) }
        controls += Triple("toggle", v) { f -> v.background = c.ringed(ACCENT, 28f, f, gap = 4f) }
        return v
    }

    /** A pill button; [name] null = information only, never focused. */
    private fun pill(name: String?, text: TextView, icon: ImageView?): View {
        val c = context
        val v = LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(c.dp(if (icon != null) 16f else 19f), 0, c.dp(19f), 0)
            if (icon != null) addView(icon, lp(c.dp(14f), c.dp(14f)).apply { rightMargin = c.dp(6f) })
            addView(text)
            background = c.ringed(WHITE12, 16f, false)
        }
        if (name != null) controls += Triple(name, v) { f ->
            v.background = c.ringed(if (f) ACCENT else WHITE12, 16f, f)
            val color = if (f) INK else if (name == "subs" && subsOn) ACCENT else PAPER
            text.setTextColor(color)
            icon?.imageTintList = ColorStateList.valueOf(color)
        }
        return v
    }

    private val focusable get() = controls.filter { it.second.visibility == VISIBLE }

    fun update(v: JSONObject, site: String, title: String, phones: Boolean) {
        time = v.optDouble("time", 0.0)
        val had = dur > 0
        dur = v.optDouble("dur", 0.0)
        if (dur <= 0) { onBar = false; target = -1.0; removeCallbacks(seekLater) }
        else if (!had && hud && at == 1) onBar = true // the length just became known: the timeline takes the focus
        bar.visibility = if (dur > 0) VISIBLE else INVISIBLE
        bar.buffered = if (dur > 0) (v.optDouble("buf", 0.0) / dur).toFloat() else 0f
        if (target < 0) showTime(time)
        this.site.text = site
        this.title.text = title
        phoneChip.visibility = if (phones) VISIBLE else GONE
        val was = playing
        playing = v.optBoolean("playing")
        playIcon.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        rate.text = rateLabel(v.optDouble("rate", 1.0))
        qualityText.text = quality(v.optInt("h"))
        (qualityText.parent as View).visibility = if (qualityText.text.isEmpty()) GONE else VISIBLE
        val subs = v.opt("subs")
        subsOn = subs == true
        (subsLabel.parent as View).visibility = if (subs is Boolean) VISIBLE else GONE
        render()
        if (!playing) {
            removeCallbacks(fade)
            if (!hud) flash()
        } else if (!was && hud) {
            removeCallbacks(fade)
            postDelayed(fade, 4000)
        }
    }

    /** The bar and the clocks at [t]: where the video is, or where left/right have moved to. */
    private fun showTime(t: Double) {
        bar.played = if (dur > 0) (t / dur).toFloat() else 0f
        elapsed.text = clock(t)
        remaining.text = if (dur > 0) "−" + clock(dur - t) else context.getString(R.string.player_live)
    }

    /** Shows the controls; they hide 4 s later while the video plays. */
    fun flash() {
        if (!hud) { at = 1; onBar = dur > 0 }
        hud = true
        render()
        fadeIn()
        removeCallbacks(fade)
        if (playing) postDelayed(fade, 4000)
    }

    private fun hideHud() {
        hud = false
        fadeOut()
    }

    fun close() {
        removeCallbacks(fade)
        removeCallbacks(seekLater)
        target = -1.0
        onBar = false
        hud = false
        animate().cancel()
        alpha = 0f
    }

    /** Arrows and OK while the video is full screen; [repeat] counts the repeats of a held key. */
    fun key(c: Int, repeat: Int = 0) {
        if (!hud) { // the controls come up with the timeline focused (when there is one), so the key acts right away
            flash()
            when (c) {
                LEFT, RIGHT -> if (onBar) move(c, repeat) else act(if (c == LEFT) "back10" else "fwd10")
                OK -> act("toggle")
            }
            return
        }
        if (onBar) {
            when (c) {
                LEFT, RIGHT -> move(c, repeat)
                OK -> if (target >= 0) seekNow() else act("toggle")
                DOWN -> { seekNow(); onBar = false }
            }
            return flash()
        }
        val list = focusable
        at = at.coerceIn(0, list.size - 1)
        when (c) {
            LEFT -> at = (at - 1).coerceAtLeast(0)
            RIGHT -> at = (at + 1).coerceAtMost(list.size - 1)
            UP -> if (dur > 0) onBar = true
            OK -> {
                act(list[at].first)
                if (list[at].first == "exit") return
            }
        }
        flash()
    }

    /** One step along the timeline, see [seekStep]. */
    private fun move(c: Int, repeat: Int) {
        val step = seekStep(repeat, dur)
        target = ((if (target < 0) time else target) + if (c == LEFT) -step else step).coerceIn(0.0, dur)
        showTime(target)
        removeCallbacks(seekLater)
        postDelayed(seekLater, 800) // the phone's arrows have no key-up, so a pause seeks too
    }

    /** Seeks to where left/right moved to: on release of the key, OK, or a pause. */
    fun seekNow() {
        removeCallbacks(seekLater)
        if (target < 0) return
        time = target
        target = -1.0
        seek(time)
    }

    private fun render() {
        val list = focusable
        at = at.coerceIn(0, list.size - 1)
        list.forEachIndexed { i, (_, _, look) -> look(!onBar && i == at) }
        bar.focused = onBar
        elapsed.setTextColor(if (onBar) ACCENT else SOFT)
    }

    private class Bar(ctx: Context) : View(ctx) {
        var played = 0f
            set(v) { field = v.coerceIn(0f, 1f); invalidate() }
        var buffered = 0f
            set(v) { field = v.coerceIn(0f, 1f); invalidate() }
        var focused = false
            set(v) { field = v; invalidate() }
        private val d = resources.displayMetrics.density
        private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x38FFFFFF }
        private val buf = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x52FFFFFF }
        private val lime = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ACCENT }
        private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x800D0E10.toInt() }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * d; color = ACCENT }

        override fun onDraw(c: Canvas) {
            val r = 10 * d // the knob with its halo; the track is inset so the knob never gets cut off
            val w = width - 2 * r
            val cy = height / 2f
            val h = 2 * d
            c.drawRoundRect(r, cy - h, r + w, cy + h, h, h, track)
            c.drawRoundRect(r, cy - h, r + w * maxOf(buffered, played), cy + h, h, h, buf)
            c.drawRoundRect(r, cy - h, r + w * played, cy + h, h, h, lime)
            c.drawCircle(r + w * played, cy, r, halo)
            if (focused) { // a ring around a smaller knob, like the other controls' focus
                c.drawCircle(r + w * played, cy, r - d, ring)
                c.drawCircle(r + w * played, cy, 5.5f * d, lime)
            } else c.drawCircle(r + w * played, cy, 7 * d, lime)
        }
    }
}
