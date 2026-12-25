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
import dev.pampa.pampanotes.core.quaderno.text.continuesText
import dev.pampa.pampanotes.quaderno.QuadernoApp
import dev.pampa.pampanotes.quaderno.QuadernoViewModel
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.output.NotebookPrint
import dev.pampa.pampanotes.quaderno.text.textEnd
import dev.pampa.pampanotes.quaderno.text.withFlowingText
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

/** D78 · What is typed goes from a page to the next as in one text. A page of these has three lines. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [32], application = Application::class, qualifiers = "it-w1280dp-h800dp-land-mdpi")
class TextFlowSheetTest {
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
    rule.runOnIdle { model.open("n") }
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
  private fun press(code: Int, ctrl: Boolean = false) {
    val meta = if (ctrl) KeyEvent.META_CTRL_ON else 0
    for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) sheet().dispatchKeyEvent(KeyEvent(0L, 0L, action, code, 0, meta))
  }
  private fun caret() = sheet().let { Triple(it.page.id, it.editor.selectionStart, it.editor.selectionEnd) }

  @Test fun theLineWhichHasNoRoomGoesOnTheNextPageWithTheKeysWhichAreOnTheirWay() {
    open(page("a", "uno\ndue\ntre"), page("z", "altro"))
    val ime = rule.runOnIdle { connection().also { sheet().editor.setSelection(sheet().editor.length()) } }
    rule.runOnIdle { assertTrue(ime.commitText("\nquat", 1)) }
    ready()
    assertEquals(listOf("uno\ndue\ntre", "quat", "altro"), texts)
    val born = session.state.value.document.pages[1]
    assertTrue(born.continuesText(session.state.value.document.pages[0]))
    // The keyboard had not been told yet that the page is another one: its letters are not lost.
    rule.runOnIdle {
      assertTrue(sheet().editor.isFocused)
      assertTrue(ime.commitText("tro", 1))
      assertEquals(Triple(born.id, 7, 7), caret())
    }
    pause()
    assertEquals(listOf("uno\ndue\ntre", "quattro", "altro"), texts)
    // One Undo for what was typed after, one for the line which had gone on.
    rule.runOnIdle { press(KeyEvent.KEYCODE_Z, ctrl = true) }
    ready()
    assertEquals(listOf("uno\ndue\ntre", "quat", "altro"), texts)
    rule.runOnIdle { press(KeyEvent.KEYCODE_Z, ctrl = true) }
    pause()
    assertEquals(listOf("uno\ndue\ntre", "altro"), texts)
    assertFalse(session.state.value.canUndo)
    assertTrue(session.state.value.canRedo)
    assertEquals("who writes is where they were", Triple("a", 11, 11), rule.runOnIdle { caret() })
    rule.runOnIdle { press(KeyEvent.KEYCODE_X) }
    pause()
    assertEquals(listOf("uno\ndue\ntrex", "altro"), texts)
  }

  @Test fun aWordWhichIsStillBeingComposedWaits() {
    open(page("a", "uno\ndue\ntre"))
    val ime = rule.runOnIdle { connection().also { sheet().editor.setSelection(sheet().editor.length()) } }
    rule.runOnIdle { ime.commitText("\n", 1) }
    ready()
    assertEquals("the page begins with the return", listOf("uno\ndue\ntre", ""), texts)
    rule.runOnIdle { connection().commitText("qua", 1) }
    ready()
    val other = rule.runOnIdle { connection() }
    rule.runOnIdle { other.commitText("\n5\n6", 1) }
    pause()
    assertEquals(listOf("uno\ndue\ntre", "qua\n5\n6"), texts)
    rule.runOnIdle { other.setComposingText("\nsett", 1) }
    pause()
    assertEquals(2, texts.size)
    rule.runOnIdle { other.setComposingText("\nsette", 1); other.finishComposingText() }
    pause()
    assertEquals(listOf("uno\ndue\ntre", "qua\n5\n6", "sette"), texts)
    assertEquals(5, rule.runOnIdle { sheet().editor.selectionStart })
  }

  @Test fun writingAboveMovesTheLinesBelowAndTheOneWhoWritesStays() {
    open(page("a", "uno\ndue\ntre"))
    rule.runOnIdle { sheet().editor.setSelection(11); connection().commitText("\nquattro\ncinque\nsei", 1) }
    pause()
    assertEquals(listOf("uno\ndue\ntre", "quattro\ncinque\nsei"), texts)
    rule.runOnIdle { press(KeyEvent.KEYCODE_DPAD_UP); press(KeyEvent.KEYCODE_DPAD_UP); press(KeyEvent.KEYCODE_DPAD_UP) }
    ready()
    assertEquals("a", rule.runOnIdle { sheet().page.id })
    rule.runOnIdle { sheet().editor.setSelection(3); connection().commitText("\nX", 1) }
    pause()
    assertEquals(listOf("uno\nX\ndue", "tre\nquattro\ncinque", "sei"), texts)
    assertEquals(Triple("a", 5, 5), rule.runOnIdle { caret() })
    // Taken away, the lines come back, and the page which was there only for them goes.
    rule.runOnIdle { press(KeyEvent.KEYCODE_DEL); press(KeyEvent.KEYCODE_DEL) }
    pause()
    assertEquals(listOf("uno\ndue\ntre", "quattro\ncinque\nsei"), texts)
    assertEquals(Triple("a", 3, 3), rule.runOnIdle { caret() })
  }

  @Test fun theKeysGoFromAPageToTheOther() {
    open(page("a", "uno\ndue\ntre"))
    rule.runOnIdle { sheet().editor.setSelection(11); connection().commitText("\nquattro", 1) }
    pause()
    val below = session.state.value.page.id
    rule.runOnIdle {
      sheet().editor.setSelection(0)
      press(KeyEvent.KEYCODE_DPAD_LEFT)
      assertEquals(Triple("a", 11, 11), caret())
      press(KeyEvent.KEYCODE_DPAD_RIGHT)
      assertEquals(Triple(below, 0, 0), caret())
    }
    ready()
    // Backspace joins the two, from the keys and from the keyboard on the screen.
    rule.runOnIdle { press(KeyEvent.KEYCODE_DEL) }
    ready()
    assertEquals(listOf("uno\ndue\ntrequattro"), texts)
    assertEquals(Triple("a", 11, 11), rule.runOnIdle { caret() })
    rule.runOnIdle { press(KeyEvent.KEYCODE_Z, ctrl = true) }
    ready()
    assertEquals(listOf("uno\ndue\ntre", "quattro"), texts)
    rule.runOnIdle {
      session.showPage(1)
    }
    ready()
    rule.runOnIdle { sheet().editor.setSelection(0); assertTrue(connection().deleteSurroundingText(1, 0)) }
    ready()
    assertEquals(listOf("uno\ndue\ntrequattro"), texts)
  }

  @Test fun theTextOfASamsungNoteIsOnItsPagesAndIsPrintedWhole() {
    val body = (1..8).joinToString("\n") { "riga $it" }
    val ink = PenStroke(id = "tratto", points = InkPoints.Builder(2).apply { add(100f, 100f, 0); add(300f, 100f, 9) }.build())
    val note = NotebookDocument(info = NoteInfo(id = "s", conversion = ConversionNotice()), paginated = true,
      pages = listOf(page("a", body), page("b", strokes = listOf(ink))))
    val laid = note.withFlowingText(app)
    assertEquals(listOf("riga 1\nriga 2\nriga 3", "riga 4\nriga 5\nriga 6", "riga 7\nriga 8"), laid.pages.seen)
    assertEquals(listOf(ink), laid.pages[1].strokes)
    assertTrue(laid.pages.all { it.textEnd(app) == null })
    // One which was imported before is not changed by printing it, and comes out whole.
    store.save(note)
    assertEquals(3, runBlocking { NotebookPrint(app, NotebookMedia(app, store)).dryRunPdf(listOf(note)) }.outputPages)
    assertEquals(note.pages, store.load("s").pages)
  }

  /** In Samsung Notes one goes down with the return key to write beside a page of a handout: those lines are not pages of their own. */
  @Test fun emptyLinesDoNotMakePagesAndWordsGoOverAHandout() {
    val pdf = Asset("d".repeat(64), 9, "application/pdf")
    fun note(body: String) = NotebookDocument(info = NoteInfo(conversion = ConversionNotice()), paginated = true,
      pages = listOf(page("a", body), page("b"), page("c")).mapIndexed { i, page -> page.copy(pdf = PdfBackground(pdf, i)) })
    val empty = note("\n".repeat(400))
    assertSame(empty, empty.withFlowingText(app))
    val laid = note("uno" + "\n".repeat(4) + "due" + "\n".repeat(400)).withFlowingText(app)
    assertEquals(listOf("a", "b", "c"), laid.pages.map { it.id })
    assertEquals(listOf("uno", "due", ""), laid.pages.map { it.text.value.trim() })
  }

  /** Not everything which is in the text was typed: a table, a photo, or a page which is turned. */
  @Test fun whatACommandPutsInTheTextGoesOnToo() {
    open(page("a", "uno\ndue\ntre"))
    rule.runOnIdle {
      val page = session.state.value.page
      val text = dev.pampa.pampanotes.core.quaderno.text.PageTextEditor(page.text).apply { select(3); replace(3, 3, "\nX\nY") }.page
      session.edit(page.copy(text = text))
    }
    pause()
    assertEquals(listOf("uno\nX\nY", "due\ntre"), texts)
    // The command was one, and so is its Undo: from there nothing starts again by itself.
    rule.runOnIdle { press(KeyEvent.KEYCODE_Z, ctrl = true) }
    pause()
    assertEquals(listOf("uno\ndue\ntre"), texts)
    assertTrue(session.state.value.canRedo)
    rule.runOnIdle { press(KeyEvent.KEYCODE_Y, ctrl = true) }
    pause()
    assertEquals(listOf("uno\nX\nY", "due\ntre"), texts)
    rule.runOnIdle { press(KeyEvent.KEYCODE_Z, ctrl = true) }
    pause()
    rule.runOnIdle { assertTrue(session.rotatePage()) }
    pause()
    assertEquals("uno\ndue\ntre", texts.joinToString("\n"))
    assertTrue(session.state.value.document.pages.all { it.textEnd(app) == null })
  }

  @Test fun aLongTextGoesOnForAllItsPagesAtOnce() {
    open(page("a"))
    val body = (1..40).joinToString("\n") { "riga $it" }
    rule.runOnIdle { connection().commitText(body, 1) }
    pause()
    assertEquals(14, texts.size)
    assertEquals(body, texts.joinToString("\n"))
    assertEquals(13, session.state.value.index)
    rule.runOnIdle { press(KeyEvent.KEYCODE_Z, ctrl = true) }
    ready()
    assertEquals(listOf(""), texts)
  }

  /** Two Undo in one breath, before the screen has seen the letter between them. */
  @Test fun goingBackTwiceDoesNotBeginAgain() {
    open(page("a", "a\nb\nc\nd"))
    rule.runOnIdle { assertTrue(sheet().flowText(session, null, setOf("a"))) }
    pause()
    assertEquals(listOf("a\nb\nc", "d"), texts)
    rule.runOnIdle {
      sheet().selectPage(session, null, 0)
      sheet().editor.setSelection(0)
      connection().commitText("x", 1)
      press(KeyEvent.KEYCODE_Z, ctrl = true)
      press(KeyEvent.KEYCODE_Z, ctrl = true)
    }
    pause()
    assertEquals(listOf("a\nb\nc\nd"), texts)
    assertTrue(session.state.value.canRedo)
  }

  /** Under the last line there is the margin: who touches it goes on with that line, and not with the first one of the next page. */
  @Test fun theMarginAtTheBottomIsOfTheLastLine() {
    open(page("a", "uno\ndue\ntre"))
    rule.runOnIdle { sheet().editor.setSelection(11); connection().commitText("\nquattro", 1) }
    pause()
    rule.runOnIdle { sheet().selectPage(session, null, 0) }
    ready()
    rule.runOnIdle {
      val field = sheet().editor
      assertEquals("uno\ndue\ntre\n", field.text.toString())
      field.setSelection(field.length())
      assertEquals(11, field.selectionEnd)
      connection().commitText("!", 1)
      // The lines are still where they were, and the page is not longer than its paper.
      press(KeyEvent.KEYCODE_DPAD_DOWN)
      assertNotEquals("a", sheet().page.id)
      press(KeyEvent.KEYCODE_DPAD_UP)
      assertEquals("a", sheet().page.id)
      assertTrue(sheet().editor.selectionEnd in 8..12)
    }
    pause()
    assertEquals(listOf("uno\ndue\ntre!", "quattro"), texts)
  }

  /** A correction which counted on the page of before is not made on another word. */
  @Test fun aPlaceOfThePageBeforeIsNotAPlaceOfThisOne() {
    open(page("a", "a\nb\nc"))
    val ime = rule.runOnIdle { connection().also { sheet().editor.setSelection(5) } }
    rule.runOnIdle { ime.commitText("\nquattro", 1) }
    rule.runOnIdle {
      sheet().flowText()
      assertEquals(listOf("a\nb\nc", "quattro"), texts)
      // «a» with its capital, on the page of before: here it would be another word, and it is not done at all.
      assertFalse(ime.setSelection(0, 1))
      assertFalse(ime.commitText("A", 1))
      // The letter after it is only a letter.
      assertTrue(ime.commitText("!", 1))
    }
    pause()
    assertEquals(listOf("a\nb\nc", "quattro!"), texts)
    // The one which the keyboard is given afterwards can go where it wants.
    rule.runOnIdle { connection().run { setSelection(0, 1); commitText("Q", 1) } }
    pause()
    assertEquals(listOf("a\nb\nc", "Quattro!"), texts)
  }

  @Test fun theKeyboardErasesBetweenTwoPagesAlsoInTheMiddleOfItsCommands() {
    open(page("a", "uno\ndue\ntre"))
    rule.runOnIdle { sheet().editor.setSelection(11); connection().commitText("\nquattro", 1) }
    pause()
    rule.runOnIdle {
      sheet().editor.setSelection(0)
      connection().run { beginBatchEdit(); deleteSurroundingText(1, 0); endBatchEdit() }
    }
    ready()
    assertEquals(listOf("uno\ndue\ntrequattro"), texts)
    rule.runOnIdle { press(KeyEvent.KEYCODE_Z, ctrl = true) }
    ready()
    assertEquals(listOf("uno\ndue\ntre", "quattro"), texts)
    // Forward, from the end of what is seen of the page above: its return is the letter which goes.
    rule.runOnIdle { sheet().selectPage(session, null, 0) }
    ready()
    rule.runOnIdle { sheet().editor.setSelection(11); assertTrue(connection().deleteSurroundingText(0, 1)) }
    pause()
    assertEquals(listOf("uno\ndue\ntrequattro"), texts)
  }

  /** The keyboard takes a letter away and writes another one in one breath: they are done in their order. */
  @Test fun backspaceAndALetterTogetherAreDoneInTheirOrder() {
    open(page("a", "uno\ndue\ntre"))
    rule.runOnIdle { sheet().editor.setSelection(11); connection().commitText("\nquattro", 1) }
    pause()
    rule.runOnIdle {
      sheet().editor.setSelection(0)
      connection().run { beginBatchEdit(); deleteSurroundingText(1, 0); commitText("X", 1); endBatchEdit() }
    }
    pause()
    assertEquals(listOf("uno\ndue\ntreXquattro"), texts)
    assertEquals(Triple("a", 12, 12), rule.runOnIdle { caret() })
  }

  /** The last page of a text can have room left: an empty line there is a line, also with a page after it. */
  @Test fun anEmptyLineWithRoomForItIsALine() {
    open(page("a", "a\nb\nc\nd"), page("b"))
    rule.runOnIdle { assertTrue(sheet().flowText(session, null, setOf("a"))) }
    pause()
    assertEquals(listOf("a\nb\nc", "d"), texts)
    rule.runOnIdle {
      sheet().selectPage(session, null, 0)
      sheet().editor.setSelection(2, 6)
      connection().commitText("", 1)
    }
    pause()
    assertEquals(listOf("a\nd", ""), texts)
    rule.runOnIdle { sheet().editor.setSelection(3); connection().commitText("\n", 1) }
    pause()
    pause()
    // Who touches it later finds it too, and does not end up on the line above.
    rule.runOnIdle {
      sheet().editor.setSelection(0)
      sheet().editor.setSelection(4)
      assertEquals(Triple("a", 4, 4), caret())
      sheet().editor.toggleBold()
      connection().commitText("X", 1)
    }
    pause()
    pause()
    assertEquals("a\nd\nX", texts.first())
  }

  /** «una frase» with «una» at the end of a page and «frase» on the next: it is found, only marked, and replaced as in one text. */
  @Test fun wordsWhichEndOnTheNextPageAreFoundAndReplaced() {
    val sentence = (1..60).joinToString(" ") { "parola$it" }
    open(page("a", "uno\ndue\n$sentence"))
    rule.runOnIdle { assertTrue(sheet().flowText(session, null, setOf("a"))) }
    pause()
    val before = session.state.value.document.pages.map { it.text.value }
    assertTrue(before.size > 1)
    val last = before[0].trimEnd().substringAfterLast(' ')
    val first = before[1].substringBefore(' ')
    fun find(query: String?, count: String) {
      rule.onNodeWithContentDescription(app.getString(R.string.qn_options)).performClick()
      rule.onNodeWithText(app.getString(R.string.qn_find)).performScrollTo().performClick()
      if (query != null) rule.onAllNodes(hasSetTextAction()).onLast().performTextReplacement(query)
      rule.waitUntil(20_000) { rule.onAllNodesWithText(count).fetchSemanticsNodes().isNotEmpty() }
    }
    val one = app.getString(R.string.qn_find_count, 1, 1, 1)
    find("$last $first", one)
    rule.onNodeWithText(app.getString(R.string.qn_find_show)).performScrollTo().performClick()
    ready()
    rule.runOnIdle {
      val start = before[0].lastIndexOf(last)
      assertEquals(Triple("a", start, start), caret())
      assertTrue(sheet().readingMark.visible)
      // What the next key writes goes before them.
      connection().commitText("X", 1)
    }
    pause()
    assertEquals(before.joinToString("").replaceFirst("$last $first", "X$last $first"), texts.joinToString(""))
    rule.runOnIdle { press(KeyEvent.KEYCODE_Z, ctrl = true) }
    pause()
    assertEquals(before, session.state.value.document.pages.map { it.text.value })
    find(null, one)
    rule.onAllNodes(hasSetTextAction()).onLast().performScrollTo().performTextReplacement("ponte")
    rule.onNodeWithText(app.getString(R.string.qn_find_replace)).performScrollTo().performClick()
    rule.waitUntil(20_000) { ShadowLooper.idleMainLooper(); "ponte" in texts.joinToString("") }
    // The sheet is told of the change first, and then its lines go where they have room.
    pause()
    pause()
    val now = session.state.value.document.pages
    assertEquals(before.joinToString("").replaceFirst("$last $first", "ponte"), now.joinToString("") { it.text.value })
    // And every page is full again: the words of the next one have come back where there is room.
    now.zipWithNext().forEach { (above, below) -> assertTrue(below.continuesText(above)) }
    assertEquals(now.map { it.text.value }, session.state.value.document.withFlowingText(app).pages.map { it.text.value })
  }

  /** A sentence in a list which goes on in the next page has no sign there which could be taken away. */
  @Test fun backspaceInTheMiddleOfAnItemTakesALetter() {
    open(page("a", "uno\ndue"))
    val long = "parola".repeat(30)
    rule.runOnIdle {
      sheet().editor.setSelection(7)
      connection().commitText("\n$long", 1)
      sheet().editor.toggleList(ParagraphList.NUMBERED)
    }
    pause()
    assertEquals(2, texts.size)
    assertEquals(long, texts.joinToString("").removePrefix("uno\ndue\n"))
    val last = session.state.value.document.pages.last().id
    rule.runOnIdle { if (sheet().page.id != last) sheet().selectPage(session, null, 1) }
    ready()
    rule.runOnIdle { sheet().editor.setSelection(0); press(KeyEvent.KEYCODE_DEL) }
    pause()
    val now = session.state.value.document.pages
    assertEquals(long.length - 1, texts.joinToString("").removePrefix("uno\ndue\n").length)
    assertTrue(now.all { page -> page.text.paragraphs.any { it.style.list == ParagraphList.NUMBERED } })
  }

  /** Who writes in bold goes on in bold on the page which has just begun. */
  @Test fun theNextPageBeginsAsOneWasWriting() {
    open(page("a", "uno\ndue\ntre"))
    rule.runOnIdle {
      sheet().editor.setSelection(11)
      sheet().editor.toggleBold()
      connection().commitText("!", 1)
      connection().commitText("\n", 1)
    }
    ready()
    assertEquals(listOf("uno\ndue\ntre!", ""), texts)
    rule.runOnIdle { connection().commitText("q", 1) }
    pause()
    assertEquals(listOf(TextSpan(0, 1, TextStyle(bold = true))), session.state.value.page.text.spans)
  }

  /** The table which is being filled goes to the next page with its line, and its sheet stays open. */
  @Test fun anOpenTableCanChangePage() {
    val table = TextTable(id = "conti", offset = 6, rows = listOf(listOf("42")))
    open(page("a").copy(text = PageText("Totale\n", tables = listOf(table))))
    rule.runOnIdle { sheet().onEditTable("a", "conti") }
    ready()
    val title = app.getString(R.string.qn6_table_edit_title)
    rule.onNodeWithText(title).assertExists()
    rule.runOnIdle {
      val page = session.state.value.page
      session.edit(page.copy(text = dev.pampa.pampanotes.core.quaderno.text.PageTextEditor(page.text).apply { replace(0, 0, "uno\ndue\n") }.page))
    }
    pause()
    val pages = session.state.value.document.pages
    assertEquals(listOf(emptyList(), listOf("conti")), pages.map { page -> page.text.tables.map { it.id } })
    rule.onNodeWithText(title).assertExists()
    assertNull(model.message)
  }

  @Test fun aVeryLongTextIsLaidOutAside() {
    open(page("a"))
    val body = (1..2_500).joinToString("\n") { "riga $it" }
    assertTrue(body.length > 20_000)
    rule.runOnIdle { connection().commitText(body, 1) }
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS); texts.size > 1 }
    ready()
    assertEquals(834, texts.size)
    assertEquals(body, session.state.value.document.pages.joinToString("") { it.text.value })
    assertEquals(833, session.state.value.index)
    rule.runOnIdle { press(KeyEvent.KEYCODE_Z, ctrl = true) }
    ready()
    assertEquals(listOf(""), texts)
  }

  /** While a long text is being laid out one can go back, or go on writing: the answer of before is not for now. */
  @Test fun whatWasBeingLaidOutDoesNotUndoAnUndo() {
    val body = (1..2_500).joinToString("\n") { "riga $it" }
    open(page("a", body))
    rule.runOnIdle {
      sheet().editor.setSelection(0)
      connection().commitText("x", 1)
      ShadowLooper.idleMainLooper(450, TimeUnit.MILLISECONDS)
      press(KeyEvent.KEYCODE_Z, ctrl = true)
    }
    repeat(6) { pause() }
    assertEquals(listOf(body), texts)
    assertTrue(session.state.value.canRedo)
    // The same when a word is still being composed: it is not cut in two places.
    rule.runOnIdle {
      sheet().editor.setSelection(sheet().editor.length())
      connection().commitText("\nfine", 1)
      ShadowLooper.idleMainLooper(450, TimeUnit.MILLISECONDS)
      connection().setComposingText(" della", 1)
    }
    repeat(4) { pause() }
    assertEquals(1, texts.size)
    rule.runOnIdle { connection().commitText(" della lezione", 1) }
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS); texts.size > 1 }
    pause()
    assertEquals("$body\nfine della lezione", session.state.value.document.pages.joinToString("") { it.text.value })
    assertTrue(texts.last().endsWith("fine della lezione"))
  }

  /** Closed at once, a long text is on its pages when the note is opened again. */
  @Test fun closingDoesNotLeaveTheLinesOutOfThePage() {
    open(page("a"))
    rule.runOnIdle {
      connection().commitText((1..2_500).joinToString("\n") { "riga $it" }, 1)
      ShadowLooper.idleMainLooper(450, TimeUnit.MILLISECONDS)
      model.close()
    }
    ready()
    assertNull(model.session)
    assertEquals(834, store.load("n").pages.size)
  }

  @Test fun aSentenceQuotedOnTwoPagesIsStillAQuotationAfterBackspace() {
    open(page("a", "uno\ndue"))
    val long = "parola".repeat(30)
    rule.runOnIdle {
      sheet().editor.setSelection(7)
      connection().commitText("\n$long", 1)
      sheet().editor.toggleQuote()
    }
    pause()
    rule.runOnIdle { if (session.state.value.index == 0) sheet().selectPage(session, null, 1) }
    ready()
    rule.runOnIdle { sheet().editor.setSelection(0); connection().run { beginBatchEdit(); repeat(2) { deleteSurroundingText(1, 0) }; endBatchEdit() } }
    pause()
    val pages = session.state.value.document.pages
    assertEquals(long.length - 2, pages.joinToString("") { it.text.value }.removePrefix("uno\ndue\n").length)
    assertTrue(pages.all { page -> page.text.paragraphs.any { it.style.quote } })
  }

  /** A return in the middle of a word which goes on below: who writes goes there, although no letter has moved. */
  @Test fun aReturnAtTheEndOfAFullPageGoesToTheNextOne() {
    open(page("a", "uno\ndue"))
    rule.runOnIdle { sheet().editor.setSelection(7); connection().commitText("\n" + "parola".repeat(30), 1) }
    pause()
    rule.runOnIdle { sheet().selectPage(session, null, 0) }
    ready()
    val below = session.state.value.document.pages[1]
    rule.runOnIdle { sheet().editor.setSelection(sheet().editor.length()); connection().commitText("\n", 1) }
    pause()
    assertEquals(below.text, session.state.value.document.pages[1].text)
    assertEquals(Triple(below.id, 0, 0), rule.runOnIdle { caret() })
  }

  /** The paper stays as large as it was, one page under the other and one page at a time. */
  @Test fun goingOnKeepsTheZoomAndTheCaretInSight() = zoomed(book = false)

  @Test fun goingOnKeepsTheZoomInABookToo() = zoomed(book = true)

  private fun zoomed(book: Boolean) {
    val note = NotebookDocument(info = NoteInfo(id = "n"), paginated = true, pages = listOf(page("a", "uno\ndue\ntre")))
    val session = dev.pampa.pampanotes.core.quaderno.editing.NotebookSession(note) { saved, _ -> saved.copy(revision = saved.revision + 1) }
    val tools = dev.pampa.pampanotes.quaderno.tools.NotebookTools(selected = dev.pampa.pampanotes.quaderno.tools.EditorTool.TEXT)
    val sheet = NotebookSheet(app).apply {
      wet.surfaceFactory = { _, _ -> null }
      noteId = "n"
      pageCursor = PageCursor()
      commitPage = { old, next -> session.editFrom(old, next, editor.inputBatch) }
      onFlowText = { written, _ -> flowText(session, null, written) }
      bind(note.pages, 0, tools, false, true, horizontalPaging = book)
    }
    fun layout() {
      sheet.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY))
      sheet.layout(0, 0, 1080, 300)
      ShadowLooper.idleMainLooper()
    }
    layout()
    sheet.zoomStep(2.0)
    layout()
    val zoom = sheet.transform!!.zoom
    assertEquals(2.0, zoom, .01)
    sheet.editor.requestFocus()
    sheet.editor.setSelection(11)
    layout()
    val ime = requireNotNull(sheet.editor.onCreateInputConnection(EditorInfo()))
    for (word in listOf("\nquattro", "\ncinque", "\nsei", "\nsette")) {
      ime.commitText(word, 1)
      sheet.flowText()
      layout()
    }
    assertEquals(3, session.state.value.document.pages.size)
    assertEquals(zoom, sheet.transform!!.zoom, .01)
    val view = sheet.transform!!
    val slot = checkNotNull(sheet.strip.slotById(sheet.page.id))
    val top = view.origin.y + (slot.top + sheet.editor.cursorRect()!!.top * slot.scale) * view.scale
    assertTrue("$top", top in 0.0..300.0)
  }
}
