package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.InkJournal.Addition
import dev.pampa.pampanotes.core.quaderno.storage.InkJournal.Edit
import dev.pampa.pampanotes.core.quaderno.storage.InkJournal.Index
import dev.pampa.pampanotes.core.quaderno.storage.InkJournal.Snapshot
import dev.pampa.pampanotes.core.quaderno.voice.within

internal fun NoteInfo.allowsInkRecovery() = !locked && trashedAt == null && kind == DocumentKind.NOTE

internal fun NotebookDocument.canJournalInk() = revision > 0 && info.allowsInkRecovery()

/** Inspect the accepted page while the weak predecessor is still strongly reachable. No walk of the ink. */
internal fun NotebookDocument.inkAddition(before: NotePage, after: NotePage): PenStroke? {
  val append = after.strokes as? StrokeAppend ?: return null
  if (!canJournalInk() || !append.follows(before.strokes) ||
    !acceptsHeight(before.height, after.height) || before.text !== after.text || before.images !== after.images ||
    before != after.copy(height = before.height, strokes = before.strokes)) return null
  return append.appended
}

private fun NotebookDocument.acceptsHeight(old: Float, next: Float) =
  old == next || !paginated && next in old..10_000_000f

internal class InkChanges(val edit: Edit?, val additions: List<Addition>, val full: Boolean) {
  val hasInk get() = additions.isNotEmpty() || edit?.removed?.isNotEmpty() == true
  val apart get() = edit?.separate == true
}

/** The very same strokes on the very same sheets, whatever else has changed. No walk of the ink. */
internal fun NotebookDocument.sameInk(other: NotebookDocument) = pages.size == other.pages.size && pages.indices.all {
  val page = pages[it]
  val before = other.pages[it]
  page === before || page.id == before.id && page.strokes === before.strokes && page.height == before.height && page.width == before.width
}

/** I/O only. Replay can remove old strokes and append a tail, but cannot move the ink between other objects. */
internal fun NotebookDocument.inkChangesSince(base: NotebookDocument): InkChanges {
  require(canJournalInk() && base.canJournalInk() && info.id == base.info.id)
  var separate = paginated != base.paginated || pages.size != base.pages.size ||
    info != base.info.copy(updatedAt = info.updatedAt)
  val previous = base.pages.associateBy { it.id }
  val removed = linkedSetOf<String>()
  val additions = mutableListOf<Addition>()
  var points = 0
  var full = false
  var height: Float? = null
  for ((position, page) in pages.withIndex()) {
    val old = previous[page.id]
    if (base.pages.getOrNull(position)?.id != page.id) separate = true
    if (old === page) continue
    if (old == null || page.copy(strokes = old.strokes, height = old.height) != old) separate = true
    if (old != null && page.height != old.height) {
      if (paginated) separate = true else height = page.height
    }
    val before = old?.strokes.orEmpty()
    val now = page.strokes
    if (before === now) continue
    var start = 0
    while (start < minOf(before.size, now.size) && before[start] == now[start]) start++
    // Keep an erase near the top of a very large sheet from indexing every unchanged line below it.
    var end = before.size
    var currentEnd = now.size
    while (end > start && currentEnd > start && before[end - 1] == now[currentEnd - 1]) {
      end--
      currentEnd--
    }
    val positions = if (start < currentEnd && start < end)
      (start until end).associateBy { before[it].id } else emptyMap()
    var kept = start
    var appending = false
    fun removeUntil(end: Int) {
      while (kept < end && !separate) {
        if (removed.size == InkJournalCodec.MAX_RECORDS) separate = true else removed += before[kept++].id
      }
    }
    for (i in start until currentEnd) {
      val stroke = now[i]
      val at = positions[stroke.id]
      if (at != null && before[at] == stroke) {
        if (appending || at < kept) separate = true
        removeUntil(at)
        kept = at + 1
      } else {
        appending = true
        if (additions.size >= InkJournalCodec.MAX_RECORDS - 1 ||
          stroke.points.size > InkJournalCodec.MAX_POINTS - points) {
          full = true
          break
        }
        points += stroke.points.size
        additions += Addition(additions.size + 1L, page.id, page.height, info.updatedAt, stroke, page.width)
      }
    }
    if (full) break
    if (appending && currentEnd < now.size) separate = true
    removeUntil(end)
  }
  val edit = when {
    separate || full -> Edit(info.updatedAt, true, emptySet(), null)
    removed.isNotEmpty() || height != null -> Edit(info.updatedAt, false, removed, height)
    else -> null
  }
  return InkChanges(edit, additions, full)
}

