package dev.pampa.pampanotes.core.quaderno.transfer

import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.storage.DocumentLocks
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption.*
import java.security.MessageDigest
import java.util.UUID

private const val BLOCK_SIZE = 1024 * 1024

/**
 * Uso seriale fuori dalla UI. Il chiamante riserva una directory privata già creata,
 * esclusa dal backup, e un budget per copia. Attesta il legame degli ID opachi di
 * risorsa e versione con account, nota, revisione e impronta tramite [prepare].
 */
class PrivateMediaSender(
  private val store: NotebookStore,
  privateDirectory: File,
  private val maxStagingBytes: Long,
) {
  private val directory = privateDirectory.canonicalFile

  init {
    require(directory.isDirectory)
    require(maxStagingBytes >= 0)
  }

  /** [permitted] resta vincolante per tutta la vita della copia, da chiudere con use. */
  fun prepare(
    accountId: String,
    noteId: String,
    revision: Long,
    media: MediaVersion,
    permitted: () -> Boolean,
  ): PreparedMediaSource = sourceIO {
    checkPermission(permitted)
    require(accountId.length in 1..1024 && accountId.isNotBlank())
    require(revision > 0 && media.byteCount <= minOf(maxStagingBytes, NotebookDocument.MAX_ASSET))
    // Nome locale casuale, creazione esclusiva e rimozione alla chiusura del descrittore.
    val path = directory.toPath().resolve(UUID.randomUUID().toString())
    val pin = store.pinRevision(noteId, revision)
    try {
      val file = FileChannel.open(path, CREATE_NEW, READ, WRITE, DELETE_ON_CLOSE)
      try {
        fun verify() {
          checkPermission(permitted)
          pin.deliver {}
        }
        val blocks = BlockWriter(Channels.newOutputStream(file), ::verify)
        store.copyLinkedAsset(noteId, revision, media.sha256, media.byteCount, blocks, ::verify)
        verify()
        val manifest = MediaManifest(accountId, media, BLOCK_SIZE, blocks.finish())
        PreparedMediaSource(manifest, file, pin, permitted)
      } catch (failure: Throwable) {
        file.close()
        throw failure
      }
    } catch (failure: Throwable) {
      pin.close()
      throw failure
    }
  }
}

/** La verifica dell'intero originale è già eseguita da copyAsset durante la stessa passata. */
private class BlockWriter(
  private val output: OutputStream,
  private val verify: () -> Unit,
) : OutputStream() {
  private val digest = MessageDigest.getInstance("SHA-256")
  private val hashes = mutableListOf<String>()
  private var used = 0

  override fun write(value: Int) = write(byteArrayOf(value.toByte()))

  override fun write(bytes: ByteArray, off: Int, len: Int) {
    verify()
    output.write(bytes, off, len)
    var position = off
    while (position < off + len) {
      val count = minOf(BLOCK_SIZE - used, off + len - position)
      digest.update(bytes, position, count)
      position += count
      used += count
      if (used == BLOCK_SIZE) {
        hashes.add(digest.digest().toHexString())
        used = 0
      }
    }
  }

  fun finish(): List<String> {
    if (used > 0) hashes.add(digest.digest().toHexString())
    return hashes
  }
}

/** Tutte le vie leggono la stessa copia verificata. La chiusura invalida anche i flussi aperti. */
class PreparedMediaSource internal constructor(
  val manifest: MediaManifest,
  private val file: FileChannel,
  private val pin: DocumentLocks.Revision,
  private val authorized: () -> Boolean,
) : Closeable {
  override fun close() {
    try { file.close() } finally { pin.close() }
  }

  /** Il chiamante attesta il canale e ne verifica la validità con [permitted].
   * Ogni apertura richiede esattamente un blocco del manifesto. */
  fun source(route: PrivateRoute, metered: Boolean, permitted: () -> Boolean): ReplicaSource {
    var active = true
    fun access(read: () -> Unit) = sourceIO {
      try {
        pin.deliver {
          if (!file.isOpen || !active) throw IOException("Sorgente chiusa")
          // La revoca della singola via lascia disponibili le altre.
          try {
            checkPermission(permitted)
          } catch (failure: Exception) {
            active = false
            throw failure
          }
          checkPermission(authorized)
          read()
        }
      } catch (failure: Exception) {
        if (active) close()
        throw failure
      }
    }
    val available = {
      try {
        access {}
        true
      } catch (_: IOException) {
        false
      }
    }
    return ReplicaSource(manifest.accountId, manifest.media, route, metered, available) { offset, length ->
      access {}
      if (offset !in 0 until manifest.media.byteCount || offset % BLOCK_SIZE != 0L ||
        length != manifest.block((offset / BLOCK_SIZE).toInt()).length) {
        throw IOException("Blocco non previsto dal manifesto")
      }
      BlockInput(file, offset, length, ::access)
    }
  }
}

private class BlockInput(
  private val file: FileChannel,
  private var position: Long,
  private var remaining: Int,
  private val access: (() -> Unit) -> Unit,
) : InputStream() {
  private var closed = false
  private val single = ByteArray(1)

  override fun close() { closed = true }

  override fun read(): Int =
    if (read(single, 0, 1) == -1) -1 else single[0].toInt() and 255

  override fun read(bytes: ByteArray, off: Int, len: Int): Int {
    if (off < 0 || len < 0 || off > bytes.size - len) throw IndexOutOfBoundsException()
    if (closed) throw IOException("Blocco chiuso")
    if (len == 0) return 0
    if (remaining == 0) return -1
    var count = 0
    access {
      val buffer = ByteBuffer.wrap(bytes, off, minOf(len, remaining, 65536))
      count = file.read(buffer, position)
      if (count <= 0) throw IOException("Blocco incompleto")
    }
    position += count
    remaining -= count
    return count
  }
}

private fun checkPermission(permitted: () -> Boolean) {
  if (!permitted()) throw IOException("Media non disponibile")
}

// Anche un indice non valido o una verifica dell'archivio fallita sono errori della sorgente.
private inline fun <T> sourceIO(action: () -> T): T = try {
  action()
} catch (failure: IOException) {
  throw failure
} catch (failure: Exception) {
  throw IOException("Media non disponibile", failure)
}
