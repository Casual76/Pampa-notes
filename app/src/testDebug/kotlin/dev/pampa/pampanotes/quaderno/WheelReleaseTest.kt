package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk=[35], application=Application::class, qualifiers="it-w1220dp-h780dp-land-mdpi")
class WheelReleaseTest {
  // Schedule frames on the test dispatcher even when a save completes on a worker.
  @get:Rule val rule = createEmptyComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private lateinit var model: QuadernoViewModel
  private lateinit var activity: QuadernoActivity

  private fun ready(id: String? = null) {
    rule.waitUntil(20_000L) {
      ShadowLooper.idleMainLooper()
      !model.busy && (id == null || model.session?.noteId == id)
    }
    rule.waitForIdle()
    assertNull(model.message)
  }

  private fun sheet(): NotebookSheet {
    fun find(view: View): NotebookSheet? {
      if (view is NotebookSheet) return view
      if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
      return null
    }
    return checkNotNull(find(activity.window.decorView))
  }

  private inner class Window(val canvas: NotebookSheet, val focus: (Boolean) -> Unit) {
    val x = canvas.width / 2f
    val y = canvas.height / 2f
    val ink = x - 180f
    private var clock = 5000L
    private var down = 0L
    private val origin = IntArray(2).also(canvas::getLocationInWindow)

    fun send(
      action: Int, x: Float, y: Float, held: Boolean = false, finger: Boolean = false,
      secondPen: Offset? = null, liftFinger: Boolean = false,
    ) {
      if (action == MotionEvent.ACTION_DOWN) down = clock
      val count = if (secondPen == null) 1 else 2
      val props = Array(count) { i -> MotionEvent.PointerProperties().apply {
        id = if (finger && i == 0) 1 else 0
        toolType = if (id == 1) MotionEvent.TOOL_TYPE_FINGER else MotionEvent.TOOL_TYPE_STYLUS
      } }
      val positions = Array(count) { i -> MotionEvent.PointerCoords().also {
        it.x = origin[0] + if (i == 0) x else checkNotNull(secondPen).x
        it.y = origin[1] + if (i == 0) y else checkNotNull(secondPen).y
        it.pressure = .6f
      } }
      val contact = action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE ||
        action == MotionEvent.ACTION_UP || secondPen != null
      val change = action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP
      val encoded = if (change && !liftFinger) action or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT) else action
      val bits = if (held) MotionEvent.BUTTON_STYLUS_PRIMARY else 0
      val event = MotionEvent.obtain(if (contact) down else clock, clock, encoded, count, props, positions,
        0, bits, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
      clock += 16
      try {
        if (action == MotionEvent.ACTION_BUTTON_PRESS || action == MotionEvent.ACTION_BUTTON_RELEASE) {
          MotionEvent::class.java.getDeclaredMethod("setActionButton", Int::class.javaPrimitiveType)
            .invoke(event, MotionEvent.BUTTON_STYLUS_PRIMARY)
        }
        if (contact) activity.dispatchTouchEvent(event) else activity.dispatchGenericMotionEvent(event)
      } finally { event.recycle() }
    }

    fun stroke(held: Boolean = false) = rule.runOnIdle {
      send(MotionEvent.ACTION_DOWN, ink, y, held)
      send(MotionEvent.ACTION_MOVE, ink + 12, y, held)
      send(MotionEvent.ACTION_UP, ink + 15, y, held)
    }

    fun center(id: Int) = rule.onAllNodesWithContentDescription(app.getString(id))
      .fetchSemanticsNodes().minBy { it.boundsInRoot.top }.boundsInRoot.center -
      Offset(origin[0].toFloat(), origin[1].toFloat())

    fun initialStroke(): PenStroke {
      stroke()
      return rule.runOnIdle { canvas.page.strokes.single() }
    }

    fun verifyUndoGuard(interruption: Window.(Offset) -> Unit) {
      val first = initialStroke()
      rule.runOnIdle { canvas.showWheel() }
      rule.waitForIdle()
      val undo = center(R.string.qtools_undo)
      interruption(undo)
      rule.waitForIdle()
      assertEquals(listOf(first), canvas.page.strokes)
      assertTrue(canvas.wheelOpen())
      // The next deliberate tap must still work at the new location.
      val next = center(R.string.qtools_undo)
      rule.runOnIdle {
        send(MotionEvent.ACTION_DOWN, next.x, next.y, finger = true)
        send(MotionEvent.ACTION_UP, next.x, next.y, finger = true)
      }
      rule.waitForIdle()
      assertTrue(canvas.page.strokes.isEmpty())
    }
  }