internal fun Snapshot.installedPrefix(installed: Index): Int {
  if (installed == base.index) return 0
  val through = receipts.singleOrNull { it.candidate == installed }?.through ?: throw StaleRevision()
  val first = if (edit == null) 1L else 0L
  require(through - base.afterCommand in first..additions.size.toLong())
  return (through - base.afterCommand).toInt()
}

/** What an open draft may still hold. The end of the recording gives the actual limit. */
private const val DRAFT_MS = 86_400_000L

/** The normal ZIP recovery has already chosen the installed generation. A plan alone proves nothing. */
internal fun Snapshot.replay(note: NotebookDocument, installed: Index): NotebookDocument? {
  require(note.canJournalInk() && barrier == null)
  if (note.info.id != base.scope.noteId || note.revision != installed.revision) throw StaleRevision()
  val prefix = installedPrefix(installed)
  val correction = edit?.takeIf { installed == base.index }
  require(correction?.separate != true)
  if (prefix == additions.size && correction == null) return null

  // The same rule as the end of a recording: a stroke never depends on what became of its voice.
  val voices = note.recordings.flatMap { it.parts }.associateTo(hashMapOf()) { it.id to it.durationMs }
  note.draft?.let { voices[it.partId] = DRAFT_MS }
  val positions = note.pages.indices.associateBy { note.pages[it].id }
  val pages = note.pages.toMutableList()
  if (correction != null) {
    val missing = correction.removed.toMutableSet()
    for ((i, page) in pages.withIndex()) {
      if (missing.isEmpty()) break
      if (page.strokes.any { it.id in missing }) {
        pages[i] = page.copy(strokes = page.strokes.filterNot { missing.remove(it.id) })
      }
    }
    require(missing.isEmpty())
    correction.height?.let {
      require(!note.paginated)
      pages[0] = pages.single().copy(height = it)
    }
  }
  val tails = mutableMapOf<Int, MutableList<PenStroke>>()
  var count = pages.sumOf { it.strokes.size.toLong() }
  var points = pages.sumOf { it.strokes.sumOf { stroke -> stroke.points.size.toLong() } }
  for ((offset, change) in additions.withIndex()) {
    require(change.command == base.afterCommand + offset + 1)
    if (offset < prefix) continue
    val position = requireNotNull(positions[change.pageId])
    val page = pages[position]
    require(change.width == null || page.width == change.width)
    require(note.acceptsHeight(page.height, change.height))
    points += change.stroke.points.size
    count++
    require(count <= NotebookDocument.editableStrokes && points <= NotebookDocument.editablePoints)
    val strokes = tails.getOrPut(position) { page.strokes.toMutableList() }
    val moment = change.stroke.audio?.let { it.within(voices[it.partId] ?: 0L) }
    strokes += if (moment === change.stroke.audio) change.stroke else change.stroke.copy(audio = moment)
    pages[position] = page.copy(strokes = strokes, height = change.height)
  }
  val updatedAt = additions.lastOrNull()?.updatedAt ?: checkNotNull(correction).updatedAt
  return note.copy(pages = pages, info = note.info.copy(updatedAt = updatedAt))
    .also { it.validate() }
}
