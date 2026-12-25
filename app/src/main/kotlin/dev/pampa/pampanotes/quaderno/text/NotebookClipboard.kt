package dev.pampa.pampanotes.quaderno.text

import android.content.ClipboardManager
import android.os.Bundle
import android.text.Editable
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputContentInfo
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.core.quaderno.text.CutWords
import dev.pampa.pampanotes.core.quaderno.text.Held
import dev.pampa.pampanotes.core.quaderno.text.HtmlText
import dev.pampa.pampanotes.core.quaderno.text.within
import dev.pampa.pampanotes.quaderno.NoteTextClipboard
import dev.pampa.pampanotes.quaderno.media.IncomingPhoto
import java.util.WeakHashMap

/** The last words which were cut from a note, for as long as they are only in the clipboard. [page] and [held]: where they were, and how many times the note has them. */
internal class KeptWords(val noteId: String, val page: String, val receipt: NoteTextClipboard.Receipt, val cut: CutWords, val held: Held)

/** Where the open note keeps them. It lasts more than the view, which goes away with a rotation. */
internal class CutShelf(val voices: () -> Map<String, Long>, private val kept: (NoteTextClipboard.Receipt, CutWords) -> KeptWords, private val read: () -> KeptWords?, private val write: (KeptWords?) -> Unit) {
  var last: KeptWords?
    get() = read()
    set(value) = write(value)
  fun keep(receipt: NoteTextClipboard.Receipt, cut: CutWords) = write(kept(receipt, cut))
}

/** Access the system clipboard only for an explicit edit command. */
internal class NotebookClipboard(private val view: NotebookTextView) {
  private val allowed get() = view.clipboardAllowed?.invoke() != false
  private val manager get() = view.context.getSystemService(ClipboardManager::class.java)
  private var pageInput = 0L
  private var lastCut: NoteTextClipboard.Receipt? = null
  private val active = WeakHashMap<PageConnection, Unit>()
  private val retired by lazy {
    object : BaseInputConnection(View(view.context), true) {
      override fun getEditable(): Editable? = null
      override fun sendKeyEvent(event: KeyEvent): Boolean = false
    }
  }

  fun invalidatePageInput() {
    pageInput++
    lastCut = null
    // Not toList(): with one connection it reads it without asking, and the memory can take it away between the two.
    active.keys.toTypedArray().forEach { it.closeConnection() }
  }

  fun connection(info: EditorInfo, input: InputConnection): InputConnection {
    if (view.onIncomingPhoto != null) info.contentMimeTypes = arrayOf(IncomingPhoto.MIME)
    return PageConnection(input).also { active[it] = Unit }
  }

  /**
   * The same text, on another page: the keys which are on their way are still for it, where the caret is now. A place which
   * the keyboard counted on the page of before is not one here, until it asks again.
   */
  fun movePageInput() {
    active.keys.toTypedArray().forEach { it.moved = true }
  }

  // A stale IME may keep issuing edits and queries after the same EditText moves to another page.
  private inner class PageConnection(input: InputConnection) : InputConnectionWrapper(input, true) {
    var moved = false
    /** It has asked for a place of the page before, to change what is there: what it writes in that place is not for this page. */
    private var lost = false

    private fun outOfPlace(): Boolean {
      if (!moved) return false
      if (!lost) {
        lost = true
        // It is told again what there is to see, and is given a connection which knows it.
        view.context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.restartInput(view)
      }
      return true
    }

    /**
     * Backspace over chosen words, for many keyboards, is: the caret at their end, and then as many letters away as they know of. With
     * words on other pages too they are still all chosen until the letters go, or something else is done.
     */
    private var folded = false

    private fun unfold() {
      if (!folded) return
      folded = false
      if (this in active && view.beyond?.visible == true) super.setSelection(maxOf(view.selectionStart, view.selectionEnd), maxOf(view.selectionStart, view.selectionEnd))
    }

    override fun setSelection(start: Int, end: Int): Boolean {
      if (outOfPlace()) return false
      if (this in active && view.aboutToErase(start, end)) {
        folded = true
        return true
      }
      folded = false
      return super.setSelection(start, end)
    }

    private var depth = 0

    override fun beginBatchEdit(): Boolean {
      depth++
      return super.beginBatchEdit()
    }

    override fun endBatchEdit(): Boolean {
      if (depth > 0) depth--
      if (depth == 0) unfold()
      return super.endBatchEdit()
    }

    override fun setComposingRegion(start: Int, end: Int): Boolean = !outOfPlace() && super.setComposingRegion(start, end)

    /**
     * What the keyboard writes takes the place of the words chosen on more pages. False when they cannot go away. Writing nothing is
     * also a way to erase, but only where something is chosen.
     */
    private fun inTheirPlace(text: CharSequence?): Boolean {
      if (this !in active || text.isNullOrEmpty() && !view.hasSelection()) return true
      // Where a photo stops everything, they are still chosen as they were.
      folded = false
      return !view.eraseBeyond() || view.beyond?.visible != true
    }

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
      // The correction ends here. The next letters are written where the caret is, as always.
      if (lost) { lost = false; return false }
      return inTheirPlace(text) && super.commitText(text, newCursorPosition)
    }

