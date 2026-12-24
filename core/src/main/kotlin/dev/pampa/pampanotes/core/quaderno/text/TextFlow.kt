package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageFormat
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import dev.pampa.pampanotes.core.quaderno.model.PageOrientation
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.ParagraphSpan
import dev.pampa.pampanotes.core.quaderno.model.ParagraphStyle
import dev.pampa.pampanotes.core.quaderno.model.isBookmarked
import dev.pampa.pampanotes.core.quaderno.model.pageSize
import dev.pampa.pampanotes.core.quaderno.model.sameRuling

/**
 * D78 · How the text of a page goes on from the page before it. [from]: that page, so that a page which has been moved
 * is on its own again. [paragraph]: the text above ended with a return, which is not written on either page. [own]: the
 * page was born for this text, and goes away when the text does not need it any more.
 */
internal data class TextJoint(val from: String, val paragraph: Boolean, val own: Boolean) {
  companion object {
    const val ATTRIBUTE = "text.flow"

    fun read(value: String): TextJoint? {
      val parts = value.split(' ', limit = 3)
      if (parts.size != 3 || parts[0] !in setOf("line", "word") || parts[1] !in setOf("own", "page")) return null
      return TextJoint(parts[2].takeIf(NotebookDocument::validId) ?: return null, parts[0] == "line", parts[1] == "own")
    }
  }

  fun write() = "${if (paragraph) "line" else "word"} ${if (own) "own" else "page"} $from"
}

internal val NotePage.textJoint: TextJoint? get() = attributes[TextJoint.ATTRIBUTE]?.let(TextJoint::read)

/** Null when the page has no place for one more attribute. */
internal fun NotePage.withTextJoint(joint: TextJoint?): NotePage? {
  if (joint == textJoint && (joint != null || TextJoint.ATTRIBUTE !in attributes)) return this
  val next = LinkedHashMap(attributes)
  if (joint == null) next.remove(TextJoint.ATTRIBUTE) else next[TextJoint.ATTRIBUTE] = joint.write()
  return if (next.size > NotebookDocument.MAX_PAGE_ATTRIBUTES) null else copy(attributes = next)
}

/** The text of this page is the rest of the text of [previous], which is right before it. */
fun NotePage.continuesText(previous: NotePage): Boolean = pdf == null && textJoint?.from == previous.id

/** These are the pages of [old] with other names: a text which went through them still does, and the others are on their own. */
internal fun List<NotePage>.linkedAs(old: List<NotePage>): List<NotePage> = mapIndexed { i, page ->
  val joint = if (i > 0 && old[i].continuesText(old[i - 1])) old[i].textJoint?.copy(from = this[i - 1].id) else null
  page.withTextJoint(joint) ?: page
}

/** One text goes through both these pages. */
fun NotebookDocument.sameText(one: String, other: String): Boolean {
  val ends = listOf(pages.indexOfFirst { it.id == one }, pages.indexOfFirst { it.id == other }).sorted()
  return ends[0] >= 0 && (ends[0] + 1..ends[1]).all { pages[it].continuesText(pages[it - 1]) }
}

/** Where who writes is: a page, and the two ends of what is selected in it. */
data class TextCaret(val page: String, val start: Int, val end: Int)

data class FlowedText(val pages: List<NotePage>, val caret: TextCaret?)

internal class TextCut(val head: PageText, val tail: PageText, val paragraph: Boolean)

private val PageText.nothing get() = value.isEmpty() && paragraphs.isEmpty()

/** The return at [offset] has a photo or a table under it. */
internal fun PageText.blockAt(offset: Int) = figures.any { it.offset == offset } || tables.any { it.offset == offset }

