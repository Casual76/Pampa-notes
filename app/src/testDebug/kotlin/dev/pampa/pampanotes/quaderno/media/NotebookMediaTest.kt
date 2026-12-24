package dev.pampa.pampanotes.quaderno.media

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Looper
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntSize
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.memory.FluidMemoryBudget
import dev.antigravity.fluidengine.foundation.memory.FluidMemoryCategory
import dev.antigravity.fluidengine.foundation.memory.FluidMemoryLimits
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageRead
import dev.antigravity.fluidengine.viewer.FluidViewerException
import dev.antigravity.fluidengine.viewer.FluidViewerFailure
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.Crop
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PdfBackground
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.output.RasterPdf
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.CRC32
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
class NotebookMediaTest {
  @get:Rule val files = TemporaryFolder()
  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val store by lazy { NotebookStore(files.newFolder()) }
  private val media by lazy { NotebookMedia(context, store) }

  @Test fun importaIlFileEsattoSenzaSalvareELeggeIlPnConUnLimite() = runBlocking {
    val source = image(600, 300)
    val note = media.imageNote(source, "Appunti", "lezioni")
    note.validate()
    assertEquals("Appunti", note.info.title)
    assertEquals("lezioni", note.info.folderId)
    assertEquals(0L, note.revision)
    assertFalse(note.paginated)
    assertTrue(store.list().isEmpty())
    val picture = note.pages.single().images.single()
    val asset = note.assets().single()
    assertEquals(Asset(NotebookArchive.sha256(source), source.length(), "image/png"), asset)
    assertEquals(asset, picture.asset)
    assertEquals(2f, picture.width / picture.height, 0.001f)
    store.save(note, mapOf(asset.sha256 to source))
    assertTrue(source.delete())
    val bitmap = media.bitmap(note.info.id, asset, 73)
    assertFalse(bitmap.isRecycled)
    assertEquals(73, bitmap.width)
    assertTrue(bitmap.height in 36..37)
    assertEquals(Color.RED, bitmap.getPixel(0, 0))
    assertEquals(Color.BLUE, bitmap.getPixel(72, 0))
    bitmap.recycle()
  }

  @Test fun printCropsOriginalBeforeSamplingEvenWhenTheOriginalIsWide() = runBlocking {
    val source = image(4608, 24)
    val note = media.imageNote(source, "Immagine", "root")
    val picture = note.pages.single().images.single().copy(crop = Crop(left = .5f))
    store.save(note, mapOf(picture.asset.sha256 to source))
    val result = media.croppedBitmap(note.info.id, picture)
    assertEquals(2048, result.width)
    assertEquals(Color.BLUE, result.getPixel(0, 0))
    assertEquals(Color.BLUE, result.getPixel(2047, 0))
    result.recycle()
  }

  @Test fun mantieneProporzioniCentroEBordiAncheSuUnaStriscia() = runBlocking {
    val file = image(40, 80)
    val page = NotePage(width = 500f, height = 80_000f)
    val first = media.placeImage(file, page, SheetPoint(250.0, 42_000.0))
    assertEquals(0.5f, first.width / first.height, 0.001f)
    assertEquals(250f, first.left + first.width / 2, 0.01f)
    assertEquals(42_000f, first.top + first.height / 2, 0.01f)
    val second = media.placeImage(file, page, SheetPoint(-12.0, 90_000.0))
    assertNotEquals(first.id, second.id)
    assertEquals(first.asset, second.asset)
    assertEquals(0f, second.left, 0f)
    assertEquals(page.height, second.top + second.height, 0.01f)
    NotebookDocument(pages = listOf(page.copy(images = listOf(first, second)))).validate()
  }

