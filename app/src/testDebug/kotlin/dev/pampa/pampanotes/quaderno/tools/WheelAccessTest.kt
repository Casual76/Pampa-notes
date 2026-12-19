package dev.pampa.pampanotes.quaderno.tools

import android.app.Application
import android.os.Looper
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidRecentColors
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.input.WheelPlacement
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.quaderno.WheelQuickAction
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.time.Duration
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Lotto AG · La ruota sopra il vero foglio, come in NotebookEditor: AndroidView(NotebookSheet) e, sopra, NotebookWheel
 * alimentata da `sheet.onWheel`. Gli eventi della penna entrano dalla ComposeView, come da un dispositivo.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1400dp-h1000dp-mdpi")
class WheelAccessTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
  private var placement by mutableStateOf<WheelPlacement?>(null)
  private var tools by mutableStateOf(NotebookTools())
  private lateinit var sheet: NotebookSheet
  private var edits = 0
  private val log = mutableListOf<String>()
  private var width = 1186
  private var height = 642
  private val colors = FluidRecentColors(listOf(Color.Magenta, Color.Green, Color.Cyan, Color.Yellow))


  private fun s(id: Int) = rule.activity.getString(id)

  private fun mount(
    w: Int = 1186, h: Int = 642, fontScale: Float = 1f, rtl: Boolean = false, left: Boolean = false,
  ) {
    width = w
    height = h
    rule.setContent {
      PampaTheme(settings = EngineSettings()) {
        CompositionLocalProvider(
          LocalDensity provides Density(1f, fontScale),
          LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
        ) {
          Box(Modifier.size(w.dp, h.dp)) {
            AndroidView(modifier = Modifier.size(w.dp, h.dp), factory = { c ->
              NotebookSheet(c).also { sh ->
                sheet = sh
                sh.leftHanded = left
                sh.bind(NotePage(), NotebookTools(), false, false)
                sh.onChange = { edits++ }
                sh.onWheel = { placement = it }
                sh.wheelOpen = { placement != null }
              }
            })
            placement?.let { p ->
              Box(Modifier.matchParentSize()) {
                NotebookWheel(
                  placement = p, onHover = sheet::wheelHover, tools = tools, onTools = { log += "tools"; tools = it }, dark = false,
                  recents = colors, canUndo = true, canRedo = true, onUndo = { log += "annulla" }, onRedo = { log += "ripeti" },
                  onDismiss = { log += "chiudi"; placement = null }, onEyedropper = { log += "contagocce" },
                  quickAction = WheelQuickAction.RULER, onQuickAction = { log += "rapida" },
                )
              }
            }
          }
        }
      }
    }
    rule.waitForIdle()
  }

  private fun root(): View = (rule.activity.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0)

  private fun event(action: Int, x: Float, y: Float, button: Boolean, finger: Boolean = false, t: Long, pointer: Int = 0): MotionEvent {
    val props = MotionEvent.PointerProperties().apply {
      id = pointer; toolType = if (finger) MotionEvent.TOOL_TYPE_FINGER else MotionEvent.TOOL_TYPE_STYLUS
    }
    val coords = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = if (finger) 1f else .6f }
    return MotionEvent.obtain(t, t, action, 1, arrayOf(props), arrayOf(coords), 0,
      if (button) MotionEvent.BUTTON_STYLUS_PRIMARY else 0, 1f, 1f, 0, 0,
      if (finger) InputDevice.SOURCE_TOUCHSCREEN else InputDevice.SOURCE_STYLUS, 0)
  }

  private var clock = 1000L

  /** Avvicinare la penna, premere il tasto, rilasciarlo senza toccare. */
  private fun releaseButtonAt(at: Offset) {
    val r = root()
    // Una penna vera trema: ogni evento è spostato di un dp, così Compose non scarta gli spostamenti nulli.
    for ((i, ab) in listOf(MotionEvent.ACTION_HOVER_ENTER to false, MotionEvent.ACTION_HOVER_MOVE to false,
      MotionEvent.ACTION_HOVER_MOVE to true, MotionEvent.ACTION_HOVER_MOVE to true, MotionEvent.ACTION_HOVER_MOVE to false,
      MotionEvent.ACTION_HOVER_MOVE to false).withIndex()) {
      val (action, button) = ab
      val e = event(action, at.x + i, at.y, button, t = clock); clock += 16
      r.dispatchGenericMotionEvent(e); e.recycle()
    }
    val exit = event(MotionEvent.ACTION_HOVER_EXIT, at.x, at.y, false, t = clock); clock += 16
    r.dispatchGenericMotionEvent(exit); exit.recycle()
    rule.waitForIdle()
  }

  /** Un tocco breve della punta (o del dito), con un piccolo movimento come una penna vera. */
  private fun tap(at: Offset, finger: Boolean = false) {
    log.clear()
    val r = root()
    for ((action, dx) in listOf(MotionEvent.ACTION_DOWN to 0f, MotionEvent.ACTION_MOVE to 1.5f, MotionEvent.ACTION_UP to 2f)) {
      val e = event(action, at.x + dx, at.y, false, finger, clock); clock += 16
      r.dispatchTouchEvent(e); e.recycle()
    }
    rule.waitForIdle()
  }

  private fun title() = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.PaneTitle))
    .fetchSemanticsNodes().firstOrNull()?.config?.getOrNull(SemanticsProperties.PaneTitle)

  private fun centerOf(label: Int) = rule.onNode(hasContentDescription(s(label))).fetchSemanticsNode().boundsInRoot.center

  private fun open(x: Int, y: Int) {
    rule.runOnIdle { sheet.showWheel(ScreenPoint(x.toDouble(), y.toDouble())) }
    rule.waitForIdle()
    assertNotNull(placement)
  }

  private fun buttons() = rule.onAllNodes(hasClickAction()).fetchSemanticsNodes()
    .map { it.boundsInRoot }.filter { it.width > 0 && it.height > 0 }

  private fun checkRelease(x: Int, y: Int) {
    open(x, y)
    assertEquals(ScreenPoint(x.toDouble(), y.toDouble()), placement!!.anchor)
    tap(Offset(x.toFloat(), y.toFloat()))
    assertTrue(log.toString(), log.none { it != "chiudi" })
    assertNull(placement)
    assertEquals(0, edits)
  }

  @Test fun leftHandedReleaseNeverSelectsTheQuickAction() {
    mount(left = true)
    checkRelease(width / 2, height / 2)
  }

  @Test fun leftHandedReleaseAtTheCornerDoesNotUndoInRtl() {
    mount(360, 482, rtl = true, left = true)
    checkRelease(3, height - 3)
  }

  @Test fun theWideStripUsesTheWidthOfAShortWindow() {
    mount(1186, 160)
    open(width / 2, height / 2)
    assertEquals(10, buttons().count { it.width >= 47 && it.height >= 47 })
    checkRelease(width / 2, height / 2)
  }

  @Test fun largeTypeLeavesTheReleasePointFreeAtDifferentHeights() {
    mount(360, 198, fontScale = 2f)
    for (y in listOf(1, 64, 99, 130, 196)) checkRelease(180, y)
  }

  @Test fun aTipOutsideDismissesWithoutInkAndTheNextOneWrites() {
    mount()
    open(width / 2, height / 2)
    tap(Offset(120f, 120f))
    assertNull(placement)
    assertEquals(0, edits)
    tap(Offset(130f, 130f))
    assertEquals(1, edits)
  }

  @Test fun thePaletteGivesEachDotItsOwnTouchTarget() {
    mount()
    open(width / 2, height / 2)
    tap(centerOf(R.string.qtools_color))
    assertEquals(s(R.string.qtools_color), title())
    val dots = buttons()
    assertTrue(dots.toString(), dots.size >= 11)
    for ((index, dot) in dots.withIndex()) {
      assertTrue(dot.toString(), dot.width >= 47f && dot.height >= 47f)
      for (other in dots.take(index)) assertFalse("$dot / $other", dot.overlaps(other))
    }
    assertEquals(0, edits)
  }

  @Test fun aSecondReleaseOverTheGlassMovesThePaletteWithoutClosingIt() {
    mount()
    val center = Offset(width / 2f, height / 2f)
    releaseButtonAt(center)
    tap(centerOf(R.string.qtools_color))
    val target = center + Offset(70f, -40f)
    releaseButtonAt(target)
    assertEquals(s(R.string.qtools_color), title())
    assertEquals(target.x + 4.0, placement!!.anchor.x, 0.1)
    assertEquals(target.y.toDouble(), placement!!.anchor.y, 0.1)
    assertEquals(0, edits)
  }

  @Test fun openingTheWheelDoesNotAcceptUndoWhileTheGlassIsAppearing() {
    mount()
    rule.mainClock.autoAdvance = false
    rule.runOnIdle { sheet.showWheel() }
    // Il tasto entra in composizione dopo uno o più fotogrammi. Si tocca al primo in cui c'è, col vetro ancora in arrivo:
    // se il tocco arrivasse a ruota ferma, Annulla agirebbe e la prova fallirebbe qui sotto.
    var frames = 0
    while (rule.onAllNodes(hasContentDescription(s(R.string.qtools_undo))).fetchSemanticsNodes().isEmpty()) {
      assertTrue("la ruota non compare", frames++ < 12)
      rule.mainClock.advanceTimeBy(16)
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
    }
    tap(centerOf(R.string.qtools_undo))
    assertTrue(log.toString(), log.isEmpty())
    rule.mainClock.advanceTimeBy(800)
    tap(centerOf(R.string.qtools_undo))
    assertEquals(listOf("annulla"), log)
    assertEquals(0, edits)
  }

  private fun send(
    action: Int, at: Offset, down: Boolean = false, target: View = root(), finger: Boolean = false, pointer: Int = 0,
  ) {
    val event = event(action, at.x, at.y, down, finger, clock, pointer)
    clock += 16
    try {
      if (action == MotionEvent.ACTION_BUTTON_PRESS || action == MotionEvent.ACTION_BUTTON_RELEASE) {
        MotionEvent::class.java.getDeclaredMethod("setActionButton", Int::class.javaPrimitiveType)
          .invoke(event, MotionEvent.BUTTON_STYLUS_PRIMARY)
      }
      if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP) target.dispatchTouchEvent(event)
      else target.dispatchGenericMotionEvent(event)
    } finally { event.recycle() }
  }

  @Test fun anExplicitReleaseWithAResidualHighBitCannotEraseAfterADismissal() {
    mount()
    val onPaper = Offset(320f, 300f)
    val wheelPoint = Offset(850f, 300f)
    tap(onPaper)
    val first = sheet.page.strokes.single()
    for (finger in listOf(false, true)) {
      send(MotionEvent.ACTION_HOVER_ENTER, wheelPoint, target = sheet, pointer = 1)
      send(MotionEvent.ACTION_BUTTON_PRESS, wheelPoint, true, sheet, pointer = 1)
      send(MotionEvent.ACTION_BUTTON_RELEASE, wheelPoint, true, sheet, pointer = 1)
      rule.waitForIdle()
      assertNotNull(placement)
      if (finger) tap(onPaper, finger = true)
      repeat(2) {
        send(MotionEvent.ACTION_DOWN, onPaper, true, sheet, pointer = 1)
        send(MotionEvent.ACTION_UP, onPaper, true, sheet, pointer = 1)
        assertTrue(first in sheet.page.strokes)
      }
      send(MotionEvent.ACTION_HOVER_EXIT, onPaper, target = sheet, pointer = 1)
    }
  }

  @Test fun aClosingFingerCannotTurnTheNextEraserContactIntoInk() {
    mount()
    open(593, 321)
    val point = Offset(320f, 300f)
    send(MotionEvent.ACTION_HOVER_ENTER, point, target = sheet, pointer = 1)
    send(MotionEvent.ACTION_BUTTON_PRESS, point, true, sheet, pointer = 1)
    send(MotionEvent.ACTION_DOWN, point, target = sheet, finger = true)
    for (action in listOf(MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP)) {
      val props = Array(2) { i -> MotionEvent.PointerProperties().apply {
        id = i
        toolType = if (i == 0) MotionEvent.TOOL_TYPE_FINGER else MotionEvent.TOOL_TYPE_STYLUS
      } }
      val pos = Array(2) { MotionEvent.PointerCoords().apply { x = point.x; y = point.y; pressure = .6f } }
      val change = action or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
      val event = MotionEvent.obtain(clock, clock, change, 2, props, pos, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
      clock += 16
      try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
    }
    send(MotionEvent.ACTION_UP, point, target = sheet, finger = true)
    send(MotionEvent.ACTION_BUTTON_RELEASE, point, target = sheet, pointer = 1)
    assertTrue(sheet.page.strokes.isEmpty())
    assertNull(placement)
  }

  @Test fun anArmedPenCannotOperateACommandOrCreateAnotherWheel() {
    mount()
    open(593, 321)
    val old = placement
    for (name in listOf(R.string.qlottoe_wheel_action_ruler, R.string.qtools_undo, R.string.qtools_color)) {
      val p = centerOf(name)
      send(MotionEvent.ACTION_HOVER_ENTER, p - Offset(4f, 0f))
      send(MotionEvent.ACTION_HOVER_MOVE, p - Offset(3f, 0f))
      send(MotionEvent.ACTION_HOVER_MOVE, p - Offset(2f, 0f), true)
      send(MotionEvent.ACTION_DOWN, p, true)
      send(MotionEvent.ACTION_UP, p + Offset(1f, 1f), true)
      send(MotionEvent.ACTION_HOVER_ENTER, p + Offset(2f, 1f), true)
      send(MotionEvent.ACTION_HOVER_MOVE, p + Offset(3f, 1f))
      rule.waitForIdle()
      assertTrue(log.toString(), log.isEmpty())
      assertEquals(old, placement)
      assertEquals(s(R.string.qtools_wheel), title())
      assertEquals(0, edits)
    }
  }

  @Test fun holdingUndoWhileTheWheelMovesDoesNotUndoAtTheOldSpot() {
    mount()
    open(593, 321)
    val point = centerOf(R.string.qtools_undo)
    send(MotionEvent.ACTION_DOWN, point, finger = true)
    rule.mainClock.autoAdvance = false
    rule.runOnIdle { sheet.showWheel(ScreenPoint(640.0, 320.0)) }
    rule.mainClock.advanceTimeBy(64)
    send(MotionEvent.ACTION_UP, point, finger = true)
    rule.mainClock.autoAdvance = true
    rule.waitForIdle()
    assertTrue(log.toString(), log.isEmpty())
    tap(centerOf(R.string.qtools_undo))
    assertEquals(listOf("annulla"), log)
  }
}
