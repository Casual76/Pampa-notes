package dev.pampa.pampanotes.quaderno.editor

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.core.graphics.withMatrix
import androidx.core.graphics.withTranslation
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageTextLayout
import dev.pampa.pampanotes.core.quaderno.ink.PrintedLine
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PdfBackground
import dev.pampa.pampanotes.core.quaderno.text.PrintedText
import dev.pampa.pampanotes.quaderno.media.NotebookPdfReader
import kotlin.math.hypot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The words printed on a page of a PDF, and where each of them is. */
internal class PrintedWords(val source: PdfBackground, private val layout: FluidPageTextLayout) {
  /** A line of the page, or its part in a column: every choice in it is as tall as the whole line, also over «ace». */
  private class Row(val first: Int, val last: Int, val top: Float, val bottom: Float)

  val text: String get() = layout.text
  private val rows: List<Row> = buildList {
    var row: Row? = null
    var last: Rect? = null
    var broken = false
    for (i in text.indices) {
      if (text[i] == '\n') broken = true
      val box = layout.box(i)?.takeIf { it.left.isFinite() && it.top.isFinite() && it.right.isFinite() && it.bottom.isFinite() } ?: continue
      val line = row
      val before = last
      row = if (line != null && before != null && line.goesOn(before, box, broken)) Row(line.first, i, minOf(line.top, box.top), maxOf(line.bottom, box.bottom)) else {
        line?.let(::add)
        Row(i, i, box.top, box.bottom)
      }
      last = box
      broken = false
    }
    row?.let(::add)
  }

  /** [next] is on this line, just after [last]: to its right, or to its left in Arabic. A comma or an underscore stand below the
   * letters, and are on their line all the same if nothing has broken it. */
  private fun Row.goesOn(last: Rect, next: Rect, broken: Boolean): Boolean {
    val high = maxOf(bottom - top, next.height)
    val away = if (next.left >= last.left) next.left - last.right else last.left - next.right
    if (away > high * 3) return false
    val apart = maxOf(next.top - bottom, top - next.bottom)
    return if (broken) -apart >= minOf(bottom - top, next.height) / 2 else apart <= high * .35f
  }

  /** The word under the finger, or nothing: a finger on the margin does not choose the nearest line. */
  fun wordAt(x: Float, y: Float, reachX: Float, reachY: Float): IntRange? {
    var best = -1
    var distance = Float.MAX_VALUE
    for (i in text.indices) {
      val box = layout.box(i) ?: continue
      if (text[i].isWhitespace()) continue
      val dx = maxOf(box.left - x, x - box.right, 0f)
      val dy = maxOf(box.top - y, y - box.bottom, 0f)
      if (dx > reachX || dy > reachY) continue
      val d = dx / reachX + dy / reachY * 2
      if (d < distance) {
        distance = d
        best = i
      }
    }
    return if (best < 0) null else word(best)
  }

  /** The character nearest to the finger wherever it is, the line first. */
  fun near(x: Float, y: Float): Int = layout.charAt(x, y, Float.MAX_VALUE)

  /** The end of a line inside a word: the sign which PDFium puts there, or the hyphen as it is printed. */
  private fun divided(at: Int): Boolean {
    val sign = text.getOrNull(at) ?: return false
    if (PrintedText.isDivision(sign)) return true
    if (sign != '-' || text.getOrNull(at - 1)?.isLetter() != true || text.getOrNull(at + 1)?.let { it == '\r' || it == '\n' } != true) return false
    return text.getOrNull(after(at))?.isLowerCase() == true
  }
  private fun after(at: Int): Int { var i = at + 1; while (text.getOrNull(i)?.isWhitespace() == true) i++; return i }
  private fun before(at: Int): Int { var i = at - 1; while (text.getOrNull(i)?.isWhitespace() == true) i--; return i }

  /** With the two halves of a word divided at the end of a line, and never half of a character. */
  fun word(index: Int): IntRange {
    var (start, end) = if (divided(index)) index to index else layout.wordAt(index).let { it.first to it.last }
    // The sign is one end of what has been taken, or stands just outside of it.
    while (true) {
      val sign = if (divided(end)) end else end + 1
      val next = after(sign)
      if (!divided(sign) || text.getOrNull(next)?.isLetter() != true) break
      end = layout.wordAt(next).last
    }
    while (true) {
      val sign = if (divided(start)) start else before(start)
      if (!divided(sign) || text.getOrNull(sign - 1)?.isLetter() != true) break
      start = layout.wordAt(sign - 1).first
    }
    return whole(start..end)
  }

  private fun whole(range: IntRange): IntRange {
    val start = if (text.getOrNull(range.first)?.isLowSurrogate() == true && range.first > 0) range.first - 1 else range.first
    val end = if (text.getOrNull(range.last)?.isHighSurrogate() == true && range.last < text.lastIndex) range.last + 1 else range.last
    return start..end
  }

