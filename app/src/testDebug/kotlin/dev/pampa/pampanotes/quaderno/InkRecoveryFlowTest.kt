package dev.pampa.pampanotes.quaderno

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.InkRecoveryReport
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.library.LibraryAction
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import dev.pampa.pampanotes.quaderno.diagnostics.QuadernoMetrics
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "it-w840dp-h665dp-mdpi")
class InkRecoveryFlowTest {
  @get:Rule val rule = createComposeRule()
  private val app get() = ApplicationProvider.getApplicationContext<Application>()
  private val library get() = File(app.filesDir, "quaderno")
  private val outside get() = File(app.noBackupFilesDir, "quaderno-ink")
  private val models = ViewModelStore()

  @After fun close() { rule.runOnUiThread { models.clear() } }

  private fun launch(resume: String? = null, wait: Boolean = true): QuadernoViewModel {
    lateinit var model: QuadernoViewModel
    rule.runOnUiThread {
      val state = SavedStateHandle().apply { if (resume != null) set("note", resume) }
      val factory = viewModelFactory { initializer { QuadernoViewModel(app, state) } }
      model = ViewModelProvider(models, factory)[QuadernoViewModel::class.java]
    }
    if (wait) ready(model)
    return model
  }

  private fun ready(model: QuadernoViewModel) {
    rule.waitUntil(15_000L) { ShadowLooper.idleMainLooper(); !model.busy }
  }

  private fun interrupt(folder: String = NoteInfo.ROOT): NotebookDocument = runBlocking {
    if (folder != NoteInfo.ROOT) {
      // The preferences delegate may outlive this ViewModel within the Robolectric worker.
      app.libraryPreferences.updateData {
        it.copy(folders = mapOf(folder to LibraryFolder("Documenti", reconstructed = true)))
      }
    }
    val store = NotebookStore(library)
    assertEquals(InkRecoveryReport(), store.recoverInk(outside) { true })
    val base = store.save(NotebookDocument(info = NoteInfo(title = "Prova", folderId = folder)))
    val session = store.editSession(base, { page, _ -> page }, {})
    val page = session.state.value.page
    val stroke = PenStroke(id = "s", points = InkPoints.Builder().apply { add(100f, 145f, 0) }.buildOwned())
    // Only the PN path fails. Keep the journal available until the real startup path can reconcile it.
    val obstruction = library.resolve("${base.info.id}.pn.next")
    check(obstruction.mkdir())
    val marker = obstruction.resolve("busy")
    check(marker.createNewFile())
    try {
      session.edit(page.copy(strokes = StrokeAppend(page.strokes, stroke)))
      assertFalse(session.flush())
      session.releaseInk()
      assertTrue(outside.walk().any { it.name.endsWith(".head") })
      session.state.value.document.copy(revision = base.revision + 1)
    } finally {
      check(marker.delete())
      check(obstruction.delete())
    }
  }

  @Test fun startupRestoresBeforeCatalogAndOpeningTheLastPage() {
    val expected = interrupt()
    val model = launch(expected.info.id)
    assertEquals(expected, model.session!!.state.value.document)
    assertEquals(expected.revision, model.catalog.revisions.getValue(expected.info.id))
    assertEquals(expected, model.store.load(expected.info.id))
    assertEquals(app.getString(R.string.qn_ink_recovered), model.message)
    assertTrue(outside.walk().none { it.isFile })
  }

  @Test fun aReconstructedFolderDoesNotAuthorizeJournalReplay() {
    val expected = interrupt("parked")
    runBlocking { app.libraryPreferences.updateData { it.copy(folders = mapOf("parked" to
      LibraryFolder("Documenti", reconstructed = true))) } }
    val model = launch()
    assertNull(model.message)
    assertTrue(model.store.load(expected.info.id).pages.single().strokes.isEmpty())
    assertTrue(outside.walk().any { it.name.endsWith(".head") })
  }

  @Test fun startupWithUnavailableStorageStillAllowsNormalSave() {
    outside.writeText("occupied")
    val model = launch()
    assertEquals(app.getString(R.string.qn_ink_unavailable), model.message)
    val stored = model.store.save(NotebookDocument())
    assertEquals(stored, model.store.load(stored.info.id))
    assertEquals("occupied", outside.readText())
  }

