package dev.pampa.pampanotes.quaderno.tools

import android.os.Build
import android.view.MotionEvent
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.motionEventSpy
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.ContinuousCornerShape
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleShape
import dev.antigravity.fluidengine.ui.fluid.FluidFloatingCapsuleDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidMetrics
import dev.antigravity.fluidengine.ui.fluid.FluidMotion
import dev.antigravity.fluidengine.ui.fluid.GlassDefaults
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.currentGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.fluidGlassId
import dev.antigravity.fluidengine.ui.fluid.fluidGlassPanel
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassNamespace
import dev.pampa.pampanotes.core.quaderno.input.WheelPlacement
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun WheelLayout(
  placement: WheelPlacement,
  title: String,
  modifier: Modifier,
  slots: Int,
  onCover: ((androidx.compose.ui.geometry.Rect, Boolean) -> Unit)?,
  onHover: ((MotionEvent) -> Boolean)?,
  center: @Composable (compact: Boolean) -> Unit,
  actions: @Composable () -> Unit,
) {
  val density = LocalDensity.current
  val explore = touchExploration()
  val reduced = LocalFluidMotionPolicy.current.reducedMotion
  val scheme = MaterialTheme.colorScheme
  val tint = GlassDefaults.panelTint(scheme.surfaceContainerHighest)
  val names = rememberFluidGlassNamespace()
  val ringColor = scheme.onSurface.copy(alpha = 0.08f)
  BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
    val target = with(density) { FluidMetrics.TouchTarget.roundToPx() }
    val strip = with(density) { FluidFloatingCapsuleDefaults.Height.roundToPx() }
    val bounds = remember(placement, constraints, density, slots, explore) {
      WheelBounds(placement, constraints.maxWidth, constraints.maxHeight, density.density, target, strip,
        explore || density.fontScale > 1.3f, slots)
    }
    val compact = bounds.compact
    val shape = if (compact) ContinuousCornerShape(FluidFloatingCapsuleDefaults.Height / 2) else FluidCapsuleShape
    val scroll = rememberScrollState()
    LaunchedEffect(title) { scroll.scrollTo(0) }

    // R38 draws moving glass at its intermediate position, but the controls
    // are already at their destination. Block direct taps until they arrive.
    val travels = Build.VERSION.SDK_INT >= 33 && !reduced
    var arrived by remember(bounds, title, travels) { mutableStateOf(!travels) }
    LaunchedEffect(bounds, title, travels) {
      if (travels) {
        val scale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
        if (scale > 0) {
          withFrameNanos { }
          val end = withFrameNanos { it } + (FluidMotion.PlaneContextMillis * 1_000_000L * scale).toLong()
          while (withFrameNanos { it } < end) { /* wait for the plane */ }
          withFrameNanos { }
        }
        arrived = true
      }
    }

    val currentBounds by rememberUpdatedState(bounds)
    val blocked = remember { booleanArrayOf(false) }
    val surface = Modifier
      .layout { measurable, limits ->
        val panel = measurable.measure(
          if (compact) Constraints(maxWidth = bounds.availableWidth, maxHeight = limits.maxHeight)
          else Constraints.fixed(bounds.diameter, bounds.diameter),
        )
        layout(limits.maxWidth, limits.maxHeight) {
          panel.place(bounds.position(panel.width, panel.height))
        }
      }
      .fluidGlassId("wheel", names)
      .fluidGlassPanel(
        backdrop = currentGlassBackdrop(),
        tint = tint,
        shape = shape,
        optics = GlassDefaults.panelOptics(compact = compact, overSharpPage = true),
      )
      .clip(shape)
      .onGloballyPositioned { onCover?.invoke(it.boundsInWindow(), compact) }
      .motionEventSpy { event ->
        val held = onHover?.invoke(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
          blocked[0] = held ?: (event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY != 0 ||
            event.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER)
        } else if (held == true || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
          blocked[0] = true
        }
      }
      .pointerInput(Unit) {
        awaitEachGesture {
          val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
          val start = currentBounds
          if (blocked[0]) down.consume()
          do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (blocked[0] || start !== currentBounds) event.changes.forEach { it.consume() }
          } while (event.changes.any { it.pressed })
        }
      }
      .pointerInput(Unit) { detectTapGestures { } }
      .semantics {
        paneTitle = title
        isTraversalGroup = true
      }
    CompositionLocalProvider(LocalContentColor provides scheme.onSurface) {
      Box(surface, propagateMinConstraints = true) {
        if (compact) {
          WheelRows(
            bounds.availableWidth, if (explore) 1 else bounds.rows, strip,
            Modifier.horizontalScroll(scroll),
          ) {
            center(true)
            actions()
          }
        } else {
          Layout(
            modifier = Modifier.fillMaxSize().drawBehind {
              val orbitRadius = size.minDimension / 2f - FluidMetrics.TouchTarget.toPx() / sqrt(2f)
              drawCircle(ringColor, radius = orbitRadius, style = Stroke(1.dp.toPx()))
            },
            content = {
              center(false)
              actions()
            },
          ) { measurables, limits ->
            val side = limits.maxWidth
            val loose = limits.copy(minWidth = 0, minHeight = 0)
            val tip = measurables.first().measure(loose)
            val buttons = measurables.drop(1).map { it.measure(loose) }
            val orbit = side / 2.0 - target / sqrt(2.0)
            layout(side, side) {
              tip.placeRelative((side - tip.width) / 2, (side - tip.height) / 2)
              buttons.forEachIndexed { index, button ->
                val angle = index * 2 * PI / buttons.size - PI / 4
                val x = ((side - button.width) / 2.0 + orbit * sin(angle)).roundToInt()
                val y = ((side - button.height) / 2.0 - orbit * cos(angle)).roundToInt()
                button.placeRelative(x, y)
              }
            }
          }
        }
        if (!arrived) Spacer(Modifier.matchParentSize().pointerInput(Unit) {
          awaitEachGesture { awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).consume() }
        })
      }
    }
  }
}