  @Test fun condivideSoloIPixelInterniDiCiascunRitaglioSenzaMetadati() = runBlocking(Dispatchers.IO) {
    val file = image(8, 4)
    val note = media.imageNote(file, "Ritagli", "root")
    val page = note.pages.single()
    val base = page.images.single()
    val first = base.copy(crop = Crop(0.01f, 0.25f, 0.5f, 0.99f), rotation = 30f)
    val second = base.copy(id = "altro", crop = Crop(left = 0.5f))
    store.save(note.copy(pages = listOf(page.copy(images = listOf(first, second)))), mapOf(base.asset.sha256 to file))
    val target = File(files.root, "uscita.pn")
    store.export(listOf(note.info.id), target, images = media)
    val copy = NotebookStore(files.newFolder())
    val shared = copy.importCurrent(target).single()
    val pictures = shared.pages.single().images
    assertEquals(2, shared.assets().size)
    assertEquals(30f, pictures.first().rotation, 0f)
    assertEquals(first.crop, store.load(note.info.id).pages.single().images.first().crop)
    for ((index, picture) in pictures.withIndex()) {
      assertEquals(Crop(), picture.crop)
      assertNotEquals(base.asset, picture.asset)
      assertEquals("image/png", picture.asset.mime)
      val out = ByteArrayOutputStream()
      copy.copyAsset(shared.info.id, picture.asset, out)
      val bytes = out.toByteArray()
      assertFalse(bytes.toString(Charsets.ISO_8859_1).contains(PRIVATE_TEXT))
      val png = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
      assertEquals(if (index == 0) 3 else 4, png.width)
      assertEquals(if (index == 0) 2 else 4, png.height)
      val color = if (index == 0) Color.RED else Color.BLUE
      for (y in 0 until png.height) for (x in 0 until png.width) assertEquals(color, png.getPixel(x, y))
      png.recycle()
    }
  }

  @Test fun applicaExifPrimaDelRitaglioESenzaRuotareDiNuovoIlPng() = runBlocking(Dispatchers.IO) {
    val file = image(64, 32, jpeg = true)
    val note = media.imageNote(file, "Foto", "root")
    val image = note.pages.single().images.single()
    assertEquals("image/jpeg", image.asset.mime)
    assertEquals(0.5f, image.width / image.height, 0.001f)
    store.save(note, mapOf(image.asset.sha256 to file))
    val bitmap = media.bitmap(note.info.id, image.asset, 128)
    assertEquals(32, bitmap.width)
    assertEquals(64, bitmap.height)
    assertTrue(Color.blue(bitmap.getPixel(16, 48)) > 240)
    bitmap.recycle()
    val out = ByteArrayOutputStream()
    media.writePng(image.copy(crop = Crop(bottom = 0.5f)), file, out)
    val png = checkNotNull(BitmapFactory.decodeByteArray(out.toByteArray(), 0, out.size()))
    assertEquals(32, png.width)
    assertEquals(32, png.height)
    assertTrue(Color.red(png.getPixel(16, 16)) > 240)
    assertFalse(out.toString("ISO-8859-1").contains("Exif"))
    png.recycle()
  }

  @Test fun unRitaglioSenzaPixelInteriNonDiventaMaiLaFotoCompleta() = runBlocking(Dispatchers.IO) {
    val file = image(8, 4)
    val base = media.imageNote(file, "", "root").pages.single().images.single()
    for (crop in listOf(Crop(left = 0.99f), Crop(top = Float.NaN), Crop(right = 1.1f), Crop(bottom = 0f))) {
      val out = ByteArrayOutputStream()
      assertThrows(IllegalArgumentException::class.java) { media.writePng(base.copy(crop = crop), file, out) }
      assertEquals(0, out.size())
    }
    val out = ByteArrayOutputStream()
    val other = base.copy(asset = base.asset.copy(mime = "image/jpeg"))
    assertThrows(IllegalArgumentException::class.java) { media.writePng(other, file, out) }
    assertEquals(0, out.size())
  }

