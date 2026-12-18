package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.RectF
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.quaderno.tools.DockCapsule
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.ui.theme.PampaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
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
class PageTransferPanelTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val stroke = PenStroke(points = InkPoints.Builder().apply {
    add(20f, 20f, 0)
    add(70f, 20f, 30)
  }.build())
  private val photo = PageImage(asset = Asset("a".repeat(64), 100, "image/png"),
    left = 30f, top = 18f, width = 8f, height = 4f)
  private val source = NotePage(strokes = listOf(stroke), images = listOf(photo))
  private val pdf = NotePage(pdf = PdfBackground(Asset("b".repeat(64), 200, "application/pdf"), 6))
  private val typed = NotePage(text = PageText(" \n   Appunti\nSeconda riga"))
  private var note by mutableStateOf(NotebookDocument(paginated = true, pages = listOf(pdf, source, typed)))
  private var selection by mutableStateOf<Set<String>>(mutableSetOf(stroke.id, photo.id))
  private val work = SelectionWork()
  private val requests = mutableListOf<Triple<Set<String>, String, Boolean>>()

  private fun show(rtl: Boolean = true, content: @Composable BoxScope.() -> Unit) {
    rule.setContent {
      val input = LocalInputModeManager.current
      SideEffect { input.requestInputMode(InputMode.Keyboard) }
      CompositionLocalProvider(LocalDensity provides Density(1f, 2f),
        LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            Box(Modifier.fillMaxSize()) {
              content()
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }
    }
  }

  private fun dock(rtl: Boolean = true) = show(rtl) {
    DockCapsule(Modifier.align(Alignment.BottomCenter)) {
      selectionDock(note, source, selection, RectF(18f, 18f, 72f, 22f), { _, _ -> null }, false,
        onChange = { _, _ -> fail("Unexpected local edit") }, onFailure = { fail("Unexpected error") },
        dismiss = { fail("Selection cleared") },
        work = work, onTransfer = { ids, page, copy -> requests.add(Triple(ids, page, copy)) })
    }
  }

  private fun action(id: Int) = rule.onNodeWithContentDescription(app.getString(id))
  private fun button(id: Int, vararg args: Any) = rule.onNodeWithText(app.getString(id, *args))
  private fun SemanticsNodeInteraction.enter() = requestFocus().performKeyInput { pressKey(Key.Enter) }

  private val media by lazy {
    dev.pampa.pampanotes.quaderno.media.NotebookMedia(app,
      dev.pampa.pampanotes.core.quaderno.storage.NotebookStore(java.io.File(app.filesDir, "transfer-media")))
  }

  /** N2a · La griglia al posto dell'elenco: da tastiera, al 200% e in RTL, si arriva a scegliere e duplicare. */
  @Test fun theGridOffersAddAndSelectionCommandsFromTheKeyboard() {
    val session = NotebookSession(note) { next, _ -> next.copy(revision = next.revision + 1) }
    session.showPage(1)
    var visible by mutableStateOf(true)
    show {
      val state by session.state.collectAsState()
      PageList(state, session, visible, media) { visible = false }
    }
    listOf(R.string.qn_add_page, R.string.qpage_select).forEach { action(it).assertIsDisplayed() }
    action(R.string.qpage_select).enter()
    rule.waitForIdle()
    listOf(R.string.qpage_duplicate, R.string.qpage_move, R.string.qpage_delete, R.string.qpage_done)
      .forEach { action(it).assertIsDisplayed().assertWidthIsAtLeast(48.dp) }
    action(R.string.qpage_duplicate).enter()
    rule.waitUntil(5_000) { session.state.value.document.pages.size == 4 }
    // D64 · La copia si apre: subito dopo l'originale, e il foglio delle pagine si chiude.
    assertEquals(2, session.state.value.index)
    assertNotEquals(source.id, session.state.value.page.id)
    rule.runOnIdle { assertFalse(visible) }
  }

  @Test fun optionalCommandsStayHiddenWhenNoHandlerIsAvailable() {
    val session = NotebookSession(note) { _, _ -> error("Unexpected edit") }
    var visible by mutableStateOf(true)
    show {
      DockCapsule(Modifier.align(Alignment.BottomCenter)) {
        selectionDock(note, source, selection, null, { _, _ -> null }, false,
          onChange = { _, _ -> fail() }, onFailure = { fail() }, dismiss = {})
      }
      PageList(session.state.value, session, visible, media) { visible = false }
    }
    action(R.string.qn_page_duplicate).assertDoesNotExist()
    rule.onRoot().performKeyInput { pressKey(Key.Escape) }
    action(R.string.qn_add_page).assertDoesNotExist()
    action(R.string.qn_duplicate).assertIsDisplayed()
    action(R.string.qn_transfer_copy).assertDoesNotExist()
    action(R.string.qn_transfer_move).assertDoesNotExist()
  }

  @Test fun copyRequiresAnExplicitTargetAndConfirmationAndCapturesTheMixedSelection() {
    dock()
    listOf(R.string.qn_transform_selection, R.string.qn_duplicate, R.string.qn_transfer_copy,
      R.string.qn_transfer_move, R.string.qn_delete, R.string.qn_clear_selection).forEach {
      action(it).assertIsDisplayed().assertWidthIsAtLeast(48.dp)
    }
    action(R.string.qn_transfer_copy).performClick()
    button(R.string.qn_page, 2, 3).assertDoesNotExist()
    button(R.string.qn_transfer_copy_action).assertIsNotEnabled()
    button(R.string.qn_page_pdf, 7).assertIsDisplayed().performClick()
    button(R.string.qn_page, 1, 3).assertIsSelected()
    button(R.string.qn_transfer_copy_to, 1).assertIsEnabled()
    rule.onNodeWithText("Appunti").performScrollTo().performClick()
    assertTrue(requests.isEmpty())
    button(R.string.qn_transfer_copy_to, 3).assertIsDisplayed().performClick()
    rule.waitForIdle()
    assertEquals(listOf(Triple(setOf(stroke.id, photo.id), typed.id, true)), requests)
    assertNotSame(selection, requests.single().first)
  }

  @Test @Config(qualifiers = "en-w360dp-h720dp-mdpi")
  fun keyboardMovesToTheLastPageByIdEvenInALongList() {
    val last = typed.copy(text = PageText("Last page"))
    note = note.copy(pages = listOf(source) + List(98) { NotePage() } + last)
    dock(rtl = false)
    rule.onNodeWithContentDescription("Move to another page").enter()
    rule.onNode(hasScrollToIndexAction()).assertIsFocused().performKeyInput { pressKey(Key.MoveEnd) }
    rule.onNodeWithText("Last page").assertIsDisplayed().enter()
    assertTrue(requests.isEmpty())
    rule.onRoot().performKeyInput { pressKey(Key.Tab) }
    rule.onNodeWithText("Move to page 100").assertIsDisplayed().assertIsFocused()
      .performKeyInput { pressKey(Key.Enter) }
    rule.waitForIdle()
    assertEquals(listOf(Triple(selection, last.id, false)), requests)
  }

  @Test fun cancelAndEscapeLeaveNoDestinationEvenWithOnlyOneOtherPage() {
    note = note.copy(pages = listOf(source, pdf))
    dock()
    action(R.string.qn_transfer_move).performClick()
    button(R.string.qn_transfer_move_action).assertIsNotEnabled()
    button(R.string.qn_page_pdf, 7).performClick()
    button(R.string.qn_cancel).assertIsDisplayed().performClick()
    action(R.string.qn_transfer_move).enter()
    button(R.string.qn_transfer_move_action).assertIsNotEnabled()
    button(R.string.qn_page_pdf, 7).enter()
    rule.onRoot().performKeyInput { pressKey(Key.Escape) }
    button(R.string.qn_cancel).assertDoesNotExist()
    assertTrue(requests.isEmpty())
  }

  @Test fun escapeWorksAsSoonAsThePanelOpens() {
    dock()
    action(R.string.qn_transfer_copy).enter()
    button(R.string.qn_cancel).assertIsDisplayed()
    rule.onRoot().performKeyInput { pressKey(Key.Escape) }
    button(R.string.qn_cancel).assertDoesNotExist()
    assertTrue(requests.isEmpty())
  }

  @Test @Config(qualifiers = "it-w360dp-h400dp-mdpi")
  fun aShortWindowStillLeavesRoomForADestinationAndBothActions() {
    dock()
    action(R.string.qn_transfer_move).performClick()
    button(R.string.qn_page, 1, 3).assertIsDisplayed().performClick()
    button(R.string.qn_transfer_move_to, 1).assertIsDisplayed()
    button(R.string.qn_cancel).assertIsDisplayed()
    rule.onNode(hasScrollToIndexAction()).assertHeightIsAtLeast(48.dp)
  }

  @Test fun movingKeepsTheChosenIdWhenPageNumbersChange() {
    val annotated = pdf.copy(text = typed.text)
    note = note.copy(pages = listOf(annotated, source, typed))
    dock()
    action(R.string.qn_transfer_move).performClick()
    rule.onNodeWithText(app.getString(R.string.qn_page_pdf, 7) + "\nAppunti").performClick()
    button(R.string.qn_transfer_move_to, 1).assertIsEnabled()
    rule.runOnIdle { note = note.copy(pages = listOf(typed, source, annotated)) }
    button(R.string.qn_transfer_move_to, 3).assertIsDisplayed().performClick()
    rule.waitForIdle()
    assertEquals(listOf(Triple(selection, annotated.id, false)), requests)
  }

  @Test fun aRemovedDestinationOrAChangedSelectionCannotSubmitTheOldRequest() {
    dock()
    action(R.string.qn_transfer_move).performClick()
    button(R.string.qn_page_pdf, 7).performClick()
    rule.runOnIdle { note = note.copy(pages = listOf(source, typed)) }
    button(R.string.qn_transfer_move_action).assertIsNotEnabled()
    rule.onNodeWithText("Appunti").performClick()
    rule.runOnIdle { selection = setOf(photo.id) }
    button(R.string.qn_cancel).assertDoesNotExist()
    assertTrue(requests.isEmpty())
  }

  @Test fun singlePagesAndPendingWorkDoNotAllowAnotherTransfer() {
    val original = note
    note = note.copy(pages = listOf(source))
    dock()
    action(R.string.qn_transfer_copy).assertDoesNotExist()
    action(R.string.qn_transfer_move).assertDoesNotExist()
    val scope = CoroutineScope(StandardTestDispatcher())
    try {
      rule.runOnIdle {
        note = original
        work.submit(scope, selection, { source }, { _, _ -> fail() })
      }
      rule.onNodeWithContentDescription(app.getString(R.string.qn_working)).assertIsDisplayed()
      action(R.string.qn_duplicate).assertIsNotEnabled()
      action(R.string.qn_clear_selection).assertIsEnabled()
      rule.runOnIdle { work.cancel() }
      action(R.string.qn_transfer_copy).assertIsEnabled()
      action(R.string.qn_transfer_move).assertIsEnabled()
      assertTrue(requests.isEmpty())
    } finally {
      scope.cancel()
    }
  }
}
