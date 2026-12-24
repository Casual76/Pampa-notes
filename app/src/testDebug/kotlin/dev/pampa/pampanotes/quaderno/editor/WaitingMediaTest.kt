package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.view.View.MeasureSpec
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdf
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import dev.pampa.pampanotes.ui.theme.PampaTheme
import kotlinx.coroutines.*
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
@Config(sdk = [35], application = Application::class, qualifiers = "it-w320dp-h640dp-mdpi")
class WaitingMediaTest {
  @get:Rule val folder = TemporaryFolder()
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val photo = PageImage(asset = Asset("a".repeat(64), 100, "image/png"),
    left = 40f, top = 60f, width = 120f, height = 80f, rotation = 90f)
  private val pdf = PdfBackground(Asset("b".repeat(64), 100, "application/pdf"), 0)
  private val page = NotePage(width = 200f, height = 200f, pdf = pdf, images = listOf(photo))
  private val waiting = setOf(photo.asset.sha256, pdf.asset.sha256)

  private fun sheet(page: NotePage) = NotebookSheet(app).apply {
    bind(page, NotebookTools(), false, true)
    val size = MeasureSpec.makeMeasureSpec(320, MeasureSpec.EXACTLY)
    measure(size, size)
    layout(0, 0, 320, 320)
  }

  @Test fun omittedAssetsScheduleNoReadAndReturningPhotosCanRetryRealFailures() = runBlocking {
    val store = NotebookStore(folder.newFolder())
    val source = folder.newFile().apply { writeText("broken PNG") }
    val asset = Asset(NotebookArchive.sha256(source), source.length(), "image/png")
    val paper = page.copy(images = listOf(photo.copy(asset = asset)))
    val note = store.save(NotebookDocument(pages = listOf(paper), missingMedia = setOf(pdf.asset.sha256)),
      mapOf(asset.sha256 to source))
    val sheet = sheet(paper)
    val cache = SheetBitmaps(note.info.id, NotebookMedia(app, store), this)
    var errors = 0
    cache.onFailure = { errors++ }
    try {
      cache.bind(paper, note.missingMedia + asset.sha256)
      assertNull(cache.get(sheet, asset, null, true))
      assertNull(cache.get(sheet, pdf.asset, pdf.index, true))
      assertFalse(coroutineContext.job.children.any())
      cache.bind(paper, note.missingMedia)
      cache.get(sheet, asset, null, true)
      val loading = coroutineContext.job.children.single()
      cache.bind(paper, note.missingMedia + asset.sha256)
      assertTrue(loading.isCancelled)
      loading.join()
      assertEquals(0, errors)
      // The bytes are available now, but the decoder cannot read them.
      cache.bind(paper, note.missingMedia)
      cache.get(sheet, asset, null, true)
      val justQueued = coroutineContext.job.children.single()
      cache.pause()
      justQueued.join()
      cache.resume()
      cache.get(sheet, asset, null, true)
      coroutineContext.job.children.toList().joinAll()
      assertEquals(1, errors)
      cache.bind(paper, note.missingMedia + "c".repeat(64))
      cache.get(sheet, asset, null, true)
      assertFalse(coroutineContext.job.children.any())
      cache.bind(paper, note.missingMedia + asset.sha256)
      cache.bind(paper, note.missingMedia)
      cache.get(sheet, asset, null, true)
      coroutineContext.job.children.toList().joinAll()
      assertEquals(2, errors)
    } finally { cache.dispose(); cache.pdf.dispose() }
  }

