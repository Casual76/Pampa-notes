package dev.pampa.pampanotes.quaderno.output

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Looper
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntSize
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdf
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class NotebookGraphicTest {
  @get:Rule val files = TemporaryFolder()
  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val store by lazy { NotebookStore(files.newFolder()) }
  private val media by lazy { NotebookMedia(context, store) }
  private val printer by lazy { NotebookPrint(context, media) }

  @Test fun zonaInChiaroSenzaCorpoTestualeConCoordinateDelFoglio() = runBlocking {
    val ink = PenStroke(width = 12f, points = InkPoints.Builder().apply {
      add(160f, 150f, 0)
      add(240f, 150f, 1)
    }.build())
    val page = NotePage(width = 400f, height = 800f, strokes = listOf(ink), text = PageText("Riservato"))
    val withText = graphic(page, 50f, 200f)
    val without = graphic(page.copy(text = PageText()), 50f, 200f)
    assertTrue(withText.sameAs(without))
    assertEquals(withText.width, 2 * withText.height)
    assertEquals(Color.WHITE, withText.getPixel(0, 0))
    assertEquals(Color.BLACK, withText.getPixel(withText.width / 2, withText.height / 2))
    withText.recycle()
    without.recycle()
    val grid = graphic(page.copy(paper = Paper.GRID), 300f, 200f)
    assertTrue((0 until grid.width).any { grid.getPixel(it, 5) != Color.WHITE })
    grid.recycle()
  }

  @Test fun ilFiltroNonPuoLeggereNemmenoIlBordoEsternoDelRitaglio() = runBlocking {
    val file = files.newFile()
    val source = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
    source.eraseColor(Color.BLUE)
    for (x in 2..5) for (y in 2..5) source.setPixel(x, y, Color.RED)
    file.outputStream().use { check(source.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    source.recycle()
    val original = media.imageNote(file, "", "root")
    val picture = original.pages.single().images.single().copy(
      left = 20f, top = 60f, width = 160f, height = 80f, rotation = 90f, crop = Crop(.15f, .15f, .85f, .85f))
    val page = NotePage(width = 200f, height = 200f, images = listOf(picture))
    val note = store.save(original.copy(pages = listOf(page)), mapOf(picture.asset.sha256 to file))
    val bitmap = png(printer, note, 0, 0f, page.height)
    assertEquals(Color.RED, bitmap.getPixel(bitmap.width / 2, bitmap.height / 6))
    assertEquals(Color.WHITE, bitmap.getPixel(bitmap.width / 6, bitmap.height / 2))
    for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
      val pixel = bitmap.getPixel(x, y)
      assertEquals(Color.green(pixel), Color.blue(pixel))
    }
    bitmap.recycle()
    val tiny = picture.copy(crop = Crop(left = .99f))
    val target = ByteArrayOutputStream()
    val failure = runCatching {
      printer.writeGraphic(note.copy(pages = listOf(page.copy(images = listOf(tiny)))), 0, 0f, 200f, target)
    }.exceptionOrNull()
    assertTrue(failure is IllegalArgumentException)
    assertEquals(0, target.size())
  }

  @Test fun ritagliaPrimaDiRidurreUnaFotoPiuGrandeDellAnteprima() = runBlocking {
    val file = files.newFile()
    val source = Bitmap.createBitmap(4096, 8, Bitmap.Config.ARGB_8888)
    source.eraseColor(Color.BLUE)
    for (x in 2047..2048) for (y in 0..7) source.setPixel(x, y, Color.RED)
    file.outputStream().use { check(source.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    source.recycle()
    val original = media.imageNote(file, "", "root")
    val picture = original.pages.single().images.single().copy(
      left = 0f, top = 0f, width = 64f, height = 256f,
      crop = Crop(left = 2047f / 4096f, right = 2049f / 4096f))
    val page = NotePage(width = 64f, height = 256f, images = listOf(picture))
    val note = store.save(original.copy(pages = listOf(page)), mapOf(picture.asset.sha256 to file))
    val bitmap = png(printer, note, 0, 0f, page.height)
    for (x in 0 until bitmap.width) assertEquals(Color.RED, bitmap.getPixel(x, bitmap.height / 2))
    bitmap.recycle()
  }

  @Test fun fondaleRecuperatoSoloDallaPaginaRichiestaAttraversoMedia() = runBlocking {
    val file = files.newFile().apply { writeText("%PDF-1.7\ncontenuto privato\n%%EOF") }
    val rendered = mutableListOf<Int>()
    val reader = NotebookMedia(context, store) { _, _ ->
      object : NotebookPdf {
        override val locked = false
        override val count = 2
        private var page: Bitmap? = null
        override suspend fun size(index: Int) = IntSize(400, 800)
        override suspend fun render(index: Int, target: IntSize) =
          Bitmap.createBitmap(target.width, target.height, Bitmap.Config.ARGB_8888).apply {
            rendered += index
            eraseColor(Color.GREEN)
            page = this
          }.asImageBitmap()
        override fun close() { page?.recycle() }
      }
    }
    val note = reader.pdfNote(file, "", "root")
    store.save(note, mapOf(note.assets().single().sha256 to file))
    val bitmap = png(NotebookPrint(context, reader), note, 1, 200f, 200f)
    assertEquals(listOf(1), rendered)
    assertEquals(Color.GREEN, bitmap.getPixel(5, 5))
    bitmap.recycle()
  }

  @Test fun nientePngSeMancanoRisorseOLaZonaNonEsiste() = runBlocking {
    val missing = PageImage(asset = Asset("a".repeat(64), 100, "image/png"),
      left = 40f, top = 50f, width = 50f, height = 50f)
    val note = NotebookDocument(pages = listOf(NotePage(images = listOf(missing))))
    val output = ByteArrayOutputStream()
    for ((top, height) in listOf(0f to 200f, -1f to 40f, 1500f to 30f, Float.NaN to 100f, 20f to 0f)) {
      val failure = runCatching { printer.writeGraphic(note, 0, top, height, output) }.exceptionOrNull()
      assertTrue(failure is Exception)
      assertEquals(0, output.size())
    }
  }

  @Test fun fallimentoDiScritturaPropagatoAlChiamante() = runBlocking {
    val output = object : OutputStream() {
      override fun write(b: Int) { throw IOException() }
    }
    val error = runCatching { printer.writeGraphic(NotebookDocument(), 0, 0f, 100f, output) }.exceptionOrNull()
    assertTrue(error is IOException)
  }

  private suspend fun graphic(page: NotePage, top: Float, height: Float) =
    png(printer, NotebookDocument(pages = listOf(page)), 0, top, height)

  private suspend fun png(service: NotebookPrint, note: NotebookDocument, index: Int, top: Float, height: Float): Bitmap {
    val output = object : ByteArrayOutputStream() {
      var closed = false
      var writer: Thread? = null
      override fun write(buffer: ByteArray, off: Int, len: Int) {
        writer = Thread.currentThread()
        super.write(buffer, off, len)
      }
      override fun close() { closed = true }
    }
    service.writeGraphic(note, index, top, height, output)
    assertFalse(output.closed)
    assertNotNull(output.writer)
    assertNotSame(Looper.getMainLooper().thread, output.writer)
    return checkNotNull(BitmapFactory.decodeByteArray(output.toByteArray(), 0, output.size()))
  }

  @Test fun wordCanRenderALocalRegionOfAnEntireLongLecture() = runBlocking {
    val page = syntheticLongSheet()
    val result = png(printer, NotebookDocument(pages = listOf(page)), 0, 0f, 400f)
    try {
      assertTrue(result.width > result.height)
      val row = (result.height * 80f / 400f).toInt()
      val column = (result.width * 35f / 1600f).toInt()
      assertTrue((row..row + 4).any { y -> (column..column + 4).any { x ->
        Color.red(result.getPixel(x, y)) < 100
      } })
    } finally { result.recycle() }
  }

  @Test fun missingInvisiblePhotoDoesNotBlockWordOrPdf() = runBlocking {
    val hidden = PageImage(asset = Asset("a".repeat(64), 100, "image/png"),
      left = -100f, top = 50f, width = 30f, height = 30f, rotation = 45f)
    val stroke = PenStroke(width = 14f, points = InkPoints.Builder().apply { add(100f, 100f, 0) }.build())
    val page = NotePage(width = 200f, height = 200f, images = listOf(hidden), strokes = listOf(stroke))
    val image = graphic(page, 0f, 200f)
    try { assertEquals(Color.BLACK, image.getPixel(200, 200)) } finally { image.recycle() }
    val budget = PrintBudget()
    budget.include(page, true)
    val plan = budget.plan(page, printSlices(page, true))
    budget.allocate(plan)
    assertFalse(plan.single().background)
  }

  @Test fun aWordSessionBuildsOnlyOneInkIndexForAllStripsOfTheSamePage() = runBlocking {
    val page = syntheticLongSheet()
    val note = NotebookDocument(pages = listOf(page))
    var indexed = 0
    media.pdfPages().use { pages ->
      val graphics = printer.WordGraphics(note, pages) { indexed++ }
      for (top in listOf(0f, 14_000f, 30_000f)) {
        val output = ByteArrayOutputStream()
        graphics.render(0, top, 300f, output)
        assertTrue(output.size() > 0)
      }
    }
    assertEquals(page.strokes.size, indexed)
  }
}
