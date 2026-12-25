package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageFormat
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import dev.pampa.pampanotes.core.quaderno.model.PageOrientation
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.core.quaderno.model.ParagraphSpan
import dev.pampa.pampanotes.core.quaderno.model.ParagraphStyle
import dev.pampa.pampanotes.core.quaderno.model.TextAnchor
import dev.pampa.pampanotes.core.quaderno.model.TextFigure
import dev.pampa.pampanotes.core.quaderno.model.TextSpan
import dev.pampa.pampanotes.core.quaderno.model.TextTable
import dev.pampa.pampanotes.core.quaderno.model.isBookmarked
import dev.pampa.pampanotes.core.quaderno.model.pageSize
import dev.pampa.pampanotes.core.quaderno.model.sameRuling
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive

/**
 * D78 · The text of a page is the rest of the text of the page [from], as long as that one is right before it: a page
 * which has been moved is on its own. One after the other the two texts are the whole one, letter by letter. [own]: the
 * page was born for this text, and goes away when the text does not need it any more.
 */
internal data class TextJoint(val from: String, val own: Boolean) {
  companion object {
    const val ATTRIBUTE = "text.flow"

    fun read(value: String): TextJoint? {
      val parts = value.split(' ', limit = 2)
      if (parts.size != 2 || parts[0] !in setOf("own", "page")) return null
      return TextJoint(parts[1].takeIf(NotebookDocument::validId) ?: return null, parts[0] == "own")
    }
  }

  fun write() = "${if (own) "own" else "page"} $from"
}

internal val NotePage.textJoint: TextJoint? get() = attributes[TextJoint.ATTRIBUTE]?.let(TextJoint::read)

/** Null when it cannot be written: there is no place for one more attribute, or there is one which this version does not know. */
internal fun NotePage.withTextJoint(joint: TextJoint?): NotePage? {
  val old = attributes[TextJoint.ATTRIBUTE]
  if (old != null && textJoint == null) return this.takeIf { joint == null }
  if (joint == textJoint) return this
  val next = LinkedHashMap(attributes)
  if (joint == null) next.remove(TextJoint.ATTRIBUTE) else next[TextJoint.ATTRIBUTE] = joint.write()
  return if (next.size > NotebookDocument.MAX_PAGE_ATTRIBUTES) null else copy(attributes = next)
}

/** The text of this page is the rest of the text of [previous], which is right before it. */
fun NotePage.continuesText(previous: NotePage): Boolean = textJoint?.from == previous.id

/** All the pages of [old] with other names: a text goes through them as before, and one whose pages have gone apart is still known as one. */
internal fun List<NotePage>.linkedAs(old: List<NotePage>): List<NotePage> {
  val names = old.indices.associate { old[it].id to this[it].id }
  return mapIndexed { i, page ->
    val joint = old[i].textJoint
    page.withTextJoint(joint?.copy(from = names[joint.from] ?: joint.from)) ?: page
  }
}

/** Only some of the pages, taken from [among]: a text goes through the ones which were one after the other, and the others are on their own. */
internal fun List<NotePage>.linkedAs(old: List<NotePage>, among: List<NotePage>): List<NotePage> {
  val places = among.withIndex().associate { it.value.id to it.index }
  return mapIndexed { i, page ->
    val joined = i > 0 && old[i].continuesText(old[i - 1]) && places[old[i].id] == places[old[i - 1].id]?.plus(1)
    page.withTextJoint(if (joined) old[i].textJoint?.copy(from = this[i - 1].id) else null) ?: page
  }
}

/** The text of the page before goes on here, on paper as wide as that: the lines of one page have room on the other. */
internal fun NotePage.flowsFrom(previous: NotePage) = continuesText(previous) && width == previous.width

/** Which page of the file it comes from this one is. Only for the notes in which something was said about their pages. */
private const val SOURCE_PAGE = "source.page"