/** The first [offset] characters, and the others. A return between the two is on neither, unless a photo or a table hangs from it. */
internal fun PageText.cutAt(offset: Int): TextCut {
  val length = value.length
  val tail = if (offset < length) slice(offset, length) else {
    // An item of a list which has only its marker.
    val item = paragraphsForLayout().lastOrNull()?.takeIf { it.start == length }
    PageText(paragraphs = listOfNotNull(item?.span?.copy(start = 0, numberStart = item.number.coerceAtLeast(1))))
  }
  val paragraph = offset > 0 && value[offset - 1] == '\n' && !blockAt(offset - 1)
  val end = if (paragraph) offset - 1 else offset
  val head = slice(0, end).let { part ->
    // The marker after the last return belongs to the other part.
    val empty = if (paragraph) paragraphAt(end) else null
    when {
      offset == length && end == length && part.paragraphs.lastOrNull()?.start == end -> part.copy(paragraphs = part.paragraphs.dropLast(1))
      // An item with nothing in it yet, at the end of the first part, is still an item.
      empty != null && part.paragraphs.lastOrNull()?.start != end -> part.copy(paragraphs = part.paragraphs + empty)
      else -> part
    }
  }
  return TextCut(head, tail, paragraph)
}

/** The opposite of [cutAt]. Of a paragraph which was cut in two the first part says how it is, or the other if [tailRules]. */
internal fun PageText.joined(tail: PageText, paragraph: Boolean, tailRules: Boolean = false): PageText {
  if (!paragraph && tail.nothing) return this
  if (!paragraph && nothing) return tail
  val length = value.length
  val at = length + if (paragraph) 1 else 0
  val sameLine = !paragraph && !value.endsWith('\n') && length > 0
  val spans = spans.toMutableList()
  for ((i, span) in tail.spans.withIndex()) {
    val last = spans.lastOrNull()
    // The return between them had the look of both.
    if (i == 0 && span.start == 0 && last != null && last.end == length && last.style == span.style) {
      spans[spans.lastIndex] = last.copy(end = at + span.end)
    } else spans += span.copy(start = at + span.start, end = at + span.end)
  }
  val anchors = anchors.toMutableList()
  val open = anchors.withIndex().filter { it.value.end == length }.associate { it.value.audio to it.index }
  for (anchor in tail.anchors) {
    val before = if (anchor.start == 0) open[anchor.audio] else null
    if (before != null) anchors[before] = anchors[before].copy(end = at + anchor.end)
    else anchors += anchor.copy(start = at + anchor.start, end = at + anchor.end)
  }
  val below = tail.paragraphs.filter { !sameLine || it.start > 0 }.map { it.copy(start = at + it.start) }
  var above = paragraphs.filterNot { it.start == at && below.firstOrNull()?.start == at }
  if (sameLine && tailRules) above = above.withLastLine(value.lineStart(length), tail.paragraphAt(0)?.style ?: ParagraphStyle())
  return PageText(
    value = if (paragraph) "$value\n${tail.value}" else value + tail.value,
    spans = spans,
    anchors = anchors,
    paragraphs = (above + below).withoutUselessNumbers(at, value, tail.value, paragraph),
    figures = figures + tail.figures.map { it.copy(offset = at + it.offset) },
    tables = tables + tail.tables.map { it.copy(offset = at + it.offset) },
  )
}

private fun List<ParagraphSpan>.withLastLine(start: Int, style: ParagraphStyle): List<ParagraphSpan> {
  val old = lastOrNull()?.takeIf { it.start == start }
  if ((old?.style ?: ParagraphStyle()) == style) return this
  val changed = when {
    old != null && old.style.list == style.list -> old.copy(style = style)
    style == ParagraphStyle() -> null
    else -> ParagraphSpan(start, style)
  }
  return (if (old == null) this else dropLast(1)) + listOfNotNull(changed)
}

/** Cut from its list, an item says its number by itself. Back in the list, it is the list which counts. */
private fun List<ParagraphSpan>.withoutUselessNumbers(from: Int, head: String, tail: String, paragraph: Boolean): List<ParagraphSpan> {
  if (none { it.start >= from && it.numberStart != 1 }) return this
  val value = if (paragraph) "$head\n$tail" else head + tail
  val counted = map { if (it.start >= from) it.copy(numberStart = 1) else it }
  val asked = PageText(value, paragraphs = this).paragraphsForLayout()
  val alone = PageText(value, paragraphs = counted).paragraphsForLayout()
  return mapIndexed { i, span -> if (asked[i].number == alone[i].number) counted[i] else span }
}

