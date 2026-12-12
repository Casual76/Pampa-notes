package dev.pampa.pampanotes.quaderno.library

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.Cover
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.ui.common.folderVividColors

@Composable
internal fun LibraryCoverSheet(
  note: NoteInfo?,
  preview: @Composable (String) -> Unit,
  onDismiss: () -> Unit,
  onPick: (NoteInfo, Cover?) -> Unit,
) {
  val title = stringResource(R.string.qlibrary_cover)
  FluidGlassModalPortal(
    item = note,
    onDismissRequest = onDismiss,
    presentation = FluidGlassModalPresentation.Sheet,
    paneTitle = title,
  ) { shown ->
    FluidSheetScaffold(title = title) {
      val shape = ContinuousCornerShape(FluidRadius.Control)
      Row(
        modifier = Modifier.fillMaxWidth()
          .semantics { selected = shown.cover == null }
          .fluidPressable(
            role = Role.RadioButton,
            focusShape = shape,
            onClick = { if (shown.id == note?.id) onPick(shown, null) },
          ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GroupSpacing),
      ) {
        Box(
          Modifier.size(FluidMetrics.TabBarHeight).background(MaterialTheme.colorScheme.surface, shape)
            .fluidClip(shape).clearAndSetSemantics {},
        ) { if (shown.id == note?.id) preview(shown.id) }
        Text(
          text = stringResource(R.string.qlibrary_automatic),
          modifier = Modifier.weight(1f),
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.onSurface,
        )
        FluidSelectionMark(selected = shown.cover == null, contentDescription = null)
      }
      Cover.entries.chunked(2).forEach { pair ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GroupSpacing)) {
          pair.forEach { cover ->
            val chosen = shown.cover == cover
            Column(
              modifier = Modifier.weight(1f)
                .semantics { selected = chosen }
                .fluidPressable(
                  role = Role.RadioButton,
                  focusShape = shape,
                  onClick = { if (shown.id == note?.id) onPick(shown, cover) },
                ),
              verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
            ) {
              Box(Modifier.fillMaxWidth().aspectRatio(1f).fluidClip(shape)) {
                CoverArt(cover)
                if (chosen) {
                  FluidSelectionMark(
                    selected = true,
                    onPhoto = true,
                    contentDescription = null,
                    modifier = Modifier.align(Alignment.TopEnd).padding(FluidMetrics.GroupSpacing),
                  )
                }
              }
              val label = when (cover) {
                Cover.COAST -> R.string.qlibrary_coast
                Cover.HILLS -> R.string.qlibrary_hills
                Cover.NIGHT -> R.string.qlibrary_night
                Cover.SUNRISE -> R.string.qlibrary_sunrise
              }
              Text(
                text = stringResource(label),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
              )
            }
          }
        }
      }
    }
  }
}

@Composable
internal fun CoverArt(cover: Cover) {
  val tone = when (cover) {
    Cover.COAST -> FluidTone.Info
    Cover.HILLS -> FluidTone.Success
    Cover.NIGHT -> FluidTone.Primary
    Cover.SUNRISE -> FluidTone.Warning
  }
  val palette = folderVividColors(tone)
  val rose = folderVividColors(FluidTone.Danger).start
  val amber = folderVividColors(FluidTone.Warning).start
  val scheme = MaterialTheme.colorScheme
  val light = if (GlassDefaults.isDarkSurface()) scheme.onSurface else scheme.surface
  val ink = lerp(palette.end, scheme.scrim, .42f)
  val mist = lerp(palette.start, light, .76f)
  Canvas(Modifier.fillMaxSize()) {
    val w = size.width
    val h = size.height
    val unit = size.minDimension
    fun point(x: Float, y: Float) = Offset(w * x, h * y)
    fun ridge(color: Color, start: Float, a: Float, b: Float, end: Float) {
      drawPath(Path().apply {
        moveTo(0f, start * h)
        cubicTo(w * .36f, a * h, w * .67f, b * h, w, end * h)
        lineTo(w, h)
        lineTo(0f, h)
        close()
      }, color)
    }
    when (cover) {
      Cover.COAST -> {
        drawRect(Brush.verticalGradient(listOf(mist, light)))
        drawCircle(amber, unit * .09f, point(.74f, .22f))
        ridge(palette.start, .49f, .44f, .67f, .46f)
        ridge(ink, .66f, .82f, .4f, .65f)
        ridge(mist, .82f, .5f, .91f, .74f)
        ridge(palette.end, .84f, .55f, .95f, .76f)
        drawPath(Path().apply {
          moveTo(w * .29f, h * .49f)
          lineTo(w * .43f, h * .21f)
          lineTo(w * .43f, h * .49f)
          close()
        }, ink)
      }
      Cover.HILLS -> {
        drawRect(mist)
        drawCircle(light, unit * .18f, point(.36f, .36f))
        ridge(lerp(palette.start, light, .36f), .37f, .14f, .76f, .52f)
        ridge(palette.start, .68f, .62f, .21f, .38f)
        ridge(ink, .52f, .5f, .82f, .78f)
        repeat(5) { line ->
          val y = .59f + line * .055f
          val contour = Path().apply {
            moveTo(0f, y * h)
            cubicTo(w * .36f, (y - .02f) * h, w * .67f, (y + .3f) * h, w, (y + .26f) * h)
          }
          drawPath(contour, palette.start, style = Stroke(unit * .005f))
        }
      }
      Cover.NIGHT -> {
        drawRect(Brush.verticalGradient(listOf(ink, palette.start)))
        drawCircle(light, unit * .13f, point(.68f, .28f))
        drawCircle(lerp(ink, palette.start, .23f), unit * .12f, point(.73f, .23f))
        val stars = listOf(point(.12f, .31f), point(.28f, .2f), point(.42f, .35f), point(.35f, .46f))
        stars.zipWithNext { a, b -> drawLine(mist, a, b, unit * .003f) }
        stars.forEach { star -> drawCircle(light, unit * .013f, star) }
        ridge(palette.end, .74f, .5f, .87f, .51f)
        ridge(ink, .66f, .56f, .88f, .82f)
      }
      Cover.SUNRISE -> {
        drawRect(Brush.verticalGradient(listOf(mist, light)))
        val sun = point(.5f, .58f)
        repeat(4) { step ->
          drawCircle(amber, (.31f + step * .055f) * unit, sun, style = Stroke(unit * .005f))
        }
        drawCircle(Brush.verticalGradient(listOf(amber, rose)), unit * .26f, sun)
        drawRect(ink, topLeft = point(0f, .58f), size = Size(w, .42f * h))
        repeat(6) { line ->
          val half = .23f - .03f * line
          val y = .61f + .055f * line
          drawLine(lerp(amber, mist, line / 6f), point(.5f - half, y), point(.5f + half, y), unit * .018f)
        }
      }
    }
  }
}
