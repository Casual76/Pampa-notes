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

/**
 * D79 · The selection of a text which goes through more pages. On the page which is being written it is the one of Android, with its
 * keys; here are the words of the other pages, and what is done to all of them. One end stays where it began, the other one moves.
 */
internal class AcrossPages(private val sheet: NotebookSheet) : TextBeyond {
  private var stretch: TextStretch? = null
  /** The end which moves is the last one. Null when all the text was chosen, and no end is on this page more than on the others. */
  private var forward: Boolean? = null
  private var words = ""
  /** A place which was marked by touch, to choose from there to another one: its text, where it is, and how long the text was. */
  private var mark: Pair<TextStretch, String>? = null
  /** The page and its selection change because of what is done here. */
  var moving = false
    private set
  private var menu: ActionMode? = null
  private val path = Path()
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

  override val visible get() = stretch != null
  /** On how many pages it is, to say it to who cannot see it. */
  var onChosen: (pages: Int) -> Unit = {}

  private val note get() = NotebookDocument(pages = sheet.pages, paginated = true)
  private fun NotebookDocument.valueOf(text: String): String? {
    val first = pages.indexOfFirst { it.id == text }.takeIf { it >= 0 } ?: return null
    return pagesOfText(first).joinToString("") { pages[it].text.value }
  }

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
    words = note.valueOf(next.text).orEmpty()
    show(note)
    sheet.invalidate()
    onChosen(note.partsOf(next).size)
  }

  /** On the page which is active, what is chosen of it: from the end which stays to the one which moves. */
  private fun show(note: NotebookDocument) {
    val chosen = stretch ?: return
    val part = note.partsOf(chosen).firstOrNull { it.index == sheet.activeIndex }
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
    menu?.finish()
    menu = null
    if (stretch == null) return
    stretch = null
    forward = null
    words = ""
    sheet.invalidate()
  }

  /** The page changed, or its words did: when they are the same ones they are shown where they are now. */
  fun sync() {
    val chosen = stretch ?: return
    val note = note
    if (sheet.readingOnly || !sheet.paginated || note.valueOf(chosen.text) != words || note.partsOf(chosen).isEmpty()) clear() else show(note)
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
        if (note.partsOf(next).size < 2 && note.partsOf(next).firstOrNull()?.index == sheet.activeIndex) clear() else sheet.invalidate()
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

  override fun words(): PageText? = stretch?.let { note.wordsOf(it) }

  override fun whole(): CutWords? = stretch?.let { note.cutOf(it) }

  override val hasPhoto get() = stretch?.let { chosen ->
    val note = note
    note.partsOf(chosen).any { part -> note.pages[part.index].text.figures.any { it.offset in part.start until part.end } }
  } == true

  override fun change(action: PageTextEditor.() -> Unit): Boolean {
    val chosen = stretch ?: return false
    sheet.editor.finishEditing()
    moving = true
    val after = try { sheet.changeStretch?.invoke(chosen, action) } finally { moving = false }
    if (after == null) return false
    val note = note
    if (after == chosen) set(after, forward, note) else collapse(after.end, note)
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
    val marked = mark?.takeIf { (from, value) -> note.valueOf(from.text) == value && from.text == note.pages[note.pagesOfText(sheet.activeIndex).first].id }
    menu.add(Menu.NONE, if (marked == null) FROM_HERE else UP_TO_HERE, ORDER, if (marked == null) R.string.qlottock_from_here else R.string.qlottock_up_to_here)
    menu.add(Menu.NONE, ALL, ORDER + 1, R.string.qlottock_all_text)
  }

  /** [finish] closes the menu of Android, which takes its selection away with it. */
  fun chosen(item: MenuItem, finish: () -> Unit): Boolean {
    if (item.itemId !in listOf(ALL, FROM_HERE, UP_TO_HERE)) return false
    val here = settled()
    val note = note
    val range = note.pagesOfText(sheet.activeIndex)
    val ends = listOf(sheet.editor.selectionStart, sheet.editor.selectionEnd).map { note.offsetInText(sheet.activeIndex, it) }
    val word = TextStretch(note.pages[range.first].id, ends.min(), ends.max())
    finish()
    if (!here) return true
    val from = mark?.first
    when (item.itemId) {
      ALL -> if (everything()) showMenu()
      FROM_HERE -> {
        mark = word to note.valueOf(word.text).orEmpty()
        onMarked()
      }
      else -> if (from != null) {
        mark = null
        val next = TextStretch(word.text, minOf(from.start, word.start), maxOf(from.end, word.end))
        val begins = note.offsetInText(sheet.activeIndex, 0)
        if (note.partsOf(next).size < 2) sheet.editor.setSelection(next.start - begins, next.end - begins)
        else set(next, forward = word.end >= from.end, note)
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
    val chosen = stretch ?: return
    val part = note.partsOf(chosen).firstOrNull { it.index == index } ?: return
    if (part.end > lines.text.length) return
    path.rewind()
    lines.getSelectionPath(part.start, part.end, path)
    paint.color = sheet.editor.highlightColor
    canvas.withMatrix(matrix) {
      translate(NotebookTextView.MARGIN.toFloat(), NotebookTextView.MARGIN.toFloat())
      drawPath(path, paint)
    }
  }

  /** The words of [index] which are chosen, for the tests and for who cannot see them. */
  fun partOn(index: Int): StretchPart? = stretch?.let { chosen -> note.partsOf(chosen).firstOrNull { it.index == index } }

  private companion object {
    const val ORDER = 90
    const val ALL = 0x53000001
    const val FROM_HERE = 0x53000002
    const val UP_TO_HERE = 0x53000003
    const val ERASE = 0x53000004
  }
}
