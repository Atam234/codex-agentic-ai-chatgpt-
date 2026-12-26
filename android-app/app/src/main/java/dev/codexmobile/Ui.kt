package dev.codexmobile

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.TextUtils
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

fun Context.dp(value: Int) = (value * resources.displayMetrics.density).toInt()

enum class Frame { PLAIN, PANEL, BUTTON, TAB, SLOT }

/** Square terminal frames: panels with a corner bracket, buttons with a side bar, tabs with a heavy base. */
class FrameDrawable(
    private val dp: Float, private val frame: Frame, private val fill: Int, private val line: Int, private val mark: Int,
) : Drawable() {
    private val paint = Paint()

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = (if (frame == Frame.PLAIN) 1f else 1.5f) * dp
        fun rect(l: Float, t: Float, r: Float, bottom: Float, color: Int) {
            paint.color = color
            canvas.drawRect(b.left + l, b.top + t, b.left + r, b.top + bottom, paint)
        }
        val width = b.width().toFloat()
        val height = b.height().toFloat()
        rect(0f, 0f, width, height, line)
        rect(w, w, width - w, height - w, fill)
        when (frame) {
            Frame.PANEL -> {
                val at = 4 * dp
                rect(at, at, at + 8 * dp, at + 1.5f * dp, mark)
                rect(at, at, at + 1.5f * dp, at + 8 * dp, mark)
                rect(width - 11 * dp, height - 5.5f * dp, width - 5 * dp, height - 4 * dp, line)
            }
            Frame.BUTTON -> rect(5 * dp, 9 * dp, 7.5f * dp, height - 9 * dp, mark)
            Frame.TAB -> rect(0f, height - 4 * dp, width, height, line)
            Frame.SLOT -> if (mark != 0) {
                paint.color = mark
                paint.isAntiAlias = true
                canvas.drawPath(Path().apply {
                    moveTo(b.right - 16 * dp, b.top.toFloat()); lineTo(b.right.toFloat(), b.top.toFloat()); lineTo(b.right.toFloat(), b.top + 16 * dp); close()
                }, paint)
            }
            Frame.PLAIN -> {}
        }
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

fun Context.frame(kind: Frame, line: Int = tone.line, fill: Int = tone.surface, mark: Int = tone.accent): Drawable =
    FrameDrawable(resources.displayMetrics.density, kind, fill, line, mark)

fun View.pressable(shape: Drawable, onClick: () -> Unit) {
    background = RippleDrawable(ColorStateList.valueOf(tone.line), shape, ColorDrawable(tone.line))
    isFocusable = true
    setOnClickListener { onClick() }
}

fun Context.column(padding: Int = 0) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(dp(padding), dp(padding), dp(padding), dp(padding))
}

fun Context.row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }

fun Context.label(text: CharSequence, size: Float = 14f, color: Int = tone.text) = TextView(this).apply {
    this.text = text
    textSize = size
    typeface = Typeface.MONOSPACE
    setTextColor(color)
}

/** Spaced capitals, used for every title. */
fun Context.caps(text: String, size: Float = 13f, color: Int = tone.text) = label(text.uppercase(), size, color).apply { letterSpacing = 0.1f }

fun Context.headline(text: String) = label(text, 28f).apply {
    typeface = Typeface.SANS_SERIF
    letterSpacing = -0.03f
}

fun Context.icon(id: Int, color: Int = tone.text) = ImageView(this).apply {
    setImageResource(id)
    imageTintList = ColorStateList.valueOf(color)
}

fun Context.button(text: String, primary: Boolean = false, onClick: () -> Unit) = caps(text, 12f, if (primary) tone.accent else tone.text).apply {
    letterSpacing = 0.05f
    gravity = Gravity.CENTER
    minHeight = dp(48)
    setPadding(dp(16), dp(8), dp(12), dp(8))
    pressable(context.frame(Frame.BUTTON, mark = if (primary) tone.accent else tone.muted), onClick)
}

/** A choice that is on or off, drawn like the tabs. */
fun Context.toggle(text: String, on: Boolean, onClick: () -> Unit) = caps(text, 12f, if (on) tone.accent else tone.text).apply {
    letterSpacing = 0.05f
    gravity = Gravity.CENTER
    minHeight = dp(48)
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.END
    setPadding(dp(8), dp(6), dp(8), dp(9))
    isSelected = on
    pressable(context.frame(Frame.TAB, if (on) tone.accent else tone.line), onClick)
}