/** There is nothing on it but text. */
private val NotePage.bare get() = strokes.isEmpty() && images.isEmpty() && pdf == null && !isBookmarked

private class FlowingPage(
  var page: NotePage, var text: PageText, var paragraph: Boolean, var own: Boolean, var born: Boolean = false,
) {
  /** The photos which are in the words go where the words go. */
  var following: List<PageImage> = page.photosInWords()
}

private fun NotePage.photosInWords(): List<PageImage> {
  if (text.figures.isEmpty()) return emptyList()
  val ids = text.figures.mapNotNullTo(hashSetOf()) { it.imageId }
  return images.filter { it.id in ids }
}

/**
 * D78 · Lays out again the text which goes through the pages from [from] on: what has no more room goes to the next page,
 * what has room again comes back. [end] is the offset of the first line which does not fit on a page, or null.
 * The next page is one whose text is the rest of this one, one which [adopts] accepts, or a new one like this.
 * The handwriting never moves (D04). [edited]: the only page which has changed since the last time, or null to look at
 * all of them. Null when everything was already where it should be.
 */
internal fun List<NotePage>.flowText(
  from: Int,
  edited: String? = null,
  caret: TextCaret? = null,
  adopts: (NotePage) -> Boolean = { false },
  newPage: (NotePage) -> NotePage?,
  end: (NotePage, caret: Int?) -> Int?,
): FlowedText? {
  if (from !in indices) return null
  val run = ArrayList<FlowingPage>()
  run += this[from].let { FlowingPage(it, it.text, false, false) }
  var next = from + 1
  while (next < size && this[next].continuesText(this[next - 1])) {
    val page = this[next++]
    val joint = page.textJoint!!
    run += FlowingPage(page, page.text, joint.paragraph, joint.own)
  }
  var room = NotebookDocument.MAX_PAGES - size
  var at = run.indexOfFirst { it.page.id == caret?.page }
  var start = caret?.start ?: 0
  var stop = caret?.end ?: 0
  val sure = if (edited == null) Int.MAX_VALUE else run.indexOfFirst { it.page.id == edited }.coerceAtLeast(0)
  var i = 0
  while (i < run.size) {
    val here = run[i]
    val textBefore = here.text
    fun full() = end(here.page.copy(text = here.text), stop.takeIf { at == i })
    var cut = full()
    var taken = i + 1
    while (cut == null && taken < run.size) {
      val below = run[taken]
      if (at == taken) {
        val shift = here.text.value.length + if (below.paragraph) 1 else 0
        at = i
        start += shift
        stop += shift
      }
      if (below.paragraph || !below.text.nothing) {
        here.text = here.text.joined(below.text, below.paragraph, tailRules = below.page.id == edited)
        here.following += below.following
        below.text = PageText()
        below.following = emptyList()
        below.paragraph = false
        cut = full()
      }
      taken++
    }
    if (cut == null) break
    if (cut == 0) {
      // Its first line alone is taller than the page. It stays, and what comes after it goes on.
      cut = here.text.value.indexOf('\n').let { if (it < 0) here.text.value.length else it + 1 }
      if (cut >= here.text.value.length) break
    }
    if (i + 1 == run.size) {
      val adopted = getOrNull(next)?.takeIf { it.pdf == null && it.text.nothing && adopts(it) }
      val page = adopted ?: if (room > 0) newPage(here.page) else null
      if (page == null) break
      if (adopted != null) next++ else room--
      run += FlowingPage(page, PageText(), false, adopted == null, born = adopted == null)
    }
    val below = run[i + 1]
    val parts = here.text.cutAt(cut)
    val gone = parts.tail.figures.mapNotNullTo(hashSetOf()) { it.imageId }
    val shift = parts.tail.value.length + if (below.paragraph) 1 else 0
    when (at) {
      i -> if (start >= cut && stop >= cut) {
        at = i + 1
        start -= cut
        stop -= cut
      } else if (start >= cut || stop >= cut) {
        // What was chosen is now on two pages: a key must not take the place of only a part of it.
        at = i + 1
        start = 0
        stop = 0
      }
      i + 1 -> {
        start += shift
        stop += shift
      }
    }
    below.text = parts.tail.joined(below.text, below.paragraph, tailRules = below.page.id == edited)
    below.paragraph = parts.paragraph
    below.following = here.following.filter { it.id in gone } + below.following
    here.text = parts.head
    here.following = here.following.filter { it.id !in gone }
    // From here on nothing has changed: what follows is already in its place.
    if (i >= sure && here.text == textBefore && !below.born && below.text == below.page.text &&
      below.paragraph == below.page.textJoint?.paragraph) break
    i++
  }
  // An empty page which was only there for the text goes with it. The one where a line has just begun has its return.
  val kept = run.filterIndexed { n, it -> n == 0 || n == at || !it.own || !it.page.bare || it.paragraph || !it.text.nothing }
  val pages = ArrayList<NotePage>(size + 1)
  for (n in 0 until from) pages += this[n]
  for ((n, it) in kept.withIndex()) {
    val before = it.page
    val fixed = before.photosInWords().let { words -> if (words.isEmpty()) before.images else before.images - words.toSet() }
    val images = if (before.photosInWords() == it.following) before.images else fixed + it.following
    val page = if (before.text == it.text && before.images === images) before else before.copy(text = it.text, images = images)
    pages += if (n == 0) page else page.withTextJoint(TextJoint(kept[n - 1].page.id, it.paragraph, it.own))
      // Without a place where to write that it goes on, it would never come back: a page like any other.
      ?: page
  }
  for (n in next until size) pages += this[n]
  if (pages.size == size && indices.all { this[it] === pages[it] || this[it] == pages[it] }) return null
  return FlowedText(pages, caret?.let {
    if (at < 0) it else run[at].let { page -> TextCaret(page.page.id, start.coerceIn(0, page.text.value.length), stop.coerceIn(0, page.text.value.length)) }
  })
}

