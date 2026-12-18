package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive.Block
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipFile

/**
 * One bounded editor window per process. Its opaque owner does not retain a store, an Activity or a
 * document. A reader or writer may publish only into the slot it acquired. Revocation never needs the
 * ZIP lock. An ordinary load, a thumbnail or an export cannot borrow or populate this window.
 */
internal class InkMemory {
  private val owner = Any()
  internal var limit = minOf(MAX_BYTES, Runtime.getRuntime().maxMemory() / 8)
  private fun mine() = current.get().window?.takeIf { it.owner === owner }
  internal val retainedBytes get() = mine()?.groups?.bytes ?: 0L
  internal val retainedOnWrite get() = mine()?.groups?.reused ?: 0
  internal val firstDigest get() = mine()?.groups?.verified?.keys?.firstOrNull()

  /** Discard this owner's data, invalidating pending reads even if another editor is visible. */
  fun clear() {
    current.updateAndGet { Slot(it.window?.takeUnless { window -> window.owner === owner }) }
  }

  private class Groups(private val limit: Long) {
    var bytes = 0L
    var reused = 0
    val verified = mutableMapOf<String, VerifiedInk>()
    val byFirst = mutableMapOf<String, Block>()

    fun remember(block: Block, decoded: VerifiedInk? = null) {
      // Encoded size covers the sample arrays. Allow for the IDs, objects, lists and map entries.
      // Opaque attributes have an open-ended cost and can be supplied by mutable callers.
      val cost = block.size.toLong() + 1024L * block.strokes.size + 512L
      // Even an empty list supplied by an editor may retain a large backing array or change later.
      if (cost > limit - bytes || block.strokes.any { it.storedAttributes !== emptyList<Pair<String, String>>() }) return
      bytes += cost
      val key = block.strokes.first().id
      if (decoded != null) {
        verified[decoded.digest] = decoded
        byFirst[key] = block
      } else {
        // A writer group can be a view into a much larger list. Keep only its direct references.
        byFirst[key] = block.copy(strokes = block.strokes.toList())
      }
    }
  }

  /** Older direct store clients have no editor lifetime. Never let their write hints seed a read. */
  internal fun writeHints(written: Collection<Block>): Map<String, Block> {
    val result = Groups(limit)
    for (block in written) result.remember(block)
    return result.byFirst
  }

  private class Window(
    val owner: Any, val id: String, val index: InkJournal.Index, val groups: Groups,
  )

  // Each replacement changes the ticket, including empty -> empty on memory pressure.
  private class Slot(val window: Window?) { val ticket = Any() }

  inner class Read internal constructor(private val id: String) {
    // The tentative destination of a navigation or share is not yet a new active editor.
    private val pending = Groups(limit)
    private val ticket = current.get().ticket
    private val prior = mine()?.takeIf { it.id == id }?.groups

    fun block(zip: ZipFile, key: String, budget: InkBlocks.Budget, check: () -> Unit): VerifiedInk {
      val existing = if (current.get().ticket === ticket) prior?.verified?.get(key) else null
      val verified = VerifiedInk.read(zip, key, budget, existing, check)
      if (current.get().ticket === ticket) pending.remember(verified.forWriting(), verified)
      return verified
    }

    fun finish(document: NotebookDocument) {
      val slot = current.get()
      if (slot.ticket !== ticket) return
      val index = document.inkIndex()
      if (document.info.id != id || !document.canJournalInk() || index == null) {
        clearIfCurrent(slot)
      } else {
        current.compareAndSet(slot, Slot(Window(owner, id, index, pending)))
      }
    }

    fun cancel() {
      val slot = current.get()
      if (slot.ticket === ticket) clearIfCurrent(slot)
    }

    private fun clearIfCurrent(slot: Slot) {
      if (slot.window?.owner === owner && slot.window.id == id) current.compareAndSet(slot, Slot(null))
    }
  }

  /** For new notes or direct callers without a pending read. */
  fun bind(initial: NotebookDocument) {
    val index = initial.inkIndex()
    if (!initial.canJournalInk() || index == null) {
      clear()
      return
    }
    val id = initial.info.id
    val slot = current.get()
    val observed = slot.window
    if (observed?.owner === owner && observed.id == id && observed.index == index) return
    current.compareAndSet(slot, Slot(Window(owner, id, index, Groups(limit))))
  }

  inner class Write internal constructor(id: String, index: InkJournal.Index?) {
    private val basis = mine()?.takeIf { index != null && it.id == id && it.index == index }
    val blocks: Map<String, Block> get() = basis?.groups?.byFirst.orEmpty()

    fun finish(note: NotebookDocument, written: Map<String, Block>) {
      val window = basis ?: return
      if (window !== mine() || window.id != note.info.id) return
      val index = note.inkIndex() ?: return
      val retained = Groups(limit)
      for ((key, block) in written) {
        val reused = window.groups.byFirst[key] === block
        if (reused) retained.reused++
        val decoded = if (reused) window.groups.verified[block.digest] else null
        retained.remember(block, decoded)
      }
      val slot = current.get()
      if (slot.window === window) current.compareAndSet(slot, Slot(Window(owner, window.id, index, retained)))
    }
  }

  companion object {
    const val MAX_BYTES = 24L * 1024 * 1024
    private val current = AtomicReference(Slot(null))

    /** A note can be locked or deleted in a different Activity of this process. */
    fun revoke(id: String? = null) {
      current.updateAndGet { Slot(it.window?.takeUnless { window -> id == null || window.id == id }) }
    }
  }
}
