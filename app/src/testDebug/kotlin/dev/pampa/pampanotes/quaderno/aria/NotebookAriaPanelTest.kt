package dev.pampa.pampanotes.quaderno.aria

import android.app.Application
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.core.quaderno.aria.LightRegion
import dev.pampa.pampanotes.core.quaderno.aria.NoteRevision
import dev.pampa.pampanotes.core.quaderno.aria.SheetArea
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
class NotebookAriaPanelTest {
  @get:Rule val rule = createComposeRule()
  private val restoration = StateRestorationTester(rule)
  private var review by mutableStateOf(AriaReview())
  private var window by mutableStateOf<IntSize?>(null)
  private lateinit var back: OnBackPressedDispatcher
  private val opened = mutableListOf<String>()
  private val toggled = mutableListOf<Int>()
  private var dismissed = false

  private fun show(initial: AriaReview, largeRtl: Boolean = false) {
    review = initial
    restoration.setContent {
      back = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
      val input = LocalInputModeManager.current
      SideEffect { input.requestInputMode(InputMode.Keyboard) }
      val info = LocalWindowInfo.current
      val size = window ?: info.containerSize
      CompositionLocalProvider(
        LocalWindowInfo provides remember(size) { object : WindowInfo by info { override val containerSize = size } },
        LocalDensity provides Density(1f, if (largeRtl) 2f else 1f),
        LocalLayoutDirection provides if (largeRtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
      ) {
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            Box(Modifier.fillMaxSize()) {
              NotebookAriaPanel(
                state = review,
                select = { review = review.copy(action = it) },
                search = { review = review.copy(query = it) },
                open = { opened.add(it) },
                toggleImage = { index ->
                  toggled.add(index)
                  review = review.copy(images = review.images.mapIndexed { i, image ->
                    if (index == i) image.copy(included = !image.included) else image
                  })
                },
                dismiss = { dismissed = true },
              )
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }
    }
    rule.onNodeWithText("Aria").assertIsDisplayed()
    assertEquals(initial, review)
    assertFalse(dismissed)
    assertTrue(opened.isEmpty() && toggled.isEmpty())
  }

  private fun reveal(text: String): SemanticsNodeInteraction {
    val target = hasText(text, substring = true)
    rule.onNode(hasScrollToIndexAction()).performScrollToNode(target)
    return rule.onNode(target).assertIsDisplayed()
  }

  private fun image(page: Int) = AriaPageImage(
    LightRegion(NoteRevision("note", 1), "p$page", SheetArea(0.0, 0.0, 20.0, 30.0)), "Onde", page,
  )

  @Test fun librarySearchIsLocalAndOpensOnlyTheChosenResult() {
    show(AriaReview())
    reveal("Aria non è collegata in questa versione. Non viene inviato nulla.")
    rule.onNodeWithText("Riassunto").assertDoesNotExist()
    rule.onNodeWithText("Grammatica").assertDoesNotExist()
    rule.onNodeWithText("Domanda").assertDoesNotExist()
    reveal("Ricerca locale")
    rule.onNode(hasSetTextAction()).performTextInput("onde")
    rule.onNode(hasSetTextAction()).assertContentDescriptionEquals("Trova una nota")
    rule.runOnIdle {
      assertEquals("onde", review.query)
      review = review.copy(busy = true)
    }
    reveal("Ricerca in corso")
    rule.runOnIdle { review = review.copy(busy = false) }
    reveal("Nessuna nota trovata")
    rule.runOnIdle {
      review = review.copy(results = listOf(AriaSearchResult("first", "Onde"), AriaSearchResult("second", "Onde sonore")),
        issue = AriaIssue.INCOMPLETE_SEARCH)
    }
    reveal("Ricerca parziale")
    reveal("Onde sonore").assertHasClickAction().performClick()
    assertEquals(listOf("second"), opened)
    rule.runOnIdle { review = review.copy(issue = AriaIssue.UNAVAILABLE) }
    reveal("non è più disponibile")
    rule.onNodeWithText("Onde sonore").assertDoesNotExist()
    rule.runOnIdle { back.onBackPressed() }
    rule.waitForIdle()
    assertTrue(dismissed)
  }

  @Test fun textShortcutsShowOnlyTypedSelectionAndNeverOfferToSend() {
    show(AriaReview(notes = 1, selectedText = true, characters = 4, excerpt = "Moto", truncated = true,
      images = listOf(image(1))))
    reveal("Cerca").assertIsSelected()
    rule.onNodeWithText("Riassunto").assertIsNotSelected().requestFocus().performKeyInput { pressKey(Key.Enter) }
    reveal("Riassunto").assertIsSelected()
    reveal("Testo selezionato")
    reveal("4 caratteri")
    reveal("Nessuna trascrizione")
    reveal("Moto")
    reveal("Parte del testo")
    rule.onNode(isToggleable()).assertDoesNotExist()
    reveal("Solo testo digitato")
    rule.onNodeWithText("Invia").assertDoesNotExist()
    reveal("Grammatica").performClick().assertIsSelected()
    assertEquals(AriaAction.GRAMMAR, review.action)
    rule.runOnIdle { review = review.copy(issue = AriaIssue.EMPTY, characters = 0, excerpt = "", truncated = false) }
    reveal("Nessun testo digitato")
    rule.onNodeWithText("Domanda").performScrollTo().assertHasClickAction()
    rule.onNodeWithContentDescription("Chiudi").performClick()
    assertTrue(dismissed)
  }

  @Test @Config(qualifiers = "en-w320dp-h640dp-mdpi")
  fun multipleNotesAndIndependentImageChoicesAreAccessibleWithLargeRtlText() {
    show(AriaReview(notes = 2, images = listOf(image(3), image(7)), omittedImages = 3, unavailableImages = 1),
      largeRtl = true)
    reveal("Question").performClick()
    reveal("2 notes")
    reveal("2 visual areas")
    reveal("No transcripts")
    reveal("3 omitted areas in total")
    reveal("including 1 unavailable area")
    reveal("page 7").assertIsOn().requestFocus().performKeyInput { pressKey(Key.Enter) }
    reveal("page 7").assertIsOff()
    reveal("page 3").assertIsOn()
    reveal("1 visual area")
    assertEquals(listOf(1), toggled)
    reveal("page 7").performClick()
    reveal("page 7").assertIsOn()
    assertEquals(listOf(1, 1), toggled)
    rule.onNodeWithContentDescription("Close").requestFocus().performKeyInput { pressKey(Key.Enter) }
    assertTrue(dismissed)
  }

  @Test @Config(qualifiers = "en-w1100dp-h640dp-land-night-mdpi")
  fun keyboardReachesLastResultAndClosesTheRtlPanel() {
    val matches = List(200) { AriaSearchResult("note$it", "Physics $it") }
    show(AriaReview(query = "Physics", results = matches), largeRtl = true)
    assertTrue(rule.onNodeWithText("Aria").getUnclippedBoundsInRoot().right < 550.dp)
    rule.onNodeWithText("Physics 199").assertDoesNotExist()
    rule.onNode(hasScrollToIndexAction()).requestFocus().performKeyInput { pressKey(Key.MoveEnd) }
    rule.onNodeWithText("Physics 199").assertIsDisplayed().requestFocus().performKeyInput { pressKey(Key.Enter) }
    assertEquals(listOf("note199"), opened)
    rule.onRoot().performKeyInput { pressKey(Key.Escape) }
    assertTrue(dismissed)
  }

  @Test fun failedOrPendingReviewDoesNotShowOldTextOrAreas() {
    show(AriaReview(action = AriaAction.CHAT, notes = 1, busy = true, excerpt = "Bozza", images = listOf(image(1))))
    reveal("Preparazione")
    for ((issue, message) in listOf(
      AriaIssue.CHANGED to "La nota è cambiata",
      AriaIssue.UNAVAILABLE to "non è più disponibile",
      AriaIssue.UNREADABLE to "leggere gli appunti",
      AriaIssue.DRAFT to "Termina la registrazione",
      AriaIssue.LIMIT to "Seleziona meno note",
      AriaIssue.EMPTY to "Nessun testo o zona grafica",
    )) {
      rule.runOnIdle { review = review.copy(issue = issue, busy = false) }
      reveal(message)
      rule.onNodeWithText("Bozza").assertDoesNotExist()
      rule.onNodeWithText("pagina 1", substring = true).assertDoesNotExist()
    }
    assertTrue(opened.isEmpty() && toggled.isEmpty())
  }

  @Test @Config(qualifiers = "it-w1200dp-h800dp-land-mdpi")
  fun switchingFromEdgeToSheetPreservesQueryAndSelection() {
    show(AriaReview(notes = 1, query = "Moto ondoso", visibleArea = true))
    fun title() = rule.onNodeWithText("Aria").getUnclippedBoundsInRoot()
    assertTrue(title().left > 600.dp)
    val selected = SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(1, 3))
    rule.onNode(hasSetTextAction()).requestFocus().performTextInputSelection(TextRange(1, 3))
    rule.onNode(hasSetTextAction()).assert(selected)
    rule.runOnIdle { window = IntSize(900, 1200) }
    assertTrue(title().left < 600.dp)
    rule.onNode(hasSetTextAction()).assertTextContains("Moto ondoso").assert(selected)
    restoration.emulateSavedInstanceStateRestore()
    rule.onNode(hasSetTextAction()).assertTextContains("Moto ondoso").assert(selected)
    reveal("Domanda").performClick()
    reveal("Parte visibile")
    rule.runOnIdle { window = IntSize(700, 500) }
    assertTrue(title().left < 600.dp)
    rule.runOnIdle { window = IntSize(1200, 800) }
    assertTrue(title().left > 600.dp)
    reveal("Domanda").assertIsSelected()
    reveal("Parte visibile")
    reveal("Cerca").performClick()
    rule.onNode(hasSetTextAction()).assertTextContains("Moto ondoso")
  }
}
