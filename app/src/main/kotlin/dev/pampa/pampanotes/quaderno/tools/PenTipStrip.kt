package dev.pampa.pampanotes.quaderno.tools

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush as Fill
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.quaderno.ink.InkPaths

@Composable
internal fun PenTipStrip(
  tools: NotebookTools,
  onTools: (NotebookTools) -> Unit,
  dark: Boolean,
  modifier: Modifier = Modifier,
) {
  val pen = tools.pen
  val ink = pen.displayColor(dark)
  val scheme = MaterialTheme.colorScheme
  val art = remember(scheme) { TipArt(scheme) }
  val width = stringResource(R.string.qtools_size_value, stringResource(R.string.qtools_width), sizeText(pen.width))
  val details = stringResource(R.string.qtools_size_value, fluidColorName(ink, fluidLanguage()), width)
  val trayShape = ContinuousCornerShape(FluidRadius.Card)
  val trayBorderShape = trayShape.fluidClipShape
  Column(
    modifier.fillMaxWidth()
      .background(scheme.surfaceContainerLowest, trayBorderShape)
      .border(0.75.dp, scheme.outlineVariant.copy(alpha = .45f), trayBorderShape)
      .fluidClip(trayShape),
  ) {
    InkFlourish(pen, ink)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
      val minimum = FluidMetrics.TouchTarget * penStyles.size
      val row = when {
        !constraints.hasBoundedWidth -> Modifier.width(minimum)
        maxWidth < minimum -> Modifier.horizontalScroll(rememberScrollState()).width(minimum)
        else -> Modifier.fillMaxWidth()
      }
      Row(row.selectableGroup()) {
        for ((brush, name) in penStyles) {
          val chosen = pen.brush == brush
          val label = stringResource(name)
          Box(Modifier.weight(1f).height(76.dp).semantics {
            contentDescription = label
            selected = chosen
            if (chosen) stateDescription = details
          }.fluidPressable(
            onClick = { if (!chosen) onTools(tools.copy(pen = pen.copy(brush = brush))) },
            role = Role.RadioButton, focusShape = ContinuousCornerShape(FluidRadius.Control),
            feedback = FluidPressFeedback.Expand, grip = FluidPressGrip.YieldsToScroll,
          )) {
            Tip(brush, chosen, if (chosen) ink else art.enamel, art, Modifier.matchParentSize())
          }
        }
      }
    }
  }
}

/** A single gesture. The hand bears down on the return strokes and lifts off at the tail. */
private val flourish by lazy {
  val points = InkPoints.Builder(160)
  var x = -108f
  var y = 6f
  var pressure = .08f
  points.add(x, y, 0, pressure)
  fun arc(ax: Float, ay: Float, bx: Float, by: Float, endX: Float, endY: Float, endPressure: Float) {
    for (i in 1..16) {
      val t = i / 16f
      val u = 1f - t
      fun cubic(start: Float, a: Float, b: Float, end: Float) =
        u * u * u * start + 3f * u * t * (u * a + t * b) + t * t * t * end
      points.add(cubic(x, ax, bx, endX), cubic(y, ay, by, endY), points.size * 5,
        cubic(pressure, pressure, endPressure, endPressure), tilt = .24f)
    }
    x = endX
    y = endY
    pressure = endPressure
  }
  arc(-83f, 7f, -50f, -5f, -52f, -14f, .22f)
  arc(-54f, -24f, -79f, 9f, -61f, 14f, .89f)
  arc(-45f, 19f, -26f, -14f, -15f, -12f, .18f)
  arc(-7f, -10f, -26f, 11f, -15f, 12f, .83f)
  arc(-5f, 14f, 14f, -10f, 22f, -9f, .13f)
  arc(29f, -8f, 15f, 8f, 23f, 9f, .74f)
  arc(32f, 12f, 42f, -5f, 54f, -4f, .21f)
  arc(65f, -3f, 50f, 12f, 70f, 6f, .58f)
  arc(84f, 2f, 94f, -3f, 108f, -3f, .03f)
  points.build()
}

@Composable
private fun InkFlourish(pen: PenPreset, ink: Color) {
  val paths = remember { InkPaths() }
  // Geometry survives color changes, focus, presses and the motion of the pens below it.
  val outline = remember(pen.brush, pen.width) {
    val stroke = PenStroke(id = "preview", brush = pen.brush, width = pen.width, points = flourish)
    android.graphics.Path().also { paths.build(stroke, listOf(0 until flourish.size), it) }.asComposePath()
  }
  val color = if (pen.brush == Brush.PENCIL) ink.copy(alpha = ink.alpha * .76f) else ink
  val scheme = MaterialTheme.colorScheme
  val paper = scheme.surfaceContainerLowest
  // Change the paper for pale ink on a light page (and vice versa), never the ink.
  val a = ink.luminance() + .05f
  val b = paper.luminance() + .05f
  val background = if (maxOf(a, b) < 3f * minOf(a, b)) scheme.inverseSurface else paper
  // Keep the sample on its own layer during the press animation. Imported widths may exceed the slider.
  Canvas(Modifier.fillMaxWidth().height(52.dp).graphicsLayer { clip = true }.background(background)) {
    val unit = minOf(density, size.width / 244f, size.height / maxOf(52f, 32f + 2f * pen.width))
    withTransform({
      translate(center.x, center.y)
      scale(if (this@Canvas.layoutDirection == LayoutDirection.Rtl) -unit else unit, unit, Offset.Zero)
    }) { drawPath(outline, color) }
  }
}