  private fun inEditor(block: Window.() -> Unit) {
    val store = NotebookStore(File(app.filesDir, "quaderno"))
    store.save(NotebookDocument(info = NoteInfo(id = "a"), pages = listOf(NotePage())))
    val controller = Robolectric.buildActivity(QuadernoActivity::class.java).setup()
    try {
      activity = controller.get()
      rule.runOnUiThread { model = ViewModelProvider(activity)[QuadernoViewModel::class.java] }
      ready()
      rule.runOnIdle { model.open("a") }
      ready("a")
      controller.windowFocusChanged(true)
      rule.waitForIdle()
      assertTrue(sheet().hasWindowFocus())
      Window(sheet()) { controller.windowFocusChanged(it) }.block()
    } finally { controller.close() }
  }

  @Test fun changingOnlyTheButtonStateUsesTheReleasePoint() = inEditor {
    rule.runOnIdle {
      send(MotionEvent.ACTION_HOVER_ENTER, x - 4, y)
      send(MotionEvent.ACTION_HOVER_MOVE, x - 3, y)
      send(MotionEvent.ACTION_HOVER_MOVE, x - 2, y, true)
      send(MotionEvent.ACTION_HOVER_MOVE, x, y, true)
      assertFalse(canvas.wheelOpen())
      send(MotionEvent.ACTION_HOVER_MOVE, x, y)
    }
    rule.waitForIdle()
    rule.onNodeWithContentDescription(app.getString(R.string.qtools_close)).assertIsDisplayed()
    val first = center(R.string.qtools_close)
    rule.runOnIdle { send(MotionEvent.ACTION_HOVER_MOVE, x + 30, y) }
    rule.waitForIdle()
    assertEquals(first, center(R.string.qtools_close))
    assertTrue(canvas.page.strokes.isEmpty())
  }

  @Test fun aReleaseAfterSubpixelMotionCannotLeaveTheEraserArmed() = inEditor {
    val first = initialStroke()
    rule.runOnIdle {
      send(MotionEvent.ACTION_HOVER_ENTER, ink - 5, y)
      send(MotionEvent.ACTION_HOVER_MOVE, ink - 3, y)
      send(MotionEvent.ACTION_HOVER_MOVE, ink, y, true)
      send(MotionEvent.ACTION_HOVER_MOVE, ink + .375f, y, true)
      send(MotionEvent.ACTION_HOVER_MOVE, ink + .375f, y)
    }
    rule.waitForIdle()
    assertTrue(canvas.wheelOpen())
    stroke()
    assertTrue(first in canvas.page.strokes)
  }

  @Test fun replayingHoverDuringLayoutCannotUndoADedicatedRelease() = inEditor {
    val first = initialStroke()
    rule.runOnIdle {
      send(MotionEvent.ACTION_HOVER_ENTER, x + 165, y)
      send(MotionEvent.ACTION_HOVER_MOVE, x + 167, y)
      send(MotionEvent.ACTION_BUTTON_PRESS, x + 169, y, true)
      send(MotionEvent.ACTION_BUTTON_RELEASE, x + 171, y, true)
    }
    rule.waitForIdle()
    assertTrue(canvas.wheelOpen())
    rule.runOnIdle {
      send(MotionEvent.ACTION_DOWN, ink, y, finger = true)
      send(MotionEvent.ACTION_UP, ink, y, finger = true)
    }
    rule.waitForIdle()
    assertFalse(canvas.wheelOpen())
    stroke(held = true)
    assertTrue(first in canvas.page.strokes)
  }

