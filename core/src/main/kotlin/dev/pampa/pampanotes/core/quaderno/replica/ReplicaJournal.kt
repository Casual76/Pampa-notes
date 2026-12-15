package dev.pampa.pampanotes.core.quaderno.replica

import dev.pampa.pampanotes.core.quaderno.replica.ReplicaSlot.*
import dev.pampa.pampanotes.core.quaderno.storage.PurgedNote
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.*
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.SecretKey

internal enum class ReplicaSlot { BASE, INCOMING, OUTGOING }

data class ReplicaScope(val account: UUID, val collection: UUID, val note: UUID, val epoch: Int) {
  init { require(epoch > 0) }

  fun accepts(address: ReplicaAddress): Boolean = address.account == account && address.collection == collection &&
    address.note == note && address.epoch == epoch
}

internal sealed interface JournalEntry {
  val address: ReplicaAddress
  data class Snapshot(val base: ReplicaBase) : JournalEntry {
    override val address: ReplicaAddress get() = base.address
  }
  data class Tombstone(override val address: ReplicaAddress, val purged: PurgedNote) : JournalEntry
}

/**
 * The caller serializes sessions for each scope in a private device directory, including recovery.
 * Each file holds a complete compact snapshot. Renaming a request to BASE is the only commit point.
 */