    override fun finishComposingText(): Boolean {
      lost = false
      return super.finishComposingText()
    }

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean = !lost && inTheirPlace(text) && super.setComposingText(text, newCursorPosition)

    @androidx.annotation.RequiresApi(33)
    override fun setComposingRegion(start: Int, end: Int, textAttribute: android.view.inputmethod.TextAttribute?): Boolean =
      !outOfPlace() && super.setComposingRegion(start, end, textAttribute)

    @androidx.annotation.RequiresApi(34)
    override fun replaceText(
      start: Int, end: Int, text: CharSequence, newCursorPosition: Int, textAttribute: android.view.inputmethod.TextAttribute?,
    ): Boolean = !outOfPlace() && if (this in active && view.choosesBeyond(start, end)) commitText(text, newCursorPosition)
      else super.replaceText(start, end, text, newCursorPosition, textAttribute)

    override fun closeConnection() {
      if (active.remove(this) == null) return
      try { super.closeConnection() } finally { setTarget(retired) }
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean =
      !lost && (erasesBeyond(beforeLength, afterLength) || this in active && erases(beforeLength, afterLength) || super.deleteSurroundingText(beforeLength, afterLength))

    private fun erasesBeyond(before: Int, after: Int): Boolean {
      if (this !in active || before <= 0 && after <= 0) return false
      folded = false
      return view.eraseBeyond()
    }

    /** One letter, where the text of the page ends: the next one is on another page. */
    private fun erases(before: Int, after: Int) =
      if (before == 1 && after == 0) view.eraseBefore() else before == 0 && after == 1 && view.eraseAfter()

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean =
      !lost && (erasesBeyond(beforeLength, afterLength) || this in active && erases(beforeLength, afterLength) ||
        super.deleteSurroundingTextInCodePoints(beforeLength, afterLength))

    override fun commitContent(content: InputContentInfo, flags: Int, opts: Bundle?): Boolean {
      if (this !in active || !view.isEnabled || view.onIncomingPhoto == null) return false
      val photo = IncomingPhoto.fromKeyboard(content, flags) ?: return false
      return photo.offer {
        view.finishEditing()
        this in active && view.onIncomingPhoto?.invoke(it) == true
      }
    }
  }

  enum class Result {
    DONE, FAILED, PHOTO,
    /** A table has no room on the page. Why was already said. */
    TABLE,
  }

  /** The words of more pages, as one text. */
  private fun copyBeyond(words: TextBeyond, cut: Boolean): Result {
    val clip = words.words() ?: return Result.FAILED
    if (cut && words.hasPhoto) return Result.PHOTO
    val binding = pageInput
    try {
      val encoded = BodyClipboard.encode(clip)
      if (cut && !BodyClipboard.canCut(clip, encoded)) return Result.FAILED
      val sensitive = view.sensitiveClipboard || view.clipboardProtected?.invoke() == true
      if (!allowed) return Result.FAILED
      val receipt = NoteTextClipboard.copyConfirmed(view.context, view.clipboardNoteId, encoded, sensitive) ?: return Result.FAILED
      lastCut = null
      view.keptCut?.last = null
      if (!cut) return Result.DONE
      if (!allowed || pageInput != binding || !words.visible) return Result.FAILED
      val whole = words.whole()
      if (!words.erase()) return Result.FAILED
      view.endTypingGroup()
      if (whole != null) view.keptCut?.keep(receipt, whole)
    } catch (_: RuntimeException) {
      return Result.FAILED
    }
    return Result.DONE
  }

  fun copy(cut: Boolean): Result {
    if (!allowed) return Result.FAILED
    view.finishEditing()
    view.beyond?.takeIf { it.visible }?.let { return copyBeyond(it, cut) }
    val start = minOf(view.selectionStart, view.selectionEnd)
    val end = maxOf(view.selectionStart, view.selectionEnd)
    val original = view.pageText
    val owner = view.clipboardNoteId
    val binding = pageInput
    if (start !in 0 until end || end > original.value.length) return Result.FAILED
    if (cut && original.figures.any { it.offset in start until end }) return Result.PHOTO
    val receipt = try {
      val clip = BodyClipboard.selection(original, start, end)
      val encoded = BodyClipboard.encode(clip)
      if (cut && !BodyClipboard.canCut(clip, encoded)) return Result.FAILED
      val sensitive = view.sensitiveClipboard || view.clipboardProtected?.invoke() == true
      if (!allowed) return Result.FAILED
      NoteTextClipboard.copyConfirmed(view.context, owner, encoded, sensitive) ?: return Result.FAILED
    } catch (_: RuntimeException) {
      return Result.FAILED
    }
    lastCut = null
    view.keptCut?.last = null
    if (cut) {
      // Publishing to Android can itself change the selection or the bound page.
      if (!allowed || view.clipboardNoteId != owner || pageInput != binding) return Result.FAILED
      view.finishEditing()
      if (!allowed || view.pageText !== original || view.clipboardNoteId != owner || pageInput != binding ||
        minOf(view.selectionStart, view.selectionEnd) != start || maxOf(view.selectionStart, view.selectionEnd) != end ||
        !view.replaceSelection(null)) return Result.FAILED
      if (pageInput == binding) lastCut = receipt
      view.keptCut?.keep(receipt, CutWords(start, end, original, view.pageText))
    }
    return Result.DONE
  }