  @Test fun ancheSenzaRitaglioRiscriveIlPngEScartaIDatiInvisibili() = runBlocking(Dispatchers.IO) {
    val file = image(4, 2, transparent = true)
    assertTrue(file.readText(Charsets.ISO_8859_1).contains(PRIVATE_TEXT))
    val picture = media.imageNote(file, "", "root").pages.single().images.single()
    val output = ByteArrayOutputStream()
    media.writePng(picture, file, output)
    assertFalse(output.toString("ISO-8859-1").contains(PRIVATE_TEXT))
    val options = BitmapFactory.Options().apply { inPremultiplied = false }
    val png = checkNotNull(BitmapFactory.decodeByteArray(output.toByteArray(), 0, output.size(), options))
    assertEquals(Color.TRANSPARENT, png.getPixel(0, 0))
    assertEquals(Color.RED, png.getPixel(1, 0))
    assertEquals(Color.BLUE, png.getPixel(2, 0))
    png.recycle()
  }

  @Test fun respingeFormatoErratoDimensioniNonValideELettureNonVerificate() = runBlocking {
    val file = image(16, 16)
    val note = media.imageNote(file, "", "root")
    val asset = note.assets().single()
    store.save(note, mapOf(asset.sha256 to file))
    val id = note.info.id
    val before = context.cacheDir.walk().filter { it.isFile }.toSet()
    invalid { media.imageNote(files.newFile("vuota.png"), "", "root") }
    invalid { media.pdfNote(file, "", "root") }
    invalid { media.bitmap(id, asset.copy(bytes = asset.bytes + 1), 32) }
    invalid { media.bitmap(id, asset.copy(bytes = Long.MAX_VALUE), 32) }
    invalid { media.bitmap(id, asset.copy(mime = "image/jpeg"), 32) }
    invalid { media.bitmap(id, asset, 0) }
    invalid { media.bitmap(id, asset, 1, 0) }
    assertEquals(before, context.cacheDir.walk().filter { it.isFile }.toSet())
  }

  @Test fun limitaLaResaPrimaDellAllocazioneENonSottocampionaUnRitaglio() {
    val header = NotebookImages.Header("image/png", 8_000, 6_000)
    assertEquals(IntSize(512, 384), header.target("image/png", 512))
    assertThrows(IllegalArgumentException::class.java) { header.target("image/png", null) }
    assertThrows(IllegalArgumentException::class.java) { header.copy(width = 20_000).target(null, 64) }
    assertThrows(IllegalArgumentException::class.java) { header.copy(width = Int.MAX_VALUE).target(null, 64) }
    assertThrows(IllegalArgumentException::class.java) { header.copy(height = 0).target(null, 64) }
  }

  @Test fun preparaLePaginePdfERendeSoloQuellaRichiestaConUnaCopiaIndipendente() = runBlocking {
    val file = pdf()
    val opened = mutableListOf<SyntheticPdf>()
    val reader = NotebookMedia(context, store) { _, source ->
      assertNotSame(Looper.getMainLooper().thread, Thread.currentThread())
      assertArrayEquals(file.readBytes(), source.readBytes())
      SyntheticPdf().also { opened += it }
    }
    val note = reader.pdfNote(file, "Capitolo", "libri")
    val asset = note.assets().single()
    assertEquals(Asset(NotebookArchive.sha256(file), file.length(), "application/pdf"), asset)
    assertTrue(store.list().isEmpty())
    assertTrue(note.paginated)
    assertEquals("Capitolo", note.info.title)
    assertEquals("libri", note.info.folderId)
    assertEquals(listOf(600f, 800f), note.pages.map { it.width })
    assertEquals(listOf(800f, 400f), note.pages.map { it.height })
    assertEquals(List(2) { PdfBackground(asset, it) }, note.pages.map { it.pdf })
    assertTrue(opened.single().closed)
    assertNull(opened.single().rendered)
    store.save(note, mapOf(asset.sha256 to file))
    val result = reader.bitmap(note.info.id, asset, 120, 1)
    assertEquals(120, result.width)
    assertEquals(60, result.height)
    assertTrue(opened.last().closed)
    assertTrue(opened.last().rendered!!.isRecycled)
    assertEquals(Color.BLUE, result.getPixel(1, 1))
    result.recycle()
    invalid { reader.bitmap(note.info.id, asset, 120, 2) }
    invalid { reader.bitmap(note.info.id, asset, 120) }
    assertTrue(opened.all { it.closed })
  }

