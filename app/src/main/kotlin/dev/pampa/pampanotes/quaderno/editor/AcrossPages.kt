package dev.pampa.pampanotes.quaderno.editor

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.text.StaticLayout
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.core.graphics.withMatrix
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.text.*
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
import dev.pampa.pampanotes.quaderno.text.TextBeyond
import dev.pampa.pampanotes.quaderno.text.TextEdge
import dev.pampa.pampanotes.quaderno.text.clipPhotoSpaces

/**
 * D79 · The selection of a text which goes through more pages. On the page which is being written it is the one of Android, with its
 * keys; here are the words of the other pages, and what is done to all of them. One end stays where it began, the other one moves.
 */
internal class AcrossPages(private val sheet: NotebookSheet) : TextBeyond {
  private var stretch: TextStretch? = null
  /** The end which moves is the last one. Null when all the text was chosen, and no end is on this page more than on the others. */
  private var forward: Boolean? = null
  /** What of it is on each page, and what is written on all the pages of its text: a bind asks for them many times in a second. */
  private var parts: List<StretchPart> = emptyList()
  private var texts: List<String> = emptyList()
  /** A place which was marked by touch, to choose from there to another one, and what was written on the pages of its text. */
  private var mark: Pair<TextStretch, List<String>>? = null
  /** The page and its selection change because of what is done here. */
  var moving = false
    private set
  private var menu: ActionMode? = null
  private var menuAgain = false
  private val path = Path()
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

  override val visible get() = stretch != null
  /** On how many pages it is, to say it to who cannot see it. */
  var onChosen: (pages: Int) -> Unit = {}

  private var seen: NotebookDocument? = null
  private val note get() = seen?.takeIf { it.pages === sheet.pages } ?: NotebookDocument(pages = sheet.pages, paginated = true).also { seen = it }
  private fun NotebookDocument.textsOf(text: String): List<String> {
    val first = pages.indexOfFirst { it.id == text }.takeIf { it >= 0 } ?: return emptyList()
    return pagesOfText(first).map { pages[it].text.value }
  }
  /** The same words, wherever the pages are cut. */
  private fun List<String>.sameAs(other: List<String>) = size == other.size && indices.all { this[it] === other[it] } ||
    sumOf { it.length } == other.sumOf { it.length } && joinToString("") == other.joinToString("")

  /** One text is on more pages than this one. */
  private fun longer(note: NotebookDocument = this.note) = sheet.paginated && !sheet.readingOnly && note.pagesOfText(sheet.activeIndex).let { it.first != it.last }

  private fun settled(): Boolean {
    sheet.editor.finishEditing()
    // What was written goes where it goes before counting the words.
    sheet.flowText()
    return sheet.editor.pageText.value == sheet.page.text.value
  }

  private fun set(next: TextStretch, forward: Boolean?, note: NotebookDocument = this.note) {
    stretch = next
    this.forward = forward
    texts = note.textsOf(next.text)
    parts = note.partsOf(next)
    show()
    sheet.invalidate()
    onChosen(parts.size)
  }

  /** On the page which is active, what is chosen of it: from the end which stays to the one which moves. */
  private fun show() {
    if (stretch == null) return
    val part = partOn(sheet.activeIndex)
    val length = sheet.editor.length()
    val (from, to) = when {
      part != null -> if (forward == false) part.end to part.start else part.start to part.end
      else -> (if (forward == false) length else 0).let { it to it }
    }
    if (from !in 0..length || to !in 0..length) return
    moving = true
    try { sheet.editor.setSelection(from, to) } finally { moving = false }
  }

  override fun clear() {
    menuAgain = false
    menu?.finish()
    menu = null
    if (stretch == null) return
    stretch = null
    forward = null
    parts = emptyList()
    texts = emptyList()
    sheet.invalidate()
  }

  /** Nobody writes here any more: the place which was marked goes too. */
  fun leave() {
    clear()
    mark = null
    seen = null
  }

