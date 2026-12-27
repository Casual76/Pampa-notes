package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.search.NotebookSearchIndex
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.quaderno.editor.rememberFoundNotes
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
  /** What happens while the finger is on the reader. */
  private var meanwhile: () -> Unit = {}
  private val auth = NoteAuthenticator { title, name -> asked += title to name; meanwhile(); answer }
  private val saved = SavedStateHandle()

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
    rule.runOnUiThread { model = QuadernoViewModel(app, saved) }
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
  /** What the next start of the app would find in the search, before any reconciliation: also of the notes which it must not know. */
  private fun written(term: String): Set<String> {
    val copy = File(app.cacheDir, "ricerca").apply { deleteRecursively() }
    File(app.noBackupFilesDir, "quaderno-search").copyRecursively(copy)
    return NotebookSearchIndex(copy).use { index -> index.search(term).noteHits.mapTo(hashSetOf()) { it.noteId } }.also { copy.deleteRecursively() }
  }
  private fun protect(locked: Boolean, vararg ids: String) {
    rule.runOnUiThread { model.manage(ids.toList(), LibraryAction.Protect(locked), auth) }
    ready()
  }
  private fun found(term: String) = runBlocking { model.searchDetailed(term).noteHits.map { it.noteId }.toSet() }

  @Test fun someNotesAreLockedFromTheLibraryWithOneFingerprint() {
    note("a", "Diario", 3)
    note("b", "Lettere", 2)
    note("c", "Ottica", 1)
    launch()
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); found("appunti") == setOf("a", "b", "c") }
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); written("appunti") == setOf("a", "b", "c") }
    choose("Diario", "Lettere")
    tap(text(R.string.qlibrary_more))
    shot("menu")
    tap(many(R.plurals.qlottocb_lock, 2))
    assertEquals(listOf(text(R.string.qlock_prompt_lock) to many(R.plurals.qlottocb_count, 2)), asked)
    assertEquals(setOf("a", "b"), locked())
    assertEquals(many(R.plurals.qlottocb_locked, 2), model.message)
    assertEquals("the search does not know them any more, not even on the disk", setOf("c"), written("appunti"))
    assertEquals(setOf("c"), found("appunti"))
    assertFalse("nothing is open", model.activeLocked)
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
      protect(true, "a")
      protect(false, "b")
      assertEquals("$outcome", setOf("b"), locked())
    }
    answer = NoteAuthOutcome.SUCCESS
    rule.runOnUiThread { model.manage(listOf("b"), LibraryAction.Protect(false)) }
    ready()
    assertEquals("nor when nobody can ask", setOf("b"), locked())
  }

  /** The finger confirms the note which was there, where it was. */
  @Test fun whatChangesUnderTheFingerprintStaysProtected() {
    runBlocking { app.libraryPreferences.updateData { it.copy(folders = it.folders + ("storia" to LibraryFolder("Storia"))) } }
    note("a", "Diario") { copy(locked = true) }
    note("b", "Lettere") { copy(locked = true, folderId = "storia") }
    note("c", "Ottica") { copy(locked = true) }
    launch()
    meanwhile = {
      val changed = store.load("a")
      store.save(changed.copy(pages = listOf(NotePage(text = PageText("Un'altra")))))
      runBlocking { app.libraryPreferences.updateData { it.copy(folders = it.folders + ("storia" to LibraryFolder("Storia", trashedAt = 5L))) } }
    }
    protect(false, "a", "b", "c")
    assertEquals(setOf("a", "b"), locked())
    assertEquals(app.getString(R.string.qn_manage_failed, 2, 3), model.message)
  }

  /** The voice is still outside of the file: it would stay readable next to a protected note. Who believes that all of them are locked
   * must know that one is not. */
  @Test fun aNoteWhichWaitsForItsVoiceIsNotLockedAndItSaysSo() {
    note("a", "Diario")
    note("b", "Lettere")
    note("c", "Ottica")
    launch()
    store.save(store.load("a").copy(draft = CaptureDraft(partId = "voce", title = "Lezione")))
    meanwhile = { store.save(store.load("b").copy(pages = listOf(NotePage(text = PageText("Un'altra"))))) }
    rule.runOnIdle { model.manage(listOf("c"), LibraryAction.Pin(true)) }
    ready()
    protect(true, "a", "b", "c")
    assertEquals(setOf("c"), locked())
    val said = model.message.orEmpty()
    assertTrue(said, app.getString(R.string.qn_manage_failed, 2, 3) in said && app.getString(R.string.qn_record_first, "Diario") in said)
  }

  @Test fun aDiskWhichDoesNotWriteLeavesTheNoteAsItWasAndInTheSearch() {
    note("a", "Diario")
    launch()
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); found("appunti") == setOf("a") }
    assertTrue(directory.setWritable(false))
    try { protect(true, "a") } finally { assertTrue(directory.setWritable(true)) }
    assertTrue(locked().isEmpty())
    assertFalse(model.activeLocked)
    assertEquals(app.getString(R.string.qn_manage_failed, 1, 1), model.message)
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); found("appunti") == setOf("a") }
  }

  /** The first line of a note which has no title yet waits in the saved state for its closing. */
  @Test fun theSavedStateForgetsTheFirstLineToo() {
    note("a", "")
    launch()
    saved["autoTitleNote"] = "a"
    protect(true, "a")
    assertEquals(setOf("a"), locked())
    assertNull(saved.get<String>("autoTitleNote"))
  }

  private fun lessons() {
    runBlocking { app.libraryPreferences.updateData { it.copy(folders = it.folders + mapOf(
      "storia" to LibraryFolder("Storia"), "fisica" to LibraryFolder("Fisica"))) } }
    note("a", "Aperta", 1) { copy(folderId = "storia") }
    for (i in 2..12) note("n$i", "Lezione $i", i) { copy(folderId = if (i % 2 == 0) "fisica" else "storia") }
    note("segreta", "Lezione segreta", 20) { copy(folderId = "fisica", locked = true) }
  }
  private fun shown(title: String) = rule.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty()
  private fun search(term: String) {
    rule.onNode(hasSetTextAction() and hasText(text(R.string.qvoice_move_search)) or (hasSetTextAction() and isFocused())).performTextReplacement(term)
    ready()
  }

  @Test fun anyNoteIsReachedFromTheOpenOne() {
    lessons()
    launch()
    rule.runOnIdle { model.open("a") }
    ready()
    tap(text(R.string.qnav_switch))
    assertFalse("until now only the recent ones", shown("Lezione 12"))
    tap(text(R.string.qlottocb_all))
    // They are read from the disk, and a busy machine takes its time.
    rule.waitUntil(30_000L) { ShadowLooper.idleMainLooper(); shown("Lezione segreta") }
    shot("tutte")
    search("segreta")
    assertFalse("but not found by its name", shown("Lezione segreta"))
    assertTrue(shown(text(R.string.qvoice_move_none)))
    search("fisica")
    assertTrue(shown("Lezione 2"))
    assertFalse(shown("Lezione 3") || shown("Lezione 11"))
    shot("fisica")
    tap("Lezione 2")
    assertEquals("n2", model.session?.noteId)
    assertNull(model.message)
  }

  @Test fun alsoToPutItOnTheSideAndToSendItPages() {
    lessons()
    launch()
    rule.runOnIdle { model.open("a") }
    ready()
    assertTrue(runBlocking { model.referenceAllNotes() }.map { it.id }.let { "a" !in it && "n7" in it && "segreta" in it })
    assertEquals("a protected note does not receive pages", (2..12).map { "n$it" }.toSet(), runBlocking { model.allPageTargets() }.map { it.id }.toSet())
    rule.runOnIdle { model.openReference("n7") }
    ready()
    assertTrue("nor the one which is already there", runBlocking { model.referenceAllNotes() }.none { it.id == "n7" })
  }

  /** The first letter reads all the titles, on the thread of the screen. */
  @Test fun aThousandTitlesAreReadInAMoment() {
    val notes = List(1_000) { NoteInfo(id = "n$it", title = "Lezione $it · Perché la luce è un’onda", folderId = "c${it % 40}") }
    val folders = (0 until 40).associate { "c$it" to "Università › Secondo anno › Corso $it" }
    var query by mutableStateOf("")
    var found = emptyList<NoteInfo>()
    rule.setContent { found = rememberFoundNotes(notes, folders, query, open = true) }
    rule.waitForIdle()
    val start = System.nanoTime()
    query = "perche"
    rule.waitForIdle()
    val ms = (System.nanoTime() - start) / 1_000_000
    println("MILLE TITOLI $ms ms")
    assertEquals(1_000, found.size)
    query = "corso 7"
    rule.waitForIdle()
    assertEquals(25, found.size)
  }

  @Test fun theChoiceStaysOpenWhenTheWindowIsDrawnAgain() {
    lessons()
    rule.runOnUiThread { model = QuadernoViewModel(app, saved) }
    val window = StateRestorationTester(rule)
    window.setContent { QuadernoApp(model, authenticator = auth) }
    ready()
    rule.runOnIdle { model.open("a") }
    ready()
    tap(text(R.string.qnav_switch))
    tap(text(R.string.qlottocb_all))
    window.emulateSavedInstanceStateRestore()
    ready()
    assertTrue(shown("Lezione 12"))
    tap("Lezione 12")
    assertEquals("n12", model.session?.noteId)
    assertFalse("another note, and it is closed", shown("Lezione 11"))
  }
}