  @Test fun chiudeAnchePdfBloccatiFuoriLimiteOInterrotti() = runBlocking {
    val file = pdf()
    for (pdf in listOf(SyntheticPdf(locked = true), SyntheticPdf(count = 0), SyntheticPdf(count = 10_001))) {
      val reader = NotebookMedia(context, store) { _, _ -> pdf }
      invalid { reader.pdfNote(file, "", "root") }
      assertTrue(pdf.closed)
    }
    val pdf = SyntheticPdf(interrupted = true)
    val reader = NotebookMedia(context, store) { _, _ -> pdf }
    val failure = runCatching { reader.pdfNote(file, "", "root") }.exceptionOrNull()
    assertTrue(failure is CancellationException)
    assertTrue(pdf.closed)
    assertTrue(store.list().isEmpty())
  }

  @Test fun pdfPagesReusesOneVerifiedCopyAcrossPagesAndAllowsImageReads() = runBlocking {
    val source = pdf()
    val note = savePdfs(source)
    val asset = note.assets().single()
    val photo = image(16, 8)
    val picture = media.imageNote(photo, "", "root")
    val image = picture.assets().single()
    store.save(picture, mapOf(image.sha256 to photo))
    val reads = mutableListOf<Long>()
    val opened = mutableListOf<File>()
    val pdf = SyntheticPdf()
    val reader = NotebookMedia(context, store) { _, file ->
      assertEquals(listOf(asset.bytes), reads)
      assertEquals(context.cacheDir, file.parentFile)
      assertArrayEquals(source.readBytes(), file.readBytes())
      opened += file
      pdf
    }
    val pages = reader.pdfPages()
    val second = pages.use {
      val first = it.render(note.info.id, asset, 0, 80, reads::add)
      assertEquals(60, first.width)
      assertEquals(Color.RED, first.getPixel(0, 0))
      first.recycle()
      assertFalse(pdf.rendered!!.isRecycled)
      assertFalse(pdf.closed)
      withTimeout(5_000) { reader.bitmap(picture.info.id, image, 8).recycle() }
      // The next page must still come from the already verified snapshot.
      store.save(note.copy(pages = listOf(NotePage())))
      invalid { store.verifyAsset(note.info.id, asset) }
      it.render(note.info.id, asset.copy(), 1, Int.MAX_VALUE, reads::add)
    }
    assertTrue(pdf.closed)
    assertTrue(pdf.rendered!!.isRecycled)
    assertFalse(opened.single().exists())
    assertEquals(2048, second.width)
    assertEquals(Color.BLUE, second.getPixel(0, 0))
    second.recycle()
    pages.close()
    val failure = runCatching { pages.render(note.info.id, asset, 0, 32, reads::add) }.exceptionOrNull()
    assertTrue(failure is IllegalStateException)
    assertEquals(listOf(asset.bytes), reads)
  }

