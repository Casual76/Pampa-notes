package dev.pampa.pampanotes.quaderno.text

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.NoCopySpan
import android.text.Spannable
import android.text.Spanned
import android.text.TextPaint
import android.text.style.AlignmentSpan
import android.text.style.LeadingMarginSpan
import android.text.style.LineHeightSpan
import android.text.style.MetricAffectingSpan
import android.text.style.UpdateLayout
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.ParagraphAlignment
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.core.quaderno.model.TextFigure
import dev.pampa.pampanotes.core.quaderno.model.TextScript
import dev.pampa.pampanotes.core.quaderno.model.TextSpan
import dev.pampa.pampanotes.core.quaderno.model.TextStyle
import dev.pampa.pampanotes.core.quaderno.text.BODY_SIZE
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.RenderedParagraph
import dev.pampa.pampanotes.core.quaderno.text.paragraphsForLayout
import dev.pampa.pampanotes.core.quaderno.text.isRtlParagraph
import dev.pampa.pampanotes.core.quaderno.text.visibleTextColor
import kotlin.math.roundToInt

internal class RunSpan(val style: TextStyle, private val boldFace: Typeface, var dark: Boolean) :
  MetricAffectingSpan(), NoCopySpan {
  override fun updateMeasureState(paint: TextPaint) {
    val size = style.fontSize ?: BODY_SIZE
    paint.textSize = size
    if (style.bold) paint.typeface = boldFace
    if (style.italic) paint.textSkewX = -0.22f
    if (style.script != TextScript.NORMAL) {
      paint.textSize = size * .65f
      paint.baselineShift = (size * if (style.script == TextScript.SUPERSCRIPT) -.35f else .18f).roundToInt()
    }
  }

  override fun updateDrawState(paint: TextPaint) {
    updateMeasureState(paint)
    if (style.underline) paint.isUnderlineText = true
    if (style.strike) paint.isStrikeThruText = true
    style.color?.let { paint.color = visibleTextColor(it, dark) }
    style.highlight?.let { paint.bgColor = visibleTextColor(it, dark) }
  }
}

private class ParagraphDecoration(line: RenderedParagraph, private val margin: Int, private val reversed: Boolean) :
  LeadingMarginSpan, AlignmentSpan, UpdateLayout, NoCopySpan {
  private val style = line.style
  private val marker = line.marker
  private val slot = minOf(margin, line.markerWidth())
  private var markerPaint: Paint? = null

  fun matches(line: RenderedParagraph, indent: Int, opposite: Boolean) =
    reversed == opposite && margin == indent && style == line.style && marker == line.marker && slot == minOf(indent, line.markerWidth())

  override fun getAlignment() = when (style.alignment) {
    ParagraphAlignment.START -> if (reversed) Layout.Alignment.ALIGN_OPPOSITE else Layout.Alignment.ALIGN_NORMAL
    ParagraphAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
    ParagraphAlignment.END -> if (reversed) Layout.Alignment.ALIGN_NORMAL else Layout.Alignment.ALIGN_OPPOSITE
  }

  override fun getLeadingMargin(first: Boolean) = margin

  override fun drawLeadingMargin(
    canvas: Canvas, paint: Paint, x: Int, dir: Int, top: Int, baseline: Int, bottom: Int,
    text: CharSequence, start: Int, end: Int, first: Boolean, layout: Layout,
  ) {
    if (!first || marker.isEmpty() || slot <= 0 || start != (text as? Spanned)?.getSpanStart(this)) return
    val center = layout.getPrimaryHorizontal(start) - dir * slot / 2f
    val ink = markerPaint ?: Paint(Paint.ANTI_ALIAS_FLAG).also { markerPaint = it }
    ink.color = paint.color
    ink.typeface = paint.typeface
    ink.textSize = minOf(BODY_SIZE, (layout.textBottom(layout.getLineForOffset(start)) - top).toFloat())
    ink.textAlign = Paint.Align.CENTER
    val width = ink.measureText(marker)
    if (width > slot * .9f) ink.textSize *= slot * .9f / width
    canvas.drawText(marker, center, baseline.toFloat(), ink)
  }

  fun isCheckboxAt(layout: Layout, start: Int, x: Float): Boolean {
    if (style.list != ParagraphList.CHECKLIST || marker.isEmpty()) return false
    val direction = layout.getParagraphDirection(layout.getLineForOffset(start))
    return (layout.getPrimaryHorizontal(start) - x) * direction in 0f..slot.toFloat()
  }
}

