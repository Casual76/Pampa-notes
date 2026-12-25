package dev.pampa.pampanotes.quaderno.output

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import androidx.compose.ui.geometry.Rect
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withRotation
import androidx.core.graphics.withSave
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.quaderno.editor.PrintedWords
import dev.pampa.pampanotes.quaderno.ink.InkIndex
import dev.pampa.pampanotes.quaderno.ink.InkLayer
import dev.pampa.pampanotes.quaderno.ink.NotebookInkRenderer
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

/** A word of a PDF, or its half on a line, and where it is seen on the page. [quarters]: which way it is read, clockwise. */
internal class PrintedRun(val text: String, val box: Rect, val quarters: Int, val fromRight: Boolean, val space: Boolean)

/**
 * The words which are printed on this page, where they are seen. Not the ones under a photo or a tape: in the picture they cannot be read,
 * and whoever hid them did not mean to send them. One letter which is hidden takes its whole word away, also on the next line.
 */
internal fun NotePage.printedRuns(words: PrintedWords): List<PrintedRun> {
  val covers = covers()
  val wide = width
  val tall = height
  fun Rect.onPage() = Rect(left * wide, top * tall, right * wide, bottom * tall)
  return words.words().filter { word -> covers == null || word.none { piece -> piece.letters.any { covers.hides(it.onPage()) } } }
    .flatMap { word -> word.map { PrintedRun(it.text, it.area.onPage(), it.quarters, it.fromRight, it.space) } }
}

/** The page seen from above, with nothing on it but what hides the paper. */
private class Covers(private val wide: Int, private val tall: Int, private val row: Int, private val scale: Float, private val opaque: ByteArray) {
  /** A letter which is half hidden cannot be read any more. A line under it, or through it, leaves it there. */
  fun hides(letter: Rect): Boolean {
    val left = floor(letter.left * scale).toInt().coerceIn(0, wide - 1)
    val top = floor(letter.top * scale).toInt().coerceIn(0, tall - 1)
    val right = ceil(letter.right * scale).toInt().coerceIn(left + 1, wide)
    val bottom = ceil(letter.bottom * scale).toInt().coerceIn(top + 1, tall)
    var hidden = 0
    for (y in top until bottom) for (x in left until right) if (opaque[y * row + x].toInt() and 255 >= OPAQUE) hidden++
    return hidden * 2 >= (right - left) * (bottom - top)
  }
}

/** Drawn as they are on the page: a tape has its own shape, a photo can be turned, and a black pen can have gone over a name many times. */
private fun NotePage.covers(): Covers? {
  // Under a highlighter the words are read.
  val over = strokes.filter { it.brush != Brush.HIGHLIGHTER }
  if (images.isEmpty() && over.isEmpty()) return null
  val scale = minOf(2f, sqrt(COVER_PIXELS / (width * height)))
  val bitmap = createBitmap(ceil(width * scale).toInt().coerceAtLeast(1), ceil(height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ALPHA_8)
  try {
    val canvas = Canvas(bitmap)
    canvas.scale(scale, scale)
    val full = Paint().apply { color = Color.BLACK }
    for (image in images) canvas.withRotation(image.rotation % 360f, image.left + image.width / 2, image.top + image.height / 2) {
      drawRect(image.left, image.top, image.left + image.width, image.top + image.height, full)
    }
    if (over.isNotEmpty()) NotebookInkRenderer(InkIndex(), cachePaths = false).drawLayer(canvas, over, Matrix(), false, InkLayer.ALL)
    val opaque = ByteArray(bitmap.byteCount)
    bitmap.copyPixelsToBuffer(ByteBuffer.wrap(opaque))
    return Covers(bitmap.width, bitmap.height, bitmap.rowBytes, scale, opaque)
  } finally {
    bitmap.recycle()
  }
}

private const val COVER_PIXELS = 4_000_000f
private const val OPAQUE = 160

/** The words go under the picture of their page: nobody sees them, but they can be looked for, copied and read aloud. */
internal fun Canvas.drawPrintedRuns(runs: List<PrintedRun>, paint: Paint) {
  for (run in runs) {
    val upright = run.quarters % 2 == 0
    val long = if (upright) run.box.width else run.box.height
    val tall = if (upright) run.box.height else run.box.width
    paint.textScaleX = 1f
    paint.textSize = tall
    val wide = paint.measureText(run.text)
    if (wide <= 0f || tall < .5f) continue
    paint.textScaleX = (long / wide).coerceIn(.2f, 5f)
    // The space says to whoever reads that a word has ended there: where the page has one, on the side where the next word is.
    val text = if (run.space) run.text + " " else run.text
    withSave {
      translate(run.box.center.x, run.box.center.y)
      rotate(run.quarters * 90f)
      drawText(text, if (run.fromRight) long / 2 - paint.measureText(text) else -long / 2, tall * .28f, paint)
    }
  }
}
