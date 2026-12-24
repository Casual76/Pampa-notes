package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.view.View.MeasureSpec
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntSize
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.StaleRevision
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdf
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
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
@Config(sdk = [35], application = Application::class)
class ThumbnailGenerationTest {
  @get:Rule val folder = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Context>()
  private val home by lazy { folder.newFolder() }
  private val store by lazy { NotebookStore(home) }
  private val entered = CompletableDeferred<Unit>()
  private val resume = CompletableDeferred<Unit>()
  private var draws = 0
  private var published = false
  private var closed = false
  private var approved = true
  private val media by lazy {
    NotebookMedia(app, store) { _, _ ->
      object : NotebookPdf {
        override val count = 1
        override val locked = false
        override suspend fun size(index: Int) = IntSize(580, 820)
        override suspend fun render(index: Int, target: IntSize): androidx.compose.ui.graphics.ImageBitmap {
          draws++
          entered.complete(Unit)
          resume.await()
          return Bitmap.createBitmap(target.width, target.height, Bitmap.Config.ARGB_8888).asImageBitmap()
        }
        override fun close() { closed = true }
      }
    }
  }

  private fun pdf() = folder.newFile().apply { writeText("%PDF-1.6\n%%EOF") }
  private fun save(): NotebookDocument {
    val source = pdf()
    val asset = Asset(NotebookArchive.sha256(source), source.length(), "application/pdf")
    val page = NotePage(pdf = PdfBackground(asset, 0), text = PageText("Prima"))
    return store.save(NotebookDocument(pages = listOf(page)), mapOf(asset.sha256 to source))
  }
  private suspend fun render(note: NotebookDocument, limit: Long = 1L shl 20): Unit {
    renderThumbnail(app, note.info, note.revision, store, media, allowed = { approved }, maxReadBytes = limit) { it, _ ->
      published = true
      it.recycle()
    }
  }

  @Test fun neverPublishesAStalePageEvenIfNoteInfoWasIdentical() = runBlocking {
    val note = save()
    val earlier = store.catalog()
    val pending = async { runCatching { render(note) }.exceptionOrNull() }
    withTimeout(5_000) { entered.await() }
    val fresh = store.save(note.copy(pages = listOf(note.pages.single().copy(text = PageText("Seconda")))))
    val later = store.catalog()
    assertEquals(earlier.notes, later.notes)
    assertNotEquals(earlier.revisions, later.revisions)
    resume.complete(Unit)
    assertTrue(pending.await() is StaleRevision)
    assertFalse(published)
    assertTrue(closed)
    render(fresh)
    assertTrue(published)
  }

  @Test fun trashDuringTheMediaReadInvalidatesTheCard() = runBlocking {
    val note = save()
    val pending = async { runCatching { render(note) }.exceptionOrNull() }
    withTimeout(5_000) { entered.await() }
    store.save(note.copy(info = note.info.copy(trashedAt = 18L)))
    resume.complete(Unit)
    assertNotNull(pending.await())
    assertFalse(published)
    assertTrue(closed)
  }

  /** D54 · Not with a save, which would change the revision: another copy of the note, with a lock. */
  @Test fun aProtectedCopyDuringTheMediaReadIsNotShown() = runBlocking {
    val note = save()
    val pending = async { runCatching { render(note) }.exceptionOrNull() }
    withTimeout(5_000) { entered.await() }
    val elsewhere = folder.newFolder()
    val copy = NotebookStore(elsewhere).save(note.copy(info = note.info.copy(locked = true), revision = 0L),
      mapOf(note.pages.single().pdf!!.asset.sha256 to pdf()))
    assertEquals(note.revision, copy.revision)
    val name = "${note.info.id}.pn"
    java.io.File(elsewhere, name).copyTo(java.io.File(home, name), overwrite = true)
    resume.complete(Unit)
    assertTrue(pending.await() is SecurityException)
    assertFalse(published)
  }

  @Test fun lossOfAccessDoesNotRevealTheImage() = runBlocking {
    val note = save()
    val pending = async { runCatching { render(note) }.exceptionOrNull() }
    withTimeout(5_000) { entered.await() }
    approved = false
    resume.complete(Unit)
    assertTrue(pending.await() is SecurityException)
    assertFalse(published)
  }

  @Test fun aCardWhoseScreenHasGoneDoesNotKeepTheOthersWaiting() = runBlocking {
    val note = save()
    // The screen starts the card and then never runs anything again.
    val running = AtomicBoolean(true)
    val screen = object : CoroutineDispatcher() {
      override fun dispatch(context: CoroutineContext, block: Runnable) {
        if (running.getAndSet(false)) Dispatchers.Default.dispatch(context, block)
      }
    }
    CoroutineScope(Job() + screen).launch { render(note) }
    withTimeout(5_000) { entered.await() }
    resume.complete(Unit)
    withTimeout(5_000) { render(note) }
    assertEquals("the other card is drawn as well", 2, draws)
  }

  @Test fun aMissingPdfStillShowsTheWrittenSheetWithoutReadingAnyMediaBytes() = runBlocking {
    val asset = Asset("c".repeat(64), 300_000_000, "application/pdf")
    val page = NotePage(pdf = PdfBackground(asset, 0), text = PageText("Lezione di ottica"))
    val note = store.save(NotebookDocument(pages = listOf(page), missingMedia = setOf(asset.sha256)))
    render(note, 0)
    assertTrue(published)
    assertEquals(0, draws)
  }

  @Test fun anOversizedAssetIsNotCopiedEvenOnceAndCancellationClosesTheStream() = runBlocking {
    val note = save()
    runCatching { render(note, 1) }
    assertEquals(0, draws)
    assertFalse(published)
    val load = launch { render(note) }
    withTimeout(5_000) { entered.await() }
    load.cancelAndJoin()
    assertFalse(published)
    assertTrue(closed)
  }

  @Test fun removingTheLastBackgroundDuringARenderDoesNotReportAnErrorOnTheBlankPage() = runBlocking {
    val note = save()
    val page = note.pages.single()
    val pdf = requireNotNull(page.pdf)
    val blank = NotePage()
    val sheet = NotebookSheet(app)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    val cache = SheetBitmaps(note.info.id, media, scope)
    var errors = 0
    cache.onFailure = { errors++ }
    try {
      sheet.bind(page, NotebookTools(), false, true)
      sheet.measure(MeasureSpec.makeMeasureSpec(520, MeasureSpec.EXACTLY),
        MeasureSpec.makeMeasureSpec(740, MeasureSpec.EXACTLY))
      sheet.layout(0, 0, 520, 740)
      cache.bind(page)
      cache.get(sheet, pdf.asset, pdf.index, true)
      withTimeout(5_000) { entered.await() }
      cache.bind(blank)
      sheet.bind(blank, NotebookTools(), false, true)
      resume.complete(Unit)
      withTimeout(5_000) { cache.pdf.release() }
      assertTrue(closed)
      assertNull(cache.get(sheet, pdf.asset, pdf.index, false))
      assertEquals(0, errors)
    } finally { cache.dispose(); cache.pdf.dispose(); scope.cancel() }
    Unit
  }
}
