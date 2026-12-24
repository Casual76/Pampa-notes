package dev.pampa.pampanotes.core.quaderno.model

import dev.pampa.pampanotes.core.quaderno.ink.DEFAULT_NIB
import kotlin.math.abs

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
    strokes = strokes.map { stroke ->
      val points = InkPoints.Builder(stroke.points.size)
      with(stroke.points) {
        for (i in 0 until size) {
          val across = height - y(i)
          if (abs(across) > 10_000_000f) return null
          points.add(across, x(i), timeMs(i), pressure(i), tilt(i), if (stroke.brush == Brush.FOUNTAIN) nibTurned(i) else orientation(i))
        }
      }
      stroke.copy(points = points.snapshot())
    },
    images = images.map { image ->
      val left = height - (image.top + image.height / 2) - image.width / 2
      val top = image.left + image.width / 2 - image.height / 2
      if (left !in -100_000f..100_000f || top !in -100_000f..10_000_000f) return null
      image.copy(left = left, top = top, rotation = (image.rotation + 90f) % 360f)
    },
  )
}

/**
 * Only a fountain pen paints wider or thinner with the side on which it is held against the way it goes: that side turns too, also when
 * no sensor told it, and the line stays as wide as it was. A dot goes nowhere, and has only its side.
 */
private fun InkPoints.nibTurned(i: Int): Float? {
  val side = orientation(i)
  val before = maxOf(0, i - 1)
  val after = minOf(size - 1, i + 1)
  if (x(before) == x(after) && y(before) == y(after)) return side
  return ((side ?: DEFAULT_NIB) + QUARTER).mod(4 * QUARTER)
}
