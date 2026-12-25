package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.core.quaderno.model.ParagraphSpan
import dev.pampa.pampanotes.core.quaderno.model.ParagraphStyle
import dev.pampa.pampanotes.core.quaderno.model.TextAnchor
import dev.pampa.pampanotes.core.quaderno.model.TextFigure
import dev.pampa.pampanotes.core.quaderno.model.TextSpan
import dev.pampa.pampanotes.core.quaderno.model.TextTable
import kotlin.math.roundToInt

enum class ParagraphAttribute(val read: (ParagraphStyle) -> Any) {
  ALIGNMENT(ParagraphStyle::alignment), INDENT(ParagraphStyle::indent),
  LIST(ParagraphStyle::list), CHECKED(ParagraphStyle::checked),
  SPACING(ParagraphStyle::lineSpacing), QUOTE(ParagraphStyle::quote),
}

private val plain = ParagraphStyle()
private const val INDENT = 42

/** The list which these signs begin, with the space after them. */
fun listOfSigns(signs: String): ParagraphList? = when (signs) {
  "- ", "* ", "• " -> ParagraphList.BULLET
  "1. ", "1) " -> ParagraphList.NUMBERED
  "[] ", "[ ] " -> ParagraphList.CHECKLIST
  else -> null
}

internal fun String.lineStart(at: Int) = lastIndexOf('\n', at - 1) + 1

internal fun PageText.paragraphAt(start: Int): ParagraphSpan? =
  paragraphs.getOrNull(paragraphs.binarySearchBy(start) { it.start })

internal inline fun PageText.forSelection(left: Int, right: Int, visit: (Int, ParagraphSpan?) -> Unit) {
  var offset = value.lineStart(left)
  var index = paragraphs.binarySearchBy(offset) { it.start }.let { if (it >= 0) it else -it - 1 }
  while (true) {
    val span = paragraphs.getOrNull(index)?.takeIf { it.start == offset }
    visit(offset, span)
    if (span != null) index++
    if (left == right) break
    val newline = value.indexOf('\n', offset)
    if (newline < 0 || newline + 1 >= right) break
    offset = newline + 1
  }
}

internal fun PageText.formatParagraphs(left: Int, right: Int, transform: (ParagraphStyle) -> ParagraphStyle): PageText {
  val first = value.lineStart(left)
  val result = buildList {
    for (span in paragraphs) {
      if (span.start >= first) break
      add(span)
    }
    forSelection(left, right) { start, old ->
      val style = transform(old?.style ?: plain)
      if (style != plain) {
        add(if (old != null && style.list == old.style.list) old.copy(style = style) else ParagraphSpan(start, style))
      }
    }
    for (span in paragraphs) if (span.start > first && span.start >= right) add(span)
  }
  return if (result == paragraphs) this else copy(paragraphs = result)
}

internal fun PageText.remapParagraphs(start: Int, end: Int, inserted: String): List<ParagraphSpan> {
  if (paragraphs.isEmpty()) return paragraphs
  val first = value.lineStart(start)
  val last = value.lineStart(end)
  val delta = inserted.length - (end - start)
  val finalBreak = inserted.lastIndexOf('\n')
  if (first == last && finalBreak == -1 && (delta == 0 || paragraphs.last().start <= first)) return paragraphs
  val before = paragraphAt(first)
  val after = paragraphAt(last)
  val keepTail = end == last && (end < value.length || start < end) && (inserted.isEmpty() || finalBreak >= 0)
  return buildList {
    for (span in paragraphs) {
      if (span.start >= first) break
      add(span)
    }
    addChangedParagraphs(first, last, before, after, start, inserted, finalBreak, keepTail)
    for (span in paragraphs) {
      if (span.start > last) add(if (delta == 0) span else span.copy(start = span.start + delta))
    }
  }
}

/** The paragraph at the beginning of a replacement and those introduced by its line breaks. */
internal fun MutableList<ParagraphSpan>.addChangedParagraphs(
  first: Int, last: Int, before: ParagraphSpan?, after: ParagraphSpan?,
  start: Int, inserted: String, finalBreak: Int, keepTail: Boolean,
) {
  when {
    keepTail && start == first && inserted.isEmpty() -> after?.let { add(it.copy(start = first)) }
    keepTail && start == first && first == last && before != null ->
      add(ParagraphSpan(first, before.style.copy(checked = false)))
    before != null -> add(before)
  }
  if (finalBreak >= 0) {
    val next = before?.style?.copy(checked = false)
    for (i in 0..finalBreak) {
      if (inserted[i] != '\n') continue
      val offset = start + i + 1
      if (i == finalBreak && keepTail) {
        after?.let { add(it.copy(start = offset)) }
      } else if (next != null) add(ParagraphSpan(offset, next))
    }
  }
}