internal fun NotePage.withSourcePage(number: Int): NotePage =
  if (attributes.size >= NotebookDocument.MAX_PAGE_ATTRIBUTES) this else copy(attributes = attributes + (SOURCE_PAGE to number.toString()))

/** A copy is not the page of the file any more: that one is where it was, or is not there. */
internal fun NotePage.withoutSourcePage(): NotePage = if (SOURCE_PAGE in attributes) copy(attributes = attributes - SOURCE_PAGE) else this

/** Where that page is now, wherever it has been moved and whatever is before it. Null when it is not there any more. */
fun NotebookDocument.placeOfSourcePage(number: Int): Int? {
  // In a note which came in before pages said it, they can only be counted: the ones which were born for the text are not of the file.
  if (pages.none { SOURCE_PAGE in it.attributes }) return pages.indices.filter { pages[it].textJoint?.own != true }.getOrNull(number)
  return pages.indexOfFirst { it.attributes[SOURCE_PAGE] == number.toString() }.takeIf { it >= 0 }
}

/** One text goes through both these pages. */
fun NotebookDocument.sameText(one: String, other: String): Boolean {
  val ends = listOf(pages.indexOfFirst { it.id == one }, pages.indexOfFirst { it.id == other }).sorted()
  return ends[0] >= 0 && (ends[0] + 1..ends[1]).all { pages[it].continuesText(pages[it - 1]) }
}

/** Where who writes is: a page, and the two ends of what is selected in it. */
data class TextCaret(val page: String, val start: Int, val end: Int)

data class FlowedText(val pages: List<NotePage>, val caret: TextCaret?)

internal class TextCut(val head: PageText, val tail: PageText)

private val PageText.nothing get() = value.isEmpty() && paragraphs.isEmpty()

/** The return at [offset] has a photo or a table under it. */
internal fun PageText.blockAt(offset: Int) = figures.any { it.offset == offset } || tables.any { it.offset == offset }

/**
 * The first [offset] characters, and the others. The return between two lines stays at the end of the first part, with
 * its look and its minute: below it there is nothing to see.
 */
internal fun PageText.cutAt(offset: Int): TextCut {
  val length = value.length
  val tail = if (offset < length) slice(offset, length) else {
    // The last line can have only the sign of its list.
    val item = paragraphsForLayout().lastOrNull()?.takeIf { it.start == length }
    PageText(paragraphs = listOfNotNull(item?.span?.copy(start = 0, numberStart = item.number.coerceAtLeast(1))))
  }
  val head = slice(0, offset)
  val last = head.paragraphs.lastOrNull()
  return TextCut(if (last != null && last.start == offset && offset > 0) head.copy(paragraphs = head.paragraphs.dropLast(1)) else head, tail)
}

/** The opposite of [cutAt]. Of a paragraph which was cut in two the first part says how it is. */
internal fun PageText.joined(tail: PageText): PageText {
  if (tail.nothing) return this
  if (nothing) return tail
  val whole = listOf(this, tail).joined()
  return whole.copy(paragraphs = whole.paragraphs.withoutUselessNumbers(value.length, whole.value))
}