  /** What was copied here says by itself how it is. A browser and Word say it next to the words, in the way of the web. */
  private fun decode(clip: android.content.ClipData, item: android.content.ClipData.Item, content: CharSequence): PageText {
    val html = item.htmlText
    if (html.isNullOrEmpty() || NoteTextClipboard.wroteThis(clip)) return BodyClipboard.decode(content)
    val rich = HtmlText.read(html) ?: return BodyClipboard.decode(content)
    // Nothing of the plain words may be missing: what this reader does not see is not left out in silence. The numbers of a list are
    // written among the plain ones, and here the list has its own.
    fun count(text: CharSequence, of: (Char) -> Boolean) = text.count(of)
    fun seen(of: (Char) -> Boolean) = count(rich.value, of) + rich.tables.sumOf { table -> table.rows.sumOf { row -> row.sumOf { count(it, of) } } }
    fun whole(of: (Char) -> Boolean) = seen(of) * 10 >= count(content, of) * 9
    val numbered = rich.paragraphs.any { it.style.list == ParagraphList.NUMBERED }
    return if (whole(Char::isLetter) && (numbered || whole(Char::isDigit))) rich else BodyClipboard.decode(content)
  }

  /** What was copied is read once: Android says it to who is looking each time. [ready] is asked when there are words to put. */
  fun paste(plain: Boolean = false, imageOnly: Boolean = false, ready: () -> Boolean = { true }): Result {
    if (!allowed) return Result.FAILED
    val clip = try {
      manager?.primaryClip
    } catch (_: RuntimeException) {
      null
    } ?: return Result.FAILED
    if (clip.itemCount != 1) return Result.FAILED
    val item = clip.getItemAt(0)
    if (item.intent != null) return Result.FAILED
    if (item.uri != null) {
      if (plain) return Result.FAILED
      val photo = IncomingPhoto.fromClip(clip) ?: return Result.FAILED
      view.finishEditing()
      // It goes after the words which are chosen. The ones of more pages would still be, on a page where the caret is somewhere else.
      view.beyond?.takeIf { it.visible }?.collapse(toStart = false)
      return if (photo.offer { allowed && view.onIncomingPhoto?.invoke(it) == true }) Result.DONE else Result.FAILED
    }
    if (imageOnly) return Result.FAILED
    val content = item.text ?: return Result.FAILED
    if (content.isEmpty() || !ready()) return Result.FAILED
    val fragment = if (plain) PageText(content.toString()) else decode(clip, item, content)
    val rejoin = !plain && lastCut?.matches(clip) == true
    val beyond = view.beyond?.takeIf { it.visible }
    if (beyond?.hasPhoto == true) return Result.PHOTO
    if (fragment.tables.isNotEmpty()) {
      view.finishEditing()
      (if (beyond != null) view.pasteProblem(fragment, beyond) else view.pasteProblem(fragment, rejoin))?.let {
        view.tableTooTall(it)
        return Result.TABLE
      }
    }
    // The words which were cut from this note only change place: they keep their minute. A second time they are a copy.
    val own = view.keptCut?.last?.takeIf { it.receipt.matches(clip) }
    val moved = own?.takeIf { it.cut.words.value == fragment.value }?.let { fragment.copy(anchors = it.cut.words.anchors.within(view.keptCut?.voices?.invoke().orEmpty())) }
    if (!allowed) return Result.FAILED
    if (beyond != null) {
      // The words of more pages go away and these come in one step, or nothing happens.
      var put = false
      val changed = beyond.change { put = if (moved != null) pasteMoved(moved) else pasteClipboard(fragment, view.recordingTime()) }
      if (!changed || !put) return Result.FAILED
      view.endTypingGroup()
    } else if (!view.replaceSelection(moved ?: fragment, rejoin, moved = moved != null)) return Result.FAILED
    if (own != null) view.keptCut?.last = null
    lastCut = null
    return Result.DONE
  }
}
