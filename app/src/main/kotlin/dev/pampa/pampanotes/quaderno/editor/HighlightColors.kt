package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidColorDot
import dev.antigravity.fluidengine.ui.fluid.FluidCompactAdaptation
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPortal
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPresentation
import dev.antigravity.fluidengine.ui.fluid.FluidGlassNamespace
import dev.antigravity.fluidengine.ui.fluid.FluidSheetScaffold
import dev.antigravity.fluidengine.ui.fluid.FluidTransitionSource
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.text.visibleTextColor

/** Light enough for black words, and different enough to tell a definition from an example. The first is the one of always. */
internal val HIGHLIGHTS = listOf(
  android.graphics.Color.YELLOW to R.string.qlottobw_yellow,
  0xffa8f0a0.toInt() to R.string.qlottobw_green,
  0xff9fdcff.toInt() to R.string.qlottobw_blue,
  0xffffb8d6.toInt() to R.string.qlottobw_pink,
  0xffffcf8f.toInt() to R.string.qlottobw_orange,
  0xffd9c4ff.toInt() to R.string.qlottobw_violet,
)

/** The same names over the words of a PDF, where the colour lies on the black and not behind it: stronger, and thin enough
 * to leave the words dark. */
internal const val PRINTED_ALPHA = 0x60 shl 24
internal val PRINTED_HIGHLIGHTS = listOf(
  0xffffda27.toInt() to R.string.qlottobw_yellow,
  0xff58d858.toInt() to R.string.qlottobw_green,
  0xff45b8ff.toInt() to R.string.qlottobw_blue,
  0xffff70b0.toInt() to R.string.qlottobw_pink,
  0xffff9d2e.toInt() to R.string.qlottobw_orange,
  0xffa98bff.toInt() to R.string.qlottobw_violet,
)

/** The button they come out of. */
internal object HighlightAnchor

/** The colour for the words which are chosen now, and for the next ones. Small, next to its button: the words stay in sight. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HighlightColors(
  visible: Boolean, namespace: FluidGlassNamespace, current: Int?, highlighted: Boolean, dark: Boolean, onDismiss: () -> Unit,
  colors: List<Pair<Int, Int>> = HIGHLIGHTS, onColor: (Int?) -> Unit,
) {
  val title = stringResource(R.string.qlottobw_highlight_colors)
  val source = remember(namespace) { FluidTransitionSource(HighlightAnchor, namespace) }
  FluidGlassModalPortal(
    visible = visible,
    onDismissRequest = onDismiss,
    presentation = FluidGlassModalPresentation.Popover,
    source = source,
    origin = { source.resolve()?.bounds },
    compactAdaptation = FluidCompactAdaptation.Popover,
    paneTitle = title,
  ) {
    FluidSheetScaffold(title = title, modifier = Modifier.dismissPageSheetOnEscape(onDismiss), insetBottom = false, actions = {
      FluidButton(stringResource(R.string.qlottobw_highlight_none), { onColor(null) }, style = FluidButtonStyle.Plain, enabled = highlighted, fillWidth = true)
    }) {
      val border = MaterialTheme.colorScheme.outline
      FlowRow(Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.Center) {
        for ((color, name) in colors) FluidColorDot(
          color = Color(visibleTextColor(color, dark)),
          selected = current == color,
          label = stringResource(name),
          onClick = { onColor(color) },
          modifier = Modifier.drawWithContent {
            drawContent()
            drawCircle(border, radius = 15.dp.toPx(), style = Stroke(1.dp.toPx()))
          },
        )
      }
    }
  }
}
