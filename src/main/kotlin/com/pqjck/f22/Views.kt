package com.pqjck.f22

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout

object Palette {
    var dark = false
    private fun pick(day: Int, night: Int) = if (dark) night else day
    val PAGE get() = pick(Color.rgb(246, 247, 249), Color.rgb(13, 16, 21))
    val CARD get() = pick(Color.WHITE, Color.rgb(27, 32, 41))
    val INK get() = pick(Color.rgb(16, 21, 28), Color.rgb(237, 240, 245))
    val SOFT get() = pick(Color.rgb(82, 91, 104), Color.rgb(163, 173, 187))
    val LINE get() = pick(Color.rgb(170, 178, 190), Color.rgb(98, 108, 123))
    val BUTTON get() = pick(Color.rgb(228, 231, 236), Color.rgb(45, 52, 64))
    val TINT get() = pick(Color.rgb(225, 233, 252), Color.rgb(30, 47, 85))
    /** Links and arrows on the page. */
    val ACCENT get() = pick(Color.rgb(11, 79, 216), Color.rgb(134, 176, 255))
    val TIP get() = pick(Color.rgb(143, 82, 0), Color.rgb(242, 184, 94))
    val WARN get() = pick(Color.rgb(176, 24, 30), Color.rgb(255, 146, 143))
    val GOOD get() = pick(Color.rgb(8, 112, 50), Color.rgb(112, 214, 148))
    // Solid fills behind white text, the same day and night.
    val FILL = Color.rgb(11, 79, 216); val GREEN = Color.rgb(8, 112, 50); val AMBER = Color.rgb(143, 82, 0)
    val GREY = Color.rgb(66, 74, 86); val RED = Color.rgb(176, 24, 30); const val SHADE = 0xB3000000.toInt()
}

fun box(color: Int, radius: Float) = GradientDrawable().apply { setColor(color); cornerRadius = radius }
fun tappable(color: Int, radius: Float) = RippleDrawable(ColorStateList.valueOf(0x33888888), box(color, radius), box(Color.WHITE, radius))

/** The remote's two sticks, seen from above, with an arrow for each push. */
class SticksView(c: Context, private val move: Sticks) : View(c) {
    private val d = resources.displayMetrics.density
    private val ring = Paint(1).apply { style = Paint.Style.STROKE; strokeWidth = 3 * d; color = Palette.LINE }
    private val dot = Paint(1).apply { color = Palette.LINE }
    private val arrow = Paint(1).apply { style = Paint.Style.STROKE; strokeWidth = 7 * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = Palette.ACCENT }
    private val label = Paint(1).apply { textSize = 14 * resources.displayMetrics.scaledDensity; textAlign = Paint.Align.CENTER; color = Palette.SOFT }

    init {
        contentDescription = when (move) {
            Sticks.PAIR -> "Left stick up, then down"
            Sticks.UP_IN -> "Both sticks up and inward"
            Sticks.DOWN_IN -> "Both sticks down and inward"
            Sticks.NONE -> ""
        }
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (168 * d).toInt())

    override fun onDraw(c: Canvas) {
        val r = 58 * d; val y = r + 8 * d
        val gap = minOf(width / 4f, 95 * d)
        val left = width / 2f - gap; val right = width / 2f + gap
        for (x in floatArrayOf(left, right)) { c.drawCircle(x, y, r, ring); c.drawCircle(x, y, 9 * d, dot) }
        c.drawText("Left", left, y + r + 24 * d, label); c.drawText("Right", right, y + r + 24 * d, label)
        val inX = .5f * r; val v = .7f * r
        when (move) {
            Sticks.PAIR -> { arrow(c, left, y, 0f, -.8f * r); arrow(c, left, y, 0f, .8f * r) }
            Sticks.UP_IN -> { arrow(c, left, y, inX, -v); arrow(c, right, y, -inX, -v) }
            Sticks.DOWN_IN -> { arrow(c, left, y, inX, v); arrow(c, right, y, -inX, v) }
            Sticks.NONE -> Unit
        }
    }

    private fun arrow(c: Canvas, x: Float, y: Float, dx: Float, dy: Float) {
        val len = Math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
        val ux = dx / len; val uy = dy / len
        val ex = x + dx; val ey = y + dy; val h = 13 * d
        c.drawPath(Path().apply {
            moveTo(x, y); lineTo(ex, ey)
            moveTo(ex - h * (ux - uy * .8f), ey - h * (uy + ux * .8f)); lineTo(ex, ey)
            lineTo(ex - h * (ux + uy * .8f), ey - h * (uy - ux * .8f))
        }, arrow)
    }
}

