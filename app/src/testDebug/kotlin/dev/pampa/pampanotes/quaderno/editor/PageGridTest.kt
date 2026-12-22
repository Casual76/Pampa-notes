package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** N2a · La griglia delle pagine: miniature limitate, tocchi, trascinamento, TalkBack, selezione e formati. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w411dp-h860dp-xhdpi")
class PageGridTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val pages = List(60) { NotePage(id = "p$it", width = 595f, height = 842f) }
  private val moves = mutableListOf<Pair<String, Int>>()
  private val opened = mutableListOf<Int>()
  private var started: String? = null
  private val renders = AtomicInteger()
  private val cancelled = AtomicInteger()
  private var hold = false

  /** Un renderer finto: conta i disegni e quelli annullati, e con [hold] non finisce mai. */
  private val thumbnails = PageThumbnails(maxBytes = 8 * 64 * 90 * 4) { page, _ ->
    renders.incrementAndGet()
    try {
      if (hold) awaitCancellation()
      Bitmap.createBitmap(64, 90, Bitmap.Config.ARGB_8888)
    } catch (stop: CancellationException) {
      cancelled.incrementAndGet()
      throw stop
    }
  }

  private fun show(large: Boolean = false, keyboard: Boolean = false, content: @Composable () -> Unit) {
    rule.setContent {
      if (keyboard) {
        val input = LocalInputModeManager.current
        SideEffect { input.requestInputMode(InputMode.Keyboard) }
      }
      CompositionLocalProvider(
        LocalDensity provides Density(LocalDensity.current.density, if (large) 2f else 1f),
        LocalLayoutDirection provides if (large) LayoutDirection.Rtl else LayoutDirection.Ltr,
      ) {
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

  private fun grid(
    selecting: Boolean = false, chosen: List<String> = emptyList(), large: Boolean = false, keyboard: Boolean = false,
  ) = show(large, keyboard) {
    PageGrid(pages, current = 0, thumbnails = thumbnails, selecting = selecting, chosen = chosen, editable = true,
      onOpen = { opened.add(it) }, onToggle = {}, onStartSelection = { started = it },
      onMove = { ids, target -> moves.add(ids.single() to target) })
  }

  private fun tile(number: Int) = rule.onNodeWithContentDescription(app.getString(R.string.qn_page, number, 60), substring = true)

  @Test fun sixtyPdfPagesScrollWithBoundedMemoryAndCancelWhatLeavesTheScreen() {
    grid()
    rule.waitForIdle()
    rule.onNode(hasScrollToIndexAction()).performScrollToIndex(59)
    rule.waitForIdle()
    rule.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
    rule.waitForIdle()
    assertTrue(renders.get() >= 12)
    assertTrue("cache ${thumbnails.bytes}", thumbnails.bytes <= 8 * 64 * 90 * 4)
  }

  @Test fun drawingsOfTilesScrolledAwayAreCancelled() {
    hold = true
    grid()
    rule.waitForIdle()
    val first = renders.get()
    assertTrue(first > 0)
    rule.onNode(hasScrollToIndexAction()).performScrollToIndex(59)
    rule.waitForIdle()
    assertTrue("cancelled ${cancelled.get()} of $first", cancelled.get() >= minOf(first, PageThumbnails.PARALLEL))
  }

  @Test fun aTapOpensThePageAndAHoldWithoutMovingStartsTheSelection() {
    grid()
    tile(3).performClick()
    rule.runOnIdle { assertEquals(listOf(2), opened) }
    tile(5).performTouchInput { longClick() }
    rule.runOnIdle {
      assertEquals("p4", started)
      assertTrue(moves.isEmpty())
    }
  }

  @Test fun holdingAndDraggingMovesThePageOnceWhereItIsDropped() {
    grid()
    val delta = tile(1).fetchSemanticsNode().boundsInRoot.center - tile(3).fetchSemanticsNode().boundsInRoot.center
    tile(3).performTouchInput {
      down(center)
      advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
      repeat(12) { moveBy(delta / 12f) }
      up()
    }
    rule.runOnIdle {
      assertEquals(listOf("p2" to 0), moves)
      assertNull(started)
    }
  }

  @Test fun talkBackMovesAPageEarlierOrLaterAndOpensIt() {
    grid(large = true)
    val node = tile(2).fetchSemanticsNode()
    val actions = node.config[SemanticsActions.CustomActions]
    assertEquals(listOf(app.getString(R.string.qpage_move_earlier), app.getString(R.string.qpage_move_later),
      app.getString(R.string.qpage_go)), actions.map { it.label })
    rule.runOnIdle {
      actions[1].action()
      actions[0].action()
      actions[2].action()
    }
    assertEquals(listOf("p1" to 2, "p1" to 0), moves)
    assertEquals(listOf(1), opened)
    assertEquals(app.getString(R.string.qpage_go), node.config[SemanticsActions.OnClick].label)
    val first = tile(1).fetchSemanticsNode().config[SemanticsActions.CustomActions]
    assertEquals(listOf(app.getString(R.string.qpage_move_later), app.getString(R.string.qpage_go)), first.map { it.label })
  }

  @Test fun inSelectionATileIsACheckboxAndTheOpenPageIsAnnounced() {
    grid(selecting = true, chosen = listOf("p0"))
    // Uno stato qui direbbe «pagina aperta» al posto di «selezionata»: TalkBack ne legge uno solo.
    tile(1).assertIsOn().assertContentDescriptionContains(app.getString(R.string.qpage_current), substring = true)
      .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
    tile(2).assertIsOff()
  }

  /** Con la sessione vera: scegliere, eliminare, spostare in un punto e aggiungere una pagina orizzontale. */
  @Test fun theSheetDeletesMovesAndAddsPagesInOneStepEach() {
    val book = NotebookDocument(paginated = true, pages = List(6) { NotePage(id = "q$it", paper = Paper.RULED) })
    val session = NotebookSession(book) { next, _ -> next.copy(revision = next.revision + 1) }
    var open by mutableStateOf(true)
    show {
      val state by session.state.collectAsState()
      PageList(state, session, open, media = dev.pampa.pampanotes.quaderno.media.NotebookMedia(app,
        dev.pampa.pampanotes.core.quaderno.storage.NotebookStore(java.io.File(app.filesDir, "grid"))),
        thumbnails = thumbnails) { open = false }
    }
    rule.onNodeWithContentDescription(app.getString(R.string.qpage_select)).performClick()
    rule.onNodeWithContentDescription(app.getString(R.string.qn_page, 3, 6)).performClick()
    rule.onNodeWithContentDescription(app.getString(R.string.qpage_move)).performClick()
    rule.onNodeWithText(app.getString(R.string.qpage_at_end)).performClick()
    rule.runOnIdle { assertEquals(listOf("q1", "q3", "q4", "q5", "q0", "q2"), session.state.value.document.pages.map { it.id }) }
    rule.onNodeWithContentDescription(app.getString(R.string.qpage_select)).performClick()
    rule.onNodeWithContentDescription(app.getString(R.string.qn_page, 2, 6)).performClick()
    rule.onNodeWithContentDescription(app.getString(R.string.qpage_delete)).performClick()
    rule.onAllNodes(hasText(app.getString(R.string.qpage_delete)) and hasClickAction()).onLast().performClick()
    rule.runOnIdle { assertEquals(4, session.state.value.document.pages.size) }
    session.undo()
    rule.runOnIdle { assertEquals(6, session.state.value.document.pages.size) }
    rule.onNodeWithContentDescription(app.getString(R.string.qn_add_page)).performClick()
    rule.onNodeWithText(app.getString(R.string.qpage_a4_landscape)).performClick()
    rule.runOnIdle {
      val page = session.state.value.page
      assertTrue(page.width > page.height)
      assertEquals(Paper.RULED, page.paper)
      assertEquals(7, session.state.value.document.pages.size)
      assertFalse(open)
    }
  }

  /** Recensione N2a · Un tremito sotto la soglia del tocco non è un trascinamento: si comincia a scegliere. */
  @Test fun aTremorUnderTheTouchSlopStillStartsTheSelection() {
    grid()
    tile(5).performTouchInput {
      down(center)
      advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
      moveBy(Offset(1f, .5f))
      up()
    }
    rule.runOnIdle {
      assertEquals("p4", started)
      assertTrue(moves.isEmpty())
    }
  }

  /** Recensione N2a · Fermi al bordo la griglia scorre, e la pagina cade sotto il dito, non dove stava prima. */
  @Test fun holdingStillAtTheEdgeScrollsAndDropsUnderTheFinger() {
    grid()
    val bounds = rule.onNode(hasScrollToIndexAction()).fetchSemanticsNode().boundsInRoot
    val start = tile(1).fetchSemanticsNode().boundsInRoot
    tile(1).performTouchInput {
      down(center)
      advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
      val target = Offset(center.x, bounds.bottom - start.top - 8f)
      val from = center
      // Passi più corti della soglia del tocco, come un dito vero: lo scorrimento della griglia non li prende.
      val steps = ((target - from).getDistance() / 6f).toInt()
      repeat(steps) { moveTo(from + (target - from) * ((it + 1f) / steps), delayMillis = 4) }
      advanceEventTime(2_500)
      up()
    }
    rule.runOnIdle {
      val (id, target) = moves.single()
      assertEquals("p0", id)
      assertTrue("target $target", target >= 40)
      assertNull(started)
    }
  }

  /** Recensione N2a · Da tastiera: Tab arriva alla prima pagina, Ctrl+frecce la spostano, Invio la apre. */
  @Test fun theKeyboardReachesAPageMovesAndOpensIt() {
    grid(keyboard = true)
    rule.waitForIdle()
    rule.onRoot().performKeyInput { pressKey(Key.Tab) }
    tile(1).assertIsFocused()
    rule.onRoot().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.DirectionRight) } }
    rule.runOnIdle { assertEquals(listOf("p0" to 1), moves) }
    rule.onRoot().performKeyInput { pressKey(Key.Enter) }
    rule.runOnIdle { assertEquals(listOf(0), opened) }
  }

  /** Recensione N2a · La griglia si apre sulla pagina mostrata, poi resta dove l'ha portata chi scorre. */
  @Test fun afterOpeningTheGridStaysWhereTheUserScrolled() {
    var current by mutableIntStateOf(40)
    show {
      PageGrid(pages, current, thumbnails, selecting = false, chosen = emptyList(), editable = true,
        onOpen = {}, onToggle = {}, onStartSelection = {}, onMove = { _, _ -> })
    }
    tile(41).assertIsDisplayed()
    rule.onNode(hasScrollToIndexAction()).performScrollToIndex(4)
    tile(5).assertIsDisplayed()
    // Una pagina spostata o eliminata cambia il numero della pagina mostrata: la griglia non deve tornare lì.
    rule.runOnIdle { current = 39 }
    rule.waitForIdle()
    tile(5).assertIsDisplayed()
  }

  /** Recensione N2a · In sola lettura non si offre «Seleziona» né gli spostamenti. */
  @Test fun readOnlyTilesOfferNeitherSelectionNorMoves() {
    show {
      PageGrid(pages, 0, thumbnails, selecting = false, chosen = emptyList(), editable = false,
        onOpen = { opened.add(it) }, onToggle = {}, onStartSelection = { started = it }, onMove = { _, _ -> })
    }
    val node = tile(2).fetchSemanticsNode()
    assertFalse(node.config.contains(SemanticsActions.OnLongClick))
    assertEquals(listOf(app.getString(R.string.qpage_go)), node.config[SemanticsActions.CustomActions].map { it.label })
    tile(2).performTouchInput { longClick() }
    rule.runOnIdle { assertNull(started) }
  }

  /** Recensione N2a · Scegliendo, tenere premuto aggiunge la pagina; trascinarne una scelta sposta tutto il gruppo. */
  @Test fun inSelectionAHoldAddsAndDraggingAChosenPageMovesTheWholeGroup() {
    val book = NotebookDocument(paginated = true, pages = List(6) { NotePage(id = "q$it") })
    val session = NotebookSession(book) { next, _ -> next.copy(revision = next.revision + 1) }
    show {
      val state by session.state.collectAsState()
      PageList(state, session, true, media = dev.pampa.pampanotes.quaderno.media.NotebookMedia(app,
        dev.pampa.pampanotes.core.quaderno.storage.NotebookStore(java.io.File(app.filesDir, "group"))),
        thumbnails = thumbnails) {}
    }
    fun page(number: Int) = rule.onNodeWithContentDescription(app.getString(R.string.qn_page, number, 6), substring = true)
    rule.onNodeWithContentDescription(app.getString(R.string.qpage_select)).performClick()
    page(1).performClick()
    page(2).performClick()
    page(4).performTouchInput { longClick() }
    rule.onNodeWithText(app.resources.getQuantityString(R.plurals.qpage_selected, 2, 2)).assertExists()
    page(2).assertIsOn()
    page(4).assertIsOn()
    val delta = page(1).fetchSemanticsNode().boundsInRoot.center - page(4).fetchSemanticsNode().boundsInRoot.center
    page(4).performTouchInput {
      down(center)
      advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
      // Passi più corti della soglia del tocco, come un dito vero: nel foglio la quarta pagina può stare nella riga
      // sotto, e lo scorrimento della griglia prenderebbe un passo verticale più lungo della soglia.
      val steps = (delta.getDistance() / 6f).toInt().coerceAtLeast(1)
      repeat(steps) { moveBy(delta / steps.toFloat(), delayMillis = 4) }
      up()
    }
    rule.runOnIdle {
      assertEquals(listOf("q1", "q3", "q0", "q2", "q4", "q5"), session.state.value.document.pages.map { it.id })
    }
  }
}
