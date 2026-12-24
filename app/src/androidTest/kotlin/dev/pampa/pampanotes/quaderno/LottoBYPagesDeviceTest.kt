package dev.pampa.pampanotes.quaderno

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.output.NotebookPrint
import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** Lotto BY · Pages which came from another note, in a PDF written and read by Android. */
class LottoBYPagesDeviceTest : LongNoteDeviceBench() {
  @Test fun by01ALongRollWithOtherPagesKeepsItsShapeInAPdf() = probe("BY01", generate = false) {
    val real = context.baseContext
    val store = NotebookStore(library)
    fun box(top: Float, side: Float) = PenStroke(brush = Brush.MONOLINE, color = Color.BLACK, width = 12f, points = InkPoints.Builder().apply {
      for ((i, corner) in listOf(0f to 0f, side to 0f, side to side, 0f to side, 0f to 0f).withIndex()) add(200f + corner.first, top + corner.second, i * 40)
    }.build())
    val lesson = store.save(NotebookDocument(info = NoteInfo(id = "a"), paginated = true, pages = listOf(NotePage(id = "p", strokes = listOf(box(200f, 400f))))))
    store.save(NotebookDocument(info = NoteInfo(id = "b"), pages = listOf(NotePage(id = "roll", height = 20_000f,
      strokes = listOf(box(200f, 400f), box(19_000f, 400f))))))
    val note = store.copyPages("a", lesson.revision, setOf("p"), "b")
    val print = NotebookPrint(real, NotebookMedia(real, store))
    val plan = print.dryRunPdf(listOf(note))
    val file = File(context.cacheDir, "lesson.pdf")
    file.outputStream().use { print.writePdf(listOf(note), it) }
    val shapes = mutableListOf<Pair<Int, Float>>()
    PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)).use { pdf ->
      assertEquals(plan.outputPages, pdf.pageCount)
      for (index in 0 until pdf.pageCount) pdf.openPage(index).use { page ->
        val image = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        page.render(image, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        val dark = (0 until image.width).flatMap { x -> (0 until image.height).filter { y -> Color.red(image.getPixel(x, y)) < 100 }.map { x to it } }
        if (dark.isNotEmpty()) {
          val width = dark.maxOf { it.first } - dark.minOf { it.first } + 1
          val height = dark.maxOf { it.second } - dark.minOf { it.second } + 1
          shapes += width to width / height.toFloat()
        }
        image.recycle()
      }
    }
    assertEquals("one at the beginning of the roll, one at its end, one on the page which arrived", 3, shapes.size)
    for ((width, ratio) in shapes) {
      assertTrue("$shapes", width > 100)
      assertEquals("a square is still a square: $shapes", 1f, ratio, .04f)
    }
    report("phase=verified pages=${plan.outputPages} shapes=${shapes.joinToString { "%.3f".format(it.second) }}")
  }
}