  @Test fun aPenArrivingAfterAFingerCannotUndoOrReopenTheWheel() = inEditor {
    verifyUndoGuard { undo ->
      val center = center(R.string.qtools_close)
      rule.runOnIdle {
        send(MotionEvent.ACTION_HOVER_ENTER, undo.x - 4, undo.y)
        send(MotionEvent.ACTION_HOVER_MOVE, undo.x - 3, undo.y)
        send(MotionEvent.ACTION_HOVER_MOVE, undo.x - 2, undo.y, true)
        send(MotionEvent.ACTION_DOWN, x + 34, y + 22, finger = true)
        send(MotionEvent.ACTION_POINTER_DOWN, x + 34, y + 22, true, finger = true, secondPen = undo)
        send(MotionEvent.ACTION_POINTER_UP, x + 34, y + 22, true, finger = true, secondPen = undo)
        send(MotionEvent.ACTION_UP, x + 34, y + 22, finger = true)
        send(MotionEvent.ACTION_HOVER_ENTER, undo.x + 3, undo.y, true)
        send(MotionEvent.ACTION_HOVER_MOVE, undo.x + 4, undo.y)
      }
      rule.waitForIdle()
      assertEquals(center, center(R.string.qtools_close))
    }
  }

  @Test fun pressingTheSideButtonDuringATapRetiresThatTapAndTheRelease() = inEditor {
    verifyUndoGuard { undo ->
      val before = center(R.string.qtools_close)
      rule.runOnIdle {
        send(MotionEvent.ACTION_HOVER_ENTER, undo.x - 4, undo.y)
        send(MotionEvent.ACTION_HOVER_MOVE, undo.x - 3, undo.y)
        send(MotionEvent.ACTION_DOWN, undo.x, undo.y)
        send(MotionEvent.ACTION_BUTTON_PRESS, undo.x, undo.y, true)
        send(MotionEvent.ACTION_MOVE, undo.x + 1, undo.y, true)
        send(MotionEvent.ACTION_UP, undo.x + 2, undo.y, true)
        send(MotionEvent.ACTION_HOVER_ENTER, undo.x + 3, undo.y, true)
        send(MotionEvent.ACTION_HOVER_MOVE, undo.x + 4, undo.y)
      }
      rule.waitForIdle()
      assertEquals(before, center(R.string.qtools_close))
    }
  }

  @Test fun losingFocusCancelsACommandEvenIfAndroidDeliversTheLift() = inEditor {
    verifyUndoGuard { undo ->
      rule.runOnIdle { send(MotionEvent.ACTION_DOWN, undo.x, undo.y, finger = true) }
      focus(false)
      focus(true)
      rule.runOnIdle { send(MotionEvent.ACTION_UP, undo.x, undo.y, finger = true) }
    }
  }

  @Test fun movingTheWheelCancelsAPressedCommandEvenBeforeRecomposition() = inEditor {
    verifyUndoGuard { undo ->
      rule.runOnIdle {
        send(MotionEvent.ACTION_DOWN, undo.x, undo.y, finger = true)
        canvas.showWheel(ScreenPoint(x + 60.0, y.toDouble()))
        send(MotionEvent.ACTION_UP, undo.x, undo.y, finger = true)
      }
    }
  }

  @Test fun pressingAndReleasingTheSideButtonWithoutMovingStillCancelsUndo() = inEditor {
    verifyUndoGuard { undo ->
      rule.runOnIdle {
        send(MotionEvent.ACTION_DOWN, undo.x, undo.y)
        send(MotionEvent.ACTION_MOVE, undo.x, undo.y, true)
        send(MotionEvent.ACTION_UP, undo.x, undo.y)
      }
    }
  }

