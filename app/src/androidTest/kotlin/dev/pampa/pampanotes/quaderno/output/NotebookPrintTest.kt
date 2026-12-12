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
import dev.pampa.pampanotes.quaderno.NotebookFiles
import dev.pampa.pampanotes.core.quaderno.storage.StaleRevision
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NotebookPrintTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  @get:Rule val files = TemporaryFolder(context.cacheDir)
  private val store by lazy { NotebookStore(files.newFolder()) }
  private val media by lazy { NotebookMedia(context, store) }
  private val printer by lazy { NotebookPrint(context, media) }

  @Test fun denseInkCanBePrintedOnTheSameSheetAsNativeText() = runBlocking {
    val strokes = List(52) { index ->
      val points = InkPoints.Builder(200).apply {
        repeat(200) { sample -> add(50f + sample, 190f + index * 6f, sample * 4) }
      }.build()
      PenStroke(points = points, width = 4f, color = Color.BLUE)
    }
    val page = NotePage(width = 595f, height = 842f, text = PageText("Titolo"), strokes = strokes)
    val file = files.newFile()
    val constrained = NotebookPrint(context, media) { PrintBudget(1_800_000L) }
    file.outputStream().use { constrained.writePdf(listOf(NotebookDocument(pages = listOf(page))), it) }
    read(file) { reader ->
      assertEquals(1, reader.pageCount)
      reader.openPage(0).use { printed ->
        val image = printed.bitmap()
        try {
          val pixel = image.getPixel(110, 190)
          assertTrue(Color.blue(pixel) > 160 && Color.red(pixel) < 70)
          assertTrue((64..120).any { row -> (64..200).any { column ->
            Color.red(image.getPixel(column, row)) < 100
          } })
          if (Build.VERSION.SDK_INT >= 35) assertTrue(printed.textContents.any { "Titolo" in it.text })
        } finally { image.recycle() }
      }
    }
  }

  @Test fun printPreviewUsesTheRealPdfWriterAndRejectsLaterRevisions() = runBlocking {
    val bridge = NotebookFiles(context, store, media)
    val note = store.save(NotebookDocument(pages = listOf(NotePage(text = PageText("Pagine da stampare")))))
    val output = files.newFile()
    bridge.printFile(note, output)
    read(output) { reader ->
      assertTrue(reader.pageCount >= 1)
      reader.openPage(0).use { page ->
        val image = page.bitmap()
        try {
          assertEquals(Color.WHITE, image.getPixel(2, 2))
          assertTrue((20..105).any { row -> (20..275).any { column ->
            Color.red(image.getPixel(column, row)) < 100
          } })
        } finally { image.recycle() }
      }
    }
    store.save(note.copy(info = note.info.copy(title = "Other version")))
    val failure = runCatching { bridge.printFile(note, output) }.exceptionOrNull()
    assertTrue(failure is StaleRevision)
  }

  @Test fun strisciaInA4PoiPagineMisteConTestoVeroEInchiostro() = runBlocking {
    val ink = PenStroke(width = 10f, points = InkPoints.Builder().apply {
      add(30f, 900f, 0)
      add(170f, 900f, 1)
    }.build())
    val strip = NotebookDocument(pages = listOf(NotePage(width = 595f, height = 1000f, strokes = listOf(ink))))
    val style = TextStyle(bold = true, italic = true, color = Color.RED, underline = true, fontSize = 36f)
    val text = PageText("Pampa", listOf(TextSpan(0, 5, style)))
    val pages = NotebookDocument(paginated = true, pages = listOf(
      NotePage(width = 600f, height = 400f, text = text), NotePage(width = 300f, height = 500f)))
    val file = files.newFile()
    file.outputStream().use { output ->
      printer.writePdf(listOf(strip, pages), output)
      assertTrue(output.channel.isOpen)
    }
    read(file) { pdf ->
      assertEquals(4, pdf.pageCount)
      val sizes = listOf(595 to 842, 595 to 842, 600 to 400, 300 to 500)
      for (i in sizes.indices) pdf.openPage(i).use { page ->
        assertEquals(sizes[i], page.width to page.height)
        val bitmap = page.bitmap()
        assertEquals(Color.WHITE, bitmap.getPixel(5, 5))
        if (i == 1) assertEquals(Color.BLACK, bitmap.getPixel(100, 58))
        if (i == 2) {
          assertTrue((64..120).any { y -> (64..200).any { x ->
            val pixel = bitmap.getPixel(x, y)
            Color.red(pixel) > 160 && Color.green(pixel) < 90
          } })
          if (Build.VERSION.SDK_INT >= 35) {
            assertTrue(page.textContents.joinToString("") { it.text }.contains("Pampa"))
          }
        }
        bitmap.recycle()
      }
    }
  }

  @Test fun ilPdfMostraSoloIlRitaglioAncheDopoLaChiusuraDellaPagina() = runBlocking {
    val file = files.newFile()
    val source = Bitmap.createBitmap(32, 16, Bitmap.Config.ARGB_8888)
    source.eraseColor(Color.BLUE)
    for (x in 0 until 16) for (y in 0 until 16) source.setPixel(x, y, Color.RED)
    file.outputStream().use { check(source.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    source.recycle()
    val note = media.imageNote(file, "", "root")
    val image = note.pages.single().images.single().copy(
      left = 0f, top = 0f, width = 300f, height = 300f, crop = Crop(right = .5f))
    val page = NotePage(width = 300f, height = 300f, images = listOf(image))
    val saved = store.save(note.copy(paginated = true, pages = listOf(page)), mapOf(image.asset.sha256 to file))
    val target = files.newFile()
    target.outputStream().use { printer.writePdf(listOf(saved), it) }
    read(target) { pdf ->
      pdf.openPage(0).use { rendered ->
        val bitmap = rendered.bitmap()
        for (x in 1..298) {
          val pixel = bitmap.getPixel(x, 150)
          assertTrue(Color.red(pixel) > 220 && Color.blue(pixel) < 30)
        }
        bitmap.recycle()
      }
    }
  }

  @Test fun seMancaIlSecondoFondaleNonScriveNemmenoLaPrimaNota() = runBlocking {
    val pdf = PdfBackground(Asset("f".repeat(64), 100, "application/pdf"), 0)
    val note = NotebookDocument(paginated = true, pages = listOf(NotePage(pdf = pdf)))
    val target = ByteArrayOutputStream()
    val failure = runCatching { printer.writePdf(listOf(NotebookDocument(), note), target) }.exceptionOrNull()
    assertTrue(failure is Exception)
    assertEquals(0, target.size())
  }

  @Test fun unErroreDelloStreamNonDiventaUnSuccessoDelProviderNativo() = runBlocking {
    val output = object : OutputStream() {
      override fun write(b: Int) { throw IOException() }
    }
    val failure = runCatching { printer.writePdf(listOf(NotebookDocument()), output) }.exceptionOrNull()
    assertTrue(failure is IOException)
  }

  private fun read(file: File, check: (PdfRenderer) -> Unit) {
    val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    PdfRenderer(descriptor).use(check)
  }

  private fun PdfRenderer.Page.bitmap() = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
    render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
  }
}
