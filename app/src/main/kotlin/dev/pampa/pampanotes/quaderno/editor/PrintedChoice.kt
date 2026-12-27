package dev.pampa.pampanotes.quaderno.editor

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.icu.text.BreakIterator
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.core.graphics.withMatrix
import androidx.core.graphics.withTranslation
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageTextLayout
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.ink.PrintedLine
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PdfBackground
import dev.pampa.pampanotes.core.quaderno.model.pdfTurns
import dev.pampa.pampanotes.core.quaderno.text.PrintedText
import dev.pampa.pampanotes.quaderno.media.NotebookPdfReader
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The words printed on a page of a PDF, and where each of them is. [aspect] is the width of the page over its height: the places of the
 * letters are fractions of the one and of the other. They are the places which are seen, on a page turned by [turns] quarters. */
internal class PrintedWords(
  val source: PdfBackground, private val layout: FluidPageTextLayout, val aspect: Float = 1f, val turns: Int = 0,
) {
  /** A line of the page, or its part in a column: every choice in it is as tall as the whole line, also over «ace». */
  private class Row(val first: Int, val last: Int, val top: Float, val bottom: Float, val reading: Int)

  /** Some words of a line, where they are seen. In Arabic the first of them is at the right end. [quarters] is how the line leans. */
  class Line(private val flat: Rect, val fromRight: Boolean, private val quarters: Int = 0) {
    val area = flat.turned(quarters)
    val vertical get() = quarters % 2 == 1
    private fun onRight(end: ChoiceEnd) = (end == ChoiceEnd.FINISH) != fromRight
    private fun seen(x: Float, y: Float) = Rect(x, y, x, y).turned(quarters).topLeft
    /** The end of the line, in the middle of its height and below it. */
    fun grip(end: ChoiceEnd) = seen(if (onRight(end)) flat.right else flat.left, flat.center.y)
    fun corner(end: ChoiceEnd) = seen(if (onRight(end)) flat.right else flat.left, flat.bottom)
    /** Which way is outside of the words from that corner. */
    fun outside(end: ChoiceEnd): Offset {
      var way = Offset(if (onRight(end)) 1f else -1f, 1f)
      repeat(quarters) { way = Offset(-way.y, way.x) }
      return way
    }
  }

  val text: String get() = layout.text

  /** The quarters which make the letters around each one go from left to right: see [readings]. */
  private val readings = readings()
  private val boxes = Array(text.length) { layout.box(it)?.turned(readings[it].toInt()) }

  /**
   * In the file of a sheet scanned on its side the letters go up, or down. A line is measured held as it is read, and turned to where it
   * is seen only at the end. Each piece of text between two line ends has its own way, and the end of a divided word is one too: a column
   * of numbers, or a title along the margin, does not say how the other lines go.
   */
  private fun readings(): ByteArray {
    val wide = if (turns % 2 == 0) aspect else 1 / aspect
    val result = ByteArray(text.length)
    val unknown = ArrayList<IntRange>()
    var allX = 0f
    var allY = 0f
    fun way(x: Float, y: Float) = (if (abs(y) > abs(x)) { if (y < 0) 1 else 3 } else if (x < 0) 2 else 0).toByte()
    var start = 0
    while (start < text.length) {
      var end = start
      var divided = false
      while (end < text.length && !divided && text[end] != '\n' && text[end] != '\r') divided = PrintedText.secondHalf(text, end++) >= 0
      var x = 0f
      var y = 0f
      // Two letters side by side say it. When there are none, as in «A B», the ones on the two sides of a space.
      for (spaces in listOf(false, true)) {
        if (x != 0f || y != 0f) break
        var last: Rect? = null
        for (i in start until end) {
          val box = if (text[i].isLetterOrDigit()) layout.box(i) else null
          val before = last
          if (box != null || !spaces) last = box
          if (box == null || before == null) continue
          val sign = when (Character.getDirectionality(text[i])) {
            Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> -1
            else -> 1
          }
          x += (box.center.x - before.center.x) * wide * sign
          y += (box.center.y - before.center.y) * sign
        }
      }
      if (x == 0f && y == 0f) unknown += start until end else {
        result.fill(way(x, y), start, end)
        allX += x
        allY += y
      }
      start = if (divided) end else end + 1
    }
    // A letter alone goes as most of the page does.
    if (unknown.isNotEmpty() && (allX != 0f || allY != 0f)) for (range in unknown) result.fill(way(allX, allY), range.first, range.last + 1)
    return result
  }

  private fun leans(reading: Int) = (turns - reading).mod(4)
  private fun across(reading: Int) = if (leans(reading) % 2 == 0) aspect else 1 / aspect
  /** The same point of the page for lines which are read in each of the four ways. */
  private fun held(x: Float, y: Float) = Array(4) { reading -> Rect(x, y, x, y).turned((4 - leans(reading)) % 4).topLeft }
  private val rows: List<Row> = buildList {
    var row: Row? = null
    var last: Rect? = null
    var broken = false
    for (i in text.indices) {
      if (text[i] == '\n' || text[i] == '\r') broken = true
      val box = boxes[i]?.takeIf { it.left.isFinite() && it.top.isFinite() && it.right.isFinite() && it.bottom.isFinite() } ?: continue
      val line = row
      val before = last
      row = if (!broken && line != null && before != null && line.reading == readings[i].toInt() && line.goesOn(before, box)) {
        Row(line.first, i, minOf(line.top, box.top), maxOf(line.bottom, box.bottom), line.reading)
      } else {
        line?.let(::add)
        Row(i, i, box.top, box.bottom, readings[i].toInt())
      }
      last = box
      // The sign of a divided word is on the line which it ends.
      broken = PrintedText.secondHalf(text, i) >= 0
    }
    row?.let(::add)
  }

  /** [next] is on this line, just after [last]: to its right, or to its left in Arabic. A comma or an underscore stand below the
   * letters, and are on their line all the same. */
  private fun Row.goesOn(last: Rect, next: Rect): Boolean {
    val high = maxOf(bottom - top, next.height)
    val away = if (next.left >= last.left) next.left - last.right else last.left - next.right
    return away * across(reading) <= high * 3 && maxOf(next.top - bottom, top - next.bottom) <= high * .35f
  }

  /** The word under the finger, or nothing: a finger on the margin does not choose the nearest line. */
  fun wordAt(seenX: Float, seenY: Float, wide: Float, high: Float): IntRange? {
    val held = held(seenX, seenY)
    var best = -1
    var distance = Float.MAX_VALUE
    for (i in text.indices) {
      val box = boxes[i] ?: continue
      if (text[i].isWhitespace()) continue
      val reading = readings[i].toInt()
      val (x, y) = held[reading]
      val upright = leans(reading) % 2 == 0
      val reachX = if (upright) wide else high
      val reachY = if (upright) high else wide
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
  fun near(seenX: Float, seenY: Float): Int {
    val held = held(seenX, seenY)
    var best = -1
    var distance = Float.MAX_VALUE
    for (i in boxes.indices) {
      val box = boxes[i] ?: continue
      val (x, y) = held[readings[i].toInt()]
      val d = maxOf(box.left - x, x - box.right, 0f) + maxOf(box.top - y, y - box.bottom, 0f) * 2
      if (d < distance) {
        distance = d
        best = i
      }
      if (d == 0f) break
    }
    return best
  }

  /** Letters, digits, and what can stand between them: an apostrophe, a hyphen, an accent of its own. */
  private fun plainWord(index: Int): IntRange {
    // An accent belongs to a letter: the one after a picture only says how to draw it.
    fun letter(at: Int): Boolean { var i = at; while (i > 0 && PrintedText.isAccent(text[i])) i--; return text[i].isLetterOrDigit() }
    fun part(i: Int) = i in text.indices && (text[i] in "'’-_" || letter(i))
    fun edge(i: Int) = letter(i)
    if (!part(index)) return index..index
    var start = index
    var end = index
    while (part(start - 1)) start--
    while (part(end + 1)) end++
    while (end > start && !edge(end)) end--
    while (start < end && !edge(start)) start++
    return start..end
  }

  /** With the two halves of a word divided at the end of a line, and never half of a character. */
  fun word(index: Int): IntRange {
    fun divided(at: Int) = PrintedText.secondHalf(text, at) >= 0
    fun before(at: Int): Int { var i = at - 1; while (text.getOrNull(i)?.isWhitespace() == true) i--; return i }
    var (start, end) = if (divided(index)) index to index else plainWord(index).let { it.first to it.last }
    // The sign is one end of what has been taken, or stands just outside of it.
    while (true) {
      val next = PrintedText.secondHalf(text, if (divided(end)) end else end + 1)
      if (next < 0) break
      end = plainWord(next).last
    }
    while (true) {
      val sign = if (divided(start)) start else before(start)
      if (!divided(sign)) break
      start = minOf(plainWord(sign - 1).first, sign - 1)
    }
    return whole(start..end)
  }

  private val letters by lazy { BreakIterator.getCharacterInstance(Locale.ROOT).also { it.setText(text) } }

  /** Never half of a letter: neither one of two units, nor «e» without its accent. */
  private fun whole(range: IntRange): IntRange {
    val after = range.last + 1
    val start = if (letters.isBoundary(range.first)) range.first else letters.preceding(range.first)
    val end = if (after >= text.length || letters.isBoundary(after)) after else letters.following(after)
    return start until end
  }

  /** From one character to the other, whichever comes first. */
  fun between(a: Int, b: Int): IntRange = whole(minOf(a, b)..maxOf(a, b))

  /** What a page has to be read: all of it. */
  val everything: IntRange? = text.indices.firstOrNull { !text[it].isWhitespace() }?.let { it..text.indexOfLast { c -> !c.isWhitespace() } }

  fun copy(range: IntRange): String = PrintedText.unwrap(layout.textOf(range))

  /** Where [range] is, a line at a time, in fractions of the page and with some air above and below. */
  fun lines(range: IntRange): List<Line> = rows.mapNotNull { row ->
    if (row.last < range.first || row.first > range.last) return@mapNotNull null
    var left = Float.MAX_VALUE
    var right = -Float.MAX_VALUE
    var begins = 0f
    var ends = 0f
    for (i in maxOf(row.first, range.first)..minOf(row.last, range.last)) {
      val box = boxes[i] ?: continue
      if (text[i].isWhitespace() && (i == range.first || i == range.last || i == row.first || i == row.last)) continue
      if (right < left) begins = box.center.x
      ends = box.center.x
      left = minOf(left, box.left)
      right = maxOf(right, box.right)
    }
    val air = (row.bottom - row.top) * .12f
    if (right <= left) null else Line(Rect(left.coerceIn(0f, 1f), (row.top - air).coerceIn(0f, 1f), right.coerceIn(0f, 1f),
      (row.bottom + air).coerceIn(0f, 1f)), fromRight = ends < begins, leans(row.reading))
  }

  /**
   * Some letters of a word which are together on a line. [letters] is where each of them is seen, [area] is as tall as the whole line, and
   * [quarters] is how the line leans. [space]: another word comes after it.
   */
  class Piece(val text: String, val letters: List<Rect>, val area: Rect, val quarters: Int, val fromRight: Boolean, val space: Boolean)

  /** Every word of the page, in the pieces of the lines it is on: a word divided at the end of a line has two of them. */
  fun words(): List<List<Piece>> {
    val line = IntArray(text.length) { -1 }
    rows.forEachIndexed { at, row -> line.fill(at, row.first, row.last + 1) }
    val found = ArrayList<List<Piece>>()
    var at = 0
    while (at < text.length) {
      if (text[at].isApart()) { at++; continue }
      val from = at
      var row = -1
      var divided = false
      var letter = false
      while (at < text.length && !text[at].isApart() && !letter) {
        // Two cells of a table can have nothing between them but the room which separates them.
        if (line[at] >= 0) { if (row >= 0 && line[at] != row && !divided) break; row = line[at] }
        val half = PrintedText.secondHalf(text, at)
        divided = half >= 0 || divided && line[at] < 0
        // In Chinese and in Japanese there are no spaces, and every letter can be looked for.
        letter = alone(at)
        at = if (half >= 0) half else at + Character.charCount(text.codePointAt(at))
        while (at < text.length && (PrintedText.isAccent(text[at]) || text[at] in '\uFE00'..'\uFE0F')) at++
        letter = letter || at < text.length && alone(at)
      }
      pieces(from, at, line, space = !letter || at >= text.length || text[at].isApart()).takeIf { it.isNotEmpty() }?.let(found::add)
    }
    return found
  }

  private fun pieces(from: Int, to: Int, line: IntArray, space: Boolean): List<Piece> {
    val found = ArrayList<Piece>()
    val words = StringBuilder()
    val letters = ArrayList<Rect>()
    var row = -1
    var begins = 0f
    var ends = 0f
    var divided = false
    fun close(last: Boolean) {
      if (row >= 0 && letters.isNotEmpty() && words.isNotEmpty()) {
        val on = rows[row]
        val quarters = leans(on.reading)
        val flat = Rect(letters.minOf { it.left }, on.top, letters.maxOf { it.right }, on.bottom)
        found += Piece(words.toString(), letters.map { it.turned(quarters) }, flat.turned(quarters), quarters,
          if (letters.size == 1) words[0].isFromRight() else ends < begins, space = last && space)
      }
      words.setLength(0)
      letters.clear()
    }
    for (i in from until to) {
      val c = text[i]
      if (PrintedText.isSign(c)) { divided = true; continue }
      if (c.isApart()) continue
      val box = boxes[i]?.takeIf { it.left.isFinite() && it.top.isFinite() && it.right.isFinite() && it.bottom.isFinite() }
      // What is outside of the paper has been cut away, and is on its edge without any width.
      if (box != null && (box.width <= 0f || box.height <= 0f)) continue
      if (box != null && line[i] >= 0 && line[i] != row) {
        // The hyphen of a divided word is seen at the end of its line, and not in the middle of one.
        val before = rows.getOrNull(row)
        if (divided && before != null && box.center.y !in before.top..before.bottom) words.append('-')
        close(last = false)
        row = line[i]
      }
      divided = false
      if (box != null) {
        if (letters.isEmpty()) begins = box.center.x
        ends = box.center.x
        letters += box
      }
      // The two letters which some fonts print as one: whoever looks for them writes both.
      if (c in '\uFB00'..'\uFB06') words.append(Normalizer.normalize(c.toString(), Normalizer.Form.NFKC)) else words.append(c)
    }
    close(last = true)
    return found
  }

  private fun Char.isFromRight() = Character.getDirectionality(this).let {
    it == Character.DIRECTIONALITY_RIGHT_TO_LEFT || it == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC
  }
  private fun Char.isApart() = isWhitespace() || Character.isSpaceChar(this) || isISOControl() && !PrintedText.isSign(this)
  private fun alone(at: Int) = when (Character.UnicodeScript.of(text.codePointAt(at))) {
    Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> true
    else -> false
  }

  fun linesOn(page: NotePage, range: IntRange): List<PrintedLine> = lines(range).map { line ->
    with(line.area) { PrintedLine(left * page.width, top * page.height, right * page.width, bottom * page.height, line.vertical) }
  }
}

/** How the sheet reads the words of its [note]. The answer is for the finger, which is on the main thread whoever asks. */
internal fun CoroutineScope.printedReader(pdf: NotebookPdfReader, note: () -> NotebookDocument): (NotePage, (PrintedWords?) -> Unit) -> Job =
  { page, done ->
    launch(Dispatchers.Main) {
      done(try { pdf.words(note(), page.id) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null })
    }
  }

/** The words chosen in the note on the side, for who receives the keys: the note in which one writes. */
internal class BesideWords {
  var printed by mutableStateOf<PrintedChoice?>(null)
  var copy: () -> Unit = {}
  val active get() = printed?.chosen != null
  fun clear() { printed?.clear() }

  /** The two sheets, when both show the same note. */
  var writing: NotebookSheet? = null
  var reading: NotebookSheet? = null
  /** Ends what is being done in the editor, as before any other jump. */
  var leave: () -> Unit = {}

  /** Whoever writes goes where they were looking, and has at the side the place which they leave. */
  fun swapPlaces() {
    val one = writing ?: return
    val other = reading ?: return
    val here = one.placeNow() ?: return
    val there = other.placeNow() ?: return
    // Both or neither: a pen can still be on the glass, and a page which was just added is not at the side yet.
    if (!one.canLookAt(there.first) || !other.canLookAt(here.first)) return
    leave()
    one.lookAt(there)
    other.lookAt(here)
    if (one.pages.size > 1) one.announceForAccessibility(one.context.getString(R.string.qn_page, one.activeIndex + 1, one.pages.size))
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
    val text = words.copy(range)
  }

  /** What the capsule acts on: it changes when the finger lifts, not at every letter it passes over. */
  var chosen by mutableStateOf<Chosen?>(null)
    private set
  private var pageId = ""
  private var words: PrintedWords? = null
  private var range: IntRange? = null
  private var lines = emptyList<PrintedWords.Line>()
  private var request: Job? = null
  /** The word it began from, which stays chosen while the finger goes back over it. */
  private var origin: IntRange? = null
  private var end: ChoiceEnd? = null
  /** As it was before the last movement. Null when that is what has chosen the word. */
  private var before: IntRange? = null
  private var gripX = 0.0
  private var gripY = 0.0
  private val wash = Paint(Paint.ANTI_ALIAS_FLAG)
  private val drop = Path()

  val active get() = range != null
  /** Reads the words of [page] and takes the one at [at], if when they arrive it is still [wanted]. [held] says whether the finger is
   * still there, and goes on to take the words after it. */
  fun press(page: NotePage, at: SheetPoint, wanted: () -> Boolean, activate: (Int) -> Unit, held: () -> Boolean) {
    val read = sheet.readPrinted ?: return
    if (page.pdf == null) return
    request?.cancel()
    val elsewhere = sheet.writesElsewhere()
    val typing = sheet.editor.isFocused
    request = read(page) { found ->
      request = null
      // Who has gone to write the title in the meantime stays there. Who was there has come back to the page with this touch.
      if (found != null && wanted() && (elsewhere || !sheet.writesElsewhere()) && (typing || !sheet.editor.isFocused)) take(page, at, found, activate, held)
    }
  }

  private var prepared = ""

  /** The words of [page] may be asked for in a moment. They are read to the end also if they are not, and once also if it goes wrong. */
  fun prepare(page: NotePage) {
    if (prepared == page.id) return
    prepared = page.id
    sheet.readPrinted?.invoke(page) {}
  }

  private fun take(page: NotePage, at: SheetPoint, found: PrintedWords, activate: (Int) -> Unit, held: () -> Boolean) {
    val now = sheet.pages.indexOfFirst { it.id == page.id }
    if (now < 0 || sheet.pages[now].pdf != found.source || sheet.pages[now].pdfTurns != found.turns) return
    val reach = sheet.resources.displayMetrics.density * REACH_DP / sheet.pageScale(sheet.strip.slot(now))
    val word = found.wordAt((at.x / page.width).toFloat(), (at.y / page.height).toFloat(), (reach / page.width).toFloat(), (reach / page.height).toFloat())
      ?: return
    if (now != sheet.activeIndex) activate(now)
    if (sheet.page.id != page.id) return
    sheet.clearSelection()
    val on = held()
    sheet.editor.finishEditing()
    // So that the keys act on it: but a note on the side does not take them away from where one writes.
    if (sheet.focusForReading && !sheet.isFocused) sheet.requestFocus()
    pageId = page.id
    words = found
    before = null
    origin = word.takeIf { on }
    show(word)
    if (!on) settle()
  }

  /** The finger has moved away before the words arrived, or it is another gesture. */
  fun forget() {
    request?.cancel()
    request = null
  }

  private fun show(next: IntRange) {
    if (next == range) return
    range = next
    lines = words?.lines(next).orEmpty()
    sheet.invalidate()
  }

  private fun settle() {
    val all = words ?: return
    if (chosen?.range != range) chosen = range?.let { Chosen(pageId, all, it) }
  }

  fun everything() {
    show(words?.everything ?: return)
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
    val line = lineAt(end) ?: return
    this.end = end
    before = range
    // The finger is below the words it moves over: they stay in sight.
    val at = onScreen(line.grip(end))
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
      show(minOf(from.first, word.first)..maxOf(from.last, word.last))
    } else if (held != null) {
      // Past the other end, it becomes that one.
      val fixed = if (held == ChoiceEnd.START) now.last else now.first
      show(all.between(fixed, index))
      end = if (index < fixed) ChoiceEnd.START else if (index > fixed) ChoiceEnd.FINISH else held
    }
  }

  /** The finger has lifted: this is the choice. */
  fun release() {
    if (origin == null && end == null) return
    origin = null
    end = null
    settle()
    sheet.invalidate()
  }

  /** The system has taken the contact back, also a little after, because it was a hand: it had chosen nothing, and moved nothing. */
  fun takeBack() {
    val old = before
    origin = null
    end = null
    if (old == null) clear() else if (active) {
      show(old)
      settle()
    }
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

  private fun lineAt(end: ChoiceEnd) = if (end == ChoiceEnd.START) lines.firstOrNull() else lines.lastOrNull()
  private fun onScreen(at: Offset) = sheet.pageToScreen(SheetPoint(at.x * sheet.page.width.toDouble(), at.y * sheet.page.height.toDouble()))

  /** The drop hanging from the line, outside the words. */
  private fun knob(end: ChoiceEnd): ScreenPoint? {
    val line = lineAt(end) ?: return null
    val at = onScreen(line.corner(end))
    val r = sheet.resources.displayMetrics.density * KNOB_DP
    val out = line.outside(end)
    return ScreenPoint(at.x + r * out.x, at.y + r * out.y)
  }

  fun draw(canvas: Canvas, matrix: Matrix) {
    if (lines.isEmpty()) return
    wash.color = sheet.sheetAccent(false)
    wash.alpha = 70
    val w = sheet.page.width
    val h = sheet.page.height
    canvas.withMatrix(matrix) { for (line in lines) with(line.area) { drawRect(left * w, top * h, right * w, bottom * h, wash) } }
  }

  fun drawEnds(canvas: Canvas) {
    if (origin != null) return
    val r = sheet.resources.displayMetrics.density * KNOB_DP
    for (end in ChoiceEnd.entries) {
      val at = knob(end) ?: return
      val x = at.x.toFloat()
      val y = at.y.toFloat()
      drop.rewind()
      drop.addCircle(x, y, r, Path.Direction.CW)
      // The corner towards the words, as in the text of the system.
      val out = lineAt(end)?.outside(end) ?: return
      drop.addRect(minOf(x, x - r * out.x), minOf(y, y - r * out.y), maxOf(x, x - r * out.x), maxOf(y, y - r * out.y), Path.Direction.CW)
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