  /** Something is above the sheet: the menu does not stay above that, and comes back with the sheet. */
  fun covered(covered: Boolean) {
    if (covered) {
      if (menu == null) return
      menu?.finish()
      menu = null
      menuAgain = true
    } else if (menuAgain) {
      menuAgain = false
      if (visible) showMenu()
    }
  }

  /** The page changed, or its words did: when they are the same ones they are shown where they are now. */
  fun sync() {
    if (sheet.readingOnly || !sheet.paginated) return leave()
    val chosen = stretch ?: return
    val note = note
    val now = note.textsOf(chosen.text)
    if (!now.sameAs(texts)) return clear()
    texts = now
    parts = note.partsOf(chosen)
    if (parts.isEmpty()) clear() else show()
  }

  /** The page changes under who writes, because its lines go where they have room: the words are the same. */
  fun <T> holding(change: () -> T): T {
    val outer = moving
    moving = true
    try { return change() } finally {
      moving = outer
      if (!outer) sync()
    }
  }

  /** Somebody has gone to another page. */
  fun pageChanged() { if (!moving) clear() }

  override fun selectionMoved(start: Int, end: Int) {
    val chosen = stretch ?: return
    if (moving) return
    val note = note
    val begins = note.offsetInText(sheet.activeIndex, 0)
    val ends = begins + sheet.editor.length()
    val first = begins + minOf(start, end)
    val last = begins + maxOf(start, end)
    // The end which moves is on this page, and the other one, or the side from which it comes, is still where it was.
    val next = when {
      forward == true && chosen.end in begins..ends && first == maxOf(begins, chosen.start) -> chosen.copy(end = last)
      forward == false && chosen.start in begins..ends && last == minOf(ends, chosen.end) -> chosen.copy(start = first)
      first == maxOf(begins, chosen.start) && last == minOf(ends, chosen.end) -> chosen
      else -> null
    }
    when {
      next == null || next.start == next.end -> clear()
      next != chosen -> {
        stretch = next
        parts = note.partsOf(next)
        if (parts.size < 2 && parts.firstOrNull()?.index == sheet.activeIndex) clear() else sheet.invalidate()
      }
    }
  }

  override fun extend(edge: TextEdge): Boolean {
    val up = edge == TextEdge.ABOVE || edge == TextEdge.BEFORE
    if (!longer() || !settled()) return false
    val x = sheet.editor.layout?.getPrimaryHorizontal(sheet.editor.selectionEnd) ?: 0f
    val note = note
    val active = sheet.activeIndex
    val range = note.pagesOfText(active)
    val target = if (up) active - 1 else active + 1
    if (target !in range) return visible
    val text = note.pages[range.first].id
    val chosen = stretch
    val fixed = when {
      chosen != null -> if (forward == false) chosen.end else chosen.start
      else -> note.offsetInText(active, sheet.editor.selectionStart)
    }
    val begins = note.offsetInText(target, 0)
    moving = true
    try { if (!sheet.goToPage(target)) return false } finally { moving = false }
    val lines = sheet.editor.layout?.takeIf { it.text.length == sheet.editor.length() }
    val last = sheet.editor.shownEnd
    val head = begins + when {
      edge == TextEdge.BEFORE -> last
      edge == TextEdge.AFTER -> 0
      lines == null -> if (up) last else 0
      else -> lines.getOffsetForHorizontal(if (up) lines.getLineForOffset(last) else 0, x).coerceAtMost(last)
    }
    if (fixed in begins..begins + sheet.editor.length()) {
      // Back on the page where it began, it is a selection like any other.
      clear()
      sheet.editor.setSelection(fixed - begins, head - begins)
      return true
    }
    set(TextStretch(text, minOf(fixed, head), maxOf(fixed, head)), forward = head > fixed, note)
    return true
  }