  /** Lotto BR · After each stroke the sheet is drawn again only if something was waiting for the save to end. */
  @Test fun onlyWhatWasPutOffAsksForAnotherDrawing() = runBlocking {
    val sheet = sheet(page.copy(pdf = null))
    val picture = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888)
    val cache = SheetBitmaps("nota", NotebookMedia(app, NotebookStore(folder.newFolder())), this, loadPhoto = { _, _, locked -> locked(); picture })
    try {
      cache.bind(page.copy(pdf = null))
      assertFalse(cache.takePutOff())
      assertNull(cache.get(sheet, photo.asset, null, allowLoad = false))
      assertTrue(cache.takePutOff())
      assertFalse("once", cache.takePutOff())
      cache.get(sheet, photo.asset, null, allowLoad = true)
      coroutineContext.job.children.toList().joinAll()
      assertNotNull(cache.get(sheet, photo.asset, null, allowLoad = false))
      assertFalse("it is already on the sheet", cache.takePutOff())
    } finally { cache.dispose(); cache.pdf.dispose() }
  }

  @Test fun samePageOmissionDropsCachedPdfReleasesReaderAndCancelsPendingLoads() = runBlocking {
    val store = NotebookStore(folder.newFolder())
    val source = folder.newFile().apply { writeText("%PDF-1.6\n%%EOF") }
    val asset = Asset(NotebookArchive.sha256(source), source.length(), "application/pdf")
    val paper = page.copy(pdf = PdfBackground(asset, 0), images = emptyList())
    val note = store.save(NotebookDocument(pages = listOf(paper)), mapOf(asset.sha256 to source))
    val sheet = sheet(paper)
    var closed = 0
    var renders = 0
    val inFlight = CompletableDeferred<Unit>()
    val media = NotebookMedia(app, store) { _, _ ->
      object : NotebookPdf {
        override val count = 1
        override val locked = false
        override suspend fun size(index: Int) = IntSize(200, 200)
        override suspend fun render(index: Int, target: IntSize): androidx.compose.ui.graphics.ImageBitmap {
          if (++renders == 2) {
            inFlight.complete(Unit)
            awaitCancellation()
          }
          return Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888).asImageBitmap()
        }
        override fun close() { closed++ }
      }
    }
    val cache = SheetBitmaps(note.info.id, media, this)
    cache.onFailure = { fail("Unexpected decoder failure") }
    try {
      cache.bind(paper)
      cache.get(sheet, asset, 0, true)
      coroutineContext.job.children.toList().joinAll()
      assertNotNull(cache.get(sheet, asset, 0, false))
      cache.bind(paper, setOf(asset.sha256))
      coroutineContext.job.children.toList().joinAll()
      assertEquals(1, closed)
      assertNull(cache.get(sheet, asset, 0, true))
      cache.bind(paper)
      assertNull(cache.get(sheet, asset, 0, false))
      cache.get(sheet, asset, 0, true)
      withTimeout(5_000) { inFlight.await() }
      val pending = coroutineContext.job.children.single()
      cache.bind(paper, setOf(asset.sha256))
      assertTrue(pending.isCancelled)
      cache.bind(paper)
      cache.get(sheet, asset, 0, true)
      coroutineContext.job.children.toList().joinAll()
      assertNotNull(cache.get(sheet, asset, 0, false))
    } finally { cache.dispose(); cache.pdf.dispose() }
  }

  @Test fun rendererSkipsOmissionsAndMarksTheirRotatedAreasOnly() {
    val renderer = PaperRenderer()
    val target = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(target)
    try {
      renderer.draw(canvas, page, Matrix(), false, { _, _ -> error("Should not request a bitmap") }, waiting)
      assertNotEquals(Color.WHITE, target.getPixel(10, 10))
      val marked = target.getPixel(100, 100)
      renderer.draw(canvas, page, Matrix(), false) { _, _ -> null }
      assertNotEquals(marked, target.getPixel(100, 100))
      val plain = page.copy(pdf = null)
      renderer.draw(canvas, plain, Matrix(), true, { _, _ -> error("Missing photo") }, waiting)
      assertEquals(Color.BLACK, target.getPixel(45, 100))
      assertNotEquals(Color.BLACK, target.getPixel(100, 45))
      val reads = mutableListOf<Asset>()
      renderer.draw(canvas, page, Matrix(), false, { asset, _ -> reads.add(asset); null }, setOf(pdf.asset.sha256))
      assertEquals(listOf(photo.asset), reads)
    } finally { target.recycle() }
  }

  @Test fun onlyVisiblePlacementsCountAndTheWarningFollowsTheBackgroundAtLargeType() {
    val other = "c".repeat(64)
    val missing = mutableStateOf(waiting + other)
    val two = page.copy(images = listOf(photo, photo.copy(id = "second", top = 120f)))
    rule.setContent {
      CompositionLocalProvider(LocalDensity provides Density(1f, 2f), LocalLayoutDirection provides LayoutDirection.Rtl) {
        PampaTheme(EngineSettings(themeMode = ThemeMode.DARK)) { WaitingMedia(two, missing.value) }
      }
    }
    val layouts = mutableListOf<TextLayoutResult>()
    rule.onNodeWithText("1 sfondo PDF e 2 immagini in attesa", substring = true)
      .assertIsDisplayed().assertHasNoClickAction()
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
      .assert(hasText("Puoi scrivere", substring = true)).assert(hasText("fuori posto", substring = true))
      .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
    assertFalse(layouts.single().hasVisualOverflow)
    rule.runOnIdle { missing.value = setOf(photo.asset.sha256, other) }
    rule.onNodeWithText("2 immagini in attesa. Puoi scrivere.").assertIsDisplayed()
    rule.runOnIdle { missing.value = setOf(pdf.asset.sha256, other) }
    rule.onNodeWithText("1 sfondo PDF in attesa", substring = true).assertIsDisplayed()
    rule.runOnIdle { missing.value = setOf(other) }
    rule.onNode(hasText("in attesa", substring = true)).assertDoesNotExist()
  }

  @Test @Config(qualifiers = "en-w320dp-h640dp-mdpi")
  fun englishPhotoUsesSingularAndDisappearsWhenAvailable() {
    val missing = mutableStateOf<Set<String>>(sortedSetOf(photo.asset.sha256))
    val plain = page.copy(pdf = null)
    rule.setContent {
      PampaTheme(EngineSettings(themeMode = ThemeMode.LIGHT)) { WaitingMedia(plain, missing.value) }
    }
    rule.onNodeWithText("1 image pending. You can write.").assertIsDisplayed().assertHasNoClickAction()
    rule.runOnIdle { missing.value = emptySet() }
    rule.onNode(hasText("pending", substring = true)).assertDoesNotExist()
  }
}