/** The same pages with each text all on its first page, however long: what does not depend on how it was laid out. */
internal fun List<NotePage>.unflowed(): List<NotePage> {
  var pages = this
  var i = 0
  while (i < pages.size) {
    if (i == 0 || !pages[i].continuesText(pages[i - 1])) {
      pages.flowText(i, newPage = { null }) { _, _ -> null }?.let { pages = it.pages }
    }
    i++
  }
  return pages
}

/**
 * A note which nobody is writing, with every text where it has room: just imported, or about to be printed.
 * [place] puts the photos which are in the words of a page back in their place.
 */
fun NotebookDocument.withFlowingText(place: (NotePage) -> NotePage, end: (NotePage) -> Int?): NotebookDocument {
  if (!paginated) return this
  var pages = pages
  var i = 0
  while (i < pages.size) {
    if (i == 0 || !pages[i].continuesText(pages[i - 1])) {
      try {
        pages.flowText(i, adopts = { it.takesText(info.conversion != null) }, newPage = NotePage::nextForText) { page, _ -> end(page) }
          ?.let { flowed -> pages = flowed.pages }
      } catch (_: IllegalArgumentException) {
        // More than a page of a note can hold: it stays as it is.
      }
    }
    i++
  }
  if (pages === this.pages) return this
  val before = this.pages.toHashSet()
  return copy(pages = pages.map { if (it in before) it else place(it) })
}

/** A page with nothing on it is there to be written. In a note of Samsung Notes the text goes through all the pages, over what is drawn on them. */
internal fun NotePage.takesText(converted: Boolean) = converted || bare

/** A page like this one, for the text which goes on. */
internal fun NotePage.nextForText(): NotePage {
  val paper = pageSize(PageFormat.A4, PageOrientation.PORTRAIT, shortSide = width).height
  // A roll which has become a page is as long as what was on it.
  return NotePage(width = width, height = if (height > 2 * paper) paper else height, paper = this.paper).sameRuling(this)
}
