package dev.pampa.pampanotes.core.quaderno.model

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

/**
 * This page of a PDF a quarter clockwise, with all that is written and put on it. Null when it cannot turn whole: it is not a PDF, or it
 * has words written with the keyboard, which always go from left to right.
 */
fun NotePage.turnedClockwise(): NotePage? {
  if (pdf == null || text.value.isNotBlank() || text.tables.isNotEmpty() || text.figures.isNotEmpty()) return null
  if (width > 100_000f || height > 100_000f) return null
  val turns = (pdfTurns + 1) % 4
  val next = LinkedHashMap(attributes).apply { if (turns == 0) remove(PdfTurn.ATTRIBUTE) else put(PdfTurn.ATTRIBUTE, turns.toString()) }
  if (next.size > NotebookDocument.MAX_PAGE_ATTRIBUTES) return null
  return copy(
    width = height, height = width, attributes = next,
    strokes = strokes.map { stroke ->
      val points = InkPoints.Builder(stroke.points.size)
      // Only a fountain pen paints wider or thinner with the side on which it is held: that side turns too, and the line stays the same.
      val held = stroke.brush == Brush.FOUNTAIN
      with(stroke.points) {
        for (i in 0 until size) {
          val side = orientation(i)
          points.add(height - y(i), x(i), timeMs(i), pressure(i), tilt(i), if (held && side != null) (side + QUARTER).mod(4 * QUARTER) else side)
        }
      }
      stroke.copy(points = points.snapshot())
    },
    images = images.map { image ->
      val x = height - (image.top + image.height / 2)
      val y = image.left + image.width / 2
      image.copy(left = x - image.width / 2, top = y - image.height / 2, rotation = (image.rotation + 90f) % 360f)
    },
  )
}
