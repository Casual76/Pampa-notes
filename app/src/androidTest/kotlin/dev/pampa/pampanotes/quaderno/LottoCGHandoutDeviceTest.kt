package dev.pampa.pampanotes.quaderno

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdfReader
import dev.pampa.pampanotes.quaderno.output.NotebookPrint
import java.io.File
import java.util.Random
import org.junit.Assert.*
import org.junit.Test

/** Lotto CG · A handout with something written on every page, more than fits in memory at once, goes out whole, and other apps can read it. */
class LottoCGHandoutDeviceTest : LongNoteDeviceBench() {
  @Test fun cg01AWholeHandoutGoesOutWithWhatIsWrittenOnIt() = probe("CG01", generate = false) {
    val real = context.baseContext
    val file = File(context.cacheDir, "corso.pdf")
    val noise = Random(7)
    PdfDocument().run {
      // A scan: a picture on every page, and a column of blocks which says its number.
      val scan = Bitmap.createBitmap(300, 420, Bitmap.Config.ARGB_8888)
      for (n in 0 until PAGES) {
        for (y in 0 until 420) for (x in 0 until 300) scan.setPixel(x, y, (190 + noise.nextInt(50)).let { Color.rgb(it, it, it) })
        val page = startPage(PdfDocument.PageInfo.Builder(595, 842, n + 1).create())
        page.canvas.drawBitmap(scan, null, android.graphics.Rect(0, 0, 595, 842), null)
        for (bit in 0..6) page.canvas.drawRect(40f, 60f + bit * 40f, 70f, 90f + bit * 40f, Paint().apply { color = if (n shr bit and 1 == 1) Color.BLACK else Color.WHITE })
        finishPage(page)
      }
      file.outputStream().use(::writeTo)
      close()
    }
    val store = NotebookStore(library)
    val media = NotebookMedia(real, store)
    val raw = media.pdfNote(file, "Corso", NoteInfo.ROOT)
    fun line() = PenStroke(brush = Brush.MONOLINE, color = Color.RED, width = 24f, points = InkPoints.Builder().apply { add(300f, 700f, 0); add(800f, 700f, 40) }.build())
    val words = NotePage(text = PageText("Appunti della lezione"))
    val pages = raw.pages.map { it.copy(strokes = listOf(line())) }
    val note = store.save(raw.copy(pages = pages.take(10) + words + pages.drop(10)), mapOf(raw.assets().single().sha256 to file))
    val out = File(context.cacheDir, "uscito.pdf")
    val began = SystemClock.elapsedRealtime()
    out.outputStream().use { NotebookPrint(real, media).writePdf(listOf(note), it) }
    val took = SystemClock.elapsedRealtime() - began
    assertTrue(real.cacheDir.listFiles().orEmpty().none { it.name.startsWith("qn-print-part-") })
    ParcelFileDescriptor.open(out, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
      PdfRenderer(descriptor).use { pdf ->
        assertEquals(PAGES + 1, pdf.pageCount)
        val image = Bitmap.createBitmap(595, 842, Bitmap.Config.ARGB_8888)
        for (n in 0..PAGES) pdf.openPage(n).use { page ->
          image.eraseColor(Color.WHITE)
          page.render(image, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
          if (n == 10) return@use
          val at = if (n < 10) n else n - 1
          val number = (0..6).sumOf { bit -> if (Color.red(image.getPixel(55, 75 + bit * 40)) < 110) 1 shl bit else 0 }
          assertEquals("page $n", at, number)
          val ink = image.getPixel((550 * 595 / pages[at].width).toInt(), (700 * 595 / pages[at].width).toInt())
          assertTrue("ink on page $n", Color.red(ink) > 180 && Color.blue(ink) < 90)
        }
        image.recycle()
      }
    }
    // Between two scans the page which was typed is still made of words.
    val again = media.pdfNote(out, "Uscito", NoteInfo.ROOT)
    val back = store.save(again, mapOf(again.assets().single().sha256 to out))
    val reader = NotebookPdfReader(back.info.id, media)
    try {
      val text = checkNotNull(reader.words(back, back.pages[10].id)).text
      assertTrue(text, text.replace(Regex("\\s+"), " ").contains("Appunti della lezione"))
    } finally { reader.dispose() }
    // As pictures without their transparency, and packed as photos: not three bytes for every point.
    assertTrue("${out.length()}", out.length() < (PAGES + 1) * 900_000L)
    report("phase=verified pages=${PAGES + 1} ms=$took in=${file.length()} out=${out.length()}")
  }

  private companion object { const val PAGES = 40 }
}
