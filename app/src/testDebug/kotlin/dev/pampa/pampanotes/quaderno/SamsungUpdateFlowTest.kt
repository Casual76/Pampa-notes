package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.conversion.SamsungImport
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.samsungTargets
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w840dp-h665dp-mdpi")
class SamsungUpdateFlowTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val key = newId()
  private lateinit var model: QuadernoViewModel

  private fun ready(error: String? = null) {
    rule.waitUntil(15_000L) {
      ShadowLooper.idleMainLooper()
      !model.busy && model.session?.state?.value?.save != SaveState.SAVING
    }
    rule.waitForIdle()
    assertEquals(error, model.message)
  }

  private fun select(words: String, page: String = key) {
    val file = File.createTempFile("source-", ".sdocx", app.cacheDir)
    try {
      syntheticSamsung(file, page, words)
      rule.runOnIdle { model.choose(Uri.fromFile(file)) }
      ready()
      assertEquals(IncomingKind.SAMSUNG, model.preview?.kind)
    } finally { file.delete() }
  }

  private fun start(text: Boolean = false, large: Boolean = false): NotebookDocument {
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.setContent {
      if (large) CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) { QuadernoApp(model) }
      else QuadernoApp(model)
    }
    ready()
    select("Onde")
    rule.onNodeWithText("Confronta con una nota").assertDoesNotExist()
    rule.onNodeWithText("Importa copia").performClick()
    ready()
    val note = requireNotNull(model.session)
    val page = note.state.value.page
    rule.runOnIdle {
      note.rename("Fisica")
      val point = InkPoints.Builder().apply { add(10f, 66f, 0) }.build()
      note.edit(if (text) page.copy(text = PageText("Appunti locali"))
        else page.copy(strokes = listOf(PenStroke(points = point))))
    }
    ready()
    rule.runOnIdle { model.close() }
    ready()
    return model.store.load(note.noteId)
  }

  private fun compare() {
    rule.onNodeWithText("Confronta con una nota").performClick()
    ready()
    assertNull(model.samsungReview?.selected)
    val candidate = hasText("Fisica") and hasText("Ultima modifica", substring = true) and hasClickAction()
    rule.onNode(candidate).performClick()
  }

  @Test fun anExplicitComparisonAndConfirmationKeepBothCopiesAndAllLocalInk() {
    val original = start()
    select("Onde e luce")
    val directory = requireNotNull(model.preview).directory
    compare()
    ready()
    assertEquals(original.info, model.samsungReview?.selected)
    assertTrue(requireNotNull(model.samsungReview).canCombine)
    assertEquals(1, model.store.list().size)
    val action = "Crea copia aggiornata"
    rule.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText("Ultima modifica", substring = true)))
      .performScrollToNode(hasText(action))
    rule.onNodeWithText(action).performClick()
    ready()
    assertNull(model.samsungReview)
    assertNull(model.preview)
    assertEquals(2, model.store.list().size)
    assertEquals(original, model.store.load(original.info.id))
    val updated = requireNotNull(model.session).state.value.document
    assertNotEquals(original.info.id, updated.info.id)
    assertEquals("Fisica", updated.info.title)
    assertEquals("Onde e luce", updated.pages.single().text.value)
    val originalInk = original.pages.single().strokes.single()
    val newInk = updated.pages.single().strokes.single()
    assertNotEquals(originalInk.id, newInk.id)
    assertEquals(originalInk.copy(id = newInk.id), newInk)
    rule.waitUntil(5000L) { !directory.exists() }
  }

  @Test fun conflictingWordsDoNotOfferACombinedCopyAndBackLeavesImportPending() {
    val original = start(text = true)
    select("Campo elettrico")
    val pending = requireNotNull(model.preview)
    compare()
    ready()
    assertFalse(requireNotNull(model.samsungReview).canCombine)
    rule.onNodeWithText("Crea copia aggiornata").assertDoesNotExist()
    rule.onNodeWithText("Indietro").performClick()
    ready()
    assertSame(pending, model.preview)
    assertNull(model.samsungReview)
    rule.onNodeWithText("Annulla").performClick()
    ready()
    rule.waitUntil(5000L) { !pending.directory.exists() }
    assertEquals(listOf(original.info), model.store.list())
  }

  @Test fun anUnrelatedPageLeavesTheSelectionAvailableForASeparateImport() {
    val original = start()
    select("Stesso titolo", newId())
    compare()
    ready(app.getString(R.string.qn_samsung_mismatch))
    assertEquals(listOf(original.info), model.store.list())
    assertNull(model.samsungReview)
    assertNotNull(model.preview)
    rule.runOnIdle { model.dismissMessage() }
    ready()
    rule.onNodeWithText("Importa copia").performClick()
    ready()
    assertEquals(2, model.store.list().size)
    assertEquals(original, model.store.load(original.info.id))
  }

  @Test fun aLateChangeRequiresReadingTheCurrentCopyAgain() {
    val original = start()
    select("Nuovo")
    compare()
    ready()
    val earlier = requireNotNull(model.samsungReview)
    val fresh = model.store.save(original.copy(info = original.info.copy(title = "Rinominata")))
    rule.runOnIdle { model.createUpdatedSamsung(earlier) }
    ready(app.getString(R.string.qn_samsung_mismatch))
    assertNull(model.samsungReview)
    assertNotNull(model.preview)
    assertEquals(listOf(fresh.info), model.store.list())
  }

  @Test @Config(qualifiers = "it-w360dp-h520dp-mdpi")
  fun scrollingTheInitialReviewCannotCommitAnIndependentImport() {
    val first = start(large = true)
    select("Onde e luce")
    val pending = requireNotNull(model.preview)
    rule.onNodeWithText("Importa copia").performScrollTo().assertIsDisplayed().performTouchInput {
      down(center)
      moveBy(Offset(0f, -16f))
      up()
    }
    ready()
    assertSame(pending, model.preview)
    assertEquals(listOf(first.info), model.store.list())
  }

  @Test fun changingFolderAccessAfterStagingStopsThePublication() = runBlocking {
    val store = NotebookStore(app.filesDir.resolve("checked"))
    val files = app.cacheDir.resolve("source").also { check(it.mkdir()) }
    fun incoming(words: String) = SamsungImport.prepare(files.resolve("in.sdocx").apply {
      syntheticSamsung(this, key, words)
    }, files)
    val library = app.libraryPreferences
    library.updateData { it.put("personal", LibraryFolder("Appunti")) }
    val first = incoming("Prima")
    val original = store.importSamsung(first.document, "personal") { first.assets.getValue(it.sha256).inputStream() }
    val snapshot = app.notebookFolders()
    val note = store.samsungTargets("personal") { snapshot.classified(it.folderId) }.single()
    val updated = note.compare(incoming("Dopo")) { snapshot.classified(it.folderId) }!!
    updated.stage { snapshot.classified(it.folderId) }.use { pending ->
      library.updateData { it.put("personal", LibraryFolder("Appunti", reconstructed = true)) }
      try {
        app.publishSamsung(pending)
        fail("The folder is no longer classified")
      } catch (_: UnclassifiedFolder) {
        assertEquals(listOf(original.info), store.list())
      }
    }
    assertEquals(original, store.load(original.info.id))
  }
}
