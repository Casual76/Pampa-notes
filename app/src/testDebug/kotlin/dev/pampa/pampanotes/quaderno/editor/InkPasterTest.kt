package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.ink.InkClip
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.InkClipboard
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class InkPasterTest {
  @get:Rule val folder = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val paster = InkPaster(app.cacheDir)
  private val center = SheetPoint(240.0, 240.0)
  private val source by lazy { folder.newFile().apply { writeBytes(ByteArray(500) { it.toByte() }) } }
  private val asset by lazy { Asset(NotebookArchive.sha256(source), source.length(), "image/png") }
  private val photo by lazy { PageImage("foto", asset, 120f, 140f, 90f, 80f) }
  private val missing by lazy {
    NotebookDocument(pages = listOf(NotePage(images = listOf(photo))), missingMedia = setOf(asset.sha256))
  }

  @After fun clear() = InkClipboard.clear(app)

  private fun copy(available: Boolean): InkClipboard.Entry {
    val page = NotePage(images = listOf(photo))
    val content = requireNotNull(InkClip.capture(page, setOf(photo.id)))
    val entry = InkClipboard.copy(app, "origine", content, null)
    val ready = CountDownLatch(1)
    InkClipboard.fill(app, entry) { _, target ->
      try {
        if (available) source.copyTo(target)
      } finally { ready.countDown() }
    }
    assertTrue(ready.await(5, TimeUnit.SECONDS))
    runBlocking { withTimeout(5_000) { entry.done.await() } }
    return entry
  }

  @Test fun pastingSuppliesMissingBytesAndReopeningFindsBothPhotos() = runBlocking {
    val store = NotebookStore(folder.newFolder())
    val session = NotebookSession(store.save(missing)) { doc, files -> store.save(doc, files) }
    val page = session.state.value.page
    val result = paster.paste(copy(true), session, page.id, center) as InkPaster.Outcome.Pasted
    assertEquals(0, result.missingPhotos)
    assertTrue(withTimeout(5_000) { session.flush() })
    val reopened = store.load(session.noteId)
    assertEquals(2, reopened.pages.single().images.size)
    assertTrue(reopened.missingMedia.isEmpty())
    store.verifyAsset(session.noteId, asset)
  }

  @Test fun absentOrTruncatedFilesDoNotCreateAnotherPlaceholderOrAnUndoStep() = runBlocking {
    for (available in listOf(false, true)) {
      val entry = copy(available)
      if (available) entry.files.getValue(asset.sha256).writeBytes(byteArrayOf())
      val session = NotebookSession(missing) { _, _ -> error("nessuna modifica") }
      val page = session.state.value.page
      assertEquals(InkPaster.Outcome.Pasted(emptySet(), 1), paster.paste(entry, session, page.id, center))
      assertSame(page, session.state.value.page)
      assertFalse(session.state.value.canUndo)
    }
  }

  @Test fun aSecondPasteCanRepairATruncatedPendingAsset() = runBlocking {
    val store = NotebookStore(folder.newFolder())
    val initial = store.save(NotebookDocument())
    var fail = true
    val session = NotebookSession(initial) { doc, files ->
      if (fail) {
        fail = false
        files.getValue(asset.sha256).writeBytes(byteArrayOf())
        throw java.io.IOException("Scrittura interrotta")
      }
      store.save(doc, files)
    }
    val pageId = session.state.value.page.id
    val first = paster.paste(copy(true), session, pageId, center)
    assertTrue(first is InkPaster.Outcome.Pasted)
    assertFalse(withTimeout(5_000) { session.flush() })
    val second = paster.paste(copy(true), session, pageId, center) as InkPaster.Outcome.Pasted
    assertEquals(0, second.missingPhotos)
    assertTrue(withTimeout(5_000) { session.flush() })
    store.verifyAsset(session.noteId, asset)
    assertEquals(2, store.load(session.noteId).pages.single().images.size)
  }

  @Test fun changingPageDuringCopyAbandonsThePasteAndCleansUp() = runBlocking {
    val note = NotebookDocument(pages = listOf(NotePage(), NotePage()))
    val session = NotebookSession(note) { doc, _ -> doc }
    var checks = 0
    val result = paster.paste(copy(true), session, session.state.value.page.id, center) {
      if (++checks == 2) session.showPage(1)
      true
    }
    assertEquals(InkPaster.Outcome.Refused, result)
    assertTrue(session.state.value.document.pages.all { it.images.isEmpty() })
    assertFalse(session.state.value.canUndo)
    assertTrue(InkClipboard.pasteDirectory(app).listFiles().isNullOrEmpty())
  }

  @Test fun anUnavailablePhotoCannotPushTheWritingOffASmallerSheet() = runBlocking {
    val pen = PenStroke(id = "line", brush = Brush.MONOLINE, width = 4f, points = InkPoints.Builder().apply {
      add(50f, 60f, 0)
      add(170f, 120f, 100)
    }.build())
    val distant = photo.copy(left = 820f)
    val from = NotePage(strokes = listOf(pen), images = listOf(distant))
    val content = requireNotNull(InkClip.capture(from, setOf(pen.id, distant.id)))
    val store = NotebookStore(folder.newFolder())
    for (available in listOf(true, false)) {
      val entry = InkClipboard.copy(app, "notes", content, null)
      InkClipboard.fill(app, entry) { _, target -> if (available) source.copyTo(target) }
      withTimeout(5_000) { entry.done.await() }
      val page = NotePage(width = 480f, height = 480f)
      val session = NotebookSession(store.save(NotebookDocument(pages = listOf(page)))) { doc, files ->
        store.save(doc, files)
      }
      val result = paster.paste(entry, session, page.id, center)
      if (available) {
        assertEquals(InkPaster.Outcome.TooLarge, result)
        assertFalse(session.state.value.canUndo)
        continue
      }
      assertTrue("the pen alone fits, got $result", result is InkPaster.Outcome.Pasted)
      assertEquals(1, (result as InkPaster.Outcome.Pasted).missingPhotos)
      val pasted = session.state.value.page.strokes.single()
      assertEquals(setOf(pasted.id), result.ids)
      assertEquals(180f, pasted.points.x(0), .001f)
      assertEquals(210f, pasted.points.y(0), .001f)
      assertTrue(session.flush())
      assertEquals(session.state.value.page, store.load(session.noteId).pages.single())
      session.undo()
      assertEquals(page, session.state.value.page)
      session.redo()
      assertEquals(pasted, session.state.value.page.strokes.single())
      assertTrue(session.flush())
    }
  }

  @Test fun missingPhotosDoNotOffsetTheOtherPhotoOrTheStroke() = runBlocking {
    val pen = PenStroke(id = "line", brush = Brush.MONOLINE, width = 4f, points = InkPoints.Builder().apply {
      add(102f, 110f, 0)
      add(170f, 150f, 100)
    }.build())
    val absent = photo.copy(id = "other", left = 860f, asset = Asset("a".repeat(64), 100, "image/png"))
    val from = NotePage(strokes = listOf(pen), images = listOf(absent, photo))
    val group = requireNotNull(InkClip.capture(from, setOf(pen.id, absent.id, photo.id)))
    val entry = InkClipboard.copy(app, "notes", group, null)
    InkClipboard.fill(app, entry) { file, target -> if (file == asset) source.copyTo(target) }
    withTimeout(5_000) { entry.done.await() }
    val store = NotebookStore(folder.newFolder())
    val session = NotebookSession(store.save(NotebookDocument(pages = listOf(NotePage())))) { doc, files ->
      store.save(doc, files)
    }
    val page = session.state.value.page
    val result = paster.paste(entry, session, page.id, center) as InkPaster.Outcome.Pasted
    assertEquals(1, result.missingPhotos)
    assertTrue(session.flush())
    val loaded = store.load(session.noteId).pages.single()
    val destination = loaded.images.single()
    assertEquals(asset, destination.asset)
    assertEquals(18f, destination.left - loaded.strokes.single().points.x(0), .001f)
    val frame = requireNotNull(InkClip.capture(loaded, result.ids))
    assertEquals(240f, frame.left + frame.width / 2f, .001f)
    assertEquals(240f, frame.top + frame.height / 2f, .001f)
    store.verifyAsset(session.noteId, asset)
  }
}