/** Move only the drawing. Focus, touch and accessibility all keep the full cell. */
@Composable
private fun Tip(brush: Brush, chosen: Boolean, color: Color, art: TipArt, modifier: Modifier) {
  val rest = if (chosen) 0.dp else 12.dp
  val shift = if (LocalFluidMotionPolicy.current.allowElasticity) {
    animateDpAsState(rest, FluidMotion.dp(stiffness = FluidMotion.ResponseSnappy), label = "pen lift")
  } else null
  Canvas(modifier.graphicsLayer { translationY = (shift?.value ?: rest).toPx() }) {
    withTransform({
      translate(center.x, 0f)
      scale(this@Canvas.density, this@Canvas.density, Offset.Zero)
    }) {
      with(art) { drawTip(brush, chosen, color) }
    }
  }
}

/** Left-lit tools, in dp about the shaft's axis. The tray cuts off each handle at the bottom. */
private class TipArt(scheme: ColorScheme) {
  private val lightPaper = scheme.surface.luminance() > .5f
  private val light = if (lightPaper) scheme.surfaceContainerLowest else scheme.onSurface
  private val dark = if (lightPaper) scheme.onSurface else scheme.surfaceContainerLowest
  private val edge = scheme.onSurface.copy(alpha = .62f)
  private val graphite = lerp(dark, light, .15f)
  private val amber = FluidIdentityColors.colorAt(1)
  private val gold = FluidIdentityColors.colorAt(2)
  val enamel = lerp(scheme.surfaceContainerHighest, scheme.primary, .24f)
  private val rim = Stroke(1.15f, cap = StrokeCap.Round, join = StrokeJoin.Round)
  private val hairline = Stroke(.85f, cap = StrokeCap.Round, join = StrokeJoin.Round)
  private val metal = Fill.horizontalGradient(
    listOf(lerp(dark, light, .5f), light, lerp(dark, light, .77f), lerp(dark, light, .4f), light), -10f, 10f,
  )
  private val brass = Fill.horizontalGradient(
    listOf(gold.light, lerp(gold.dark, light, .7f), gold.dark, gold.light, gold.dark), -11f, 11f,
  )
  private val varnish = Fill.horizontalGradient(
    0f to dark.copy(alpha = .18f), .22f to light.copy(alpha = .36f), .38f to light.copy(alpha = 0f),
    .62f to dark.copy(alpha = 0f), .87f to dark.copy(alpha = .2f), 1f to light.copy(alpha = .14f),
    startX = -12f, endX = 12f,
  )

  fun DrawScope.drawTip(brush: Brush, chosen: Boolean, color: Color) {
    when (brush) {
      Brush.FOUNTAIN -> fountain(color)
      Brush.MONOLINE -> fineliner(color)
      Brush.PENCIL -> pencil(color)
      Brush.BRUSH -> paintbrush(color, chosen)
      Brush.HIGHLIGHTER, Brush.TAPE -> Unit
    }
  }

  private fun DrawScope.handle(path: Path, color: Color) {
    drawPath(path, color)
    drawPath(path, varnish)
    drawPath(path, edge, style = rim)
  }

  private fun DrawScope.band(half: Float, y: Float, height: Float, fill: Fill) {
    val corner = Offset(-half, y)
    val size = Size(2f * half, height)
    drawRect(fill, corner, size)
    drawRect(dark.copy(alpha = .55f), corner, size, style = hairline)
  }

  private val nib = Path().apply {
    moveTo(0f, 4f)
    lineTo(-11f, 24f)
    quadraticTo(-7.5f, 30f, -7.5f, 38f)
    lineTo(7.5f, 38f)
    quadraticTo(7.5f, 30f, 11f, 24f)
    close()
  }
  private val engraving = Path().apply {
    moveTo(-7f, 23f)
    quadraticTo(-4f, 29f, 0f, 31f)
    quadraticTo(4f, 29f, 7f, 23f)
  }
  private val grip = Path().apply {
    moveTo(-11f, 38f)
    cubicTo(-9f, 49f, -14f, 55f, -14f, 74f)
    lineTo(-14f, 82f)
    lineTo(14f, 82f)
    cubicTo(14f, 56f, 9f, 49f, 11f, 38f)
    close()
  }