  @Test fun newlyClassifiedFolderRecoversBeforeOpeningForEdits() {
    val expected = interrupt("parked")
    val model = launch()
    assertTrue(model.store.waitingForInk(expected.info.id))
    runBlocking { app.libraryPreferences.updateData { it.copy(folders = mapOf("parked" to LibraryFolder("Documenti"))) } }
    rule.runOnUiThread { model.open(expected.info.id) }
    ready(model)
    val session = checkNotNull(model.session)
    assertEquals(expected, session.state.value.document)
    assertFalse(model.store.waitingForInk(expected.info.id))
    assertEquals(app.getString(R.string.qn_ink_recovered), model.message)
    assertTrue(outside.walk().none { it.isFile })
    session.rename("Nuovo")
    assertTrue(runBlocking { session.flush() })
    assertEquals(expected.pages, model.store.load(expected.info.id).pages)
  }

  @Test fun openingAfterOwnerReplacementWaitsForTheOutgoingWriterWithoutBlockingTheMainThread() {
    val disk = NotebookStore(library)
    val note = disk.save(NotebookDocument())
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    lateinit var first: QuadernoViewModel
    rule.runOnUiThread {
      val start = SavedStateHandle().apply { set("note", note.info.id) }
      val factory = viewModelFactory { initializer {
        QuadernoViewModel(app, start, saveNote = { document, files, observer ->
          entered.countDown()
          check(release.await(20, TimeUnit.SECONDS))
          disk.saveObserved(document, files, observer)
        })
      } }
      first = ViewModelProvider(models, factory)[QuadernoViewModel::class.java]
    }
    ready(first)
    val session = checkNotNull(first.session)
    val page = session.state.value.page
    val stroke = PenStroke(id = "prior", points = InkPoints.Builder(1).apply { add(10f, 20f, 0) }.buildOwned())
    val second = try {
      rule.runOnUiThread { session.edit(page.copy(strokes = StrokeAppend(page.strokes, stroke))) }
      assertTrue(entered.await(5, TimeUnit.SECONDS))
      rule.runOnUiThread { models.clear() }
      launch(note.info.id, wait = false).also { next ->
        rule.runOnIdle {
          assertTrue(next.busy)
          assertNull(next.session)
        }
      }
    } finally { release.countDown() }
    ready(second)
    assertEquals(listOf(stroke), second.session!!.state.value.page.strokes)
  }

  @Test fun storageIncludesTheVerifiedPrivateTail() {
    interrupt()
    val measured = runBlocking { QuadernoMetrics.measureStorage(app) }
    val tail = QuadernoMetrics.directoryBytesSafe(outside)
    assertTrue(tail > 0)
    assertEquals(QuadernoMetrics.directoryBytesSafe(library) + tail, measured.storeBytes)
  }

  @Test fun pinAfterFolderReclassificationIncludesTheRecoveredStrokes() {
    val expected = interrupt("parked")
    val model = launch()
    assertTrue(model.store.waitingForInk(expected.info.id))
    runBlocking { app.libraryPreferences.updateData { it.copy(folders = mapOf("parked" to LibraryFolder("Documenti"))) } }
    rule.runOnUiThread { model.manage(listOf(expected.info.id), LibraryAction.Pin(true)) }
    ready(model)
    val pinned = model.store.load(expected.info.id)
    assertTrue(pinned.info.pinned)
    assertEquals(expected.pages, pinned.pages)
    assertFalse(model.store.waitingForInk(expected.info.id))
  }

  @Test fun damagedInkDiscoveredAfterFolderReclassificationStillReportsTheLoss() {
    val expected = interrupt("parked")
    val records = outside.walk().single { it.extension == "records" }
    java.io.RandomAccessFile(records, "rw").use { it.setLength(it.length() - 1L) }
    val model = launch()
    assertTrue(model.store.waitingForInk(expected.info.id))
    runBlocking { app.libraryPreferences.updateData { it.copy(folders = mapOf("parked" to LibraryFolder("Documenti"))) } }
    // The good news about the voice is on the screen. The bad one about the ink comes after it, and is not swallowed.
    rule.runOnUiThread { model.message = "Voce recuperata"; model.open(expected.info.id) }
    ready(model)
    assertTrue(model.session!!.state.value.page.strokes.isEmpty())
    assertEquals("Voce recuperata", model.message)
    // Whatever is said after it, it is still to be read.
    rule.runOnUiThread { model.message = "Tag aggiornati"; model.dismissMessage() }
    assertEquals(app.getString(R.string.qn_ink_interrupted), model.message)
    rule.runOnUiThread { model.dismissMessage() }
    assertNull(model.message)
    assertFalse(model.store.waitingForInk(expected.info.id))
  }

