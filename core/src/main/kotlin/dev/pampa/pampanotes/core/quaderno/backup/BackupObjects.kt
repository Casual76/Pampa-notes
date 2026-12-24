package dev.pampa.pampanotes.core.quaderno.backup

import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.READ
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class BackupKind { CONTENT, MANIFEST }

/** Directory privata con un solo scrittore. Il chiamante assegna UUID casuali mai riutilizzati. */
class BackupObjects(
  val directory: File,
  val account: UUID,
  val library: UUID,
  private val key: SecretKey,
  private val authorized: () -> Boolean,
) {
  init { require(Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS)) }

  internal fun generation(directory: File) = BackupObjects(directory, account, library, key, authorized)

  fun checkAccess() {
    if (!authorized()) throw SecurityException("Backup unavailable")
  }

  fun put(id: UUID, kind: BackupKind, size: Long, write: (OutputStream) -> Unit) {
    checkAccess()
    require(size in 1..MAX_SIZE)
    val target = path(id)
    requireAbsent(target)
    val domain = domain(id, kind, size)
    val temp = Files.createTempFile(directory.toPath(), ".backup-", ".part")
    try {
      temp.toFile().outputStream().use { file ->
        val blocks = BlockWriter(size) { offset, bytes, count ->
          checkAccess()
          val cipher = Cipher.getInstance(ALGORITHM)
          cipher.init(Cipher.ENCRYPT_MODE, key)
          val iv = cipher.iv
          require(iv.size == IV)
          cipher.bind(domain, offset, count)
          val sealed = cipher.doFinal(bytes, 0, count)
          require(sealed.size == count + TAG)
          file.write(iv)
          file.write(sealed)
        }
        write(blocks)
        blocks.finish()
        file.fd.sync()
      }
      checkAccess()
      // ATOMIC_MOVE può sostituire il destinatario. La directory è riservata a questo scrittore.
      requireAbsent(target)
      Files.move(temp, target, ATOMIC_MOVE)
      FileChannel.open(directory.toPath(), READ).use { it.force(true) }
    } finally {
      Files.deleteIfExists(temp)
    }
  }

  /** [output] resta del chiamante, che scarta l'intera copia provvisoria in caso di errore. */
  fun read(id: UUID, kind: BackupKind, size: Long, output: OutputStream) {
    checkAccess()
    require(size in 1..MAX_SIZE)
    val source = path(id)
    if (!Files.isRegularFile(source, NOFOLLOW_LINKS)) throw IOException("Missing backup object")
    val domain = domain(id, kind, size)
    val iv = ByteArray(IV)
    val sealed = ByteArray(blockSize(size) + TAG)
    DataInputStream(Files.newInputStream(source)).use { input ->
      var offset = 0L
      while (offset < size) {
        checkAccess()
        val count = blockSize(size - offset)
        input.readFully(iv)
        input.readFully(sealed, 0, count + TAG)
        val cipher = Cipher.getInstance(ALGORITHM)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG * 8, iv))
        cipher.bind(domain, offset, count)
        val plain = cipher.doFinal(sealed, 0, count + TAG)
        require(plain.size == count)
        checkAccess()
        output.write(plain)
        offset += count
      }
      if (input.read() != -1) throw IOException("Trailing backup data")
    }
    checkAccess()
  }

  private fun path(id: UUID): Path = directory.toPath().resolve("$id.obj")

  private fun requireAbsent(path: Path) {
    if (!Files.notExists(path, NOFOLLOW_LINKS)) throw FileAlreadyExistsException(path.toString())
  }

  private fun domain(id: UUID, kind: BackupKind, size: Long) =
    "dev.pampa.pampanotes.quaderno.backup/v1/$account/$library/$id/${kind.name}/$size/$BLOCK".encodeToByteArray()

  private fun Cipher.bind(domain: ByteArray, offset: Long, count: Int) {
    updateAAD(domain)
    updateAAD(ByteBuffer.allocate(12).putLong(offset).putInt(count).array())
  }

  // Le chiamate write e flush del produttore non definiscono i confini dei blocchi.
  private class BlockWriter(
    private val size: Long,
    private val seal: (Long, ByteArray, Int) -> Unit,
  ) : OutputStream() {
    private val block = ByteArray(blockSize(size))
    private val single = ByteArray(1)
    private var offset = 0L
    private var used = 0
    private var failed = false

    override fun write(value: Int) {
      single[0] = value.toByte()
      write(single, 0, 1)
    }

    override fun write(bytes: ByteArray, off: Int, len: Int) {
      check(!failed)
      failed = true // Un errore intercettato dal produttore impedisce comunque la pubblicazione.
      if (off < 0 || len < 0 || off > bytes.size - len) throw IndexOutOfBoundsException()
      require(len <= size - offset - used)
      var cursor = off
      val end = off + len
      while (cursor < end) {
        val count = minOf(block.size - used, end - cursor)
        bytes.copyInto(block, used, cursor, cursor + count)
        used += count
        cursor += count
        if (used == block.size || offset + used == size) {
          seal(offset, block, used)
          offset += used
          used = 0
        }
      }
      failed = false
    }

    fun finish() {
      require(!failed && offset == size)
    }
  }

  companion object {
    /** The largest content, and the largest file which it can become: each block adds its few bytes. */
    private const val MAX_SIZE = 64L shl 30
    const val MAX_FILE = MAX_SIZE + (MAX_SIZE shr 10)
    /** The one with the list of the others: it is read from every copy only to show them. */
    const val MAX_MANIFEST_FILE = BackupManifest.MAX_BYTES + (BackupManifest.MAX_BYTES shr 10).toLong()
    private const val BLOCK = 256 * 1024
    private const val TAG = 16
    private const val IV = 12
    private const val ALGORITHM = "AES/GCM/NoPadding"

    private fun blockSize(remaining: Long) = minOf(remaining, BLOCK.toLong()).toInt()
  }
}
