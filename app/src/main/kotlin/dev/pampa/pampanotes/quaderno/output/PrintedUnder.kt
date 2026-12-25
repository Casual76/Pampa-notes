package dev.pampa.pampanotes.quaderno.output

import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.geometry.Rect
import androidx.core.graphics.withSave
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageTextLayout
import dev.pampa.pampanotes.core.quaderno.ink.isCovered
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.pdfPlace
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** A word of a PDF and its box, in the units of the page before its turns. [quarters]: which way it is read, clockwise. */
internal class PrintedRun(val text: String, val box: Rect, val quarters: Int)

/**
 * The words which are printed on this page between [top] and [bottom], where they are. Not the ones under a photo or a tape: in the picture
 * they cannot be read, and whoever hid them did not mean to send them.
 */
internal fun NotePage.printedRuns(words: FluidPageTextLayout, top: Float = 0f, bottom: Float = height): List<PrintedRun> {
  val place = pdfPlace
  val centerX = place.left + place.width / 2
  val centerY = place.top + place.height / 2
  val angle = Math.toRadians(place.degrees.toDouble())
  /** Where a point of the PDF is on the page, once it has been turned. */
  fun seen(x: Float, y: Float): Pair<Double, Double> {
    val dx = (x - centerX).toDouble()
    val dy = (y - centerY).toDouble()
    return centerX + cos(angle) * dx - sin(angle) * dy to centerY + sin(angle) * dx + cos(angle) * dy
  }
  val found = ArrayList<PrintedRun>()
  var at = 0
  val text = words.text
  while (at < text.length) {
    if (text[at].isWhitespace()) { at++; continue }
    val from = at
    while (at < text.length && !text[at].isWhitespace()) at++
    val boxes = (from until at).mapNotNull(words::box)
    if (boxes.isEmpty()) continue
    val box = Rect(boxes.minOf { it.left } * place.width + place.left, boxes.minOf { it.top } * place.height + place.top,
      boxes.maxOf { it.right } * place.width + place.left, boxes.maxOf { it.bottom } * place.height + place.top)
    if (box.width <= 0f || box.height <= 0f) continue
    val (x, y) = seen(box.center.x, box.center.y)
    if (y < top || y >= bottom || listOf(.1f, .5f, .9f).any { part -> seen(box.left + box.width * part, box.top + box.height * part).let { isCovered(it.first, it.second) } } || isCovered(x, y)) continue
    // In the file of a sheet scanned on its side the letters go up, or down.
    val way = (boxes.last().center.x - boxes.first().center.x) * place.width to (boxes.last().center.y - boxes.first().center.y) * place.height
    found += PrintedRun(text.substring(from, at), box, if (abs(way.second) > abs(way.first)) { if (way.second > 0) 1 else 3 } else 0)
  }
  return found
}

/** The words go under the picture of their page: nobody sees them, but they can be looked for, copied and read aloud. */
internal fun Canvas.drawPrintedRuns(page: NotePage, runs: List<PrintedRun>, paint: Paint) {
  val place = page.pdfPlace
  withSave {
    rotate(place.degrees, place.left + place.width / 2, place.top + place.height / 2)
    for (run in runs) {
      val long = if (run.quarters % 2 == 0) run.box.width else run.box.height
      val tall = if (run.quarters % 2 == 0) run.box.height else run.box.width
      paint.textScaleX = 1f
      paint.textSize = tall
      val wide = paint.measureText(run.text)
      if (wide <= 0f || tall < .5f) continue
      paint.textScaleX = (long / wide).coerceIn(.05f, 20f)
      withSave {
        translate(run.box.center.x, run.box.center.y)
        rotate(run.quarters * 90f)
        // The space after it says to whoever reads that a word has ended there.
        drawText(run.text + " ", -long / 2, tall * .3f, paint)
      }
    }
  }
}