  @Test fun deletingAFolderReconcilesAllPendingStrokesBeforeMovingAnyNote() {
    val expected = interrupt("parked")
    val other = NotebookStore(library).save(NotebookDocument(info = NoteInfo(folderId = "parked")))
    val model = launch()
    runBlocking { app.libraryPreferences.updateData { it.copy(folders = mapOf("parked" to LibraryFolder("Documenti"))) } }
    rule.runOnUiThread { model.deleteFolder("parked") }
    ready(model)
    val archived = model.store.load(expected.info.id)
    assertNotNull(archived.info.trashedAt)
    assertEquals(archived.info.trashedAt, model.store.load(other.info.id).info.trashedAt)
    assertEquals(expected.pages, archived.pages)
    assertTrue(runBlocking { app.notebookFolders().inTrash("parked") })
  }

  @Test fun aTemporarilyUnavailableNoteDoesNotBlockRenamingAnUnrelatedTag() {
    val expected = interrupt()
    val other = NotebookStore(library).save(NotebookDocument(info = NoteInfo(tags = setOf("Prima"))))
    val records = outside.walk().single { it.extension == "records" }
    val hidden = records.resolveSibling("missing")
    check(records.renameTo(hidden))
    try {
      val model = launch()
      assertTrue(model.store.waitingForInk(expected.info.id))
      rule.runOnUiThread { model.dismissMessage(); model.renameTagGlobally("Prima", "Dopo") }
      ready(model)
      assertEquals(setOf("Dopo"), model.store.load(other.info.id).info.tags)
      assertTrue(model.store.waitingForInk(expected.info.id))
    } finally { check(hidden.renameTo(records)) }
  }

  @Test fun ariaResultAlsoReconcilesBeforeHandingTheNoteToTheEditor() {
    val expected = interrupt("parked")
    val model = launch()
    runBlocking { app.libraryPreferences.updateData { it.copy(folders = mapOf("parked" to LibraryFolder("Documenti"))) } }
    rule.runOnUiThread {
      model.aria.show(emptyList())
      model.aria.search(expected.info.title)
    }
    rule.waitUntil(15_000L) {
      ShadowLooper.idleMainLooper()
      model.aria.state.value?.results?.any { it.id == expected.info.id } == true
    }
    rule.runOnUiThread { model.openAriaResult(expected.info.id) }
    ready(model)
    assertEquals(expected, model.session!!.state.value.document)
    assertFalse(model.store.waitingForInk(expected.info.id))
  }

  @Test fun divergentStrokesWaitForAnExplicitCopyAndTheOpenNoteIsUntouched() {
    val expected = interrupt()
    val disk = NotebookStore(library)
    val old = disk.load(expected.info.id)
    val other = disk.save(old.copy(info = old.info.copy(title = "Variante")))
    val model = launch(other.info.id)
    assertEquals(other, model.session!!.state.value.document)
    assertEquals(1, model.store.list().size)
    assertNotNull(model.separateInk)
    rule.setContent { QuadernoApp(model) }
    rule.onNodeWithText(app.getString(R.string.qn_ink_copy_prompt)).assertIsDisplayed()
    rule.onNodeWithText(app.getString(R.string.qn_ink_copy_later)).performClick()
    rule.waitForIdle()
    assertNull(model.separateInk)
    assertTrue(outside.walk().any { it.name.endsWith(".head") })
    assertEquals("a backup says that this ink is not in it", setOf(other.info.id), model.store.notesWithWaitingInk())
    rule.runOnUiThread { model.close() }
    ready(model)
    rule.runOnUiThread { model.open(other.info.id) }
    ready(model)
    rule.onNodeWithText(app.getString(R.string.qn_ink_copy_save)).performClick()
    ready(model)
    // A confirmation: it is said, and nobody has to answer it.
    assertNull(model.message)
    rule.waitUntil(15_000L) { rule.onAllNodesWithText(app.getString(R.string.qn_ink_copy_done)).fetchSemanticsNodes().isNotEmpty() }
    assertTrue(model.store.notesWithWaitingInk().isEmpty())
    assertNull(model.separateInk)
    assertEquals(other, model.session!!.state.value.document)
    assertEquals(other, model.store.load(other.info.id))
    val recovered = model.store.load(model.store.list().single { it.id != other.info.id }.id)
    assertEquals(app.getString(R.string.qn_ink_copy_title), recovered.info.title)
    assertEquals(expected.pages.single().strokes.single().points, recovered.pages.single().strokes.single().points)
    assertTrue(outside.walk().none { it.isFile })
  }
}