  /** From one character to the other, whichever comes first. */
  fun between(a: Int, b: Int): IntRange = whole(minOf(a, b)..maxOf(a, b))

  /** What a page has to be read: all of it. */
  val everything: IntRange? get() {
    val first = text.indices.firstOrNull { !text[it].isWhitespace() } ?: return null
    return first..text.indices.last { !text[it].isWhitespace() }
  }

  fun copy(range: IntRange): String = PrintedText.unwrap(layout.textOf(range))

  /** Where [range] is, a line at a time, in fractions of the page and with some air above and below. */
  fun lines(range: IntRange): List<Rect> = rows.mapNotNull { row ->
    if (row.last < range.first || row.first > range.last) return@mapNotNull null
    var left = Float.MAX_VALUE
    var right = -Float.MAX_VALUE
    for (i in maxOf(row.first, range.first)..minOf(row.last, range.last)) {
      val box = layout.box(i) ?: continue
      if (text[i].isWhitespace() && (i == range.first || i == range.last || i == row.first || i == row.last)) continue
      left = minOf(left, box.left)
      right = maxOf(right, box.right)
    }
    val air = (row.bottom - row.top) * .12f
    if (right > left) Rect(left.coerceIn(0f, 1f), (row.top - air).coerceIn(0f, 1f), right.coerceIn(0f, 1f), (row.bottom + air).coerceIn(0f, 1f)) else null
  }

  fun linesOn(page: NotePage, range: IntRange): List<PrintedLine> = lines(range).map {
    PrintedLine(it.left * page.width, it.top * page.height, it.right * page.width, it.bottom * page.height)
  }
}

/** How the sheet reads the words of its [note]. The answer is for the finger, which is on the main thread whoever asks. */
internal fun CoroutineScope.printedReader(pdf: NotebookPdfReader, note: () -> NotebookDocument): (NotePage, (PrintedWords?) -> Unit) -> Job =
  { page, done ->
    launch(Dispatchers.Main) {
      done(try { pdf.words(note(), page.id) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null })
    }
  }

/** The two ends of a choice, to make it longer or shorter. */
internal enum class ChoiceEnd { START, FINISH }

/**
 * The words chosen on a page of a PDF: a finger which stays on a word takes it, goes on to take the ones after, and the two ends can be
 * moved. It belongs to the sheet and not to the note, as [PdfNavigation]; what is done with it is in the capsule below.
 */
internal class PrintedChoice(private val sheet: NotebookSheet) {
  class Chosen(val pageId: String, val words: PrintedWords, val range: IntRange) {
    val text get() = words.copy(range)
  }

  /** What the capsule acts on: it changes when the finger lifts, not at every letter it passes over. */
  var chosen by mutableStateOf<Chosen?>(null)
    private set
  private var pageId = ""
  private var words: PrintedWords? = null
  private var range: IntRange? = null
  private var lines = emptyList<Rect>()
  private var request: Job? = null
  /** The word it began from, which stays chosen while the finger goes back over it. */
  private var origin: IntRange? = null
  private var end: ChoiceEnd? = null
  private var gripX = 0.0
  private var gripY = 0.0
  private val wash = Paint(Paint.ANTI_ALIAS_FLAG)
  private val drop = Path()

  val active get() = range != null
  /** A finger is moving one of its ends, or has not yet left the word it chose. */
  val moving get() = origin != null || end != null

  /** Reads the words of [page] and takes the one at [at], if when they arrive it is still [wanted]. [held] says whether the finger is
   * still there, and goes on to take the words after it. */
  fun press(page: NotePage, at: SheetPoint, wanted: () -> Boolean, activate: (Int) -> Unit, held: () -> Boolean) {
    val read = sheet.readPrinted ?: return
    if (page.pdf == null) return
    request?.cancel()
    request = read(page) { found ->
      request = null
      val now = sheet.pages.indexOfFirst { it.id == page.id }
      if (found == null || now < 0 || sheet.pages[now].pdf != found.source || !wanted()) return@read
      val reach = sheet.resources.displayMetrics.density * REACH_DP / sheet.pageScale(sheet.strip.slot(now))
      val word = found.wordAt((at.x / page.width).toFloat(), (at.y / page.height).toFloat(), (reach / page.width).toFloat(), (reach / page.height).toFloat())
        ?: return@read
      if (now != sheet.activeIndex) activate(now)
      if (sheet.page.id != page.id) return@read
      sheet.clearSelection()
      val on = held()
      sheet.editor.finishEditing()
      pageId = page.id
      words = found
      origin = word.takeIf { on }
      take(word)
      if (!on) settle()
    }
  }

  /** The finger has moved away before the words arrived, or it is another gesture. */
  fun forget() {
    request?.cancel()
    request = null
  }

