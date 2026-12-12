package dev.pampa.pampanotes.quaderno.tools

import android.graphics.Matrix
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.quaderno.ink.LaserStyle
import dev.pampa.pampanotes.quaderno.ink.LaserTrail

internal fun NotebookTools.laserTint(color: Color) =
  copy(laserColor = color.copy(alpha = 1f).toArgb(), laserRainbow = false)

@Composable
internal fun LaserOptions(tools: NotebookTools, onTools: (NotebookTools) -> Unit, recents: FluidRecentColors) {
  val scheme = MaterialTheme.colorScheme
  val stroke = remember {
    PenStroke(id = "laser", brush = Brush.MONOLINE, points = InkPoints.Builder(2).apply {
      add(0f, 0f, 0)
      add(1f, 0f, 32)
    }.build())
  }
  val trail = remember { LaserTrail() }
  Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing)) {
    for (style in LaserStyle.entries) {
      val name = stringResource(when (style) {
        LaserStyle.SOLID -> R.string.qtools_laser_solid
        LaserStyle.OUTLINE -> R.string.qtools_laser_outline
        LaserStyle.DOT -> R.string.qtools_laser_dot
      })
      val transform = remember { Matrix() }
      val chosen = tools.laserStyle == style
      Canvas(Modifier.weight(1f).height(FluidMetrics.TouchTarget)
        .semantics { contentDescription = name; selected = chosen }
        .background(if (chosen) scheme.primaryContainer else scheme.surfaceContainer, FluidCapsuleShape)
        .fluidPressable(onClick = { onTools(tools.copy(laserStyle = style)) },
          role = Role.RadioButton, focusShape = FluidCapsuleShape, grip = FluidPressGrip.YieldsToScroll)) {
        val width = if (style == LaserStyle.DOT) 0f else (size.width - 30.dp.toPx()).coerceAtLeast(0f)
        transform.setScale(width, 1f)
        transform.postTranslate(center.x - width * .5f, center.y)
        trail.draw(drawContext.canvas.nativeCanvas, stroke, transform, density, style, tools.laserRainbow, tools.laserColor)
      }
    }
  }
  FluidListGroup(Modifier.selectableGroup()) {
    FluidChoiceRow(stringResource(R.string.qtools_laser_rainbow), tools.laserRainbow,
      onSelect = { onTools(tools.copy(laserRainbow = true)) })
    FluidListDivider()
    FluidChoiceRow(stringResource(R.string.qtools_laser_tint), !tools.laserRainbow,
      onSelect = { onTools(tools.copy(laserRainbow = false)) })
    if (!tools.laserRainbow) {
      FluidListDivider()
      FluidColorRow(title = stringResource(R.string.qtools_color), color = Color(tools.laserColor),
        onColorChange = { onTools(tools.laserTint(it)) }, supportsOpacity = false, recents = recents)
    }
  }
  Text(stringResource(R.string.qtools_laser_hint), style = MaterialTheme.typography.bodyMedium,
    color = scheme.onSurfaceVariant)
}
