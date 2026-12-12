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

internal object NotebookReplica {
  private const val VERSION = 1
  private const val CHUNK = 256 * 1024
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
  ) {
    checkAccess(address, authorize)
    require(note.info.id == address.note.toString() && note.revision > 0 && note.draft == null)
    note.validate()
    val references = note.assets().mapTo(hashSetOf()) { it.sha256 }
    val logical = note.copy(
      recordings = note.recordings.map { it.currentWithReferences() },
      missingMedia = references,
    )
    val plan = NotebookArchive.Plan(listOf(logical), NotebookArchive.Profile.PRIVATE, replica = true)
    val stream = DataOutputStream(output)
    val transfer = UUID.randomUUID()
    stream.writeInt(VERSION)
    stream.writeLong(transfer.mostSignificantBits)
    stream.writeLong(transfer.leastSignificantBits)
    val domain = domain(address, transfer)
    var sequence = 0
    var total = 0L
    plan.writeReplica { raw ->
      total += raw.size
      require(raw.isNotEmpty() && total <= MAX_PLAINTEXT)
      stream.writeInt(raw.size)
      var offset = 0
      while (offset < raw.size) {
        checkAccess(address, authorize)
        val count = minOf(CHUNK, raw.size - offset)
        val cipher = Cipher.getInstance(ALGORITHM)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        require(iv.size == IV)
        cipher.bind(domain, sequence++, raw.size, offset)
        val sealed = cipher.doFinal(raw, offset, count)
        require(sealed.size == count + TAG)
        stream.write(iv)
        stream.write(sealed)
        offset += count
      }
    }
    checkAccess(address, authorize)
    stream.flush()
  }

  fun receive(
    address: ReplicaAddress,
    key: SecretKey,
    input: InputStream,
    authorize: (ReplicaAddress) -> ReplicaAccess,
  ): NotebookDocument {
    checkAccess(address, authorize)
    val stream = DataInputStream(input)
    require(stream.readInt() == VERSION)
    val domain = domain(address, UUID(stream.readLong(), stream.readLong()))
    var sequence = 0
    var total = 0L
    val note = NotebookArchive.readReplica { limit ->
      val length = stream.readInt()
      require(length in 1..limit)
      total += length
      require(total <= MAX_PLAINTEXT)
      val raw = ByteArray(length)
      var offset = 0
      while (offset < length) {
        checkAccess(address, authorize)
        val count = minOf(CHUNK, length - offset)
        val iv = ByteArray(IV).also(stream::readFully)
        val sealed = ByteArray(count + TAG).also(stream::readFully)
        val cipher = Cipher.getInstance(ALGORITHM)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG * 8, iv))
        cipher.bind(domain, sequence++, length, offset)
        val cleartext = cipher.doFinal(sealed)
        require(cleartext.size == count)
        cleartext.copyInto(raw, offset)
        offset += count
      }
      raw
    }
    require(note.info.id == address.note.toString() && stream.read() == -1)
    checkAccess(address, authorize)
    return note
  }

  private fun domain(address: ReplicaAddress, transfer: UUID): ByteArray {
    val result = ByteArrayOutputStream()
    DataOutputStream(result).use { output ->
      fun append(id: UUID) {
        output.writeLong(id.mostSignificantBits)
        output.writeLong(id.leastSignificantBits)
      }
      output.writeUTF("dev.pampa.pampanotes.quaderno.replica")
      output.writeInt(VERSION)
      append(address.account)
      append(address.collection)
      append(address.note)
      append(address.generation)
      output.writeInt(address.epoch)
      output.writeBoolean(address.parent != null)
      address.parent?.let(::append)
      append(transfer)
    }
    return result.toByteArray()
  }

  private fun Cipher.bind(domain: ByteArray, sequence: Int, length: Int, offset: Int) {
    updateAAD(domain)
    updateAAD(ByteBuffer.allocate(12).putInt(sequence).putInt(length).putInt(offset).array())
  }

  private fun checkAccess(address: ReplicaAddress, authorize: (ReplicaAddress) -> ReplicaAccess) {
    if (authorize(address) != ReplicaAccess.ORDINARY) throw SecurityException("Replica unavailable")
  }
}
