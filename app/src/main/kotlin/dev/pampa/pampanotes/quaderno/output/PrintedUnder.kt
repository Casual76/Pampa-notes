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
import dev.pampa.pampanotes.quaderno.ink.InkLayer
import dev.pampa.pampanotes.quaderno.ink.NotebookInkRenderer
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A word of a PDF, or its half on a line, and where it is seen on the page. [quarters]: which way it is read, clockwise. */
internal class PrintedRun(val text: String, val box: Rect, val quarters: Int, val fromRight: Boolean, val space: Boolean)

/**
 * The words which are printed on this page, where they are seen. Not the ones under a photo or a tape: in the picture they cannot be read,
 * and whoever hid them did not mean to send them. One letter which is hidden takes its whole word away, also on the next line. A pen hides
 * a word only when it has gone over most of it: a line under it, through it or around it is a note on it.
 */
internal suspend fun NotePage.printedRuns(words: PrintedWords, ink: NotebookInkRenderer): List<PrintedRun> {
  val wide = width
  val tall = height
  fun Rect.onPage() = Rect(left * wide, top * tall, right * wide, bottom * tall)
  val all = words.words()
  val hidden = hidden(all.map { word -> word.flatMap { piece -> piece.letters.map { it.onPage() } } }, ink)
  return all.filterIndexed { at, _ -> !hidden[at] }
    .flatMap { word -> word.map { PrintedRun(it.text, it.area.onPage(), it.quarters, it.fromRight, it.space) } }
}

private class Letter(val word: Int, val box: Rect)

/** Which of the [words], each with the places of its letters. A long sheet is looked at a piece at a time. */
private suspend fun NotePage.hidden(words: List<List<Rect>>, ink: NotebookInkRenderer): BooleanArray {
  val hidden = BooleanArray(words.size)
  val tapes = images.isNotEmpty() || strokes.any { it.brush == Brush.TAPE }
  // Under a highlighter the words are read.
  val clear = strokes.mapNotNullTo(HashSet()) { stroke -> stroke.id.takeIf { stroke.brush == Brush.HIGHLIGHTER } }
  val pens = strokes.any { it.brush != Brush.TAPE && it.brush != Brush.HIGHLIGHTER }
  if (!tapes && !pens) return hidden
  val inked = LongArray(words.size)
  val area = LongArray(words.size)
  val bands = words.flatMapIndexed { at, letters -> letters.map { Letter(at, it) } }.groupBy { (it.box.center.y / (width * BAND)).toInt() }
  for (letters in bands.values) {
    val top = letters.minOf { it.box.top }.coerceIn(0f, height)
    val bottom = letters.maxOf { it.box.bottom }.coerceIn(top, height)
    if (bottom - top < 1e-3f) continue
    if (tapes) {
      val over = cover(top, bottom) { canvas ->
        val full = Paint().apply { color = Color.BLACK }
        for (image in images) canvas.withRotation(image.rotation % 360f, image.left + image.width / 2, image.top + image.height / 2) {
          drawRect(image.left, image.top, image.left + image.width, image.top + image.height, full)
        }
        ink.drawLayer(canvas, strokes, Matrix(), false, InkLayer.TAPE)
      }
      for (letter in letters) if (!hidden[letter.word]) over.look(letter.box, 160) { covered, size -> if (covered * 2 >= size) hidden[letter.word] = true }
    }
    if (pens) {
      val over = cover(top, bottom) { ink.drawLayer(it, strokes, Matrix(), false, InkLayer.BEHIND_TEXT, skip = clear) }
      // A pencil lets the words through, until it has gone over them twice.
      for (letter in letters) if (!hidden[letter.word]) over.look(letter.box, 230) { covered, size -> inked[letter.word] += covered; area[letter.word] += size }
    }
  }
  for (at in words.indices) if (area[at] > 0 && inked[at] * 5 >= area[at] * 3) hidden[at] = true
  return hidden
}

/** A piece of the page seen from above, with nothing on it but what [look] looks for. */
private class Cover(private val top: Float, private val wide: Int, private val tall: Int, private val row: Int, private val scale: Float, private val opaque: ByteArray) {
  /** Says how much of [letter] is covered, and how much of it there is. */
  inline fun look(letter: Rect, from: Int, say: (covered: Long, size: Long) -> Unit) {
    val left = floor(letter.left * scale).toInt().coerceIn(0, wide - 1)
    val first = floor((letter.top - top) * scale).toInt().coerceIn(0, tall - 1)
    val right = ceil(letter.right * scale).toInt().coerceIn(left + 1, wide)
    val last = ceil((letter.bottom - top) * scale).toInt().coerceIn(first + 1, tall)
    var covered = 0L
    for (y in first until last) for (x in left until right) if (opaque[y * row + x].toInt() and 255 >= from) covered++
    say(covered, (right - left).toLong() * (last - first))
  }
}

/** Drawn as on the page: a tape has its own shape, a photo can be turned, and a black pen can have gone over a name many times. */
private suspend fun NotePage.cover(top: Float, bottom: Float, draw: (Canvas) -> Unit): Cover {
  currentCoroutineContext().ensureActive()
  val scale = minOf(2f, sqrt(COVER_PIXELS / (width * (bottom - top))))
  val bitmap = createBitmap(ceil(width * scale).toInt().coerceAtLeast(1), ceil((bottom - top) * scale).toInt().coerceAtLeast(1), Bitmap.Config.ALPHA_8)
  try {
    val canvas = Canvas(bitmap)
    canvas.scale(scale, scale)
    canvas.translate(0f, -top)
    draw(canvas)
    val opaque = ByteArray(bitmap.byteCount)
    bitmap.copyPixelsToBuffer(ByteBuffer.wrap(opaque))
    return Cover(top, bitmap.width, bitmap.height, bitmap.rowBytes, scale, opaque)
  } finally {
    bitmap.recycle()
  }
}

/** How tall a piece is, over the width of the page: an A4 sheet is one. */
private const val BAND = 1.5f
private const val COVER_PIXELS = 2_000_000f

/** The words go under the picture of their page: nobody sees them, but they can be looked for, copied and read aloud. */
internal fun Canvas.drawPrintedRuns(runs: List<PrintedRun>, paint: Paint) {
  // A document has no pixels: letters measured in whole ones would not be as wide as they are written.
  paint.flags = paint.flags or Paint.LINEAR_TEXT_FLAG or Paint.SUBPIXEL_TEXT_FLAG
  for (run in runs) {
    val upright = run.quarters % 2 == 0
    val long = if (upright) run.box.width else run.box.height
    val tall = if (upright) run.box.height else run.box.width
    paint.textScaleX = 1f
    paint.textSize = tall
    val wide = paint.measureText(run.text)
    if (wide <= 0f || tall < .5f) continue
    // As wide as they are seen, by their size: between words which are stretched, on Android 8, whoever copies them finds no space. Only the ones which
    // would be much taller than their line are stretched too.
    val stretch = (long / wide).coerceIn(.2f, 5f)
    val size = stretch.coerceIn(.5f, 2.2f)
    paint.textSize = tall * size
    paint.textScaleX = stretch / size
    // The space says to whoever reads that a word has ended there: where the page has one, on the side where the next word is.
    val text = if (run.space) run.text + " " else run.text
    withSave {
      translate(run.box.center.x, run.box.center.y)
      rotate(run.quarters * 90f)
      // In the middle of their box, however tall they have become: whoever marks them must not mark the line above.
      drawText(text, if (run.fromRight) long / 2 - paint.measureText(text) else -long / 2, -(paint.ascent() + paint.descent()) / 2, paint)
    }
  }
}
