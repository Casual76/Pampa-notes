package dev.pampa.pampanotes.quaderno.editor

import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.core.os.bundleOf
import dev.pampa.pampanotes.core.quaderno.editing.TextMatch
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageImage

/**
 * How one opening of a note was being read or written: reading mode and the text cursor. The owner of the session holds
 * it in memory, where it outlives a rotation. Only an open note also leaves it in the saved state (D54), for a process
 * which comes back: no text, just where it was.
 */
internal class EditorPlace(readingOnly: Boolean = false, val cursor: PageCursor = PageCursor()) {
  var readingOnly by mutableStateOf(readingOnly)
  /** Text which has just come from another app, to be shown once. */
  var arrival by mutableStateOf<TextMatch?>(null)

  // Solo per questa apertura. Né gli oggetti né le anteprime entrano nei due salvataggi qui sotto.
  var group by mutableStateOf<LassoDraft?>(null)
  var photo by mutableStateOf<PhotoDraft?>(null)

  fun select(page: NotePage, ids: Set<String>) {
    val previous = group
    if (previous != null && previous.ids == ids && previous.matches(page)) return
    group = if (ids.isEmpty()) null else LassoDraft(page, ids)
  }

  fun follow(page: NotePage) {
    if (group?.matches(page) == false) group = null
    if (photo?.matches(page) == false) photo = null
  }

  fun clearObjects() {
    group = null
    photo = null
  }

  fun save(note: NotebookDocument, page: Int): Bundle = cursor.ends().let { (start, end) ->
    bundleOf(NOTE to note.info.id, PAGE to page, READING to readingOnly, CURSOR_PAGE to cursor.page,
      CURSOR to intArrayOf(start, end), TYPING to cursor.focused, TEXT to note.textMark(cursor.page))
  }

  companion object {
    private const val NOTE = "note"
    private const val PAGE = "page"
    private const val READING = "reading"
    private const val CURSOR_PAGE = "cursorPage"
    private const val CURSOR = "cursor"
    private const val TYPING = "typing"
    private const val TEXT = "text"

    /** Tells one text from another without keeping any of it. The revision also changes for ink, or for a late save. */
    private fun NotebookDocument.textMark(page: String): IntArray? =
      pages.firstOrNull { it.id == page }?.text?.value?.let { intArrayOf(it.length, it.hashCode()) }

    fun noteOf(saved: Bundle): String? = saved.getString(NOTE)

    fun restore(saved: Bundle?, note: NotebookDocument): EditorPlace? {
      if (saved == null || note.info.locked || saved.getString(NOTE) != note.info.id) return null
      val page = saved.getString(CURSOR_PAGE).orEmpty()
      val ends = saved.getIntArray(CURSOR)?.takeIf { it.size == 2 }
      // In a text which changed elsewhere the same numbers select other words, and the first key would replace them.
      if (ends != null && !saved.getIntArray(TEXT).contentEquals(note.textMark(page))) ends[0] = ends[1]
      val cursor = if (ends == null || note.pages.none { it.id == page }) PageCursor()
        else PageCursor(page, ends, saved.getBoolean(TYPING))
      return EditorPlace(saved.getBoolean(READING), cursor)
    }

    /** The page now where the one on screen was, if that one has gone meanwhile. */
    fun pageNear(saved: Bundle?, note: NotebookDocument): String? =
      if (saved == null || saved.getString(NOTE) != note.info.id) null
      else note.pages[saved.getInt(PAGE).coerceIn(note.pages.indices)].id

    /** An editor without an owner keeps its place by itself. */
    val saver = listSaver<EditorPlace, Any>(
      save = { place -> listOf(place.readingOnly) + with(PageCursor.saver) { save(place.cursor) as List<Any> } },
      restore = { data -> EditorPlace(data[0] as Boolean, PageCursor.saver.restore(data.drop(1))!!) },
    )
  }
}

/** Un id può tornare con Annulla. Il lazo è per i tratti e le foto che aveva preso. */
internal class LassoDraft(page: NotePage, val ids: Set<String>) {
  private val pageId = page.id
  private val images = page.images.asSequence().filter { it.id in ids && !it.locked }.associateBy { it.id }
  private val strokes = if (images.size == ids.size) emptyMap() else page.strokes.asSequence().filter { it.id in ids }.associateBy { it.id }
  // La pagina cambia a ogni lettera, l'inchiostro no: centomila tratti si riguardano solo quando è cambiato lui.
  private var knownStrokes = page.strokes
  private var knownImages = page.images
  var adjustment by mutableStateOf<SelectionAdjustment?>(null)

  fun matches(page: NotePage): Boolean {
    if (page.id != pageId) return false
    if (page.strokes !== knownStrokes && strokes.isNotEmpty() && page.strokes.count { strokes[it.id] === it } != strokes.size) return false
    if (page.images !== knownImages && page.images.count { images[it.id] === it } != images.size) return false
    knownStrokes = page.strokes
    knownImages = page.images
    return true
  }
}

internal class SelectionAdjustment {
  var size by mutableFloatStateOf(100f)
  var angle by mutableFloatStateOf(0f)
  var tint by mutableStateOf<Int?>(null)
  var widthOverride by mutableStateOf<Float?>(null)
  var brushOverride by mutableStateOf<Brush?>(null)
}

internal class PhotoDraft(val pageId: String, val image: PageImage) {
  var crop by mutableStateOf(image.crop)
  var scale by mutableFloatStateOf(1f)
  var rotation by mutableFloatStateOf(image.rotation)
  var locked by mutableStateOf(image.locked)

  fun matches(page: NotePage) = page.id == pageId && page.images.any { it === image }
}