  @Test fun pdfPagesChangesSourceForEachAssetAndNoteEvenWithAnIdenticalDigest() = runBlocking {
    val common = pdf()
    val first = savePdfs(common, pdf().apply { appendText("second") })
    val second = savePdfs(common)
    val (shared, other) = first.assets()
    val absent = store.save(NotebookDocument(pages = second.pages, missingMedia = setOf(shared.sha256)))
    val before = context.cacheDir.walk().filter { it.isFile }.toSet()
    val opened = mutableListOf<Pair<File, SyntheticPdf>>()
    val reads = mutableListOf<Long>()
    fun checkReleased() {
      for ((file, pdf) in opened) {
        assertTrue(pdf.closed)
        assertFalse(file.exists())
      }
    }
    val reader = NotebookMedia(context, store) { _, file -> SyntheticPdf().also { opened += file to it } }
    reader.pdfPages().use { pages ->
      val charge: (Long) -> Unit = { checkReleased(); reads += it }
      pages.render(first.info.id, other, 0, 32, charge).recycle()
      pages.render(first.info.id, shared, 1, 32, charge).recycle()
      pages.render(second.info.id, shared, 0, 32, charge).recycle()
      invalid { pages.render(absent.info.id, shared, 1, 32, charge) }
      checkReleased()
      assertEquals(before, context.cacheDir.walk().filter { it.isFile }.toSet())
    }
    assertEquals(3, opened.size)
    assertEquals(listOf(other.bytes, shared.bytes, shared.bytes, shared.bytes), reads)
  }

  @Test fun pdfPagesChecksLimitsAndBudgetBeforeCopyAndVerifiesChangedMetadata() = runBlocking {
    val note = savePdfs(pdf())
    val asset = note.assets().single()
    val id = note.info.id
    val opened = mutableListOf<SyntheticPdf>()
    val reader = NotebookMedia(context, store) { _, _ -> SyntheticPdf().also { opened += it } }
    val before = context.cacheDir.walk().filter { it.isFile }.toSet()
    reader.pdfPages().use { pages ->
      val reads = mutableListOf<Long>()
      invalid { pages.render(id, asset, 0, 0, reads::add) }
      invalid { pages.render(id, asset, NotebookDocument.MAX_PAGES, 10, reads::add) }
      invalid { pages.render(id, asset.copy(bytes = Long.MAX_VALUE), 0, 10, reads::add) }
      invalid { pages.render(id, asset.copy(mime = "image/png"), 0, 10, reads::add) }
      assertTrue(reads.isEmpty())
      val denied = IOException("budget")
      val failure = runCatching { pages.render("missing", asset, 0, 10) { throw denied } }.exceptionOrNull()
      assertTrue(failure is IOException)
      assertEquals(denied.message, failure?.message)
      assertTrue(opened.isEmpty())
      pages.render(id, asset, 0, 10, reads::add).recycle()
      invalid { pages.render(id, asset.copy(bytes = asset.bytes + 1), 0, 10, reads::add) }
      assertTrue(opened.single().closed)
      assertEquals(listOf(asset.bytes, asset.bytes + 1), reads)
      assertEquals(before, context.cacheDir.walk().filter { it.isFile }.toSet())
    }
  }

  @Test fun pdfPagesPreservesCancellationAndDeletesTheCopyEvenIfCloseFails() = runBlocking {
    val note = savePdfs(pdf())
    val asset = note.assets().single()
    val cancelled = CancellationException("stop")
    val closeFailure = IOException("close")
    val pdf = SyntheticPdf()
    var closes = 0
    lateinit var copy: File
    val reader = NotebookMedia(context, store) { _, file ->
      copy = file
      object : NotebookPdf by pdf {
        override suspend fun size(index: Int): IntSize = if (index == 1) throw cancelled else pdf.size(index)
        override fun close() {
          closes++
          pdf.close()
          throw closeFailure
        }
      }
    }
    reader.pdfPages().use { pages ->
      pages.render(note.info.id, asset, 0, 32) {}.recycle()
      val failure = runCatching { pages.render(note.info.id, asset, 1, 32) {} }.exceptionOrNull()
      assertTrue(failure is CancellationException)
      assertEquals(cancelled.message, failure?.message)
      // Tornando dal thread di lettura l'eccezione può essere una copia: l'errore di chiusura sta sull'originale.
      assertSame(closeFailure, generateSequence(failure) { it.cause }.last().suppressed.single())
      assertFalse(copy.exists())
      assertTrue(pdf.closed)
    }
    assertEquals(1, closes)
  }