/** Fill the available width before scrolling. Keep TalkBack traversal in a single row. */
@Composable
private fun WheelRows(
  available: Int, maxRows: Int, strip: Int, modifier: Modifier, content: @Composable () -> Unit,
) {
  Layout(content, modifier) { items, limits ->
    val padding = FluidMetrics.GlassSpacing.roundToPx()
    val controls = items.map { it.measure(limits) }
    val rowHeight = controls.maxOf { it.height }
    val columns = available - 2 * padding
    // Find the narrowest lines that preserve command order without adding
    // another row. On a phone this avoids a nearly empty last row.
    fun lineCount(limit: Int): Int {
      var used = 0
      var count = 1
      for (item in controls) {
        if (used > 0 && used + item.width > limit) {
          used = 0
          count++
        }
        used += item.width
      }
      return count
    }
    val lines = minOf(maxRows, lineCount(columns))
    var widest = controls.sumOf { it.width }
    var lower = if (lines == 1) widest else controls.maxOf { it.width }
    while (lower < widest) {
      val mid = (lower + widest) / 2
      if (lineCount(mid) <= lines) widest = mid else lower = mid + 1
    }
    val height = minOf(limits.maxHeight, strip + (lines - 1) * rowHeight)
    layout(widest + 2 * padding, height) {
      var y = (height - lines * rowHeight) / 2
      var from = 0
      while (from < controls.size) {
        var to = from
        var line = 0
        while (to < controls.size && line + controls[to].width <= widest) line += controls[to++].width
        var x = padding + (widest - line) / 2
        for (index in from until to) {
          val item = controls[index]
          item.placeRelative(x, y + (rowHeight - item.height) / 2)
          x += item.width
        }
        from = to
        y += rowHeight
      }
    }
  }
}

@Composable
private fun touchExploration(): Boolean {
  val manager = LocalContext.current.getSystemService(AccessibilityManager::class.java)
  var exploring by remember(manager) { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
  DisposableEffect(manager) {
    val listener = AccessibilityManager.TouchExplorationStateChangeListener { exploring = it }
    manager?.addTouchExplorationStateChangeListener(listener)
    exploring = manager?.isTouchExplorationEnabled == true
    onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
  }
  return exploring
}
