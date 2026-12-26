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
 * The UI offers immutable pages and additions. Only the PN writer can take both the store
 * lock and [disk], in that order. The independent pump never opens a PN or waits on the editor.
 */
internal class InkRecorder(
  private val store: NotebookStore, private val recovery: InkRecovery, initial: NotebookDocument,
  private val durations: PerfSeries?,
) {
  private val noteId = initial.info.id
  private class Pending(val change: Addition, val timeNs: Long)
  private val gate = Any()
  private var queue = ArrayDeque<Pending>()
  private var tip = initial
  private var tipNumber = 0L
  // Also what was not accepted: once the disk answers again the comparison starts from here.
  private var newest = initial
  private var newestNumber = 0L
  private var refresh = false
  // Commands about the voice have no record. The numbers of the run skip them and stay contiguous.
  private val aboutVoice = ArrayDeque<Long>()

  // Only short operations under gate. A change of protection stops even the comparison of pages.
  private var latest = 0L
  private var after = 0L
  private var queuedPoints = 0
  private var enabled = initial.canJournalInk() && initial.inkIndex() != null
  private var accepting = enabled
  private var needBarrier = false
  private var overflow = false
  private var pumping = false
  private var detached = false

  // Only I/O workers take disk.
  private val disk = Any()
  private var expected = initial.inkIndex()
  private var installed = initial
  private class Plan(val number: Long, val index: Index, val document: NotebookDocument)
  private var planned: Plan? = null
  private var mixed = false
  private var recorded = initial
  /** The runs hold all of [recorded]. After a failure it can be ahead of them: more strokes in a branch are not a loss, fewer are. */
  private var intact = true
  /** What the runs say of their own strokes: only for a copy, or for the note. */
  private var apart = false
  private var aheadApart = false
  private var lease: InkRecovery.Lease? = null
  private var writer: InkJournal.Writer? = null
  private var fallback: InkRun? = null
  private var fallbackThrough = 0L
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
    synchronized(gate) {
      latest = command
      if (detached || !enabled) return
      if (!voice) {
        newest = note
        newestNumber = command - aboutVoice.size
      }
      val stroke = append?.strokes?.lastOrNull()
      if (!note.canJournalInk()) {
        enabled = false
        accepting = false
        needBarrier = true
      } else if (voice) {
        aboutVoice.addLast(command)
        return
      } else if (stroke == null) {
        // One immutable snapshot supersedes the pending queue, including earlier edits and undos.
        queue = ArrayDeque()
        queuedPoints = 0
        refresh = true
        accepting = true
      } else if (!accepting) {
        return
      } else if (queue.size >= MAX_PENDING || stroke.points.size > InkJournalCodec.MAX_POINTS - queuedPoints) {
        // Unrecorded *additions* cannot invalidate the exact prefix we already have.
        accepting = false
        overflow = true
      } else {
        queue.addLast(Pending(Addition(command - aboutVoice.size, append.id, append.height, note.info.updatedAt, stroke,
          append.width), timeNs))
        queuedPoints += stroke.points.size
      }
      if (accepting) {
        tip = note
        tipNumber = command - aboutVoice.size
      }
      if (pumping) return
      pumping = true
    }
    scope.launch {
      while (true) {
        synchronized(disk) { drainGroup() }
        synchronized(gate) {
          if (queue.isEmpty() && !refresh && !needBarrier && !overflow) {
            pumping = false
            return@launch
          }
        }
      }
    }
  }

  private fun owner(): InkRecovery.Lease {
    lease?.let { return it }
    val acquired = checkNotNull(recovery.claim(noteId))
    try {
      acquired.create()
      lease = acquired
      return acquired
    } catch (failure: Exception) {
      acquired.close()
      throw failure
    }
  }

  private fun start(): InkJournal.Writer {
    val acquired = owner()
    val run = acquired.existing().start(Base(acquired.scope, UUID.randomUUID(), checkNotNull(expected), after))
    writer = run
    apart = false
    candidate?.let(::branch)
    return run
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
    if (ahead == null) return
    ahead = null
    checkNotNull(lease).dropAhead()
  }

  /** The candidate is installed while the pen goes on: its run becomes the only one. */
  private fun advance() {
    val next = ahead ?: return
    try {
      check(next.base.index == expected)
      writer = checkNotNull(lease).advance().start(next.base)
      apart = aheadApart
    } catch (_: Exception) {
      stopAdditions()
    }
    ahead = null
  }

  private fun warn() { runCatching { store.onInkUnavailable?.invoke() } }

  private fun stopAdditions() {
    synchronized(gate) {
      if (!refresh) {
        accepting = false
        queue.clear()
        queuedPoints = 0
      }
    }
    warn()
  }

  private fun invalidate() {
    if (sealed && fallback == null) return
    invalidationPending = true
    try {
      forgetFallback()
      ahead = null
      lease?.dropAhead()
      writer?.stop() ?: lease?.retire()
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
  }

  private fun forgetFallback() {
    val run = fallback ?: return
    checkNotNull(lease).finishSeparate(run)
    fallback = null
  }

  /**
   * The disk refused even the replacement. The previous run may include undone ink: offer it only apart.
   * [over]: the candidate has its new run already, and is right without it.
   */
  private fun preservePrevious(over: Boolean) {
    val owner = lease ?: return
    if (writer == null) return
    try {
      owner.present() // Discard incomplete staging before moving the original out of its path.
      if (!over) {
        owner.dropAhead()
        ahead = null
      }
      val previous = checkNotNull(owner.existing().read())
      val prefix = previous.installedPrefix(checkNotNull(expected))
      if (previous.barrier == null && prefix < previous.additions.size) {
        val run = InkRun(previous.base.session, prefix)
        owner.setAside(run)
        fallback = run
        fallbackThrough = durable
        writer = null
        sealed = true
      } else invalidate()
    } catch (_: Exception) {
      invalidate()
    }
  }

  /** A receipt cannot describe a candidate which includes an undone stroke. Keep its own difference. */
  private fun branch(plan: Plan, changes: InkChanges) {
    if (writer == null && !changes.hasInk) return
    // Alone, a run over a candidate which was never installed would be taken for the good one.
    if (writer == null) replacePrimary(recorded.inkChangesSince(installed))
    try {
      ahead = owner().replace(plan.index, changes, forward = true)
      aheadApart = changes.apart
    } catch (failure: Exception) {
      // The new primary already has the survivors. A different installed index will send them aside.
      ahead = null
      lease?.dropAhead()
      throw failure
    }
    if (changes.full) stopAdditions()
  }

  private fun replacePrimary(changes: InkChanges) {
    writer = owner().replace(checkNotNull(expected), changes, forward = false)
    apart = changes.apart
  }

  private fun rewrite(note: NotebookDocument) {
    val again = mixed && intact && note.sameInk(recorded)
    mixed = true
    candidate = null
    val changes = note.inkChangesSince(installed)
    val plan = planned
    val next = plan?.let { note.inkChangesSince(it.document) }
    // Typing on its own needs no journal. The first subsequent pen lift comes back here.
    if (writer == null && !changes.hasInk && next?.hasInk != true) {
      forgetFallback()
      return
    }
    // A letter changes none of this. Writing every stroke again for each one would hold up the note which is being saved.
    if (again && !changes.full && next?.full != true && writer?.base?.index == expected && changes.apart == apart &&
      (plan == null || ahead?.base?.index == plan.index && next?.apart == aheadApart)) return
    // The candidate has to have its own run before the receipt which describes it goes away with the old primary.
    var refused: Exception? = null
    var over = false
    if (plan != null && writer != null) try {
      branch(plan, checkNotNull(next))
      over = true
    } catch (failure: Exception) {
      refused = failure
    }
    try {
      replacePrimary(changes)
    } catch (failure: Exception) {
      preservePrevious(over)
      throw failure
    }
    sealed = false
    invalidationPending = false
    forgetFallback()
    if (plan != null && !over && refused == null) branch(plan, checkNotNull(next))
    if (changes.full) stopAdditions()
    refused?.let { throw it }
  }

  private fun drainGroup(): Boolean {
    val stop: Boolean
    val warnOverflow: Boolean
    val rebuild: Boolean
    val note: NotebookDocument
    val through: Long
    val batch = synchronized(gate) {
      if (queue.isEmpty() && !refresh && !needBarrier && !overflow) return false
      stop = needBarrier
      needBarrier = false
      warnOverflow = overflow
      overflow = false
      rebuild = refresh || mixed && writer == null && queue.isNotEmpty()
      refresh = false
      note = tip
      through = tipNumber
      queuedPoints = 0
      queue.also { queue = ArrayDeque() }
    }
    if (warnOverflow) warn()
    if (stop) {
      invalidate()
      return true
    }
    try {
      if (rebuild) {
        rewrite(note)
        durable = through
      } else {
        for (items in batch.chunked(InkJournalCodec.MAX_GROUP)) {
          val group = items.map { it.change }
          if (mixed) checkNotNull(writer).appendTail(group) else (writer ?: start()).append(group)
          try {
            if (mixed) ahead?.appendTail(group) else ahead?.append(group)
          } catch (failure: Exception) {
            // A shorter branch must not take precedence over the complete primary.
            leaveAhead()
            throw failure
          }
          durable = group.last().command
        }
      }
      recorded = note
      intact = true
      if (durations != null) {
        val end = System.nanoTime()
        for (item in batch) durations.record(end - item.timeNs)
      }
      if (batch.isNotEmpty()) runCatching { store.observeInkCommit?.invoke(durable) }
    } catch (_: Exception) {
      if (!rebuild) recorded = note
      intact = false
      stopAdditions()
    }
    return true
  }

  /** The number of [command] in the runs, which skip the voice. */
  private fun position(command: Long) = synchronized(gate) {
    val voices = aboutVoice.binarySearch(command)
    command - if (voices < 0) -voices - 1 else voices + 1
  }

  /** A PN candidate must name its exact prefix even if the pump has already gone further. */
  private fun beforePublication(plan: Plan) = synchronized(disk) {
    val through = position(plan.number)
    // Reaching a new plan proved that the previous candidate was not installed.
    planned = null
    candidate = null
    while (durable < through && drainGroup()) { /* drain through the snapshot */ }
    if (invalidationPending) invalidate()
    if (through > durable) runCatching { leaveAhead() }.onFailure { warn() }
    if (!sealed && through in after..durable) {
      try {
        if (mixed) {
          val changes = if (through == durable) InkChanges(null, emptyList(), false)
            else recorded.inkChangesSince(plan.document)
          branch(plan, changes)
        } else if (through > after) {
          checkNotNull(writer).receipt(through, plan.index)
          leaveAhead()
        } else {
          branch(plan.index)
          candidate = plan.index
        }
      } catch (failure: Exception) {
        // Freeze before dropping disk. No newer durable record may be left behind without its receipt.
        stopAdditions()
        if (through < durable) throw SupersededInkSnapshot(failure)
      }
    }
    planned = plan
  }

  /** A delayed readback may match the logical note but carry a different private receipt. */
  fun reconcile(revision: Long) {
    val index = planned?.index?.takeIf { it.revision == revision } ?: throw StaleRevision()
    recovery.checkGeneration()
    store.verifyInkIndex(noteId, index)
    // The full save checks this fingerprint again under the document lock.
    synchronized(disk) {
      expected = index
      installed = checkNotNull(planned).document
    }
  }

  fun save(
    number: Long, document: NotebookDocument, assets: Map<String, File>, prepared: (Long) -> Unit,
  ): NotebookDocument {
    val base = expected?.takeIf { it.revision == document.revision }
    val retry = planned?.takeIf { it.number == number }?.index
    val result = store.saveInk(document, assets, prepared, recovery, base, retry) {
      beforePublication(Plan(number, it, document))
    }
    synchronized(disk) {
      installed = result
      expected = result.inkIndex()
      planned = null
      val caughtUp = synchronized(gate) {
        (number == latest).also { caught ->
          if (caught) {
            queue.clear()
            queuedPoints = 0
            overflow = false
            needBarrier = false
            tip = result
            newest = result
            refresh = false
            aboutVoice.clear()
            after = number
            enabled = result.canJournalInk() && expected != null
            accepting = enabled
          }
        }
      }
      if (caughtUp) {
        closeFile(retire = true)
        recorded = result
        intact = true
        mixed = false
        durable = number
        sealed = false
        invalidationPending = false
      } else {
        advance()
        candidate = null
        // The installed note has every stroke of the run which had to be put aside, without the undone ones.
        if (position(number) >= fallbackThrough) runCatching { forgetFallback() }.onFailure { warn() }
        resume()
      }
      candidate = null
    }
    return result
  }

  /** The disk has just taken a whole note: whatever had stopped the journal, the pen is still writing. */
  private fun resume() {
    synchronized(gate) {
      if (detached || !enabled || accepting) return
      queue = ArrayDeque()
      queuedPoints = 0
      overflow = false
      tip = newest
      tipNumber = newestNumber
      refresh = true
      accepting = true
    }
    drainGroup()
  }

  /** An editor going away after a failed save leaves its verified prefix for the next process. */
  fun release(retire: Boolean = false) = synchronized(disk) {
    synchronized(gate) { detached = true }
    while (drainGroup()) { /* last accepted commands */ }
    if (invalidationPending) invalidate()
    closeFile(retire)
  }

  private fun closeFile(retire: Boolean) {
    try {
      lease?.use {
        if (retire) {
          forgetFallback()
          it.retire()
        }
      }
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
