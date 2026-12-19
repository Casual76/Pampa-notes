package dev.pampa.pampanotes.quaderno.text

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.core.graphics.ColorUtils
import android.os.Build
import android.text.Layout
import android.text.NoCopySpan
import android.text.Spannable
import android.text.Spanned
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.style.AlignmentSpan
import android.text.style.CharacterStyle
import android.text.style.LeadingMarginSpan
import android.text.style.LineHeightSpan
import android.text.style.MetricAffectingSpan
import android.text.style.UpdateLayout
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.ParagraphAlignment
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.core.quaderno.model.TextFigure
import dev.pampa.pampanotes.core.quaderno.model.TextFont
import dev.pampa.pampanotes.core.quaderno.model.TextScript
import dev.pampa.pampanotes.core.quaderno.model.TextSpan
import dev.pampa.pampanotes.core.quaderno.model.TextStyle
import dev.pampa.pampanotes.core.quaderno.text.BODY_SIZE
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.RenderedParagraph
import dev.pampa.pampanotes.core.quaderno.text.TextLinks
import dev.pampa.pampanotes.core.quaderno.text.paragraphsForLayout
import dev.pampa.pampanotes.core.quaderno.text.isRtlParagraph
import dev.pampa.pampanotes.core.quaderno.text.visibleTextColor
import kotlin.math.roundToInt

private object BuiltinTypefaces {
  val serifRegular: Typeface = Typeface.SERIF
  val serifBold: Typeface by lazy { Typeface.create(Typeface.SERIF, Typeface.BOLD) }
  val serifItalic: Typeface by lazy { Typeface.create(Typeface.SERIF, Typeface.ITALIC) }
  val serifBoldItalic: Typeface by lazy { Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC) }
  val monoRegular: Typeface = Typeface.MONOSPACE
  val monoBold: Typeface by lazy { Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) }
  val monoItalic: Typeface by lazy { Typeface.create(Typeface.MONOSPACE, Typeface.ITALIC) }
  val monoBoldItalic: Typeface by lazy { Typeface.create(Typeface.MONOSPACE, Typeface.BOLD_ITALIC) }
}

internal class RunSpan(val style: TextStyle, private val boldFace: Typeface, var dark: Boolean) :
  MetricAffectingSpan(), NoCopySpan {
  override fun updateMeasureState(paint: TextPaint) {
    val size = style.fontSize ?: BODY_SIZE
    paint.textSize = size
    when (TextFont.fromId(style.font)) {
      TextFont.SERIF -> {
        val tf = when {
          style.bold && style.italic -> BuiltinTypefaces.serifBoldItalic
          style.bold -> BuiltinTypefaces.serifBold
          style.italic -> BuiltinTypefaces.serifItalic
          else -> BuiltinTypefaces.serifRegular
        }
        paint.typeface = tf
        if (style.bold && !tf.isBold) paint.isFakeBoldText = true
        if (style.italic && !tf.isItalic) paint.textSkewX = -0.22f
      }
      TextFont.MONOSPACE -> {
        val tf = when {
          style.bold && style.italic -> BuiltinTypefaces.monoBoldItalic
          style.bold -> BuiltinTypefaces.monoBold
          style.italic -> BuiltinTypefaces.monoItalic
          else -> BuiltinTypefaces.monoRegular
        }
        paint.typeface = tf
        if (style.bold && !tf.isBold) paint.isFakeBoldText = true
        if (style.italic && !tf.isItalic) paint.textSkewX = -0.22f
      }
      TextFont.DEFAULT -> {
        if (style.bold) paint.typeface = boldFace
        if (style.italic) paint.textSkewX = -0.22f
      }
    }
    if (style.script != TextScript.NORMAL) {
      paint.textSize = size * .65f
      paint.baselineShift = (size * if (style.script == TextScript.SUPERSCRIPT) -.35f else .18f).roundToInt()
    }
  }

  override fun updateDrawState(paint: TextPaint) {
    updateMeasureState(paint)
    if (style.underline) paint.isUnderlineText = true
    if (style.strike) paint.isStrikeThruText = true
    val fg = style.color?.let { visibleTextColor(it, dark) } ?: paint.color
    val rawBg = style.highlight
    if (rawBg != null) {
      val bg = visibleTextColor(rawBg, dark)
      paint.bgColor = bg
      // D46/T14 · Solo in vista scura garantisce contrasto WCAG >= 4.5:1 componendo eventuali sfondi traslucidi su nero;
      // in vista chiara / esportazione / stampa lascia invariati i colori scelti dall'utente.
      paint.color = if (dark) {
        val effectiveBg = ColorUtils.compositeColors(bg, Color.BLACK)
        if (ColorUtils.calculateContrast(fg, effectiveBg) < 4.5) {
          val blackContrast = ColorUtils.calculateContrast(Color.BLACK, effectiveBg)
          val whiteContrast = ColorUtils.calculateContrast(Color.WHITE, effectiveBg)
          if (blackContrast >= whiteContrast) Color.BLACK else Color.WHITE
        } else {
          fg
        }
      } else {
        fg
      }
    } else {
      paint.color = fg
    }
  }
}

