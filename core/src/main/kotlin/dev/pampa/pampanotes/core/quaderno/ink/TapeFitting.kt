package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.core.quaderno.model.TapeFit
import dev.pampa.pampanotes.core.quaderno.model.TapeStyle
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/** Il riquadro di una riga digitata o di un tratto di grafia, in unità del foglio. */
data class TextBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
  val height get() = bottom - top
  val center get() = (top + bottom) / 2
}

/** Una fascia orizzontale del foglio. */
data class TapeBand(val top: Float, val bottom: Float) {
  val height get() = bottom - top
  val center get() = (top + bottom) / 2
}

/**
 * «Adatta spessore al testo». La riga sotto il nastro si ricava da quello che c'è già sul
 * foglio: le righe digitate e i tratti della penna, mai evidenziatori, nastri o disegni
 * molto più alti di una riga. Niente riconoscimento della scrittura.
 */
object TapeFitting {
  private const val OUTLIER = 3f
  private const val REACH = .25f
  private const val SAME_LINE = .6f
  private const val PAD = .12f
  private const val MIDDLE_INSET = .22f
  private const val MIN_WIDTH = 2f
  private const val MAX_WIDTH = 1024f

  fun inkBoxes(strokes: List<PenStroke>): List<TextBox> = strokes.mapNotNull { stroke ->
    if (stroke.brush == Brush.TAPE || stroke.brush == Brush.HIGHLIGHTER) return@mapNotNull null
    val p = stroke.points
    var left = p.x(0)
    var right = left
    var top = p.y(0)
    var bottom = top
    for (i in 1 until p.size) {
      left = minOf(left, p.x(i))
      right = maxOf(right, p.x(i))
      top = minOf(top, p.y(i))
      bottom = maxOf(bottom, p.y(i))
    }
    val r = stroke.width / 2
    TextBox(left - r, top - r, right + r, bottom + r)
  }

  /** The written line that a strip from [left] to [right] at height [y] crosses, or null. */
  fun line(boxes: List<TextBox>, left: Float, right: Float, y: Float): TapeBand? {
    val across = boxes.filter { it.right >= left && it.left <= right && it.height > 0f }
    if (across.isEmpty()) return null
    // The usual height of a letter or of a typed line in this part of the page.
    val typical = median(across.map { it.height })
    val reach = typical * REACH
    val near = across.filter { it.height <= typical * OUTLIER && y in it.top - reach..it.bottom + reach }
    val nearest = near.minByOrNull { abs(it.center - y) } ?: return null
    val line = near.filter { abs(it.center - nearest.center) <= typical * SAME_LINE }
    return TapeBand(lower(line.map { it.top }), upper(line.map { it.bottom }))
  }

  fun band(line: TapeBand, fit: TapeFit): TapeBand {
    val h = line.height
    return when (fit) {
      TapeFit.FULL -> TapeBand(line.top - h * PAD, line.bottom + h * PAD)
      TapeFit.MIDDLE -> TapeBand(line.top + h * MIDDLE_INSET, line.bottom - h * MIDDLE_INSET)
      TapeFit.TOP -> TapeBand(line.top - h * PAD, line.center)
    }
  }

  /** Move the strip onto the band of [line] and give it the band's thickness. */
  fun fit(stroke: PenStroke, line: TapeBand, fit: TapeFit): PenStroke {
    val band = band(line, fit)
    val p = stroke.points
    var sum = 0.0
    for (i in 0 until p.size) sum += p.y(i)
    val dy = band.center - (sum / p.size).toFloat()
    val points = if (dy == 0f) p else p.translated(0f, dy)
    return stroke.copy(
      width = band.height.coerceIn(MIN_WIDTH, MAX_WIDTH), points = points,
      tape = (stroke.tape ?: TapeStyle()).copy(fit = fit),
    )
  }

  /** The horizontal extent and mean height of a strip. */
  fun span(points: InkPoints): FloatArray {
    var left = points.x(0)
    var right = left
    var sum = 0.0
    for (i in 0 until points.size) {
      left = minOf(left, points.x(i))
      right = maxOf(right, points.x(i))
      sum += points.y(i)
    }
    return floatArrayOf(left, right, (sum / points.size).toFloat())
  }

  private fun median(values: List<Float>): Float {
    val sorted = values.sorted()
    val middle = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[middle] else (sorted[middle - 1] + sorted[middle]) / 2
  }

  // Ascenders and descenders count, a stray hook from the line above does not.
  private fun lower(values: List<Float>) = values.sorted()[floor(.1 * (values.size - 1)).toInt()]
  private fun upper(values: List<Float>) = values.sorted()[ceil(.9 * (values.size - 1)).toInt()]
}
