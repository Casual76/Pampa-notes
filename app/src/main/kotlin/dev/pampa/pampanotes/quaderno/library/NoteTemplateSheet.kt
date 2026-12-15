package dev.pampa.pampanotes.quaderno.library

import android.content.res.Resources
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSheet
import dev.antigravity.fluidengine.ui.fluid.FluidSheetScaffold
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.NoteTemplateCopy
import dev.pampa.pampanotes.core.quaderno.model.NoteTemplateId
import dev.pampa.pampanotes.core.quaderno.model.PaperTint

internal fun NoteTemplateId.titleRes(): Int = when (this) {
  NoteTemplateId.LECTURE_CORNELL -> R.string.qlotto5_tpl_cornell_title
  NoteTemplateId.MEETING -> R.string.qlotto5_tpl_meeting_title
  NoteTemplateId.CHECKLIST -> R.string.qlotto5_tpl_checklist_title
  NoteTemplateId.STUDY_SHEET -> R.string.qlotto5_tpl_study_title
  NoteTemplateId.MUSIC_STAFF -> R.string.qlotto5_tpl_music_title
  NoteTemplateId.ISOMETRIC_SKETCH -> R.string.qlotto5_tpl_iso_title
}

internal fun NoteTemplateId.subtitleRes(): Int = when (this) {
  NoteTemplateId.LECTURE_CORNELL -> R.string.qlotto5_tpl_cornell_sub
  NoteTemplateId.MEETING -> R.string.qlotto5_tpl_meeting_sub
  NoteTemplateId.CHECKLIST -> R.string.qlotto5_tpl_checklist_sub
  NoteTemplateId.STUDY_SHEET -> R.string.qlotto5_tpl_study_sub
  NoteTemplateId.MUSIC_STAFF -> R.string.qlotto5_tpl_music_sub
  NoteTemplateId.ISOMETRIC_SKETCH -> R.string.qlotto5_tpl_iso_sub
}

internal fun localizedTemplateCopy(resources: Resources, id: NoteTemplateId): NoteTemplateCopy = when (id) {
  NoteTemplateId.LECTURE_CORNELL -> NoteTemplateCopy(
    noteTitle = resources.getString(R.string.qlotto5_tpl_cornell_title),
    primaryHeading = resources.getString(R.string.qlotto5_tpl_cornell_h1),
    secondaryHeading = resources.getString(R.string.qlotto5_tpl_cornell_h2),
    tertiaryHeading = resources.getString(R.string.qlotto5_tpl_cornell_h3),
  )
  NoteTemplateId.MEETING -> NoteTemplateCopy(
    noteTitle = resources.getString(R.string.qlotto5_tpl_meeting_title),
    primaryHeading = resources.getString(R.string.qlotto5_tpl_meeting_h1),
    secondaryHeading = resources.getString(R.string.qlotto5_tpl_meeting_h2),
    tableHeaders = listOf(
      resources.getString(R.string.qlotto5_tpl_meeting_col1),
      resources.getString(R.string.qlotto5_tpl_meeting_col2),
      resources.getString(R.string.qlotto5_tpl_meeting_col3),
    ),
  )
  NoteTemplateId.CHECKLIST -> NoteTemplateCopy(
    noteTitle = resources.getString(R.string.qlotto5_tpl_checklist_title),
    primaryHeading = resources.getString(R.string.qlotto5_tpl_checklist_h1),
    secondaryHeading = resources.getString(R.string.qlotto5_tpl_checklist_h2),
  )
  NoteTemplateId.STUDY_SHEET -> NoteTemplateCopy(
    noteTitle = resources.getString(R.string.qlotto5_tpl_study_title),
    primaryHeading = resources.getString(R.string.qlotto5_tpl_study_h1),
    secondaryHeading = resources.getString(R.string.qlotto5_tpl_study_h2),
    tableHeaders = listOf(
      resources.getString(R.string.qlotto5_tpl_study_col1),
      resources.getString(R.string.qlotto5_tpl_study_col2),
    ),
  )
  NoteTemplateId.MUSIC_STAFF -> NoteTemplateCopy(
    noteTitle = resources.getString(R.string.qlotto5_tpl_music_title),
  )
  NoteTemplateId.ISOMETRIC_SKETCH -> NoteTemplateCopy(
    noteTitle = resources.getString(R.string.qlotto5_tpl_iso_title),
  )
}

