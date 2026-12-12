package dev.pampa.pampanotes.quaderno.text

import android.graphics.Canvas
import android.graphics.Paint
import android.text.Layout
import android.text.NoCopySpan
import android.text.Spannable
import android.text.Spanned
import dev.pampa.pampanotes.core.quaderno.model.ParagraphAlignment
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.core.quaderno.text.BODY_SIZE
import dev.pampa.pampanotes.core.quaderno.text.RenderedParagraph

/**
 * Android skips native paragraph spans on the empty line after the last LF.
 * A non-layout span keeps the marker and hit target without adding a character
 * or changing the line above. It is also used for a continued quote whose
 * logical direction is different from the first strong character on this page.
 */
internal class ExtraMargin(
  val paragraph: RenderedParagraph, val margin: Int, val empty: Boolean,
) : NoCopySpan {
  private val slot = paragraph.markerSlot(margin)

  private fun direction(layout: Layout, line: Int): Int = when (paragraph.span.rtl) {
    true -> -1
    false -> 1
    null -> layout.getParagraphDirection(line)
  }

  fun caret(layout: Layout, line: Int): Float {
    val position = when (paragraph.style.alignment) {
      ParagraphAlignment.START -> margin.toFloat()
      ParagraphAlignment.CENTER -> (layout.width + margin) / 2f
      ParagraphAlignment.END -> layout.width.toFloat()
    }
    return if (direction(layout, line) > 0) position else layout.width - position
  }

  fun checkbox(layout: Layout, line: Int, x: Float) = paragraph.style.list == ParagraphList.CHECKLIST &&
    paragraph.marker.isNotEmpty() && (caret(layout, line) - x) * direction(layout, line) in 0f..slot.toFloat()

  fun draw(canvas: Canvas, layout: Layout, line: Int, paint: Paint) {
    val dir = direction(layout, line)
    val top = layout.getLineTop(line)
    val bottom = layout.textBottom(line)
    if (paragraph.style.quote) {
      val space = margin - slot
      val edge = if (dir > 0) 0 else layout.width
      // Android has already placed the text flush against the opposite edge
      // for a bidi continuation. Use the paper padding there, clear of glyphs.
      val center = edge + dir * (if (empty) space - minOf(32, space) / 2f else -12f)
      val half = minOf(1.5f, space / 2f)
      paint.color = layout.paint.color
      paint.alpha = paint.alpha * 2 / 5
      canvas.drawRect(center - half, top.toFloat(), center + half, bottom.toFloat(), paint)
    }
    if (!empty || slot <= 0 || paragraph.marker.isEmpty()) return
    paint.color = layout.paint.color
    paint.typeface = layout.paint.typeface
    paint.textSize = minOf(BODY_SIZE, (bottom - top).toFloat())
    paint.textAlign = Paint.Align.CENTER
    val width = paint.measureText(paragraph.marker)
    if (width > slot * .9f) paint.textSize *= slot * .9f / width
    canvas.drawText(paragraph.marker, caret(layout, line) - dir * slot / 2f,
      layout.getLineBaseline(line).toFloat(), paint)
  }
}

internal fun RenderedParagraph.markerSlot(margin: Int) =
  minOf(markerWidth(), if (style.quote) margin - minOf(8, margin / 3) else margin)

internal fun Layout.lastMargin(): ExtraMargin? {
  val body = text as? Spanned ?: return null
  if (body.lastOrNull() != '\n') return null
  return body.getSpans(body.length, body.length, ExtraMargin::class.java).firstOrNull {
    it.empty && body.getSpanStart(it) == body.length
  }
}

internal fun Layout.caretHorizontal(offset: Int): Float {
  if (offset == text.length) lastMargin()?.let { return it.caret(this, lineCount - 1) }
  return getPrimaryHorizontal(offset)
}

internal fun Layout.drawExtraMargins(canvas: Canvas) {
  val body = text as? Spanned ?: return
  val clip = canvas.clipBounds
  val first = getLineForVertical(clip.top)
  val last = getLineForVertical(clip.bottom)
  val extras = body.getSpans(getLineStart(first), getLineEnd(last), ExtraMargin::class.java)
  if (extras.isEmpty()) return
  val paint = Paint(Paint.ANTI_ALIAS_FLAG)
  for (extra in extras) {
    val position = body.getSpanStart(extra)
    if (extra.empty) {
      if (position == body.length && body.lastOrNull() == '\n') extra.draw(canvas, this, lineCount - 1, paint)
    } else {
      val from = maxOf(first, getLineForOffset(position))
      val until = minOf(last, getLineForOffset((body.getSpanEnd(extra) - 1).coerceAtLeast(position)))
      for (line in from..until) extra.draw(canvas, this, line, paint)
    }
  }
}

internal fun Spannable.setExtraMargin(line: RenderedParagraph, width: Int, empty: Boolean) {
  val flags = if (empty) Spanned.SPAN_INCLUSIVE_INCLUSIVE else Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
  setSpan(ExtraMargin(line, line.leadingMargin(width), empty), line.start, line.end, flags)
}
