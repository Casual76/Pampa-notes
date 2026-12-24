package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.quaderno.library.LibraryAction
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Lotto CB · What is done on many notes without opening them, and any note reached from the open one. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [32], application = Application::class, qualifiers = "it-w1280dp-h800dp-land-mdpi")
class LottoCBLibraryTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val directory = File(app.filesDir, "quaderno")
  private val store by lazy { NotebookStore(directory) }
  private lateinit var model: QuadernoViewModel
  private var answer = NoteAuthOutcome.SUCCESS
  private val asked = mutableListOf<Pair<String, String?>>()
  private val auth = NoteAuthenticator { title, name -> asked += title to name; answer }

  @Before fun receivers() {
    org.robolectric.Shadows.shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
  }
  @After fun clean() {
    runBlocking { app.libraryPreferences.updateData { LibraryPreferences() } }
    directory.deleteRecursively()
    app.getSharedPreferences("quaderno.device", Application.MODE_PRIVATE).edit().clear().commit()
  }

  private fun text(id: Int) = app.getString(id)
  private fun many(id: Int, n: Int) = app.resources.getQuantityString(id, n, n)
  private fun note(id: String, title: String, number: Int = 1, info: NoteInfo.() -> NoteInfo = { this }) = store.save(NotebookDocument(
    info = NoteInfo(id = id, title = title, createdAt = 1_700_000_000_000L + number, updatedAt = 1_700_000_000_000L + number).info(),
    pages = listOf(NotePage(text = PageText("Appunti di $title")))))
  private fun ready() {
    rule.waitUntil(60_000L) { ShadowLooper.idleMainLooper(); !model.busy }
    rule.mainClock.advanceTimeBy(800)
    rule.waitForIdle()
  }
  private fun launch() {
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.setContent { QuadernoApp(model, authenticator = auth) }
    ready()
  }
  private fun tap(label: String) {
    rule.onAllNodes((hasContentDescription(label) or hasText(label)) and hasClickAction()).onFirst().performClick()
    ready()
  }
  private fun choose(vararg titles: String) {
    rule.onAllNodes(hasText(titles.first()) and hasClickAction()).onFirst().performTouchInput { longClick() }
    ready()
    for (title in titles.drop(1)) tap(title)
  }
  private fun shot(name: String) {
    val folder = System.getenv("QUADERNO_SHOTS") ?: return
    File(folder).mkdirs()
    rule.runOnUiThread {
      val view = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single().window.decorView
      val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
      view.draw(Canvas(image))
      File(folder, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
  }
  private fun locked() = store.catalog().notes.filter { it.locked }.map { it.id }.toSet()
  private fun found(term: String) = runBlocking { model.searchDetailed(term).noteHits.map { it.noteId }.toSet() }

  @Test fun someNotesAreLockedFromTheLibraryWithOneFingerprint() {
    note("a", "Diario", 3)
    note("b", "Lettere", 2)
    note("c", "Ottica", 1)
    launch()
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); found("appunti") == setOf("a", "b", "c") }
    choose("Diario", "Lettere")
    tap(text(R.string.qlibrary_more))
    shot("menu")
    tap(many(R.plurals.qlottocb_lock, 2))
    assertEquals(listOf(text(R.string.qlock_prompt_lock) to many(R.plurals.qlottocb_count, 2)), asked)
    assertEquals(setOf("a", "b"), locked())
    assertEquals(many(R.plurals.qlottocb_locked, 2), model.message)
    assertEquals("the search does not know them any more", setOf("c"), found("appunti"))
    assertEquals("their pages are all there", "Appunti di Diario", store.load("a").pages.single().text.value)
    rule.runOnUiThread { model.dismissMessage() }
    ready()
    shot("bloccate")
    // One of these is locked already: only the other one changes, and it is asked by its name.
    choose("Diario", "Ottica")
    tap(text(R.string.qlibrary_more))
    tap(many(R.plurals.qlottocb_lock, 1))
    assertEquals("Ottica", asked.last().second)
    assertEquals(setOf("a", "b", "c"), locked())
    rule.runOnUiThread { model.dismissMessage() }
    ready()
    choose("Diario", "Lettere", "Ottica")
    tap(text(R.string.qlibrary_more))
    tap(many(R.plurals.qlottocb_unlock, 3))
    assertEquals(3, asked.size)
    assertTrue(locked().isEmpty())
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); found("appunti") == setOf("a", "b", "c") }
  }

  @Test fun withoutTheFingerprintNothingChanges() {
    note("a", "Diario")
    note("b", "Lettere") { copy(locked = true) }
    launch()
    for (outcome in listOf(NoteAuthOutcome.CANCELLED, NoteAuthOutcome.FAILED, NoteAuthOutcome.UNAVAILABLE)) {
      answer = outcome
      rule.runOnUiThread { model.manage(listOf("a"), LibraryAction.Protect(true), auth) }
      ready()
      rule.runOnUiThread { model.manage(listOf("b"), LibraryAction.Protect(false), auth) }
      ready()
      assertEquals("$outcome", setOf("b"), locked())
    }
    answer = NoteAuthOutcome.SUCCESS
    rule.runOnUiThread { model.manage(listOf("b"), LibraryAction.Protect(false)) }
    ready()
    assertEquals("nor when nobody can ask", setOf("b"), locked())
  }

  /** The voice is still outside of the file: it would stay readable next to a protected note. */
  @Test fun aNoteWhichWaitsForItsVoiceIsNotLocked() {
    note("a", "Diario")
    launch()
    store.save(store.load("a").copy(draft = CaptureDraft(partId = "voce", title = "Lezione")))
    note("b", "Lettere")
    rule.runOnUiThread { model.manage(listOf("a"), LibraryAction.Protect(true), auth) }
    ready()
    assertTrue(locked().isEmpty())
    assertEquals(app.getString(R.string.qn_record_first, "Diario"), model.message)
  }

  @Test fun anyNoteIsReachedFromTheOpenOne() {
    runBlocking { app.libraryPreferences.updateData { it.copy(folders = it.folders + mapOf(
      "storia" to LibraryFolder("Storia"), "fisica" to LibraryFolder("Fisica"))) } }
    note("a", "Lezione 1", 1) { copy(folderId = "storia") }
    for (i in 2..12) note("n$i", "Lezione $i", i) { copy(folderId = if (i % 2 == 0) "fisica" else "storia") }
    launch()
    rule.runOnIdle { model.open("a") }
    ready()
    tap(text(R.string.qnav_switch))
    tap(text(R.string.qlottocb_all))
    shot("tutte")
    rule.onNode(hasSetTextAction() and hasText("", substring = true) and hasAnyAncestor(isDialog().not()) and !hasText("Lezione 1")).performTextInput("fisica")
    ready()
    assertTrue(rule.onAllNodesWithText("Lezione 3").fetchSemanticsNodes().isEmpty())
    shot("fisica")
    tap("Lezione 12")
    assertEquals("n12", model.session?.noteId)
    assertNull(model.message)
  }
}
