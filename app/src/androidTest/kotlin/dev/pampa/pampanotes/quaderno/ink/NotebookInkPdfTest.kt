package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Matrix
import android.graphics.pdf.PdfDocument
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import org.junit.Assert.assertEquals
import org.junit.Test

class NotebookInkPdfTest {
  @Test fun softwarePdfAcceptsEveryBrushAndRestoresThePageCanvas() {
    val pdf = PdfDocument()
    try {
      val page = pdf.startPage(PdfDocument.PageInfo.Builder(200, 200, 1).create())
      val strokes = Brush.entries.mapIndexed { index, brush ->
        val points = InkPoints.Builder().apply {
          add(10f, 15f + index * 22, 0, pressure = 0.15f)
          add(130f, 15f + index * 22, 5, pressure = 0.95f, tilt = 1.4f)
        }
        PenStroke(brush = brush, points = points.build())
      }
      val depth = page.canvas.saveCount
      NotebookInkRenderer().draw(page.canvas, strokes, Matrix().apply { setTranslate(20f, 20f) }, false)
      assertEquals(depth, page.canvas.saveCount)
      pdf.finishPage(page)
      assertEquals(1, pdf.pages.single().pageNumber)
    } finally {
      pdf.close()
    }
  }
}
