package dev.codexmobile

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.text.InputType
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.BackgroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

fun Context.dp(value: Int) = (value * resources.displayMetrics.density).toInt()
fun Context.box(color: Int, radius: Int = 12, line: Boolean = false) = GradientDrawable().apply {
    setColor(getColor(color))
    cornerRadius = dp(radius).toFloat()
    if (line) setStroke(dp(1), getColor(R.color.line))
}

fun Context.column(padding: Int = 0) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(dp(padding), dp(padding), dp(padding), dp(padding))
}

fun Context.row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }

fun Context.label(text: CharSequence, size: Float = 16f, color: Int = R.color.text, bold: Boolean = false) = TextView(this).apply {
    this.text = text
    textSize = size
    setTextColor(getColor(color))
    if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
}

fun Context.button(text: String, primary: Boolean = false, onClick: () -> Unit) = label(text, 15f, if (primary) R.color.on_accent else R.color.accent, true).apply {
    gravity = Gravity.CENTER
    minHeight = dp(48)
    setPadding(dp(16), dp(8), dp(16), dp(8))
    val shape = box(if (primary) R.color.accent else R.color.surface, 24, !primary)
    background = RippleDrawable(ColorStateList.valueOf(getColor(R.color.line)), shape, null)
    isFocusable = true
    setOnClickListener { onClick() }
}

fun Context.input(hint: String, value: String = "", lines: Int = 1, secret: Boolean = false) = EditText(this).apply {
    this.hint = hint
    setText(value)
    textSize = 16f
    setTextColor(getColor(R.color.text))
    setHintTextColor(getColor(R.color.muted))
    background = box(R.color.surface, 12, true)
    setPadding(dp(14), dp(12), dp(14), dp(12))
    minHeight = dp(48)
    inputType = InputType.TYPE_CLASS_TEXT or when {
        secret -> InputType.TYPE_TEXT_VARIATION_PASSWORD
        lines > 1 -> InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        else -> InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    }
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

/** Small Markdown renderer: headings, bold, inline code, code blocks and bullets. */
fun Context.markdown(source: String): CharSequence {
    val out = SpannableStringBuilder()
    val codeColor = getColor(R.color.line)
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
            span(start, TypefaceSpan("monospace"), RelativeSizeSpan(0.85f), BackgroundColorSpan(codeColor))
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
                span(from, TypefaceSpan("monospace"), BackgroundColorSpan(codeColor))
            }
            at = match.range.last + 1
        }
        out.append(text, at, text.length)
        if (heading != null) span(start, StyleSpan(Typeface.BOLD), RelativeSizeSpan(if (heading.groupValues[1].length < 3) 1.2f else 1.08f))
    }
    return out
}

private val INLINE = Regex("\\*\\*(.+?)\\*\\*|`([^`]+)`")