/** All of these texts in one go, as [joined] does with two. An item which was cut from its list still says its number. */
internal fun List<PageText>.joined(): PageText {
  filterNot { it.nothing }.let { if (it.size < 2) return it.firstOrNull() ?: PageText() }
  val value = StringBuilder(sumOf { it.value.length })
  val spans = ArrayList<TextSpan>()
  val anchors = ArrayList<TextAnchor>()
  val paragraphs = ArrayList<ParagraphSpan>()
  val figures = ArrayList<TextFigure>()
  val tables = ArrayList<TextTable>()
  // The links with the voice which reach the end of what is here.
  var open = emptyList<Int>()
  for (text in this) {
    if (text.nothing) continue
    val at = value.length
    val sameLine = at > 0 && value[at - 1] != '\n'
    for (span in text.spans) {
      val last = spans.lastOrNull()
      if (span.start == 0 && last != null && last.end == at && last.style == span.style) spans[spans.lastIndex] = last.copy(end = at + span.end)
      else spans += span.copy(start = at + span.start, end = at + span.end)
    }
    // The pieces of the ones which were cut are in the same order on both sides, also when they are about the same minute.
    val cut = open.groupByTo(hashMapOf()) { anchors[it].audio }.mapValues { ArrayDeque(it.value) }
    val end = at + text.value.length
    val next = if (end == at) open.toMutableList() else mutableListOf()
    for (anchor in text.anchors) {
      val before = if (anchor.start == 0) cut[anchor.audio]?.removeFirstOrNull() else null
      if (before != null) anchors[before] = anchors[before].copy(end = at + anchor.end)
      else anchors += anchor.copy(start = at + anchor.start, end = at + anchor.end)
      if (at + anchor.end == end) next += before ?: anchors.lastIndex
    }
    open = next.sorted()
    val below = text.paragraphs.filter { !sameLine || it.start > 0 }
    if (below.firstOrNull()?.start == 0) while (paragraphs.lastOrNull()?.start == at) paragraphs.removeAt(paragraphs.lastIndex)
    below.mapTo(paragraphs) { it.copy(start = at + it.start) }
    text.figures.mapTo(figures) { it.copy(offset = at + it.offset) }
    text.tables.mapTo(tables) { it.copy(offset = at + it.offset) }
    value.append(text.value)
  }
  return PageText(value.toString(), spans, anchors, paragraphs, figures, tables)
}

/** Cut from its list, an item says its number by itself. Back in the list, it is the list which counts. */
private fun List<ParagraphSpan>.withoutUselessNumbers(from: Int, value: String): List<ParagraphSpan> {
  if (none { it.start >= from && it.numberStart != 1 }) return this
  val counted = map { if (it.start >= from) it.copy(numberStart = 1) else it }
  val asked = PageText(value, paragraphs = this).paragraphsForLayout()
  val alone = PageText(value, paragraphs = counted).paragraphsForLayout()
  return mapIndexed { i, span -> if (asked[i].number == alone[i].number) counted[i] else span }
}

/** There is nothing on it but text. */
private val NotePage.bare get() = strokes.isEmpty() && images.isEmpty() && pdf == null && !isBookmarked

private class FlowingPage(var page: NotePage, var text: PageText, var own: Boolean, val born: Boolean = false) {
  /** The photos which are in the words go where the words go. */
  var following: List<PageImage> = page.photosInWords()
}

private fun NotePage.photosInWords(): List<PageImage> {
  if (text.figures.isEmpty()) return emptyList()
  val ids = text.figures.mapNotNullTo(hashSetOf()) { it.imageId }
  return images.filter { it.id in ids }
}

/** More than one page may hold. No note which was laid out by this app gets there. */
internal fun PageText.canHold(tail: PageText) = listOf(this, tail).canBeOne()

internal fun List<PageText>.canBeOne() = sumOf { it.tables.size } <= TextTable.MAX_TABLES_PER_PAGE &&
  sumOf { it.figures.size } <= 10_000 && sumOf { text -> text.figures.sumOf { it.height.toLong() } } <= 10_000_000L

/**
 * D78 · Lays out again the text which goes through the pages from [from] on: what has no more room goes to the next page,
 * what has room again comes back. [end] is the offset of the first line which does not fit on a page, or null.
 * The next page is one whose text is the rest of this one, one which [adopts] accepts, or a new one like this.
 * The handwriting never moves (D04). [edited]: the only page which has changed since the last time, or null to look at
 * all of them. [end] null puts the whole text on its first page. Null when everything was already where it should be.
 */