/** A lamp that blinks the way the drone's light should. */
class LampView(c: Context, private val light: Light) : View(c) {
    private val d = resources.displayMetrics.density
    private val fill = Paint(1)
    private val edge = Paint(1).apply { style = Paint.Style.STROKE; strokeWidth = 2 * d; color = Color.rgb(110, 118, 130) }
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((34 * d).toInt(), (34 * d).toInt())
    override fun onDraw(c: Canvas) {
        val tick = (System.currentTimeMillis() / 400).toInt()
        fill.color = when {
            light.colors.size > 1 -> light.colors[tick % light.colors.size]
            light.blinking && tick % 2 == 1 -> if (Palette.dark) Color.rgb(60, 67, 78) else Color.rgb(215, 220, 227)
            else -> light.colors[0]
        }
        c.drawCircle(width / 2f, height / 2f, 14 * d, fill); c.drawCircle(width / 2f, height / 2f, 14 * d, edge)
        if (light.blinking) postInvalidateDelayed(400)
    }
}

/** Keeps the picture's shape: fits it inside whatever space there is instead of stretching it. */
class AspectBox(c: Context) : FrameLayout(c) {
    var ratio = 16f / 9f
        set(v) { if (v != field) { field = v; requestLayout() } }
    override fun onMeasure(w: Int, h: Int) {
        val mw = MeasureSpec.getSize(w); val mh = MeasureSpec.getSize(h)
        val byWidth = (mw / ratio).toInt()
        val (vw, vh) = if (mh == 0 || byWidth <= mh) mw to byWidth else (mh * ratio).toInt() to mh
        super.onMeasure(MeasureSpec.makeMeasureSpec(vw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(vh, MeasureSpec.EXACTLY))
    }
}

/** Thirds, for lining up shots. */
class GridView3(c: Context) : View(c) {
    private val p = Paint(1).apply { color = 0x80FFFFFF.toInt(); strokeWidth = resources.displayMetrics.density }
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        for (i in 1..2) { c.drawLine(w * i / 3, 0f, w * i / 3, h, p); c.drawLine(0f, h * i / 3, w, h * i / 3, p) }
    }
}

enum class Icon { PHOTO, RECORD, STOP, REWIND, EXPAND, SHRINK }

/** Camera-style button: a drawn icon over a word. */
class IconButton(c: Context, icon: Icon, label: String, private val ink: Int, back: Int, tap: () -> Unit) : View(c) {
    var icon = icon
        set(v) { if (v != field) { field = v; invalidate() } }
    var label = label
        set(v) { if (v != field) { field = v; contentDescription = v; invalidate() } }
    private val d = resources.displayMetrics.density
    private val line = Paint(1).apply { style = Paint.Style.STROKE; strokeWidth = 2.2f * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = ink }
    private val solid = Paint(1).apply { color = ink }
    private val words = Paint(1).apply { color = ink; textAlign = Paint.Align.CENTER; textSize = 13 * resources.displayMetrics.scaledDensity.coerceAtMost(d * 1.3f); typeface = android.graphics.Typeface.create("sans-serif-medium", 0) }
    init { background = tappable(back, 14 * d); contentDescription = label; isClickable = true; isFocusable = true; setOnClickListener { tap() } }
    override fun getAccessibilityClassName() = "android.widget.Button"
    override fun onMeasure(w: Int, h: Int) = 
        setMeasuredDimension(if (MeasureSpec.getMode(w) == MeasureSpec.EXACTLY) MeasureSpec.getSize(w) else (84 * d).toInt(), (66 * d).toInt())
    override fun onDraw(c: Canvas) {
        val x = width / 2f; val y = 25 * d; val u = d
        when (icon) {
            Icon.PHOTO -> { c.drawRoundRect(x - 13 * u, y - 8 * u, x + 13 * u, y + 11 * u, 4 * u, 4 * u, line); c.drawCircle(x, y + 1.5f * u, 5.5f * u, line)
                c.drawPath(Path().apply { moveTo(x - 6 * u, y - 8 * u); lineTo(x - 4 * u, y - 12 * u); lineTo(x + 4 * u, y - 12 * u); lineTo(x + 6 * u, y - 8 * u) }, line) }
            Icon.RECORD -> { c.drawCircle(x, y, 12 * u, line); solid.color = Color.rgb(226, 40, 46); c.drawCircle(x, y, 7.5f * u, solid) }
            Icon.STOP -> { c.drawCircle(x, y, 12 * u, line); solid.color = Color.rgb(226, 40, 46); c.drawRoundRect(x - 5 * u, y - 5 * u, x + 5 * u, y + 5 * u, 1.5f * u, 1.5f * u, solid) }
            Icon.REWIND -> { c.drawArc(RectF(x - 11 * u, y - 11 * u, x + 11 * u, y + 11 * u), -60f, 300f, false, line)
                c.drawPath(Path().apply { moveTo(x - 11 * u, y - 13 * u); lineTo(x - 10.4f * u, y - 5.5f * u); lineTo(x - 3 * u, y - 6 * u) }, line)
                c.drawPath(Path().apply { moveTo(x, y - 5.5f * u); lineTo(x, y + .5f * u); lineTo(x + 4.5f * u, y + 3 * u) }, line) }
            Icon.EXPAND, Icon.SHRINK -> { val o = if (icon == Icon.EXPAND) 11 * u else 4 * u; val i = if (icon == Icon.EXPAND) 5 * u else 10 * u
                for (sx in listOf(-1, 1)) for (sy in listOf(-1, 1)) c.drawPath(Path().apply { moveTo(x + sx * o, y + sy * i); lineTo(x + sx * o, y + sy * o); lineTo(x + sx * i, y + sy * o) }, line) }
        }
        val room = width - 8 * d; val wide = words.measureText(label); words.textScaleX = if (wide / words.textScaleX > room) room / (wide / words.textScaleX) else 1f
        c.drawText(label, x, 55 * d, words)
    }
}

