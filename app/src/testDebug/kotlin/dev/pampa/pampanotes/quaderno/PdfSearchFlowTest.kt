package dev.pampa.pampanotes.quaderno

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageText
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageTextLayout
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.library.LibraryAction
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import dev.pampa.pampanotes.quaderno.media.NotebookPdf
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w411dp-h860dp-xhdpi")
class PdfSearchFlowTest {
  @get:Rule val rule = createComposeRule()
  private val app get() = ApplicationProvider.getApplicationContext<Application>()
  private val models = ViewModelStore()
  private lateinit var model: QuadernoViewModel
  private val started = CompletableDeferred<Unit>()
  private val go = CompletableDeferred<Unit>()
  private val actions = CopyOnWriteArrayList<String>()
  private val auth = NoteAuthenticator { _, _ -> NoteAuthOutcome.SUCCESS }

  @After fun close() {
    rule.runOnUiThread { models.clear() }
    go.complete(Unit)
    runBlocking { app.libraryPreferences.updateData { LibraryPreferences() } }
  }

  private fun until(condition: () -> Boolean) = rule.waitUntil(20_000) {
    ShadowLooper.idleMainLooper()
    condition()
  }

  private fun launch(shared: Boolean = false, failFirst: Boolean = false, hold: Boolean = false) {
    val store = NotebookStore(File(app.filesDir, "quaderno"))
    val files = List(2) { File(app.cacheDir, "test$it.pdf").apply { writeText("%PDF-1.6\n$it\n%%EOF") } }
    val media = files.map { Asset(NotebookArchive.sha256(it), it.length(), "application/pdf") }
    val doc = NotebookDocument(
      info = NoteInfo(id = "n", title = "Luce"), paginated = true,
      pages = media.mapIndexed { i, asset -> NotePage(id = "p$i", pdf = PdfBackground(asset, 0)) },
    )
    store.save(doc, media.zip(files).associate { it.first.sha256 to it.second })
    if (shared) {
      store.save(doc.copy(info = NoteInfo(id = "o", title = "Sole"), pages = doc.pages.take(1)),
        mapOf(media.first().sha256 to files.first()))
    }
    val factory = viewModelFactory {
      initializer {
        QuadernoViewModel(app, SavedStateHandle(), openPdf = { _, file ->
          val id = file.readLines()[1]
          actions += "open$id"
          object : NotebookPdf, FluidPageText {
            override val count = 1
            override val locked = false
            override suspend fun size(index: Int) = IntSize(620, 800)
            override suspend fun render(index: Int, target: IntSize) = error("no rendering")
            override suspend fun pageText(index: Int): FluidPageTextLayout {
              actions += "read$id"
              if (id == "0") {
                started.complete(Unit)
                if (hold) withContext(NonCancellable) { go.await() } else go.await()
                if (failFirst && actions.count { it == "read0" } == 1) throw java.io.IOException("reader busy")
              }
              val text = if (id == "0") "plutone" else "quarzo"
              return FluidPageTextLayout(text, FloatArray(text.length * 4))
            }
            override fun close() { actions += "close$id" }
          }
        })
      }
    }
    rule.runOnUiThread { model = ViewModelProvider(models, factory)[QuadernoViewModel::class.java] }
    until { started.isCompleted && !model.busy && model.searchRevision > 0 }
    assertTrue(runBlocking { model.searchDetailed("quarzo").incomplete })
  }

  private fun resumeAndFinish() {
    go.complete(Unit)
    until { model.pdfSearch.idle && "close0" in actions }
  }

  @Test fun noNextAttachmentAfterLockingTheNoteWhileExtractingPdfText() {
    launch()
    rule.runOnIdle { model.open("n", auth) }
    until { !model.busy && model.session != null }
    rule.runOnIdle { model.toggleActiveNoteLock(auth) }
    until { !model.busy && model.store.inspect("n").info.locked }
    resumeAndFinish()
    assertEquals(listOf("open0", "read0", "close0"), actions.toList())
    val result = runBlocking { model.searchDetailed("quarzo") }
    assertTrue(result.isEmpty)
    assertFalse(result.incomplete)
    assertEquals(0, model.searchIndex.indexedCount())
  }