internal fun List<NotePage>.flowText(
  from: Int,
  edited: String? = null,
  caret: TextCaret? = null,
  adopts: (here: NotePage, next: NotePage) -> Boolean = { _, _ -> false },
  newPage: (NotePage) -> NotePage? = { null },
  end: ((NotePage, caret: Int?) -> Int?)?,
): FlowedText? {
  if (from !in indices) return null
  val run = ArrayList<FlowingPage>()
  run += this[from].let { FlowingPage(it, it.text, false) }
  var next = from + 1
  while (next < size && if (end == null) this[next].continuesText(this[next - 1]) else this[next].flowsFrom(this[next - 1])) {
    val page = this[next++]
    run += FlowingPage(page, page.text, page.textJoint!!.own)
  }
  var room = NotebookDocument.MAX_PAGES - size
  // Each link with the voice which goes through a cut becomes two of them.
  var links = run.sumOf { it.text.anchors.size.toLong() + it.text.spans.size }
  val most = links + MORE_LINKS
  var sure = if (edited == null) Int.MAX_VALUE else run.indexOfFirst { it.page.id == edited }.coerceAtLeast(0)
  var at = run.indexOfFirst { it.page.id == caret?.page }
  var start = caret?.start ?: 0
  var stop = caret?.end ?: 0
  var i = 0
  while (i < run.size) {
    val here = run[i]
    val textBefore = here.text
    fun full() = end?.invoke(here.page.copy(text = here.text), maxOf(start, stop).takeIf { at == i })
    var cut = full()
    var taken = i + 1
    while (cut == null && taken < run.size) {
      val below = run[taken]
      if (!here.text.canHold(below.text)) break
      val caretComes = at == taken
      if (caretComes) {
        start += here.text.value.length
        stop += here.text.value.length
        at = i
      }
      if (!below.text.nothing) {
        here.text = here.text.joined(below.text)
        here.following += below.following
        below.text = PageText()
        below.following = emptyList()
        cut = full()
      } else if (caretComes) cut = full()
      taken++
    }
    if (cut == null) break
    if (cut == 0 && textBefore.nothing && i + 1 < run.size) {
      // What comes back begins with a photo or a table which has room below, and not here: it stays there.
      val below = run[i + 1]
      below.text = here.text
      below.following = here.following
      here.text = textBefore
      here.following = emptyList()
      if (at == i) at = i + 1
      i++
      continue
    }
    if (cut == 0 && i > 0 && here.page.height < run[i - 1].page.height) {
      // On the page above it had room: another one as high goes before this one.
      val page = if (room > 0) newPage(run[i - 1].page) else null
      if (page != null) {
        room--
        run.add(i, FlowingPage(page, here.text, own = true, born = true).also { it.following = here.following })
        here.text = PageText()
        here.following = emptyList()
        if (at > i) at++
        if (sure != Int.MAX_VALUE) sure++
        continue
      }
    }
    if (cut == 0) {
      // Its first line alone is taller than the page. It stays, and what comes after it goes on.
      cut = here.text.value.indexOf('\n').let { if (it < 0) here.text.value.length else it + 1 }
      if (cut >= here.text.value.length) break
    }
    if (i + 1 == run.size) {
      // Where it cannot be written that the text goes on, it would never come back.
      val joint = TextJoint(here.page.id, own = false)
      // On a lower page a photo or a table of the text could have no room.
      val adopted = getOrNull(next)?.takeIf {
        it.text.nothing && it.width == here.page.width && it.height >= here.page.height && adopts(here.page, it) && it.withTextJoint(joint) != null
      }
      val page = adopted ?: if (room > 0) newPage(here.page) else null
      if (page == null) break
      if (adopted != null) next++ else room--
      run += FlowingPage(page, PageText(), own = adopted == null, born = adopted == null)
    }
    val below = run[i + 1]
    val parts = here.text.cutAt(cut)
    links += parts.head.anchors.size + parts.head.spans.size + parts.tail.anchors.size + parts.tail.spans.size -
      here.text.anchors.size - here.text.spans.size
    require(links <= most) { "Too many links with the voice for one note" }
    val gone = parts.tail.figures.mapNotNullTo(hashSetOf()) { it.imageId }
    when (at) {
      // A caret on the cut is at the beginning of the line below. What was chosen up to there is above.
      i -> if (minOf(start, stop) >= cut) {
        at = i + 1
        start -= cut
        stop -= cut
      } else if (maxOf(start, stop) > cut) {
        // What was chosen is now on two pages: a key must not take the place of only a part of it.
        at = i + 1
        start = 0
        stop = 0
      }
      i + 1 -> {
        start += parts.tail.value.length
        stop += parts.tail.value.length
      }
    }
    below.text = parts.tail.joined(below.text)
    below.following = here.following.filter { it.id in gone } + below.following
    here.text = parts.head
    here.following = here.following.filter { it.id !in gone }
    // From here on nothing has changed: what follows is already in its place.
    if (i >= sure && here.text == textBefore && !below.born && below.text == below.page.text) break
    i++
  }
  // An empty page which was only there for the text goes with it, but not from under who is writing.
  val kept = run.filterIndexed { n, it -> n == 0 || n == at || !it.own || !it.page.bare || !it.text.nothing }
  val pages = ArrayList<NotePage>(size + 1)
  for (n in 0 until from) pages += this[n]
  for ((n, it) in kept.withIndex()) {
    val before = it.page
    val words = before.photosInWords()
    val images = if (words == it.following) before.images else before.images - words.toSet() + it.following
    val page = if (before.text == it.text && before.images === images) before else before.copy(text = it.text, images = images)
    pages += if (n == 0) page else page.withTextJoint(TextJoint(kept[n - 1].page.id, it.own)) ?: page
  }
  for (n in next until size) pages += this[n]
  val moved = caret?.let {
    if (at < 0) it else run[at].let { page -> TextCaret(page.page.id, start.coerceIn(0, page.text.value.length), stop.coerceIn(0, page.text.value.length)) }
  }
  if (pages.size != size || !indices.all { this[it] === pages[it] || this[it] == pages[it] }) return FlowedText(pages, moved)
  // The words were in their place already, and who writes has only gone below the last line.
  return if (moved != caret) FlowedText(this, moved) else null
}

