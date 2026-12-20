package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.diagnostics.PerfSeries
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.storage.InkJournal.*
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** The current PN snapshot would strand a newer, already durable suffix. Retry with the latest page. */
internal class SupersededInkSnapshot(cause: Exception) : IOException(cause)

/**
 * The UI offers immutable, already accepted additions. Only the PN writer can take both the store
 * lock and [disk], in that order. The independent pump never opens a PN or waits on the editor.
 */
internal class InkRecorder(
  private val store: NotebookStore, private val recovery: InkRecovery, initial: NotebookDocument,
  private val durations: PerfSeries?,
) {
  private val noteId = initial.info.id
  private class Pending(val change: Addition, val timeNs: Long)
  private val queue = ArrayDeque<Pending>()
  // Commands about the voice have no record. The numbers of the run skip them and stay contiguous.
  private val aboutVoice = ArrayDeque<Long>()

  // Only short operations under queue. A gap stops additions, but a subsequent undo must still invalidate the run.
  private var latest = 0L
  private var after = 0L
  private var queuedPoints = 0
  private var accepting = initial.canJournalInk() && initial.inkIndex() != null
  private var began = false
  private var needBarrier = false
  private var overflow = false
  private var pumping = false
  private var detached = false

  // Only I/O workers take disk.
  private val disk = Any()
  private var expected = initial.inkIndex()
  private var planned: Pair<Long, Index>? = null
  private var lease: InkRecovery.Lease? = null
  private var writer: InkJournal.Writer? = null
  // A candidate with none of the run in it, such as the voice alone, cannot have a receipt: those begin at one
  // addition. Until it is installed or refused, the same additions also go into a run over that candidate.
  private var candidate: Index? = null
  private var ahead: InkJournal.Writer? = null
  private var durable = 0L
  private var sealed = false
  private var invalidationPending = false

  fun accepted(
    scope: CoroutineScope, command: Long, note: NotebookDocument, append: NotePage?, timeNs: Long,
    voice: Boolean = false,
  ) {
    synchronized(queue) {
      latest = command
      if (detached) return
      if (voice) {
        aboutVoice.addLast(command)
        return
      }
      val stroke = append?.strokes?.lastOrNull()
      if (stroke == null || !note.canJournalInk()) {
        accepting = false
        if (!began || needBarrier) return
        needBarrier = true
      } else if (!accepting) {
        return
      } else if (queue.size >= MAX_PENDING || stroke.points.size > InkJournalCodec.MAX_POINTS - queuedPoints) {
        // Unrecorded *additions* cannot invalidate the exact prefix we already have.
        accepting = false
        overflow = true
      } else {
        began = true
        queue.addLast(Pending(Addition(command - aboutVoice.size, append.id, append.height, note.info.updatedAt, stroke,
          append.width), timeNs))
        queuedPoints += stroke.points.size
      }
      if (pumping) return
      pumping = true
    }
    scope.launch {
      while (true) {
        synchronized(disk) { drainGroup() }
        synchronized(queue) {
          if (queue.isEmpty() && !needBarrier && !overflow) {
            pumping = false
            return@launch
          }
        }
      }
    }
  }

  private fun start(): InkJournal.Writer {
    val acquired = checkNotNull(recovery.claim(noteId))
    try {
      val journal = acquired.create()
      lease = acquired
      val run = journal.start(Base(acquired.scope, UUID.randomUUID(), checkNotNull(expected), after))
      writer = run
      candidate?.let(::branch)
      return run
    } catch (failure: Exception) {
      if (lease == null) acquired.close()
      throw failure
    }
  }

  /** The run so far, over a candidate which has none of it. Without a run, [start] comes back here. */
  private fun branch(index: Index) {
    ahead = null
    if (writer == null) return
    val owner = checkNotNull(lease)
    val copy = owner.createAhead().start(Base(owner.scope, UUID.randomUUID(), index, after))
    for (group in checkNotNull(owner.existing().read()).additions.chunked(InkJournalCodec.MAX_GROUP)) copy.append(group)
    ahead = copy
  }

  private fun leaveAhead() {
    if (ahead != null) checkNotNull(lease).dropAhead()
    ahead = null
  }

  /** The candidate is installed while the pen goes on: its run becomes the only one. */
  private fun advance() {
    if (ahead == null) return
    try {
      val journal = checkNotNull(lease).advance()
      writer = journal.start(checkNotNull(journal.read()).base)
    } catch (_: Exception) {
      stopAdditions()
    }
    ahead = null
  }

  private fun warn() { runCatching { store.onInkUnavailable?.invoke() } }

  private fun stopAdditions() {
    synchronized(queue) {
      accepting = false
      queue.clear()
      queuedPoints = 0
    }
    warn()
  }

  private fun invalidate() {
    if (sealed) return
    invalidationPending = true
    try {
      leaveAhead()
      writer?.barrier(durable + 1)
      sealed = true
    } catch (_: Exception) {
      warn()
      // The records file can be full or the head may have advanced without acknowledgement.
      // Retiring the whole directory is an independent way to prevent replay.
      try {
        lease?.retire()
        sealed = true
      } catch (_: Exception) {
        // Retry on a subsequent command or when the editor detaches.
        return
      }
    }
    invalidationPending = false
    synchronized(queue) { began = false }
  }

  private fun drainGroup(): Boolean {
    var stop = false
    var warnOverflow = false
    val batch = synchronized(queue) {
      if (queue.isEmpty()) {
        if (!needBarrier && !overflow) return false
        stop = needBarrier
        needBarrier = false
        warnOverflow = overflow
        overflow = false
        emptyList()
      } else List(minOf(queue.size, InkJournalCodec.MAX_GROUP)) {
        queue.removeFirst().also { queuedPoints -= it.change.stroke.points.size }
      }
    }
    if (warnOverflow) warn()
    if (stop) invalidate()
    if (batch.isEmpty()) return true
    try {
      val group = batch.map { it.change }
      (writer ?: start()).append(group)
      ahead?.append(group)
      durable = batch.last().change.command
      if (durations != null) {
        val end = System.nanoTime()
        for (item in batch) durations.record(end - item.timeNs)
      }
      runCatching { store.observeInkCommit?.invoke(durable) }
    } catch (_: Exception) {
      stopAdditions()
    }
    return true
  }

  /** A PN candidate must name its exact prefix even if the pump has already gone further. */
  private fun beforePublication(number: Long, index: Index) = synchronized(disk) {
    val through = synchronized(queue) { number - aboutVoice.count { it <= number } }
    while (durable < through && drainGroup()) { /* drain through the snapshot */ }
    if (invalidationPending) invalidate()
    candidate = null
    if (!sealed && through in after..durable) {
      try {
        if (through > after) {
          checkNotNull(writer).receipt(through, index)
          leaveAhead()
        } else {
          branch(index)
          candidate = index
        }
      } catch (failure: Exception) {
        // Freeze before dropping disk. No newer durable record may be left behind without its receipt.
        stopAdditions()
        if (through < durable) throw SupersededInkSnapshot(failure)
      }
    }
    planned = number to index
  }

  /** A delayed readback may match the logical note but carry a different private receipt. */
  fun reconcile(revision: Long) {
    val index = planned?.second?.takeIf { it.revision == revision } ?: throw StaleRevision()
    recovery.checkGeneration()
    store.verifyInkIndex(noteId, index)
    // The full save checks this fingerprint again under the document lock.
    synchronized(disk) { expected = index }
  }

  fun save(
    number: Long, document: NotebookDocument, assets: Map<String, File>, prepared: (Long) -> Unit,
  ): NotebookDocument {
    val base = expected?.takeIf { it.revision == document.revision }
    val retry = planned?.takeIf { it.first == number }?.second
    val result = store.saveInk(document, assets, prepared, recovery, base, retry) { beforePublication(number, it) }
    synchronized(disk) {
      expected = result.inkIndex()
      planned = null
      val caughtUp = synchronized(queue) {
        (number == latest).also { caught ->
          if (caught) {
            queue.clear()
            queuedPoints = 0
            overflow = false
            needBarrier = false
            began = false
            aboutVoice.clear()
            after = number
            accepting = result.canJournalInk() && expected != null
          }
        }
      }
      if (caughtUp) {
        closeFile(retire = true)
        durable = number
        sealed = false
        invalidationPending = false
      } else if (candidate != null) advance()
      candidate = null
    }
    return result
  }

  /** An editor going away after a failed save leaves its verified prefix for the next process. */
  fun release(retire: Boolean = false) = synchronized(disk) {
    synchronized(queue) { detached = true }
    while (drainGroup()) { /* last accepted commands */ }
    if (invalidationPending) invalidate()
    closeFile(retire)
  }

  private fun closeFile(retire: Boolean) {
    try {
      lease?.use { if (retire) it.retire() }
    } catch (_: Exception) {
      // The note is already published or purged. Stale cleanup is retried at the next opening.
      warn()
    } finally {
      lease = null
      writer = null
      ahead = null
    }
  }

  private companion object { const val MAX_PENDING = 1024 }
}
