package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk=[35], application=Application::class, qualifiers="it-w1220dp-h780dp-land-mdpi")
class LeavingEditorTest {
  @get:Rule val rule = createEmptyComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private lateinit var model: QuadernoViewModel
  private lateinit var activity: QuadernoActivity

  private fun ready(id: String? = null) {
    rule.waitUntil(20_000L) {
      ShadowLooper.idleMainLooper()
      !model.busy && (id == null || model.session?.noteId == id)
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
    return checkNotNull(find(activity.window.decorView))
  }

  private enum class Input { COMPOSING, BATCH, CONFIRMED }

  private enum class Late(val expected: String) {
    NONE("un fiore"), NEW_INPUT("un fiore blu"), NEW_BATCH("un fiore blu"), NEXT_WORD("un fiore blu"),
    CONFIRM("un fiore"), CORRECT("un fiori"), COMPOSE("un fiori"), RENAME("un ramo"), CLEAR(""), MANUAL("un fiore"),
    RECONNECT("un fiore"), RECONNECT_CHANGE("un fiori"), REGION("un fiori"), MOVE("un fiori"), LEADING("un fiore"),
  }

  private fun leave(
    action: String,
    edit: Input = Input.COMPOSING,
    late: Late = Late.NONE,
    lostFocus: Boolean = false,
  ) {
    val directory = File(app.filesDir, "quaderno")
    val store = NotebookStore(directory)
    val leading = late == Late.LEADING
    val words = PageText(if (leading) "un" else "un ", spans = listOf(TextSpan(0, 2, TextStyle(italic = true))))
    for ((id, title) in listOf("a" to "", "b" to "Atomi")) {
      val source = if (id == "a") words else PageText("Pagina diversa")
      store.save(NotebookDocument(info = NoteInfo(id = id, title = title),
        pages = listOf(NotePage(id = "paper", text = source))))
    }
    val controller = Robolectric.buildActivity(QuadernoActivity::class.java).setup()
    try {
      activity = controller.get()
      rule.runOnUiThread { model = ViewModelProvider(activity)[QuadernoViewModel::class.java] }
      ready()
      rule.runOnIdle { model.open("a") }
      ready("a")
      rule.onNodeWithContentDescription(app.getString(R.string.qtools_keyboard)).performScrollTo().performClick()
      lateinit var input: InputConnection
      rule.runOnIdle {
        val field = sheet().editor
        assertTrue(field.requestFocus())
        input = checkNotNull(field.onCreateInputConnection(EditorInfo()))
        assertTrue(input.setSelection(words.value.length, words.value.length))
        if (edit == Input.BATCH) assertTrue(input.beginBatchEdit())
        if (edit == Input.COMPOSING) assertTrue(input.setComposingText(if (leading) " fiore" else "fiore", 1))
        else assertTrue(input.commitText("fiore", 1))
        assertEquals("un fiore", field.text.toString())
        if (edit != Input.CONFIRMED) assertEquals(words, model.session!!.state.value.page.text)
        if (lostFocus) controller.windowFocusChanged(false)
        when (action) {
          "switch" -> model.switchTo("b")
          "close" -> model.close()
          "all" -> model.searchAllNotesFromEditor("fiore")
          else -> controller.newIntent(Intent(activity, QuadernoActivity::class.java).setAction(action))
        }
        if (late != Late.NONE) {
          // A successful save still has to resume on this thread before it can close the session.
          assertTrue(model.busy)
          assertEquals("a", model.session?.noteId)
          when (late) {
            Late.NEW_INPUT, Late.NEW_BATCH -> {
              assertTrue(input.finishComposingText())
              input = checkNotNull(field.onCreateInputConnection(EditorInfo()))
              assertTrue(input.setSelection(8, 8))
              if (late == Late.NEW_BATCH) {
                assertTrue(input.beginBatchEdit())
                assertTrue(input.commitText(" blu", 1))
              } else assertTrue(input.setComposingText(" blu", 1))
            }
            Late.CONFIRM -> assertTrue(input.commitText("fiore", 1))
            Late.CORRECT -> assertTrue(input.commitText("fiori", 1))
            Late.COMPOSE -> assertTrue(input.setComposingText("fiori", 1))
            Late.NEXT_WORD -> {
              assertTrue(input.finishComposingText())
              assertTrue(input.commitText(" blu", 1))
            }
            Late.LEADING -> assertTrue(input.commitText(" fiore", 1))
            Late.RECONNECT, Late.RECONNECT_CHANGE -> {
              input = checkNotNull(field.onCreateInputConnection(EditorInfo()))
              assertTrue(input.setSelection(8, 8))
              if (late == Late.RECONNECT) assertTrue(input.commitText("fiore", 1))
              else assertTrue(input.setComposingText("fiori", 1))
            }
            Late.REGION -> {
              assertTrue(input.setComposingRegion(2, 8))
              assertTrue(input.commitText(" fiori", 1))
            }
            Late.MOVE -> {
              assertTrue(input.setSelection(6, 6))
              assertTrue(input.setComposingText("fiori", 1))
            }
            Late.RENAME, Late.CLEAR -> {
              assertTrue(input.finishComposingText())
              val clear = late == Late.CLEAR
              assertTrue(input.setSelection(if (clear) 0 else 3, 8))
              assertTrue(input.commitText(if (clear) "" else "ramo", 1))
            }
            Late.MANUAL -> model.session!!.rename("Manuale")
            Late.NONE -> Unit
          }
        }
      }
      ready()
      val reopened = NotebookStore(directory).load("a")
      val result = reopened.pages.single().text
      assertEquals(late.expected, result.value)
      assertEquals(if (late == Late.MANUAL) "Manuale" else late.expected, reopened.info.title)
      if (leading) assertEquals(listOf(TextSpan(0, 8, TextStyle(italic = true))), result.spans)
      else if (late != Late.CLEAR) assertEquals(words.spans, result.spans)
      rule.runOnIdle {
        input.commitText("tardi", 1)
        if (edit == Input.BATCH || late == Late.NEW_BATCH) input.endBatchEdit()
      }
      rule.waitForIdle()
      assertEquals(result, NotebookStore(directory).load("a").pages.single().text)
      assertEquals("Pagina diversa", store.load("b").pages.single().text.value)
      when (action) {
        "switch" -> assertEquals("Pagina diversa", model.session!!.state.value.page.text.value)
        ACTION_QUADERNO_NEW_NOTE -> assertTrue(model.session!!.state.value.page.text.value.isEmpty())
        else -> assertNull(model.session)
      }
    } finally { controller.close() }
  }

  @Test fun createWhileComposing() = leave(ACTION_QUADERNO_NEW_NOTE)
  @Test fun createDuringABatch() = leave(ACTION_QUADERNO_NEW_NOTE, Input.BATCH)
  @Test fun searchAfterLosingWindowFocus() = leave(ACTION_QUADERNO_SEARCH, lostFocus = true)
  @Test fun templateDuringABatch() = leave(ACTION_QUADERNO_NEW_TEMPLATE, Input.BATCH)
  @Test fun switchWhileComposing() = leave("switch")
  @Test fun closeDuringABatch() = leave("close", Input.BATCH)
  @Test fun searchAfterCommitDoesNotDuplicateText() = leave(ACTION_QUADERNO_SEARCH, Input.CONFIRMED)
  @Test fun composeAgainWhileSaving() = leave("all", late = Late.NEW_INPUT)
  @Test fun startAnotherBatchWhileSaving() = leave("all", Input.BATCH, Late.NEW_BATCH)
  @Test fun confirmOnTheOriginalConnection() = leave(ACTION_QUADERNO_SEARCH, late = Late.CONFIRM)
  @Test fun correctOnTheOriginalConnection() = leave(ACTION_QUADERNO_SEARCH, late = Late.CORRECT)
  @Test fun recomposeOnTheOriginalConnection() = leave("all", late = Late.COMPOSE)
  @Test fun continueWithANewWord() = leave("all", late = Late.NEXT_WORD)
  @Test fun autoTitleUsesTheLastWord() = leave("all", late = Late.RENAME)
  @Test fun deletingTheWholeLineLeavesNoTitle() = leave("all", late = Late.CLEAR)
  @Test fun theManualTitleWins() = leave("all", late = Late.MANUAL)
  @Test fun leadingSpaceIsPartOfTheWord() = leave("switch", late = Late.LEADING)
  @Test fun theNewConnectionCanConfirmTheSameWord() = leave("switch", late = Late.RECONNECT)
  @Test fun theNewConnectionCanCorrectTheSameWord() = leave("switch", late = Late.RECONNECT_CHANGE)
  @Test fun anExplicitComposingRegionCanIncludeASpace() = leave("switch", late = Late.REGION)
  @Test fun movingInsideTheCompositionDoesNotEndIt() = leave("switch", late = Late.MOVE)
}