/** As many as fit in the pages of a long lesson, and far less than what a note cannot keep any more. */
private const val MORE_LINKS = 20_000L

/**
 * [page] was [before], and a list went on from it in the next one, where its items say their number by themselves. They
 * count from what is above now: without the first item of a list the second one is the first. [here] and [before] can also be more pages
 * as one text, from [first] down to [page].
 */
internal fun List<NotePage>.withNumbersBelow(page: Int, before: PageText, here: PageText = this[page].text, first: Int = page): List<NotePage> {
  // Only the lines count, and how they are.
  fun PageText.lines() = PageText(value, paragraphs = paragraphs)
  fun PageText.items(): List<ParagraphSpan> {
    var line = 0
    var at = 0
    return paragraphs.map { span ->
      while (at < span.start) if (value[at++] == '\n') line++
      span.copy(start = line)
    }
  }
  if (getOrNull(page + 1)?.continuesText(this[page]) != true || here.items() == before.items() && here.value.count { it == '\n' } == before.value.count { it == '\n' }) return this
  var pages = this
  // With nothing left here the list goes on from the page above.
  var from = first
  if (here.value.isEmpty()) while (from > 0 && this[from].continuesText(this[from - 1])) { from--; if (this[from].text.value.isNotEmpty()) break }
  val above = (from until first).map { this[it].text.lines() }
  var was = above + before.lines()
  var now = above + here.lines()
  var at = page + 1
  while (pages.getOrNull(at)?.continuesText(pages[at - 1]) == true) {
    val old = pages[at].text.lines()
    var next = old
    if (old.paragraphs.any { it.style.list == ParagraphList.NUMBERED }) {
      fun numbers(above: List<PageText>, tail: PageText): Map<Int, Int> {
        val whole = (above + tail).joined()
        val from = whole.value.length - tail.value.length
        return whole.paragraphsForLayout().filter { it.start >= from }.associate { it.start - from to it.number }
      }
      // What a list says by itself because it was cut from the one above, and not because somebody has asked for it: the count was the same without.
      val free = old.copy(paragraphs = old.paragraphs.map { it.copy(numberStart = 1) })
      val asked = numbers(was, old)
      val alone = numbers(was, free)
      val kept = old.copy(paragraphs = old.paragraphs.map { if (it.start in asked && asked[it.start] == alone[it.start]) it.copy(numberStart = 1) else it })
      val wanted = numbers(now, kept)
      // On its own the page has to say the same numbers: the first item of each depth is told where to begin.
      next = kept
      for (i in kept.paragraphs.indices) {
        val number = wanted[kept.paragraphs[i].start] ?: continue
        if (number > 0 && next.paragraphsForLayout()[i].number != number) {
          next = next.copy(paragraphs = next.paragraphs.toMutableList().apply { this[i] = this[i].copy(numberStart = number) })
        }
      }
      if (next.paragraphs != old.paragraphs) pages = pages.toMutableList().apply { this[at] = this[at].copy(text = this[at].text.copy(paragraphs = next.paragraphs)) }
    }
    was = was + old
    now = now + next
    at++
    // From here on every list goes on as before, at each depth, and so does the line which is cut by the end of the page.
    val (one, other) = was.joined() to now.joined()
    if (next == old && one.countersAtEnd() == other.countersAtEnd() && one.paragraphs.lastOrNull()?.style == other.paragraphs.lastOrNull()?.style) break
  }
  return pages
}