fun Context.input(hint: String, value: String = "", lines: Int = 1, secret: Boolean = false) = EditText(this).apply {
    this.hint = hint
    setText(value)
    textSize = 14f
    setTextColor(tone.text)
    setHintTextColor(tone.muted)
    background = context.frame(Frame.PLAIN, fill = tone.slot)
    setPadding(dp(12), dp(12), dp(12), dp(12))
    minHeight = dp(48)
    inputType = InputType.TYPE_CLASS_TEXT or when {
        secret -> InputType.TYPE_TEXT_VARIATION_PASSWORD
        lines > 1 -> InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        else -> InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    }
    typeface = Typeface.MONOSPACE
    if (lines > 1) {
        minLines = lines
        gravity = Gravity.TOP
    }
}

fun LinearLayout.add(view: View, top: Int = 0, width: Int = MATCH, height: Int = WRAP, weight: Float = 0f, start: Int = 0) {
    addView(view, LinearLayout.LayoutParams(width, height, weight).apply {
        topMargin = context.dp(top)
        marginStart = context.dp(start)
    })
}

fun Context.panel(title: String, meta: String = "", build: LinearLayout.() -> Unit) = column(14).apply {
    background = context.frame(Frame.PANEL)
    val head = row()
    head.add(caps(title), width = 0, weight = 1f)
    if (meta.isNotEmpty()) head.add(label(meta.uppercase(), 11f, tone.muted), width = WRAP, start = 8)
    add(head)
    build()
}

/** One line of a list, separated by a rule. */
fun Context.entry(title: String, note: String, icon: Int = 0, onClick: () -> Unit) = row().apply {
    setPadding(dp(4), dp(10), dp(4), dp(10))
    minimumHeight = dp(52)
    if (icon != 0) add(icon(icon, tone.accent), width = dp(22), height = dp(22))
    add(column().apply {
        add(label(title, 14f))
        if (note.isNotEmpty()) add(label(note, 12f, tone.muted), top = 2)
    }, width = 0, weight = 1f, start = if (icon != 0) 12 else 0)
    pressable(ColorDrawable(0), onClick)
}

fun Context.rule() = View(this).apply { setBackgroundColor(tone.line) }
fun LinearLayout.addEntry(view: View, first: Boolean) {
    if (!first) add(context.rule(), height = 1)
    add(view)
}

class BarView(context: Context, private val fraction: Float) : View(context) {
    private val paint = Paint()
    override fun onDraw(canvas: Canvas) {
        val dp = resources.displayMetrics.density
        paint.color = tone.line
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.color = tone.slot
        canvas.drawRect(dp, dp, width - dp, height - dp, paint)
        paint.color = tone.accent
        canvas.drawRect(3 * dp, 3 * dp, 3 * dp + (width - 6 * dp) * fraction.coerceIn(0f, 1f), height - 3 * dp, paint)
    }
}

fun Context.meter(name: String, value: String, fraction: Float, icon: Int = 0) = row().apply {
    if (icon != 0) add(icon(icon), width = dp(22), height = dp(22))
    add(column().apply {
        val head = row()
        head.add(label(name.uppercase(), 11f, tone.muted), width = 0, weight = 1f)
        head.add(label(value, 11f, tone.muted), width = WRAP)
        add(head)
        add(BarView(context, fraction), top = 5, height = dp(12))
    }, width = 0, weight = 1f, start = if (icon != 0) 12 else 0)
}

/** Figure with a caption, marked by a rule on its left. */
fun Context.stat(name: String, value: String, note: String) = row().apply {
    add(View(context).apply { setBackgroundColor(tone.line) }, width = dp(2), height = dp(62))
    add(column().apply {
        add(label(name.uppercase(), 10f, tone.muted).apply { maxLines = 1 })
        add(label(value, 18f).apply { maxLines = 1 }, top = 4)
        add(label(note.uppercase(), 10f, tone.accent).apply { maxLines = 1 }, top = 4)
    }, width = 0, weight = 1f, start = 8)
}

