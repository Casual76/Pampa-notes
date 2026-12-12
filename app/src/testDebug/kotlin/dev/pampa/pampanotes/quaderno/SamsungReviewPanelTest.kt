package dev.pampa.pampanotes.quaderno

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.conversion.SamsungArea
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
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
class SamsungReviewPanelTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val note = NoteInfo(id = "a", title = "Onde", createdAt = 946728000000L)
  private val chosen = mutableListOf<String>()
  private var backs = 0
  private var copies = 0
  private var review by mutableStateOf(SamsungReview(listOf(note)))

  private fun show(largeRtl: Boolean = false) {
    rule.setContent {
      val input = LocalInputModeManager.current
      SideEffect { input.requestInputMode(InputMode.Keyboard) }
      CompositionLocalProvider(
        LocalDensity provides Density(1f, if (largeRtl) 2f else 1f),
        LocalLayoutDirection provides if (largeRtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
      ) {
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            Box(Modifier.fillMaxSize()) {
              SamsungReviewPanel(review, { chosen.add(it) }, { backs++ }, { copies++ })
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }
    }
    rule.waitForIdle()
    assertTrue(chosen.isEmpty())
    assertEquals(0, backs)
    assertEquals(0, copies)
  }

  private fun list() = rule.onNode(hasScrollToIndexAction())
  private fun reveal(text: String): SemanticsNodeInteraction {
    list().performScrollToNode(hasText(text))
    return rule.onNodeWithText(text).assertIsDisplayed()
  }

  @Test fun matchingTitlesAndBlankTitlesHaveDatedButtonsAndUseTheChosenId() {
    val later = note.copy(id = "b", updatedAt = 1735732800000L)
    review = SamsungReview(listOf(note, later, note.copy(id = "c", title = "   ")))
    show()
    val button = hasClickAction() and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
    val old = button and hasText("2000", substring = true)
    rule.onNode(old and hasText("Onde")).assertIsDisplayed()
    rule.onNode(old and hasText("Senza titolo")).assertIsDisplayed()
    rule.onNodeWithText("Crea copia aggiornata").assertDoesNotExist()
    rule.onNode(button and hasText("Onde") and hasText("2025", substring = true)).performClick()
    assertEquals(listOf("b"), chosen)
    assertEquals(0, copies)
    assertEquals(0, backs)
  }

  @Test @Config(qualifiers = "en-w320dp-h640dp-mdpi")
  fun keyboardSelectionFromALongListStartsTheReviewAtTheTopAndEscapeOnlyGoesBack() {
    val notes = List(1000) { note.copy(id = "id$it", title = "Note $it") }
    review = SamsungReview(notes)
    show(largeRtl = true)
    rule.onNodeWithText("Note 999").assertDoesNotExist()
    list().assertIsFocused().performKeyInput { pressKey(Key.MoveEnd) }
    rule.onNodeWithText("Note 999").assertIsDisplayed().requestFocus().performKeyInput { pressKey(Key.Enter) }
    assertEquals(listOf("id999"), chosen)
    rule.runOnIdle { review = review.copy(selected = notes.last(), canCombine = true) }
    rule.onNodeWithText("Note 999").assertIsDisplayed().assertHasNoClickAction()
    list().assertIsFocused().performKeyInput { pressKey(Key.PageDown) }
    list().performKeyInput { pressKey(Key.MoveEnd) }
    rule.onRoot().performKeyInput { pressKey(Key.Tab) }
    rule.onNodeWithText("Create updated copy").assertIsDisplayed().assertIsFocused()
      .performKeyInput { pressKey(Key.Escape) }
    assertEquals(1, backs)
    assertEquals(0, copies)
    assertEquals(listOf("id999"), chosen)
  }

  @Test fun differencesAreGroupedByOriginAndIncomingPagesAreSortedAndOneBased() {
    review = review.copy(selected = note,
      source = setOf(SamsungArea.AUDIO, SamsungArea.TEXT, SamsungArea.TITLE),
      local = setOf(SamsungArea.IMAGES, SamsungArea.INK), pages = setOf(7, 0, 3), canCombine = true)
    show()
    rule.onNode(hasText("Modifiche nel nuovo file Samsung") and hasText("Titolo, Testo, Registrazioni")).assertIsDisplayed()
    rule.onNode(hasText("Modifiche nella nota salvata") and hasText("Scrittura a mano e disegni, Immagini")).assertIsDisplayed()
    rule.onNode(hasText("Pagine modificate nel file") and hasText("1, 4, 8")).assertIsDisplayed()
    rule.onNodeWithText(app.getString(R.string.qn_samsung_partial)).assertIsDisplayed()
    reveal(app.getString(R.string.qn_samsung_copy_detail))
    rule.onAllNodes(isToggleable()).assertCountEquals(0)
    assertEquals(0, copies)
    reveal("Crea copia aggiornata").requestFocus().performKeyInput { pressKey(Key.Enter) }
    assertEquals(1, copies)
    assertEquals(0, backs)
    assertTrue(chosen.isEmpty())
  }

  @Test @Config(qualifiers = "en-w640dp-h320dp-land-mdpi")
  fun conflictsLeaveOnlyBackEvenAtDoubleSizeInAShortWindow() {
    val both = setOf(SamsungArea.SIZE, SamsungArea.PAPER, SamsungArea.PDF)
    review = review.copy(selected = note, source = both, local = both,
      conflicts = both + SamsungArea.UNRESOLVED)
    show(largeRtl = true)
    list().assertHeightIsAtLeast(48.dp)
    reveal("Changes that can’t be combined").assert(hasText("Paper, Page size, PDF, Content to check"))
    reveal(app.getString(R.string.qn_samsung_separate))
    rule.onNodeWithText("Create updated copy").assertDoesNotExist()
    rule.onNodeWithText("Back").assertIsDisplayed().performClick()
    assertEquals(1, backs)
    assertEquals(0, copies)
    assertTrue(chosen.isEmpty())
  }

  @Test fun noChangesAndNoConflictsDoNotImplyPermissionToCombine() {
    review = review.copy(selected = note)
    show()
    rule.onAllNodesWithText("Nessuna modifica rilevata").assertCountEquals(2)
    rule.onNodeWithText("Pagine modificate nel file").assertDoesNotExist()
    rule.onNodeWithText("Crea copia aggiornata").assertDoesNotExist()
    reveal(app.getString(R.string.qn_samsung_separate))
    rule.onRoot().performKeyInput { pressKey(Key.Escape) }
    assertEquals(1, backs)
    assertEquals(0, copies)
  }

  @Test fun aRevisedComparisonRemovesTheActionWithoutCreatingACopy() {
    review = review.copy(selected = note, source = setOf(SamsungArea.TEXT),
      pages = (0 until 10_000).toSet(), canCombine = true)
    show(largeRtl = true)
    list().performKeyInput { pressKey(Key.MoveEnd) }
    rule.onNodeWithText("Crea copia aggiornata").assertIsDisplayed().requestFocus()
    rule.runOnIdle { review = review.copy(canCombine = false, conflicts = setOf(SamsungArea.TEXT)) }
    rule.onNodeWithText("Crea copia aggiornata").assertDoesNotExist()
    rule.onNodeWithText(app.getString(R.string.qn_samsung_separate)).assertIsDisplayed()
    rule.onRoot().performKeyInput { pressKey(Key.Escape) }
    assertEquals(1, backs)
    assertEquals(0, copies)
  }

  @Test fun draggingTheSheetDownDoesNotChooseTheOnlyCandidate() {
    show()
    rule.onNodeWithText("Onde").assertIsDisplayed().assertHasClickAction()
    rule.onRoot().performTouchInput { swipeDown(startY = height * 0.12f, endY = height * 0.95f) }
    rule.waitForIdle()
    assertEquals(1, backs)
    assertTrue(chosen.isEmpty())
    assertEquals(0, copies)
  }
}
