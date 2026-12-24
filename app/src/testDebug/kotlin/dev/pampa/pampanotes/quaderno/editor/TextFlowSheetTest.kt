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
  private val texts get() = session.state.value.document.pages.map { it.text.value }
  private fun connection(): InputConnection = requireNotNull(sheet().editor.onCreateInputConnection(EditorInfo()))
  private fun press(code: Int, ctrl: Boolean = false) {
    val meta = if (ctrl) KeyEvent.META_CTRL_ON else 0
    for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) sheet().dispatchKeyEvent(KeyEvent(0L, 0L, action, code, 0, meta))
  }
  private fun caret() = sheet().let { Triple(it.page.id, it.editor.selectionStart, it.editor.selectionEnd) }

  @Test fun theLineWhichHasNoRoomGoesOnTheNextPageWithTheKeysWhichAreOnTheirWay() {
    open(page("a", "uno\ndue\ntre"), page("z", "altro"))
    val ime = rule.runOnIdle { connection().also { sheet().editor.setSelection(sheet().editor.length()) } }
    val before = rule.runOnIdle { sheet().visiblePages() }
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
    assertTrue(before.isNotEmpty())
    // One Undo for what was typed after, one for the line which had gone on.
    rule.runOnIdle { press(KeyEvent.KEYCODE_Z, ctrl = true) }
    ready()
    rule.runOnIdle { while (session.state.value.canUndo) press(KeyEvent.KEYCODE_Z, ctrl = true) }
    ready()
    assertEquals(listOf("uno\ndue\ntre", "altro"), texts)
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
    assertEquals(listOf("riga 1\nriga 2\nriga 3", "riga 4\nriga 5\nriga 6", "riga 7\nriga 8"), laid.pages.map { it.text.value })
    assertEquals(listOf(ink), laid.pages[1].strokes)
    assertTrue(laid.pages.all { it.textEnd(app) == null })
    // One which was imported before is not changed by printing it, and comes out whole.
    store.save(note)
    assertEquals(3, runBlocking { NotebookPrint(app, NotebookMedia(app, store)).dryRunPdf(listOf(note)) }.outputPages)
    assertEquals(note.pages, store.load("s").pages)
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
    // Undo is one step more, because the command was one: and nothing starts again by itself.
    rule.runOnIdle { while (session.state.value.canUndo) press(KeyEvent.KEYCODE_Z, ctrl = true) }
    pause()
    assertEquals(listOf("uno\ndue\ntre"), texts)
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
}
