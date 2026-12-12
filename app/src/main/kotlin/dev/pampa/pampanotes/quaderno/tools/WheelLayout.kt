package dev.pampa.pampanotes.quaderno.tools

import android.view.accessibility.AccessibilityManager
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleShape
import dev.antigravity.fluidengine.ui.fluid.FluidFloatingCapsuleDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidGlassContainer
import dev.antigravity.fluidengine.ui.fluid.FluidMetrics
import dev.antigravity.fluidengine.ui.fluid.GlassDefaults
import dev.antigravity.fluidengine.ui.fluid.currentGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.fluidGlassPanel
import dev.pampa.pampanotes.core.quaderno.input.WheelPlacement
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private val minimumWheelDiameter = (
  FluidMetrics.TouchTarget * 2 + FluidFloatingCapsuleDefaults.Height + FluidFloatingCapsuleDefaults.Spacing
) * sqrt(2f)

@Composable
internal fun WheelLayout(
  placement: WheelPlacement,
  title: String,
  modifier: Modifier,
  center: @Composable (compact: Boolean) -> Unit,
  actions: @Composable () -> Unit,
) {
  val density = LocalDensity.current
  val diameter = with(density) { (placement.radiusPx * 2).toFloat().toDp() }
  val accessible = touchExploration() || density.fontScale > 1.3f
  val tint = GlassDefaults.panelTint(MaterialTheme.colorScheme.surfaceContainerHighest)
  BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
    val width = minOf(maxWidth, diameter)
    val compact = accessible || placement.anchor != placement.center ||
      width < minimumWheelDiameter || width > maxHeight
    val height = if (compact) minOf(maxHeight, diameter, FluidFloatingCapsuleDefaults.Height) else width
    val viewport = constraints
    val position = Modifier.absoluteOffset {
      val w = width.roundToPx()
      val h = height.roundToPx()
      IntOffset(
        (placement.center.x - w / 2.0).roundToInt().coerceIn(0, viewport.maxWidth - w),
        (placement.center.y - h / 2.0).roundToInt().coerceIn(0, viewport.maxHeight - h),
      )
    }
    FluidGlassContainer(modifier = position) {
      val surface = Modifier
        .size(width, height)
        .fluidGlassPanel(
          backdrop = currentGlassBackdrop(),
          tint = tint,
          shape = FluidCapsuleShape,
          optics = GlassDefaults.panelOptics(compact = compact, overSharpPage = true),
        )
        .clip(FluidCapsuleShape)
        .pointerInput(Unit) { detectTapGestures { } }
        .semantics {
          paneTitle = title
          isTraversalGroup = true
        }
      if (compact) {
        key(title) {
          Row(
            modifier = surface
              .horizontalScroll(rememberScrollState())
              .padding(horizontal = FluidMetrics.GlassSpacing),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            center(true)
            actions()
          }
        }
      } else {
        Layout(
          modifier = surface,
          content = {
            center(false)
            actions()
          },
        ) { measurables, constraints ->
          val side = constraints.maxWidth
          val loose = constraints.copy(minWidth = 0, minHeight = 0)
          val tip = measurables.first().measure(loose)
          val buttons = measurables.drop(1).map { it.measure(loose) }
          val orbit = side / 2.0 - FluidMetrics.TouchTarget.toPx() / sqrt(2.0)
          layout(side, side) {
            tip.placeRelative((side - tip.width) / 2, (side - tip.height) / 2)
            buttons.forEachIndexed { index, button ->
              val angle = index * 2 * PI / buttons.size - PI / 4
              button.placeRelative(
                ((side - button.width) / 2.0 + orbit * sin(angle)).roundToInt(),
                ((side - button.height) / 2.0 - orbit * cos(angle)).roundToInt(),
              )
            }
          }
        }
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
