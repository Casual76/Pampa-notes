package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.ReadingPositions
import dev.pampa.pampanotes.quaderno.QuadernoApp
import dev.pampa.pampanotes.quaderno.QuadernoViewModel
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1220dp-h780dp-land-mdpi")
class HistoryDispatchTest {
  @get:Rule val rule = createComposeRule()
  private val app get() = ApplicationProvider.getApplicationContext<Application>()
  private val models = ViewModelStore()
  private lateinit var model: QuadernoViewModel

  @After fun close() {
    rule.runOnUiThread { models.clear() }
    runBlocking { app.libraryPreferences.updateData { LibraryPreferences() } }
  }

  private fun ready() {
    rule.waitUntil(20_000L) {
      ShadowLooper.idleMainLooper()
      !model.busy
    }
    rule.waitForIdle()
    assertNull(model.message)
  }

  private fun sheet(): NotebookSheet {
    fun find(view: View): NotebookSheet? {
      if (view is NotebookSheet) return view
      if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
      return null
    }
    return checkNotNull(find(ActivityLifecycleMonitorRegistry.getInstance()
      .getActivitiesInStage(Stage.RESUMED).single().window.decorView))
  }

  private fun open(crossPage: Boolean = false, initial: String = "a") {
    val first = NotePage(id = "a", text = PageText(initial))
    val doc = NotebookDocument(info = NoteInfo(id = "n", title = "Lezione"), paginated = true,
      pages = listOf(first, NotePage(id = "b")))
    val store = NotebookStore(File(app.filesDir, "quaderno"))
    if (crossPage) {
      val (part, wav) = lessonAudio(File(app.cacheDir, "cross-page"))
      val line = PenStroke(id = "line", points = InkPoints.Builder().apply {
        add(100f, 220f, 0)
        add(500f, 220f, 400)
      }.build())
      val text = PageText("alpha", spans = listOf(TextSpan(1, 3, TextStyle(italic = true))),
        anchors = listOf(TextAnchor(1, 3, AudioAnchor("part", 100))))
      store.save(doc.copy(
        pages = listOf(first.copy(text = text, strokes = listOf(line)), NotePage(id = "b", text = PageText("beta"))),
        recordings = listOf(Recording("voice", parts = listOf(part))),
      ), mapOf(part.asset.sha256 to wav))
    } else store.save(doc)
    val factory = viewModelFactory { initializer { QuadernoViewModel(app, SavedStateHandle()) } }
    rule.runOnUiThread { model = ViewModelProvider(models, factory)[QuadernoViewModel::class.java] }
    rule.setContent { QuadernoApp(model) }
    ready()
    rule.runOnIdle { model.open("n") }
    ready()
  }

  @Test fun androidUndoAndTheNextKeystrokeShareTheRestoredPage() {
    open()
    rule.onNodeWithContentDescription(app.getString(R.string.qtools_keyboard)).performScrollTo().performClick()
    val session = requireNotNull(model.session)
    rule.runOnIdle {
      val shown = sheet()
      val editor = shown.editor
      val ime = requireNotNull(editor.onCreateInputConnection(EditorInfo()))
      ime.setSelection(0, 1)
      editor.toggleItalic()
      assertTrue(session.state.value.page.text.spans.single().style.italic)
      ime.setSelection(1, 1)
      assertTrue(editor.onTextContextMenuItem(android.R.id.undo))
      assertEquals(PageText("a"), session.state.value.page.text)
      assertSame(session.state.value.page, shown.page)
      ime.commitText("b", 1)
    }
    assertTrue(runBlocking { session.flush() })
    val stored = NotebookStore(File(app.filesDir, "quaderno")).load("n")
    assertEquals(PageText("ab"), stored.pages[0].text)
    assertFalse(session.state.value.canRedo)
  }

  @Test fun bothPageOrderAndActivePageAreAvailableBeforeTheNextFrame() {
    open()
    val session = requireNotNull(model.session)
    rule.runOnIdle { assertTrue(session.movePages(setOf("b"), 0)) }
    ready()
    rule.runOnIdle {
      val shown = sheet()
      assertEquals(listOf("b", "a"), shown.pages.map { it.id })
      shown.onUndoGesture()
      assertEquals(listOf("a", "b"), shown.pages.map { it.id })
      assertSame(session.state.value.page, shown.page)
      shown.onRedoGesture()
      assertEquals(listOf("b", "a"), shown.pages.map { it.id })
      assertSame(session.state.value.page, shown.page)
    }
  }

  @Test fun undoingAMoveDoesNotBringTheOtherPagesSelection() {
    open(crossPage = true)
    rule.onNodeWithContentDescription(app.getString(R.string.qtools_keyboard)).performScrollTo().performClick()
    val session = requireNotNull(model.session)
    assertTrue(runBlocking { session.transferSelectionAsync(session.state.value.page, setOf("line"), "b", false) })
    ready()
    rule.runOnIdle {
      val editor = sheet().editor
      requireNotNull(editor.onCreateInputConnection(EditorInfo())).setSelection(1, 3)
      assertTrue(editor.onTextContextMenuItem(android.R.id.undo))
    }
    ready()
    rule.runOnIdle {
      val editor = sheet().editor
      assertTrue(requireNotNull(editor.onCreateInputConnection(EditorInfo())).commitText("X", 1))
    }
    assertTrue(runBlocking { session.flush() })
    val stored = NotebookStore(File(app.filesDir, "quaderno")).load("n")
    val first = stored.pages.first()
    assertEquals("Xalpha", first.text.value)
    assertEquals(listOf(TextAnchor(2, 4, AudioAnchor("part", 100))), first.text.anchors)
    assertEquals(listOf(TextSpan(2, 4, TextStyle(italic = true))), first.text.spans)
    assertEquals("line", first.strokes.single().id)
    assertEquals("beta", stored.pages.last().text.value)
    assertTrue(stored.pages.last().strokes.isEmpty())
  }

