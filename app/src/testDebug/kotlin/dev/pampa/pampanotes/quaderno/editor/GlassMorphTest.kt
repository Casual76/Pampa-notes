package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.RectF
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.glass.backdrop.FluidGlassDiagnostics
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.text.TextFormatting
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.playback.NotebookPlayer
import dev.pampa.pampanotes.quaderno.playback.Playback
import dev.pampa.pampanotes.quaderno.tools.DockCapsule
import dev.pampa.pampanotes.quaderno.tools.DockFace
import dev.pampa.pampanotes.quaderno.tools.DockKind
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import dev.pampa.pampanotes.quaderno.tools.NotebookWheel
import dev.pampa.pampanotes.core.quaderno.input.WheelPlacement
import dev.pampa.pampanotes.quaderno.tools.toolDock
import dev.pampa.pampanotes.ui.theme.PampaTheme
import io.mockk.mockk
import java.io.File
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

/**
 * Un tasto che si aggiunge nasce da un vicino e uno che se ne va ci rientra: lo dice il piano flottante dell'engine,
 * non un'animazione nostra. Come si vede lo decide il dispositivo; qui si prova chi nasce da chi.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w800dp-h900dp-mdpi")
class GlassMorphTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private var were = false

  @Before fun start() {
    FluidGlassDiagnostics.resetForTesting()
    FluidGlassContainerDiagnostics.resetForTesting()
    were = FluidGlassDiagnostics.enabled
    FluidGlassDiagnostics.enabled = true
    FluidGlassDiagnostics.forceShaderVerdictsForTesting(accept = true)
  }

  @After fun stop() {
    assertEquals("un id scritto dopo il vetro", 0L, FluidGlassContainerDiagnostics.totalOrderWarnings)
    FluidGlassDiagnostics.enabled = were
    FluidGlassDiagnostics.resetForTesting()
    FluidGlassContainerDiagnostics.resetForTesting()
  }

  private fun advance(ms: Long) {
    repeat((ms / 16).toInt() + 1) {
      rule.mainClock.advanceTimeBy(16)
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
    }
  }

  private var reduced = false
  private var keyboard = false
  private lateinit var inputManager: InputModeManager

  private fun scene(content: @Composable BoxScope.() -> Unit) {
    rule.setContent {
      PampaTheme(remember { EngineSettings(reducedMotion = reduced) }) {
        val backdrop = rememberGlassBackdrop()
        val host = rememberFluidGlassModalHostState()
        CompositionLocalProvider(LocalGlassBackdrop provides backdrop, LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().background(Color(0xFFDDE6EE)).glassBackdropSource(backdrop))
            Box(Modifier.fillMaxSize().padding(8.dp), content = content)
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.waitForIdle()
    advance(600)
    rule.mainClock.autoAdvance = false
  }

  /** Cambia lo stato e racconta il viaggio che ne parte. */
  private fun journey(change: () -> Unit): List<FluidGlassFlightRecord> {
    val before = FluidGlassContainerDiagnostics.totalJourneys
    change()
    Snapshot.sendApplyNotifications()
    advance(64)
    assertTrue("nessun viaggio", FluidGlassContainerDiagnostics.totalJourneys > before)
    return FluidGlassContainerDiagnostics.lastJourney
  }

  private fun settle() = advance(1_000)

  private fun List<FluidGlassFlightRecord>.born(id: String) = single { it.toId == id && it.fromId == null }.let {
    assertEquals(toString(), "BornFromNeighbour", it.change)
    it.bornFromId
  }

  private fun List<FluidGlassFlightRecord>.left(id: String) = single { it.fromId == id && it.toId == null }.let {
    assertEquals(toString(), "MergeIntoNeighbour", it.change)
    it.mergesIntoId
  }

  private fun List<FluidGlassFlightRecord>.kept() = filter { it.fromId != null && it.fromId == it.toId }.map { it.fromId }.toSet()

  private fun action(id: Int) = rule.onNodeWithContentDescription(app.getString(id))

  private fun header(wide: Boolean, reading: () -> Boolean, voice: () -> Boolean = { false }) = scene {
    NoteHeader(
      info = NoteInfo(title = "Kant"), namespace = rememberFluidGlassNamespace(), wide = wide, reading = reading(), back = {},
      rename = {}, review = {}, aria = {}, voice = if (voice()) ({}) else null, toggleReading = {}, fullScreen = {},
      menu = {}, switch = {},
    )
  }

  @Test fun insertLeavesIntoTheReadingToggleAndComesBackFromIt() {
    var reading by mutableStateOf(false)
    header(wide = true, reading = { reading })
    val leaving = journey { reading = true }
    assertEquals(leaving.toString(), "reading", leaving.left("insert"))
    assertTrue(leaving.toString(), "back" in leaving.kept())
    settle()
    assertEquals("reading", journey { reading = false }.born("insert"))
  }

  @Test fun voiceIsBornFromAriaWithoutMovingWhatStaysOnTheRight() {
    var voice by mutableStateOf(false)
    header(wide = true, reading = { false }, voice = { voice })
    val options = action(R.string.qn_options).getUnclippedBoundsInRoot()
    val born = journey { voice = true }
    assertTrue(born.toString(), born.born("voice") in setOf("aria", "reading"))
    assertEquals(options, action(R.string.qn_options).getUnclippedBoundsInRoot())
  }

  @Test @Config(qualifiers = "it-w360dp-h740dp-mdpi")
  fun onAPhoneInsertBecomesEditInTheSamePlace() {
    var reading by mutableStateOf(false)
    header(wide = false, reading = { reading })
    val insert = action(R.string.qn_insert).getUnclippedBoundsInRoot()
    reading = true
    Snapshot.sendApplyNotifications()
    settle()
    assertEquals(insert, action(R.string.qn_reading_leave).getUnclippedBoundsInRoot())
    action(R.string.qn_insert).assertDoesNotExist()
  }

  @Test fun theFirstBookmarkGivesBirthToTheArrowsFromTheStar() {
    var bookmarks by mutableStateOf(emptyList<Bookmark>())
    val player = mockk<NotebookPlayer>(relaxUnitFun = true)
    scene {
      PlaybackBar(player, Playback("p", 12_000, 60_000), follow = false, onFollow = {}, onAddBookmark = { _, _ -> },
        bookmarks = bookmarks, onJumpBookmark = {})
    }
    val star = rule.onNodeWithTag("qvoice:playback-bookmark").getUnclippedBoundsInRoot()
    val flights = journey { bookmarks = listOf(Bookmark("b", "", AudioAnchor("p", 5_000))) }
    assertEquals(flights.toString(), "add", flights.born("previous"))
    assertEquals(flights.toString(), "add", flights.born("next"))
    assertEquals(star, rule.onNodeWithTag("qvoice:playback-bookmark").getUnclippedBoundsInRoot())
  }

  @Test fun choosingPagesKeepsDuplicateAndTheLastButton() {
    val session = NotebookSession(NotebookDocument(paginated = true, pages = List(3) { NotePage() })) { next, _ -> next }
    val media = NotebookMedia(app, NotebookStore(File(app.filesDir, "morph-media")))
    scene {
      val state by session.state.collectAsState()
      PageList(state, session, true, media) {}
    }
    val flights = journey { action(R.string.qpage_select).performClick() }
    assertTrue(flights.toString(), flights.kept().containsAll(setOf("duplicate", "select")))
    for (id in listOf("move", "delete")) assertNotNull(flights.toString(), flights.born(id))
    for (id in listOf("add", "before", "rotate", "bookmark")) assertNotNull(flights.toString(), flights.left(id))
    settle()
    action(R.string.qpage_done).assertIsDisplayed()
  }

  private var selected by mutableStateOf(emptySet<String>())
  private var reading by mutableStateOf(false)
  private var eyedropper by mutableStateOf(false)
  private var typing by mutableStateOf(false)
  private var toolCalls = 0
  private var sheetCalls = 0
  private var dockHeight = 0

  private fun now(ms: Long, change: () -> Unit) {
    change()
    Snapshot.sendApplyNotifications()
    advance(ms)
  }

  /** Le capsule come le monta l'editor. */
  private fun dock() {
    val stroke = PenStroke(id = "s", points = InkPoints.Builder().apply { add(20f, 20f, 0); add(120f, 40f, 12) }.build())
    val page = NotePage(strokes = listOf(stroke))
    scene {
      Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { sheetCalls++ } })
      val scroll = rememberScrollState()
      DockCapsule(Modifier.align(Alignment.BottomCenter).onSizeChanged { dockHeight = it.height }, below = {
        if (typing) formattingDock(null, TextFormatting(TextStyle()), dark = false, pen = {}, undo = {}, redo = {},
          canUndo = false, canRedo = false, stacked = true) else null
      }, face = {
        when {
          reading -> null
          selected.isNotEmpty() -> selectionDock(NotebookDocument(pages = listOf(page)), page, selected,
            RectF(20f, 20f, 120f, 40f), { _, _ -> null }, false, onChange = { _, _ -> }, onFailure = {}, dismiss = {})
          else -> {
            val tools = toolDock(NotebookTools(EditorTool.PEN), { toolCalls++ }, dark = false, canUndo = true, canRedo = true,
              onUndo = { toolCalls++ }, onRedo = { toolCalls++ }, onWheel = { toolCalls++ }, scroll = scroll)
            if (eyedropper) eyedropperDock {} else tools
          }
        }
      })
    }
  }

  private val edits = mutableListOf<String>()

  private fun editingDock() {
    val ink = PenStroke(id = "s", points = InkPoints.Builder().apply { add(20f, 20f, 0); add(120f, 40f, 12) }.build())
    val page = NotePage(id = "a", strokes = listOf(ink))
    val note = NotebookDocument(paginated = true, pages = listOf(page, NotePage(id = "b")))
    scene {
      val input = LocalInputModeManager.current
      SideEffect {
        inputManager = input
        if (keyboard) input.requestInputMode(InputMode.Keyboard)
      }
      Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { sheetCalls++ } })
      val scroll = rememberScrollState()
      DockCapsule(Modifier.align(Alignment.BottomCenter)) {
        if (selected.isNotEmpty()) selectionDock(note, page, selected, RectF(20f, 20f, 120f, 40f), { _, _ -> null },
          false, onChange = { _, next -> edits.add(if (next.strokes.isEmpty()) "delete" else "duplicate") },
          onFailure = { fail("Unexpected rejection") }, dismiss = { selected = emptySet() },
          onCopy = { edits.add(if (it) "cut" else "copy") }, onTransfer = { _, _, _ -> }, onShare = { edits.add("share") })
        else {
          val dock = toolDock(NotebookTools(EditorTool.PEN), { toolCalls++ }, dark = false,
            canUndo = true, canRedo = true, onUndo = { edits.add("undo") }, onRedo = { edits.add("redo") },
            onWheel = {}, onKeyboard = {}, onToggleRuler = {}, onEyedropper = {}, scroll = scroll)
          if (eyedropper) eyedropperDock { eyedropper = false } else dock
        }
      }
    }
  }

  private fun pressCenter(id: Int) = action(id).performTouchInput { click(center) }

  @Test @Config(qualifiers = "it-w1280dp-h800dp-land-mdpi")
  fun anEarlyTapAtTheNewPositionCannotCutDeleteOrDuplicateBeforeTheIconArrives() {
    editingDock()
    now(48) { selected = setOf("s") }
    pressCenter(R.string.qn_delete)
    pressCenter(R.string.qn_cut_selection)
    advance(224)
    pressCenter(R.string.qn_delete)
    pressCenter(R.string.qn_duplicate)
    advance(96)
    assertTrue(edits.toString(), edits.isEmpty())
    assertEquals(0, sheetCalls)
    settle()
    pressCenter(R.string.qn_delete)
    pressCenter(R.string.qn_cut_selection)
    assertEquals(listOf("delete", "cut"), edits)
  }

  @Test @Config(qualifiers = "it-w1280dp-h800dp-land-mdpi")
  fun aSecondTapOnTheClosingEyedropperCannotUndoASavedStroke() {
    eyedropper = true
    editingDock()
    val cancel = action(R.string.qlotto4_eyedropper_cancel).getUnclippedBoundsInRoot()
    fun tap() = rule.onRoot().performTouchInput {
      click(Offset(cancel.left.toPx() + cancel.width.toPx() / 2, cancel.top.toPx() + cancel.height.toPx() / 2))
    }
    tap()
    advance(48)
    assertFalse(eyedropper)
    tap()
    pressCenter(R.string.qtools_redo)
    assertTrue(edits.toString(), edits.isEmpty())
    assertEquals(0, sheetCalls)
    // The eraser and other non-editing tools can still be chosen immediately.
    pressCenter(R.string.qtools_eraser)
    assertEquals(1, toolCalls)
    settle()
    pressCenter(R.string.qtools_undo)
    pressCenter(R.string.qtools_redo)
    assertEquals(listOf("undo", "redo"), edits)
  }

  @Test @Config(qualifiers = "it-w1280dp-h800dp-land-mdpi")
  fun aFastReturnToTheSelectionKeepsSemanticAndNonDestructiveCommandsAvailable() {
    editingDock()
    now(32) { selected = setOf("s") }
    now(32) { selected = emptySet() }
    now(32) { selected = setOf("s") }
    pressCenter(R.string.qn_cut_selection)
    pressCenter(R.string.qn_copy_selection)
    action(R.string.qn_delete).assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
    assertEquals(listOf("copy", "delete"), edits)
    assertEquals(0, sheetCalls)
    settle()
    pressCenter(R.string.qn_cut_selection)
    assertEquals(listOf("copy", "delete", "cut"), edits)
  }

  @Test @Config(sdk = [30], qualifiers = "it-w1280dp-h800dp-land-mdpi")
  fun belowAndroid13DeleteWaitsForTheContentFade() {
    editingDock()
    now(48) { selected = setOf("s") }
    pressCenter(R.string.qn_delete)
    assertTrue(edits.toString(), edits.isEmpty())
    advance(400)
    pressCenter(R.string.qn_delete)
    assertEquals(listOf("delete"), edits)
  }

  @Test @Config(qualifiers = "it-w1280dp-h800dp-land-mdpi")
  fun releasingAPressedDeleteAfterTheSelectionHasGoneCannotEditIt() {
    selected = setOf("s")
    editingDock()
    action(R.string.qn_delete).performTouchInput { down(center) }
    now(48) { selected = emptySet() }
    rule.onRoot().performTouchInput { up() }
    advance(48)
    assertTrue(edits.toString(), edits.isEmpty())
    assertEquals(0, sheetCalls)
    settle()
    pressCenter(R.string.qtools_undo)
    assertEquals(listOf("undo"), edits)
  }

  @Test @Config(qualifiers = "it-w1280dp-h800dp-land-mdpi")
  fun reducedMotionDoesNotDelayTheNewlyVisibleAction() {
    reduced = true
    editingDock()
    now(32) { selected = setOf("s") }
    pressCenter(R.string.qn_delete)
    assertEquals(listOf("delete"), edits)
  }

  @Test @Config(qualifiers = "ar-w360dp-h740dp-mdpi")
  fun theSelectionOnARightToLeftPhoneCanBeScrolledAndDismissedWhileItAppears() {
    editingDock()
    now(48) { selected = setOf("s") }
    action(R.string.qn_cut_selection).performScrollTo().assertIsDisplayed()
    pressCenter(R.string.qn_cut_selection)
    assertTrue(edits.toString(), edits.isEmpty())
    pressCenter(R.string.qn_clear_selection)
    advance(64)
    assertTrue(selected.isEmpty())
    assertTrue(edits.isEmpty())
    assertEquals(0, sheetCalls)
    settle()
    pressCenter(R.string.qtools_eraser)
    assertEquals(1, toolCalls)
  }

  @Test @Config(qualifiers = "it-w1280dp-h800dp-land-mdpi")
  fun releasingEnterOnTheOutgoingRedoCannotApplyIt() {
    keyboard = true
    editingDock()
    val redo = action(R.string.qtools_redo)
    redo.performSemanticsAction(SemanticsActions.RequestFocus)
    advance(16)
    redo.assertIsFocused().performKeyInput { keyDown(Key.Enter) }
    now(48) { selected = setOf("s") }
    redo.assertDoesNotExist()
    rule.onRoot().performKeyInput { keyUp(Key.Enter) }
    advance(128)
    assertTrue(edits.toString(), edits.isEmpty())
    val delete = action(R.string.qn_delete)
    delete.performSemanticsAction(SemanticsActions.RequestFocus)
    advance(16)
    delete.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
    advance(32)
    assertEquals(listOf("delete"), edits)
  }

  @Test @Config(qualifiers = "it-w1280dp-h800dp-land-mdpi")
  fun aNewSelectionAfterATapOnDismissWaitsForItsOwnDeleteButton() {
    editingDock()
    now(48) { selected = setOf("s") }
    action(R.string.qn_clear_selection).performTouchInput { down(center) }
    advance(32)
    rule.onRoot().performTouchInput { up() }
    advance(48)
    assertTrue(selected.isEmpty())
    now(48) { selected = setOf("s") }
    pressCenter(R.string.qn_delete)
    assertTrue(edits.toString(), edits.isEmpty())
    settle()
    pressCenter(R.string.qn_delete)
    assertEquals(listOf("delete"), edits)
  }

  @Test @Config(qualifiers = "it-w1280dp-h800dp-land-mdpi")
  fun reducedMotionDoesNotTurnTheSecondTapOnDismissIntoRedo() {
    reduced = true
    selected = setOf("s")
    editingDock()
    val close = action(R.string.qn_clear_selection).fetchSemanticsNode().boundsInRoot.center + Offset(10f, 0f)
    fun press(offset: Float) {
      rule.onRoot().performTouchInput { down(close + Offset(0f, offset)) }
      advance(64)
      rule.onRoot().performTouchInput { up() }
    }
    // The contacts differ by more than twice the touch slop but both hit Deselect.
    val original = action(R.string.qn_clear_selection).fetchSemanticsNode().boundsInRoot
    assertTrue(original.contains(close - Offset(0f, 17f)))
    assertTrue(original.contains(close + Offset(0f, 17f)))
    press(-17f)
    advance(80)
    assertTrue(selected.isEmpty())
    val redo = action(R.string.qtools_redo).fetchSemanticsNode().boundsInRoot
    assertTrue("The two targets should overlap", redo.contains(close + Offset(0f, 17f)))
    press(17f)
    settle()
    assertTrue(edits.toString(), edits.isEmpty())
    pressCenter(R.string.qtools_redo)
    assertEquals(listOf("redo"), edits)
  }

  @Test @Config(qualifiers = "it-w1280dp-h800dp-land-mdpi")
  fun aCopyPressSpanningTheEndOfTheResizeStillWorks() {
    editingDock()
    now(544) { selected = setOf("s") }
    action(R.string.qn_copy_selection).performTouchInput { down(center) }
    advance(80)
    rule.onRoot().performTouchInput { up() }
    advance(64)
    assertEquals(listOf("copy"), edits)
    assertEquals(0, sheetCalls)
  }

  @Test @Config(qualifiers = "it-w1280dp-h800dp-land-mdpi")
  fun switchingToAKeyboardWhileHoldingCopyDoesNotLoseTheTap() {
    editingDock()
    now(48) { selected = setOf("s") }
    val copy = action(R.string.qn_copy_selection)
    val node = copy.fetchSemanticsNode()
    rule.onRoot().performTouchInput { down(node.boundsInRoot.center) }
    advance(16)
    rule.runOnUiThread { inputManager.requestInputMode(InputMode.Keyboard) }
    advance(48)
    assertEquals(InputMode.Keyboard, inputManager.inputMode)
    assertEquals(node.id, copy.fetchSemanticsNode().id)
    rule.onRoot().performTouchInput { up() }
    advance(48)
    assertEquals(listOf("copy"), edits)
  }

  @Test @Config(qualifiers = "it-w1280dp-h800dp-land-mdpi")
  fun aTabAtTheInputModeChangeCannotSendEnterToCutInsteadOfShare() {
    editingDock()
    now(48) { selected = setOf("s") }
    rule.runOnUiThread { inputManager.requestInputMode(InputMode.Keyboard) }
    repeat(4) {
      rule.onRoot().performKeyInput { pressKey(Key.Tab) }
      advance(32)
    }
    assertEquals(InputMode.Keyboard, inputManager.inputMode)
    rule.onRoot().performKeyInput { pressKey(Key.Enter) }
    advance(64)
    assertEquals(listOf("share"), edits)
  }

  @Test fun theFormatCapsuleComesOutOfTheToolsWhichMakeRoomForIt() {
    dock()
    fun tools() = action(R.string.qtools_undo).getUnclippedBoundsInRoot()
    fun format() = action(R.string.qn_bold).getUnclippedBoundsInRoot()
    val before = tools()
    val alone = dockHeight
    fun glass(id: String) = FluidGlassContainerDiagnostics.lastRest.single { it.id == id }.bounds
    val where = glass("dock")
    val coming = journey { typing = true }
    assertEquals(coming.toString(), "dock", coming.born("below"))
    // Gli strumenti ci salgono da dov'erano, non ci saltano.
    assertEquals(coming.toString(), setOf<Any?>("dock"), coming.kept())
    settle()
    // Nel piano il vetro degli strumenti sale e quello nuovo sta dove stava lui: se il piano crescesse con le capsule,
    // gli strumenti ci salterebbero su senza viaggio.
    assertEquals(where.top, glass("below").top)
    assertEquals(where.bottom, glass("below").bottom)
    assertTrue("${glass("dock")} sopra $where", glass("dock").bottom < where.top)
    assertEquals("${tools()} sopra ${format()}", before.top, format().top)
    val step = format().top - tools().top
    assertEquals(before.top - step, tools().top)
    assertEquals(before.left, tools().left)
    assertEquals(alone + with(rule.density) { step.roundToPx() }, dockHeight)
    val leaving = journey { typing = false }
    assertEquals(leaving.toString(), "dock", leaving.left("below"))
    assertEquals(leaving.toString(), setOf<Any?>("dock"), leaving.kept())
    action(R.string.qn_bold).assertDoesNotExist()
    settle()
    assertEquals(before, tools())
    assertEquals(where, glass("dock"))
    assertEquals(alone, dockHeight)
  }

  @Test fun aTapWhileTheToolsRiseIsLostRatherThanGivenToTheWrongCommand() {
    var formatCalls = 0
    scene {
      Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { sheetCalls++ } })
      val scroll = rememberScrollState()
      DockCapsule(Modifier.align(Alignment.BottomCenter), below = {
        if (typing) DockFace(DockKind.Formatting, "f") { Box(Modifier.size(700.dp, 48.dp).clickable { formatCalls++ }) }
        else null
      }, face = {
        toolDock(NotebookTools(EditorTool.PEN), { toolCalls++ }, dark = false, canUndo = true, canRedo = true,
          onUndo = { toolCalls++ }, onRedo = { toolCalls++ }, onWheel = { toolCalls++ }, scroll = scroll)
      })
    }
    val undo = action(R.string.qtools_undo).getUnclippedBoundsInRoot()
    fun tapWhereUndoWas() = rule.onRoot().performTouchInput {
      click(Offset(undo.left.toPx() + undo.width.toPx() / 2, undo.top.toPx() + undo.height.toPx() / 2))
    }
    // A metà viaggio gli strumenti si vedono ancora lì, ma nel layout lì c'è già la capsula nuova.
    now(48) { typing = true }
    tapWhereUndoWas()
    advance(16)
    assertEquals("strumenti $toolCalls, formato $formatCalls, foglio $sheetCalls", listOf(0, 0, 0), listOf(toolCalls, formatCalls, sheetCalls))
    // Verso la fine del viaggio gli strumenti non sono ancora arrivati: il fermo dura quanto il viaggio, non un istante.
    advance(336)
    tapWhereUndoWas()
    advance(16)
    assertEquals("a 400 ms: strumenti $toolCalls, formato $formatCalls, foglio $sheetCalls", listOf(0, 0, 0),
      listOf(toolCalls, formatCalls, sheetCalls))
    settle()
    tapWhereUndoWas()
    advance(16)
    assertEquals(1, formatCalls)
    // Anche al ritorno, e appena arrivati si torna a rispondere.
    now(48) { typing = false }
    tapWhereUndoWas()
    advance(16)
    assertEquals(listOf(0, 1), listOf(toolCalls, formatCalls))
    advance(336)
    tapWhereUndoWas()
    advance(16)
    assertEquals("a 400 ms", listOf(0, 1), listOf(toolCalls, formatCalls))
    settle()
    tapWhereUndoWas()
    advance(16)
    assertEquals(1, toolCalls)
  }

  @Test fun theEmptyRoomAboveASingleCapsuleBelongsToTheSheet() {
    dock()
    val undo = action(R.string.qtools_undo).getUnclippedBoundsInRoot()
    rule.onRoot().performTouchInput { click(Offset(undo.left.toPx() + undo.width.toPx() / 2, undo.top.toPx() - 40.dp.toPx())) }
    rule.onRoot().performTouchInput { click(Offset(20.dp.toPx(), undo.top.toPx() + undo.height.toPx() / 2)) }
    assertEquals(2, sheetCalls)
    assertEquals(0, toolCalls)
  }

  @Test @Config(sdk = [30])
  fun belowAndroid13TheEdgeOfTheCapsuleIsNotTheSheets() {
    dock()
    val undo = action(R.string.qtools_undo).getUnclippedBoundsInRoot()
    // 3 dp sopra il bersaglio di «Annulla»: dentro il margine della capsula, fuori da ogni comando, e senza piano.
    rule.onRoot().performTouchInput { click(Offset(undo.left.toPx() + undo.width.toPx() / 2, undo.top.toPx() - 3.dp.toPx())) }
    advance(16)
    assertEquals(0, sheetCalls)
  }

  @Test fun comingBackAtOnceLeavesOneOfEachCommand() {
    dock()
    now(96) { selected = setOf("s") }
    now(16) { selected = emptySet() }
    rule.onAllNodesWithContentDescription(app.getString(R.string.qtools_undo)).assertCountEquals(1)
    action(R.string.qn_delete).assertDoesNotExist()
    action(R.string.qtools_undo).performTouchInput { click() }
    advance(16)
    assertEquals(1, toolCalls)
  }

  @Test fun aBurstOfChangesSettlesOnOneOfEachCommand() {
    dock()
    val undo = action(R.string.qtools_undo).getUnclippedBoundsInRoot()
    repeat(3) {
      now(64) { eyedropper = true }
      now(48) { selected = setOf("s") }
      now(32) { eyedropper = false; selected = emptySet() }
      now(16) { reading = true }
      now(80) { typing = true; reading = false }
      now(48) { typing = false }
    }
    settle()
    rule.onAllNodesWithContentDescription(app.getString(R.string.qtools_undo)).assertCountEquals(1)
    assertEquals(undo, action(R.string.qtools_undo).getUnclippedBoundsInRoot())
    action(R.string.qn_bold).assertDoesNotExist()
    action(R.string.qtools_undo).performTouchInput { click() }
    advance(16)
    assertEquals(1, toolCalls)
  }

  @Test fun commandsOnTheirWayOutDoNotTakeTouches() {
    dock()
    val places = listOf(R.string.qtools_wheel, R.string.qtools_redo, R.string.qtools_undo, R.string.qtools_eraser)
      .map { action(it).getUnclippedBoundsInRoot() }
    fun tapWhereTheyWere() = places.forEach { place ->
      rule.onRoot().performTouchInput { click(Offset(place.left.toPx() + place.width.toPx() / 2, place.top.toPx() + place.height.toPx() / 2)) }
    }
    // La capsula si ritira coi suoi comandi ancora dentro: si vedono, ma non rispondono più, nemmeno a TalkBack, e il
    // tocco non lo riceve il foglio.
    now(16) { reading = true }
    action(R.string.qtools_undo).assertDoesNotExist()
    tapWhereTheyWere()
    assertEquals(0, sheetCalls)
    assertEquals(0, toolCalls)
    settle()
    action(R.string.qtools_undo).assertDoesNotExist()
    tapWhereTheyWere()
    assertEquals("il posto è tornato del foglio", places.size, sheetCalls)
    now(1_000) { reading = false }
    now(16) { selected = setOf("s") }
    tapWhereTheyWere()
    assertEquals(0, toolCalls)
    now(1_000) { selected = emptySet() }
    tapWhereTheyWere()
    assertEquals(places.size, toolCalls)
  }

  @Test @Config(qualifiers = "it-w360dp-h740dp-mdpi")
  fun onAPhoneTheToolsStayWhereTheyWereScrolled() {
    dock()
    rule.mainClock.autoAdvance = true
    action(R.string.qtools_redo).performScrollTo()
    rule.mainClock.autoAdvance = false
    settle()
    val redo = action(R.string.qtools_redo).getUnclippedBoundsInRoot()
    now(1_000) { eyedropper = true }
    // «Contagocce attivo» lo dice già la pagina.
    rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.PaneTitle)).assertCountEquals(0)
    now(1_000) { eyedropper = false }
    assertEquals(redo, action(R.string.qtools_redo).getUnclippedBoundsInRoot())
    now(1_000) { selected = setOf("s") }
    now(1_000) { selected = emptySet() }
    assertEquals(redo, action(R.string.qtools_redo).getUnclippedBoundsInRoot())
  }

  @Test fun theDockIsOneGlassThatChangesWidthAndCommands() {
    dock()
    fun one(flights: List<FluidGlassFlightRecord>) {
      val flight = flights.single()
      assertEquals(flights.toString(), "Matched", flight.change)
      assertEquals(flight.fromId, flight.toId)
    }
    one(journey { selected = setOf("s") })
    // I comandi di prima non sono più raggiungibili già durante il cambio, quelli nuovi sì.
    action(R.string.qtools_undo).assertDoesNotExist()
    action(R.string.qn_delete).assertExists()
    settle()
    one(journey { selected = emptySet() })
    settle()
    one(journey { eyedropper = true })
    settle()
    action(R.string.qlotto4_eyedropper_cancel).assertIsDisplayed()
    action(R.string.qtools_undo).assertDoesNotExist()
    one(journey { eyedropper = false })
  }

  @Test fun thePaletteGrowsFromItsDockAndReturnsThroughTheSamePlane() {
    var wheel by mutableStateOf<WheelPlacement?>(null)
    var x = Float.NaN
    val tools = NotebookTools(EditorTool.PEN)
    scene {
      DockCapsule(
        Modifier.align(Alignment.BottomCenter).onSizeChanged { dockHeight = it.height },
        overSheet = {
          wheel?.let { placement ->
            Box(Modifier.fillMaxSize().padding(bottom = dockHeight.dp)) {
              NotebookWheel(placement, tools, {}, false, true, true, {}, {}, { wheel = null })
            }
          }
        },
      ) {
        toolDock(tools, {}, false, true, true, {}, {}, onWheel = {
          val at = ScreenPoint(x - 8.0, 884.0 - dockHeight)
          wheel = WheelPlacement(at, at.copy(y = at.y - 136), 136.0)
        }, wheelPosition = { x = it })
      }
    }
    assertTrue(x.isFinite())
    val before = FluidGlassContainerDiagnostics.lastRest.single { it.id == "dock" }.bounds
    val start = journey { action(R.string.qtools_wheel).performClick() }
    assertEquals(start.toString(), "dock", start.born("wheel"))
    settle()
    assertEquals(before, FluidGlassContainerDiagnostics.lastRest.single { it.id == "dock" }.bounds)
    val point = ScreenPoint(400.0, 360.0)
    val move = journey { wheel = WheelPlacement(point, point, 136.0) }
    assertTrue(move.toString(), "wheel" in move.kept())
    settle()
    val back = journey { action(R.string.qtools_wheel).performClick() }
    assertTrue(back.toString(), "wheel" in back.kept())
    settle()
    val end = journey { wheel = null }
    assertEquals(end.toString(), "dock", end.left("wheel"))
    action(R.string.qtools_close).assertDoesNotExist()
    settle()
    assertEquals(before, FluidGlassContainerDiagnostics.lastRest.single { it.id == "dock" }.bounds)
  }

  @Test fun offersOverTheSheetComeAndGoThroughTheLens() {
    var at by mutableStateOf<ScreenPoint?>(null)
    var revert by mutableStateOf(false)
    scene {
      PasteOfferCapsule(at, onPaste = {}, modifier = Modifier.fillMaxSize())
      RevertShapeCapsule(revert, onRevert = {}, modifier = Modifier.fillMaxSize())
    }
    assertEquals("Materialize", journey { at = ScreenPoint(300.0, 300.0) }.single().change)
    settle()
    // Un'altra pressione lunga porta lo stesso tasto nel punto nuovo.
    journey { at = ScreenPoint(500.0, 400.0) }.single().let { assertEquals("paste", it.fromId); assertEquals("paste", it.toId) }
    settle()
    assertEquals("Dematerialize", journey { at = null }.single().change)
    settle()
    assertEquals("Materialize", journey { revert = true }.single().change)
    settle()
    assertEquals("Dematerialize", journey { revert = false }.single().change)
  }
}