  override fun everything(): Boolean {
    if (!longer() || !settled()) return false
    val note = note
    val first = note.pages[note.pagesOfText(sheet.activeIndex).first].id
    set(TextStretch(first, 0, note.lengthOfText(sheet.activeIndex)), forward = null, note)
    return true
  }

  override fun toMovingEnd() {
    val chosen = stretch ?: return
    // With all the text chosen it is the end, as in Android.
    if (forward == null) forward = true
    // Where two pages meet it is on both of them, and is already here.
    val end = if (forward == false) chosen.start else chosen.end
    if (end - note.offsetInText(sheet.activeIndex, 0) in 0..sheet.editor.length()) return
    val target = (if (forward == false) parts.firstOrNull() else parts.lastOrNull())?.index ?: return
    if (target != sheet.activeIndex) {
      moving = true
      try { if (!sheet.goToPage(target)) return } finally { moving = false }
    }
    show()
  }

  override fun words(): PageText? = stretch?.let { note.wordsOf(it) }

  override fun whole(): CutWords? = stretch?.let { note.cutOf(it) }

  override val hasPhoto: Boolean get() {
    val note = note
    return parts.any { part -> note.pages[part.index].text.figures.any { it.offset in part.start until part.end } }
  }

  override fun after(action: PageTextEditor.() -> Unit): PageText? = stretch?.let { note.textAfter(it, action) }

  override fun change(action: PageTextEditor.() -> Unit): Boolean {
    val chosen = stretch ?: return false
    // A menu can be there for a moment more than the words.
    if (sheet.readingOnly || sheet.editor.clipboardAllowed?.invoke() == false) return false
    sheet.editor.finishEditing()
    moving = true
    val after = try { sheet.changeStretch?.invoke(chosen, action) } finally { moving = false }
    if (after == null) return false
    val note = note
    // Only another look: they are still chosen. Other words can also be as many as these were.
    if (after == chosen && note.textsOf(chosen.text).sameAs(texts)) set(after, forward, note) else collapse(after.end, note)
    return true
  }

  override fun erase(): Boolean = change { replace(selectionStart, selectionEnd, "") }

  override fun collapse(toStart: Boolean) {
    val chosen = stretch ?: return
    collapse(if (toStart) chosen.start else chosen.end, note, chosen.text)
  }

  private fun collapse(offset: Int, note: NotebookDocument, text: String? = stretch?.text) {
    // Where two pages meet it is the end of the one which is being written: the keyboard is there, and goes on.
    val here = (offset - note.offsetInText(sheet.activeIndex, 0)).takeIf { it in 0..sheet.editor.length() && note.pages[note.pagesOfText(sheet.activeIndex).first].id == text }
    val place = if (here != null) sheet.activeIndex to here else text?.let { note.placeInText(it, offset) }
    clear()
    if (place == null) return
    moving = true
    try {
      if (place.first != sheet.activeIndex && !sheet.goToPage(place.first)) return
      sheet.editor.setSelection(place.second.coerceAtMost(sheet.editor.length()))
    } finally { moving = false }
  }

  // ── By touch ─────────────────────────────────────────────────────────────────────────────────────────────

  /** What is added to the menu of a selection. Its two ends can be on different pages: the first one is marked, and then the last one. */
  fun offer(menu: Menu) {
    for (id in listOf(ALL, FROM_HERE, UP_TO_HERE)) menu.removeItem(id)
    if (!longer() || sheet.editor.selectionStart == sheet.editor.selectionEnd) return
    val note = note
    val marked = marked(note)
    menu.add(Menu.NONE, if (marked == null) FROM_HERE else UP_TO_HERE, ORDER, if (marked == null) R.string.qlottock_from_here else R.string.qlottock_up_to_here)
    menu.add(Menu.NONE, ALL, ORDER + 1, R.string.qlottock_all_text)
  }

  /** The first end, if its words are still as they were and are of the text which is being written. */
  private fun marked(note: NotebookDocument): TextStretch? = mark?.let { (from, texts) ->
    from.takeIf { from.text == note.pages[note.pagesOfText(sheet.activeIndex).first].id && note.textsOf(from.text).sameAs(texts) }
  }