/** Scanner showing which AI links and files are available right now. */
class ScannerView(context: Context, private val links: List<Pair<String, Boolean>>) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE }
    private val spots = listOf(0.34f to -0.42f, -0.5f to -0.28f, -0.36f to 0.52f)

    init {
        contentDescription = links.joinToString { "${it.first} ${if (it.second) "ready" else "not ready"}" }
    }

    override fun onDraw(canvas: Canvas) {
        val dp = resources.displayMetrics.density
        val cx = width / 2f
        val cy = height / 2f
        val radius = height * 0.46f
        fun ink(color: Int, alpha: Int, fill: Boolean = false) {
            paint.color = color
            paint.alpha = alpha
            paint.strokeWidth = dp
            paint.style = if (fill) Paint.Style.FILL else Paint.Style.STROKE
        }
        ink(tone.slot, 255, true)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.shader = android.graphics.RadialGradient(cx, cy, width / 2f, tone.accent and 0x33FFFFFF, 0, android.graphics.Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.shader = null
        ink(tone.line, 60)
        var x = cx % (20 * dp)
        while (x < width) { canvas.drawLine(x, 0f, x, height.toFloat(), paint); x += 20 * dp }
        var y = cy % (20 * dp)
        while (y < height) { canvas.drawLine(0f, y, width.toFloat(), y, paint); y += 20 * dp }
        ink(tone.accent, 38, true)
        canvas.drawArc(cx - radius * .8f, cy - radius * .8f, cx + radius * .8f, cy + radius * .8f, -45f, 45f, true, paint)
        ink(tone.line, 255)
        for (part in listOf(.33f, .67f, 1f)) canvas.drawCircle(cx, cy, radius * part, paint)
        canvas.drawLine(cx - radius * 1.5f, cy, cx + radius * 1.5f, cy, paint)
        canvas.drawLine(cx, cy - radius, cx, cy + radius, paint)
        ink(tone.accent, 255, true)
        canvas.drawPath(Path().apply {
            moveTo(cx, cy - 7 * dp); lineTo(cx + 5 * dp, cy + 6 * dp); lineTo(cx, cy + 3 * dp); lineTo(cx - 5 * dp, cy + 6 * dp); close()
        }, paint)
        links.zip(spots).forEach { (link, spot) ->
            val px = cx + radius * spot.first * 1.35f
            val py = cy + radius * spot.second
            val color = if (link.second) tone.accent else tone.muted
            ink(color, 255, link.second)
            canvas.drawCircle(px, py, 4 * dp, paint)
            if (link.second) { ink(color, 255); canvas.drawCircle(px, py, 8 * dp, paint) }
            val right = spot.first > 0
            paint.textAlign = if (right) Paint.Align.LEFT else Paint.Align.RIGHT
            paint.textSize = 10 * resources.displayMetrics.scaledDensity
            val tx = px + (if (right) 13 else -13) * dp
            ink(tone.text, 255, true)
            canvas.drawText(link.first, tx, py - 1 * dp, paint)
            ink(color, 255, true)
            canvas.drawText(if (link.second) "READY" else if (link.first == "WORKSPACE") "EMPTY" else "OFFLINE", tx, py + 11 * dp, paint)
        }
        ink(tone.line, 255)
        canvas.drawRect(0f, 0f, width - 1f, height - 1f, paint)
    }
}

/** Small Markdown renderer: headings, bold, inline code, code blocks and bullets. */
fun markdown(source: String): CharSequence {
    val out = SpannableStringBuilder()
    fun span(start: Int, vararg spans: Any) = spans.forEach { out.setSpan(it, start, out.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE) }
    var fenced = false
    for (line in source.trim().lines()) {
        if (line.trimStart().startsWith("```")) {
            fenced = !fenced
            continue
        }
        if (out.isNotEmpty()) out.append('\n')
        val start = out.length
        if (fenced) {
            out.append(line.ifEmpty { " " })
            span(start, RelativeSizeSpan(0.9f), ForegroundColorSpan(tone.accent), BackgroundColorSpan(tone.surface))
            continue
        }
        val heading = Regex("^(#{1,6})\\s+(.*)").find(line)
        val text = heading?.groupValues?.get(2) ?: line.replace(Regex("^(\\s*)[-*]\\s+"), "$1• ")
        var at = 0
        for (match in INLINE.findAll(text)) {
            out.append(text, at, match.range.first)
            val from = out.length
            if (match.groups[1] != null) {
                out.append(match.groupValues[1])
                span(from, StyleSpan(Typeface.BOLD))
            } else {
                out.append(match.groupValues[2])
                span(from, ForegroundColorSpan(tone.accent))
            }
            at = match.range.last + 1
        }
        out.append(text, at, text.length)
        if (heading != null) span(start, StyleSpan(Typeface.BOLD), RelativeSizeSpan(if (heading.groupValues[1].length < 3) 1.2f else 1.08f))
    }
    return out
}

private val INLINE = Regex("\\*\\*(.+?)\\*\\*|`([^`]+)`")
