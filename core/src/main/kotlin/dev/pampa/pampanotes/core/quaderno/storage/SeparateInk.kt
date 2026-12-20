package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import java.io.IOException
import java.util.UUID

internal data class InkRun(val session: UUID, val included: Int) {
  init { require(included in 0..InkJournalCodec.MAX_RECORDS) }
  val suffix get() = if (included == 0) session.toString() else "$session.$included"
}

/** A prompt is bound to the session that drew the strokes and the exact PN seen by the user. */
class SeparateInk internal constructor(
  internal val library: InkRecovery, internal val sourceId: String,
  internal val index: InkJournal.Index, internal val run: InkRun,
) {
  private val session get() = run.session

  fun postpone() { library.postpone(sourceId, run) }

  // The first lab format lacked a width. Preserve off-centre strokes within the PN paper limit.
  private fun inferredWidth(strokes: List<PenStroke>): Float {
    var right = 1080f
    for (stroke in strokes) {
      val points = stroke.points
      for (i in 0 until points.size) right = maxOf(right, points.x(i) + stroke.width)
    }
    return right.coerceAtMost(100_000f)
  }

  // A retry after the new note was installed must find the same destination.
  private fun copyId(label: String) = UUID.nameUUIDFromBytes("ink-copy-$session-$label".encodeToByteArray()).toString()
  internal val destination = copyId("note")

  internal fun copy(snapshot: InkJournal.Snapshot, folder: String, title: String): NotebookDocument {
    require(snapshot.base.session == session && snapshot.base.scope.noteId == sourceId)
    require(snapshot.barrier == null && run.included < snapshot.additions.size)
    require(run.included == 0 || snapshot.receipts.any { it.through == snapshot.base.afterCommand + run.included })
    val tail = snapshot.additions.drop(run.included)
    val groups = tail.groupBy { it.pageId }
    val pages = groups.map { (id, changes) ->
      val width = changes.first().width
      var height = 0f
      val strokes = changes.map { addition ->
        require(width == addition.width && addition.height >= height)
        height = addition.height
        // The voice stays with the original note.
        addition.stroke.copy(id = copyId("stroke-${addition.stroke.id}"), audio = null)
      }
      NotePage(id = copyId("page-$id"), width = width ?: inferredWidth(strokes), height = height, strokes = strokes)
    }
    val info = NoteInfo(id = destination, title = title, folderId = folder,
      createdAt = tail.first().updatedAt, updatedAt = tail.last().updatedAt)
    return NotebookDocument(info = info, pages = pages, paginated = pages.size > 1).also { it.validate() }
  }
}

class InkRecoveryPending : IOException("Pending notebook recovery")
