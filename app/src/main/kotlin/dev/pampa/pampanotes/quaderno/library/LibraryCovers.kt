package dev.pampa.pampanotes.quaderno.library

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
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
      val borderShape = shape.fluidClipShape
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
          Modifier.size(FluidMetrics.TabBarHeight).background(MaterialTheme.colorScheme.surface, borderShape)
            .border(
              width = if (shown.cover == null) 1.5.dp else 0.75.dp,
              color = if (shown.cover == null) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = .45f),
              shape = borderShape,
            )
            .fluidClip(shape)
            .clearAndSetSemantics {},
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
              Box(
                Modifier.fillMaxWidth().aspectRatio(1f)
                  .border(
                    width = if (chosen) 2.dp else 0.75.dp,
                    color = if (chosen) MaterialTheme.colorScheme.primary
                      else MaterialTheme.colorScheme.outlineVariant.copy(alpha = .45f),
                    shape = borderShape,
                  )
                  .fluidClip(shape),
              ) {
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
                Cover.BOTANICAL -> R.string.qlibrary_botanical
                Cover.GEOMETRIC -> R.string.qlibrary_geometric
                Cover.PAPER_CRAFT -> R.string.qlibrary_paper_craft
                Cover.AURORA -> R.string.qlibrary_aurora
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
    Cover.HILLS, Cover.BOTANICAL -> FluidTone.Success
    Cover.NIGHT, Cover.AURORA -> FluidTone.Primary
    Cover.SUNRISE, Cover.PAPER_CRAFT -> FluidTone.Warning
    Cover.GEOMETRIC -> FluidTone.Danger
  }
  val palette = folderVividColors(tone)
  val rose = folderVividColors(FluidTone.Danger).start
  val amber = folderVividColors(FluidTone.Warning).start
  val emerald = folderVividColors(FluidTone.Success).start
  val azure = folderVividColors(FluidTone.Info).start
  val scheme = MaterialTheme.colorScheme
  val light = if (GlassDefaults.isDarkSurface()) scheme.onSurface else scheme.surface
  val ink = lerp(palette.end, scheme.scrim, .42f)
  val mist = lerp(palette.start, light, .76f)
  val scratch = remember { Path() }
  Canvas(Modifier.fillMaxSize()) {
    val w = size.width
    val h = size.height
    val unit = size.minDimension
    fun point(x: Float, y: Float) = Offset(w * x, h * y)
    fun ridge(color: Color, start: Float, a: Float, b: Float, end: Float) {
      scratch.rewind()
      scratch.moveTo(0f, start * h)
      scratch.cubicTo(w * .36f, a * h, w * .67f, b * h, w, end * h)
      scratch.lineTo(w, h)
      scratch.lineTo(0f, h)
      scratch.close()
      drawPath(scratch, color)
    }
    when (cover) {
      Cover.COAST -> {
        drawRect(Brush.verticalGradient(listOf(mist, light)))
        drawCircle(amber.copy(alpha = .24f), unit * .16f, point(.74f, .22f))
        drawCircle(amber, unit * .09f, point(.74f, .22f))
        ridge(palette.start, .49f, .44f, .67f, .46f)
        ridge(ink, .66f, .82f, .4f, .65f)
        ridge(mist, .82f, .5f, .91f, .74f)
        ridge(palette.end, .84f, .55f, .95f, .76f)
        scratch.rewind()
        scratch.moveTo(w * .29f, h * .49f)
        scratch.lineTo(w * .43f, h * .21f)
        scratch.lineTo(w * .43f, h * .49f)
        scratch.close()
        drawPath(scratch, ink)
        // Subtle jib sail + horizon glint
        scratch.rewind()
        scratch.moveTo(w * .45f, h * .49f)
        scratch.lineTo(w * .45f, h * .27f)
        scratch.lineTo(w * .53f, h * .49f)
        scratch.close()
        drawPath(scratch, lerp(ink, light, .28f))
        drawLine(light.copy(alpha = .45f), point(.62f, .73f), point(.82f, .73f), unit * .01f, StrokeCap.Round)
      }
      Cover.HILLS -> {
        drawRect(Brush.verticalGradient(listOf(mist, lerp(mist, light, .55f))))
        drawCircle(light.copy(alpha = .45f), unit * .24f, point(.36f, .36f))
        drawCircle(light, unit * .17f, point(.36f, .36f))
        ridge(lerp(palette.start, light, .36f), .37f, .14f, .76f, .52f)
        ridge(palette.start, .68f, .62f, .21f, .38f)
        ridge(ink, .52f, .5f, .82f, .78f)
        repeat(5) { line ->
          val y = .59f + line * .055f
          scratch.rewind()
          scratch.moveTo(0f, y * h)
          scratch.cubicTo(w * .36f, (y - .02f) * h, w * .67f, (y + .3f) * h, w, (y + .26f) * h)
          drawPath(scratch, palette.start, style = Stroke(unit * .005f))
        }
      }
      Cover.NIGHT -> {
        drawRect(Brush.verticalGradient(listOf(ink, palette.start)))
        drawCircle(light.copy(alpha = .14f), unit * .21f, point(.68f, .28f))
        drawCircle(light, unit * .13f, point(.68f, .28f))
        drawCircle(lerp(ink, palette.start, .23f), unit * .12f, point(.73f, .23f))
        val stars = listOf(point(.12f, .31f), point(.28f, .2f), point(.42f, .35f), point(.35f, .46f))
        stars.zipWithNext { a, b -> drawLine(mist.copy(alpha = .75f), a, b, unit * .003f) }
        stars.forEach { star -> drawCircle(light, unit * .014f, star) }
        listOf(point(.18f, .14f), point(.52f, .16f), point(.85f, .41f), point(.22f, .48f)).forEach {
          drawCircle(light.copy(alpha = .6f), unit * .008f, it)
        }
        ridge(palette.end, .74f, .5f, .87f, .51f)
        ridge(ink, .66f, .56f, .88f, .82f)
      }
      Cover.SUNRISE -> {
        drawRect(Brush.verticalGradient(listOf(mist, light)))
        val sun = point(.5f, .58f)
        repeat(4) { step ->
          drawCircle(amber.copy(alpha = .65f - step * .12f), (.31f + step * .055f) * unit, sun, style = Stroke(unit * .005f))
        }
        drawCircle(Brush.verticalGradient(listOf(amber, rose)), unit * .26f, sun)
        drawRect(ink, topLeft = point(0f, .58f), size = Size(w, .42f * h))
        repeat(6) { line ->
          val half = .23f - .03f * line
          val y = .61f + .055f * line
          drawLine(lerp(amber, mist, line / 6f), point(.5f - half, y), point(.5f + half, y), unit * .018f, StrokeCap.Round)
        }
      }
      Cover.BOTANICAL -> {
        val cream = lerp(amber, light, .82f)
        val sage = lerp(palette.start, light, .52f)
        val terracotta = lerp(rose, amber, .46f)
        drawRect(Brush.verticalGradient(listOf(cream, lerp(sage, light, .65f))))
        // Warm terracotta arch framing the botanical silhouette
        scratch.rewind()
        scratch.moveTo(w * .2f, h)
        scratch.lineTo(w * .2f, h * .44f)
        scratch.cubicTo(w * .2f, h * .16f, w * .8f, h * .16f, w * .8f, h * .44f)
        scratch.lineTo(w * .8f, h)
        scratch.close()
        drawPath(scratch, terracotta.copy(alpha = .36f))
        // Graceful curved eucalyptus stem
        scratch.rewind()
        scratch.moveTo(w * .36f, h * .95f)
        scratch.cubicTo(w * .39f, h * .68f, w * .52f, h * .46f, w * .63f, h * .2f)
        drawPath(scratch, ink, style = Stroke(unit * .014f, cap = StrokeCap.Round))
        // Paired botanical leaves along the stem
        val leaves = listOf(
          Triple(.41f, .76f, -1f), Triple(.44f, .67f, 1f),
          Triple(.47f, .57f, -1f), Triple(.51f, .48f, 1f),
          Triple(.55f, .38f, -1f), Triple(.59f, .29f, 1f),
        )
        for ((lx, ly, dir) in leaves) {
          scratch.rewind()
          scratch.moveTo(w * lx, h * ly)
          scratch.cubicTo(
            w * (lx + dir * .16f), h * (ly - .06f),
            w * (lx + dir * .18f), h * (ly - .16f),
            w * (lx + dir * .08f), h * (ly - .15f),
          )
          scratch.cubicTo(
            w * (lx + dir * .01f), h * (ly - .13f),
            w * (lx - dir * .01f), h * (ly - .04f),
            w * lx, h * ly,
          )
          scratch.close()
          drawPath(scratch, if (dir > 0f) palette.start else ink)
        }
        // Soft foreground leaf accents
        drawCircle(amber, unit * .026f, point(.34f, .44f))
        drawCircle(rose, unit * .02f, point(.68f, .52f))
        drawCircle(light, unit * .018f, point(.31f, .35f))
      }
      Cover.GEOMETRIC -> {
        val sand = lerp(amber, light, .78f)
        val slate = lerp(azure, ink, .48f)
        val coral = lerp(rose, amber, .35f)
        drawRect(sand)
        // Architectural split block + fine drafting grid
        drawRect(lerp(sand, ink, .08f), topLeft = point(.5f, 0f), size = Size(w * .5f, h))
        for (i in 1..4) {
          val f = i * .2f
          drawLine(ink.copy(alpha = .08f), point(f, 0f), point(f, 1f), unit * .004f)
          drawLine(ink.copy(alpha = .08f), point(0f, f), point(1f, f), unit * .004f)
        }
        // Bauhaus interlocking quarter-circle & semicircle forms
        drawCircle(slate, unit * .34f, point(.18f, .78f))
        drawCircle(coral, unit * .28f, point(.82f, .24f))
        drawCircle(amber, unit * .17f, point(.5f, .5f))
        drawCircle(ink, unit * .26f, point(.5f, .5f), style = Stroke(unit * .012f))
        drawLine(ink, point(.14f, .26f), point(.86f, .74f), unit * .012f, StrokeCap.Round)
        drawCircle(light, unit * .045f, point(.5f, .5f))
      }
      Cover.PAPER_CRAFT -> {
        val mat = lerp(palette.start, light, .58f)
        val cardBack = lerp(amber, light, .85f)
        val cardFront = light
        val ribbon = rose
        drawRect(Brush.verticalGradient(listOf(mat, lerp(palette.start, light, .36f))))
        // Angled back stationery card
        withTransform({ rotate(-7f, pivot = point(.5f, .54f)) }) {
          drawRoundRect(
            color = ink.copy(alpha = .12f),
            topLeft = point(.17f, .19f),
            size = Size(w * .66f, h * .72f),
            cornerRadius = CornerRadius(unit * .05f, unit * .05f),
          )
          drawRoundRect(
            color = cardBack,
            topLeft = point(.16f, .17f),
            size = Size(w * .66f, h * .72f),
            cornerRadius = CornerRadius(unit * .05f, unit * .05f),
          )
        }
        // Crisp foreground ruled stationery card
        drawRoundRect(
          color = ink.copy(alpha = .14f),
          topLeft = point(.2f, .22f),
          size = Size(w * .62f, h * .68f),
          cornerRadius = CornerRadius(unit * .05f, unit * .05f),
        )
        drawRoundRect(
          color = cardFront,
          topLeft = point(.19f, .2f),
          size = Size(w * .62f, h * .68f),
          cornerRadius = CornerRadius(unit * .05f, unit * .05f),
        )
        for (line in 0 until 6) {
          val ly = .36f + line * .08f
          drawLine(azure.copy(alpha = .28f), point(.26f, ly), point(.74f, ly), unit * .006f)
        }
        drawLine(rose.copy(alpha = .35f), point(.31f, .25f), point(.31f, .83f), unit * .007f)
        // Silk ribbon bookmark with V-notch tail
        scratch.rewind()
        scratch.moveTo(w * .64f, h * .14f)
        scratch.lineTo(w * .74f, h * .14f)
        scratch.lineTo(w * .74f, h * .48f)
        scratch.lineTo(w * .69f, h * .42f)
        scratch.lineTo(w * .64f, h * .48f)
        scratch.close()
        drawPath(scratch, ribbon)
      }
      Cover.AURORA -> {
        val midnight = lerp(ink, scheme.scrim, .58f)
        val deepSky = lerp(palette.end, ink, .45f)
        drawRect(Brush.verticalGradient(listOf(midnight, deepSky, lerp(azure, midnight, .55f))))
        // Sweeping northern light ribbons
        scratch.rewind()
        scratch.moveTo(0f, h * .48f)
        scratch.cubicTo(w * .24f, h * .18f, w * .56f, h * .56f, w, h * .24f)
        scratch.lineTo(w, h * .46f)
        scratch.cubicTo(w * .56f, h * .72f, w * .24f, h * .38f, 0f, h * .64f)
        scratch.close()
        drawPath(scratch, Brush.horizontalGradient(listOf(
          emerald.copy(alpha = .58f), azure.copy(alpha = .64f), palette.start.copy(alpha = .54f),
        )))
        scratch.rewind()
        scratch.moveTo(0f, h * .34f)
        scratch.cubicTo(w * .32f, h * .52f, w * .64f, h * .12f, w, h * .32f)
        scratch.lineTo(w, h * .44f)
        scratch.cubicTo(w * .62f, h * .28f, w * .34f, h * .64f, 0f, h * .48f)
        scratch.close()
        drawPath(scratch, Brush.horizontalGradient(listOf(
          azure.copy(alpha = .42f), emerald.copy(alpha = .56f), rose.copy(alpha = .32f),
        )))
        // Crisp alpine starfield
        listOf(
          point(.15f, .16f), point(.34f, .12f), point(.58f, .18f),
          point(.82f, .14f), point(.26f, .28f), point(.72f, .26f),
        ).forEachIndexed { idx, star ->
          drawCircle(light.copy(alpha = if (idx % 2 == 0) .92f else .6f), unit * if (idx % 2 == 0) .012f else .008f, star)
        }
        // Layered dark alpine peaks
        scratch.rewind()
        scratch.moveTo(0f, h * .8f)
        scratch.lineTo(w * .24f, h * .58f)
        scratch.lineTo(w * .48f, h * .76f)
        scratch.lineTo(w * .74f, h * .54f)
        scratch.lineTo(w, h * .74f)
        scratch.lineTo(w, h)
        scratch.lineTo(0f, h)
        scratch.close()
        drawPath(scratch, lerp(deepSky, midnight, .48f))
        scratch.rewind()
        scratch.moveTo(0f, h * .88f)
        scratch.lineTo(w * .32f, h * .68f)
        scratch.lineTo(w * .62f, h * .84f)
        scratch.lineTo(w * .88f, h * .66f)
        scratch.lineTo(w, h * .82f)
        scratch.lineTo(w, h)
        scratch.lineTo(0f, h)
        scratch.close()
        drawPath(scratch, midnight)
      }
    }
  }
}