/**
 * Lotto 5 (NUCLEO §1.10) · Galleria dei modelli pronti di nota con anteprime vettoriali GPU-safe.
 */
@Composable
internal fun NoteTemplateSheet(
  visible: Boolean,
  onPick: (NoteTemplateId) -> Unit,
  onDismiss: () -> Unit,
) {
  val title = stringResource(R.string.qlotto5_templates_title)
  val lineColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
  val accentColor = MaterialTheme.colorScheme.primary
  val marginColor = MaterialTheme.colorScheme.error.copy(alpha = 0.65f)
  val surfaceBg = MaterialTheme.colorScheme.surfaceContainerLowest
  val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
  val creamBg = Color(PaperTint.CREAM.backgroundArgb(dark))
  val outline = MaterialTheme.colorScheme.outlineVariant
  val previewShape = RoundedCornerShape(6.dp)
  FluidGlassSheet(visible = visible, onDismissRequest = onDismiss, paneTitle = title) {
    FluidSheetScaffold(title = title) {
      FluidListGroup {
        NoteTemplateId.entries.forEachIndexed { index, template ->
          if (index > 0) FluidListDivider()
          val warm = template == NoteTemplateId.CHECKLIST || template == NoteTemplateId.STUDY_SHEET
          val landscape = template == NoteTemplateId.ISOMETRIC_SKETCH
          FluidListRow(
            title = stringResource(template.titleRes()),
            subtitle = stringResource(template.subtitleRes()),
            disclosure = true,
            leadingTile = false,
            leading = {
              Canvas(
                Modifier
                  .size(width = if (landscape) 30.dp else 24.dp, height = if (landscape) 22.dp else 30.dp)
                  .background(if (warm) creamBg else surfaceBg, previewShape)
                  .border(0.75.dp, outline, previewShape)
                  .clip(previewShape),
              ) {
                val stroke = 0.9.dp.toPx()
                val pad = 2.dp.toPx()
                val padSm = 1.6.dp.toPx()
                val checkBox = 2.6.dp.toPx()
                val checkCorner = 0.7.dp.toPx()
                val checkTextX = pad + checkBox + 1.6.dp.toPx()
                when (template) {
                  NoteTemplateId.LECTURE_CORNELL -> {
                    val topY = size.height * 0.22f
                    val botY = size.height * 0.78f
                    val cueX = size.width * 0.30f
                    drawLine(accentColor, Offset(pad, topY * 0.55f), Offset(size.width * 0.7f, topY * 0.55f), stroke * 1.4f)
                    drawLine(lineColor, Offset(0f, topY), Offset(size.width, topY), stroke)
                    drawLine(lineColor, Offset(0f, botY), Offset(size.width, botY), stroke)
                    drawLine(marginColor, Offset(cueX, topY), Offset(cueX, botY), stroke)
                    for (i in 1..3) {
                      val y = topY + (botY - topY) * i / 4f
                      drawLine(lineColor.copy(alpha = 0.35f), Offset(cueX + padSm, y), Offset(size.width - padSm, y), stroke * 0.8f)
                    }
                  }
                  NoteTemplateId.MEETING -> {
                    drawLine(accentColor, Offset(pad, size.height * 0.16f), Offset(size.width * 0.68f, size.height * 0.16f), stroke * 1.5f)
                    val top = size.height * 0.28f
                    val rectH = size.height * 0.30f
                    drawRect(
                      color = lineColor.copy(alpha = 0.65f),
                      topLeft = Offset(pad, top),
                      size = Size(size.width - pad * 2f, rectH),
                      style = Stroke(stroke * 0.85f),
                    )
                    drawLine(lineColor.copy(alpha = 0.55f), Offset(pad, top + rectH * 0.5f), Offset(size.width - pad, top + rectH * 0.5f), stroke * 0.7f)
                    val col = (size.width - pad * 2f) / 3f
                    drawLine(lineColor.copy(alpha = 0.55f), Offset(pad + col, top), Offset(pad + col, top + rectH), stroke * 0.7f)
                    drawLine(lineColor.copy(alpha = 0.55f), Offset(pad + col * 2f, top), Offset(pad + col * 2f, top + rectH), stroke * 0.7f)
                    for (i in 0..1) {
                      val y = size.height * (0.72f + i * 0.13f)
                      drawRoundRect(
                        color = accentColor,
                        topLeft = Offset(pad, y - checkBox / 2f),
                        size = Size(checkBox, checkBox),
                        cornerRadius = CornerRadius(checkCorner, checkCorner),
                        style = Stroke(stroke * 0.85f),
                      )
                      drawLine(lineColor, Offset(checkTextX, y), Offset(size.width - pad, y), stroke * 0.8f)
                    }
                  }
                  NoteTemplateId.CHECKLIST -> {
                    drawLine(accentColor, Offset(pad, size.height * 0.16f), Offset(size.width * 0.65f, size.height * 0.16f), stroke * 1.5f)
                    for (i in 0..3) {
                      val y = size.height * (0.34f + i * 0.16f)
                      drawRoundRect(
                        color = accentColor,
                        topLeft = Offset(pad, y - checkBox / 2f),
                        size = Size(checkBox, checkBox),
                        cornerRadius = CornerRadius(checkCorner, checkCorner),
                        style = Stroke(stroke * 0.9f),
                      )
                      drawLine(lineColor, Offset(checkTextX, y), Offset(size.width - pad, y), stroke * 0.85f)
                    }
                  }
                  NoteTemplateId.STUDY_SHEET -> {
                    val mx = size.width * 0.22f
                    drawLine(marginColor, Offset(mx, 0f), Offset(mx, size.height), stroke * 0.85f)
                    drawLine(accentColor, Offset(mx + padSm, size.height * 0.18f), Offset(size.width - pad, size.height * 0.18f), stroke * 1.4f)
                    val top = size.height * 0.32f
                    val h = size.height * 0.30f
                    drawRect(
                      color = lineColor.copy(alpha = 0.65f),
                      topLeft = Offset(mx + padSm, top),
                      size = Size(size.width - mx - padSm * 2f, h),
                      style = Stroke(stroke * 0.8f),
                    )
                    drawLine(lineColor.copy(alpha = 0.55f), Offset(mx + padSm, top + h * 0.5f), Offset(size.width - padSm, top + h * 0.5f), stroke * 0.7f)
                    for (i in 0..1) {
                      val y = size.height * (0.74f + i * 0.12f)
                      drawLine(lineColor.copy(alpha = 0.5f), Offset(mx + padSm, y), Offset(size.width - pad, y), stroke * 0.8f)
                    }
                  }
                  NoteTemplateId.MUSIC_STAFF -> {
                    for (block in 0..1) {
                      val base = size.height * (0.20f + block * 0.42f)
                      val gap = size.height * 0.055f
                      for (l in 0..4) {
                        val y = base + l * gap
                        drawLine(lineColor, Offset(padSm, y), Offset(size.width - padSm, y), stroke * 0.75f)
                      }
                    }
                  }
                  NoteTemplateId.ISOMETRIC_SKETCH -> {
                    val step = size.width / 4f
                    for (i in 1..3) {
                      val x = i * step
                      drawLine(lineColor.copy(alpha = 0.45f), Offset(x, 0f), Offset(x, size.height), stroke * 0.7f)
                    }
                    for (k in -2..3) {
                      val y0 = k * step * 0.85f
                      drawLine(lineColor.copy(alpha = 0.45f), Offset(0f, y0), Offset(size.width, y0 + size.width * 0.58f), stroke * 0.7f)
                      drawLine(lineColor.copy(alpha = 0.45f), Offset(0f, y0 + size.width * 0.58f), Offset(size.width, y0), stroke * 0.7f)
                    }
                  }
                }
              }
            },
            onClick = { onPick(template) },
          )
        }
      }
    }
  }
}