  @Test fun cancellingOneDeliveryKeepsTheOtherCopyOpen() = runBlocking {
    val note = savePdfs(pdf())
    val asset = note.assets().single()
    val opened = mutableListOf<File>()
    val first = SyntheticPdf()
    val second = SyntheticPdf()
    val started = CompletableDeferred<Unit>()
    val reader = NotebookMedia(context, store) { _, file ->
      opened += file
      if (opened.size == 1) first else object : NotebookPdf by second {
        override suspend fun size(index: Int): IntSize {
          started.complete(Unit)
          awaitCancellation()
        }
      }
    }
    reader.pdfPages().use { active ->
      active.render(note.info.id, asset, 0, 32) {}.recycle()
      reader.pdfPages().use { other ->
        val job = launch { other.render(note.info.id, asset, 1, 32) {}.recycle() }
        withTimeout(5_000) { started.await() }
        job.cancelAndJoin()
        assertTrue(second.closed)
        assertFalse(opened.last().exists())
        assertFalse(first.closed)
        assertTrue(opened.first().isFile)
      }
      active.render(note.info.id, asset, 1, 32) { fail("Unexpected second read") }.recycle()
    }
    assertTrue(first.closed)
    assertFalse(opened.first().exists())
  }

  @Test fun pdfPagesRetriesOnlyStartupUsingTheSameCopyAndCharge() = runBlocking {
    val note = savePdfs(pdf())
    val asset = note.assets().single()
    val startup = FluidViewerException(FluidViewerFailure.Unsupported, "service")
    val badData = FluidViewerException(FluidViewerFailure.Corrupt, "file")
    for (failure in listOf(startup, badData)) {
      val copies = mutableListOf<File>()
      val reads = mutableListOf<Long>()
      val reader = NotebookMedia(context, store) { _, file ->
        copies += file
        if (copies.size == 1) throw failure
        SyntheticPdf()
      }
      reader.pdfPages().use { pages ->
        val result = runCatching { pages.render(note.info.id, asset, 0, 16, reads::add) }
        if (failure === startup) {
          result.getOrThrow().recycle()
          assertEquals(2, copies.size)
          assertEquals(copies.first(), copies.last())
        } else {
          assertSame(failure, result.exceptionOrNull())
          assertEquals(1, copies.size)
          assertFalse(copies.single().exists())
        }
      }
      assertEquals(listOf(asset.bytes), reads)
      assertFalse(copies.first().exists())
    }
  }

  private fun savePdfs(vararg inputs: File): NotebookDocument {
    val assets = inputs.map { Asset(NotebookArchive.sha256(it), it.length(), "application/pdf") }
    val pages = assets.map { NotePage(pdf = PdfBackground(it, 0)) }
    return store.save(NotebookDocument(pages = pages, paginated = true),
      assets.zip(inputs.toList()).associate { (asset, file) -> asset.sha256 to file })
  }

  private suspend fun invalid(block: suspend () -> Unit) {
    val failure = runCatching { block() }.exceptionOrNull()
    assertTrue("Atteso rifiuto, ottenuto $failure", failure is IllegalArgumentException)
  }

