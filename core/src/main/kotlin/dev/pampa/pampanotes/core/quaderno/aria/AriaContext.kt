package dev.pampa.pampanotes.core.quaderno.aria

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.isValidUtf16
import java.text.BreakIterator
import java.util.Locale

data class NoteRevision(val id: String, val revision: Long)
data class TextRange(val start: Int, val end: Int)

data class NoteSelection(
  val note: NoteRevision,
  val pageId: String? = null,
  val text: TextRange? = null,
  val area: SheetArea? = null,
  val objects: Set<String> = emptySet(),
) {
  init {
    require(pageId != null || text == null && area == null)
    require(objects.isEmpty() || pageId != null && text == null)
  }
}

data class ContextBudget(val maxUtf16: Int, val maxImages: Int, val maxPixels: Long) {
  init {
    require(maxUtf16 >= 0 && maxImages >= 0 && maxPixels >= 0)
  }
}

class TypedExcerpt(val note: NoteRevision, val pageId: String, val start: Int, val text: String) {
  val end get() = start + text.length
}

data class TypedContext(val excerpts: List<TypedExcerpt>, val utf16: Int, val truncated: Boolean)

data class ChatContext(
  val typed: TypedContext,
  val images: List<LightRegion>,
  val pixels: Long,
  val omittedImages: Int,
  val unavailableImages: Int = 0,
)

data class TranscriptWindow(
  val note: NoteRevision,
  val recordingId: String,
  val versionId: String,
  val interval: AudioAnchor,
)

class SpokenExcerpt(val anchor: TextAnchor, val text: String)

data class TranscriptContext(
  val window: TranscriptWindow,
  val excerpts: List<SpokenExcerpt>,
  val utf16: Int,
  val truncated: Boolean,
)

/** Q10 · Finestra candidata di trascrizione scoperta dai soli metadati/ancore (senza leggere il testo parlato). */
data class TranscriptCandidate(
  val recordingTitle: String,
  val window: TranscriptWindow,
)

object AriaContext {
  const val MAX_WINDOW_MS = 30_000L

  fun shortcut(
    document: NotebookDocument,
    selection: NoteSelection,
    maxUtf16: Int,
    authorized: (NoteRevision) -> Boolean,
  ): TypedContext {
    require(selection.area == null && selection.objects.isEmpty() && authorized(selection.note))
    document.requireCurrent(selection.note)
    val typed = TypedCollector(maxUtf16)
    document.collect(selection.note, listOf(selection), typed, null)
    return typed.result()
  }

  fun chat(
    documents: Map<String, NotebookDocument>,
    selections: List<NoteSelection>,
    budget: ContextBudget,
    authorized: (NoteRevision) -> Boolean,
  ): ChatContext {
    require(selections.isNotEmpty())
    val chosen = selections.groupBy { it.note }
    require(chosen.keys.all(authorized))
    val typed = TypedCollector(budget.maxUtf16)
    val images = RegionCollector(budget)
    for ((note, targets) in chosen) {
      val document = requireNotNull(documents[note.id])
      document.requireCurrent(note)
      document.collect(note, targets, typed, images)
    }
    return ChatContext(typed.result(), images.regions, images.pixels, images.omitted, images.unavailable)
  }

  fun transcript(
    document: NotebookDocument,
    window: TranscriptWindow,
    maxUtf16: Int,
    authorized: (TranscriptWindow) -> Boolean,
  ): TranscriptContext {
    require(maxUtf16 >= 0 && authorized(window))
    document.requireCurrent(window.note)
    val (partId, start, end) = window.interval
    require(start >= 0 && start < end && end - start <= MAX_WINDOW_MS)
    val session = requireNotNull(document.recordings.singleOrNull { it.id == window.recordingId })
    require(session.currentVersion == window.versionId)
    val part = requireNotNull(session.parts.singleOrNull { it.id == partId })
    require(start >= part.effectiveStartMs && end <= part.effectiveEndMs)
    val version = requireNotNull(session.versions.singleOrNull { it.id == window.versionId })
    val selected = version.anchors.filter {
      val time = it.audio
      time.partId == partId && time.startMs in start until end && time.endMs in time.startMs..end
    }.distinct().sortedBy { it.start }
    val excerpts = mutableListOf<SpokenExcerpt>()
    var used = 0
    val boundaries by lazy { version.text.boundaries() }
    for (anchor in selected) {
      require(anchor.start >= (excerpts.lastOrNull()?.anchor?.end ?: 0))
      boundaries.checkRange(anchor.start, anchor.end)
      if (anchor.end - anchor.start > maxUtf16 - used) break
      val text = version.text.substring(anchor.start, anchor.end)
      require(text.isValidUtf16())
      excerpts.add(SpokenExcerpt(anchor, text))
      used += text.length
    }
    if (excerpts.isNotEmpty()) for (other in version.anchors) {
      val index = excerpts.binarySearch {
        when {
          it.anchor.end <= other.start -> -1
          it.anchor.start >= other.end -> 1
          else -> 0
        }
      }
      require(index < 0 || excerpts[index].anchor == other)
    }
    return TranscriptContext(window, excerpts, used, excerpts.size < selected.size)
  }

