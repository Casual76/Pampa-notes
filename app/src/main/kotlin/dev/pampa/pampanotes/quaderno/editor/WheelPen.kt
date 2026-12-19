package dev.pampa.pampanotes.quaderno.editor

import android.view.MotionEvent
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.IntSize
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint

// Changing the pointer chain during a DOWN cancels the Android view. Keep this
// observer in place even after the dismissing gesture has hidden the wheel.
internal fun Modifier.paperUnderWheel(sheet: NotebookSheet?) = then(PaperUnderWheel(sheet))

private data class PaperUnderWheel(val sheet: NotebookSheet?) : ModifierNodeElement<WheelPaperInput>() {
  override fun create() = WheelPaperInput(sheet)
  override fun update(node: WheelPaperInput) { node.attachTo(sheet) }
  override fun InspectorInfo.inspectableProperties() { name = "paperUnderWheel" }
}

@OptIn(ExperimentalComposeUiApi::class)
private class WheelPaperInput(private var sheet: NotebookSheet?) : Modifier.Node(), PointerInputModifierNode {
  private var lastFingerUp = false

  fun attachTo(value: NotebookSheet?) {
    if (sheet === value) return
    sheet?.cancelWheelPen()
    sheet = value
    lastFingerUp = false
  }

  override fun onDetach() { sheet?.cancelWheelPen() }

  override fun onCancelPointerInput() {
    // If Android changes the leading tool from finger to pen, Compose
    // cancels its old pointer path just before delivering the pen's MOVE
    // or UP. The window handles real CANCEL events independently.
    if (!lastFingerUp) sheet?.cancelWheelPen()
    lastFingerUp = false
  }

  override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
    val canvas = sheet ?: return
    if (pass != PointerEventPass.Initial) return
    val motion = pointerEvent.motionEvent ?: return
    if (motion.actionMasked == MotionEvent.ACTION_DOWN || motion.actionMasked == MotionEvent.ACTION_CANCEL) {
      canvas.cancelWheelPen()
      lastFingerUp = false
      return
    }
    if (pointerEvent.changes.none { it.type == PointerType.Stylus || it.type == PointerType.Eraser }) return
    lastFingerUp = motion.actionMasked == MotionEvent.ACTION_POINTER_UP &&
      !motion.isStylus(motion.actionIndex)
    // Never consume a change here. The glass owns the finger and cancels
    // its command. AndroidView still has to see the end of its gesture.
    canvas.wheelPenOnPaper(motion)
  }
}

/** The visible part of a shared eraser gesture ends before entering the
 * glass, even if Android samples the pen only on opposite sides of it. */
internal class WheelCover(private val box: Rect, private val compact: Boolean) {
  fun crosses(from: ScreenPoint, to: ScreenPoint, radius: Double): Boolean {
    val dx = to.x - from.x
    val dy = to.y - from.y
    if (!compact) {
      val x = box.center.x - from.x
      val y = box.center.y - from.y
      val length2 = dx * dx + dy * dy
      val t = if (length2 == 0.0) 0.0 else ((x * dx + y * dy) / length2).coerceIn(0.0, 1.0)
      val limit = box.width / 2.0 + radius
      val rx = x - t * dx
      val ry = y - t * dy
      return rx * rx + ry * ry <= limit * limit
    }
    // The accessible strip can have several rows. Protect its entire
    // footprint, including the small rounded corners.
    var lo = 0.0
    var hi = 1.0
    fun intersects(at: Double, delta: Double, min: Float, max: Float): Boolean {
      if (delta == 0.0) return at >= min - radius && at <= max + radius
      val a = (min - radius - at) / delta
      val b = (max + radius - at) / delta
      lo = maxOf(lo, minOf(a, b))
      hi = minOf(hi, maxOf(a, b))
      return lo <= hi
    }
    return intersects(from.x, dx, box.left, box.right) && intersects(from.y, dy, box.top, box.bottom)
  }
}