internal class LinkStyleSpan(val url: String, var dark: Boolean) : CharacterStyle(), NoCopySpan {
  override fun updateDrawState(paint: TextPaint) {
    paint.isUnderlineText = true
    paint.color = if (dark) 0xFF60A5FA.toInt() else 0xFF1D4ED8.toInt()
  }
}

private open class ParagraphDecoration(line: RenderedParagraph, private val margin: Int, private val reversed: Boolean) :
  LeadingMarginSpan, AlignmentSpan, UpdateLayout, NoCopySpan {
  private val style = line.style
  private val marker = line.marker
  private val markerWidth = line.markerWidth()
  // Under the 40% cap leave a strip for the quote outside the marker hit area.
  private val slot = line.markerSlot(margin)
  private var marginPaint: Paint? = null

  fun matches(line: RenderedParagraph, indent: Int, opposite: Boolean) =
    reversed == opposite && margin == indent && style == line.style && marker == line.marker && markerWidth == line.markerWidth()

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
    val from = (text as? Spanned)?.getSpanStart(this) ?: return
    if (start < from) return
    val drawMarker = first && start == from && marker.isNotEmpty() && slot > 0
    if ((!style.quote || reversed) && !drawMarker) return
    val ink = marginPaint ?: Paint(Paint.ANTI_ALIAS_FLAG).also { marginPaint = it }
    val textBottom = layout.textBottom(layout.getLineForOffset(start))
    if (style.quote && !reversed) {
      val space = margin - slot
      val center = x + dir * (space - minOf(32, space) / 2f)
      val half = minOf(1.5f, space / 2f)
      ink.color = paint.color
      ink.alpha = ink.alpha * 2 / 5
      canvas.drawRect(center - half, top.toFloat(), center + half, textBottom.toFloat(), ink)
    }
    if (!drawMarker) return
    val center = layout.getPrimaryHorizontal(start) - dir * slot / 2f
    ink.color = paint.color
    ink.typeface = paint.typeface
    ink.textSize = minOf(BODY_SIZE, (textBottom - top).toFloat())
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

private class SpacedParagraph(line: RenderedParagraph, margin: Int, reversed: Boolean) :
  ParagraphDecoration(line, margin, reversed), LineHeightSpan.WithDensity by LineSpacing(line.style.lineSpacing)

internal open class LineSpacing(private val percent: Int) : LineHeightSpan.WithDensity {
  private var previousStart = 0
  private var previousEnd = -1
  private var previousExtra = 0
  private var previousDescent = 0

  override fun chooseHeight(
    text: CharSequence, start: Int, end: Int, spanstartv: Int, v: Int, fm: Paint.FontMetricsInt, paint: TextPaint,
  ) {
    // When a run wraps, StaticLayout can seed the next line with the entire
    // preceding line's modified metrics, including bigger runs that ended there.
    if (start == previousEnd && text is Spanned &&
      (percent != 100 || text.getSpans(start, end, SpacedParagraph::class.java).isEmpty())) {
      if (Build.VERSION.SDK_INT >= 33 || text.nextSpanTransition(previousStart, end, RunSpan::class.java) < end) {
        text.restoreMetrics(start, end, paint, fm)
      } else if (fm.descent == previousDescent) {
        // Older Paint has no range metrics. Keep Android's fallback for a single run.
        fm.descent -= previousExtra
        fm.bottom -= previousExtra
      }
    }
    val descent = fm.descent
    chooseHeight(text, start, end, spanstartv, v, fm)
    previousExtra = fm.descent - descent
    previousStart = start
    previousEnd = end
    previousDescent = fm.descent
  }

  override fun chooseHeight(
    text: CharSequence, start: Int, end: Int, spanstartv: Int, v: Int, fm: Paint.FontMetricsInt,
  ) {
    val extra = ((fm.descent - fm.ascent) * (percent - 100) + 50) / 100
    fm.descent += extra
    fm.bottom += extra
  }
}

private fun Spanned.restoreMetrics(start: Int, end: Int, paint: TextPaint, fm: Paint.FontMetricsInt) {
  val raw = Paint.FontMetricsInt()
  val ink = TextPaint()
  fm.top = 0
  fm.ascent = 0
  fm.descent = 0
  fm.bottom = 0
  var offset = start
  while (offset < end) {
    val limit = nextSpanTransition(offset, end, RunSpan::class.java)
    ink.set(paint)
    getSpans(offset, limit, RunSpan::class.java).firstOrNull()?.updateMeasureState(ink)
    ink.getFontMetricsInt(raw)
    val above = minOf(0, ink.baselineShift)
    val below = maxOf(0, ink.baselineShift)
    fm.top = minOf(fm.top, raw.top + above)
    fm.ascent = minOf(fm.ascent, raw.ascent + above)
    fm.descent = maxOf(fm.descent, raw.descent + below)
    fm.bottom = maxOf(fm.bottom, raw.bottom + below)
    if (Build.VERSION.SDK_INT >= 33) {
      // StaticLayout expands the shifted font box if fallback glyphs need more room.
      val length = limit - offset
      val rtl = TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(this, offset, length)
      ink.getFontMetricsInt(this, offset, length, offset, length, rtl, raw)
      fm.ascent = minOf(fm.ascent, raw.ascent)
      fm.descent = maxOf(fm.descent, raw.descent)
      fm.top = minOf(fm.top, fm.ascent)
      fm.bottom = maxOf(fm.bottom, fm.descent)
    }
    offset = limit
  }
}

internal fun Spanned.checkboxAt(layout: Layout, x: Float, y: Int): Int? {
  if (y !in 0 until layout.height) return null
  val line = layout.getLineForVertical(y)
  if (y >= layout.textBottom(line)) return null
  val start = layout.getLineStart(line)
  if (start == length && layout.lastMargin()?.checkbox(layout, line, x) == true) return start
  return start.takeIf {
    getSpans(start, start, ParagraphDecoration::class.java).any { span ->
      getSpanStart(span) == start && span.isCheckboxAt(layout, start, x)
    }
  }
}

internal fun Spanned.linkAt(layout: Layout, x: Float, y: Int): String? {
  if (y !in 0 until layout.height) return null
  val line = layout.getLineForVertical(y)
  if (y >= layout.textBottom(line)) return null
  if (x < layout.getLineLeft(line) || x > layout.getLineRight(line)) return null
  val rawOffset = layout.getOffsetForHorizontal(line, x)
  val lineStart = layout.getLineStart(line)
  val lineEnd = layout.getLineEnd(line)
  for (candidate in intArrayOf(rawOffset, rawOffset - 1)) {
    if (candidate !in lineStart until lineEnd) continue
    val hit = getSpans(candidate, candidate + 1, LinkStyleSpan::class.java).firstOrNull { span ->
      candidate in getSpanStart(span) until getSpanEnd(span)
    }
    if (hit != null) return hit.url
  }
  return null
}

// Even at 100%, the presence of a LineHeightSpan can carry metrics over a wrap.
// If a SpacedParagraph already handled the text, this span only adds the block below LF (photo or table).
internal open class BlockHeightSpan(val blockHeight: Int) : LineSpacing(100), UpdateLayout, NoCopySpan {
  override fun chooseHeight(
    text: CharSequence, start: Int, end: Int, spanstartv: Int, v: Int, fm: Paint.FontMetricsInt,
  ) {
    // Android calls this for every wrapped line of the paragraph. Follow the live LF
    // during IME edits, and leave the ascent (and thus the baseline) untouched.
    if (end > start && text[end - 1] == '\n' && (text as? Spanned)?.getSpanStart(this) == end - 1) {
      fm.descent += blockHeight
      // Older StaticLayout versions also pad the LF before a final empty line.
      // Only that empty line should get the font's bottom padding, as in EditText.
      fm.bottom = fm.descent
    }
  }
}

private class PhotoSpace(val height: Int) : BlockHeightSpan(height)

/**
 * The font box of the selected run relative to its baseline. Extra paragraph
 * spacing and the reserved height of a photo are not part of its glyphs.
 */
internal fun Layout.glyphBox(start: Int, end: Int, fm: Paint.FontMetricsInt) {
  val body = text
  val ink = TextPaint(paint)
  if (body is Spanned) body.getSpans(start, end, RunSpan::class.java).firstOrNull()?.updateMeasureState(ink)
  ink.getFontMetricsInt(fm)
  if (Build.VERSION.SDK_INT >= 33) {
    val fallback = Paint.FontMetricsInt()
    val rtl = TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(body, start, end - start)
    ink.getFontMetricsInt(body, start, end - start, start, end - start, rtl, fallback)
    fm.ascent = minOf(fm.ascent, fallback.ascent)
    fm.descent = maxOf(fm.descent, fallback.descent)
  }
  // An individual raised or lowered word moves as a whole. It does not
  // reserve the original baseline as the containing paragraph does.
  fm.ascent += ink.baselineShift
  fm.descent += ink.baselineShift
}

/** The native line box includes the photo. The caret and list marker belong to the text only. */
internal fun Layout.textBottom(line: Int): Int {
  val bottom = getLineBottom(line)
  val body = text as? Spanned ?: return bottom
  val lf = getLineEnd(line) - 1
  if (lf < getLineStart(line) || body.getOrNull(lf) != '\n') return bottom
  val space = body.getSpans(lf, lf + 1, BlockHeightSpan::class.java).firstOrNull { body.getSpanStart(it) == lf }
    ?: return bottom
  return bottom - space.blockHeight
}

/** Layout paints highlights, the selection and the cursor across the entire line box. */
internal fun Layout.clipPhotoSpaces(canvas: Canvas, paddingTop: Int = 0) {
  val body = text as? Spanned ?: return
  val clip = canvas.clipBounds
  val start = getLineStart(getLineForVertical(clip.top - paddingTop))
  val end = getLineEnd(getLineForVertical(clip.bottom - paddingTop))
  if (start == end) return
  for (space in body.getSpans(start, end, BlockHeightSpan::class.java)) {
    val lf = body.getSpanStart(space)
    if (body.getOrNull(lf) != '\n') continue
    val bottom = getLineBottom(getLineForOffset(lf)) + paddingTop
    canvas.clipOutRect(clip.left, bottom - space.blockHeight, clip.right, bottom)
  }
}

private inline fun <reified T : Any> Spannable.indexSpans(): MutableMap<Int, T> {
  val existing = mutableMapOf<Int, T>()
  for (span in getSpans(0, length, T::class.java)) {
    existing.put(getSpanStart(span), span)?.let { removeSpan(it) }
  }
  return existing
}

// A fresh layout for display or print always needs the entire link set.
internal fun Spannable.applyPageSpans(
  editor: PageTextEditor,
  width: Int,
  bold: Typeface,
  dark: Boolean,
  regular: Typeface? = null,
) = applyEditedPageSpans(editor, width, bold, dark, regular, refreshLinks = true)

internal fun Spannable.applyEditedPageSpans(
  editor: PageTextEditor,
  width: Int,
  bold: Typeface,
  dark: Boolean,
  regular: Typeface?,
  refreshLinks: Boolean,
) {
  applyRuns(editor.runs, bold, dark)
  if (refreshLinks) applyLinks(editor.page.value, dark)
  applyParagraphs(editor.page, width)
  applyFigures(editor.page.figures, editor.page.tables)
  if (regular != null) applyTables(editor.page.tables, width, regular, bold)
}

private fun Spannable.applyLinks(value: String, dark: Boolean) {
  val existing = indexSpans<LinkStyleSpan>()
  for (link in TextLinks.find(value)) {
    val old = existing.remove(link.start)
    if (old != null) {
      if (getSpanEnd(old) == link.end && old.url == link.url) {
        old.dark = dark
        continue
      }
      removeSpan(old)
    }
    setSpan(LinkStyleSpan(link.url, dark), link.start, link.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
  }
  existing.values.forEach { removeSpan(it) }
}

private fun Spannable.applyFigures(figures: List<TextFigure>, tables: List<dev.pampa.pampanotes.core.quaderno.model.TextTable> = emptyList()) {
  val existing = indexSpans<PhotoSpace>()
  fun reserve(start: Int, height: Int) {
    val old = existing.remove(start)
    if (old != null) {
      if (getSpanEnd(old) == start + 1 && old.height == height) return
      removeSpan(old)
    }
    setSpan(PhotoSpace(height), start, start + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
  }
  for (figure in figures) reserve(figure.offset, figure.height)
  // API 26–27 also need the LF padding correction without a photo/table, including
  // when spacing is reset to single and there is no longer a paragraph span.
  if (Build.VERSION.SDK_INT < 28 && lastOrNull() == '\n' &&
    figures.lastOrNull()?.offset != lastIndex && tables.lastOrNull()?.offset != lastIndex
  ) {
    reserve(lastIndex, 0)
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
  getSpans(0, length, ExtraMargin::class.java).forEach { removeSpan(it) }
  for (line in page.paragraphsForLayout()) {
    if (line.start == line.end && line.start > 0) {
      setExtraMargin(line, width, empty = true)
      continue
    }
    val old = existing.remove(line.start)
    val margin = line.leadingMargin(width)
    val opposite = line.span.rtl?.let { it != page.value.isRtlParagraph(line.start, line.end) } == true
    if (opposite && line.style.quote) setExtraMargin(line, width, empty = false)
    val spaced = line.style.lineSpacing != 100 && line.start < line.end
    // Spacing must run before PhotoSpace, even if an existing photo outlives a style change.
    val flags = when {
      line.start == line.end -> Spanned.SPAN_INCLUSIVE_INCLUSIVE
      spaced -> Spanned.SPAN_EXCLUSIVE_EXCLUSIVE or (1 shl Spanned.SPAN_PRIORITY_SHIFT)
      else -> Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
    }
    if (old != null) {
      if (getSpanEnd(old) == line.end && getSpanFlags(old) == flags && old.matches(line, margin, opposite)) continue
      removeSpan(old)
    }
    val span = if (spaced) SpacedParagraph(line, margin, opposite) else ParagraphDecoration(line, margin, opposite)
    setSpan(span, line.start, line.end, flags)
  }
  existing.values.forEach { removeSpan(it) }
}