  private fun NotebookDocument.requireCurrent(note: NoteRevision) {
    require(NotebookDocument.validId(note.id) && note.id == info.id)
    require(revision > 0 && revision == note.revision && draft == null && info.trashedAt == null)
  }

  private fun NotebookDocument.collect(
    note: NoteRevision,
    targets: List<NoteSelection>,
    typed: TypedCollector,
    images: RegionCollector?,
  ) {
    require(pages.size in 1..NotebookDocument.MAX_PAGES && (paginated || pages.size == 1))
    val byId = pages.associateBy { it.id }
    require(byId.size == pages.size)
    val chosen = targets.filter { it.pageId != null }.groupBy { it.pageId }
    for (id in chosen.keys.ifEmpty { byId.keys }) {
      val page = requireNotNull(byId[id])
      require(NotebookDocument.validId(page.id))
      val narrow = chosen[id].orEmpty().filter { it.text != null || it.area != null || it.objects.isNotEmpty() }
      if (narrow.isEmpty()) {
        val text = page.text.value
        if (text.isNotEmpty()) typed.add(note, page, listOf(TextRange(0, text.length)))
        images?.add(note, page, paginated, null, missingMedia)
      } else {
        val ranges = narrow.mapNotNull { it.text }
        if (ranges.isNotEmpty()) typed.add(note, page, ranges)
        for (request in narrow.distinct()) {
          if (request.area == null && request.objects.isEmpty()) continue
          val content = page.onlyObjects(request.objects)
          images?.add(note, content, paginated, request.area, missingMedia, request.objects)
        }
      }
    }
  }
}

internal fun NotePage.onlyObjects(ids: Set<String>): NotePage {
  if (ids.isEmpty()) return this
  val ink = strokes.filter { it.id in ids }
  val pictures = images.filter { it.id in ids }
  require(ink.size + pictures.size == ids.size) { "Selection is no longer available" }
  return copy(text = PageText(), strokes = ink, images = pictures, pdf = null, paper = Paper.PLAIN)
    .withPaperTemplate(PaperTemplate.STANDARD)
}

private fun String.boundaries() = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(this@boundaries) }

private fun BreakIterator.checkRange(start: Int, end: Int) {
  require(start >= 0 && start < end && end <= text.endIndex && isBoundary(start) && isBoundary(end))
}

private class TypedCollector(private val limit: Int) {
  private val excerpts = mutableListOf<TypedExcerpt>()
  private var used = 0
  private var truncated = false

  init {
    require(limit >= 0)
  }

  fun add(note: NoteRevision, page: NotePage, ranges: List<TextRange>) {
    val body = page.text.value
    val boundaries = body.boundaries()
    val merged = mutableListOf<TextRange>()
    for (range in ranges.sortedBy { it.start }) {
      boundaries.checkRange(range.start, range.end)
      val last = merged.lastOrNull()
      if (last == null || range.start > last.end) merged.add(range)
      else if (range.end > last.end) merged[merged.lastIndex] = TextRange(last.start, range.end)
    }
    for ((start, requestedEnd) in merged) {
      if (truncated) break
      var end = requestedEnd
      if (end - start > limit - used) {
        truncated = true
        end = start + (limit - used)
        if (!boundaries.isBoundary(end)) end = boundaries.preceding(end)
      }
      if (end <= start) continue
      val text = body.substring(start, end)
      require(text.isValidUtf16())
      excerpts.add(TypedExcerpt(note, page.id, start, text))
      used += text.length
    }
  }

  fun result() = TypedContext(excerpts, used, truncated)
}
