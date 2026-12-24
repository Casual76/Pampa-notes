package dev.pampa.pampanotes.quaderno.tools

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.core.quaderno.model.TapePattern
import dev.pampa.pampanotes.core.quaderno.model.TapeStyle
import dev.pampa.pampanotes.quaderno.editor.TapeStudy
import dev.pampa.pampanotes.quaderno.ink.TapeLook
import dev.pampa.pampanotes.quaderno.ink.TapePalette
import dev.pampa.pampanotes.quaderno.ink.TapePatternCache
import dev.pampa.pampanotes.quaderno.ink.TapeShape

internal val NotebookTools.clearLabel: Int
  get() = when {
    eraseTapeOnly && eraseHighlighterOnly -> R.string.qtools_clear_both
    eraseTapeOnly -> R.string.qtools_clear_tape
    eraseHighlighterOnly -> R.string.qtools_clear_marks
    else -> R.string.qtools_clear_ink
  }

private enum class TapeTab { COLOR, PATTERN }

internal val TapePattern.label: Int
  get() = when (this) {
    TapePattern.PLAIN -> R.string.qtools_tape_plain
    TapePattern.DOTS -> R.string.qtools_tape_dots
    TapePattern.CROSSES -> R.string.qtools_tape_crosses
    TapePattern.STRIPES -> R.string.qtools_tape_stripes
    TapePattern.CHECKS -> R.string.qtools_tape_checks
    TapePattern.WAVES -> R.string.qtools_tape_waves
    TapePattern.GRID -> R.string.qtools_tape_grid
    TapePattern.ZIGZAG -> R.string.qtools_tape_zigzag
    TapePattern.CONFETTI -> R.string.qtools_tape_confetti
    TapePattern.FLOWERS -> R.string.qtools_tape_flowers
    TapePattern.LEAVES -> R.string.qtools_tape_leaves
    TapePattern.HEARTS -> R.string.qtools_tape_hearts
    TapePattern.STARS_MOONS -> R.string.qtools_tape_stars_moons
    TapePattern.TARTAN -> R.string.qtools_tape_tartan
    TapePattern.GINGHAM -> R.string.qtools_tape_gingham
    TapePattern.HOUNDSTOOTH -> R.string.qtools_tape_houndstooth
    TapePattern.LINEN -> R.string.qtools_tape_linen
    TapePattern.RULED_PAPER -> R.string.qtools_tape_ruled_paper
    TapePattern.MILLIMETER -> R.string.qtools_tape_millimeter
    TapePattern.STAMPS -> R.string.qtools_tape_stamps
  }

private val TapePalette.Group.label: Int
  get() = when (this) {
    TapePalette.Group.CLASSICS -> R.string.qtools_tape_group_classics
    TapePalette.Group.NATURE -> R.string.qtools_tape_group_nature
    TapePalette.Group.TEXTILES -> R.string.qtools_tape_group_textiles
    TapePalette.Group.STATIONERY -> R.string.qtools_tape_group_stationery
  }

