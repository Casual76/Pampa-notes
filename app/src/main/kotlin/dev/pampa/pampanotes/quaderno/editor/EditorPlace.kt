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
import dev.pampa.pampanotes.quaderno.tools.EditorTool

/** Only the writing tools follow ⇄ to another note; transient ones return to the pen. */
internal fun EditorTool.keptAcrossSwitch(): EditorTool = when (this) {
  EditorTool.PEN, EditorTool.HIGHLIGHTER, EditorTool.TAPE -> this
  EditorTool.ERASER, EditorTool.LASSO, EditorTool.LASER, EditorTool.TEXT -> EditorTool.PEN
}

/**
 * How one opening of a note was being read or written: reading mode, manual sheet theme, active tool, uncovered study
 * tapes and the text cursor. The owner of the session holds it in memory, where it outlives a rotation. Only an open
 * note also leaves it in the saved state (D54), for a process which comes back: no text, just where it was.
 */
internal class EditorPlace(
  readingOnly: Boolean = false,
  val cursor: PageCursor = PageCursor(),
  chosenDark: Boolean? = null,
  tool: EditorTool = EditorTool.PEN,
  revealedTapes: Map<String, Set<String>> = emptyMap(),
) {
  var readingOnly by mutableStateOf(readingOnly)
  var chosenDark by mutableStateOf(chosenDark)
  var tool by mutableStateOf(tool)
  var revealedTapes: Map<String, Set<String>> = capTapes(revealedTapes)
    private set
  /** Text which has just come from another app, to be shown once. */
  var arrival by mutableStateOf<TextMatch?>(null)

  // Solo per questa apertura. Né gli oggetti né le anteprime entrano nei due salvataggi qui sotto.
  var group by mutableStateOf<LassoDraft?>(null)
  var photo by mutableStateOf<PhotoDraft?>(null)

  fun keepTapes(tapes: Map<String, Set<String>>, activePageId: String? = null) {
    revealedTapes = capTapes(tapes, activePageId)
  }

  /** Study mode, manual sheet theme and writing tool carried over ⇄ to another existing note. */
  fun carried(): EditorPlace = EditorPlace(
    readingOnly = readingOnly,
    chosenDark = chosenDark,
    tool = tool.keptAcrossSwitch(),
  )

  /** Same note reopened after a refused ⇄: keeps its own state, dropping anything no longer on the note. */
  fun reopen(note: NotebookDocument): EditorPlace {
    val keptCursor = if (note.pages.any { it.id == cursor.page }) cursor else PageCursor()
    return EditorPlace(
      readingOnly = readingOnly,
      cursor = keptCursor,
      chosenDark = chosenDark,
      tool = tool,
      revealedTapes = filterTapes(note, revealedTapes),
    )
  }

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

  fun save(note: NotebookDocument, page: Int): Bundle {
    if (note.info.locked) return Bundle.EMPTY
    val (start, end) = cursor.ends()
    val saved = bundleOf(NOTE to note.info.id, PAGE to page, READING to readingOnly, CURSOR_PAGE to cursor.page,
      CURSOR to intArrayOf(start, end), TYPING to cursor.focused, TEXT to note.textMark(cursor.page))
    chosenDark?.let { saved.putBoolean(DARK, it) }
    // The same note comes back as it was left, also in the middle of a sentence: only another note begins from the pen.
    if (tool != EditorTool.PEN) saved.putString(TOOL, tool.name)
    packTapes(note, revealedTapes, note.pages.getOrNull(page)?.id)?.let { saved.putBundle(TAPES, it) }
    return saved
  }

  companion object {
    const val MAX_REVEALED_TAPES = 256
    private const val NOTE = "note"
    private const val PAGE = "page"
    private const val READING = "reading"
    private const val DARK = "dark"
    private const val TOOL = "tool"
    private const val TAPES = "tapes"
    private const val CURSOR_PAGE = "cursorPage"
    private const val CURSOR = "cursor"
    private const val TYPING = "typing"
    private const val TEXT = "text"

    /** Tells one text from another without keeping any of it. The revision also changes for ink, or for a late save. */
    private fun NotebookDocument.textMark(page: String): IntArray? =
      pages.firstOrNull { it.id == page }?.text?.value?.let { intArrayOf(it.length, it.hashCode()) }

    fun noteOf(saved: Bundle): String? = saved.getString(NOTE)

    fun capTapes(tapes: Map<String, Set<String>>, activePageId: String? = null): Map<String, Set<String>> {
      if (tapes.isEmpty()) return emptyMap()
      var remaining = MAX_REVEALED_TAPES
      return buildMap {
        fun takePage(pageId: String, ids: Set<String>) {
          if (remaining <= 0 || ids.isEmpty()) return
          val kept = if (ids.size <= remaining) ids.toSet() else ids.asSequence().take(remaining).toSet()
          if (kept.isNotEmpty()) {
            put(pageId, kept)
            remaining -= kept.size
          }
        }
        if (activePageId != null) tapes[activePageId]?.let { takePage(activePageId, it) }
        for ((pageId, ids) in tapes) if (pageId != activePageId) takePage(pageId, ids)
      }
    }

    fun filterTapes(note: NotebookDocument, tapes: Map<String, Set<String>>, activePageId: String? = null): Map<String, Set<String>> {
      if (tapes.isEmpty()) return emptyMap()
      var remaining = MAX_REVEALED_TAPES
      return buildMap {
        fun takePage(page: NotePage) {
          if (remaining <= 0) return
          val wanted = tapes[page.id] ?: return
          if (wanted.isEmpty()) return
          val present = page.strokes.asSequence().filter { it.brush == Brush.TAPE }.mapTo(hashSetOf()) { it.id }
          val kept = linkedSetOf<String>()
          for (id in wanted) {
            if (remaining <= 0) break
            if (id in present && kept.add(id)) remaining--
          }
          if (kept.isNotEmpty()) put(page.id, kept)
        }
        if (activePageId != null) note.pages.firstOrNull { it.id == activePageId }?.let(::takePage)
        for (page in note.pages) if (page.id != activePageId) takePage(page)
      }
    }

    fun packTapes(note: NotebookDocument, tapes: Map<String, Set<String>>, activePageId: String? = null): Bundle? {
      if (note.info.locked || tapes.isEmpty()) return null
      val valid = filterTapes(note, tapes, activePageId)
      if (valid.isEmpty()) return null
      return Bundle().apply {
        for ((pageId, ids) in valid) putStringArrayList(pageId, ArrayList(ids))
      }
    }

    fun unpackTapes(saved: Bundle?, note: NotebookDocument): Map<String, Set<String>> {
      if (saved == null || note.info.locked || saved.isEmpty) return emptyMap()
      var remaining = MAX_REVEALED_TAPES
      return buildMap {
        for (page in note.pages) {
          if (remaining <= 0) break
          val wanted = saved.getStringArrayList(page.id) ?: continue
          if (wanted.isEmpty()) continue
          val present = page.strokes.asSequence().filter { it.brush == Brush.TAPE }.mapTo(hashSetOf()) { it.id }
          val kept = linkedSetOf<String>()
          for (id in wanted) {
            if (remaining <= 0) break
            if (id in present && kept.add(id)) remaining--
          }
          if (kept.isNotEmpty()) put(page.id, kept)
        }
      }
    }

    fun saveReferenceTapes(note: NotebookDocument, tapes: Map<String, Set<String>>): Bundle {
      if (note.info.locked) return Bundle.EMPTY
      val packed = packTapes(note, tapes) ?: return Bundle.EMPTY
      return bundleOf(NOTE to note.info.id, TAPES to packed)
    }

    fun restoreReferenceTapes(saved: Bundle?, note: NotebookDocument): Map<String, Set<String>> {
      if (saved == null || note.info.locked || saved.getString(NOTE) != note.info.id) return emptyMap()
      return unpackTapes(saved.getBundle(TAPES), note)
    }

    fun restore(saved: Bundle?, note: NotebookDocument): EditorPlace? {
      if (saved == null || note.info.locked || saved.getString(NOTE) != note.info.id) return null
      val page = saved.getString(CURSOR_PAGE).orEmpty()
      val ends = saved.getIntArray(CURSOR)?.takeIf { it.size == 2 }
      // In a text which changed elsewhere the same numbers select other words, and the first key would replace them.
      if (ends != null && !saved.getIntArray(TEXT).contentEquals(note.textMark(page))) ends[0] = ends[1]
      val cursor = if (ends == null || note.pages.none { it.id == page }) PageCursor()
        else PageCursor(page, ends, saved.getBoolean(TYPING))
      val dark = if (saved.containsKey(DARK)) saved.getBoolean(DARK) else null
      val tool = saved.getString(TOOL)?.let { name -> EditorTool.entries.firstOrNull { it.name == name } } ?: EditorTool.PEN
      val tapes = unpackTapes(saved.getBundle(TAPES), note)
      return EditorPlace(saved.getBoolean(READING), cursor, dark, tool, tapes)
    }

    /** The page now where the one on screen was, if that one has gone meanwhile. */
    fun pageNear(saved: Bundle?, note: NotebookDocument): String? =
      if (saved == null || saved.getString(NOTE) != note.info.id) null
      else note.pages[saved.getInt(PAGE).coerceIn(note.pages.indices)].id

    /** An editor without an owner keeps its place by itself. */
    val saver = listSaver<EditorPlace, Any>(
      save = { place ->
        val dark = when (place.chosenDark) { null -> -1; false -> 0; true -> 1 }
        val tapes = capTapes(place.revealedTapes)
        buildList {
          add(place.readingOnly)
          add(dark)
          add(place.tool.name)
          add(tapes.size)
          for ((pageId, ids) in tapes) {
            add(pageId)
            add(ids.size)
            addAll(ids)
          }
          @Suppress("UNCHECKED_CAST")
          addAll(with(PageCursor.saver) { save(place.cursor) as List<Any> })
        }
      },
      restore = { data ->
        var i = 0
        val reading = data[i++] as Boolean
        val dark = when (data[i++] as Int) { 0 -> false; 1 -> true; else -> null }
        val tool = (data[i++] as? String)?.let { name -> EditorTool.entries.firstOrNull { it.name == name } } ?: EditorTool.PEN
        val pageCount = data[i++] as Int
        val tapes = buildMap {
          repeat(pageCount) {
            val pageId = data[i++] as String
            val idCount = data[i++] as Int
            val ids = LinkedHashSet<String>(idCount)
            repeat(idCount) { ids += data[i++] as String }
            if (ids.isNotEmpty()) put(pageId, ids)
          }
        }
        EditorPlace(reading, PageCursor.saver.restore(data.drop(i))!!, dark, tool, tapes)
      },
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
