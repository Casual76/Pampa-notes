package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.library.NoteSort
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.quaderno.editor.HIGHLIGHTS
import dev.pampa.pampanotes.quaderno.library.LibraryView
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import dev.pampa.pampanotes.quaderno.library.librarySections
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
import java.io.File
import java.time.ZoneOffset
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

/** Lotto BW · The library and the text bar for every day: a note is born, named and found where one is looking. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [32], application = Application::class, qualifiers = "it-w1280dp-h800dp-land-mdpi")
class LottoBWEverydayTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val directory = File(app.filesDir, "quaderno")
  private val store by lazy { NotebookStore(directory) }
  private lateinit var model: QuadernoViewModel

  @Before fun receivers() {
    org.robolectric.Shadows.shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
  }
  @After fun clean() {
    runBlocking { app.libraryPreferences.updateData { LibraryPreferences() } }
    directory.deleteRecursively()
    app.getSharedPreferences("quaderno.device", Application.MODE_PRIVATE).edit().clear().commit()
  }

  private fun text(id: Int) = app.getString(id)
  /** What the next start of the app will read. */
  private fun kept() = DevicePreferences(app.getSharedPreferences("quaderno.device", Application.MODE_PRIVATE))
  private fun note(id: String, title: String, number: Int = 1, info: NoteInfo.() -> NoteInfo = { this }) = store.save(NotebookDocument(
    info = NoteInfo(id = id, title = title, createdAt = 1_700_000_000_000L + number, updatedAt = 1_700_000_000_000L + number).info(),
    pages = listOf(NotePage(text = PageText("Appunti di $title")))))

  private fun ready(message: Boolean = false) {
    rule.waitUntil(20_000L) { ShadowLooper.idleMainLooper(); !model.busy }
    rule.mainClock.advanceTimeBy(800)
    rule.waitForIdle()
    if (!message) assertNull(model.message)
  }
  private fun launch() {
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.setContent { QuadernoApp(model) }
    ready()
  }
  private fun tap(label: String) {
    rule.onAllNodes((hasContentDescription(label) or hasText(label)) and hasClickAction()).onFirst().performClick()
    ready()
  }
  private fun tap(label: Int) = tap(text(label))
  private fun exists(label: String) = rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()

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

  @Test fun aNewNoteIsBornWhereOneIsLooking() {
    note("a", "Ottica") { copy(tags = setOf("Esame")) }
    launch()
    fun created(from: String): NoteInfo {
      tap(from)
      rule.onAllNodes(hasText(from) and isSelected()).onFirst().assertExists()
      tap(R.string.qlibrary_new_note)
      val info = checkNotNull(model.session).state.value.document.info
      rule.runOnIdle { model.close() }
      ready()
      rule.onAllNodes(hasText(from) and isSelected()).onFirst().assertExists()
      return store.inspect(info.id).info
    }
    val plain = created(text(R.string.qnav_all))
    assertFalse(plain.pinned); assertTrue(plain.tags.isEmpty()); assertEquals(NoteInfo.ROOT, plain.folderId)
    assertTrue(created(text(R.string.qlibrary_favorites)).pinned)
    val tagged = created("Esame")
    assertEquals(setOf("Esame"), tagged.tags)
    assertFalse(tagged.pinned)
  }

  @Test fun theOrderOfAllTheNotesIsRemembered() {
    fun info(id: String, title: String, at: Long) = NoteInfo(id = id, title = title, createdAt = at, updatedAt = at)
    val notes = listOf(info("1", "Beta", 3), info("2", "Alfa", 1), info("3", "Gamma", 2))
    val opened = mapOf("3" to 9L, "2" to 8L)
    fun shown(view: LibraryView, sort: NoteSort?, reversed: Boolean = false) =
      librarySections(view, notes, opened, ZoneOffset.UTC, false, viewSort = sort, viewReversed = reversed).flatMap { it.second }.map { it.title }
    assertEquals(listOf("Gamma", "Alfa", "Beta"), shown(LibraryView.All, null))
    assertEquals(listOf("Beta", "Alfa", "Gamma"), shown(LibraryView.All, null, reversed = true))
    assertEquals(listOf("Alfa", "Beta", "Gamma"), shown(LibraryView.Favorites, NoteSort.TITLE))
    assertEquals(listOf("Beta", "Gamma", "Alfa"), shown(LibraryView.Tag, NoteSort.CREATED))
    assertEquals("the voices stay as they were", listOf("Gamma", "Alfa", "Beta"), shown(LibraryView.Recordings, NoteSort.TITLE))

    note("a", "Beta", 3); note("b", "Alfa", 1); note("c", "Gamma", 2)
    launch()
    tap(R.string.qnav_all)
    tap(R.string.qlibrary_more)
    tap(R.string.qnav_sort)
    assertTrue(exists(text(R.string.qlottobw_sort_opened)))
    shot("ordina")
    tap(R.string.qnav_sort_title)
    assertEquals(NoteSort.TITLE, model.device.viewSort)
    assertEquals(NoteSort.TITLE, kept().viewSort)
    rule.runOnIdle { model.device.chooseViewSort(null, true) }
    assertNull(kept().viewSort)
    assertTrue(kept().viewSortReversed)
  }

  @Test fun aNoteIsRenamedWithoutOpeningIt() {
    val before = note("a", "Senza nome")
    note("b", "Segreta") { copy(locked = true) }
    launch()
    tap(R.string.qnav_all)
    rule.onAllNodesWithText("Senza nome").onFirst().performTouchInput { longClick() }
    ready()
    tap(R.string.qlibrary_more)
    tap(R.string.qlottobw_rename)
    val field = rule.onNode(hasSetTextAction() and hasText("Senza nome"))
    shot("rinomina")
    field.performTextReplacement("  Diffrazione\ndi Bragg ")
    tap(R.string.qlibrary_save)
    rule.waitUntil(10_000) { ShadowLooper.idleMainLooper(); store.inspect("a").info.title == "Diffrazione di Bragg" }
    ready()
    assertTrue(exists("Diffrazione di Bragg"))
    assertEquals(before.pages, store.load("a").pages)
    assertTrue(store.inspect("a").info.updatedAt > before.info.updatedAt)
    // D54 · The name of a protected note is changed only inside of it.
    rule.runOnIdle { model.renameNote("b", "Aperta") }
    ready(message = true)
    assertEquals(text(R.string.qlock_action_blocked), model.message)
    assertEquals("Segreta", store.inspect("b").info.title)
    // The voice of a note which waits to be recovered comes first, and it says so.
    store.save(NotebookDocument(info = NoteInfo(id = "c", title = "Chimica"), draft = CaptureDraft(partId = "voce")))
    rule.runOnIdle { model.dismissMessage(); model.renameNote("c", "Altro") }
    ready(message = true)
    assertEquals(app.getString(R.string.qn_record_first, "Chimica"), model.message)
  }

  private fun words(): NotebookTextView {
    fun find(view: View): NotebookTextView? {
      if (view is NotebookTextView) return view
      if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
      return null
    }
    return checkNotNull(find(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single().window.decorView))
  }

  @Test fun wordsAreHighlightedInTheColourOfTheLastTime() {
    note("a", "Ottica")
    launch()
    rule.runOnIdle { model.open("a") }
    ready()
    tap(R.string.qtools_keyboard)
    fun choose(from: Int, to: Int) { rule.runOnUiThread { words().setSelection(from, to) }; rule.waitForIdle() }
    fun colours() = model.session!!.state.value.page.text.spans.filter { it.style.highlight != null }.map { Triple(it.start, it.end, it.style.highlight) }
    val button = rule.onNodeWithContentDescription(text(R.string.qn_highlight))
    choose(0, 7)
    button.performScrollTo().performClick()
    rule.waitForIdle()
    val (yellow, green) = HIGHLIGHTS.map { it.first }
    assertEquals(listOf(Triple(0, 7, yellow)), colours())
    button.assert(hasStateDescription(text(R.string.qlottobw_yellow)))
    // Held, it asks which: the words are still the ones which were chosen.
    button.performTouchInput { longClick() }
    ready()
    assertTrue(exists(text(R.string.qlottobw_highlight_colors)))
    shot("evidenzia")
    rule.onNodeWithContentDescription(text(R.string.qlottobw_green)).performClick()
    ready()
    assertEquals(listOf(Triple(0, 7, green)), colours())
    assertEquals(green, kept().textHighlight)
    button.assert(hasStateDescription(text(R.string.qlottobw_green)))
    choose(8, 10)
    button.performScrollTo().performClick()
    rule.waitForIdle()
    assertEquals(listOf(Triple(0, 7, green), Triple(8, 10, green)), colours())
    button.performClick()
    rule.waitForIdle()
    assertEquals("a second touch takes it away", listOf(Triple(0, 7, green)), colours())
    rule.runOnUiThread { words().setSelection(8, 10); words().setHighlight(yellow) }
    // Two colours at once, with plain words before them, and they go away together.
    rule.runOnUiThread { words().setSelection(0, 2); words().setHighlight(null) }
    choose(0, 10)
    button.performSemanticsAction(SemanticsActions.OnLongClick)
    ready()
    tap(R.string.qlottobw_highlight_none)
    assertTrue(colours().isEmpty())
    assertEquals("the next one is still green", green, model.device.textHighlight)
  }

  /** While one listens, the page can turn under the colours: they do not follow it. */
  @Test fun theColoursDoNotGoToAnotherPage() {
    store.save(NotebookDocument(info = NoteInfo(id = "a", title = "Libro"), paginated = true,
      pages = List(2) { NotePage(id = "p$it", text = PageText("Pagina numero $it")) }))
    launch()
    rule.runOnIdle { model.open("a") }
    ready()
    tap(R.string.qtools_keyboard)
    rule.runOnUiThread { words().setSelection(0, 6) }
    rule.waitForIdle()
    rule.onNodeWithContentDescription(text(R.string.qn_highlight)).performScrollTo().performTouchInput { longClick() }
    ready()
    assertTrue(exists(text(R.string.qlottobw_highlight_colors)))
    rule.runOnIdle { model.session!!.showPage(1) }
    ready()
    assertFalse(exists(text(R.string.qlottobw_highlight_colors)))
    assertTrue(model.session!!.state.value.document.pages.all { page -> page.text.spans.none { it.style.highlight != null } })
  }

  @Test fun aListBeginsFromItsSigns() {
    store.save(NotebookDocument(info = NoteInfo(id = "a", title = "Spesa"), pages = listOf(NotePage())))
    launch()
    rule.runOnIdle { model.open("a") }
    ready()
    tap(R.string.qtools_keyboard)
    fun page() = model.session!!.state.value.page.text
    val ime = rule.runOnUiThread { checkNotNull(words().onCreateInputConnection(EditorInfo())) }
    fun type(vararg pieces: String) {
      for (piece in pieces) { rule.runOnUiThread { ime.commitText(piece, 1) }; rule.waitForIdle() }
    }
    // Signs which the keyboard is still holding, and on the empty page Undo leaves the cursor after them.
    rule.runOnUiThread { ime.setComposingText("1.", 1); ime.commitText("1. ", 1) }
    rule.waitForIdle()
    assertEquals("", page().value)
    assertEquals(ParagraphList.NUMBERED, page().paragraphs.single().style.list)
    rule.onNodeWithContentDescription(text(R.string.qtools_undo)).performClick()
    rule.waitForIdle()
    assertEquals("1. ", page().value)
    type("kg")
    assertEquals("1. kg", page().value)
    // The sign is confirmed again with its space, all at once.
    rule.runOnUiThread { ime.deleteSurroundingText(5, 0) }
    type("-")
    rule.runOnUiThread { ime.beginBatchEdit(); ime.setComposingRegion(0, 1); ime.commitText("-", 1); ime.commitText(" ", 1); ime.endBatchEdit() }
    rule.waitForIdle()
    assertEquals("", page().value)
    assertEquals(ParagraphList.BULLET, page().paragraphs.single().style.list)
    rule.runOnUiThread { ime.deleteSurroundingText(1, 0) }
    rule.waitForIdle()
    assertTrue(page().paragraphs.isEmpty())
    // Pasted together they are words.
    rule.runOnUiThread { ime.commitText("- ", 1) }
    rule.waitForIdle()
    assertEquals("- ", page().value)
    assertTrue(page().paragraphs.isEmpty())
    rule.runOnUiThread { ime.deleteSurroundingText(2, 0) }
    rule.waitForIdle()
    assertEquals("", page().value)
    fun last() = page().paragraphs.find { it.start == page().value.lastIndexOf('\n') + 1 }?.style?.list
    type("-", " ")
    assertEquals("", page().value)
    assertEquals(ParagraphList.BULLET, page().paragraphs.single().style.list)
    type("Pane", "\n", "Latte")
    assertEquals("Pane\nLatte", page().value)
    assertEquals("Pane\nLatte", rule.runOnUiThread { words().text.toString() })
    assertTrue(page().paragraphs.all { it.style.list == ParagraphList.BULLET })
    shot("elenco")
    // Out of the list with two returns, and then the signs as they are: Undo gives them back.
    type("\n", "\n", "1", ".", " ")
    assertEquals("Pane\nLatte\n", page().value)
    assertEquals(ParagraphList.NUMBERED, last())
    rule.onNodeWithContentDescription(text(R.string.qtools_undo)).performClick()
    rule.waitForIdle()
    assertEquals("Pane\nLatte\n1. ", page().value)
    assertNotEquals(ParagraphList.NUMBERED, last())
    type("kg", " ")
    assertEquals("Pane\nLatte\n1. kg ", page().value)
    // Backspace at the beginning of a line: first its sign goes, then the line joins the one above.
    fun erase() {
      rule.runOnUiThread { ime.beginBatchEdit(); ime.deleteSurroundingText(1, 0); ime.endBatchEdit() }
      rule.waitForIdle()
    }
    rule.runOnUiThread { words().setSelection(5) }
    // The cursor goes somewhere else in the same breath: it is still the sign of that line.
    rule.runOnUiThread { ime.beginBatchEdit(); ime.deleteSurroundingText(1, 0); ime.setSelection(0, 0); ime.endBatchEdit(); words().setSelection(5) }
    rule.waitForIdle()
    assertEquals("Pane\nLatte\n1. kg ", page().value)
    assertEquals(listOf(0), page().paragraphs.map { it.start })
    erase()
    assertEquals("PaneLatte\n1. kg ", page().value)
    rule.runOnUiThread { words().setSelection(0); words().dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL)) }
    rule.waitForIdle()
    assertTrue("on the first line too", page().paragraphs.isEmpty())
    assertEquals("PaneLatte\n1. kg ", page().value)
  }

  @Test fun aHighlightIsLightEnoughForItsWords() {
    fun light(color: Int): Double {
      fun channel(shift: Int) = ((color shr shift and 255) / 255.0).let { if (it <= .03928) it / 12.92 else Math.pow((it + .055) / 1.055, 2.4) }
      return .2126 * channel(16) + .7152 * channel(8) + .0722 * channel(0)
    }
    for ((color, _) in HIGHLIGHTS) assertTrue("${Integer.toHexString(color)}", (light(color) + .05) / .05 >= 7.0)
    assertEquals(HIGHLIGHTS.size, HIGHLIGHTS.distinctBy { it.first }.size)
  }
}
