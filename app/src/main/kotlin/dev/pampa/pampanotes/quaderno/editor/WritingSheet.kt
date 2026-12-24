package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidSheetScaffold
import dev.antigravity.fluidengine.ui.fluid.FluidSheetScaffoldDefaults

/**
 * A sheet where one writes. On a phone in landscape, with the keyboard open, its title and its buttons alone would take all
 * the room and leave nothing of the field. There the buttons go at the end of what scrolls, and the field stays in sight.
 */
@Composable
internal fun WritingSheet(
  title: String,
  modifier: Modifier = Modifier,
  message: String? = null,
  insetBottom: Boolean = true,
  actions: @Composable ColumnScope.() -> Unit,
  content: @Composable ColumnScope.() -> Unit,
) = BoxWithConstraints(Modifier.fillMaxWidth()) {
  val short = maxHeight < LOW_SHEET * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)
  val gap = FluidSheetScaffoldDefaults.BodyGap
  FluidSheetScaffold(
    title = title,
    modifier = modifier,
    message = message,
    contentPadding = if (short) PaddingValues(horizontal = gap) else FluidSheetScaffoldDefaults.ContentPadding,
    insetBottom = insetBottom && !short,
    actions = if (short) null else actions,
  ) {
    content()
    if (short) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) { actions() }
  }
}

/** Below this the fixed parts of a sheet with two buttons leave less than a field and a half. */
private val LOW_SHEET = 320.dp

/** A phone in landscape, or half of it: what stands around the sheet of paper has to give way. */
internal val LOW_WINDOW = 480.dp
