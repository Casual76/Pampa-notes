package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Picture
import android.graphics.RectF
import androidx.core.graphics.ColorUtils
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.core.quaderno.model.TapePattern
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * I colori del nastro: tinte pastello, chiare abbastanza da riconoscere la pagina intorno. Il primo
 * è quello del primo nastro (D61): un giallo pastello, un po' meno saturo del limone di prima
 * (#FBE9A4, saturazione 91%) perché accanto all'inchiostro nero e blu non sembri un evidenziatore.
 */
internal object TapePalette {
  val LEMON = 0xfff8e7a6.toInt()
  private val LAVENDER = 0xffdccff3.toInt()
  private val MINT = 0xffc8ecd8.toInt()
  private val PEACH = 0xffffd6c2.toInt()
  private val SKY = 0xffcae1f6.toInt()
  private val ROSE = 0xfff7cddb.toInt()
  private val SAGE = 0xffd8e4c1.toInt()
  private val SAND = 0xffe9dcc9.toInt()
  private val SLATE = 0xffc9cfdb.toInt()
  private val NIGHT = 0xff4a557a.toInt()

  val colors = intArrayOf(LEMON, LAVENDER, MINT, PEACH, SKY, ROSE, SAGE, SAND, SLATE, NIGHT)

  /** Ready-made washi tapes for the «Schema» tab: a pattern on its own base. */
  val presets = listOf(
    TapePattern.DOTS to PEACH, TapePattern.STRIPES to MINT, TapePattern.CHECKS to SKY,
    TapePattern.CROSSES to SAND, TapePattern.GRID to ROSE, TapePattern.WAVES to LAVENDER,
    TapePattern.ZIGZAG to LEMON, TapePattern.CONFETTI to SLATE,
  )
}

/** A tape's pattern recorded once: the sheet redraws its tapes at every frame of the pen. */
internal class TapePatternCache {
  var picture: Picture? = null
  var color = 0
  val bounds = RectF()
}

/**
 * Coperto il nastro è opaco, col suo motivo e un contorno appena più scuro: è così anche nelle
 * miniature e nelle copie esportate. Scoperto resta una velatura chiara **sotto** il contenuto e
 * un contorno morbido sopra, così testo e grafia si leggono coi loro colori.
 */
internal class TapeLook {
  private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
  private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeJoin = Paint.Join.ROUND
    strokeCap = Paint.Cap.ROUND
  }
  private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
  private val motif = Path()
  private val bounds = RectF()
  private val hsl = FloatArray(3)

  /** The light wash of an uncovered tape, drawn before the ink and text it lies over. */
  fun drawUnder(canvas: Canvas, shape: Path, color: Int, reveal: Float) {
    val r = reveal.coerceIn(0f, 1f)
    if (r <= 0f) return
    fill.shader = null
    fill.color = opaque(color)
    fill.alpha = (WASH_ALPHA * r).roundToInt()
    canvas.drawPath(shape, fill)
  }

  /** [reveal] goes from 0, covered, to 1, uncovered. [unit] is one dp in sheet units, 0 off screen. */
  fun draw(
    canvas: Canvas, stroke: PenStroke, shape: Path, color: Int, reveal: Float = 0f, unit: Float = 0f,
    cache: TapePatternCache? = null,
  ) {
    val r = reveal.coerceIn(0f, 1f)
    val base = opaque(color)
    val cover = 1f - r
    if (cover > 0f) {
      fill.color = base
      fill.alpha = (255 * cover).roundToInt()
      canvas.drawPath(shape, fill)
      val pattern = stroke.tape?.pattern ?: TapePattern.PLAIN
      if (pattern != TapePattern.PLAIN) {
        if (cache == null) drawPattern(canvas, stroke, shape, base, pattern, cover)
        else drawCached(canvas, cache, stroke, shape, base, pattern, cover)
      }
    }
    val closed = (stroke.width * COVERED_EDGE).coerceIn(MIN_EDGE, MAX_EDGE)
    val open = if (unit > 0f) unit * OPEN_EDGE_DP else closed
    if (r > 0f) {
      edge.color = outline(base, uncovered = true)
      edge.alpha = (HALO_ALPHA * r).roundToInt()
      edge.strokeWidth = open * HALO
      canvas.drawPath(shape, edge)
    }
    // A covered strip shows its outline only once it has a body: a hair-thin tape is one colour.
    val presence = ((stroke.width - THIN) / (FULL_BODY - THIN)).coerceIn(0f, 1f)
    val covered = outline(base, uncovered = false)
    val closedEdge = ColorUtils.setAlphaComponent(covered, ((covered ushr 24) * presence).roundToInt())
    edge.color = ColorUtils.blendARGB(closedEdge, outline(base, uncovered = true), r)
    if (edge.alpha == 0) return
    edge.strokeWidth = closed + (open - closed) * r
    canvas.drawPath(shape, edge)
  }

  private fun opaque(color: Int) = color or (0xff shl 24)

  /** A slightly darker line around a light tape, a lighter one around a dark tape. */
  fun outline(base: Int, uncovered: Boolean): Int {
    ColorUtils.colorToHSL(base, hsl)
    val lightBase = hsl[2] > .55f
    if (lightBase) {
      hsl[2] *= if (uncovered) .84f else .87f
      hsl[1] = (hsl[1] * 1.05f).coerceAtMost(1f)
    } else hsl[2] = (hsl[2] + if (uncovered) .2f else .1f).coerceAtMost(1f)
    return ColorUtils.setAlphaComponent(ColorUtils.HSLToColor(hsl), if (uncovered) 225 else 150)
  }

  /** The ink of the pattern: a deeper shade on a light tape, a pale one on a dark tape. */
  fun accent(base: Int, turn: Float = 0f): Int {
    ColorUtils.colorToHSL(base, hsl)
    if (hsl[2] > .55f) {
      hsl[2] = (hsl[2] * .64f).coerceAtLeast(.3f)
      hsl[1] = (hsl[1] * 1.15f + .12f).coerceAtMost(1f)
    } else {
      hsl[2] = (hsl[2] + .45f).coerceAtMost(.93f)
      hsl[1] *= .85f
    }
    hsl[0] = (hsl[0] + turn).mod(360f)
    return ColorUtils.setAlphaComponent(ColorUtils.HSLToColor(hsl), ACCENT_ALPHA)
  }

  private fun drawCached(
    canvas: Canvas, cache: TapePatternCache, stroke: PenStroke, shape: Path, base: Int, pattern: TapePattern, alpha: Float,
  ) {
    val bounds = cache.bounds
    val picture = cache.picture?.takeIf { cache.color == base } ?: Picture().also { recorded ->
      shape.computeBounds(bounds, true)
      val recorder = recorded.beginRecording(ceil(bounds.width()).toInt().coerceAtLeast(1),
        ceil(bounds.height()).toInt().coerceAtLeast(1))
      recorder.translate(-bounds.left, -bounds.top)
      drawPattern(recorder, stroke, shape, base, pattern, 1f)
      recorded.endRecording()
      cache.picture = recorded
      cache.color = base
    }
    val saved = if (alpha < 1f) canvas.saveLayerAlpha(bounds, (255 * alpha).roundToInt()) else canvas.save()
    try {
      canvas.translate(bounds.left, bounds.top)
      canvas.drawPicture(picture)
    } finally {
      canvas.restoreToCount(saved)
    }
  }

  // The pattern runs along the strip: rows follow the direction from the first to the last
  // sample and are centered on the first sample, so a straight strip always shows whole rows.
  /** Returns how many primitives it drew, path segments included: what a vector PDF keeps. */
  private fun drawPattern(canvas: Canvas, stroke: PenStroke, shape: Path, base: Int, pattern: TapePattern, alpha: Float): Int {
    val p = stroke.points
    val last = p.size - 1
    val x0 = p.x(0)
    val y0 = p.y(0)
    val dx = p.x(last) - x0
    val dy = p.y(last) - y0
    val angle = if (hypot(dx, dy) < stroke.width * .25f) 0f else atan2(dy, dx)
    shape.computeBounds(bounds, true)
    // The shape's bounds in the strip's own frame.
    val c = cos(angle)
    val s = sin(angle)
    var left = Float.POSITIVE_INFINITY
    var right = Float.NEGATIVE_INFINITY
    var top = Float.POSITIVE_INFINITY
    var bottom = Float.NEGATIVE_INFINITY
    for ((x, y) in listOf(bounds.left to bounds.top, bounds.right to bounds.top,
      bounds.left to bounds.bottom, bounds.right to bounds.bottom)) {
      val lx = (x - x0) * c + (y - y0) * s
      val ly = -(x - x0) * s + (y - y0) * c
      left = minOf(left, lx)
      right = maxOf(right, lx)
      top = minOf(top, ly)
      bottom = maxOf(bottom, ly)
    }
    var u = (stroke.width / UNITS_ACROSS).coerceIn(MIN_UNIT, MAX_UNIT)
    val cells = (right - left) / u * ((bottom - top) / u)
    if (cells > MAX_CELLS) u *= sqrt(cells / MAX_CELLS)
    var drawn = 0
    val saved = canvas.save()
    try {
      canvas.clipPath(shape)
      canvas.translate(x0, y0)
      canvas.rotate(Math.toDegrees(angle.toDouble()).toFloat())
      val tint = accent(base)
      ink.color = tint
      ink.alpha = ((tint ushr 24) * alpha).roundToInt()
      ink.strokeCap = Paint.Cap.ROUND
      ink.strokeJoin = Paint.Join.ROUND
      val rows = floor(top / u).toInt() - 1..ceil(bottom / u).toInt() + 1
      val columns = floor(left / u).toInt() - 1..ceil(right / u).toInt() + 1
      when (pattern) {
        TapePattern.PLAIN -> Unit
        TapePattern.DOTS -> {
          ink.style = Paint.Style.FILL
          for (j in rows) for (i in columns) {
            canvas.drawCircle((i + if (j % 2 != 0) .5f else 0f) * u, j * u, u * .16f, ink)
            drawn++
          }
        }
        TapePattern.CROSSES -> {
          ink.style = Paint.Style.STROKE
          ink.strokeWidth = u * .08f
          val arm = u * .19f
          for (j in rows) for (i in columns) {
            val x = (i + if (j % 2 != 0) .5f else 0f) * u
            val y = j * u
            canvas.drawLine(x - arm, y, x + arm, y, ink)
            canvas.drawLine(x, y - arm, x, y + arm, ink)
            drawn += 2
          }
        }
        TapePattern.STRIPES -> {
          ink.style = Paint.Style.STROKE
          ink.strokeWidth = u * .24f
          ink.strokeCap = Paint.Cap.BUTT
          val height = bottom - top
          val step = u * .9f
          var x = floor((left - height) / step) * step
          while (x <= right + step) {
            canvas.drawLine(x, bottom + u, x + height + 2 * u, top - u, ink)
            drawn++
            x += step
          }
        }
        TapePattern.CHECKS -> {
          ink.style = Paint.Style.FILL
          ink.alpha = (ink.alpha * .42f).roundToInt()
          for (j in rows) canvas.drawRect(left - u, (j - .25f) * u, right + u, (j + .25f) * u, ink)
          for (i in columns) canvas.drawRect((i - .25f) * u, top - u, (i + .25f) * u, bottom + u, ink)
          drawn += rows.count() + columns.count()
        }
        TapePattern.WAVES -> {
          ink.style = Paint.Style.STROKE
          ink.strokeWidth = u * .09f
          val half = u * .75f
          val lift = u * .2f
          for (j in rows) {
            motif.rewind()
            val y = j * u
            var x = floor(left / (2 * half)) * 2 * half - 2 * half
            motif.moveTo(x, y)
            var up = true
            while (x <= right + 2 * half) {
              motif.quadTo(x + half / 2, y + if (up) -2 * lift else 2 * lift, x + half, y)
              drawn++
              x += half
              up = !up
            }
            canvas.drawPath(motif, ink)
          }
        }
        TapePattern.GRID -> {
          ink.style = Paint.Style.STROKE
          ink.strokeWidth = u * .055f
          val step = u * .8f
          var y = floor(top / step) * step
          while (y <= bottom + step) {
            canvas.drawLine(left - u, y + step / 2, right + u, y + step / 2, ink)
            drawn++
            y += step
          }
          var x = floor(left / step) * step
          while (x <= right + step) {
            canvas.drawLine(x, top - u, x, bottom + u, ink)
            drawn++
            x += step
          }
        }
        TapePattern.ZIGZAG -> {
          ink.style = Paint.Style.STROKE
          ink.strokeWidth = u * .09f
          val half = u * .4f
          val lift = u * .17f
          for (j in rows) {
            motif.rewind()
            val y = j * u
            var x = floor(left / (2 * half)) * 2 * half - 2 * half
            motif.moveTo(x, y + lift)
            var up = true
            while (x <= right + 2 * half) {
              x += half
              motif.lineTo(x, y + if (up) -lift else lift)
              drawn++
              up = !up
            }
            canvas.drawPath(motif, ink)
          }
        }
        TapePattern.CONFETTI -> {
          ink.style = Paint.Style.STROKE
          ink.strokeWidth = u * .1f
          val second = accent(base, CONFETTI_TURN)
          val seed = stroke.id.hashCode()
          for (j in rows) for (i in columns) {
            val h = mix(seed, i, j)
            val x = (i + (h and 0xff) / 255f * .6f - .3f) * u
            val y = (j + ((h ushr 8) and 0xff) / 255f * .6f - .3f) * u
            val turn = ((h ushr 16) and 0xff) / 255f * Math.PI.toFloat()
            val length = u * .17f
            ink.color = if ((h ushr 24) and 1 == 0) tint else second
            ink.alpha = (ACCENT_ALPHA * alpha).roundToInt()
            canvas.drawLine(x - cos(turn) * length, y - sin(turn) * length,
              x + cos(turn) * length, y + sin(turn) * length, ink)
            drawn++
          }
        }
      }
    } finally {
      canvas.restoreToCount(saved)
    }
    return drawn
  }

  private val counter = Canvas()

  /** The primitives of the pattern, counted without drawing them, with the very code that draws it. */
  fun patternOperations(stroke: PenStroke, shape: Path): Int {
    val pattern = stroke.tape?.pattern ?: TapePattern.PLAIN
    if (pattern == TapePattern.PLAIN) return 0
    return drawPattern(counter, stroke, shape, opaque(stroke.color), pattern, 1f)
  }

  private fun mix(seed: Int, i: Int, j: Int): Int {
    var h = seed xor (i * 0x27d4eb2d) xor (j * 0x165667b1)
    h = (h xor (h ushr 15)) * 0x2c1b3c6d
    h = (h xor (h ushr 12)) * 0x297a2d39
    return h xor (h ushr 15)
  }

  internal companion object {
    /** The wash of an uncovered tape: about one sixth of the tape's colour. */
    const val WASH_ALPHA = 46f
    const val HALO_ALPHA = 60f
    const val HALO = 2.6f
    const val OPEN_EDGE_DP = 1.6f
    const val COVERED_EDGE = .03f
    const val MIN_EDGE = .7f
    const val MAX_EDGE = 2.4f
    private const val THIN = 6f
    private const val FULL_BODY = 16f
    private const val UNITS_ACROSS = 3.2f
    private const val MIN_UNIT = 2.5f
    private const val MAX_UNIT = 48f
    private const val MAX_CELLS = 6000f
    private const val CONFETTI_TURN = 150f
    private const val ACCENT_ALPHA = 195
  }
}
