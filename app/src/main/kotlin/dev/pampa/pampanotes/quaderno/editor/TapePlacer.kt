package dev.pampa.pampanotes.quaderno.editor

import android.text.Layout
import dev.pampa.pampanotes.core.quaderno.ink.TapeBand
import dev.pampa.pampanotes.core.quaderno.ink.TapeBoxes
import dev.pampa.pampanotes.core.quaderno.ink.TapeFitting
import dev.pampa.pampanotes.core.quaderno.ink.TapePlacement
import dev.pampa.pampanotes.core.quaderno.ink.TextBox
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.core.quaderno.model.StrokeAppend
import dev.pampa.pampanotes.core.quaderno.model.TapeStyle
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import java.lang.ref.WeakReference

/**
 * Turns the gesture into a strip while it is being drawn: straight or without tremor, with the
 * chosen pattern, and fitted to the line of text under it when «Adatta spessore al testo» is on.
 * Only nearby lines are measured. A new tape can reuse the previous word and handwriting boxes.
 */
internal class TapePlacer(private val sheet: NotebookSheet) {
  private var measuredPage = WeakReference<NotePage>(null)
  private var measuredLayout = WeakReference<Layout>(null)
  private var measuredInk = WeakReference<List<PenStroke>>(null)
  private var inkFrom = 0f
  private var inkTo = 0f
  private val typed = TapeLines()
  private var ink = TapeBoxes(emptyList())
  private val lastQuery = FloatArray(4)
  private var lastText: TapeBand? = null
  private var hasLast = false

  /**
   * The text under the strip. Only the boxes near its height take part, and a sample that does
   * not move the strip's span asks nothing at all.
   */
  private fun text(left: Float, right: Float, y: Float, width: Float): TapeBand? {
    val page = sheet.page
    val layout = sheet.editor.layout
    if (measuredPage.get() !== page || measuredLayout.get() !== layout || !hasLast ||
      lastQuery[0] != left || lastQuery[1] != right || lastQuery[2] != y || lastQuery[3] != width) {
      val reach = maxOf(width * WINDOW, MIN_WINDOW)
      val words = typed.under(sheet.editor, page.text, left, right, y, reach)
      lastText = TapeFitting.text(words, left, right, y, width) { handwriting(page.strokes, y, reach) }
      if (measuredPage.get() !== page) measuredPage = WeakReference(page)
      if (measuredLayout.get() !== layout) measuredLayout = WeakReference(layout)
      lastQuery[0] = left
      lastQuery[1] = right
      lastQuery[2] = y
      lastQuery[3] = width
      hasLast = true
    }
    return lastText
  }

  fun place(drawn: PenStroke, tools: NotebookTools): PenStroke {
    val points = if (tools.tapeStraight) TapePlacement.straighten(drawn.points)
      else TapePlacement.smooth(drawn.points, drawn.width)
    val style = TapeStyle(tools.tapePattern)
    var stroke = drawn.copy(points = points, tape = style.takeUnless { it.isDefault })
    if (tools.tapeFitText) {
      // D59: never thicker than chosen; a fitted strip covers its text at every vertex.
      val (left, right, y) = TapeFitting.span(points)
      stroke = TapeFitting.fit(stroke, text(left, right, y, drawn.width), drawn.width)
    }
    return stroke
  }

  /** Tapes and highlighters do not change the handwritten letters. Reusing the
   * measurements requires the very same pen strokes, not merely the same IDs. */
  private fun handwriting(strokes: List<PenStroke>, y: Float, reach: Float): List<TextBox> {
    if (strokes.isEmpty()) return emptyList()
    val old = measuredInk.get()
    if (y - reach < inkFrom || y + reach > inkTo || old == null || old !== strokes && !sameLetters(old, strokes)) {
      inkFrom = y - 2 * reach
      inkTo = y + 2 * reach
      val nearby = sheet.renderedInkIndex?.inBand(strokes, inkFrom, inkTo)
      if (nearby == null) {
        // Before the first frame, measure the page once. Keep the result
        // through a drag and any following tapes on the same handwriting.
        inkFrom = Float.NEGATIVE_INFINITY
        inkTo = Float.POSITIVE_INFINITY
      }
      ink = TapeBoxes(TapeFitting.inkBoxes(nearby ?: strokes))
    }
    if (old !== strokes) measuredInk = WeakReference(strokes)
    return ink.near(y, reach)
  }

  private fun sameLetters(before: List<PenStroke>, after: List<PenStroke>): Boolean =
    after is StrokeAppend && after.follows(before) &&
      (after.appended.brush == Brush.TAPE || after.appended.brush == Brush.HIGHLIGHTER)

  private companion object {
    /** How far above and below the strip a box may lie to count, in thicknesses: lines of large writing fit. */
    const val WINDOW = 4f
    const val MIN_WINDOW = 120f
  }
}