  @Test fun anImmediateTapAfterMovingTheWheelInTheAirCannotHitTheOldUndo() = inEditor {
    verifyUndoGuard { undo ->
      rule.runOnIdle {
        send(MotionEvent.ACTION_HOVER_ENTER, undo.x - 4, undo.y)
        send(MotionEvent.ACTION_HOVER_MOVE, undo.x - 3, undo.y)
        send(MotionEvent.ACTION_HOVER_MOVE, undo.x - 2, undo.y, true)
        send(MotionEvent.ACTION_HOVER_MOVE, undo.x, undo.y)
        send(MotionEvent.ACTION_DOWN, undo.x, undo.y)
        send(MotionEvent.ACTION_UP, undo.x, undo.y)
      }
      rule.waitForIdle()
      assertEquals(undo, center(R.string.qtools_close))
    }
  }

  @Test fun aDelayedHoverExitCannotTurnADedicatedReleaseIntoAnEraser() = inEditor {
    val first = initialStroke()
    rule.runOnIdle {
      send(MotionEvent.ACTION_HOVER_ENTER, x + 165, y)
      send(MotionEvent.ACTION_HOVER_MOVE, x + 167, y)
      send(MotionEvent.ACTION_BUTTON_PRESS, x + 169, y, true)
      send(MotionEvent.ACTION_BUTTON_RELEASE, x + 171, y, true)
    }
    rule.waitForIdle()
    assertTrue(canvas.wheelOpen())
    rule.runOnIdle {
      send(MotionEvent.ACTION_HOVER_MOVE, ink, y, true)
      send(MotionEvent.ACTION_HOVER_EXIT, ink, y, true)
    }
    rule.waitForIdle()
    stroke(held = true)
    assertTrue(first in canvas.page.strokes)
  }

  @Test fun pressingTheButtonWhileDismissingTheWheelDoesNotReopenIt() = inEditor {
    val first = initialStroke()
    rule.runOnIdle { canvas.showWheel() }
    rule.waitForIdle()
    assertTrue(canvas.wheelOpen())
    rule.runOnIdle {
      send(MotionEvent.ACTION_DOWN, ink, y)
    }
    // Let the wheel disappear while the pen is still on the same spot.
    rule.waitForIdle()
    rule.runOnIdle {
      send(MotionEvent.ACTION_BUTTON_PRESS, ink, y, true)
      send(MotionEvent.ACTION_MOVE, ink + 1, y, true)
      send(MotionEvent.ACTION_UP, ink + 1, y, true)
      send(MotionEvent.ACTION_BUTTON_RELEASE, ink + 1, y)
    }
    rule.waitForIdle()
    assertEquals(listOf(first), canvas.page.strokes)
    assertFalse(canvas.wheelOpen())
  }

  @Test fun aDedicatedPressWithALateBitCanBeReleasedWithoutMoving() = inEditor {
    val first = initialStroke()
    rule.runOnIdle {
      send(MotionEvent.ACTION_HOVER_ENTER, ink - 4, y)
      send(MotionEvent.ACTION_HOVER_MOVE, ink - 2, y)
      send(MotionEvent.ACTION_HOVER_MOVE, ink, y)
      send(MotionEvent.ACTION_BUTTON_PRESS, ink, y)
      send(MotionEvent.ACTION_HOVER_MOVE, ink, y)
    }
    rule.waitForIdle()
    assertTrue(canvas.wheelOpen())
    stroke()
    assertTrue(first in canvas.page.strokes)
  }

  private fun Window.twoSurfaces(pressed: Boolean, cancel: Boolean) {
    val first = initialStroke()
    rule.runOnIdle { canvas.showWheel() }
    rule.waitForIdle()
    val onGlass = center(R.string.qtools_undo)
    val onPaper = Offset(ink + 6, y)
    rule.runOnIdle {
      if (pressed) {
        send(MotionEvent.ACTION_HOVER_ENTER, ink - 5, y)
        send(MotionEvent.ACTION_HOVER_MOVE, ink - 4, y)
        send(MotionEvent.ACTION_HOVER_MOVE, ink - 3, y, true)
      }
      send(MotionEvent.ACTION_DOWN, onGlass.x, onGlass.y, finger = true)
      send(MotionEvent.ACTION_POINTER_DOWN, onGlass.x, onGlass.y, finger = true, secondPen = onPaper)
    }
    rule.waitForIdle()
    assertEquals(listOf(first), canvas.page.strokes)
    rule.runOnIdle {
      if (cancel) send(MotionEvent.ACTION_CANCEL, onGlass.x, onGlass.y, finger = true, secondPen = onPaper)
      else {
        send(MotionEvent.ACTION_POINTER_UP, onGlass.x, onGlass.y, finger = true, secondPen = onPaper)
        send(MotionEvent.ACTION_UP, onGlass.x, onGlass.y, finger = true)
      }
    }
    rule.waitForIdle()
    if (pressed && !cancel) {
      assertTrue(canvas.page.strokes.isEmpty())
      assertFalse(canvas.wheelOpen())
      // The gesture erased the ink instead of executing the covered Undo.
      assertTrue(checkNotNull(model.session).state.value.canUndo)
    } else {
      assertEquals(listOf(first), canvas.page.strokes)
      assertTrue(canvas.wheelOpen())
      assertEquals(listOf(first), canvas.displayedStrokes())
    }
  }

