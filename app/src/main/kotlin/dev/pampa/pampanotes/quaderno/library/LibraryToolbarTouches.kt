package dev.pampa.pampanotes.quaderno.library

import android.os.Build
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import dev.antigravity.fluidengine.ui.fluid.FluidMotion
import dev.antigravity.fluidengine.ui.fluid.FluidScreenDefaults
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import kotlinx.coroutines.delay
import kotlin.coroutines.coroutineContext

internal enum class LibraryBar { Selection, Trash, Typing, Results, Create, Recordings, Browse }

/**
 * FluidPageHost draws the toolbar above the page. A tap where a button is still
 * disappearing can otherwise activate its replacement. Only intercept new presses
 * in that row. The sidebar, note list, keyboard and accessibility actions stay live.
 */
internal class LibraryToolbarTouches {
  var moving = false
  var height = 0f

  var selectionKey: ((KeyEvent) -> Boolean)? = null
}

// Keys from the top row also go through the page host, outside FluidScreen.
internal fun Modifier.libraryToolbarHost(owner: LibraryToolbarTouches?): Modifier {
  if (owner == null) return this
  return onPreviewKeyEvent { owner.selectionKey?.invoke(it) == true }.toolbarPresses(owner)
}

private fun Modifier.toolbarPresses(owner: LibraryToolbarTouches): Modifier {
  if (Build.VERSION.SDK_INT < 33) return this
  return pointerInput(owner) {
    awaitEachGesture {
      val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
      if (owner.moving && down.position.y < owner.height) down.consume()
    }
  }
}

@Composable
internal fun Modifier.libraryToolbarTouches(
  row: LibraryBar, back: Boolean, host: LibraryToolbarTouches?, selectionKey: ((KeyEvent) -> Boolean)?,
): Modifier {
  if (host != null) {
    SideEffect { host.selectionKey = selectionKey }
    DisposableEffect(host) { onDispose { host.selectionKey = null } }
  }
  if (Build.VERSION.SDK_INT < 33 || LocalFluidMotionPolicy.current.reducedMotion) return this
  val owner = host ?: remember { LibraryToolbarTouches() }
  val current = remember(row, back) { Any() }
  val initial = remember { current }
  DisposableEffect(owner) { onDispose { owner.moving = false } }
  LaunchedEffect(owner, current) {
    if (initial !== current) {
      owner.moving = true
      awaitLibraryBar()
    }
    owner.moving = false
  }
  val height = with(LocalDensity.current) { FluidScreenDefaults.topBarHeight().toPx() }
  SideEffect { owner.height = height }
  return if (host == null) toolbarPresses(owner) else this
}

internal suspend fun awaitLibraryBar() {
  val scale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
  if (scale <= 0f) return
  // R38 measures the new positions, starts on the next frame and draws the
  // arrival on the first frame after the context transition has run its course.
  repeat(2) { withFrameNanos { } }
  delay((FluidMotion.PlaneContextMillis * scale).toLong())
  repeat(2) { withFrameNanos { } }
}