/**
 * [page] was [before], and its last line went on in the next one. When nothing of that line is left here, it begins there,
 * with the look and the sign it had here: the rest of a line has none of its own.
 */
internal fun List<NotePage>.withLineBegun(page: Int, before: PageText): List<NotePage> {
  val here = this[page].text
  fun goesOn(text: PageText) = text.value.isNotEmpty() && !text.value.endsWith('\n')
  if (!goesOn(before) || goesOn(here)) return this
  // A page with nothing on it can be in between.
  var at = page + 1
  while (getOrNull(at + 1)?.continuesText(this[at]) == true && this[at].text.value.isEmpty() && this[at].continuesText(this[at - 1])) at++
  val below = getOrNull(at)?.takeIf { it.continuesText(this[at - 1]) } ?: return this
  // An item with nothing any more is here, with its sign.
  val item = if (below.text.value.isEmpty()) null else here.paragraphsForLayout().lastOrNull()?.takeIf { it.start == here.value.length }
  val paragraphs = listOfNotNull(item?.span?.copy(start = 0, numberStart = item.number.coerceAtLeast(1))) + below.text.paragraphs.filter { it.start > 0 }
  if (paragraphs == below.text.paragraphs) return this
  return toMutableList().apply { this[at] = below.copy(text = below.text.copy(paragraphs = paragraphs)) }
}

/** [page] was changed: how the paragraph at its top is, is also how its beginning is, on the pages before. */
internal fun List<NotePage>.withParagraphAsIn(page: Int): List<NotePage> {
  val style = this[page].text.paragraphAt(0)?.style ?: ParagraphStyle()
  if (this[page].text.value.isEmpty()) return this
  var pages = this
  var n = page
  while (n > 0 && pages[n].continuesText(pages[n - 1])) {
    val above = pages[n - 1]
    val text = above.text
    if (text.value.isEmpty() || text.value.endsWith('\n')) break
    val line = text.value.lineStart(text.value.length)
    val was = text.paragraphAt(line)?.style ?: ParagraphStyle()
    // The box of an item is ticked where it is seen.
    val asBelow = style.copy(checked = was.checked && style.list == ParagraphList.CHECKLIST)
    if (was == asBelow) break
    pages = pages.toMutableList().apply { this[n - 1] = above.copy(text = text.formatParagraphs(line, line) { asBelow }) }
    if (line > 0) break
    n--
  }
  return pages
}