  @Test fun anArmedSecondPenErasesOnPaperWithoutOperatingTheOccupiedCommand() = inEditor {
    twoSurfaces(pressed = true, cancel = false)
  }

  @Test fun aSecondPenCannotEraseWithoutAPress() = inEditor {
    twoSurfaces(pressed = false, cancel = false)
  }

  @Test fun aCancelledSecondPenLeavesThePaperIntact() = inEditor {
    twoSurfaces(pressed = true, cancel = true)
    rule.runOnIdle { canvas.onWheel(null) }
    rule.waitForIdle()
    stroke()
    assertEquals(2, canvas.page.strokes.size)
  }

  private fun Window.crossing(fingerFirst: Boolean) {
    initialStroke()
    rule.runOnIdle {
      send(MotionEvent.ACTION_DOWN, x, y)
      send(MotionEvent.ACTION_UP, x + 8, y)
    }
    val hidden = rule.runOnIdle { canvas.page.strokes.last() }
    rule.runOnIdle { canvas.showWheel() }
    rule.waitForIdle()
    val key = center(R.string.qtools_undo)
    val cover = center(R.string.qtools_close)
    assertTrue((cover - Offset(x, y)).getDistance() <= 2f)
    val onPaper = Offset(ink + 6, y)
    rule.runOnIdle {
      send(MotionEvent.ACTION_DOWN, key.x, key.y, finger = true)
      send(MotionEvent.ACTION_POINTER_DOWN, key.x, key.y, held = true, finger = true, secondPen = onPaper)
    }
    rule.waitForIdle()
    assertEquals(listOf(hidden), canvas.displayedStrokes())
    if (fingerFirst) {
      rule.runOnIdle {
        send(MotionEvent.ACTION_POINTER_UP, key.x, key.y, held = true, finger = true, secondPen = onPaper,
          liftFinger = true)
      }
      rule.waitForIdle()
      rule.runOnIdle {
        send(MotionEvent.ACTION_MOVE, x, y, true)
        send(MotionEvent.ACTION_UP, x, y, true)
      }
    } else {
      // The segment crosses the whole wheel without a sample in its interior.
      rule.runOnIdle {
        send(MotionEvent.ACTION_POINTER_UP, key.x, key.y, held = true, finger = true, secondPen = Offset(x + 190, y))
        send(MotionEvent.ACTION_UP, key.x, key.y, finger = true)
      }
    }
    rule.waitForIdle()
    assertFalse(canvas.wheelOpen())
    assertEquals(listOf(hidden), canvas.page.strokes)
    rule.runOnIdle { model.close() }
    rule.waitUntil(20_000L) { ShadowLooper.idleMainLooper(); !model.busy && model.session == null }
    assertEquals(listOf(hidden), NotebookStore(File(app.filesDir, "quaderno")).load("a").pages.single().strokes)
  }

  @Test fun anEraserCannotConnectTwoPaperSamplesThroughTheGlass() = inEditor { crossing(fingerFirst = false) }
  @Test fun liftingTheFingerFirstStillCommitsTheEraserUpToTheWheel() = inEditor { crossing(fingerFirst = true) }
}
