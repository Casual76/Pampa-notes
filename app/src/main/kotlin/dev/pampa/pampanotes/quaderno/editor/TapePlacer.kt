package dev.pampa.pampanotes.quaderno.editor

import android.graphics.Paint
import android.text.Layout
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
  private var typed: List<TextBox> = emptyList()
  private var ink: List<TextBox> = emptyList()

  fun place(drawn: PenStroke, tools: NotebookTools): PenStroke {
    val points = if (tools.tapeStraight) TapePlacement.straighten(drawn.points)
      else TapePlacement.smooth(drawn.points, drawn.width)
    val style = TapeStyle(tools.tapePattern)
    var stroke = drawn.copy(points = points, tape = style.takeUnless { it.isDefault })
    if (tools.tapeFitText) {
      // D59: only ever thinner than the chosen thickness, centred on the text under the strip.
      val (left, right, y) = TapeFitting.span(points)
      measure()
      stroke = TapeFitting.fit(stroke, TapeFitting.text(typed, ink, left, right, y), drawn.width)
    }
    return stroke
  }

  private fun measure() {
    val page = sheet.page
    val layout = sheet.editor.layout
    if (page === measuredPage && layout === measuredLayout) return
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
    this.typed = typed
    ink = TapeFitting.inkBoxes(page.strokes)
  }
}