/** The «Nastro» panel: one place for the look of the next strip, its placing and the review. */
@Composable
internal fun TapeOptions(
  tools: NotebookTools,
  onTools: (NotebookTools) -> Unit,
  recents: FluidRecentColors,
  study: TapeStudy?,
  clearTapes: (() -> Unit)?,
  close: () -> Unit,
) {
  TapePreview(tools)
  TapeThicknessChoices(tools, onTools)
  FluidListGroup {
    FluidToggleRow(
      title = stringResource(R.string.qtools_tape_straight), checked = tools.tapeStraight,
      onCheckedChange = { onTools(tools.copy(tapeStraight = it)) },
    )
    FluidListDivider()
    FluidToggleRow(
      title = stringResource(R.string.qtools_tape_fit), checked = tools.tapeFitText,
      subtitle = if (tools.tapeFitText) stringResource(R.string.qtools_tape_fit_note) else "",
      onCheckedChange = { onTools(tools.copy(tapeFitText = it)) },
    )
  }
  var tab by rememberSaveable { mutableStateOf(if (tools.tapePattern == TapePattern.PLAIN) TapeTab.COLOR else TapeTab.PATTERN) }
  val colorTab = stringResource(R.string.qtools_color)
  val patternTab = stringResource(R.string.qtools_tape_patterns)
  FluidSegmentedControl(
    options = TapeTab.entries, selected = tab, onSelect = { tab = it }, modifier = Modifier.fillMaxWidth(),
    label = { if (it == TapeTab.COLOR) colorTab else patternTab },
  )
  when (tab) {
    TapeTab.COLOR -> TapeColors(tools, onTools, recents)
    TapeTab.PATTERN -> TapePatterns(tools, onTools)
  }
  if (clearTapes != null) {
    FluidButton(stringResource(R.string.qtools_tape_remove_all), {
      close()
      clearTapes()
    }, style = FluidButtonStyle.Destructive, fillWidth = true, grip = FluidPressGrip.YieldsToScroll)
  }
  Text(stringResource(R.string.qtools_tape_tip), style = MaterialTheme.typography.bodyMedium)
  if (study != null && study.count > 0) {
    val opened = study.revealed.size
    val canReveal = opened < study.count
    Text(stringResource(R.string.qtools_tape_progress, opened, study.count),
      modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleSmall)
    FluidButton(stringResource(R.string.qtools_tape_show), { study.next(); close() },
      enabled = canReveal, fillWidth = true, grip = FluidPressGrip.YieldsToScroll)
    FluidButton(stringResource(R.string.qtools_tape_show_all), { study.revealAll(); close() },
      style = FluidButtonStyle.Tinted, enabled = canReveal, fillWidth = true, grip = FluidPressGrip.YieldsToScroll)
    FluidButton(stringResource(R.string.qtools_tape_cover_all), { study.coverPage(); close() },
      style = FluidButtonStyle.Tinted, enabled = opened > 0, fillWidth = true, grip = FluidPressGrip.YieldsToScroll)
  }
  Text(stringResource(R.string.qtools_tape_privacy), style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** A strip drawn by the sheet's own renderer, cached by geometry/pattern so the panel never stalls the UI thread. */
private class TapeSample {
  val shape = TapeShape()
  val look = TapeLook()
  val path = android.graphics.Path()
  val patternCache = TapePatternCache()
  private var builtStroke: PenStroke? = null
  private var builtId = ""
  private var builtWidth = Float.NaN
  private var builtStraight = false
  private var builtLength = Float.NaN
  private var builtPattern: TapePattern? = null

  fun prepare(id: String, color: Int, width: Float, pattern: TapePattern, straight: Boolean, length: Float): PenStroke {
    val opaqueColor = color or (0xff shl 24)
    val sameShape = builtStroke != null && builtId == id && builtWidth == width &&
      builtStraight == straight && builtLength == length
    if (sameShape && builtPattern == pattern && builtStroke!!.color == opaqueColor) return builtStroke!!
    val stroke = sampleStroke(id, opaqueColor, width, pattern, straight, length)
    if (!sameShape) {
      shape.build(stroke, path)
      patternCache.picture = null
      builtId = id
      builtWidth = width
      builtStraight = straight
      builtLength = length
    } else if (builtPattern != pattern) {
      patternCache.picture = null
    }
    builtPattern = pattern
    builtStroke = stroke
    return stroke
  }
}

private fun sampleStroke(id: String, color: Int, width: Float, pattern: TapePattern, straight: Boolean, length: Float) =
  PenStroke(id, Brush.TAPE, color or (0xff shl 24), width, InkPoints.Builder().apply {
    if (straight) {
      add(0f, 0f, 0)
      add(length, 0f, 40)
    } else for (i in 0..24) {
      val t = i / 24f
      add(length * t, width * .55f * kotlin.math.sin(t * 2 * Math.PI.toFloat()), i * 8)
    }
  }.build(), tape = TapeStyle(pattern).takeUnless { it.isDefault })

private fun DrawScope.drawSample(sample: TapeSample, stroke: PenStroke, unit: Float, mirror: Boolean) {
  drawIntoCanvas { canvas ->
    val native = canvas.nativeCanvas
    val saved = native.save()
    try {
      native.translate(center.x, center.y)
      native.scale(if (mirror) -unit else unit, unit)
      native.translate(-stroke.points.x(stroke.points.size - 1) / 2, 0f)
      sample.look.draw(native, stroke, sample.path, stroke.color, cache = sample.patternCache)
    } finally {
      native.restoreToCount(saved)
    }
  }
}

@Composable
private fun TapePreview(tools: NotebookTools) {
  val sample = remember { TapeSample() }
  val scheme = MaterialTheme.colorScheme
  val mirror = LocalLayoutDirection.current == LayoutDirection.Rtl
  val description = stringResource(R.string.qtools_tape_preview)
  Canvas(Modifier.fillMaxWidth().height(FluidMetrics.TouchTarget * 2)
    .background(scheme.surfaceContainerHigh, ContinuousCornerShape(FluidRadius.Card))
    .semantics { contentDescription = description }) {
    val width = tools.tape.width
    // One sheet unit is one dp, unless a wide strip has to shrink to fit the frame.
    val unit = minOf(density, size.height * .62f / (width * 2.1f), size.width * .7f / 240f)
    val stroke = sample.prepare("anteprima", tools.tape.color, width, tools.tapePattern, tools.tapeStraight, 240f)
    drawSample(sample, stroke, unit, mirror)
  }
}

/** D59: the three thicknesses, always in view; fitting to the text can only make a strip thinner. */
@Composable
private fun TapeThicknessChoices(tools: NotebookTools, onTools: (NotebookTools) -> Unit) {
  val inUse = stringResource(R.string.qtools_tape_thickness_chosen)
  Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.SpaceEvenly) {
    for (thickness in TapeThickness.entries) {
      val chosen = tools.tape.width == thickness.width
      val scheme = MaterialTheme.colorScheme
      val label = stringResource(thickness.label)
      FluidCapsuleAction(
        icon = InkSymbols.tapeThickness(thickness), contentDescription = label,
        onClick = { onTools(tools.copy(tape = tools.tape.copy(width = thickness.width))) },
        // Three exclusive choices: radio semantics, like the tools of the dock.
        modifier = Modifier.semantics {
          role = Role.RadioButton
          selected = chosen
          if (chosen) stateDescription = inUse
        }.then(if (chosen) Modifier.background(scheme.primaryContainer, FluidCapsuleShape) else Modifier),
        tint = if (chosen) scheme.onPrimaryContainer else scheme.onSurface,
        grip = FluidPressGrip.YieldsToScroll,
      )
    }
  }
}

@Composable
private fun TapeColors(tools: NotebookTools, onTools: (NotebookTools) -> Unit, recents: FluidRecentColors) {
  val current = tools.tape.color or (0xff shl 24)
  val border = MaterialTheme.colorScheme.outline.copy(alpha = .65f)
  Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(),
    horizontalArrangement = Arrangement.SpaceEvenly) {
    for (color in TapePalette.colors) {
      val swatch = Color(color)
      FluidColorDot(
        color = swatch, selected = color == current, label = fluidColorName(swatch, fluidLanguage()),
        onClick = { onTools(tools.copy(tape = tools.tape.copy(color = color))) },
        // Pastels need a rim on a light panel, like the quick ink colours.
        modifier = Modifier.drawWithContent {
          drawContent()
          drawCircle(border, radius = 15.dp.toPx(), style = Stroke(1.dp.toPx()))
        },
      )
    }
  }
  FluidListGroup {
    FluidColorRow(
      title = stringResource(R.string.qtools_tape_other_color), color = Color(current),
      onColorChange = { onTools(tools.copy(tape = tools.tape.copy(color = it.toArgb() or (0xff shl 24)))) },
      supportsOpacity = false, recents = recents,
    )
  }
}

