package dev.pampa.pampanotes.quaderno.text

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.os.PersistableBundle
import android.text.Editable
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputContentInfo
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.slice
import dev.pampa.pampanotes.quaderno.media.IncomingPhoto
import java.util.WeakHashMap

/** Access the system clipboard only for an explicit edit command. */
internal class NotebookClipboard(private val view: NotebookTextView) {
  private val manager get() = view.context.getSystemService(ClipboardManager::class.java)
  private val active = WeakHashMap<PageConnection, Unit>()
  private val retired by lazy {
    object : BaseInputConnection(View(view.context), true) {
      override fun getEditable(): Editable? = null
      override fun sendKeyEvent(event: KeyEvent): Boolean = false
    }
  }

  fun invalidatePageInput() {
    active.keys.toList().forEach { it.closeConnection() }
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

    override fun commitContent(content: InputContentInfo, flags: Int, opts: Bundle?): Boolean {
      if (this !in active || !view.isEnabled || view.onIncomingPhoto == null) return false
      val photo = IncomingPhoto.fromKeyboard(content, flags) ?: return false
      return photo.offer {
        view.finishEditing()
        this in active && view.onIncomingPhoto?.invoke(it) == true
      }
    }
  }

  fun copy(cut: Boolean): Boolean {
    view.finishEditing()
    val start = minOf(view.selectionStart, view.selectionEnd)
    val end = maxOf(view.selectionStart, view.selectionEnd)
    if (start !in 0 until end || end > view.pageText.value.length) return false
    val clip = view.pageText.slice(start, end)
    val service = manager ?: return false
    try {
      val encoded = TextClipboard.encode(clip)
      if (cut) {
        val copy = TextClipboard.decode(encoded)
        if (copy.value != clip.value || copy.spans != PageTextEditor(clip).runs) return false
      }
      val data = ClipData.newPlainText("", encoded)
      if (view.sensitiveClipboard) {
        data.description.extras = PersistableBundle().apply { putBoolean(EXTRA_IS_SENSITIVE, true) }
      }
      service.setPrimaryClip(data)
    } catch (_: RuntimeException) {
      return false
    }
    if (cut) return view.replaceSelection(null)
    return true
  }

  fun paste(plain: Boolean = false, imageOnly: Boolean = false): Boolean {
    val clip = try {
      manager?.primaryClip
    } catch (_: RuntimeException) {
      null
    } ?: return false
    if (clip.itemCount != 1) return false
    val item = clip.getItemAt(0)
    if (item.intent != null) return false
    if (item.uri != null) {
      if (plain) return false
      val photo = IncomingPhoto.fromClip(clip) ?: return false
      view.finishEditing()
      return photo.offer { view.onIncomingPhoto?.invoke(it) == true }
    }
    if (imageOnly) return false
    val content = item.text ?: return false
    if (content.isEmpty()) return false
    val fragment = if (plain) PageText(content.toString()) else TextClipboard.decode(content)
    return view.replaceSelection(fragment)
  }

  private companion object {
    const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"
  }
}