internal class ReplicaJournal(
  directory: File,
  val scope: ReplicaScope,
  private val key: SecretKey,
  private val authorize: (ReplicaAddress) -> ReplicaAccess,
) {
  private val root = directory.toPath()
  private val prefix = with(scope) {
    val id = MessageDigest.getInstance("SHA-256").digest("$account/$collection/$note/$epoch".encodeToByteArray())
    ".replica-v1-${id.toHexString()}"
  }
  private val temporary = root.resolve("$prefix.part")
  var decodedSnapshots = 0L
    private set
  private data class Verified(val state: BasicFileAttributes, val entry: JournalEntry)
  private var verified: MutableMap<ReplicaSlot, Verified>? = null

  /** One exclusive exchange call can inspect the same parent several times.
   * Never carry decoded pages or permissions over to another call. */
  internal fun <T> transaction(action: () -> T): T {
    check(verified == null)
    verified = mutableMapOf()
    return try { action() } finally { verified = null }
  }
  private fun path(slot: ReplicaSlot) = root.resolve("$prefix.${slot.name.lowercase()}")

  init {
    Files.createDirectories(root)
    require(Files.isDirectory(root, NOFOLLOW_LINKS))
    // The only uncommitted name reserved by this scope. Never recover a partially written request.
    if (Files.isRegularFile(temporary, NOFOLLOW_LINKS)) Files.delete(temporary)
  }

  fun read(slot: ReplicaSlot): ReplicaBase? = (readEntry(slot) as? JournalEntry.Snapshot)?.base

  fun readEntry(slot: ReplicaSlot): JournalEntry? {
    if (Files.notExists(path(slot), NOFOLLOW_LINKS)) return null
    if (slot == BASE) return load(BASE)
    return pending(slot, readEntry(BASE)?.address)
  }

  fun stage(slot: ReplicaSlot, snapshot: ReplicaBase) = stageEntry(slot, JournalEntry.Snapshot(snapshot))

  fun stageEntry(slot: ReplicaSlot, entry: JournalEntry) {
    val address = entry.address
    require(slot != BASE && scope.accepts(address))
    requireEmpty()
    val parent = readEntry(BASE)?.address
    require(address.parent == parent?.generation)
    val channel = FileChannel.open(temporary, CREATE_NEW, WRITE)
    try {
      channel.use {
        val output = DataOutputStream(Channels.newOutputStream(channel).buffered())
        val tag = when (entry) {
          is JournalEntry.Snapshot -> if (slot == INCOMING) 'I'.code else 'O'.code
          is JournalEntry.Tombstone -> if (slot == INCOMING) 'i'.code else 'o'.code
        }
        output.writeByte(tag)
        output.writeId(address.generation)
        output.writeBoolean(address.parent != null)
        address.parent?.let { output.writeId(it) }
        when (entry) {
          is JournalEntry.Snapshot ->
            NotebookReplica.sendCompact(address, key, entry.base.note, output, base = null, authorize = authorize)
          is JournalEntry.Tombstone ->
            NotebookReplica.sendTombstone(address, key, entry.purged, output, authorize = authorize)
        }
        output.flush()
        channel.force(true)
      }
      checkAccess(address, parent)
      requireEmpty()
      Files.move(temporary, path(slot), ATOMIC_MOVE)
      syncDirectory()
    } finally {
      Files.deleteIfExists(temporary)
    }
  }

  fun acknowledge(slot: ReplicaSlot, address: ReplicaAddress) {
    require(slot != BASE && scope.accepts(address))
    val current = readEntry(BASE)?.address
    if (current != address) {
      require(pending(slot, current).address == address)
      Files.move(path(slot), path(BASE), ATOMIC_MOVE, REPLACE_EXISTING)
      verified?.clear()
    }
    // A previous rename may have succeeded even if the directory sync or the reply failed.
    syncDirectory()
  }

  fun discard(slot: ReplicaSlot, address: ReplicaAddress) {
    require(slot != BASE && scope.accepts(address))
    require(readEntry(slot)?.address == address)
    Files.delete(path(slot))
    verified?.remove(slot)
    syncDirectory()
  }

  private fun pending(slot: ReplicaSlot, parent: ReplicaAddress?): JournalEntry {
    val other = if (slot == INCOMING) OUTGOING else INCOMING
    check(Files.notExists(path(other), NOFOLLOW_LINKS))
    val entry = load(slot)
    require(entry.address.parent == parent?.generation)
    checkAccess(entry.address, parent)
    return entry
  }

  private fun requireEmpty() {
    check(Files.notExists(path(INCOMING), NOFOLLOW_LINKS) && Files.notExists(path(OUTGOING), NOFOLLOW_LINKS))
  }

  private fun checkAccess(address: ReplicaAddress, parent: ReplicaAddress?) {
    if (authorize(address) != ReplicaAccess.ORDINARY || parent != null && authorize(parent) != ReplicaAccess.ORDINARY) {
      throw SecurityException("Replica unavailable")
    }
  }

  // The direction checks the pending filename. The compact stream authenticates generation and
  // parent together with the caller's scope and verifies the document and exact end of input.
  private fun load(slot: ReplicaSlot): JournalEntry {
    val file = path(slot)
    val state = Files.readAttributes(file, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    require(state.isRegularFile)
    verified?.get(slot)?.let { cached ->
      check(state.fileKey() == cached.state.fileKey() && state.size() == cached.state.size() &&
        state.lastModifiedTime() == cached.state.lastModifiedTime()) { "Replica changed during a transaction" }
      checkAccess(cached.entry.address, null)
      return cached.entry
    }
    decodedSnapshots++
    val entry = DataInputStream(Files.newInputStream(file, NOFOLLOW_LINKS).buffered()).use { input ->
      val rawDir = input.readUnsignedByte()
      val (direction, tombstone) = when (rawDir) {
        'I'.code -> INCOMING to false
        'O'.code -> OUTGOING to false
        'i'.code -> INCOMING to true
        'o'.code -> OUTGOING to true
        else -> throw IllegalArgumentException("Invalid replica direction")
      }
      require(slot == BASE || slot == direction)
      val generation = input.readId()
      val parent = when (input.readUnsignedByte()) {
        0 -> null
        1 -> input.readId()
        else -> throw IllegalArgumentException("Invalid replica parent")
      }
      val address = ReplicaAddress(scope.account, scope.collection, scope.note, generation, scope.epoch, parent)
      if (tombstone) {
        JournalEntry.Tombstone(address, NotebookReplica.receiveTombstone(address, key, input, authorize = authorize))
      } else {
        JournalEntry.Snapshot(
          ReplicaBase(address, NotebookReplica.receiveCompact(address, key, input, base = null, authorize = authorize)),
        )
      }
    }
    verified?.put(slot, Verified(state, entry))
    return entry
  }

  private fun DataInputStream.readId() = UUID(readLong(), readLong())

  private fun DataOutputStream.writeId(id: UUID) {
    writeLong(id.mostSignificantBits)
    writeLong(id.leastSignificantBits)
  }

  private fun syncDirectory() {
    FileChannel.open(root, READ).use { it.force(true) }
  }
}