  private fun image(w: Int, h: Int, jpeg: Boolean = false, transparent: Boolean = false): File {
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val row = IntArray(w) { if (it < w / 2) Color.RED else Color.BLUE }
    for (y in 0 until h) bitmap.setPixels(row, 0, w, 0, y, w, 1)
    if (transparent) {
      bitmap.setPremultiplied(false)
      bitmap.setPixel(0, 0, 0x00ff00ff)
    }
    val format = if (jpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG
    val data = ByteArrayOutputStream()
    check(bitmap.compress(format, 100, data))
    bitmap.recycle()
    val bytes = data.toByteArray()
    return files.newFile().apply {
      DataOutputStream(outputStream()).use { out ->
        if (jpeg) {
          out.write(bytes, 0, 2)
          out.write(byteArrayOf(-1, -31, 0, 34, 69, 120, 105, 102, 0, 0, 77, 77, 0, 42, 0, 0, 0, 8,
            0, 1, 1, 18, 0, 3, 0, 0, 0, 1, 0, 6, 0, 0, 0, 0, 0, 0))
          out.write(bytes, 2, bytes.size - 2)
        } else {
          val chunk = "tEXtComment\u0000$PRIVATE_TEXT".toByteArray()
          out.write(bytes, 0, bytes.size - 12)
          out.writeInt(chunk.size - 4)
          out.write(chunk)
          out.writeInt(CRC32().apply { update(chunk) }.value.toInt())
          out.write(bytes, bytes.size - 12, 12)
        }
      }
    }
  }

  private fun pdf() = files.newFile().apply { writeText("%PDF-1.7\n%%EOF\n") }

  private class SyntheticPdf(
    override val locked: Boolean = false,
    override val count: Int = 2,
    val interrupted: Boolean = false,
  ) : NotebookPdf {
    var closed = false
    var rendered: Bitmap? = null

    override suspend fun size(index: Int): IntSize {
      if (interrupted) throw CancellationException()
      return listOf(IntSize(600, 800), IntSize(800, 400))[index]
    }

    override suspend fun render(index: Int, target: IntSize) =
      Bitmap.createBitmap(target.width, target.height, Bitmap.Config.ARGB_8888).apply {
        eraseColor(if (index == 1) Color.BLUE else Color.RED)
        rendered = this
      }.asImageBitmap()

    override fun close() {
      closed = true
      rendered?.recycle()
    }
  }

  private companion object {
    const val PRIVATE_TEXT = "DATO-PRIVATO-DA-RIMUOVERE"
  }

  @Test fun writeBackgroundsRendersOnlyTheReferencedPagesAndDropsPrivateData() = runBlocking {
    val input = pdf().apply { appendText(PRIVATE_TEXT) }
    val calls = mutableListOf<Int>()
    val pdf = SyntheticPdf()
    val tracked = object : NotebookPdf by pdf {
      override suspend fun render(index: Int, target: IntSize): androidx.compose.ui.graphics.ImageBitmap {
        calls.add(index)
        return pdf.render(index, target)
      }
    }
    val reader = NotebookMedia(context, store) { _, _ -> tracked }
    val bytes = ByteArrayOutputStream()
    val writer = RasterPdf(bytes, 1)
    reader.writeBackgrounds(input, listOf(1), writer)
    writer.finish()
    val raw = bytes.toByteArray().toString(Charsets.ISO_8859_1)
    assertTrue(raw.startsWith("%PDF-"))
    assertTrue(raw.contains("/MediaBox [0 0 800 400]"))
    assertFalse(raw.contains(PRIVATE_TEXT))
    assertEquals(listOf(1), calls)
    assertTrue(pdf.closed)
    invalid { reader.writeBackgrounds(input, listOf(2), RasterPdf(ByteArrayOutputStream(), 1)) }
  }

  /** The engine gives a smaller page when its memory is full, and it counts the ones which nobody has said to have finished with. */
  @Test fun aLongPdfIsReadToTheEndAtFullSize() = runBlocking {
    // Two pages, and not three.
    val room = 1536L * 2048 * 4 * 5 / 2
    val memory = FluidMemoryBudget(FluidMemoryLimits(room, room, room, room, room))
    val forgotten = mutableListOf<Any>()
    val source = SyntheticPdf()
    val counted = object : NotebookPdf by source {
      override suspend fun render(index: Int, target: IntSize): androidx.compose.ui.graphics.ImageBitmap {
        val credit = memory.tryReserve(FluidMemoryCategory.VIEWER, target.width * target.height * 4L)?.confirm()
          ?: return source.render(index, IntSize(target.width / 2, target.height / 2))
        kotlin.coroutines.coroutineContext[FluidPageRead]?.take(credit) ?: forgotten.add(credit)
        return source.render(index, target)
      }
    }
    val note = savePdfs(pdf())
    val asset = note.assets().single()
    val reader = NotebookMedia(context, store) { _, _ -> counted }
    reader.pdfPages().use { pages ->
      repeat(8) { pages.render(note.info.id, asset, 0, 2048) {}.run { assertEquals("page $it", 1536, width); recycle() } }
    }
    repeat(5) {
      val bytes = ByteArrayOutputStream()
      RasterPdf(bytes, 1).run { reader.writeBackgrounds(pdf(), listOf(0), this); finish() }
      assertTrue(bytes.toByteArray().toString(Charsets.ISO_8859_1).contains("/Width 1536"))
    }
    assertEquals(0, memory.usage().usedBytes)
    assertTrue(forgotten.isEmpty())
  }

  @Test fun normalizedCropBoundariesRetainExactInnerPixelsOnly() = runBlocking(Dispatchers.IO) {
    val file = image(20, 20)
    val picture = media.imageNote(file, "Crop", "root").pages.single().images.single()
    val inside = NotebookImages.cleanCrop(picture.copy(crop = Crop(.05f, .05f, .95f, .95f)), file)
    assertEquals(18, inside.width)
    assertEquals(18, inside.height)
    inside.recycle()
    val fractional = NotebookImages.cleanCrop(picture.copy(crop = Crop(.0501f, .0501f, .9499f, .9499f)), file)
    assertEquals(16, fractional.width)
    fractional.recycle()
  }

  @Test fun exportingBackgroundsUsesTheResolutionGrantedByTheIsolatedRenderer() = runBlocking {
    suspend fun export(size: IntSize): String {
      val source = SyntheticPdf()
      val reduced = object : NotebookPdf by source {
        override suspend fun render(index: Int, target: IntSize) = source.render(index, size)
      }
      val reader = NotebookMedia(context, store) { _, _ -> reduced }
      val bytes = ByteArrayOutputStream()
      val writer = RasterPdf(bytes, 1)
      reader.writeBackgrounds(pdf(), listOf(0), writer)
      writer.finish()
      return bytes.toByteArray().toString(Charsets.ISO_8859_1)
    }
    val raw = export(IntSize(768, 1024))
    assertTrue(raw.contains("/MediaBox [0 0 600 800]"))
    assertTrue(raw.contains("/Width 768 /Height 1024"))
    invalid { export(IntSize(384, 512)) }
    invalid { export(IntSize(640, 640)) }
    invalid { export(IntSize(1539, 2052)) }
  }

  @Test fun onlyAnIsolatedServiceThatDidNotStartMayRetryOnce() = runBlocking {
    val waiting = dev.antigravity.fluidengine.viewer.FluidViewerException(
      dev.antigravity.fluidengine.viewer.FluidViewerFailure.Unsupported, "service")
    val missingCodec = dev.antigravity.fluidengine.viewer.FluidViewerException(
      dev.antigravity.fluidengine.viewer.FluidViewerFailure.Unsupported, "codec", java.io.IOException())
    val unreadable = dev.antigravity.fluidengine.viewer.FluidViewerException(
      dev.antigravity.fluidengine.viewer.FluidViewerFailure.Corrupt, "file")
    for (failure in listOf(waiting, missingCodec, unreadable)) {
      var calls = 0
      val reader = NotebookMedia(context, store) { _, _ ->
        calls++
        if (calls == 1) throw failure
        SyntheticPdf()
      }
      val result = runCatching { reader.pdfNote(pdf(), "Esercizi", "root") }
      if (failure === waiting) {
        assertEquals(2, result.getOrThrow().pages.size)
        assertEquals(2, calls)
      } else {
        assertSame(failure, result.exceptionOrNull())
        assertEquals(1, calls)
      }
    }
    var calls = 0
    val absent = NotebookMedia(context, store) { _, _ -> calls++; throw waiting }
    assertSame(waiting, runCatching { absent.pdfNote(pdf(), "", "root") }.exceptionOrNull())
    assertEquals(2, calls)
  }
}