data class RenderedParagraph(val span: ParagraphSpan, val end: Int, val number: Int) {
  val start get() = span.start
  val style get() = span.style
  val marker get() = if (span.continuation) "" else when (style.list) {
    ParagraphList.NONE -> ""
    ParagraphList.BULLET -> "•"
    ParagraphList.NUMBERED -> "$number."
    ParagraphList.CHECKLIST -> if (style.checked) "☑" else "☐"
  }

  fun markerWidth(): Int = when (style.list) {
    ParagraphList.NONE -> 0
    ParagraphList.NUMBERED -> INDENT + 18 * (number.toString().length - 1)
    else -> INDENT
  }

  fun leadingMargin(width: Int): Int =
    minOf((width * .4f).roundToInt(), INDENT * style.indent + markerWidth() + if (style.quote) 32 else 0)
}

fun PageText.paragraphsForLayout(): List<RenderedParagraph> {
  if (paragraphs.isEmpty()) return emptyList()
  val counters = IntArray(ParagraphStyle.MAX_INDENT + 1)
  var previousEnd = -1
  return paragraphs.map { span ->
    val level = span.style.indent
    counters.fill(0, if (span.start == previousEnd) level + 1 else 0)
    val number = if (span.style.list == ParagraphList.NUMBERED) {
      if (counters[level] == 0) span.numberStart else (counters[level] + 1).coerceAtLeast(counters[level])
    } else 0
    counters[level] = number
    val newline = value.indexOf('\n', span.start)
    previousEnd = if (newline == -1) value.length else newline + 1
    RenderedParagraph(span, previousEnd, number)
  }
}

/**
 * The pieces of this text between the [cuts], as many times [slice] would give them, in one pass: a text can be on hundreds of pages. A
 * line which only has the sign of its list goes with what follows it.
 */
internal fun PageText.cutIn(cuts: List<Int>): List<PageText> {
  val ends = cuts + value.length
  val lines = paragraphsForLayout()
  var line = 0
  var span = 0
  var anchor = 0
  var figure = 0
  var table = 0
  // Links with the voice can be one inside of the other: the ones which are still open go on in the next piece.
  var open = emptyList<TextAnchor>()
  var from = 0
  return ends.mapIndexed { n, to ->
    val last = n == ends.lastIndex
    val seen = BooleanArray(ParagraphStyle.MAX_INDENT + 1)
    val paragraphs = ArrayList<ParagraphSpan>()
    // The one in the middle of which this piece begins, if it does.
    val middle = lines.getOrNull(line - 1)?.takeIf { it.start < from && from < it.end && value[from - 1] != '\n' }
    fun put(it: RenderedParagraph) {
      val depth = it.style.indent
      val seed = if (seen[depth] || it.number == 0) it.span.numberStart else it.number
      seen[depth] = true
      val rtl = if (it.start >= from) it.span.rtl else (it.span.rtl ?: value.isRtlParagraph(it.start, it.end)).takeIf { way -> way != value.isRtlParagraph(from, minOf(to, it.end)) }
      paragraphs += it.span.copy(start = maxOf(0, it.start - from), rtl = rtl, numberStart = seed,
        continuation = it.span.continuation || it.start < from && it.style.list != ParagraphList.NONE)
    }
    if (from < to || last) middle?.let(::put)
    while (line < lines.size && (lines[line].start < to || last)) put(lines[line++])
    val styles = ArrayList<TextSpan>()
    while (span < spans.size && spans[span].start < to) {
      val it = spans[span]
      if (it.end > from) styles += it.copy(start = maxOf(it.start, from) - from, end = minOf(it.end, to) - from)
      if (it.end <= to) span++ else break
    }
    val fresh = ArrayList(open)
    while (anchor < anchors.size && anchors[anchor].start < to) fresh += anchors[anchor++]
    val links = fresh.filter { it.end > from }.map { it.copy(start = maxOf(it.start, from) - from, end = minOf(it.end, to) - from) }
    open = fresh.filter { it.end > to }
    val photos = ArrayList<TextFigure>()
    while (figure < figures.size && figures[figure].offset < to) photos += figures[figure++].let { it.copy(offset = it.offset - from) }
    val grids = ArrayList<TextTable>()
    while (table < tables.size && tables[table].offset < to) grids += tables[table++].let { it.copy(offset = it.offset - from) }
    val piece = if (from == to && !last) PageText() else PageText(value.substring(from, to), styles, links.filter { it.start < it.end }, paragraphs, photos, grids)
    from = to
    piece
  }
}

