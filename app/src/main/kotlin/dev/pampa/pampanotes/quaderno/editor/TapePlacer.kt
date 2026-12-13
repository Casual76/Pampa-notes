package dev.pampa.pampanotes.quaderno.editor

import android.graphics.Paint
import android.text.Layout
import dev.pampa.pampanotes.core.quaderno.ink.TapeBand
import dev.pampa.pampanotes.core.quaderno.ink.TapeBoxes
import dev.pampa.pampanotes.core.quaderno.ink.TapeFitting
import dev.pampa.pampanotes.core.quaderno.ink.TapePlacement
import dev.pampa.pampanotes.core.quaderno.ink.TextBox
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.core.quaderno.model.TapeStyle
import dev.pampa.pampanotes.quaderno.text.glyphBox
import dev.pampa.pampanotes.quaderno.tools.NotebookTools

/**
 * Turns the gesture into a strip while it is being drawn: straight or without tremor, with the
 * chosen pattern, and fitted to the line of text under it when «Adatta spessore al testo» is on.
 * The text boxes are measured once per page and layout, not at every frame of the gesture.
 */
internal class TapePlacer(private val sheet: NotebookSheet) {
  private var measuredPage: NotePage? = null
  private var measuredLayout: Layout? = null
  private var typed = TapeBoxes(emptyList())
  private var ink = TapeBoxes(emptyList())
  private val lastQuery = FloatArray(4)
  private var lastText: TapeBand? = null
  private var hasLast = false

  /**
   * The text under the strip. Only the boxes near its height take part, and a sample that does
   * not move the strip's span asks nothing at all.
   */
  private fun text(left: Float, right: Float, y: Float, width: Float): TapeBand? {
    if (measure() || !hasLast || lastQuery[0] != left || lastQuery[1] != right || lastQuery[2] != y ||
      lastQuery[3] != width) {
      val reach = maxOf(width * WINDOW, MIN_WINDOW)
      lastText = TapeFitting.text(typed.near(y, reach), ink.near(y, reach), left, right, y)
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

  /** True when the page or its layout changed since the boxes were measured. */
  private fun measure(): Boolean {
    val page = sheet.page
    val layout = sheet.editor.layout
    if (page === measuredPage && layout === measuredLayout) return false
    measuredPage = page
    measuredLayout = layout
    val typed = ArrayList<TextBox>()
    if (layout != null) {
      // The editor is laid out at the origin of the sheet, in sheet units.
      val left = sheet.editor.totalPaddingLeft.toFloat()
      val top = sheet.editor.totalPaddingTop.toFloat()
      val text = layout.text
      val font = Paint.FontMetricsInt()
      for (line in 0 until layout.lineCount) {
        val start = layout.getLineStart(line)
        val end = layout.getLineEnd(line)
        if ((start until end).all { text[it].isWhitespace() }) continue
        // The glyphs' own box: line spacing and a photo below would make the band taller and lower.
        layout.glyphBox(line, font)
        val baseline = layout.getLineBaseline(line).toFloat()
        typed.add(TextBox(left + layout.getLineLeft(line), top + baseline + font.ascent,
          left + layout.getLineRight(line), top + baseline + font.descent))
      }
    }
    this.typed = TapeBoxes(typed)
    ink = TapeBoxes(TapeFitting.inkBoxes(page.strokes))
    return true
  }

  private companion object {
    /** How far above and below the strip a box may lie to count, in thicknesses: lines of large writing fit. */
    const val WINDOW = 4f
    const val MIN_WINDOW = 120f
  }
}