@Composable
private fun TapePatterns(tools: NotebookTools, onTools: (NotebookTools) -> Unit) {
  val scheme = MaterialTheme.colorScheme
  val mirror = LocalLayoutDirection.current == LayoutDirection.Rtl
  Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing)) {
    for ((group, presets) in TapePalette.groups) {
      Text(
        text = stringResource(group.label),
        style = MaterialTheme.typography.labelMedium,
        color = scheme.onSurfaceVariant,
        modifier = Modifier.padding(top = if (group == TapePalette.Group.CLASSICS) 0.dp else 4.dp),
      )
      val options = if (group == TapePalette.Group.CLASSICS) {
        listOf(TapePattern.PLAIN to tools.tape.color) + presets
      } else presets
      for (row in options.chunked(3)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing)) {
          for ((pattern, color) in row) {
            val chosen = tools.tapePattern == pattern
            val name = stringResource(pattern.label)
            val shape = ContinuousCornerShape(FluidRadius.Control)
            val borderShape = shape.fluidClipShape
            val sample = remember { TapeSample() }
            Box(
              Modifier.weight(1f).height(FluidMetrics.TouchTarget)
                .background(if (chosen) scheme.primaryContainer else scheme.surfaceContainerLowest, borderShape)
                .border(
                  width = if (chosen) 1.5.dp else 0.75.dp,
                  color = if (chosen) scheme.primary else scheme.outlineVariant.copy(alpha = .45f),
                  shape = borderShape,
                )
                .fluidClip(shape)
                .selectable(chosen, role = Role.RadioButton) {
                  onTools(tools.copy(tapePattern = pattern, tape = tools.tape.copy(color = color or (0xff shl 24))))
                }
                .semantics { contentDescription = name },
              contentAlignment = Alignment.Center,
            ) {
              Canvas(Modifier.fillMaxSize().padding(FluidMetrics.GlassSpacing)) {
                // A short, full swatch: the pattern has to be readable at the size of a button.
                val stroke = sample.prepare("schema-${pattern.name}", color, 30f, pattern, true, 60f)
                drawSample(sample, stroke, minOf(size.width / 92f, size.height / 32f), mirror)
              }
            }
          }
          repeat(3 - row.size) { Box(Modifier.weight(1f)) }
        }
      }
    }
  }
}
