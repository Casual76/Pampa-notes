package dev.pampa.pampanotes.quaderno.tools

import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.Animatable
import androidx.compose.material3.LocalContentColor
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleShape
import dev.antigravity.fluidengine.ui.fluid.FluidFloatingCapsuleDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidGlassContainer
import dev.antigravity.fluidengine.ui.fluid.FluidMetrics
import dev.antigravity.fluidengine.ui.fluid.FluidMotion
import dev.antigravity.fluidengine.ui.fluid.GlassDefaults
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.currentGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.fluidGlassPanel
import dev.pampa.pampanotes.core.quaderno.input.WheelPlacement
import kotlinx.coroutines.launch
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
  val motion = LocalFluidMotionPolicy.current
  val diameter = with(density) { (placement.radiusPx * 2).toFloat().toDp() }
  val accessible = touchExploration() || density.fontScale > 1.3f
  val scheme = MaterialTheme.colorScheme
  val tint = GlassDefaults.panelTint(scheme.surfaceContainerHighest)
  val ringColor = scheme.onSurface.copy(alpha = 0.08f)
  // D46 · Sbocciatura elastica della ruota S Pen e transizione radiale morbida al cambio scheda.
  val bloom = remember { Animatable(if (motion.allowElasticity) 0.86f else 1f) }
  val entranceAlpha = remember { Animatable(if (motion.allowElasticity) 0f else 1f) }
  val pageBloom = remember { Animatable(1f) }
  LaunchedEffect(motion.allowElasticity) {
    if (!motion.allowElasticity) {
      entranceAlpha.snapTo(1f)
      bloom.snapTo(1f)
      pageBloom.snapTo(1f)
    } else if (bloom.value < 1f || entranceAlpha.value < 1f) {
      launch { entranceAlpha.animateTo(1f, FluidMotion.fadeIn(140)) }
      bloom.animateTo(1f, FluidMotion.menuOpen())
    }
  }
  var previousTitle by remember { mutableStateOf(title) }
  BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
    val width = minOf(maxWidth, diameter)
    val compact = accessible || placement.anchor != placement.center ||
      width < minimumWheelDiameter || width > maxHeight
    val height = if (compact) minOf(maxHeight, diameter, FluidFloatingCapsuleDefaults.Height) else width
    LaunchedEffect(title, compact, motion.allowElasticity) {
      if (compact || !motion.allowElasticity) {
        previousTitle = title
        pageBloom.snapTo(1f)
      } else if (title != previousTitle) {
        previousTitle = title
        pageBloom.snapTo(0.9f)
        pageBloom.animateTo(1f, FluidMotion.snappy())
      }
    }
    val viewport = constraints
    val position = Modifier.absoluteOffset {
      val w = width.roundToPx()
      val h = height.roundToPx()
      IntOffset(
        (placement.center.x - w / 2.0).roundToInt().coerceIn(0, viewport.maxWidth - w),
        (placement.center.y - h / 2.0).roundToInt().coerceIn(0, viewport.maxHeight - h),
      )
    }
    FluidGlassContainer(
      modifier = position.graphicsLayer {
        val s = bloom.value
        scaleX = s
        scaleY = s
        alpha = entranceAlpha.value
      },
    ) {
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
      CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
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
            modifier = surface.drawBehind {
              val orbitRadius = size.minDimension / 2f - FluidMetrics.TouchTarget.toPx() / sqrt(2f)
              if (orbitRadius > 0f) {
                drawCircle(ringColor, radius = orbitRadius, style = Stroke(1.dp.toPx()))
              }
            },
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
                val x = ((side - button.width) / 2.0 + orbit * sin(angle)).roundToInt()
                val y = ((side - button.height) / 2.0 - orbit * cos(angle)).roundToInt()
                button.placeRelativeWithLayer(x, y) {
                  val s = pageBloom.value
                  scaleX = s
                  scaleY = s
                }
              }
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