  @Test fun undoingAMovePicksUpTheViewsOfBothPages() {
    open(crossPage = true)
    val session = requireNotNull(model.session)
    val views = ReadingPositions(app.getSharedPreferences("history-test-places", 0))
    val first = doubleArrayOf(2.0, 500.0, 1_100.0)
    val other = doubleArrayOf(1.5, 500.0, 700.0)
    rule.runOnIdle {
      val shown = sheet()
      shown.bind(session.state.value.document.pages, 0, shown.tools, false, true, horizontalPaging = true)
      assertTrue(runBlocking { session.transferSelectionAsync(session.state.value.page, setOf("line"), "b", false) })
      shown.bind(session.state.value.document.pages, 1, shown.tools, false, true, horizontalPaging = true)
      shown.lastViewPageId = "b"
      first.copyInto(views.view("n", "a"))
      other.copyInto(views.view("n", "b"))
      shown.lastView = views.view("n", "b")
      shown.onReadingView = { page, z, x, y -> doubleArrayOf(z, x, y).copyInto(views.view("n", page)) }
      assertTrue(shown.stepHistory(session, redo = false, reading = views))
      assertEquals("a", shown.page.id)
      assertArrayEquals(first, views.view("n", "a"), .01)
      assertArrayEquals(other, views.view("n", "b"), .01)
    }
  }

  @Test fun physicalKeysContinueAtTheEndOfARestoredWordEvenWithThePenSelected() {
    open(initial = "")
    val session = requireNotNull(model.session)
    fun key(code: Int, ctrl: Boolean = false) {
      val now = android.os.SystemClock.uptimeMillis()
      val meta = if (ctrl) KeyEvent.META_CTRL_ON else 0
      for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
        sheet().dispatchKeyEvent(KeyEvent(now, now, action, code, 0, meta))
      }
    }
    rule.runOnIdle {
      val sheet = sheet()
      assertEquals(dev.pampa.pampanotes.quaderno.tools.EditorTool.PEN, sheet.tools.selected)
      sheet.requestFocus()
      key(KeyEvent.KEYCODE_A)
      assertEquals("a", session.state.value.page.text.value)
      key(KeyEvent.KEYCODE_Z, ctrl = true)
      assertEquals("", session.state.value.page.text.value)
      key(KeyEvent.KEYCODE_Y, ctrl = true)
      assertEquals("a", session.state.value.page.text.value)
      key(KeyEvent.KEYCODE_B)
    }
    assertTrue(runBlocking { session.flush() })
    assertEquals("ab", NotebookStore(File(app.filesDir, "quaderno")).load("n").pages.first().text.value)
  }

  // Force a session update while Android holds the input batch. Ordinary UI Undo
  // settles first, so calling it through the toolbar cannot exercise this race.
  @Test fun twoImeCorrectionsPreserveTheRestoredMiddleWord() = restoreDuringTyping(0)
  @Test fun oneWholeReplacementDropsTheRestoredMiddleWord() = restoreDuringTyping(1)
  @Test fun insertingAnIdenticalLetterKeepsTheOriginalWordAddress() = restoreDuringTyping(2)

  private fun restoreDuringTyping(mode: Int) {
    open(crossPage = true)
    rule.onNodeWithContentDescription(app.getString(R.string.qtools_keyboard)).performScrollTo().performClick()
    val session = requireNotNull(model.session)
    val page = session.state.value.page
    rule.runOnIdle { session.edit(page.copy(text = PageText("alpha"))) }
    ready()
    rule.runOnIdle {
      val ime = requireNotNull(sheet().editor.onCreateInputConnection(EditorInfo()))
      ime.beginBatchEdit()
      when (mode) {
        0 -> {
          ime.setSelection(0, 1)
          ime.commitText("A", 1)
          ime.setSelection(4, 5)
          ime.commitText("A", 1)
        }
        1 -> {
          ime.setSelection(0, 5)
          ime.commitText("AlphA", 1)
        }
        else -> {
          ime.setSelection(1, 1)
          ime.commitText("l", 1)
        }
      }
      session.undo()
      assertEquals(page.text, session.state.value.page.text)
      ime.endBatchEdit()
    }
    assertTrue(runBlocking { session.flush() })
    val written = NotebookStore(File(app.filesDir, "quaderno")).load("n").pages.first().text
    val expected = when (mode) {
      0 -> page.text.copy(value = "AlphA")
      1 -> PageText("AlphA")
      else -> page.text.copy(value = "allpha",
        spans = listOf(TextSpan(2, 4, TextStyle(italic = true))),
        anchors = listOf(TextAnchor(2, 4, AudioAnchor("part", 100))))
    }
    assertEquals(expected, written)
  }
}
