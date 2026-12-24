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
import dev.pampa.pampanotes.quaderno.NoteTextClipboard
import dev.pampa.pampanotes.quaderno.media.IncomingPhoto
import java.util.WeakHashMap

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

  // A stale IME may keep issuing edits and queries after the same EditText moves to another page.
  private inner class PageConnection(input: InputConnection) : InputConnectionWrapper(input, true) {
    override fun closeConnection() {
      if (active.remove(this) == null) return
      try { super.closeConnection() } finally { setTarget(retired) }
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean =
      this in active && beforeLength == 1 && afterLength == 0 && view.eraseMarker() || super.deleteSurroundingText(beforeLength, afterLength)

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean =
      this in active && beforeLength == 1 && afterLength == 0 && view.eraseMarker() ||
        super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)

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

  fun copy(cut: Boolean): Result {
    if (!allowed) return Result.FAILED
    view.finishEditing()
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
    if (cut) {
      // Publishing to Android can itself change the selection or the bound page.
      if (!allowed || view.clipboardNoteId != owner || pageInput != binding) return Result.FAILED
      view.finishEditing()
      if (!allowed || view.pageText !== original || view.clipboardNoteId != owner || pageInput != binding ||
        minOf(view.selectionStart, view.selectionEnd) != start || maxOf(view.selectionStart, view.selectionEnd) != end ||
        !view.replaceSelection(null)) return Result.FAILED
      if (pageInput == binding) lastCut = receipt
    }
    return Result.DONE
  }

  /** There are words which [paste] would take. */
  val hasText: Boolean get() = allowed && try {
    manager?.primaryClip?.let { clip -> clip.itemCount == 1 && clip.getItemAt(0).run { intent == null && uri == null && !text.isNullOrEmpty() } } == true
  } catch (_: RuntimeException) {
    false
  }

  fun paste(plain: Boolean = false, imageOnly: Boolean = false): Result {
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
      return if (photo.offer { allowed && view.onIncomingPhoto?.invoke(it) == true }) Result.DONE else Result.FAILED
    }
    if (imageOnly) return Result.FAILED
    val content = item.text ?: return Result.FAILED
    if (content.isEmpty()) return Result.FAILED
    val fragment = if (plain) PageText(content.toString()) else BodyClipboard.decode(content)
    val rejoin = !plain && lastCut?.matches(clip) == true
    if (fragment.tables.isNotEmpty()) {
      view.finishEditing()
      view.pasteProblem(fragment, rejoin)?.let {
        view.tableTooTall(it)
        return Result.TABLE
      }
    }
    if (!allowed || !view.replaceSelection(fragment, rejoin)) return Result.FAILED
    lastCut = null
    return Result.DONE
  }
}
