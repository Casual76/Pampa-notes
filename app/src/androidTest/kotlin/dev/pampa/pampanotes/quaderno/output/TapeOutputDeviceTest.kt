package dev.pampa.pampanotes.quaderno.output

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// PdfDocument needs the platform's native writer. Keep this round trip on Android.
class TapeOutputDeviceTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext.also {
    assumeTrue(it.packageName == "dev.pampa.pampanotes.quaderno")
  }
  @get:Rule val folder = TemporaryFolder(context.cacheDir)

  private fun page(label: String, tapeColor: Int?, dense: Boolean = false, denseTape: Boolean = false): NotePage {
    val ink = buildList {
      if (tapeColor != null) {
        val short = dense || denseTape
        val width = if (short) 80f else 72f
        add(PenStroke(brush = Brush.TAPE, color = tapeColor, width = width, points = InkPoints.Builder().apply {
          // Il campione vettoriale supera quattro larghezze e resta interamente sulla pagina.
          if (short) {
            add(72f, 88f, 0)
            add(312f, 88f, 10)
          } else {
            repeat(121) { add(48f + 2.5f * it, 88f, it) }
          }
        }.build()))
      }
      add(PenStroke(brush = Brush.MONOLINE, color = Color.RED, width = 20f, points = InkPoints.Builder().apply {
        add(260f, 16f, 0)
        add(260f, 190f, 10)
      }.build()))
      // Exceed the vector budget on just this page while keeping the control area clear.
      if (dense || denseTape) repeat(160) { line ->
        val points = InkPoints.Builder(200).apply {
          repeat(200) { add(50f + it, 210f + line, it * 4) }
        }.build()
        add(PenStroke(brush = if (denseTape) Brush.TAPE else Brush.MONOLINE,
          color = Color.BLUE, width = 2f, points = points))
      }
    }
    val style = TextStyle(bold = true, fontSize = 34f)
    return NotePage(width = 400f, height = 400f, strokes = ink,
      text = PageText(label, listOf(TextSpan(0, label.length, style))))
  }

  @Test fun pdfKeepsTextSelectableUnderTapeOnVectorAndDensePages() = verify(false)

  @Test fun denseTapeRendersAgainstATransparentForeground() = verify(true)

  private fun verify(denseTape: Boolean) = runBlocking {
    val pages = listOf(page("MMMM", 0x0000ff00),
      page("BBBB", Color.MAGENTA, dense = !denseTape, denseTape = denseTape), page("MMMM", null))
    val pool = PrintBudget(4_000_000L)
    val layers = pages.flatMap { page ->
      pool.include(page, text = true)
      val text = PrintText(context, page)
      pool.plan(page, printSlices(page, true, text.lines), text)
    }
    pool.allocate(layers)
    assertEquals(denseTape, layers[1].foreground!!.rasterInk)
    assertEquals(!denseTape, layers[1].rasterInk)
    val note = NotebookDocument(paginated = true, pages = pages)
    val media = NotebookMedia(context, NotebookStore(folder.newFolder()))
    val printer = NotebookPrint(context, media) { PrintBudget(4_000_000L) }
    val file = folder.newFile("tape.pdf")
    file.outputStream().use { printer.writePdf(listOf(note), it) }
    val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    PdfRenderer(descriptor).use { reader ->
      assertEquals(3, reader.pageCount)
      for (i in pages.indices) reader.openPage(i).use { printed ->
        val bitmap = Bitmap.createBitmap(printed.width, printed.height, Bitmap.Config.ARGB_8888)
        try {
          printed.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
          assertEquals(Color.WHITE, bitmap.getPixel(8, 8))
          assertEquals(Color.RED, bitmap.getPixel(260, 164))
          if (i == 1) assertEquals(Color.BLUE, bitmap.getPixel(100, 280))
          if (i == 2) {
            assertEquals(Color.WHITE, bitmap.getPixel(40, 60))
            assertEquals(Color.RED, bitmap.getPixel(260, 88))
            assertTrue((64..116).any { y -> (64..200).any { x -> bitmap.getPixel(x, y) == Color.BLACK } })
          } else {
            val color = if (i == 0) Color.GREEN else Color.MAGENTA
            fun assertCovered(xs: IntRange, ys: IntRange) {
              for (y in ys) for (x in xs) {
                val pixel = bitmap.getPixel(x, y)
                if (pixel != color) assertEquals("Page ${i + 1}, tape at ($x, $y)", color, pixel)
              }
            }
            assertCovered(38..346, 54..122)
            // Anche i quattro angoli a sei unità dal bordo del nuovo campione vettoriale.
            if (i == 0) assertCovered(18..378, 58..118)
          }
          if (Build.VERSION.SDK_INT >= 35) {
            val extracted = printed.textContents.joinToString("") { it.text }
            assertTrue("Missing selectable text on page ${i + 1}", pages[i].text.value in extracted)
          }
        } finally { bitmap.recycle() }
      }
    }
  }
}