/** The same pages with each text on its first page, however long: what does not depend on how it was laid out. */
internal fun List<NotePage>.unflowed(): List<NotePage> {
  var pages = this
  var i = 0
  while (i < pages.size) {
    if (!pages[i].text.nothing || i + 1 < pages.size && pages[i + 1].continuesText(pages[i])) {
      pages.flowText(i, end = null)?.let { pages = it.pages }
    }
    i++
  }
  return pages
}

/** As a page is seen, for who lays out again its lines: the return which only begins the next page is not a line of this one. */
internal fun PageText.withoutPageReturn(): PageText {
  val end = value.length - 1
  if (!value.endsWith('\n') || blockAt(end)) return this
  val shown = slice(0, end)
  // The last line can be an item with nothing in it but its sign.
  val item = paragraphAt(end)?.takeIf { shown.paragraphs.lastOrNull()?.start != end }
  return if (item == null) shown else shown.copy(paragraphs = shown.paragraphs + item)
}

/**
 * A note which nobody is writing, with every text where it has room: just imported, or about to be printed.
 * [place] puts the photos which are in the words of a page back in their place. [imported]: all its pages are the ones of
 * the file it comes from, and its text went through them.
 */
fun NotebookDocument.withFlowingText(place: (NotePage) -> NotePage, imported: Boolean = false, end: (NotePage) -> Int?): NotebookDocument {
  if (!paginated) return this
  var pages = pages
  var i = 0
  while (i < pages.size) {
    if (i == 0 || !pages[i].flowsFrom(pages[i - 1])) {
      try {
        pages.flowText(i, adopts = { here, next -> imported || next.takesText(here, info.conversion != null) }, newPage = NotePage::nextForText) { page, _ -> end(page) }
          ?.let { flowed -> pages = flowed.pages }
      } catch (_: IllegalArgumentException) {
        // More than a page or a note can hold: it stays as it is.
      }
    }
    i++
  }
  if (pages === this.pages) return this
  val before = this.pages.toHashSet()
  return copy(pages = pages.map { if (it in before) it else place(it) }).takeIf { it.canBeKept() } ?: this
}

/** A note with more pieces of text is a longer file, and there is one length which cannot be passed. Most notes are far from it. */
internal fun NotebookDocument.canBeKept(): Boolean {
  val much = pages.sumOf { page ->
    page.text.run { value.length * 3L + (spans.size + anchors.size + paragraphs.size + figures.size) * 400L + tables.size * 2_000L } + 1_000L
  }
  val voice = recordings.sumOf { recording -> recording.versions.sumOf { it.text.length * 3L + (it.anchors.size + it.voices.size) * 400L } }
  if (much + voice < NotebookArchive.MAX_METADATA / 4) return true
  return try {
    NotebookArchive.checkTextReplacement(this)
    true
  } catch (_: NotebookArchive.MetadataCapacity) {
    false
  }
}

/**
 * A page with nothing on it is there to be written. In a note of Samsung Notes the text goes through all the pages, over
 * what is drawn on them, and over the handout which was there: not over another one.
 */
internal fun NotePage.takesText(here: NotePage, converted: Boolean) = bare || converted && (pdf == null || pdf.asset == here.pdf?.asset)

/** A page like this one, for the text which goes on. */
internal fun NotePage.nextForText(): NotePage {
  val paper = pageSize(PageFormat.A4, PageOrientation.PORTRAIT, shortSide = width).height
  // A roll which has become a page is as long as what was on it.
  return NotePage(width = width, height = if (height > 2 * paper) paper else height, paper = this.paper).sameRuling(this)
}
