package dev.pampa.pampanotes.quaderno.library

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidGlassContainerDiagnostics
import dev.antigravity.fluidengine.ui.fluid.FluidGlassFlightRecord
import dev.antigravity.fluidengine.ui.glass.backdrop.FluidGlassDiagnostics
import dev.antigravity.fluidengine.ui.page.FluidPageHost
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.storage.NotebookCatalog
import dev.pampa.pampanotes.quaderno.LibraryLayout
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.time.Duration
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w360dp-h740dp-mdpi")
class LibraryBarTest {
  @get:Rule val rule = createComposeRule()
  private val now = System.currentTimeMillis()
  private var tree by mutableStateOf(
    LibraryPreferences().put("physics", LibraryFolder("Fisica")).put("lab", LibraryFolder("Laboratorio", "physics")).visit("lab"),
  )
  private val notes = listOf(
    NoteInfo(id = "a", title = "Spettri", folderId = "lab", createdAt = now),
    NoteInfo(id = "b", title = "Ottica", folderId = "lab", createdAt = now),
    NoteInfo(id = "t", title = "Vecchia", folderId = "lab", createdAt = now, trashedAt = now),
  )
  private var created = 0
  private var clock = 0L
  private var seen = 0L
  private val frames = mutableListOf<Journey>()
  @Before fun start() {
    FluidGlassDiagnostics.resetForTesting()
    FluidGlassContainerDiagnostics.resetForTesting()
    FluidGlassDiagnostics.enabled = true
    FluidGlassDiagnostics.forceShaderVerdictsForTesting(accept = true)
  }

  @After fun stop() {
    val warnings = FluidGlassContainerDiagnostics.totalOrderWarnings
    FluidGlassDiagnostics.enabled = false
    FluidGlassDiagnostics.resetForTesting()
    FluidGlassContainerDiagnostics.resetForTesting()
    assertEquals("un id scritto dopo il vetro", 0L, warnings)
  }

  private class Journey(val at: Long, val flights: List<FluidGlassFlightRecord>) {
    // The selection capsule at the bottom can start on the same frame as the toolbar.
    // Never use its trajectory as proof of movement on the top row.
    val top = flights.isNotEmpty() && flights.all { flight ->
      listOfNotNull(flight.fromId, flight.toId, flight.bornFromId, flight.mergesIntoId).all { id ->
        val text = id.toString()
        text.contains("ToolbarFieldId") ||
          text.startsWith("FluidToolbarGlassId(") && text.substringAfter('(').substringBeforeLast('#')
            .split(',').none { it in setOf("move-notes", "trash", "cover", "more", "restore", "purge") }
      }
    }
  }

  private var lastArrival = 0L
  private val arrivals = mutableListOf<Long>()

  private fun advance(ms: Long) {
    val diagnostics = FluidGlassContainerDiagnostics
    repeat((ms / 16).toInt()) {
      Snapshot.sendApplyNotifications()
      rule.mainClock.advanceTimeBy(16)
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
      clock += 16
      val total = diagnostics.totalJourneys + diagnostics.totalRetargets
      if (total != seen) frames += Journey(clock, diagnostics.lastJourney)
      seen = total
      if (diagnostics.totalArrivals != lastArrival) arrivals += clock
      lastArrival = diagnostics.totalArrivals
    }
  }

  private fun settle() = advance(1_008)