/** How far each list has come at the end of this text: the next line counts from here. */
internal fun PageText.countersAtEnd(): List<Int> {
  val counters = IntArray(ParagraphStyle.MAX_INDENT + 1)
  var previousEnd = -1
  for (line in paragraphsForLayout()) {
    counters.fill(0, if (line.start == previousEnd) line.style.indent + 1 else 0)
    counters[line.style.indent] = line.number
    previousEnd = line.end
  }
  if (previousEnd != value.length) counters.fill(0)
  return counters.asList()
}

fun String.isRtlParagraph(start: Int, end: Int): Boolean {
  var at = start
  while (at < end) {
    val code = Character.codePointAt(this, at)
    when (Character.getDirectionality(code)) {
      Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return false
      Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return true
    }
    at += Character.charCount(code)
  }
  return false
}

fun PageText.slice(start: Int, end: Int): PageText = slice(start, end, wholeParagraphsOnly = false)

/** A copied fragment inside a sentence must not change its destination list.
 * Skip partial paragraphs before computing the initial numbers for each depth. */
fun PageText.clipboardSlice(start: Int, end: Int): PageText {
  val clip = slice(start, end, wholeParagraphsOnly = true)
  if (clip.tables.isEmpty() && clip.paragraphs.isEmpty() && (paragraphs.isEmpty() || '\n' !in clip.value)) return clip
  // Only the two edges can be partial. Explicitly mark an ordinary complete
  // edge so that it does not inherit the adjacent list at the destination.
  val lines = clip.paragraphs
  val last = clip.value.lastIndexOf('\n') + 1
  val firstIsPlain = (start == 0 || value[start - 1] == '\n') && lines.firstOrNull()?.start != 0
  val lastIsPlain = last > 0 && last < clip.value.length && lines.lastOrNull()?.start != last &&
    (end == value.length || value[end] == '\n')
  if (!firstIsPlain && !lastIsPlain) return clip
  return clip.copy(paragraphs = buildList {
    if (firstIsPlain) add(ParagraphSpan(0, plain))
    addAll(lines)
    if (lastIsPlain) add(ParagraphSpan(last, plain))
  })
}

private fun PageText.slice(start: Int, end: Int, wholeParagraphsOnly: Boolean): PageText {
  require(start in 0..end && end <= value.length)
  require(value.getOrNull(start)?.isLowSurrogate() != true && value.getOrNull(end)?.isLowSurrogate() != true)
  if (start == end) return PageText()
  if (start == 0 && end == value.length) return this
  val lines = buildList {
    val first = value.lineStart(start)
    val seen = BooleanArray(ParagraphStyle.MAX_INDENT + 1)
    for (line in paragraphsForLayout()) {
      if (line.start < first) continue
      if (line.start >= end && end != value.length) break
      if (wholeParagraphsOnly && (line.start < start || line.end > end && value.getOrNull(end) != '\n')) continue
      val depth = line.style.indent
      val seed = if (seen[depth] || line.number == 0) line.span.numberStart else line.number
      seen[depth] = true
      val rtl = if (line.start >= start) line.span.rtl else {
        val direction = line.span.rtl ?: value.isRtlParagraph(line.start, line.end)
        direction.takeIf { it != value.isRtlParagraph(start, minOf(end, line.end)) }
      }
      add(line.span.copy(
        rtl = rtl,
        start = (line.start - start).coerceAtLeast(0),
        continuation = line.span.continuation || (line.start < start && line.style.list != ParagraphList.NONE),
        numberStart = seed,
      ))
    }
  }
  fun inRange(a: Int, b: Int) = a < end && b > start
  return PageText(
    value.substring(start, end),
    spans.filter { inRange(it.start, it.end) }.map {
      it.copy(start = maxOf(0, it.start - start), end = minOf(end, it.end) - start)
    },
    anchors.filter { inRange(it.start, it.end) }.map {
      it.copy(start = maxOf(0, it.start - start), end = minOf(end, it.end) - start)
    },
    lines,
    figures.filter { it.offset in start until end }.map { it.copy(offset = it.offset - start) },
    tables.filter { it.offset in start until end }.map { it.copy(offset = it.offset - start) },
  )
}
