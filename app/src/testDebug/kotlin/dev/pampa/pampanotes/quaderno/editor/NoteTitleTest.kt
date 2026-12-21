package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassNamespace
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.ui.theme.PampaTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Lotto BE · On a phone a long title ends with dots, not in the middle of a letter, until somebody writes it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w360dp-h640dp-port-mdpi")
class NoteTitleTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()

  @Test fun aLongTitleIsShortenedOnlyWhileNobodyWritesIt() {
    var title by mutableStateOf("Elettromagnetismo e onde nel vuoto")
    lateinit var leave: () -> Unit
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val focus = LocalFocusManager.current
        leave = { focus.clearFocus() }
        Column(Modifier.fillMaxSize()) {
          NoteHeader(NoteInfo(title = title), rememberFluidGlassNamespace(), wide = false, reading = false, back = {},
            rename = { title = it }, review = {}, aria = {}, voice = {}, toggleReading = {}, fullScreen = {}, menu = {})
        }
      }
    }
    fun short() = rule.onAllNodesWithTag("note-title", useUnmergedTree = true).fetchSemanticsNodes().size
    val field = rule.onNodeWithContentDescription(app.getString(R.string.qn_title))
    assertEquals(1, short())
    // TalkBack has the field, with all its words, and nothing twice.
    field.assertTextEquals(title)
    field.performClick()
    rule.waitForIdle()
    assertEquals(0, short())
    field.performTextReplacement("Onde elettromagnetiche nel vuoto")
    rule.runOnIdle { leave() }
    rule.waitForIdle()
    assertEquals(1, short())
    assertEquals("Onde elettromagnetiche nel vuoto", title)
    rule.runOnIdle { title = "" }
    assertEquals("an empty one says what it is", 0, short())
  }

  /** The end of the title was in sight while writing it: the dots show the beginning again, and that is what a finger touches. */
  @Test fun aTouchLandsOnTheLettersWhichAreShown() {
    var title by mutableStateOf("Elettromagnetismo e onde nel vuoto")
    lateinit var leave: () -> Unit
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val focus = LocalFocusManager.current
        leave = { focus.clearFocus() }
        Column(Modifier.fillMaxSize()) {
          NoteHeader(NoteInfo(title = title), rememberFluidGlassNamespace(), wide = false, reading = false, back = {},
            rename = { title = it }, review = {}, aria = {}, voice = {}, toggleReading = {}, fullScreen = {}, menu = {})
        }
      }
    }
    val field = rule.onNodeWithContentDescription(app.getString(R.string.qn_title))
    fun touch(): Int {
      // Not a double tap, which selects a word.
      rule.mainClock.advanceTimeBy(1_000)
      field.performTouchInput { click(Offset(22f, centerY)) }
      rule.waitForIdle()
      return field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange].start
    }
    val first = touch()
    assertTrue("$first", first in 1..4)
    field.performTextReplacement("Elettromagnetismo e onde nel mezzo")
    rule.runOnIdle { leave() }
    rule.waitForIdle()
    assertEquals(first, touch())
    field.performTextInput("-")
    rule.waitForIdle()
    assertEquals("Elettromagnetismo e onde nel mezzo".replaceRange(first, first, "-"), title)
  }
}
