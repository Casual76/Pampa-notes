package dev.pampa.pampanotes.core.quaderno.replica

import dev.pampa.pampanotes.core.quaderno.merge.MergeResult
import dev.pampa.pampanotes.core.quaderno.merge.NotebookMerge
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.replica.ReplicaSlot.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.PurgedNote
import dev.pampa.pampanotes.core.quaderno.storage.StaleRevision
import dev.pampa.pampanotes.core.quaderno.transcription.fingerprint
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.SecretKey
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

enum class ReplicaStep { STAGED, PREPARED, WRITTEN }

sealed interface ReplicaResult {
  data class Applied(val address: ReplicaAddress, val revision: Long) : ReplicaResult
  data class Seen(val address: ReplicaAddress) : ReplicaResult
  data class NeedParent(val current: UUID?) : ReplicaResult
  data class AwaitingReply(val address: ReplicaAddress) : ReplicaResult
  data class Recording(val address: ReplicaAddress) : ReplicaResult
  /** Q9c (T11) · Eliminazione definitiva confermata via lapide senza conflitti. */
  data class Purged(val address: ReplicaAddress, val purged: PurgedNote) : ReplicaResult
  data class Conflict(
    val address: ReplicaAddress, val local: NotebookDocument, val remote: NotebookDocument, val paths: List<String>,
    val wholeDocument: Boolean = false,
  ) : ReplicaResult
  /** Q9c (T11) · Conflitto esplicito tra lapide (eliminazione definitiva) e modifica/ripristino concorrente. */
  data class TombstoneConflict(
    val address: ReplicaAddress,
    val local: NotebookDocument?,
    val remote: NotebookDocument?,
    val localPurged: PurgedNote?,
    val remotePurged: PurgedNote?,
  ) : ReplicaResult
}

/**
 * Local endpoint for one ordered stream. Its peer must conditionally accept an
 * address only once and attest the outcome before accepted/rejected is called.
 * Never infer rejection from a lost reply. Writes are provisional until the
 * transport confirms completion. The transport, account and folder authority
 * are supplied by the caller. No sockets or scheduled work live here.
 */
