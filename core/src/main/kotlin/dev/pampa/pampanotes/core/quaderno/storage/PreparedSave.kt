package dev.pampa.pampanotes.core.quaderno.storage

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest

internal enum class PublicationStep { STAGED, PREPARED, INSTALLED }

internal class UnconfirmedPublication(cause: Throwable) : IOException("Notebook publication unconfirmed", cause)

/** The delta already contains the final central directory with absolute entry offsets. */
internal class PreparedSave(
  val append: Boolean,
  val baseSize: Long,
  val size: Long,
  val previousHash: ByteArray,
  val payloadHash: ByteArray,
) {
  val finalSize: Long

  init {
    require(size >= 22 && (baseSize >= 22 || baseSize == -1L && !append))
    require(previousHash.size == HASH_SIZE && payloadHash.size == HASH_SIZE)
    require(!append || baseSize <= Long.MAX_VALUE - size)
    finalSize = if (append) baseSize + size else size
  }

  fun write(marker: File) {
    val bytes = ByteBuffer.allocate(RECORD_SIZE)
      .putInt(MAGIC)
      .putInt(if (append) 1 else 0)
      .putLong(baseSize)
      .putLong(size)
      .put(previousHash)
      .put(payloadHash)
    bytes.put(seal(marker, bytes.array()))
    val temp = File(marker.path + ".new")
    FileOutputStream(temp).use {
      it.write(bytes.array())
      it.fd.sync()
    }
    Files.move(temp.toPath(), marker.toPath(), ATOMIC_MOVE)
  }

  fun checkPayload(source: File, offset: Long = 0L) {
    require(source.isFile && source.length() - offset == size) { "Missing or truncated notebook generation" }
    val digest = MessageDigest.getInstance("SHA-256")
    RandomAccessFile(source, "r").use { input ->
      input.seek(offset)
      val buffer = ByteArray(64 * 1024)
      while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        digest.update(buffer, 0, count)
      }
    }
    require(payloadHash.contentEquals(digest.digest())) { "Damaged notebook generation" }
  }

  companion object {
    private const val MAGIC = 0x504e5701
    private const val HASH_SIZE = 32
    private const val RECORD_SIZE = 24 + 3 * HASH_SIZE

    private fun seal(marker: File, record: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").run {
      update(marker.name.encodeToByteArray())
      update(record, 0, RECORD_SIZE - HASH_SIZE)
      digest()
    }

    fun read(marker: File): PreparedSave {
      val bytes = ByteBuffer.allocate(RECORD_SIZE)
      RandomAccessFile(marker, "r").use { input ->
        require(input.length() == RECORD_SIZE.toLong()) { "Invalid notebook journal length" }
        input.readFully(bytes.array())
      }
      val checksum = bytes.array().copyOfRange(RECORD_SIZE - HASH_SIZE, RECORD_SIZE)
      require(checksum.contentEquals(seal(marker, bytes.array()))) { "Damaged notebook journal" }
      require(bytes.int == MAGIC)
      val mode = bytes.int
      require(mode in 0..1)
      fun hash() = ByteArray(HASH_SIZE).also { bytes.get(it) }
      return PreparedSave(mode == 1, bytes.long, bytes.long, hash(), hash())
    }
  }
}
