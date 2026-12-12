package dev.pampa.pampanotes.core.quaderno.replica

import dev.pampa.pampanotes.core.quaderno.merge.MergeResult
import dev.pampa.pampanotes.core.quaderno.merge.NotebookMerge
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.replica.ReplicaSlot.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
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

internal enum class ReplicaStep { STAGED, PREPARED, WRITTEN }

internal sealed interface ReplicaResult {
  data class Applied(val address: ReplicaAddress, val revision: Long) : ReplicaResult
  data class Seen(val address: ReplicaAddress) : ReplicaResult
  data class NeedParent(val current: UUID?) : ReplicaResult
  data class AwaitingReply(val address: ReplicaAddress) : ReplicaResult
  data class Recording(val address: ReplicaAddress) : ReplicaResult
  data class Conflict(
    val address: ReplicaAddress, val local: NotebookDocument, val remote: NotebookDocument, val paths: List<String>,
    val wholeDocument: Boolean = false,
  ) : ReplicaResult
}

/**
 * Local endpoint for one ordered stream. Its peer must conditionally accept an
 * address only once and attest the outcome before accepted/rejected is called.
 * Never infer rejection from a lost reply. Writes are provisional until the
 * transport confirms completion. The transport, account and folder authority
 * are supplied by the caller. No sockets or scheduled work live here.
 */
internal class ReplicaExchange(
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

  private fun read(slot: ReplicaSlot): ReplicaBase? = journal.read(slot)?.also { guard(it.address, it.note.info) }

  /** Return the existing operation after a restart, even if a newer edit is waiting. */
  fun outgoing(): ReplicaAddress? = transaction {
    check(read(INCOMING) == null) { "Resolve the received generation first" }
    read(OUTGOING)?.let { return@transaction it.address }
    val base = read(BASE)
    val address = with(scope) {
      ReplicaAddress(account, collection, note, UUID.randomUUID(), epoch, base?.address?.generation)
    }
    guard(address)
    val local = requireNotNull(store.replicaState(id, allowed)).note
    require(local.draft == null)
    if (base != null && local.equivalentTo(base.note)) return@transaction null
    guard(address, local.info)
    journal.stage(OUTGOING, ReplicaBase(address, local))
    address
  }

  fun write(address: ReplicaAddress, output: OutputStream, full: Boolean = false) = transaction {
    guard(address)
    val staged = requireNotNull(read(OUTGOING))
    require(staged.address == address)
    val base = if (full) null else read(BASE)
    // Keep an invalidatable pin, not the editor lock, while the stream drains.
    store.pinReplica(id, staged.note.revision, allowed).use { pin ->
      NotebookReplica.sendCompact(address, key, staged.note, output, base) { target ->
        pin.deliver { guard(target, if (target == address) staged.note.info else base?.note?.info) }
        ReplicaAccess.ORDINARY
      }
      pin.deliver { guard(address, staged.note.info) }
    }
  }

  fun accepted(address: ReplicaAddress) = transaction {
    guard(address)
    val stage = read(OUTGOING)
    if (stage?.address != address) require(read(BASE)?.address == address)
    journal.acknowledge(OUTGOING, address)
  }

  fun rejected(address: ReplicaAddress) = transaction {
    guard(address)
    journal.discard(OUTGOING, address)
  }

  fun receive(address: ReplicaAddress, input: InputStream, full: Boolean = false): ReplicaResult = transaction {
    guard(address)
    read(OUTGOING)?.let { return@transaction ReplicaResult.AwaitingReply(it.address) }
    val base = read(BASE)
    if (base?.address == address) return@transaction ReplicaResult.Seen(address)
    if (base?.address?.generation != address.parent) return@transaction ReplicaResult.NeedParent(base?.address?.generation)
    read(INCOMING)?.let {
      if (it.address != address) return@transaction ReplicaResult.NeedParent(base?.address?.generation)
      return@transaction apply(it, base)
    }
    // Even a full refresh must name the causal parent. It only skips reusing the
    // parent's bytes (e.g. after a codec change), never the three-way merge.
    val received = NotebookReplica.receiveCompact(address, key, input, if (full) null else base, authorize)
    guard(address, received.info)
    val incoming = ReplicaBase(address, received)
    journal.stage(INCOMING, incoming)
    checkpoint(ReplicaStep.STAGED)
    apply(incoming, base)
  }

  fun recover(): ReplicaResult? = transaction {
    read(OUTGOING)?.let { return@transaction ReplicaResult.AwaitingReply(it.address) }
    val pending = read(INCOMING) ?: return@transaction null
    apply(pending, read(BASE))
  }

  /** Field choices preserve unrelated changes. Discarding an entire branch requires
   * a separate, explicit decision on the full snapshots, including their attachments. */
  fun resolve(
    view: ReplicaResult.Conflict, keepLocal: Boolean, wholeDocument: Boolean = false,
  ): ReplicaResult = transaction {
    require(view.wholeDocument == wholeDocument)
    val pending = read(INCOMING) ?: throw StaleRevision()
    if (pending.address != view.address) throw StaleRevision()
    apply(pending, read(BASE), view to keepLocal)
  }

  private fun apply(
    incoming: ReplicaBase, base: ReplicaBase?, decision: Pair<ReplicaResult.Conflict, Boolean>? = null,
  ): ReplicaResult {
    val (address, remote) = incoming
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
        if (base != null) throw StaleRevision()
        MergeResult.Merged(remote)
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