/** On/off switch. The whole settings row is the tap target. */
class SwitchView(c: Context) : View(c) {
    var on = false
        set(v) { field = v; invalidate() }
    private val d = resources.displayMetrics.density
    private val p = Paint(1)
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((52 * d).toInt(), (32 * d).toInt())
    override fun onDraw(c: Canvas) {
        p.color = if (on) Palette.FILL else Palette.LINE
        c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), 16 * d, 16 * d, p)
        p.color = Color.WHITE; c.drawCircle(if (on) width - 16 * d else 16 * d, 16 * d, 12 * d, p)
    }
}

fun describeAsSwitch(row: View, state: () -> Boolean) {
    row.accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = "android.widget.Switch"; info.isCheckable = true; @Suppress("DEPRECATION") info.setChecked(state())
        }
    }
}

/** Numbered circle that turns into a tick. */
class TickView(c: Context, private val number: Int) : View(c) {
    var done = false
        set(v) { field = v; invalidate() }
    private val d = resources.displayMetrics.density
    private val p = Paint(1).apply { textAlign = Paint.Align.CENTER; textSize = 16 * d; typeface = android.graphics.Typeface.create("sans-serif-medium", 0) }
    private val tick = Paint(1).apply { style = Paint.Style.STROKE; strokeWidth = 3 * d; color = Color.WHITE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((34 * d).toInt(), (34 * d).toInt())
    override fun onDraw(c: Canvas) {
        val m = width / 2f
        p.color = if (done) Palette.GREEN else Palette.TINT; c.drawCircle(m, m, m, p)
        if (done) c.drawPath(Path().apply { moveTo(m - 7 * d, m + .5f * d); lineTo(m - 2 * d, m + 5.5f * d); lineTo(m + 7.5f * d, m - 5 * d) }, tick)
        else { p.color = Palette.ACCENT; c.drawText("$number", m, m + 5.7f * d, p) }
    }
}

/** Signal meter for finding the drone: fuller and greener the closer you are. */
class MeterView(c: Context) : View(c) {
    /** 0 to 1, or below 0 for no signal. */
    var level = -1f
        set(v) { field = v; invalidate() }
    private val d = resources.displayMetrics.density
    private val p = Paint(1)
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (96 * d).toInt())
    override fun onDraw(c: Canvas) {
        val n = 12; val gap = 5 * d; val w = (width - gap * (n - 1)) / n
        for (i in 0 until n) {
            val tall = (.35f + .65f * i / (n - 1)) * height
            p.color = if (level < 0 || (i + .5f) / n > level) Palette.BUTTON else if (level > .72f) Palette.GREEN else if (level > .4f) Color.rgb(196, 122, 0) else Palette.RED
            c.drawRoundRect(i * (w + gap), height - tall, i * (w + gap) + w, height.toFloat(), 4 * d, 4 * d, p)
        }
    }
}
