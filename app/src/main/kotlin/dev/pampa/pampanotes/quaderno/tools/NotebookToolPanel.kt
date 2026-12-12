package dev.pampa.pampanotes.quaderno.tools

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.Close
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.quaderno.editor.dismissPageSheetOnEscape
import kotlin.math.roundToInt

/** Anchor to the command on tablets. Let Fluid adapt to a sheet in compact windows. */
@Composable
internal fun NotebookToolPanel(
  visible: Boolean,
  source: FluidTransitionSource?,
  title: String,
  close: () -> Unit,
  content: @Composable ColumnScope.() -> Unit,
) {
  FluidGlassModalPortal(
    visible = visible, source = source, origin = { source?.resolve()?.bounds }, onDismissRequest = close,
    paneTitle = title, compactAdaptation = FluidCompactAdaptation.Sheet,
  ) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(focus) { focus.requestFocus() }
    // Keep the header in the scroll range too. With large type a fixed header can
    // take all the space above a landscape keyboard.
    Column(Modifier.fillMaxWidth().dismissPageSheetOnEscape(close).focusRequester(focus).focusable()
      .verticalScroll(rememberScrollState()).padding(FluidSheetScaffoldDefaults.ContentPadding),
      verticalArrangement = Arrangement.spacedBy(FluidMetrics.GroupSpacing)) {
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).semantics { heading() })
        FluidBarAction(FluidIcons.Close, stringResource(R.string.qtools_panel_close), close)
      }
      content()
    }
  }
}

@Composable
internal fun WritingOptions(tools: NotebookTools, onTools: (NotebookTools) -> Unit, dark: Boolean) {
  val example = remember { Path() }
  val paper = if (dark) Color.Black else Color.White
  val ink = if (dark) Color.White else Color.Black
  val accent = if (dark) Color(0xff91bcff) else Color(0xff2361be)
  Canvas(Modifier.fillMaxWidth().height(64.dp).background(paper, ContinuousCornerShape(FluidRadius.Control))) {
    val baseline = size.height * .76f
    if (tools.writingGuide) drawLine(accent.copy(alpha = tools.guideStrength / 100f),
      Offset(size.width * .04f, baseline), Offset(size.width * .96f, baseline), .9.dp.toPx())
    val unit = minOf(size.width / 10f, size.height * .46f)
    val x = center.x - unit * 2.2f
    val y = baseline - unit * .11f
    example.rewind()
    example.moveTo(x, y)
    example.cubicTo(x + unit, y - unit, x + .24f * unit, y - 1.6f * unit, x + .2f * unit, y - .4f * unit)
    example.cubicTo(x + .17f * unit, y + .5f * unit, x + unit, y, x + unit, y - .45f * unit)
    for (i in 1..3) {
      val start = x + i * unit
      example.cubicTo(start + unit * .35f, y - unit, start - unit * .2f, y, start + unit * .45f, y)
      example.quadraticTo(start + unit * .7f, y, start + unit, y - .45f * unit)
    }
    drawPath(example, color = ink, style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round))
  }
  FluidListGroup {
    FluidToggleRow(
      title = stringResource(R.string.qtools_guide_visible), checked = tools.writingGuide,
      onCheckedChange = { onTools(tools.copy(writingGuide = it)) },
    )
    if (tools.writingGuide) {
      FluidListDivider()
      FluidSliderRow(
        title = stringResource(R.string.qtools_guide_strength),
        value = tools.guideStrength.toFloat(), valueRange = 25f..100f,
        modifier = Modifier.sliderKeys(tools.guideStrength.toFloat(), 25f..100f, 5f) {
          onTools(tools.copy(guideStrength = it.roundToInt()))
        },
        valueLabel = sizeText(tools.guideStrength.toFloat()) + "%",
        onValueChange = { onTools(tools.copy(guideStrength = it.roundToInt().coerceIn(25, 100))) },
      )
      FluidListDivider()
      FluidToggleRow(
        title = stringResource(R.string.qtools_guide_hold), checked = tools.keepGuide,
        onCheckedChange = { onTools(tools.copy(keepGuide = it)) },
      )
    }
  }
  Text(stringResource(R.string.qtools_guide_note), style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant)
}