  private fun DrawScope.fountain(color: Color) {
    drawPath(nib, brass)
    drawPath(nib, edge, style = rim)
    drawPath(engraving, gold.light, style = rim)
    drawLine(light.copy(alpha = .42f), Offset(-1.2f, 8f), Offset(-1.2f, 20f), .9f, StrokeCap.Round)
    drawLine(graphite, Offset(0f, 4f), Offset(0f, 22f), 1.4f, StrokeCap.Round)
    drawCircle(graphite, 2.4f, Offset(0f, 22f))
    handle(grip, color)
    band(12f, 36f, 4f, brass)
    band(11f, 43f, 1.5f, brass)
  }

  private val cone = Path().apply {
    moveTo(-3f, 16f)
    lineTo(3f, 16f)
    lineTo(10f, 33f)
    lineTo(-10f, 33f)
    close()
  }
  private val barrel = Path().apply {
    moveTo(-12f, 82f)
    lineTo(-12f, 37f)
    quadraticTo(-12f, 32f, -8f, 32f)
    lineTo(8f, 32f)
    quadraticTo(12f, 32f, 12f, 37f)
    lineTo(12f, 82f)
    close()
  }

  private fun DrawScope.fineliner(color: Color) {
    if (!lightPaper) drawLine(edge, Offset(0f, 5f), Offset(0f, 13f), 5f, StrokeCap.Round)
    drawLine(graphite, Offset(0f, 5f), Offset(0f, 13f), 3.5f, StrokeCap.Round)
    band(3f, 11f, 6f, metal)
    drawPath(cone, metal)
    drawPath(cone, edge, style = rim)
    handle(barrel, color)
    band(12f, 38f, 6f, metal)
    drawLine(graphite, Offset(-12f, 47f), Offset(12f, 47f), 1.4f)
  }

  private val wood = Path().apply {
    moveTo(0f, 4f)
    lineTo(-12f, 34f)
    lineTo(-12f, 42f)
    lineTo(12f, 42f)
    lineTo(12f, 34f)
    close()
  }
  private val cedar = Fill.horizontalGradient(
    listOf(amber.dark, lerp(amber.dark, light, .65f), amber.dark, lerp(amber.light, amber.dark, .6f)), -12f, 12f,
  )
  private val lead = Path().apply {
    moveTo(0f, 4f)
    lineTo(-3.7f, 13.25f)
    quadraticTo(0f, 15f, 3.7f, 13.25f)
    close()
  }
  private val facets = Path().apply {
    moveTo(-12f, 82f)
    lineTo(-12f, 34f)
    quadraticTo(-8f, 28f, -5f, 34f)
    quadraticTo(0f, 25f, 5f, 34f)
    quadraticTo(8f, 28f, 12f, 34f)
    lineTo(12f, 82f)
    close()
  }

  private fun DrawScope.pencil(color: Color) {
    drawPath(wood, cedar)
    drawPath(lead, graphite)
    drawPath(wood, edge, style = rim)
    drawLine(amber.light.copy(alpha = .46f), Offset(2.5f, 18f), Offset(4.5f, 29f), .85f)
    drawPath(facets, color)
    drawRect(light.copy(alpha = .26f), Offset(-12f, 34f), Size(7f, 48f))
    drawRect(dark.copy(alpha = .22f), Offset(5f, 34f), Size(7f, 48f))
    drawPath(facets, edge, style = rim)
  }

  private val bristles = Path().apply {
    moveTo(7f, 4f)
    cubicTo(4f, 13f, -19f, 16f, -8f, 36f)
    lineTo(8f, 36f)
    cubicTo(17f, 20f, 5f, 15f, 7f, 4f)
    close()
  }
  private val glint = Path().apply {
    moveTo(-6f, 30f)
    quadraticTo(-8f, 23f, -.5f, 16f)
    moveTo(4f, 33f)
    quadraticTo(8f, 26f, 5f, 20f)
  }
  private val ferrule = Path().apply {
    moveTo(-9f, 35f)
    lineTo(9f, 35f)
    lineTo(10f, 52f)
    lineTo(-10f, 52f)
    close()
  }
  private val stem = Path().apply {
    moveTo(-10f, 51f)
    quadraticTo(-12f, 69f, -11f, 82f)
    lineTo(11f, 82f)
    quadraticTo(12f, 69f, 10f, 51f)
    close()
  }

  private fun DrawScope.paintbrush(color: Color, chosen: Boolean) {
    // D46 · Le setole del pennello trattengono un velo lucido del colore scelto, distinguendone il carattere vivo.
    drawPath(bristles, lerp(graphite, color, if (chosen) .46f else .14f))
    drawPath(bristles, edge, style = rim)
    drawPath(glint, lerp(amber.dark, light, .22f).copy(alpha = .72f), style = rim)
    handle(stem, color)
    drawPath(ferrule, metal)
    drawPath(ferrule, edge, style = rim)
    band(9.5f, 34f, 2.5f, metal)
    band(10f, 44f, 2f, metal)
    band(10.5f, 49f, 3f, metal)
  }
}