  /** Lotto BQ · The lock did not succeed while a slow page was being read: the page is asked for again, and it is read. */
  @Test fun aLockWhichFailsDoesNotLeaveAPageOut() {
    launch(hold = true)
    rule.runOnIdle { model.open("n", auth) }
    until { !model.busy && model.session != null }
    val library = File(app.filesDir, "quaderno")
    assertTrue(library.setWritable(false))
    try {
      rule.runOnIdle { model.toggleActiveNoteLock(auth) }
      until { !model.busy }
      assertFalse(model.store.inspect("n").info.locked)
    } finally { assertTrue(library.setWritable(true)) }
    until { runBlocking { model.searchDetailed("luce").noteHits.size } == 1 }
    resumeAndFinish()
    for ((page, term) in listOf("plutone", "quarzo").withIndex()) {
      until { runBlocking { model.searchDetailed(term) }.noteHits.singleOrNull()?.pageId == "p$page" }
    }
  }

  @Test fun pinWhileReadingKeepsBothPdfPagesSearchableAtTheNewRevision() {
    launch()
    val revision = model.searchRevision
    rule.runOnIdle { model.manage(listOf("n"), LibraryAction.Pin(true)) }
    // The words are the same: the index is asked once, for the new revision.
    until { !model.busy && model.catalog.notes.single().pinned && model.searchRevision > revision }
    assertTrue(model.store.inspect("n").info.pinned)
    resumeAndFinish()
    for ((page, term) in listOf("plutone", "quarzo").withIndex()) {
      val result = runBlocking { model.searchDetailed(term) }
      assertEquals("p$page", result.noteHits.singleOrNull()?.pageId)
      assertFalse(result.incomplete)
    }
  }

  @Test fun anOlderFavouriteRemainsSearchableBeyondTwoHundredNewerResults() {
    val store = NotebookStore(File(app.filesDir, "quaderno"))
    repeat(201) { i ->
      store.save(NotebookDocument(info = NoteInfo(id = "s$i", title = "Prisma", createdAt = 123L + i, pinned = i == 0)))
    }
    val factory = viewModelFactory { initializer { QuadernoViewModel(app, SavedStateHandle()) } }
    rule.runOnUiThread { model = ViewModelProvider(models, factory)[QuadernoViewModel::class.java] }
    until { !model.busy && model.searchRevision > 0 }
    val all = runBlocking { model.searchDetailed("prisma") }
    assertEquals(200, all.noteHits.size)
    assertFalse("s0" in all.allNoteIds())
    val favourites = model.catalog.notes.filter { it.pinned }.mapTo(hashSetOf()) { it.id }
    val filtered = runBlocking { model.searchDetailedFiltered("prisma", null, null, favourites) }
    assertEquals(setOf("s0"), filtered.allNoteIds())
    assertFalse(filtered.incomplete)
  }

  @Test fun anInterruptedFirstReadDoesNotBlockAnotherCopyOfTheSamePdf() {
    launch(shared = true, failFirst = true)
    resumeAndFinish()
    val result = runBlocking { model.searchDetailed("plutone") }
    assertEquals(setOf("n", "o"), result.allNoteIds())
    assertFalse(result.incomplete)
    assertEquals(2, actions.count { it == "read0" })
  }

  @Test fun aSharedPageUsesTheExtractedTextWithoutOpeningASecondReader() {
    launch(shared = true)
    resumeAndFinish()
    val result = runBlocking { model.searchDetailed("plutone") }
    assertEquals(setOf("n", "o"), result.allNoteIds())
    assertFalse(result.incomplete)
    assertEquals(1, actions.count { it == "read0" })
  }

  @Test fun cancellingTheRebuildWhileAReaderClosesRestartsThePendingIndexAtTheNextSearch() {
    launch(hold = true)
    lateinit var rebuild: Job
    rule.runOnUiThread {
      rebuild = CoroutineScope(Dispatchers.Main.immediate).launch { model.rebuildSearchIndex() }
      assertFalse(rebuild.isCompleted)
      rebuild.cancel()
    }
    resumeAndFinish()
    until { rebuild.isCompleted }
    runBlocking { model.searchDetailed("quarzo") }
    rule.waitForIdle()
    until { model.pdfSearch.idle }
    val result = runBlocking { model.searchDetailed("quarzo") }
    assertEquals("p1", result.noteHits.singleOrNull()?.pageId)
    assertFalse(result.incomplete)
  }

  @Test fun trashEndsAnActiveReadBeforePurge() {
    launch()
    rule.runOnIdle { model.manage(listOf("n"), LibraryAction.Trash) }
    until { !model.busy && model.store.inspect("n").info.trashedAt != null && model.searchIndex.indexedCount() == 0 }
    until { model.pdfSearch.idle && "close0" in actions }
    assertFalse("read1" in actions)
    rule.runOnIdle { model.manage(listOf("n"), LibraryAction.Purge) }
    until { !model.busy && model.catalog.notes.isEmpty() }
    go.complete(Unit)
    assertTrue(runBlocking { model.searchDetailed("plutone") }.isEmpty)
  }
}
