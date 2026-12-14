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

  /** D61 · Famiglie ordinate per la scheda «Schema» del pannello Nastro. */
  enum class Group { CLASSICS, NATURE, TEXTILES, STATIONERY }

  /** Ready-made washi tapes for the «Schema» tab: the 8 classic geometric patterns first, followed by D61 motifs. */
  val presets = listOf(
    TapePattern.DOTS to PEACH, TapePattern.STRIPES to MINT, TapePattern.CHECKS to SKY,
    TapePattern.CROSSES to SAND, TapePattern.GRID to ROSE, TapePattern.WAVES to LAVENDER,
    TapePattern.ZIGZAG to LEMON, TapePattern.CONFETTI to SLATE,
    // D61 · Natura e simboli
    TapePattern.FLOWERS to ROSE, TapePattern.LEAVES to SAGE,
    TapePattern.HEARTS to PEACH, TapePattern.STARS_MOONS to NIGHT,
    // D61 · Tessuti
    TapePattern.TARTAN to SAGE, TapePattern.GINGHAM to SKY,
    TapePattern.HOUNDSTOOTH to SLATE, TapePattern.LINEN to SAND,
    // D61 · Cancelleria
    TapePattern.RULED_PAPER to LEMON, TapePattern.MILLIMETER to MINT,
    TapePattern.STAMPS to LAVENDER,
  )

  val groups: List<Pair<Group, List<Pair<TapePattern, Int>>>> = listOf(
    Group.CLASSICS to presets.subList(0, 8),
    Group.NATURE to presets.subList(8, 12),
    Group.TEXTILES to presets.subList(12, 16),
    Group.STATIONERY to presets.subList(16, 19),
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
        TapePattern.FLOWERS -> {
          ink.style = Paint.Style.FILL
          val step = u * 1.25f
          val second = accent(base, 48f)
          val fRows = floor(top / step).toInt() - 1..ceil(bottom / step).toInt() + 1
          val fCols = floor(left / step).toInt() - 1..ceil(right / step).toInt() + 1
          val orbit = step * .185f
          val petal = step * .135f
          val core = step * .105f
          val baseAlpha = (ACCENT_ALPHA * alpha).roundToInt()
          for (j in fRows) for (i in fCols) {
            val cx = (i + if ((j and 1) != 0) .5f else 0f) * step
            val cy = j * step
            ink.color = tint
            ink.alpha = baseAlpha
            for (k in 0 until 5) {
              canvas.drawCircle(cx + PETAL_COS[k] * orbit, cy + PETAL_SIN[k] * orbit, petal, ink)
            }
            ink.color = second
            ink.alpha = baseAlpha
            canvas.drawCircle(cx, cy, core, ink)
            drawn += 6
          }
        }
        TapePattern.LEAVES -> {
          val step = u * 1.3f
          val second = accent(base, -24f)
          val lRows = floor(top / step).toInt() - 1..ceil(bottom / step).toInt() + 1
          val lCols = floor(left / step).toInt() - 1..ceil(right / step).toInt() + 1
          val baseAlpha = (ACCENT_ALPHA * alpha).roundToInt()
          for (j in lRows) {
            motif.rewind()
            var rowSegments = 0
            val cy = j * step
            for (i in lCols) {
              val cx = (i + if ((j and 1) != 0) .5f else 0f) * step
              val dir = if (((i + j) and 1) == 0) 1f else -1f
              // Upper-left botanical leaf blade
              val ax = cx - .04f * step * dir
              val ay = cy + .04f * step
              val tip1x = cx - .28f * step * dir
              val tip1y = cy - .26f * step
              motif.moveTo(ax, ay)
              motif.quadTo(cx - .30f * step * dir, cy - .02f * step, tip1x, tip1y)
              motif.quadTo(cx - .02f * step * dir, cy - .24f * step, ax, ay)
              motif.close()
              // Lower-right botanical leaf blade
              val bx = cx + .04f * step * dir
              val by = cy - .04f * step
              val tip2x = cx + .30f * step * dir
              val tip2y = cy + .22f * step
              motif.moveTo(bx, by)
              motif.quadTo(cx + .30f * step * dir, cy - .04f * step, tip2x, tip2y)
              motif.quadTo(cx + .06f * step * dir, cy + .24f * step, bx, by)
              motif.close()
              rowSegments += 4
            }
            if (rowSegments > 0) {
              ink.style = Paint.Style.FILL
              ink.color = tint
              ink.alpha = (baseAlpha * .88f).roundToInt()
              canvas.drawPath(motif, ink)
              drawn += rowSegments
            }
            ink.style = Paint.Style.STROKE
            ink.strokeWidth = u * .055f
            ink.color = second
            ink.alpha = baseAlpha
            for (i in lCols) {
              val cx = (i + if ((j and 1) != 0) .5f else 0f) * step
              val dir = if (((i + j) and 1) == 0) 1f else -1f
              canvas.drawLine(cx - .24f * step * dir, cy + .24f * step, cx + .24f * step * dir, cy - .24f * step, ink)
              drawn++
            }
          }
        }
        TapePattern.HEARTS -> {
          ink.style = Paint.Style.FILL
          val step = u * 1.2f
          val hRows = floor(top / step).toInt() - 1..ceil(bottom / step).toInt() + 1
          val hCols = floor(left / step).toInt() - 1..ceil(right / step).toInt() + 1
          val r = step * .25f
          for (j in hRows) {
            motif.rewind()
            var rowSegments = 0
            val cy = j * step
            for (i in hCols) {
              val cx = (i + if ((j and 1) != 0) .5f else 0f) * step
              motif.moveTo(cx, cy + r * .88f)
              motif.cubicTo(cx - r * 1.18f, cy + r * .16f, cx - r * 1.08f, cy - r * .86f, cx, cy - r * .28f)
              motif.cubicTo(cx + r * 1.08f, cy - r * .86f, cx + r * 1.18f, cy + r * .16f, cx, cy + r * .88f)
              motif.close()
              rowSegments += 2
            }
            if (rowSegments > 0) {
              canvas.drawPath(motif, ink)
              drawn += rowSegments
            }
          }
        }
        TapePattern.STARS_MOONS -> {
          ink.style = Paint.Style.FILL
          val step = u * 1.25f
          val second = accent(base, 42f)
          val sRows = floor(top / step).toInt() - 1..ceil(bottom / step).toInt() + 1
          val sCols = floor(left / step).toInt() - 1..ceil(right / step).toInt() + 1
          val outer = step * .27f
          val inner = step * .115f
          val moon = step * .25f
          val sparkle = step * .045f
          val baseAlpha = (ACCENT_ALPHA * alpha).roundToInt()
          for (j in sRows) {
            motif.rewind()
            var rowSegments = 0
            val cy = j * step
            for (i in sCols) {
              val cx = (i + if ((j and 1) != 0) .5f else 0f) * step
              if (((i + j) and 1) == 0) {
                motif.moveTo(cx + STAR_COS[0] * outer, cy + STAR_SIN[0] * outer)
                for (k in 1 until 10) {
                  val rad = if ((k and 1) == 0) outer else inner
                  motif.lineTo(cx + STAR_COS[k] * rad, cy + STAR_SIN[k] * rad)
                }
                motif.close()
                rowSegments += 10
              } else {
                // Crescent moon facing upper-right
                motif.moveTo(cx + moon * .35f, cy - moon * .86f)
                motif.cubicTo(cx - moon * .95f, cy - moon * .72f, cx - moon * .95f, cy + moon * .72f, cx + moon * .35f, cy + moon * .86f)
                motif.cubicTo(cx - moon * .34f, cy + moon * .48f, cx - moon * .34f, cy - moon * .48f, cx + moon * .35f, cy - moon * .86f)
                motif.close()
                rowSegments += 2
              }
            }
            if (rowSegments > 0) {
              ink.color = tint
              ink.alpha = baseAlpha
              canvas.drawPath(motif, ink)
              drawn += rowSegments
            }
            ink.color = second
            ink.alpha = baseAlpha
            for (i in sCols) {
              val cx = (i + if ((j and 1) != 0) .5f else 0f) * step
              canvas.drawCircle(cx + step * .34f, cy - step * .28f, sparkle, ink)
              drawn++
            }
          }
        }
        TapePattern.TARTAN -> {
          val step = u * 1.45f
          val second = accent(base, 145f)
          val baseAlpha = (ACCENT_ALPHA * alpha).roundToInt()
          val tRows = floor(top / step).toInt() - 1..ceil(bottom / step).toInt() + 1
          val tCols = floor(left / step).toInt() - 1..ceil(right / step).toInt() + 1
          ink.style = Paint.Style.FILL
          ink.color = tint
          ink.alpha = (baseAlpha * .34f).roundToInt()
          val wide = step * .17f
          for (j in tRows) {
            canvas.drawRect(left - u, j * step - wide, right + u, j * step + wide, ink)
            drawn++
          }
          for (i in tCols) {
            canvas.drawRect(i * step - wide, top - u, i * step + wide, bottom + u, ink)
            drawn++
          }
          ink.color = second
          ink.alpha = (baseAlpha * .28f).roundToInt()
          val narrow = step * .07f
          val offset = step * .38f
          for (j in tRows) {
            canvas.drawRect(left - u, j * step + offset - narrow, right + u, j * step + offset + narrow, ink)
            drawn++
          }
          for (i in tCols) {
            canvas.drawRect(i * step + offset - narrow, top - u, i * step + offset + narrow, bottom + u, ink)
            drawn++
          }
          ink.style = Paint.Style.STROKE
          ink.strokeCap = Paint.Cap.BUTT
          ink.strokeWidth = u * .055f
          ink.color = second
          ink.alpha = (baseAlpha * .82f).roundToInt()
          for (j in tRows) {
            canvas.drawLine(left - u, j * step, right + u, j * step, ink)
            drawn++
          }
          for (i in tCols) {
            canvas.drawLine(i * step, top - u, i * step, bottom + u, ink)
            drawn++
          }
        }
        TapePattern.GINGHAM -> {
          val step = u * 1.05f
          val baseAlpha = (ACCENT_ALPHA * alpha).roundToInt()
          val gRows = floor(top / step).toInt() - 1..ceil(bottom / step).toInt() + 1
          val gCols = floor(left / step).toInt() - 1..ceil(right / step).toInt() + 1
          val half = step * .25f
          ink.style = Paint.Style.FILL
          ink.color = tint
          ink.alpha = (baseAlpha * .38f).roundToInt()
          for (j in gRows) {
            canvas.drawRect(left - u, j * step - half, right + u, j * step + half, ink)
            drawn++
          }
          for (i in gCols) {
            canvas.drawRect(i * step - half, top - u, i * step + half, bottom + u, ink)
            drawn++
          }
          // Fine woven selvedge hairlines along band borders distinguish Vichy from plain Checks.
          ink.style = Paint.Style.STROKE
          ink.strokeCap = Paint.Cap.BUTT
          ink.strokeWidth = u * .04f
          ink.alpha = (baseAlpha * .42f).roundToInt()
          for (j in gRows) {
            canvas.drawLine(left - u, j * step - half, right + u, j * step - half, ink)
            canvas.drawLine(left - u, j * step + half, right + u, j * step + half, ink)
            drawn += 2
          }
          for (i in gCols) {
            canvas.drawLine(i * step - half, top - u, i * step - half, bottom + u, ink)
            canvas.drawLine(i * step + half, top - u, i * step + half, bottom + u, ink)
            drawn += 2
          }
        }
        TapePattern.HOUNDSTOOTH -> {
          ink.style = Paint.Style.FILL
          val step = u * 1.05f
          val pRows = floor(top / step).toInt() - 1..ceil(bottom / step).toInt() + 1
          val pCols = floor(left / step).toInt() - 1..ceil(right / step).toInt() + 1
          val h = step * .25f
          for (j in pRows) {
            motif.rewind()
            var rowSegments = 0
            val cy = j * step
            for (i in pCols) {
              val cx = (i + if ((j and 1) != 0) .5f else 0f) * step
              motif.moveTo(cx - h, cy - h)
              motif.lineTo(cx + h, cy - h)
              motif.lineTo(cx + 2f * h, cy - 2f * h)
              motif.lineTo(cx + 2f * h, cy)
              motif.lineTo(cx + h, cy + h)
              motif.lineTo(cx + h, cy + 2f * h)
              motif.lineTo(cx - h, cy + h)
              motif.lineTo(cx - 2f * h, cy + 2f * h)
              motif.lineTo(cx - 2f * h, cy)
              motif.lineTo(cx - h, cy)
              motif.close()
              rowSegments += 10
            }
            if (rowSegments > 0) {
              canvas.drawPath(motif, ink)
              drawn += rowSegments
            }
          }
        }
        TapePattern.LINEN -> {
          ink.style = Paint.Style.STROKE
          val step = u * .85f
          val seed = stroke.id.hashCode()
          val baseAlpha = (ACCENT_ALPHA * alpha).roundToInt()
          val wRows = floor(top / step).toInt() - 1..ceil(bottom / step).toInt() + 1
          val wCols = floor(left / step).toInt() - 1..ceil(right / step).toInt() + 1
          val seg = step * .38f
          for (j in wRows) for (i in wCols) {
            val h = mix(seed, i, j)
            val cx = i * step
            val cy = j * step
            val jx = (((h and 0xff) / 255f) - .5f) * step * .32f
            val jy = ((((h ushr 8) and 0xff) / 255f) - .5f) * step * .32f
            ink.alpha = (baseAlpha * (.55f + (((h ushr 16) and 3) * .1f))).roundToInt()
            ink.strokeWidth = u * (.048f + (((h ushr 18) and 3) * .014f))
            canvas.drawLine(cx - seg + jx, cy + jy, cx + seg + jx, cy + jy, ink)
            ink.alpha = (baseAlpha * .46f).roundToInt()
            ink.strokeWidth = u * .045f
            canvas.drawLine(cx - seg * .85f - jx, cy + step * .44f + jy * .5f,
              cx + seg * .85f - jx, cy + step * .44f + jy * .5f, ink)
            ink.alpha = (baseAlpha * .52f).roundToInt()
            canvas.drawLine(cx + jx * .8f, cy - seg + jy, cx + jx * .8f, cy + seg + jy, ink)
            drawn += 3
          }
        }
        TapePattern.RULED_PAPER -> {
          ink.style = Paint.Style.STROKE
          ink.strokeCap = Paint.Cap.BUTT
          val baseAlpha = (ACCENT_ALPHA * alpha).roundToInt()
          val step = u * .48f
          ink.color = tint
          ink.alpha = (baseAlpha * .78f).roundToInt()
          ink.strokeWidth = u * .055f
          var y = floor(top / step) * step
          while (y <= bottom + step) {
            canvas.drawLine(left - u, y, right + u, y, ink)
            drawn++
            y += step
          }
          // Classic double notebook margin rule
          val marginStep = u * 4.2f
          val marginGap = u * .14f
          ink.color = accent(base, 145f)
          ink.alpha = (baseAlpha * .88f).roundToInt()
          ink.strokeWidth = u * .06f
          var x = floor(left / marginStep) * marginStep
          while (x <= right + marginStep) {
            canvas.drawLine(x, top - u, x, bottom + u, ink)
            canvas.drawLine(x + marginGap, top - u, x + marginGap, bottom + u, ink)
            drawn += 2
            x += marginStep
          }
        }
        TapePattern.MILLIMETER -> {
          ink.style = Paint.Style.STROKE
          ink.strokeCap = Paint.Cap.BUTT
          val baseAlpha = (ACCENT_ALPHA * alpha).roundToInt()
          val minor = u * .28f
          val minorAlpha = (baseAlpha * .40f).roundToInt()
          val majorAlpha = (baseAlpha * .94f).roundToInt()
          val minorW = u * .035f
          val majorW = u * .078f
          val yStart = floor(top / minor).toInt() - 1
          val yEnd = ceil(bottom / minor).toInt() + 1
          for (yi in yStart..yEnd) {
            val major = yi % 5 == 0
            ink.alpha = if (major) majorAlpha else minorAlpha
            ink.strokeWidth = if (major) majorW else minorW
            val py = yi * minor
            canvas.drawLine(left - u, py, right + u, py, ink)
            drawn++
          }
          val xStart = floor(left / minor).toInt() - 1
          val xEnd = ceil(right / minor).toInt() + 1
          for (xi in xStart..xEnd) {
            val major = xi % 5 == 0
            ink.alpha = if (major) majorAlpha else minorAlpha
            ink.strokeWidth = if (major) majorW else minorW
            val px = xi * minor
            canvas.drawLine(px, top - u, px, bottom + u, ink)
            drawn++
          }
        }
        TapePattern.STAMPS -> {
          val sx = u * 1.55f
          val sy = u * 1.35f
          val second = accent(base, 42f)
          val baseAlpha = (ACCENT_ALPHA * alpha).roundToInt()
          val stRows = floor(top / sy).toInt() - 1..ceil(bottom / sy).toInt() + 1
          val stCols = floor(left / sx).toInt() - 1..ceil(right / sx).toInt() + 1
          val rw = sx * .31f
          val rh = sy * .30f
          val perfX = sx * .38f
          val perfY = sy * .37f
          val perfR = u * .045f
          for (j in stRows) for (i in stCols) {
            val cx = i * sx
            val cy = j * sy
            // Inner postage stamp frame
            ink.style = Paint.Style.STROKE
            ink.strokeWidth = u * .065f
            ink.color = tint
            ink.alpha = baseAlpha
            canvas.drawRect(cx - rw, cy - rh, cx + rw, cy + rh, ink)
            // Cancellation waves / lines inside stamp
            ink.strokeWidth = u * .048f
            ink.alpha = (baseAlpha * .78f).roundToInt()
            canvas.drawLine(cx - rw * .62f, cy + rh * .15f, cx + rw * .24f, cy + rh * .15f, ink)
            canvas.drawLine(cx - rw * .62f, cy + rh * .48f, cx + rw * .52f, cy + rh * .48f, ink)
            // Corner emblem dot
            ink.style = Paint.Style.FILL
            ink.color = second
            ink.alpha = baseAlpha
            canvas.drawCircle(cx + rw * .42f, cy - rh * .32f, u * .09f, ink)
            // Perforated outer border dots (3 top, 3 bottom, 2 left, 2 right)
            ink.color = tint
            ink.alpha = (baseAlpha * .85f).roundToInt()
            for (k in -1..1) {
              canvas.drawCircle(cx + k * perfX * .62f, cy - perfY, perfR, ink)
              canvas.drawCircle(cx + k * perfX * .62f, cy + perfY, perfR, ink)
            }
            canvas.drawCircle(cx - perfX, cy - perfY * .34f, perfR, ink)
            canvas.drawCircle(cx - perfX, cy + perfY * .34f, perfR, ink)
            canvas.drawCircle(cx + perfX, cy - perfY * .34f, perfR, ink)
            canvas.drawCircle(cx + perfX, cy + perfY * .34f, perfR, ink)
            drawn += 14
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
    private val PETAL_COS = FloatArray(5) { k -> cos((-90.0 + k * 72.0) * Math.PI / 180.0).toFloat() }
    private val PETAL_SIN = FloatArray(5) { k -> sin((-90.0 + k * 72.0) * Math.PI / 180.0).toFloat() }
    private val STAR_COS = FloatArray(10) { k -> cos((-90.0 + k * 36.0) * Math.PI / 180.0).toFloat() }
    private val STAR_SIN = FloatArray(10) { k -> sin((-90.0 + k * 36.0) * Math.PI / 180.0).toFloat() }
  }
}
