package dev.pampa.pampanotes.core.quaderno.replica

import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class ReplicaAddress(
  val account: UUID,
  val collection: UUID,
  val note: UUID,
  val generation: UUID,
  val epoch: Int,
  val parent: UUID? = null,
) {
  init { require(epoch > 0 && generation != parent) }
}

internal enum class ReplicaAccess { ORDINARY, PROTECTED, UNCLASSIFIED, REVOKED }

/** One immutable snapshot per parent generation. Only a client holding the same normalized base can reuse it. */
internal data class ReplicaBase(val address: ReplicaAddress, val note: NotebookDocument) {
  internal val prepared by lazy {
    require(note.revision > 0)
    NotebookReplica.plan(address, note.copy(revision = 1), compact = true)
  }
}

internal object NotebookReplica {
  private const val VERSION = 1
  private const val COMPACT = 2
  private const val CHUNK = ReplicaCompression.LIMIT
  private const val TAG = 16
  private const val IV = 12
  private const val MAX_PLAINTEXT = 224L shl 20
  private const val ALGORITHM = "AES/GCM/NoPadding"

  fun send(
    address: ReplicaAddress,
    key: SecretKey,
    note: NotebookDocument,
    output: OutputStream,
    authorize: (ReplicaAddress) -> ReplicaAccess,
  ) = write(VERSION, address, key, note, output, null, authorize)

  fun receive(
    address: ReplicaAddress,
    key: SecretKey,
    input: InputStream,
    authorize: (ReplicaAddress) -> ReplicaAccess,
  ) = read(VERSION, address, key, input, null, authorize)

  fun sendCompact(
    address: ReplicaAddress,
    key: SecretKey,
    note: NotebookDocument,
    output: OutputStream,
    base: ReplicaBase? = null,
    authorize: (ReplicaAddress) -> ReplicaAccess,
  ) = write(COMPACT, address, key, note, output, base, authorize)

  fun receiveCompact(
    address: ReplicaAddress,
    key: SecretKey,
    input: InputStream,
    base: ReplicaBase? = null,
    authorize: (ReplicaAddress) -> ReplicaAccess,
  ) = read(COMPACT, address, key, input, base, authorize)

  internal fun plan(
    address: ReplicaAddress,
    note: NotebookDocument,
    compact: Boolean,
    previous: NotebookArchive.Plan? = null,
    maxMetadata: Int = NotebookArchive.MAX_METADATA,
  ): NotebookArchive.Plan {
    require(note.info.id == address.note.toString() && note.revision > 0 && note.draft == null)
    require(note.recordings.none { it.manuallySelected && it.currentVersion == null })
    note.validate()
    val references = note.assets().mapTo(hashSetOf()) { it.sha256 }
    val logical = note.copy(
      info = if (compact) note.info.copy(tags = note.info.tags.toSortedSet()) else note.info,
      recordings = note.recordings.map { it.currentWithReferences() },
      missingMedia = if (compact) references.toSortedSet() else references,
    )
    return try {
      NotebookArchive.Plan(listOf(logical), NotebookArchive.Profile.PRIVATE,
        previousBlocks = previous?.blocks.orEmpty(), replica = true, isolateLong = compact, maxMetadata = maxMetadata)
    } catch (limit: NotebookArchive.ReplicaCapacity) {
      if (!compact) throw limit
      // Keeping an extra boundary must not make an otherwise representable note impossible to send.
      NotebookArchive.Plan(listOf(logical), NotebookArchive.Profile.PRIVATE, replica = true, maxMetadata = maxMetadata)
    }
  }

  private fun basis(address: ReplicaAddress, base: ReplicaBase?): NotebookArchive.Plan? {
    if (base == null) return null
    require(base.address.generation == address.parent &&
      base.address.copy(generation = address.generation, parent = address.parent) == address)
    return base.prepared
  }

