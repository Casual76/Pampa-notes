package dev.pampa.pampanotes.quaderno

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.ink.PrintedHighlight
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.pdfTurns
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.PRINTED_ALPHA
import dev.pampa.pampanotes.quaderno.editor.ThumbnailSources
import dev.pampa.pampanotes.quaderno.editor.renderPageThumbnail
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdfReader
import dev.pampa.pampanotes.quaderno.output.NotebookPrint
import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** Lotto CD · A real PDF whose page is on its side, read by the real reader: turned, its words are under its ink, on the screen and on paper. */
class LottoCDTurnDeviceTest : LongNoteDeviceBench() {
  @Test fun cd01AScanOnItsSideIsPutRight() = probe("CD01", generate = false) {
    val real = context.baseContext
    val file = File(context.cacheDir, "di-lato.pdf")
    PdfDocument().run {
      val page = startPage(PdfDocument.PageInfo.Builder(842, 595, 1).create())
      val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 18f }
      // The sheet lies on its left side: its lines go from the bottom to the top.
      page.canvas.translate(0f, 595f)
      page.canvas.rotate(-90f)
      listOf("La luce nel vetro", "cambia la direzione dei raggi").forEachIndexed { i, line -> page.canvas.drawText(line, 60f, 100f + i * 30f, ink) }
      finishPage(page)
      file.outputStream().use(::writeTo)
      close()
    }
    val store = NotebookStore(library)
    val media = NotebookMedia(real, store)
    val raw = media.pdfNote(file, "Di lato", NoteInfo.ROOT)
    val note = store.save(raw, mapOf(raw.assets().single().sha256 to file))
    val session = NotebookSession(note, store::save)
    val reader = NotebookPdfReader(note.info.id, media)
    val sources = ThumbnailSources(note.info.id, media)
    try {
      assertTrue(session.turnPdfPages(setOf(note.pages.single().id)))
      val turned = session.state.value.document
      val page = turned.pages.single()
      assertEquals(1, page.pdfTurns)
      assertTrue(page.height > page.width)
      val words = checkNotNull(reader.words(turned, page.id))
      val from = words.text.indexOf("direzione").also { assertTrue(words.text, it >= 0) }
      val range = from until from + "direzione".length
      val line = words.linesOn(page, range).single()
      assertFalse(line.vertical)
      assertTrue("$line", line.width > line.height * 2)
      val marked = PrintedHighlight.mark(page, listOf(line), 0xffda27 or PRINTED_ALPHA)
      session.edit(marked)
      assertTrue(session.flush())

      /** How much of the word is dark inside of its rectangle, and how much around it. */
      fun check(what: String, image: Bitmap) {
        val scale = image.width / page.width
        fun dark(left: Float, top: Float, right: Float, bottom: Float): Int {
          var n = 0
          for (x in (left * scale).toInt() until (right * scale).toInt()) for (y in (top * scale).toInt() until (bottom * scale).toInt()) {
            // Black under the marker is 96, and the edges of thin letters are lighter than that.
            if (Color.red(image.getPixel(x, y)) < 150) n++
          }
          return n
        }
        val inside = dark(line.left, line.top, line.right, line.bottom)
        assertTrue("$what: $inside dark points in $line of ${page.width}×${page.height}, all ${dark(0f, 0f, page.width, page.height)}", inside > 100)
        assertEquals("$what, above", 0, dark(line.left, line.top - 12f, line.right, line.top - 2f))
        assertEquals("$what, below", 0, dark(line.left, line.bottom + 2f, line.right, line.bottom + 12f))
        // The colour is on the word: yellow has no blue.
        val x = ((line.left + 2f) * scale).toInt()
        val y = ((line.top + 2f) * scale).toInt()
        assertTrue(what, Color.blue(image.getPixel(x, y)) < Color.red(image.getPixel(x, y)) - 30)
      }
      val seen = renderPageThumbnail(real, marked, emptySet(), sources, page.width.toInt() * 2)
      check("thumbnail", seen)
      seen.recycle()

      val print = File(context.cacheDir, "stampa.pdf")
      print.outputStream().use { NotebookPrint(real, media).writePdf(listOf(store.load(note.info.id)), it) }
      ParcelFileDescriptor.open(print, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
        PdfRenderer(descriptor).use { pdf ->
          assertEquals(1, pdf.pageCount)
          pdf.openPage(0).use { sheet ->
            assertTrue(sheet.height > sheet.width)
            val image = Bitmap.createBitmap(page.width.toInt() * 2, page.height.toInt() * 2, Bitmap.Config.ARGB_8888)
            image.eraseColor(Color.WHITE)
            sheet.render(image, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            check("print", image)
            image.recycle()
          }
        }
      }
      report("phase=verified letters=${words.text.length} width=${line.width.toInt()} height=${line.height.toInt()}")
    } finally {
      sources.close()
      reader.dispose()
    }
  }
}
