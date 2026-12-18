package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.InkJournal.Index
import dev.pampa.pampanotes.core.quaderno.storage.InkJournal.Snapshot

internal fun NoteInfo.allowsInkRecovery() = !locked && trashedAt == null && kind == DocumentKind.NOTE

internal fun NotebookDocument.canJournalInk() = revision > 0 && info.allowsInkRecovery() && draft == null

/** Inspect the accepted page while the weak predecessor is still strongly reachable. No walk of the ink. */
internal fun NotebookDocument.inkAddition(before: NotePage, after: NotePage): PenStroke? {
  val append = after.strokes as? StrokeAppend ?: return null
  if (!canJournalInk() || !append.follows(before.strokes) || append.appended.audio != null ||
    !acceptsHeight(before.height, after.height) || before.text !== after.text || before.images !== after.images ||
    before != after.copy(height = before.height, strokes = before.strokes)) return null
  return append.appended
}

private fun NotebookDocument.acceptsHeight(old: Float, next: Float) =
  old == next || !paginated && next in old..10_000_000f

internal fun Snapshot.installedPrefix(installed: Index): Int {
  if (installed == base.index) return 0
  val through = receipts.singleOrNull { it.candidate == installed }?.through ?: throw StaleRevision()
  require(through - base.afterCommand in 1L..additions.size.toLong())
  return (through - base.afterCommand).toInt()
}

/** The normal ZIP recovery has already chosen the installed generation. A plan alone proves nothing. */
internal fun Snapshot.replay(note: NotebookDocument, installed: Index): NotebookDocument? {
  require(note.canJournalInk() && barrier == null)
  if (note.info.id != base.scope.noteId || note.revision != installed.revision) throw StaleRevision()
  val prefix = installedPrefix(installed)
  if (prefix == additions.size) return null

  val positions = note.pages.indices.associateBy { note.pages[it].id }
  val pages = note.pages.toMutableList()
  val tails = mutableMapOf<Int, MutableList<PenStroke>>()
  var count = pages.sumOf { it.strokes.size.toLong() }
  var points = pages.sumOf { it.strokes.sumOf { stroke -> stroke.points.size.toLong() } }
  for ((offset, change) in additions.withIndex()) {
    require(change.command == base.afterCommand + offset + 1 && change.stroke.audio == null)
    if (offset < prefix) continue
    val position = requireNotNull(positions[change.pageId])
    val page = pages[position]
    require(change.width == null || page.width == change.width)
    require(note.acceptsHeight(page.height, change.height))
    points += change.stroke.points.size
    count++
    require(count <= NotebookDocument.editableStrokes && points <= NotebookDocument.editablePoints)
    val strokes = tails.getOrPut(position) { page.strokes.toMutableList() }
    strokes += change.stroke
    pages[position] = page.copy(strokes = strokes, height = change.height)
  }
  return note.copy(pages = pages, info = note.info.copy(updatedAt = additions.last().updatedAt))
    .also { it.validate() }
}
