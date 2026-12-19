package dev.pampa.pampanotes.quaderno

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.core.app.ActivityScenario
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidGlassContainer
import dev.antigravity.fluidengine.ui.fluid.fluidGlassTouchShield
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.input.WheelPlacement
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.editor.paperUnderWheel
import dev.pampa.pampanotes.quaderno.tools.*
import dev.pampa.pampanotes.ui.theme.PampaTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LottoAGWheelDeviceTest : LongNoteDeviceBench() {
  @get:Rule val rule = createEmptyComposeRule()

  @Test fun ag01ReleaseMoveChooseAndDismissWithoutDrawing() = probe("AG01", generate = false) {
    var wheel by mutableStateOf<WheelPlacement?>(null)
    var tools by mutableStateOf(NotebookTools())
    lateinit var sheet: NotebookSheet
    lateinit var root: View
    var edits = 0
    var commands = 0
    fun button(id: Int) = rule.onNodeWithContentDescription(context.getString(id))
    // The test dispatches directly to the content root, below the status bar.
    // Preserve Android's screen coordinates for events crossing into the overlay.
    fun screenOrigin(): Offset {
      val origin = IntArray(2)
      root.getLocationOnScreen(origin)
      return Offset(origin[0].toFloat(), origin[1].toFloat())
    }
    fun send(point: Offset, action: Int, pressed: Boolean = false) {
      val now = SystemClock.uptimeMillis()
      val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS }
      val origin = screenOrigin()
      val pos = MotionEvent.PointerCoords().apply { x = point.x + origin.x; y = point.y + origin.y; pressure = .6f }
      val buttons = if (pressed) MotionEvent.BUTTON_STYLUS_PRIMARY else 0
      val event = MotionEvent.obtain(now, now, action, 1, arrayOf(props), arrayOf(pos), 0, buttons, 1f, 1f, 0,
        0, InputDevice.SOURCE_STYLUS, 0)
      try {
        event.offsetLocation(-origin.x, -origin.y)
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP) root.dispatchTouchEvent(event)
        else root.dispatchGenericMotionEvent(event)
      } finally { event.recycle() }
    }
    fun release(point: Offset) {
      rule.runOnIdle {
        send(point - Offset(3f, 0f), MotionEvent.ACTION_HOVER_ENTER)
        send(point - Offset(2f, 0f), MotionEvent.ACTION_HOVER_MOVE)
        send(point - Offset(1f, 0f), MotionEvent.ACTION_HOVER_MOVE, pressed = true)
        send(point, MotionEvent.ACTION_HOVER_MOVE)
        send(point, MotionEvent.ACTION_HOVER_EXIT)
      }
      rule.waitForIdle()
      val position = checkNotNull(wheel)
      assertEquals(point.x.toDouble(), position.anchor.x, 1.0)
      assertEquals(point.y.toDouble(), position.anchor.y, 1.0)
    }
    fun tap(point: Offset) {
      rule.runOnIdle {
        send(point, MotionEvent.ACTION_DOWN)
        send(point, MotionEvent.ACTION_UP)
      }
      rule.waitForIdle()
    }
    ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
      rule.waitUntil(60_000L) {
        var focused = false
        scenario.onActivity { focused = it.hasWindowFocus() }
        focused
      }
      scenario.onActivity { activity ->
        activity.setContent {
          PampaTheme(remember { EngineSettings() }) {
            Box(Modifier.fillMaxSize()) {
              AndroidView(modifier = Modifier.fillMaxSize().paperUnderWheel(if (wheel != null) sheet else null), factory = {
                NotebookSheet(it).also { view ->
                  sheet = view
                  view.leftHanded = true
                  view.bind(NotePage(), tools, false, false)
                  view.onChange = { edits++ }
                  view.onWheel = { wheel = it }
                  view.wheelOpen = { wheel != null }
                }
              })
              FluidGlassContainer(Modifier.matchParentSize().fluidGlassTouchShield()) {
                wheel?.let {
                  NotebookWheel(it, tools, { tools = it }, false, true, true, { commands++ }, { commands++ },
                    onDismiss = { wheel = null }, onQuickAction = { commands++ },
                    onCover = sheet::wheelCover, onHover = sheet::wheelHover)
                }
              }
            }
          }
        }
        root = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
      }
      rule.waitForIdle()
      val center = rule.runOnIdle { Offset(sheet.width * .5f, sheet.height * .5f) }
      release(center)
      val hidden = button(R.string.qtools_close).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.center
      tap(center)
      assertNull(wheel)
      release(center)
      for (label in listOf(R.string.qtools_pen, R.string.qtools_monoline)) {
        val target = button(label)
        if (!target.isDisplayed()) target.performScrollTo()
        target.assertIsDisplayed().performClick()
      }
      rule.runOnIdle { assertEquals(Brush.MONOLINE, tools.pen.brush) }
      release(center + Offset(16f, 8f))
      button(R.string.qtools_close).assertIsDisplayed()
      tap(Offset(20f, 20f))
      assertNull(wheel)
      assertEquals(0, edits)
      assertEquals(0, commands)
      report("phase=verified releases=3 pen=monoline toolCalls=0 strokes=0")

      // One finger holds Undo while the pen moves from visible paper to the centre of the wheel.
      val paper = Offset(center.x, sheet.height * .12f)
      tap(paper)
      tap(hidden)
      val before = rule.runOnIdle { sheet.page.strokes }
      assertEquals(2, before.size)
      release(center)
      val undo = button(R.string.qtools_undo).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.center
      val down = SystemClock.uptimeMillis()
      fun touch(action: Int, pen: Offset? = null) {
        val count = if (pen == null) 1 else 2
        val pointers = Array(count) { i -> MotionEvent.PointerProperties().apply {
          id = i
          toolType = if (i == 0) MotionEvent.TOOL_TYPE_FINGER else MotionEvent.TOOL_TYPE_STYLUS
        } }
        val origin = screenOrigin()
        val coords = Array(count) { i -> MotionEvent.PointerCoords().also {
          val point = if (i == 0) undo else checkNotNull(pen)
          it.x = point.x + origin.x
          it.y = point.y + origin.y
          it.pressure = .6f
        } }
        val index = if (pen == null) 0 else 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        val bit = if (pen == null) 0 else MotionEvent.BUTTON_STYLUS_PRIMARY
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action or index, count, pointers, coords,
          0, bit, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
        try {
          event.offsetLocation(-origin.x, -origin.y)
          root.dispatchTouchEvent(event)
        } finally { event.recycle() }
      }
      rule.runOnIdle {
        touch(MotionEvent.ACTION_DOWN)
        touch(MotionEvent.ACTION_POINTER_DOWN, paper)
      }
      rule.waitForIdle()
      rule.runOnIdle {
        assertEquals(listOf(before.last()), sheet.displayedStrokes())
        touch(MotionEvent.ACTION_POINTER_UP, hidden)
        touch(MotionEvent.ACTION_UP)
      }
      rule.waitForIdle()
      assertNull(wheel)
      assertEquals(0, commands)
      rule.runOnIdle { assertEquals(listOf(before.last()), sheet.page.strokes) }
      report("phase=verified mixedPointers=2 erased=1 covered=1 toolCalls=0")
    }
  }
}
