package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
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
 * «Adatta spessore al testo» (D59). La riga sotto il nastro si ricava da quello che c'è già sul
 * foglio: prima le righe digitate, poi i tratti della penna che la linea centrale attraversa, mai
 * evidenziatori, nastri o disegni molto più alti di una riga. L'adattamento riduce soltanto: il
 * nastro diventa alto quanto il testo, centrato su di esso, mai oltre lo spessore scelto.
 * Niente riconoscimento della scrittura.
 */
object TapeFitting {
  private const val OUTLIER = 3f
  /** An accent, an i-dot or a full stop: lower than this share of the usual height is not text. */
  private const val TINY = .4f
  private const val REACH = .25f
  private const val SAME_LINE = .6f
  private const val MIN_WIDTH = 2f
  /** A strip whose centreline wanders more than this share of its thickness is not on one line. */
  private const val ONE_LINE = .5f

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

  /**
   * The written line that a strip from [left] to [right] at height [y] lies on, or null. [reach]
   * is how far above or below a box the centreline may pass, as a share of the usual height.
   */
  fun line(boxes: List<TextBox>, left: Float, right: Float, y: Float, reach: Float = REACH): TapeBand? {
    val across = boxes.filter { it.right >= left && it.left <= right && it.height > 0f }
    if (across.isEmpty()) return null
    // The usual height of a letter or of a typed line in this part of the page: a single tall
    // stroke (an arrow, a drawing) is left out instead of stretching the line.
    val typical = median(across.map { it.height })
    val slack = typical * reach
    val near = across.filter {
      it.height <= typical * OUTLIER && it.height >= typical * TINY && y in it.top - slack..it.bottom + slack
    }
    val nearest = near.minByOrNull { abs(it.center - y) } ?: return null
    val line = near.filter { abs(it.center - nearest.center) <= typical * SAME_LINE }
    return TapeBand(lower(line.map { it.top }), upper(line.map { it.bottom }))
  }

  /**
   * The text under a strip: what its centreline crosses, a typed line first and then the
   * handwriting; with nothing crossed, a typed line just above or below it.
   */
  fun text(typed: List<TextBox>, ink: List<TextBox>, left: Float, right: Float, y: Float): TapeBand? =
    text(typed, left, right, y) { ink }

  /** A typed line has known metrics. A nearby large heading must not make
   * the small print underneath it count as an outlier or an i-dot. */
  fun text(
    typed: List<TextBox>, left: Float, right: Float, y: Float,
    maxWidth: Float = Float.POSITIVE_INFINITY, ink: () -> List<TextBox>,
  ): TapeBand? {
    fun closest(extra: Float): TapeBand? {
      var best: TextBox? = null
      var distance = Float.POSITIVE_INFINITY
      for (box in typed) {
        // Never pull a thin strip in blank space onto a taller heading.
        if (extra > 0f && box.height > maxWidth) continue
        val margin = extra * box.height
        if (box.left > right || box.right < left || y !in box.top - margin..box.bottom + margin) continue
        val delta = abs(box.center - y)
        if (delta < distance) {
          best = box
          distance = delta
        }
      }
      return best?.let { TapeBand(it.top, it.bottom) }
    }
    return closest(0f) ?: line(ink(), left, right, y, reach = 0f) ?: closest(REACH)
  }

  /**
   * As thick as [text] plus the strip's own drift, so that every vertex covers the whole text, and
   * never thicker than [maxWidth]. Text taller than [maxWidth]: the chosen thickness where it was
   * drawn, kept inside the text. Otherwise, when covering would need more than [maxWidth] (a
   * slanted or trembling strip), or with no text, or across several lines: exactly as drawn.
   */
  fun fit(stroke: PenStroke, text: TapeBand?, maxWidth: Float): PenStroke {
    if (text == null) return stroke
    val p = stroke.points
    var top = p.y(0)
    var bottom = top
    for (i in 1 until p.size) {
      top = minOf(top, p.y(i))
      bottom = maxOf(bottom, p.y(i))
    }
    val drift = bottom - top
    if (drift > maxWidth * ONE_LINE) return stroke
    val needed = text.height + drift
    val (width, dy) = when {
      // Centre the middle of the drift on the text: the thinnest strip that covers it everywhere.
      needed <= maxWidth -> needed to text.center - (top + bottom) / 2
      // Taller than the strip can be: stay where drawn, but on the text, not half off it.
      text.height > maxWidth -> {
        val half = (maxWidth + drift) / 2
        val low = text.top + half
        val high = text.bottom - half
        val middle = (top + bottom) / 2
        maxWidth to (if (low <= high) middle.coerceIn(low, high) else text.center) - middle
      }
      else -> return stroke
    }
    val points = if (dy == 0f) p else p.translated(0f, dy)
    return stroke.copy(width = width.coerceAtLeast(MIN_WIDTH), points = points)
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

  // Ascenders and descenders count when several letters have them; a single one (an «l» in «il
  // uno», a circle around the word, a hook from the line above) does not lift the band of a
  // short line. From twelve strokes on, the tenth and ninetieth percentiles.
  private fun lower(values: List<Float>): Float {
    val sorted = values.sorted()
    return sorted[if (sorted.size in 3 until 12) 1 else floor(.1 * (sorted.size - 1)).toInt()]
  }

  private fun upper(values: List<Float>): Float {
    val sorted = values.sorted()
    return sorted[if (sorted.size in 3 until 12) sorted.size - 2 else ceil(.9 * (sorted.size - 1)).toInt()]
  }
}
