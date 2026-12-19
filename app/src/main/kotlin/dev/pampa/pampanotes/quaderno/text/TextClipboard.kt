package dev.pampa.pampanotes.quaderno.text

import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.BackgroundColorSpan
import android.text.style.CharacterStyle
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.SubscriptSpan
import android.text.style.SuperscriptSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.TextFont
import dev.pampa.pampanotes.core.quaderno.model.TextScript
import dev.pampa.pampanotes.core.quaderno.model.TextSpan
import dev.pampa.pampanotes.core.quaderno.model.TextStyle
import dev.pampa.pampanotes.core.quaderno.text.BODY_SIZE
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor

/** Converts just the selected text and its inline styles. Never retains the original spans. */
internal object TextClipboard {
  internal const val MAX_STYLED_LENGTH = 131_072
  private const val MAX_SPANS = 1_024
  private const val MAX_OVERLAP = 64
  private val plain = TextStyle()

  fun encode(selection: PageText): CharSequence {
    val value = selection.value
    value.repairedUtf16()?.let { return it }
    if (value.length > MAX_STYLED_LENGTH || selection.spans.size !in 1..MAX_SPANS) return value
    for (run in selection.spans) {
      if (!value.validRange(run.start, run.end)) return value
      run.style.fontSize?.let { if (it !in 1f..512f) return value }
    }

    val text = SpannableString(value)
    var count = 0
    for ((start, end, style) in PageTextEditor(selection).runs) {
      fun put(span: CharacterStyle) {
        if (++count <= MAX_SPANS) text.setSpan(span, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      }
      when {
        style.bold && style.italic -> put(StyleSpan(Typeface.BOLD_ITALIC))
        style.bold -> put(StyleSpan(Typeface.BOLD))
        style.italic -> put(StyleSpan(Typeface.ITALIC))
      }
      if (style.underline) put(UnderlineSpan())
      if (style.strike) put(StrikethroughSpan())
      style.color?.let { put(ForegroundColorSpan(it)) }
      style.highlight?.let { put(BackgroundColorSpan(it)) }
      style.fontSize?.let { size ->
        val ratio = size / BODY_SIZE
        if (ratio * BODY_SIZE == size) {
          put(RelativeSizeSpan(ratio))
        } else {
          // Scale via a power of two so e.g. 31 survives a float round trip exactly.
          put(RelativeSizeSpan(32f / BODY_SIZE))
          put(RelativeSizeSpan(size / 32f))
        }
      }
      when (style.script) {
        TextScript.SUPERSCRIPT -> put(SuperscriptSpan())
        TextScript.SUBSCRIPT -> put(SubscriptSpan())
        TextScript.NORMAL -> Unit
      }
      when (TextFont.fromId(style.font)) {
        TextFont.SERIF -> put(TypefaceSpan("serif"))
        TextFont.MONOSPACE -> put(TypefaceSpan("monospace"))
        TextFont.DEFAULT -> Unit
      }
      if (count > MAX_SPANS) return value
    }
    return if (count == 0) value else text
  }

  fun decode(text: CharSequence): PageText {
    val value = text.toString()
    value.repairedUtf16()?.let { return PageText(it) }
    if (text !is Spanned || value.length !in 1..MAX_STYLED_LENGTH) return PageText(value)
    val runs = try {
      text.readRuns(value)
    } catch (_: RuntimeException) {
      // A foreign Spanned may fail to supply consistent metadata. Keep the text snapshot.
      null
    }
    return PageText(value, runs.orEmpty())
  }

  // Check exact classes before any getter. Even subclasses of native spans can override them.
  private val supported = setOf(
    StyleSpan::class.java, UnderlineSpan::class.java, StrikethroughSpan::class.java,
    ForegroundColorSpan::class.java, BackgroundColorSpan::class.java,
    RelativeSizeSpan::class.java, AbsoluteSizeSpan::class.java,
    SuperscriptSpan::class.java, SubscriptSpan::class.java,
    TypefaceSpan::class.java,
  )

  private fun Spanned.readRuns(value: String): List<TextSpan>? {
    if (length != value.length) return null
    val spans = getSpans(0, length, CharacterStyle::class.java)
    if (spans.size > MAX_SPANS) return null
    val events = sortedMapOf<Int, MutableList<Int>>()
    for ((index, span) in spans.withIndex()) {
      if (span.javaClass !in supported || getSpanFlags(span) and Spanned.SPAN_COMPOSING != 0) continue
      val start = getSpanStart(span)
      val end = getSpanEnd(span)
      if (start == end) continue
      if (!value.validRange(start, end)) return null
      events.getOrPut(start) { mutableListOf() }.add(index)
      events.getOrPut(end) { mutableListOf() }.add(index)
    }

    // Preserve Android's getSpans order when an attribute has multiple active values.
    val active = sortedMapOf<Int, CharacterStyle>()
    val runs = mutableListOf<TextSpan>()
    var start = 0
    for ((end, changes) in events) {
      if (active.isNotEmpty()) {
        val style = readStyle(active.values) ?: return null
        val last = runs.lastOrNull()
        if (style != plain) {
          if (last != null && last.end == start && last.style == style) {
            runs[runs.lastIndex] = last.copy(end = end)
          } else {
            runs.add(TextSpan(start, end, style))
          }
        }
      }
      for (index in changes) {
        if (active.remove(index) == null) active[index] = spans[index]
      }
      if (active.size > MAX_OVERLAP) return null
      start = end
    }
    return runs
  }

  private fun readStyle(spans: Collection<CharacterStyle>): TextStyle? {
    var face = Typeface.NORMAL
    var underline = false
    var strike = false
    var ink: Int? = null
    var highlight: Int? = null
    var size: Float? = null
    var script = TextScript.NORMAL
    var font: String? = null
    for (span in spans) {
      when (span) {
        is StyleSpan -> {
          if (span.style !in Typeface.NORMAL..Typeface.BOLD_ITALIC) return null
          face = face or span.style
        }
        is UnderlineSpan -> underline = true
        is StrikethroughSpan -> strike = true
        is ForegroundColorSpan -> ink = span.foregroundColor
        is BackgroundColorSpan -> highlight = span.backgroundColor
        is AbsoluteSizeSpan -> size = span.size.toFloat()
        is RelativeSizeSpan -> size = (size ?: BODY_SIZE) * span.sizeChange
        is SuperscriptSpan -> {
          if (script == TextScript.SUBSCRIPT) return null
          script = TextScript.SUPERSCRIPT
        }
        is SubscriptSpan -> {
          if (script == TextScript.SUPERSCRIPT) return null
          script = TextScript.SUBSCRIPT
        }
        is TypefaceSpan -> {
          val fam = span.family
          if (fam != null && fam.length <= 16) {
            when {
              fam.equals("serif", ignoreCase = true) -> font = TextFont.SERIF.id
              fam.equals("monospace", ignoreCase = true) || fam.equals("mono", ignoreCase = true) -> font = TextFont.MONOSPACE.id
              fam.equals("sans-serif", ignoreCase = true) || fam.equals("sans", ignoreCase = true) -> font = null
            }
          }
        }
      }
      if (size != null && size !in 1f..512f) return null
    }
    return TextStyle(
      bold = face and Typeface.BOLD != 0, italic = face and Typeface.ITALIC != 0,
      underline = underline, strike = strike, color = ink, highlight = highlight, fontSize = size, script = script,
      font = font,
    )
  }

  private fun String.validRange(start: Int, end: Int) =
    start >= 0 && start < end && end <= length && !this[start].isLowSurrogate() &&
      (end == length || !this[end].isLowSurrogate())

  /** Returns null for well-formed text. Invalid code units are replaced one for one. */
  private fun String.repairedUtf16(): String? {
    var repaired: StringBuilder? = null
    var i = 0
    while (i < length) {
      val c = this[i]
      if (c.isHighSurrogate() && getOrNull(i + 1)?.isLowSurrogate() == true) {
        i += 2
        continue
      }
      if (c.isSurrogate()) {
        if (repaired == null) repaired = StringBuilder(this)
        repaired[i] = '\uFFFD'
      }
      i++
    }
    return repaired?.toString()
  }
}
