package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.text.StretchPart
import dev.pampa.pampanotes.core.quaderno.text.continuesText
import dev.pampa.pampanotes.quaderno.NoteAuthOutcome
import dev.pampa.pampanotes.quaderno.NoteAuthenticator
import dev.pampa.pampanotes.quaderno.QuadernoApp
import dev.pampa.pampanotes.quaderno.QuadernoViewModel
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.output.NotebookPrint
import dev.pampa.pampanotes.quaderno.text.textEnd
import dev.pampa.pampanotes.quaderno.text.withFlowingText
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** D79 · Words which are on more pages are chosen and changed as on one. A page of these has three lines. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [32], application = Application::class, qualifiers = "it-w1280dp-h800dp-land-mdpi")
class AcrossPagesTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val store by lazy { NotebookStore(File(app.filesDir, "quaderno")) }
  private lateinit var model: QuadernoViewModel

  @Before fun receivers() {
    val cache = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
    (cache.get(null) as MutableMap<*, *>).clear()
    org.robolectric.Shadows.shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
  }
  private fun sheet(): NotebookSheet {
    fun find(view: View): NotebookSheet? {
      if (view is NotebookSheet) return view
      if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
      return null
    }
    return checkNotNull(find(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single().window.decorView))
  }
  private fun ready() {
    rule.waitUntil(60_000L) { ShadowLooper.idleMainLooper(); !model.busy }
    rule.waitForIdle()
  }
  /** Who writes stops for a moment. */
  private fun pause() {
    rule.runOnUiThread { ShadowLooper.idleMainLooper(600, TimeUnit.MILLISECONDS) }
    rule.waitForIdle()
    ready()
  }
  private fun page(id: String, text: String = "", strokes: List<PenStroke> = emptyList()) =
    NotePage(id = id, height = 240f, text = PageText(text), strokes = strokes)
  private fun open(vararg pages: NotePage, info: NoteInfo = NoteInfo()) {
    store.save(NotebookDocument(info = info.copy(id = "n", title = "Lezione"), paginated = true, pages = pages.toList()))
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.setContent { QuadernoApp(model) }
    ready()
    rule.runOnIdle { if (info.locked) model.open("n", NoteAuthenticator { _, _ -> NoteAuthOutcome.SUCCESS }) else model.open("n") }
    ready()
    rule.onNodeWithContentDescription(app.getString(R.string.qtools_keyboard)).performScrollTo().performClick()
    ready()
  }
  private val session get() = requireNotNull(model.session)
  /** As they are seen: the return which begins the next page has nothing under it. */
  private val List<NotePage>.seen get() = mapIndexed { i, page ->
    if (getOrNull(i + 1)?.continuesText(page) == true) page.text.value.removeSuffix("\n") else page.text.value
  }
  private val texts get() = session.state.value.document.pages.seen
  private fun connection(): InputConnection = requireNotNull(sheet().editor.onCreateInputConnection(EditorInfo()))
  @Suppress("unused")
  private fun press(code: Int, ctrl: Boolean = false) {
    val meta = if (ctrl) KeyEvent.META_CTRL_ON else 0
    for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) sheet().dispatchKeyEvent(KeyEvent(0L, 0L, action, code, 0, meta))
  }
  private fun caret() = sheet().let { Triple(it.page.id, it.editor.selectionStart, it.editor.selectionEnd) }

  private val clip get() = app.getSystemService(android.content.ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString()
  private val whole get() = session.state.value.document.pages.joinToString("") { it.text.value }
  private val across get() = sheet().across
  private fun key(code: Int, meta: Int = 0) {
    rule.runOnIdle { for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) sheet().dispatchKeyEvent(KeyEvent(0L, 0L, action, code, 0, meta)) }
    rule.waitForIdle()
    ready()
  }
  private fun ctrl(code: Int) = key(code, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
  /** As from a real keyboard: Android looks at the key which is held down, and not at what the arrow says. */
  private fun shift(code: Int) {
    val meta = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
    rule.runOnIdle { sheet().dispatchKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, 0, meta)) }
    key(code, meta)
    rule.runOnIdle { sheet().dispatchKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, 0, 0)) }
  }
  /** «uno due tre» on the first page, «quattro cinque sei» on the second one, «sette» on the third. */
  private fun lesson(info: NoteInfo = NoteInfo()) {
    open(page("a", "uno\ndue\ntre\nquattro\ncinque\nsei\nsette"), page("z", "altro"), info = info)
    rule.runOnIdle { assertTrue(sheet().flowText(session, null, setOf("a"))) }
    pause()
    assertEquals(listOf("uno\ndue\ntre", "quattro\ncinque\nsei", "sette", "altro"), texts)
    if (sheet().page.id != "a") rule.runOnIdle { sheet().selectPage(session, null, 0) }
    ready()
  }
  private fun select(start: Int, end: Int = start) { rule.runOnIdle { sheet().editor.setSelection(start, end) }; ready() }
  private fun bold() = session.state.value.document.pages.joinToString("|") { page ->
    page.text.spans.filter { it.style.bold }.joinToString(",") { page.text.value.substring(it.start, it.end).trim('\n') }
  }

  @Test fun twiceCtrlAIsAllTheTextAndItIsCopiedAndCutAsOne() {
    lesson()
    val text = "uno\ndue\ntre\nquattro\ncinque\nsei\nsette"
    select(2)
    ctrl(KeyEvent.KEYCODE_A)
    assertFalse(across.visible)
    ctrl(KeyEvent.KEYCODE_A)
    assertTrue(across.visible)
    assertEquals("it stays on the page where one was", "a", sheet().page.id)
    assertEquals(listOf(0, 1, 2), (0..3).filter { across.partOn(it) != null })
    ctrl(KeyEvent.KEYCODE_C)
    assertEquals(text, clip)
    assertEquals("the other page is another text", text + "altro", whole)
    ctrl(KeyEvent.KEYCODE_X)
    assertEquals("altro", whole)
    assertFalse(across.visible)
    ctrl(KeyEvent.KEYCODE_Z)
    assertEquals(text + "altro", whole)
    // Pasted in the same place, they go on over their pages.
    ctrl(KeyEvent.KEYCODE_Z)
    assertEquals("cut and pasted from a page to the other", text, clip)
  }

  @Test fun shiftAndTheArrowsGoOverThePageAndBack() {
    lesson()
    select(8)
    shift(KeyEvent.KEYCODE_DPAD_DOWN)
    assertTrue(across.visible)
    assertEquals(1, sheet().activeIndex)
    shift(KeyEvent.KEYCODE_DPAD_RIGHT)
    shift(KeyEvent.KEYCODE_DPAD_RIGHT)
    ctrl(KeyEvent.KEYCODE_C)
    assertEquals("tre\nqu", clip)
    ctrl(KeyEvent.KEYCODE_B)
    assertEquals("tre|qu||", bold())
    assertTrue("the same words are still chosen", across.visible)
    pause()
    assertTrue("also after their lines have been put in their place", across.visible)
    ctrl(KeyEvent.KEYCODE_C)
    assertEquals("tre\nqu", clip)
    // Back to where it began, it is a selection of that page.
    shift(KeyEvent.KEYCODE_DPAD_UP)
    assertFalse(across.visible)
    assertEquals(0, sheet().activeIndex)
    // From below upwards, the end which moves is the first one.
    rule.runOnIdle { sheet().selectPage(session, null, 1) }
    ready()
    select(3)
    shift(KeyEvent.KEYCODE_DPAD_UP)
    assertTrue(across.visible)
    ctrl(KeyEvent.KEYCODE_C)
    assertEquals("the caret was after three letters", "\nqua", clip)
    shift(KeyEvent.KEYCODE_DPAD_LEFT)
    ctrl(KeyEvent.KEYCODE_C)
    assertEquals("e\nqua", clip)
    // An arrow alone leaves the caret at that end, and nothing is chosen.
    key(KeyEvent.KEYCODE_DPAD_LEFT)
    assertFalse(across.visible)
    assertEquals(Triple("a", 10, 10), rule.runOnIdle { caret() })
  }

  /** Shift is pressed once, and the arrows many times. */
  @Test fun shiftHeldDownGoesOnOverThePages() {
    lesson()
    select(9)
    val meta = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
    rule.runOnIdle { sheet().dispatchKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, 0, meta)) }
    repeat(2) { key(KeyEvent.KEYCODE_DPAD_DOWN, meta) }
    repeat(3) { key(KeyEvent.KEYCODE_DPAD_RIGHT, meta) }
    rule.runOnIdle { sheet().dispatchKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, 0, 0)) }
    ctrl(KeyEvent.KEYCODE_C)
    assertEquals("re\nquattro\ncinq", clip)
    // Let go, an arrow moves the caret and nothing else.
    key(KeyEvent.KEYCODE_DPAD_RIGHT)
    key(KeyEvent.KEYCODE_DPAD_RIGHT)
    assertFalse(across.visible)
    rule.runOnIdle { assertFalse(sheet().editor.hasSelection()) }
  }

  @Test fun whatIsTypedTakesTheirPlace() {
    lesson()
    select(5)
    repeat(2) { shift(KeyEvent.KEYCODE_DPAD_DOWN) }
    assertTrue(across.visible)
    val end = rule.runOnIdle { caret() }
    assertEquals(sheet().page.id, end.first)
    val chosen = rule.runOnIdle { across.words()!!.value }
    rule.runOnIdle { assertTrue(connection().commitText("X", 1)) }
    pause()
    assertEquals("uno\ndX" + "uno\ndue\ntre\nquattro\ncinque\nsei\nsette".substring(5 + chosen.length) + "altro", whole)
    assertEquals(Triple("a", 6, 6), rule.runOnIdle { caret() })
    // And Delete takes them away without writing anything.
    ctrl(KeyEvent.KEYCODE_A)
    ctrl(KeyEvent.KEYCODE_A)
    if (across.visible) key(KeyEvent.KEYCODE_DEL) else key(KeyEvent.KEYCODE_DEL)
    pause()
    assertEquals("altro", whole)
  }

  private fun all() { ctrl(KeyEvent.KEYCODE_A); ctrl(KeyEvent.KEYCODE_A); assertTrue(across.visible) }
  private val lines = "uno\ndue\ntre\nquattro\ncinque\nsei\nsette"
  private fun copied(clip: android.content.ClipData) = rule.runOnIdle { app.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(clip) }

  @Test fun whatIsPastedTakesTheirPlaceInOneStepOrNothingHappens() {
    lesson()
    all()
    copied(android.content.ClipData.newPlainText("t", ""))
    ctrl(KeyEvent.KEYCODE_V)
    assertTrue("there was nothing to put", across.visible)
    assertEquals(lines + "altro", whole)
    val tall = "<table>" + "<tr><td>a</td><td>b</td></tr>".repeat(20) + "</table>"
    copied(android.content.ClipData.newHtmlText("t", "a\tb\n".repeat(20), tall))
    ctrl(KeyEvent.KEYCODE_V)
    assertTrue("this table has no room on a page", across.visible)
    assertEquals(lines + "altro", whole)
    assertFalse(rule.runOnIdle { sheet().editor.pastePhoto() })
    assertEquals(lines + "altro", whole)
    copied(android.content.ClipData.newPlainText("t", "nuovo"))
    ctrl(KeyEvent.KEYCODE_V)
    assertEquals("nuovoaltro", whole)
    assertEquals(Triple("a", 5, 5), rule.runOnIdle { caret() })
    ctrl(KeyEvent.KEYCODE_Z)
    assertEquals("one step", lines + "altro", whole)
    // As many letters as there were: they are other words, and nothing is chosen any more.
    if (sheet().page.id != "a") rule.runOnIdle { sheet().selectPage(session, null, 0) }
    ready()
    all()
    copied(android.content.ClipData.newPlainText("t", "x".repeat(lines.length)))
    ctrl(KeyEvent.KEYCODE_V)
    assertFalse(across.visible)
    assertEquals("x".repeat(lines.length) + "altro", whole)
  }

  @Test fun aKeyboardErasesThemOnlyWhenItMeansTo() {
    lesson()
    all()
    rule.runOnIdle {
      val keys = connection()
      keys.deleteSurroundingText(0, 0)
      keys.deleteSurroundingTextInCodePoints(0, 0)
      // A caret which goes to the end of the words, and nothing else.
      assertTrue(across.visible)
    }
    assertEquals(lines + "altro", whole)
    // Backspace of a keyboard which knows how many letters are chosen here.
    rule.runOnIdle {
      val keys = connection()
      keys.beginBatchEdit()
      val end = sheet().editor.selectionEnd
      keys.setSelection(end, end)
      keys.deleteSurroundingText(end, 0)
      keys.endBatchEdit()
    }
    pause()
    assertEquals("altro", whole)
    ctrl(KeyEvent.KEYCODE_Z)
    assertEquals(lines + "altro", whole)
    if (sheet().page.id != "a") rule.runOnIdle { sheet().selectPage(session, null, 0) }
    ready()
    all()
    rule.runOnIdle {
      val keys = connection()
      keys.beginBatchEdit()
      keys.setComposingText("a", 1)
      keys.endBatchEdit()
      connection().commitText("ab", 1)
    }
    pause()
    assertEquals("the first letter is there too", "abaltro", whole)
    ctrl(KeyEvent.KEYCODE_Z)
    assertEquals("and with them it is one step", lines + "altro", whole)
  }

  @Test fun whatWasCutFromAProtectedNoteGoesBackOnItsPages() {
    lesson(NoteInfo(locked = true))
    val before = texts
    all()
    ctrl(KeyEvent.KEYCODE_X)
    assertEquals("altro", whole)
    pause()
    rule.runOnUiThread { model.close() }
    ready()
    assertEquals(before, store.load("n").pages.seen)
  }

  @Test fun aPhotoBetweenThemStopsTheKeyboardAndTheyAreStillChosen() {
    lesson()
    val photo = session.state.value.document.pages[1].let { page ->
      page.copy(text = page.text.copy(value = page.text.value.replaceFirst("\n", "\n\n"), figures = listOf(TextFigure(8, 40))))
    }
    rule.runOnIdle { assertNotNull(session.editFrom(session.state.value.document.pages[1], photo)) }
    ready()
    all()
    val before = whole
    rule.runOnIdle {
      val keys = connection()
      keys.beginBatchEdit()
      keys.beginBatchEdit()
      val end = sheet().editor.selectionEnd
      keys.setSelection(end, end)
      keys.endBatchEdit()
      assertTrue("the outer commands go on", across.visible)
      keys.commitText("x", 1)
      keys.endBatchEdit()
    }
    pause()
    assertEquals(before, whole)
    assertTrue(across.visible)
  }

  @Test fun aCaretWhichOnlyMovesLetsThemGo() {
    lesson()
    all()
    rule.runOnIdle {
      val keys = connection()
      keys.beginBatchEdit()
      val end = sheet().editor.selectionEnd
      keys.setSelection(end, end)
      keys.endBatchEdit()
      assertFalse(across.visible)
      // The return which begins the next page has nothing under it: the caret is at the end of the last word.
      assertEquals(sheet().editor.shownEnd, sheet().editor.selectionStart)
      assertFalse(sheet().editor.hasSelection())
    }
    all()
    // Nothing is written where something is chosen: it is erased, as on one page.
    rule.runOnIdle { connection().commitText("", 1) }
    pause()
    assertEquals("altro", whole)
  }

  @Test fun theKeysWhichWriteAndTheOnesWhichDoNot() {
    lesson()
    all()
    val altGr = KeyEvent.META_ALT_ON or KeyEvent.META_ALT_RIGHT_ON
    // A shortcut writes nothing.
    key(KeyEvent.KEYCODE_ALT_RIGHT, altGr)
    assertTrue(across.visible)
    key(KeyEvent.KEYCODE_TAB)
    assertTrue("it moves the lines", across.visible)
    assertEquals(lines + "altro", whole)
    assertEquals(listOf(1), session.state.value.document.pages[1].text.paragraphs.map { it.style.indent }.distinct())
    ctrl(KeyEvent.KEYCODE_DEL)
    assertEquals("altro", whole)
    ctrl(KeyEvent.KEYCODE_Z)
    if (sheet().page.id != "a") rule.runOnIdle { sheet().selectPage(session, null, 0) }
    ready()
    all()
    // Shift and an arrow go on from the end of all the text, wherever one was.
    shift(KeyEvent.KEYCODE_DPAD_LEFT)
    assertTrue(across.visible)
    assertEquals("c", rule.runOnIdle { ('a' + sheet().activeIndex).toString() })
    ctrl(KeyEvent.KEYCODE_C)
    assertEquals(lines.dropLast(1), clip)
    key(KeyEvent.KEYCODE_FORWARD_DEL, KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON)
    assertEquals("ealtro", whole)
    assertEquals(lines.dropLast(1), clip)
  }

  @Test fun theyGoWithThePenAndWhileOneReads() {
    lesson()
    all()
    rule.runOnIdle { sheet().readingOnly = true; assertFalse(sheet().editor.beyond!!.erase()) }
    assertEquals(lines + "altro", whole)
    rule.runOnIdle { sheet().readingOnly = false; sheet().editor.clipboardAllowed = { false }; assertFalse(sheet().editor.beyond!!.erase()) }
    assertEquals("a covered note", lines + "altro", whole)
    rule.runOnIdle { sheet().editor.clipboardAllowed = { true }; sheet().bind(sheet().pages, 0, sheet().tools.copy(selected = EditorTool.PEN), false, true) }
    assertFalse(across.visible)
  }

  @Test fun byTouchTheTwoEndsAreMarkedOnTheirPages() {
    lesson()
    fun menu() = rule.runOnIdle { android.widget.PopupMenu(sheet().context, sheet()).menu.also(across::offer) }
    fun tap(title: Int) = rule.runOnIdle {
      val item = android.widget.PopupMenu(sheet().context, sheet()).menu.also(across::offer).let { all -> (0 until all.size()).map(all::getItem).single { it.title == app.getString(title) } }
      assertTrue(across.chosen(item) {})
    }
    select(4)
    assertEquals("without a word there is nothing to add", 0, menu().size())
    select(4, 7)
    assertEquals(listOf(R.string.qlottock_from_here, R.string.qlottock_all_text).map(app::getString), menu().let { all -> (0 until all.size()).map { all.getItem(it).title.toString() } })
    tap(R.string.qlottock_from_here)
    ready()
    rule.runOnIdle { sheet().selectPage(session, null, 2) }
    ready()
    select(0, 5)
    tap(R.string.qlottock_up_to_here)
    ready()
    assertTrue(across.visible)
    assertEquals(StretchPart(1, 0, 19), across.partOn(1))
    ctrl(KeyEvent.KEYCODE_C)
    assertEquals("due\ntre\nquattro\ncinque\nsei\nsette", clip)
    tapPage()
    assertFalse("a touch elsewhere lets them go", across.visible)
  }
  private fun tapPage() = rule.runOnIdle { sheet().selectPage(session, null, 3) }

  @Test fun aNoteOfOnePageAndAReadOneHaveNothingToAdd() {
    open(page("a", "uno\ndue"), page("z", "altro"))
    ctrl(KeyEvent.KEYCODE_A)
    ctrl(KeyEvent.KEYCODE_A)
    assertFalse(across.visible)
    select(5)
    shift(KeyEvent.KEYCODE_DPAD_DOWN)
    assertFalse(across.visible)
    assertEquals("a", sheet().page.id)
  }
}
