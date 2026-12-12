package dev.pampa.pampanotes.quaderno.text

import android.app.Application
import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.ui.theme.PampaTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w360dp-h720dp-mdpi")
class ParagraphCommandsUiTest {
  @get:Rule val rule = createComposeRule()
  private val context = ApplicationProvider.getApplicationContext<Application>()
  private val editor = NotebookTextView(context)

  private fun show(large: Boolean) {
    editor.bind(PageText("Uno\nשתיים", paragraphs = listOf(ParagraphSpan(0,
      ParagraphStyle(lineSpacing = 115, quote = true)))), false)
    editor.setSelection(editor.pageText.value.length, 0)
    var state by mutableStateOf(editor.formatting)
    editor.onFormattingChange = { state = it }
    rule.setContent {
      CompositionLocalProvider(
        LocalDensity provides Density(1f, if (large) 2f else 1f),
        LocalLayoutDirection provides if (large) LayoutDirection.Rtl else LayoutDirection.Ltr,
      ) {
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            Box(Modifier.fillMaxSize()) {
              Row { TypographyControls(editor, state) }
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }
    }
  }

  @Test fun theControlsEditBothSidesOfABackwardsSelectionAtDoubleFontScale() {
    show(large = true)
    rule.onNodeWithContentDescription("Paragrafo").performClick()
    rule.onNodeWithText("Citazione").performScrollTo().assertIsDisplayed().performClick()
    rule.onNodeWithText("Interlinea 1,5").performScrollTo().assertIsDisplayed().performClick()
    rule.waitForIdle()
    assertEquals(2, editor.pageText.paragraphs.size)
    assertTrue(editor.pageText.paragraphs.all { it.style.quote && it.style.lineSpacing == 150 })
    assertEquals(0, editor.selectionEnd)
    assertEquals(editor.pageText.value.length, editor.selectionStart)
    assertTrue(editor.formatting.mixedParagraph.isEmpty())
  }

  @Test @Config(qualifiers = "en-w640dp-h360dp-land-mdpi")
  fun applyingAndClearingTheParagraphTreatmentNeverChangesWords() {
    show(large = false)
    val words = editor.pageText.value
    rule.onNodeWithContentDescription("Paragraph").performClick()
    rule.onNodeWithText("Double spacing").performScrollTo().performClick()
    rule.onNodeWithText("Block quote").performScrollTo().performClick()
    rule.onNodeWithText("Block quote").performScrollTo().performClick()
    rule.onNodeWithText("Single spacing").performScrollTo().performClick()
    rule.waitForIdle()
    assertEquals(PageText(words), editor.pageText)
  }

  @Test fun commandsAreOrderedAfterTheFinalImeWordInABatch() {
    val source = PageText("Luce ")
    editor.bind(source, true)
    editor.setSelection(source.value.length)
    val input = requireNotNull(editor.onCreateInputConnection(EditorInfo()))
    input.beginBatchEdit()
    input.setComposingText("caff", 1)
    editor.setLineSpacing(200)
    editor.toggleQuote()
    input.commitText("caffè", 1)
    input.endBatchEdit()
    assertEquals("Luce caffè", editor.pageText.value)
    assertTrue(editor.pageText.paragraphs.single().style.quote)
    assertEquals(200, editor.formatting.paragraph.lineSpacing)
    assertEquals(editor.pageText.value.length, editor.selectionStart)
  }
}
