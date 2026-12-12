package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.ui.theme.PampaTheme
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "it-w360dp-h720dp-mdpi")
class NotebookTagsTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private var visible by mutableStateOf(true)
  private var tags by mutableStateOf(emptySet<String>())
  private val added = mutableListOf<String>()
  private val removed = mutableListOf<String>()
  private lateinit var input: InputConnection

  @OptIn(ExperimentalComposeUiApi::class)
  private fun show(initial: Set<String> = emptySet(), rtl: Boolean = false): StateRestorationTester {
    tags = initial
    val restoration = StateRestorationTester(rule)
    restoration.setContent {
      val mode = LocalInputModeManager.current
      SideEffect { mode.requestInputMode(InputMode.Keyboard) }
      CompositionLocalProvider(
        LocalDensity provides Density(1f, 2f),
        LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
      ) {
        PampaTheme(EngineSettings(themeMode = if (rtl) ThemeMode.DARK else ThemeMode.LIGHT)) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            InterceptPlatformTextInput({ request, _ ->
              input = request.createInputConnection(EditorInfo())
              awaitCancellation()
            }) {
              Box(Modifier.fillMaxSize()) {
                if (visible) NotebookTags(
                  tags = tags,
                  add = { added.add(it); tags = tags + it },
                  remove = { removed.add(it); tags = tags - it },
                  close = { visible = false },
                )
                FluidGlassModalHost(state = host, backdrop = backdrop)
              }
            }
          }
        }
      }
    }
    return restoration
  }

  private fun field() = rule.onNode(hasSetTextAction())
  private fun add() = rule.onNodeWithText(app.getString(R.string.qn_tags_add))
  private fun close() = rule.onNodeWithText(app.getString(R.string.qn_close))
  private fun remove(name: String) = rule.onNodeWithContentDescription(app.getString(R.string.qn_tags_remove, name))

  @Test fun oneExplicitActionPerTagPreservesInternalSpacesAndPunctuation() {
    show(setOf("Studio"))
    rule.onNodeWithText("Tag").assertIsDisplayed()
    field().assertIsFocused().performTextReplacement("  #A, B;  C / 🧪  ")
    assertTrue(added.isEmpty())
    add().assertIsDisplayed().assertIsEnabled().performClick()
    field().assertTextEquals("").performImeAction()
    add().assertIsNotEnabled()
    field().performTextReplacement("Secondo")
    field().performKeyInput { pressKey(Key.Enter); pressKey(Key.Enter) }
    remove("Secondo").assertIsDisplayed()
    assertEquals(listOf("#A, B;  C / 🧪", "Secondo"), added)
    remove("#A, B;  C / 🧪").performClick()
    remove("#A, B;  C / 🧪").assertDoesNotExist()
    assertEquals(listOf("#A, B;  C / 🧪"), removed)
    assertEquals(setOf("Studio", "Secondo"), tags)
  }

  @Test fun comparesNfcAndCaseAgainstTheLatestSetButRemovesTheExactOriginal() {
    val original = "  Caffe\u0300 "
    show(setOf(original))
    field().performTextReplacement(" CAFFÈ ")
    add().assertIsNotEnabled()
    field().performImeAction()
    rule.onNodeWithText(app.getString(R.string.qn_tags_duplicate)).assertIsDisplayed()
    assertTrue(added.isEmpty())
    remove(original).performClick()
    add().assertIsEnabled()
    assertEquals(listOf(original), removed)
    field().performImeAction()
    field().performTextReplacement("caffe\u0300")
    add().assertIsNotEnabled()
    rule.runOnIdle { tags = setOf("Caffe") }
    add().assertIsEnabled().performClick()
    remove("Caffe").assertIsDisplayed()
    assertEquals(2, added.size)
  }

  @Test fun enterDuringCompositionDoesNotSubmitOrQueueAnything() {
    show()
    field().assertIsFocused()
    rule.runOnIdle { input.setComposingText("caff", 1) }
    add().assertIsNotEnabled()
    field().performImeAction()
    field().performKeyInput { pressKey(Key.Enter) }
    rule.runOnIdle {
      input.setComposingText("caffè", 1)
      input.finishComposingText()
    }
    add().assertIsEnabled()
    assertTrue(added.isEmpty())
    field().performImeAction()
    remove("caffè").assertIsDisplayed()
    assertEquals(listOf("caffè"), added)
  }

  @Test fun invalidInputIsNeverSplitTruncatedOrCommitted() {
    show()
    val max = "🧪".repeat(128)
    for (text in listOf("", "  \t ", "a\nb", "\rx", "x\r\n", "a\u2028b", "a\u2029b", "a\u0085b",
      "\uD800", "A\uDC00B", "\uD800Z", "\u0344".repeat(129), max + "x")) {
      field().performTextReplacement(text)
      add().assertIsNotEnabled()
      field().performImeAction()
      assertTrue(added.isEmpty())
    }
    field().performTextReplacement(" $max ")
    add().assertIsEnabled().performClick()
    field().assertTextEquals("")
    assertEquals(listOf(max), added)
  }

  @Test fun atCapacityRemovalMakesRoomForExactlyOneTag() {
    show((1..256).map { "Tag $it" }.toSet())
    field().performTextReplacement("Extra")
    add().assertIsNotEnabled()
    field().performImeAction()
    assertTrue(added.isEmpty())
    remove("Tag 1").performScrollTo().performClick()
    add().performScrollTo().assertIsEnabled().performClick()
    field().performTextReplacement("Altro")
    add().assertIsNotEnabled()
    rule.onNode(hasScrollToIndexAction()).performScrollToNode(
      hasContentDescription(app.getString(R.string.qn_tags_remove, "Extra")))
    remove("Extra").assertIsDisplayed()
    assertEquals(256, tags.size)
    assertEquals(listOf("Extra"), added)
    assertEquals(listOf("Tag 1"), removed)
  }

  @Test fun losingFocusEscAndCloseNeverAddTheDraft() {
    show(setOf("Iniziale"))
    field().performTextReplacement("Bozza")
    close().requestFocus().assertIsFocused()
    field().assertTextEquals("Bozza")
    rule.onRoot().performKeyInput { pressKey(Key.Escape) }
    close().assertDoesNotExist()
    rule.runOnIdle { visible = true }
    field().assertTextEquals("").performTextReplacement("Altra bozza")
    close().performClick()
    close().assertDoesNotExist()
    assertTrue(added.isEmpty() && removed.isEmpty())
  }

  @Test fun keyboardAddReturnsToTheFieldForTheNextTag() {
    show()
    field().performTextReplacement("Primo")
    add().requestFocus().performKeyInput { pressKey(Key.Enter) }
    field().assertIsFocused().performTextReplacement("Secondo")
    field().performKeyInput { pressKey(Key.Enter) }
    assertEquals(listOf("Primo", "Secondo"), added)
  }

  @Test fun removingTheFocusedTagKeepsEscapeInsideTheSheet() {
    show(setOf("Ultimo"))
    remove("Ultimo").requestFocus().performKeyInput { pressKey(Key.Enter) }
    remove("Ultimo").assertDoesNotExist()
    rule.onRoot().performKeyInput { pressKey(Key.Escape) }
    close().assertDoesNotExist()
    assertEquals(listOf("Ultimo"), removed)
  }

  @Test fun escapeFromTheEditorDoesNotCommitEvenWithAnActiveComposition() {
    show()
    field().assertIsFocused()
    rule.runOnIdle { input.setComposingText("Parziale", 1) }
    field().performKeyInput { pressKey(Key.Escape) }
    close().assertDoesNotExist()
    assertTrue(added.isEmpty() && removed.isEmpty())
  }

  @Test fun repeatingTheSameActionBeforeRecompositionConsumesOnlyOneDraft() {
    show()
    field().performTextReplacement("de\u0301ja\u0300")
    add().assertHeightIsAtLeast(48.dp).performSemanticsAction(SemanticsActions.OnClick) {
      it()
      it()
    }
    remove("déjà").assertIsDisplayed()
    assertEquals(listOf("déjà"), added)
  }

  @Test fun savedInstanceStateDoesNotRestoreTheDraft() {
    val restoration = show(setOf("Confermato"))
    field().performTextReplacement("Provvisorio")
    restoration.emulateSavedInstanceStateRestore()
    field().assertTextEquals("")
    remove("Confermato").assertIsDisplayed()
    assertTrue(added.isEmpty() && removed.isEmpty())
  }

  @Test @Config(qualifiers = "en-w360dp-h400dp-mdpi")
  fun darkRtlLargeTypeKeepsTheWholeAccessibleNameAndKeyboardControls() {
    val long = "אבגד".repeat(64)
    show(setOf(long, "Keep"), rtl = true)
    rule.onNodeWithText("Tags").assertIsDisplayed()
    rule.onNodeWithText("New tag").assertIsDisplayed()
    rule.onNodeWithText("Close").assertIsDisplayed()
    rule.onNodeWithText("Add").performScrollTo().assertIsDisplayed()
    rule.onNodeWithContentDescription("Remove tag $long").performScrollTo().assertIsDisplayed()
      .assertHasClickAction().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
      .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
      .requestFocus().performKeyInput { pressKey(Key.Enter) }
    remove("Keep").assertIsDisplayed()
    assertEquals(listOf(long), removed)
    assertEquals(setOf("Keep"), tags)
  }

  @Test @Config(qualifiers = "it-w640dp-h144dp-land-mdpi")
  fun landscapeWithOnlyTheSpaceAboveTheKeyboardStillHasAUsableList() {
    show(setOf("Rimuovi"))
    field().assertIsDisplayed().assertIsFocused().performTextReplacement("Fisica")
    add().performScrollTo().assertIsDisplayed().performClick()
    rule.onNode(hasScrollToIndexAction()).performScrollToNode(
      hasContentDescription(app.getString(R.string.qn_tags_remove, "Rimuovi")))
    remove("Rimuovi").assertIsDisplayed().performClick()
    assertEquals(setOf("Fisica"), tags)
    rule.onRoot().performKeyInput { pressKey(Key.Escape) }
    assertFalse(visible)
  }
}