  /** [finish] closes the menu of Android, which takes its selection away with it. */
  fun chosen(item: MenuItem, finish: () -> Unit): Boolean {
    if (item.itemId !in listOf(ALL, FROM_HERE, UP_TO_HERE)) return false
    val here = settled() && sheet.editor.selectionStart >= 0 && sheet.editor.selectionEnd >= 0
    val note = note
    val range = note.pagesOfText(sheet.activeIndex)
    val ends = listOf(sheet.editor.selectionStart, sheet.editor.selectionEnd).map { it.coerceAtLeast(0) }.map { note.offsetInText(sheet.activeIndex, it) }
    val word = TextStretch(note.pages[range.first].id, ends.min(), ends.max())
    finish()
    // Its lines went to another page in the meantime, and with them what was chosen.
    if (!here || word.start == word.end) return true
    val from = marked(note)
    when (item.itemId) {
      ALL -> if (everything()) showMenu()
      FROM_HERE -> {
        mark = word to note.textsOf(word.text)
        onMarked()
      }
      else -> if (from != null) {
        mark = null
        val next = TextStretch(word.text, minOf(from.start, word.start), maxOf(from.end, word.end))
        val found = note.partsOf(next)
        if (found.size > 1) set(next, forward = word.end >= from.end, note)
        else found.firstOrNull()?.takeIf { it.index == sheet.activeIndex }?.let { sheet.editor.setSelection(it.start, it.end) }
        if (visible) showMenu()
      }
    }
    return true
  }

  /** The first end is there: how to choose the other one is said. */
  var onMarked: () -> Unit = {}

  /** The handles of Android are of one page. What can be done with all the words is in a menu of their own. */
  private fun showMenu() {
    menu?.finish()
    menu = sheet.startActionMode(object : ActionMode.Callback2() {
      override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
        menu.add(Menu.NONE, android.R.id.cut, 1, android.R.string.cut)
        menu.add(Menu.NONE, android.R.id.copy, 2, android.R.string.copy)
        menu.add(Menu.NONE, android.R.id.paste, 3, android.R.string.paste)
        menu.add(Menu.NONE, ERASE, 4, R.string.qpage_delete)
        return true
      }
      override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false
      override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
        if (item.itemId == ERASE) sheet.editor.eraseBeyond() else sheet.editor.onTextContextMenuItem(item.itemId)
        if (item.itemId != android.R.id.copy) mode.finish()
        return true
      }
      override fun onDestroyActionMode(mode: ActionMode) { if (menu === mode) menu = null }
      override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
        outRect.set(0, sheet.height / 3, sheet.width, sheet.height / 2)
      }
    }, ActionMode.TYPE_FLOATING)
  }

  /** The words of a page which is not being written, under its letters. [matrix] is the one of the page. */
  fun draw(canvas: Canvas, index: Int, matrix: Matrix, lines: StaticLayout) {
    val part = partOn(index) ?: return
    if (part.end > lines.text.length) return
    val text = sheet.pages[index].text
    path.rewind()
    lines.getSelectionPath(part.start, part.end, path)
    paint.color = sheet.editor.highlightColor
    canvas.withMatrix(matrix) {
      translate(NotebookTextView.MARGIN.toFloat(), NotebookTextView.MARGIN.toFloat())
      if (text.figures.isNotEmpty() || text.tables.isNotEmpty()) lines.clipPhotoSpaces(this)
      drawPath(path, paint)
    }
  }

  /** The words of [index] which are chosen. */
  fun partOn(index: Int): StretchPart? = parts.firstOrNull { it.index == index }

  private companion object {
    const val ORDER = 90
    const val ALL = 0x53000001
    const val FROM_HERE = 0x53000002
    const val UP_TO_HERE = 0x53000003
    const val ERASE = 0x53000004
  }
}