  private fun take(next: IntRange) {
    if (next == range) return
    range = next
    lines = words?.lines(next).orEmpty()
    sheet.invalidate()
  }

  private fun settle() {
    val all = words ?: return
    chosen = range?.let { Chosen(pageId, all, it) }
  }

  fun everything() {
    take(words?.everything ?: return)
    settle()
  }

  /** The end which a touch at [point] takes, the nearest within a finger. */
  fun endAt(point: ScreenPoint): ChoiceEnd? {
    if (!active) return null
    val reach = sheet.resources.displayMetrics.density * 24.0
    return ChoiceEnd.entries.map { it to (knob(it) ?: return null) }
      .map { (end, at) -> end to hypot(at.x - point.x, at.y - point.y) }
      .filter { it.second <= reach }.minByOrNull { it.second }?.first
  }

  fun hold(end: ChoiceEnd, point: ScreenPoint) {
    val at = edge(end) ?: return
    this.end = end
    // The finger is below the words it moves over: they stay in sight.
    gripX = at.x - point.x
    gripY = at.y - point.y
  }

  fun drag(point: ScreenPoint) {
    val all = words ?: return
    val now = range ?: return
    val from = origin
    val held = end
    val screen = if (held != null) ScreenPoint(point.x + gripX, point.y + gripY) else point
    val at = sheet.screenToPage(screen)
    val index = all.near((at.x / sheet.page.width).toFloat(), (at.y / sheet.page.height).toFloat())
    if (index < 0) return
    if (from != null) {
      val word = all.word(index)
      take(minOf(from.first, word.first)..maxOf(from.last, word.last))
    } else if (held != null) {
      // Past the other end, it becomes that one.
      val fixed = if (held == ChoiceEnd.START) now.last else now.first
      take(all.between(fixed, index))
      end = if (index < fixed) ChoiceEnd.START else if (index > fixed) ChoiceEnd.FINISH else held
    }
  }

  fun release() {
    if (!moving) return
    origin = null
    end = null
    settle()
    sheet.invalidate()
  }

  fun clear() {
    forget()
    origin = null
    end = null
    chosen = null
    if (range == null) return
    range = null
    words = null
    lines = emptyList()
    sheet.invalidate()
  }

  /** The middle of the line at one end, on the screen: what [drag] looks for. */
  private fun edge(end: ChoiceEnd): ScreenPoint? {
    val line = (if (end == ChoiceEnd.START) lines.firstOrNull() else lines.lastOrNull()) ?: return null
    val x = if (end == ChoiceEnd.START) line.left else line.right
    return sheet.pageToScreen(SheetPoint(x * sheet.page.width.toDouble(), line.center.y * sheet.page.height.toDouble()))
  }

  /** The drop hanging from the line, outside the words. */
  private fun knob(end: ChoiceEnd): ScreenPoint? {
    val line = (if (end == ChoiceEnd.START) lines.firstOrNull() else lines.lastOrNull()) ?: return null
    val x = if (end == ChoiceEnd.START) line.left else line.right
    val at = sheet.pageToScreen(SheetPoint(x * sheet.page.width.toDouble(), line.bottom * sheet.page.height.toDouble()))
    val r = sheet.resources.displayMetrics.density * KNOB_DP
    return ScreenPoint(if (end == ChoiceEnd.START) at.x - r else at.x + r, at.y + r)
  }

  fun draw(canvas: Canvas, matrix: Matrix) {
    if (lines.isEmpty()) return
    wash.color = sheet.sheetAccent(false)
    wash.alpha = 70
    val w = sheet.page.width
    val h = sheet.page.height
    canvas.withMatrix(matrix) { for (line in lines) drawRect(line.left * w, line.top * h, line.right * w, line.bottom * h, wash) }
  }

  fun drawEnds(canvas: Canvas) {
    if (lines.isEmpty() || origin != null) return
    val r = sheet.resources.displayMetrics.density * KNOB_DP
    for (end in ChoiceEnd.entries) {
      val at = knob(end) ?: continue
      val x = at.x.toFloat()
      val y = at.y.toFloat()
      drop.rewind()
      drop.addCircle(x, y, r, Path.Direction.CW)
      // The corner towards the words, as in the text of the system.
      if (end == ChoiceEnd.START) drop.addRect(x, y - r, x + r, y, Path.Direction.CW) else drop.addRect(x - r, y - r, x, y, Path.Direction.CW)
      wash.color = Color.argb(60, 0, 0, 0)
      canvas.withTranslation(y = r * .15f) { drawPath(drop, wash) }
      wash.color = sheet.sheetAccent(false)
      canvas.drawPath(drop, wash)
    }
  }

  private companion object {
    const val REACH_DP = 14f
    const val KNOB_DP = 10f
  }
}