  private fun scene(reduced: Boolean = false, keyboard: Boolean = false, largeRtl: Boolean = false) {
    rule.setContent {
      PampaTheme(remember { EngineSettings(reducedMotion = reduced) }) {
        if (keyboard) {
          val input = LocalInputModeManager.current
          SideEffect { input.requestInputMode(InputMode.Keyboard) }
        }
        CompositionLocalProvider(
          LocalLayoutDirection provides if (largeRtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
          LocalDensity provides Density(LocalDensity.current.density, if (largeRtl) 2f else 1f),
        ) {
          val guard = remember { LibraryToolbarTouches() }
          val storage = LibraryStorage(tree, false, false, {}, { tree = it(tree) })
          FluidPageHost(stack = listOf("library"), onBack = {}, modifier = Modifier.libraryToolbarHost(guard)) {
            LibrarySurface(Modifier) {
              LibraryBrowser(storage, NotebookCatalog(notes, 0), remember { LibraryNotes(notes) }, { _, _ -> created++ }, {}, {}, {},
                { _, _ -> }, {}, onNewPaged = null, onManage = { _, _ -> }, search = { emptySet() }, onAria = {}, onTranscribe = null,
                extras = LibraryExtras(toolbar = guard, layout = LibraryLayout.LIST, onEmptyTrash = {}))
            }
          }
        }
      }
    }
    rule.waitForIdle()
    rule.mainClock.autoAdvance = false
    settle()
    frames.clear()
  }

  private fun command(text: String) = (hasContentDescription(text) or hasText(text)) and hasClickAction()
  private fun inBar(node: SemanticsNode) = node.boundsInRoot.top < 10f && node.boundsInRoot.bottom < 120f
  private fun top(text: String) = rule.onAllNodes(command(text)).fetchSemanticsNodes().filter(::inBar)
  private fun pressTop(text: String) {
    val nodes = rule.onAllNodes(command(text))
    val index = nodes.fetchSemanticsNodes().indexOfFirst(::inBar)
    assertTrue(text, index >= 0)
    nodes[index].performSemanticsAction(SemanticsActions.OnClick)
  }

  private fun tap(point: Offset) = rule.onRoot().performTouchInput { click(point) }

  private fun select() {
    pressTop("Altro")
    advance(608)
    frames.clear()
    rule.onNode(command("Seleziona")).performSemanticsAction(SemanticsActions.OnClick)
  }

  @Test fun selectionKeepsTheBackButtonAndRetiresTheOldActions() {
    scene()
    val old = top("Nuova nota").single().boundsInRoot.center
    select()
    advance(64)
    val flights = frames.single { it.top }.flights
    assertTrue(flights.any { it.fromId == it.toId && "fluid:back" in it.fromId.toString() })
    assertTrue(flights.any { "fluid:selection#" in it.toId.toString() && it.change == "BornFromNeighbour" })
    for (gone in listOf("Nuova nota", "Apri cartelle e viste", "Cerca in tutte le note", "Altro")) {
      assertTrue(gone, top(gone).isEmpty())
    }
    val live = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
    assertTrue(rule.onAllNodes(live).fetchSemanticsNodes().isNotEmpty())
    tap(old)
    settle()
    assertEquals(1, top("Seleziona tutto").size)
    pressTop("Annulla")
    advance(48)
    assertTrue(top("Seleziona tutto").isEmpty())
  }

  @Test @Config(qualifiers = "it-w1280dp-h800dp-mdpi")
  fun emptyTrashComesFromTheCreateButton() {
    scene()
    rule.onNode(command("Cestino")).performSemanticsAction(SemanticsActions.OnClick)
    settle()
    val button = frames.single { it.top }.flights.single { "empty-trash" in it.toId.toString() }
    assertEquals("BornFromNeighbour", button.change)
    assertTrue("(new#" in button.bornFromId.toString())
    rule.onAllNodesWithContentDescription("Cerca in tutte le note").assertCountEquals(0)
  }

  private fun leaveResults(tablet: Boolean) {
    scene()
    pressTop("Cerca in tutte le note")
    settle()
    rule.onNode(hasSetTextAction()).performTextReplacement("Spe")
    advance(320)
    rule.onNode(hasSetTextAction()).performImeAction()
    settle()
    val old = top("Altro").single().boundsInRoot.center
    if (!tablet) {
      pressTop("Cerca in tutte le note")
      settle()
    }
    frames.clear()
    arrivals.clear()
    val start = clock
    if (tablet) {
      rule.onAllNodes(hasText("Laboratorio", substring = true) and hasClickAction())
        .onFirst().performSemanticsAction(SemanticsActions.OnClick)
    } else {
      rule.onNode(command("Chiudi la ricerca")).performSemanticsAction(SemanticsActions.OnClick)
    }
    advance(64)
    tap(old)
    advance(272)
    tap(old)
    settle()
    val moving = frames.first { it.top }
    assertTrue(moving.at <= start + 64)
    assertTrue(arrivals.first { it > moving.at } > start + 336)
    assertEquals(0, created)
    tap(top("Nuova nota").single().boundsInRoot.center)
    advance(32)
    assertEquals(1, created)
  }

  @Test fun closingTheSearchDoesNotCreateANote() = leaveResults(tablet = false)
  @Test @Config(qualifiers = "it-w1280dp-h800dp-mdpi")
  fun returningToTheFolderDoesNotCreateANote() = leaveResults(tablet = true)

  @Test fun enterOnSelectTransfersFocusToTheSelectionRow() {
    scene(keyboard = true)
    for (label in listOf("Altro", "Seleziona")) {
      rule.onNode(command(label)).performSemanticsAction(SemanticsActions.RequestFocus)
      advance(48)
      rule.onRoot().performKeyInput { pressKey(Key.Enter) }
      settle()
    }
    rule.onNode((command("Annulla") or command("Seleziona tutto")) and isFocused()).assertExists()
    rule.onRoot().performKeyInput {
      keyDown(Key.CtrlLeft)
      pressKey(Key.A)
      keyUp(Key.CtrlLeft)
    }
    settle()
    assertTrue(top("Deseleziona tutto").isNotEmpty())
    rule.onRoot().performKeyInput { pressKey(Key.Escape) }
    settle()
    assertTrue(top("Annulla").isEmpty())
    assertTrue(top("Nuova nota").isNotEmpty())
  }

  @Test fun navigatingFromTheRootDoesNotActivateTheIncomingBackButton() {
    tree = LibraryPreferences().put("physics", LibraryFolder("Fisica")).put("lab", LibraryFolder("Laboratorio", "physics"))
    scene()
    val drawer = top("Apri cartelle e viste").single().boundsInRoot.center
    rule.onAllNodes(hasText("Fisica", substring = true) and hasClickAction()).onFirst()
      .performSemanticsAction(SemanticsActions.OnClick)
    advance(336)
    tap(drawer)
    settle()
    assertEquals("physics", tree.lastPath.last())
    assertTrue(rule.onAllNodes(hasText("Preferiti", substring = true)).fetchSemanticsNodes().isEmpty())
    tap(top("Indietro").single().boundsInRoot.center)
    settle()
    assertEquals(NoteInfo.ROOT, tree.lastPath.last())
  }

  @Test fun keyboardSelectionAndEscapeWithLargeTextAndRtl() {
    scene(keyboard = true, largeRtl = true)
    rule.onAllNodes(hasText("Spettri", substring = true) and hasClickAction()).onFirst()
      .performSemanticsAction(SemanticsActions.RequestFocus)
    advance(48)
    rule.onRoot().performKeyInput { keyDown(Key.CtrlLeft); pressKey(Key.A); keyUp(Key.CtrlLeft) }
    settle()
    rule.onNode(command("Deseleziona tutto")).assertExists()
    assertTrue(frames.any { it.top })
    rule.onRoot().performKeyInput { pressKey(Key.Escape) }
    settle()
    assertTrue(top("Annulla").isEmpty())
    rule.onNode(isFocused()).assertExists()
  }

  @Test fun reducedMotionDoesNotDelayTaps() {
    scene(reduced = true)
    val old = top("Nuova nota").single().boundsInRoot.center
    select()
    settle()
    assertFalse(frames.any { it.top })
    pressTop("Annulla")
    advance(64)
    tap(old)
    advance(32)
    assertEquals(1, created)
  }
}