internal fun Spanned.checkboxAt(layout: Layout, x: Float, y: Int): Int? {
  if (y !in 0 until layout.height) return null
  val line = layout.getLineForVertical(y)
  if (y >= layout.textBottom(line)) return null
  val start = layout.getLineStart(line)
  return start.takeIf {
    getSpans(start, start, ParagraphDecoration::class.java).any { span ->
      getSpanStart(span) == start && span.isCheckboxAt(layout, start, x)
    }
  }
}

private class PhotoSpace(val height: Int) : LineHeightSpan, UpdateLayout, NoCopySpan {
  override fun chooseHeight(
    text: CharSequence, start: Int, end: Int, spanstartv: Int, v: Int, fm: Paint.FontMetricsInt,
  ) {
    // Android calls this for every wrapped line of the paragraph. Follow the live LF
    // during IME edits, and leave the ascent (and thus the baseline) untouched.
    if (end > start && text[end - 1] == '\n' && (text as? Spanned)?.getSpanStart(this) == end - 1) {
      fm.descent += height
      // Older StaticLayout versions also pad the LF before a final empty line.
      // Only that empty line should get the font's bottom padding, as in EditText.
      fm.bottom = fm.descent
    }
  }
}

/** The native line box includes the photo. The caret and list marker belong to the text only. */
internal fun Layout.textBottom(line: Int): Int {
  val bottom = getLineBottom(line)
  val body = text as? Spanned ?: return bottom
  val lf = getLineEnd(line) - 1
  if (lf < getLineStart(line) || body.getOrNull(lf) != '\n') return bottom
  val space = body.getSpans(lf, lf + 1, PhotoSpace::class.java).firstOrNull { body.getSpanStart(it) == lf }
    ?: return bottom
  return bottom - space.height
}

/** Layout paints highlights, the selection and the cursor across the entire line box. */
internal fun Layout.clipPhotoSpaces(canvas: Canvas, paddingTop: Int = 0) {
  val body = text as? Spanned ?: return
  val clip = canvas.clipBounds
  val start = getLineStart(getLineForVertical(clip.top - paddingTop))
  val end = getLineEnd(getLineForVertical(clip.bottom - paddingTop))
  if (start == end) return
  for (space in body.getSpans(start, end, PhotoSpace::class.java)) {
    val lf = body.getSpanStart(space)
    if (body.getOrNull(lf) != '\n') continue
    val bottom = getLineBottom(getLineForOffset(lf)) + paddingTop
    canvas.clipOutRect(clip.left, bottom - space.height, clip.right, bottom)
  }
}

private inline fun <reified T : Any> Spannable.indexSpans(): MutableMap<Int, T> {
  val existing = mutableMapOf<Int, T>()
  for (span in getSpans(0, length, T::class.java)) {
    existing.put(getSpanStart(span), span)?.let { removeSpan(it) }
  }
  return existing
}

internal fun Spannable.applyPageSpans(editor: PageTextEditor, width: Int, bold: Typeface, dark: Boolean) {
  applyRuns(editor.runs, bold, dark)
  applyParagraphs(editor.page, width)
  applyFigures(editor.page.figures)
}

private fun Spannable.applyFigures(figures: List<TextFigure>) {
  val existing = indexSpans<PhotoSpace>()
  for (figure in figures) {
    val start = figure.offset
    val old = existing.remove(start)
    if (old != null) {
      if (getSpanEnd(old) == start + 1 && old.height == figure.height) continue
      removeSpan(old)
    }
    setSpan(PhotoSpace(figure.height), start, start + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
  }
  existing.values.forEach { removeSpan(it) }
}

private fun Spannable.applyRuns(runs: List<TextSpan>, bold: Typeface, dark: Boolean) {
  val existing = indexSpans<RunSpan>()
  for (run in runs) {
    val old = existing.remove(run.start)
    if (old != null) {
      if (getSpanEnd(old) == run.end && old.style == run.style) continue
      removeSpan(old)
    }
    setSpan(RunSpan(run.style, bold, dark), run.start, run.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
  }
  existing.values.forEach { removeSpan(it) }
}

internal fun Spannable.applyParagraphs(page: PageText, width: Int) {
  val existing = indexSpans<ParagraphDecoration>()
  for (line in page.paragraphsForLayout()) {
    val old = existing.remove(line.start)
    val margin = line.leadingMargin(width)
    val opposite = line.span.rtl?.let { it != page.value.isRtlParagraph(line.start, line.end) } == true
    val flags = if (line.start == line.end) Spanned.SPAN_INCLUSIVE_INCLUSIVE else Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
    if (old != null) {
      if (getSpanEnd(old) == line.end && getSpanFlags(old) == flags && old.matches(line, margin, opposite)) continue
      removeSpan(old)
    }
    setSpan(ParagraphDecoration(line, margin, opposite), line.start, line.end, flags)
  }
  existing.values.forEach { removeSpan(it) }
}
