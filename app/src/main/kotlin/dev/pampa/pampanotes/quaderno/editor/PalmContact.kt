package dev.pampa.pampanotes.quaderno.editor

import android.view.MotionEvent
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.motionEventSpy
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity

// Give a single thumb more room. History commands need two or three
// separate fingertips and are available immediately after writing.
internal const val PALM_DP = 80f
internal const val MULTI_CONTACT_DP = 60f

/** A hand rather than a fingertip, on either axis and in every sample delivered with this event. */
internal fun MotionEvent.isPalm(index: Int, threshold: Float): Boolean {
  if (isStylus(index) || getToolType(index) == MotionEvent.TOOL_TYPE_MOUSE) return false
  val tool = getToolType(index)
  if (tool != MotionEvent.TOOL_TYPE_FINGER && tool != MotionEvent.TOOL_TYPE_UNKNOWN) return true
  fun wide(axis: Float) = axis.isFinite() && axis >= threshold
  if (wide(getTouchMajor(index)) || wide(getTouchMinor(index))) return true
  for (sample in 0 until historySize) {
    if (wide(getHistoricalTouchMajor(index, sample)) || wide(getHistoricalTouchMinor(index, sample))) return true
  }
  return false
}

/** Watches only the contacts which landed on these controls. The writer's other hand may rest on the paper. */
private class PalmGuard {
  var bounds = Rect.Zero
  private var contacts = 0
  private var gesture = 0L
  var refused = false
    private set

  fun watch(event: MotionEvent, density: Float) {
    // The spy sees a gesture only while it touches these controls, and the next one uses the same ids again.
    if (event.downTime != gesture) {
      gesture = event.downTime
      contacts = 0
      refused = false
    }
    val at = event.actionIndex
    val landing = event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN
    var present = 0
    for (i in 0 until event.pointerCount) if (!landing || i != at) present = present or (1 shl event.getPointerId(i))
    contacts = contacts and present
    if (landing && bounds.contains(Offset(event.getX(at), event.getY(at)))) {
      if (contacts == 0) refused = false
      contacts = contacts or (1 shl event.getPointerId(at))
    }
    // The pen already on the paper makes this a second contact, as for the history taps.
    val limit = (if (event.pointerCount > 1) MULTI_CONTACT_DP else PALM_DP) * density
    for (i in 0 until event.pointerCount) {
      if (contacts and (1 shl event.getPointerId(i)) == 0) continue
      if (event.isPalm(i, limit) || (i == at && event.flags and MotionEvent.FLAG_CANCELED != 0)) refused = true
    }
    when (event.actionMasked) {
      MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> contacts = 0
      MotionEvent.ACTION_POINTER_UP -> contacts = contacts and (1 shl event.getPointerId(at)).inv()
    }
  }
}

/** Either end of the pen: the hand which holds it usually rests nearby. */
private fun PointerInputChange.isPen() = type == PointerType.Stylus || type == PointerType.Eraser

/** The controls next to the paper ignore a resting hand, including one that grows or is withdrawn after landing. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun Modifier.refusePalm(): Modifier {
  val density = LocalDensity.current.density
  val guard = remember { PalmGuard() }
  return onGloballyPositioned { guard.bounds = it.boundsInRoot() }
    .motionEventSpy { guard.watch(it, density) }
    .pointerInput(guard) {
      awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (guard.refused && !down.isPen()) down.consume()
        do {
          val event = awaitPointerEvent(PointerEventPass.Initial)
          if (guard.refused) event.changes.forEach { if (!it.isPen()) it.consume() }
        } while (event.changes.any { it.pressed })
      }
    }
}
