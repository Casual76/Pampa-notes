package dev.pampa.pampanotes.quaderno.editor

import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Region
import android.graphics.RegionIterator
import android.os.Build
import android.text.Layout
import android.text.Spanned
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import android.widget.TextView
import dev.pampa.pampanotes.core.quaderno.ink.TextBox
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.quaderno.text.RunSpan
import dev.pampa.pampanotes.quaderno.text.glyphBox
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/** The words close to the tip, grouped into the physical lines of the editor. */
internal class TapeLines {
  private val path = Path()
  private val clip = Region()
  private val region = Region()
  private val interval = Rect()
  private val rect = RectF()
  private val font = Paint.FontMetricsInt()
  private val rows = ArrayList<List<TextBox>?>()
  private val touched = ArrayList<TextBox>()
  private var first = 0
  private var last = -1
  private var measured = WeakReference<Layout>(null)
  private var content = WeakReference<PageText>(null)
  private var padding = 0
  private var top = 0

  fun under(view: TextView, page: PageText, left: Float, right: Float, y: Float, reach: Float): List<TextBox> {
    val layout = view.layout ?: return emptyList()
    val local = y - view.totalPaddingTop
    if (local + reach < 0 || local - reach > layout.height) return emptyList()
    val from = layout.getLineForVertical((local - reach).toInt())
    val to = layout.getLineForVertical((local + reach).toInt())
    if (measured.get() !== layout || content.get() !== page ||
      padding != view.totalPaddingLeft || top != view.totalPaddingTop || from < first || to > last) {
      measured = WeakReference(layout)
      content = WeakReference(page)
      padding = view.totalPaddingLeft
      top = view.totalPaddingTop
      // A little room for vertical jitter. Never walk the rest of the lesson.
      first = maxOf(0, from - 2)
      last = minOf(layout.lineCount - 1, to + 2)
      rows.clear()
      repeat(last - first + 1) { rows.add(null) }
    }
    touched.clear()
    for (line in from..to) {
      // A word outside its row is eligible for a small amount of slack.
      // Keep at least that much of the neighbouring line, including font padding.
      val lineTop = layout.getLineTop(line)
      val lineBottom = layout.getLineBottom(line)
      val spare = (lineBottom - lineTop) * .5f
      if (local !in lineTop - spare..lineBottom + spare) continue
      val row = rows[line - first] ?: words(layout, line).also { rows[line - first] = it }
      var low = Float.POSITIVE_INFINITY
      var high = Float.NEGATIVE_INFINITY
      for (word in row) {
        if (word.right < left || word.left > right) continue
        low = minOf(low, word.top)
        high = maxOf(high, word.bottom)
      }
      if (high > low && (high + low) * .5f in y - reach..y + reach) {
        touched.add(TextBox(left, low, right, high))
      }
    }
    return touched
  }

  private fun words(layout: Layout, line: Int): List<TextBox> {
    val body = layout.text
    val first = layout.getLineStart(line)
    val end = layout.getLineEnd(line)
    if (end == first) return emptyList()
    val baseline = top + layout.getLineBaseline(line)
    val result = ArrayList<TextBox>()
    // Newer Android versions can measure every visual advance in one pass.
    // Avoid allocating an array proportional to an exceptionally long unbroken line.
    val boxes = when {
      end - first > 4096 -> null
      Build.VERSION.SDK_INT >= 34 -> FloatArray((end - first) * 4).also { layout.fillCharacterBounds(first, end, it, 0) }
      else -> simpleLine(layout, line, first, end)
    }
    val lineLeft = if (boxes == null) layout.getLineLeft(line) else 0f
    val lineRight = if (boxes == null) layout.getLineRight(line) else 0f
    var i = first
    var through = first
    var haveLatinMetrics = false
    while (i < end) {
      if (body[i].isWhitespace()) {
        i++
        continue
      }
      if (i >= through) {
        through = if (body is Spanned) body.nextSpanTransition(i, end, RunSpan::class.java) else end
        haveLatinMetrics = false
      }
      val start = i
      var latin = true
      while (i < through && !body[i].isWhitespace()) {
        if (body[i].code > 127) latin = false
        i++
      }
      if (!haveLatinMetrics || !latin) layout.glyphBox(start, i, font)
      haveLatinMetrics = latin
      val upper = (baseline + font.ascent).toFloat()
      val lower = (baseline + font.descent).toFloat()
      fun add(left: Float, right: Float) {
        if (right > left) result.add(TextBox(padding + left, upper, padding + right, lower))
      }
      if (boxes != null) {
        var low = Float.POSITIVE_INFINITY
        var high = Float.NEGATIVE_INFINITY
        for (index in start until i) {
          val at = (index - first) * 4
          val left = boxes[at]
          val right = boxes[at + 2]
          if (left >= right) continue
          // The same logical word can have more than one visual interval.
          if (left > high + .01f || right < low - .01f) {
            add(low, high)
            low = left
            high = right
          } else {
            low = minOf(low, left)
            high = maxOf(high, right)
          }
        }
        add(low, high)
      } else {
        layout.getSelectionPath(start, i, path)
        if (path.isRect(rect)) {
          add(maxOf(lineLeft, rect.left), minOf(lineRight, rect.right))
        } else {
          // A selection ending at a soft wrap can paint another rectangle on
          // the next line. Intersect one row here, keeping disjoint pieces apart.
          val row = layout.getLineTop(line)
          clip.set(floor(lineLeft).toInt(), row, ceil(lineRight).toInt(), row + 1)
          region.setPath(path, clip)
          val segments = RegionIterator(region)
          while (segments.next(interval)) add(interval.left.toFloat(), interval.right.toFloat())
        }
      }
    }
    return result
  }

  /**
   * Before API 34 a selection path per word is expensive on a line of short
   * words. A plain Latin run can be measured once. Use the actual layout if
   * shaping, spacing or the paragraph make its measured end disagree.
   */
  private fun simpleLine(layout: Layout, line: Int, start: Int, end: Int): FloatArray? {
    if (layout.getParagraphDirection(line) != Layout.DIR_LEFT_TO_RIGHT || layout.getEllipsisCount(line) > 0) return null
    val text = layout.text
    var limit = end
    while (limit > start && text[limit - 1].isWhitespace()) limit--
    var spaces = 0
    for (i in start until limit) {
      val c = text[i]
      if (c !in ' '..'~' && c !in 'À'..'Ö' && c !in 'Ø'..'ö' && c !in 'ø'..'ÿ' &&
        c != '’' && c !in '\u0300'..'\u030c') return null
      if (c == ' ') spaces++
    }
    if (spaces < 4) return null
    val paint = TextPaint(layout.paint)
    if (text is Spanned) {
      for (style in text.getSpans(start, limit, MetricAffectingSpan::class.java)) {
        if (style !is RunSpan || text.getSpanStart(style) > start || text.getSpanEnd(style) < limit) return null
        style.updateMeasureState(paint)
      }
    }
    val bounds = FloatArray(4 * (end - start))
    val count = paint.getTextWidths(text, start, limit, bounds)
    if (count != limit - start) return null
    var x = if (limit == end && line < layout.lineCount - 1) layout.getLineRight(line) else layout.getPrimaryHorizontal(limit)
    // Moving backwards allows the horizontal bounds to overwrite the advances.
    for (i in count - 1 downTo 0) {
      bounds[i * 4 + 2] = x
      x -= bounds[i]
      bounds[i * 4] = x
    }
    return bounds.takeIf { abs(x - layout.getPrimaryHorizontal(start)) <= .1f }
  }
}