class ReplicaExchange(
  private val store: NotebookStore,
  directory: File,
  private val scope: ReplicaScope,
  private val key: SecretKey,
  private val authorize: (ReplicaAddress) -> ReplicaAccess,
  private val allowed: (NoteInfo) -> Boolean,
  private val checkpoint: (ReplicaStep) -> Unit = {},
) {
  private val id = scope.note.toString()
  private val lock = locks[(directory.canonicalPath.hashCode() xor scope.hashCode()) and (locks.size - 1)]
  private val journal = lock.withLock { ReplicaJournal(directory, scope, key, authorize) }
  val decodedSnapshots get() = journal.decodedSnapshots

  private fun <T> transaction(action: () -> T) = lock.withLock { journal.transaction(action) }

  private fun guard(address: ReplicaAddress, info: NoteInfo? = null) {
    if (!scope.accepts(address) || authorize(address) != ReplicaAccess.ORDINARY ||
      info != null && (info.id != id || !allowed(info))) throw SecurityException("Replica unavailable")
  }

  private fun readEntry(slot: ReplicaSlot): JournalEntry? = journal.readEntry(slot)?.also { entry ->
    when (entry) {
      is JournalEntry.Snapshot -> guard(entry.address, entry.base.note.info)
      is JournalEntry.Tombstone -> guard(entry.address)
    }
  }

  private fun latestPurged(): PurgedNote? = store.purged()
    .asSequence()
    .filter { it.id == id }
    .maxWithOrNull(compareBy<PurgedNote> { it.revision }.thenBy { it.purgedAt })

  /** Return the existing operation after a restart, even if a newer edit is waiting. */
  fun outgoing(): ReplicaAddress? = transaction {
    check(readEntry(INCOMING) == null) { "Resolve the received generation first" }
    readEntry(OUTGOING)?.let { return@transaction it.address }
    val base = readEntry(BASE)
    val address = with(scope) {
      ReplicaAddress(account, collection, note, UUID.randomUUID(), epoch, base?.address?.generation)
    }
    guard(address)
    val localState = store.replicaState(id, allowed)
    if (localState == null) {
      val purged = latestPurged()
      if (purged != null) {
        if (base == null || base is JournalEntry.Tombstone) return@transaction null
        journal.stageEntry(OUTGOING, JournalEntry.Tombstone(address, purged))
        return@transaction address
      }
      requireNotNull(localState)
    }
    val local = localState.note
    require(local.draft == null)
    if (base is JournalEntry.Snapshot && local.equivalentTo(base.base.note)) return@transaction null
    guard(address, local.info)
    journal.stageEntry(OUTGOING, JournalEntry.Snapshot(ReplicaBase(address, local)))
    address
  }

  fun write(address: ReplicaAddress, output: OutputStream, full: Boolean = false) = transaction {
    guard(address)
    val staged = requireNotNull(readEntry(OUTGOING))
    require(staged.address == address)
    when (staged) {
      is JournalEntry.Tombstone -> {
        NotebookReplica.sendTombstone(address, key, staged.purged, output) { target ->
          guard(target)
          ReplicaAccess.ORDINARY
        }
      }
      is JournalEntry.Snapshot -> {
        val base = if (full) null else (readEntry(BASE) as? JournalEntry.Snapshot)?.base
        // Keep an invalidatable pin, not the editor lock, while the stream drains.
        store.pinReplica(id, staged.base.note.revision, allowed).use { pin ->
          NotebookReplica.sendCompact(address, key, staged.base.note, output, base) { target ->
            pin.deliver { guard(target, if (target == address) staged.base.note.info else base?.note?.info) }
            ReplicaAccess.ORDINARY
          }
          pin.deliver { guard(address, staged.base.note.info) }
        }
      }
    }
  }

  fun accepted(address: ReplicaAddress) = transaction {
    guard(address)
    val stage = readEntry(OUTGOING)
    if (stage?.address != address) require(readEntry(BASE)?.address == address)
    journal.acknowledge(OUTGOING, address)
  }

  fun rejected(address: ReplicaAddress) = transaction {
    guard(address)
    journal.discard(OUTGOING, address)
  }

  fun receive(address: ReplicaAddress, input: InputStream, full: Boolean = false): ReplicaResult = transaction {
    guard(address)
    readEntry(OUTGOING)?.let { return@transaction ReplicaResult.AwaitingReply(it.address) }
    val base = readEntry(BASE)
    if (base?.address == address) return@transaction ReplicaResult.Seen(address)
    if (base?.address?.generation != address.parent) return@transaction ReplicaResult.NeedParent(base?.address?.generation)
    readEntry(INCOMING)?.let {
      if (it.address != address) return@transaction ReplicaResult.NeedParent(base?.address?.generation)
      return@transaction applyEntry(it, base)
    }
    // Even a full refresh must name the causal parent. It only skips reusing the
    // parent's bytes (e.g. after a codec change), never the three-way merge.
    val baseSnap = if (full) null else (base as? JournalEntry.Snapshot)?.base
    val incoming = when (val payload = NotebookReplica.receivePacket(address, key, input, baseSnap, authorize)) {
      is ReplicaPayload.Snapshot -> {
        guard(address, payload.note.info)
        JournalEntry.Snapshot(ReplicaBase(address, payload.note))
      }
      is ReplicaPayload.Tombstone -> {
        guard(address)
        JournalEntry.Tombstone(address, payload.purged)
      }
    }
    journal.stageEntry(INCOMING, incoming)
    checkpoint(ReplicaStep.STAGED)
    applyEntry(incoming, base)
  }

  fun recover(): ReplicaResult? = transaction {
    readEntry(OUTGOING)?.let { return@transaction ReplicaResult.AwaitingReply(it.address) }
    val pending = readEntry(INCOMING) ?: return@transaction null
    applyEntry(pending, readEntry(BASE))
  }

  /** Field choices preserve unrelated changes. Discarding an entire branch requires
   * a separate, explicit decision on the full snapshots, including their attachments. */
  fun resolve(
    view: ReplicaResult.Conflict, keepLocal: Boolean, wholeDocument: Boolean = false,
  ): ReplicaResult = transaction {
    require(view.wholeDocument == wholeDocument)
    val pending = readEntry(INCOMING) as? JournalEntry.Snapshot ?: throw StaleRevision()
    if (pending.address != view.address) throw StaleRevision()
    applySnapshot(pending.base, readEntry(BASE), decision = view to keepLocal)
  }

  /**
   * Q9c · Risoluzione «Tieni entrambe»: duplica il ramo locale come nuova nota indipendente con [copyTitle]
   * (preservando allegati e `missingMedia`) e applica il ramo remoto come nota canonica, avanzando la replica.
   */
  fun resolveKeepBoth(view: ReplicaResult.Conflict, copyTitle: String): ReplicaResult = transaction {
    val pending = readEntry(INCOMING) as? JournalEntry.Snapshot ?: throw StaleRevision()
    if (pending.address != view.address) throw StaleRevision()
    val address = pending.address
    val remote = pending.base.note
    val base = readEntry(BASE)
    fun checkPath() {
      guard(address, remote.info)
      if (base is JournalEntry.Snapshot) guard(base.address, base.base.note.info)
    }
    checkPath()
    val state = store.replicaState(id, allowed) ?: throw StaleRevision()
    val local = state.note
    if (local.draft != null) return@transaction ReplicaResult.Recording(address)
    if (local != view.local || remote != view.remote) throw StaleRevision()
    val receipt = pending.base.receipt()
    if (state.receipt == receipt) {
      journal.acknowledge(INCOMING, address)
      return@transaction ReplicaResult.Seen(address)
    }
    val chosen = remote.withPrivateVersions(local)
    val present = local.assets().mapTo(hashSetOf()) { it.sha256 } - local.missingMedia
    val missing = chosen.assets().mapTo(hashSetOf()) { it.sha256 } - present
    val candidate = chosen.copy(revision = local.revision, missingMedia = missing)
    // Esegue tutti i controlli di autorizzazione e validazione prima di creare la copia locale per evitare duplicati su retry.
    checkPath()
    guard(address, candidate.info)
    require(allowed(candidate.info)) { "Note unavailable" }
    candidate.validate()
    checkpoint(ReplicaStep.PREPARED)
    store.saveLocalCopy(local, emptyMap(), copyTitle)
    val stored = store.receiveRevision(candidate, receipt) { info ->
      checkPath()
      allowed(info)
    }
    checkpoint(ReplicaStep.WRITTEN)
    checkPath()
    guard(address, stored.info)
    journal.acknowledge(INCOMING, address)
    ReplicaResult.Applied(address, stored.revision)
  }

  /** Q9c (T11) · Risolve un conflitto tra lapide e modifica/ripristino concorrente (`keepNote = true` mantiene/ripristina la nota). */
  fun resolveTombstone(view: ReplicaResult.TombstoneConflict, keepNote: Boolean): ReplicaResult = transaction {
    val pending = readEntry(INCOMING) ?: throw StaleRevision()
    if (pending.address != view.address) throw StaleRevision()
    val local = store.replicaState(id, allowed)?.note
    if (local != view.local) throw StaleRevision()
    when (pending) {
      is JournalEntry.Tombstone -> {
        if (pending.purged != view.remotePurged) throw StaleRevision()
        applyTombstone(pending, readEntry(BASE), keepNote)
      }
      is JournalEntry.Snapshot -> {
        if (pending.base.note != view.remote) throw StaleRevision()
        applySnapshot(pending.base, readEntry(BASE), tombstoneKeepNote = keepNote)
      }
    }
  }

  private fun applyEntry(incoming: JournalEntry, base: JournalEntry?): ReplicaResult = when (incoming) {
    is JournalEntry.Snapshot -> applySnapshot(incoming.base, base)
    is JournalEntry.Tombstone -> applyTombstone(incoming, base, keepNote = null)
  }

  private fun applyTombstone(
    incoming: JournalEntry.Tombstone,
    base: JournalEntry?,
    keepNote: Boolean?,
  ): ReplicaResult {
    val address = incoming.address
    guard(address)
    if (base is JournalEntry.Snapshot) guard(base.address, base.base.note.info)
    val state = store.replicaState(id, allowed)
    val local = state?.note
    if (local == null) {
      store.applyRemotePurge(id, null, incoming.purged, allowed)
      journal.acknowledge(INCOMING, address)
      return ReplicaResult.Purged(address, incoming.purged)
    }
    if (local.draft != null) return ReplicaResult.Recording(address)
    if (keepNote == true) {
      // L'utente ha scelto esplicitamente di mantenere la nota locale: avanziamo BASE sulla lapide così il prossimo
      // `outgoing()` propagherà la versione locale come generazione figlia della lapide.
      journal.acknowledge(INCOMING, address)
      return ReplicaResult.Applied(address, local.revision)
    }
    val unchangedLocally = base is JournalEntry.Snapshot && local.equivalentTo(base.base.note)
    if (keepNote == false || unchangedLocally) {
      store.applyRemotePurge(id, local.revision, incoming.purged, allowed)
      journal.acknowledge(INCOMING, address)
      return ReplicaResult.Purged(address, incoming.purged)
    }
    return ReplicaResult.TombstoneConflict(
      address = address,
      local = local,
      remote = null,
      localPurged = null,
      remotePurged = incoming.purged,
    )
  }

  private fun applySnapshot(
    incoming: ReplicaBase,
    baseEntry: JournalEntry?,
    decision: Pair<ReplicaResult.Conflict, Boolean>? = null,
    tombstoneKeepNote: Boolean? = null,
  ): ReplicaResult {
    val (address, remote) = incoming
    val base = (baseEntry as? JournalEntry.Snapshot)?.base
    fun checkPath() {
      guard(address, remote.info)
      if (base != null) guard(base.address, base.note.info)
    }
    checkPath()
    val state = store.replicaState(id, allowed)
    val local = state?.note
    val receipt = incoming.receipt()
    if (state?.receipt == receipt) {
      // The PN was committed before a crash. Never replay it over subsequent edits.
      journal.acknowledge(INCOMING, address)
      return ReplicaResult.Seen(address)
    }
    if (local?.draft != null) return ReplicaResult.Recording(address)
    if (decision != null && (local != decision.first.local || remote != decision.first.remote)) throw StaleRevision()
    val merged = when {
      local == null -> {
        val localPurged = latestPurged()
        val conflictingPurge = localPurged?.takeIf {
          when (baseEntry) {
            is JournalEntry.Snapshot -> true
            is JournalEntry.Tombstone -> it.revision > baseEntry.purged.revision
            null -> false
          }
        }
        if (conflictingPurge != null) {
          when {
            tombstoneKeepNote == true -> MergeResult.Merged(remote)
            tombstoneKeepNote == false || (base != null && remote.equivalentTo(base.note)) -> {
              journal.acknowledge(INCOMING, address)
              return ReplicaResult.Purged(address, conflictingPurge)
            }
            else -> return ReplicaResult.TombstoneConflict(
              address = address,
              local = null,
              remote = remote,
              localPurged = conflictingPurge,
              remotePurged = null,
            )
          }
        } else {
          if (baseEntry != null && baseEntry !is JournalEntry.Tombstone) throw StaleRevision()
          MergeResult.Merged(remote)
        }
      }
      decision?.first?.wholeDocument == true -> MergeResult.Merged(
        if (decision.second) local.withPrivateVersions(remote) else remote.withPrivateVersions(local)
      )
      base != null -> NotebookMerge.reconcile(base.note, local, remote, preferFirst = decision?.second)
      local.equivalentTo(remote) -> MergeResult.Merged(local)
      else -> MergeResult.Conflict(local, remote, listOf("identity"))
    }
    val chosen = when (merged) {
      is MergeResult.Merged -> merged.note
      is MergeResult.Conflict -> {
        checkPath()
        return ReplicaResult.Conflict(address, merged.first, merged.second, merged.conflicts,
          wholeDocument = decision != null || base == null || "info/trashedAt" in merged.conflicts)
      }
    }
    val present = local?.assets()?.mapTo(hashSetOf()) { it.sha256 }.orEmpty() - local?.missingMedia.orEmpty()
    val missing = chosen.assets().mapTo(hashSetOf()) { it.sha256 } - present
    val candidate = chosen.copy(revision = local?.revision ?: 0L, missingMedia = missing)
    checkpoint(ReplicaStep.PREPARED)
    val stored = try {
      store.receiveRevision(candidate, receipt) { info ->
        checkPath()
        allowed(info)
      }
    } catch (limit: NotebookArchive.ReplicaCapacity) {
      checkPath()
      if (local == null) {
        // A single incoming note cannot fit the local format. It was never
        // published. The sender must retain it and may retry with a newer codec.
        journal.discard(INCOMING, address)
        throw limit
      }
      return ReplicaResult.Conflict(address, local, remote, listOf("capacity"), wholeDocument = true)
    }
    checkpoint(ReplicaStep.WRITTEN)
    checkPath()
    guard(address, stored.info)
    journal.acknowledge(INCOMING, address)
    return ReplicaResult.Applied(address, stored.revision)
  }

  private companion object {
    // All instances for a given directory/scope share one writer. No unbounded map of per-note locks.
    val locks = Array(64) { ReentrantLock() }
  }
}

private fun ReplicaBase.receipt(): String {
  val digest = MessageDigest.getInstance("SHA-256")
  with(address) {
    digest.update("$account/$collection/$note/$generation/$epoch/$parent".encodeToByteArray())
  }
  return digest.digest(prepared.replicaIdentity()).toHexString()
}

private fun NotebookDocument.equivalentTo(base: NotebookDocument): Boolean =
  copy(revision = base.revision, missingMedia = base.missingMedia, info = info.copy(updatedAt = base.info.updatedAt),
    recordings = recordings.map { it.currentWithReferences() }) == base

private fun NotebookDocument.withPrivateVersions(local: NotebookDocument): NotebookDocument {
  val known = local.recordings.associateBy { it.id }
  return copy(recordings = recordings.map { recording ->
    val prior = known[recording.id] ?: return@map recording
    recording.resolveReferences(prior.versions.associateBy { it.id to it.fingerprint() })
  })
}
