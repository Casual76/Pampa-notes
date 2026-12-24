package dev.pampa.pampanotes.core.quaderno.model

import dev.pampa.pampanotes.core.quaderno.ink.DEFAULT_NIB
import kotlin.math.abs
import kotlin.math.atan2

/**
 * A page of a PDF which was scanned on its side, turned by quarters clockwise. It is an attribute of the page, as the paper: the PDF stays
 * the one which arrived, and a page which was never turned has nothing more to save.
 */
object PdfTurn {
  const val ATTRIBUTE = "pdfTurn"
}

private const val QUARTER = (Math.PI / 2).toFloat()

/** From 0, as it is in the file, to 3. */
val NotePage.pdfTurns: Int
  get() = if (pdf == null) 0 else attributes[PdfTurn.ATTRIBUTE]?.toIntOrNull()?.takeIf { it in 1..3 } ?: 0

/** Where the PDF is drawn: as a photo in the middle of the page, turned about its centre. */
class PdfPlace(val left: Float, val top: Float, val width: Float, val height: Float, val degrees: Float)

val NotePage.pdfPlace: PdfPlace
  get() {
    val turns = pdfTurns
    return if (turns % 2 == 0) PdfPlace(0f, 0f, width, height, turns * 90f)
    else PdfPlace((width - height) / 2, (height - width) / 2, height, width, turns * 90f)
  }

/** Something typed is on it, also a tick alone: it always goes from left to right, and the page cannot turn under it. */
val NotePage.isTyped: Boolean
  get() = text.value.isNotBlank() || text.paragraphs.isNotEmpty() || text.tables.isNotEmpty() || text.figures.isNotEmpty()

/**
 * This page of a PDF a quarter clockwise, with all that is written and put on it. Null when it cannot turn whole: it is not a PDF, it
 * has words written with the keyboard, or something so far outside of the sheet that a note could not keep it.
 */
fun NotePage.turnedClockwise(): NotePage? {
  if (pdf == null || isTyped) return null
  if (width > 100_000f || height > 100_000f) return null
  val turns = (pdfTurns + 1) % 4
  val next = LinkedHashMap(attributes).apply { if (turns == 0) remove(PdfTurn.ATTRIBUTE) else put(PdfTurn.ATTRIBUTE, turns.toString()) }
  if (next.size > NotebookDocument.MAX_PAGE_ATTRIBUTES) return null
  return copy(
    width = height, height = width, attributes = next,
    strokes = strokes.map { it.turnedClockwise(height) ?: return null },
    images = images.map { image ->
      val left = height - (image.top + image.height / 2) - image.width / 2
      val top = image.left + image.width / 2 - image.height / 2
      if (left !in -100_000f..100_000f || top !in -100_000f..10_000_000f) return null
      image.copy(left = left, top = top, rotation = (image.rotation + 90f) % 360f)
    },
  )
}

/** This line with its page, which was [height] tall. Null when a point would go further than a note can keep. */
internal fun PenStroke.turnedClockwise(height: Float): PenStroke? {
  val turned = InkPoints.Builder(points.size)
  for (i in 0 until points.size) {
    val across = height - points.y(i)
    if (abs(across) > 10_000_000f) return null
    turned.add(across, points.x(i), points.timeMs(i), points.pressure(i), points.tilt(i),
      if (brush == Brush.FOUNTAIN) points.nibTurned(i, height) else points.orientation(i))
  }
  return copy(points = turned.snapshot())
}

/**
 * Only a fountain pen paints wider or thinner with the side on which it is held against the way it goes: that side turns too, also when
 * no sensor told it, and the line stays as wide as it was. A dot goes nowhere, and has only its side.
 */
private fun InkPoints.nibTurned(i: Int, height: Float): Float? {
  val side = orientation(i)
  val before = maxOf(0, i - 1)
  val after = minOf(size - 1, i + 1)
  val dx = x(after) - x(before)
  val dy = y(after) - y(before)
  if (dx == 0f && dy == 0f) return side
  // As the points will be, and not as they should: so far from the edge two of them can become one.
  val turn = atan2(dx, (height - y(after)) - (height - y(before))) - atan2(dy, dx)
  val quarter = turn.mod(4 * QUARTER)
  return ((side ?: DEFAULT_NIB) + if (abs(quarter - QUARTER) < 1e-3f) QUARTER else quarter).mod(4 * QUARTER).let { if (it >= 4 * QUARTER) 0f else it }
}

/**
 * Turned until it is upright again, every point is where it was but for the last digit: nobody has moved it. What is as in [base] after a
 * whole turn is given back as it is in [base], with the identity it has here.
 */
internal fun NotePage.unturned(base: NotePage): NotePage {
  if (pdf == null || pdf != base.pdf || pdfTurns != base.pdfTurns || strokes == base.strokes && images == base.images) return this
  var round = base
  repeat(4) { round = round.turnedClockwise() ?: return this }
  // The same thing is the one with its name, or else, when the names have been given again, the one in its place.
  fun <T> List<T>.restored(old: List<T>, turned: List<T>, id: (T) -> String, named: (T, String) -> T): List<T> {
    val places = HashMap<String, Int>()
    old.forEachIndexed { index, item -> places[id(item)] = index }
    return mapIndexed { index, item ->
      val place = places[id(item)] ?: index
      if (place in old.indices && named(turned[place], id(item)) == item) named(old[place], id(item)) else item
    }
  }
  return copy(strokes = strokes.restored(base.strokes, round.strokes, PenStroke::id) { item, id -> item.copy(id = id) },
    images = images.restored(base.images, round.images, PageImage::id) { item, id -> item.copy(id = id) })
}