  private fun write(
    version: Int,
    address: ReplicaAddress,
    key: SecretKey,
    note: NotebookDocument,
    output: OutputStream,
    base: ReplicaBase?,
    authorize: (ReplicaAddress) -> ReplicaAccess,
  ) {
    fun guard() = checkAccess(address, base, authorize)
    guard()
    val previous = basis(address, base)
    val compact = version == COMPACT
    val plan = plan(address, note, compact, previous)
    val stream = DataOutputStream(output)
    val transfer = UUID.randomUUID()
    guard()
    stream.writeInt(version)
    stream.writeLong(transfer.mostSignificantBits)
    stream.writeLong(transfer.leastSignificantBits)
    val domain = domain(address, transfer, version, previous)
    var sequence = 0
    var total = 0L
    plan.writeReplica(previous) { data, initial ->
      total += data.size
      require(data.isNotEmpty() && total <= MAX_PLAINTEXT)
      guard()
      val change = initial?.let { ReplicaCompression.difference(it, data) }
      val raw = change ?: data
      val length = if (change == null) raw.size else -raw.size
      stream.writeInt(length)
      var offset = 0
      while (offset < raw.size) {
        guard()
        val count = minOf(CHUNK, raw.size - offset)
        val packed = if (compact) ReplicaCompression.smaller(raw, offset, count) else null
        val code = packed?.size ?: count
        val cipher = Cipher.getInstance(ALGORITHM)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        require(iv.size == IV)
        cipher.bind(domain, sequence++, length, offset, code.takeIf { compact })
        val sealed = if (packed == null) cipher.doFinal(raw, offset, count) else cipher.doFinal(packed)
        require(sealed.size == (packed?.size ?: count) + TAG)
        guard()
        if (compact) stream.writeInt(code)
        stream.write(iv)
        stream.write(sealed)
        offset += count
      }
    }
    guard()
    stream.flush()
  }

  private fun read(
    version: Int,
    address: ReplicaAddress,
    key: SecretKey,
    input: InputStream,
    base: ReplicaBase?,
    authorize: (ReplicaAddress) -> ReplicaAccess,
  ): NotebookDocument {
    fun guard() = checkAccess(address, base, authorize)
    guard()
    val stream = DataInputStream(input)
    require(stream.readInt() == version)
    val compact = version == COMPACT
    val previous = basis(address, base)
    val domain = domain(address, UUID(stream.readLong(), stream.readLong()), version, previous)
    var sequence = 0
    var total = 0L
    val note = NotebookArchive.readReplica(previous) { limit, initial ->
      guard()
      val signed = stream.readInt()
      val length = if (signed < 0) {
        require(compact && initial != null && signed in -limit..-8)
        -signed
      } else signed.also { require(it in 1..limit) }
      require(total + length <= MAX_PLAINTEXT)
      var raw: ByteArray? = null
      var offset = 0
      while (offset < length) {
        guard()
        val count = minOf(CHUNK, length - offset)
        val code = if (compact) stream.readInt() else count
        require(code in 1..count)
        val iv = ByteArray(IV).also(stream::readFully)
        val sealed = ByteArray(code + TAG).also(stream::readFully)
        val cipher = Cipher.getInstance(ALGORITHM)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG * 8, iv))
        cipher.bind(domain, sequence++, signed, offset, code.takeIf { compact })
        val data = cipher.doFinal(sealed)
        require(data.size == code)
        guard()
        val target = raw ?: ByteArray(length).also { raw = it }
        if (code == count) data.copyInto(target, offset) else ReplicaCompression.inflate(data, target, offset, count)
        offset += count
      }
      val decoded = requireNotNull(raw)
      val bytes = if (signed < 0) ReplicaCompression.reconstruct(requireNotNull(initial), decoded, limit) else decoded
      total += bytes.size
      require(total <= MAX_PLAINTEXT)
      bytes
    }
    require(note.info.id == address.note.toString() && stream.read() == -1)
    guard()
    return note
  }

  private fun domain(
    address: ReplicaAddress,
    transfer: UUID,
    version: Int,
    previous: NotebookArchive.Plan?,
  ): ByteArray {
    val result = ByteArrayOutputStream()
    DataOutputStream(result).use { output ->
      fun append(id: UUID) {
        output.writeLong(id.mostSignificantBits)
        output.writeLong(id.leastSignificantBits)
      }
      output.writeUTF("dev.pampa.pampanotes.quaderno.replica")
      output.writeInt(version)
      append(address.account)
      append(address.collection)
      append(address.note)
      append(address.generation)
      output.writeInt(address.epoch)
      output.writeBoolean(address.parent != null)
      address.parent?.let(::append)
      append(transfer)
      if (version == COMPACT) {
        output.writeBoolean(previous != null)
        if (previous != null) output.write(previous.replicaIdentity())
      }
    }
    return result.toByteArray()
  }

  private fun Cipher.bind(domain: ByteArray, sequence: Int, length: Int, offset: Int, code: Int?) {
    updateAAD(domain)
    updateAAD(ByteBuffer.allocate(12).putInt(sequence).putInt(length).putInt(offset).array())
    if (code != null) updateAAD(ByteBuffer.allocate(4).putInt(code).array())
  }

  private fun checkAccess(address: ReplicaAddress, base: ReplicaBase?, authorize: (ReplicaAddress) -> ReplicaAccess) {
    if (authorize(address) != ReplicaAccess.ORDINARY || base != null && authorize(base.address) != ReplicaAccess.ORDINARY) {
      throw SecurityException("Replica unavailable")
    }
  }
}
