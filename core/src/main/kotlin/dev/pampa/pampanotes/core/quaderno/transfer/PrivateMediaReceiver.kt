package dev.pampa.pampanotes.core.quaderno.transfer

import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption.READ
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

sealed interface MediaReceipt {
  data class Available(val file: File) : MediaReceipt
  data class Waiting(val verifiedPrefixBytes: Long) : MediaReceipt
  data object InProgress : MediaReceipt
  data object Cancelled : MediaReceipt
  data object OverLimit : MediaReceipt
  data object Corrupt : MediaReceipt
}

/**
 * Ricezione sincrona fuori dal thread UI. Il chiamante riserva una directory privata
 * già creata, esclusa dal backup cloud, senza altri scrittori né altri processi.
 * [maxStagingBytes] è il budget per un singolo parziale. Nessuna espulsione automatica.
 * Errori del disco e impossibilità di pubblicare atomicamente risalgono come IOException.
 */
class PrivateMediaReceiver(privateDirectory: File, private val maxStagingBytes: Long) {
  private val directory = privateDirectory.canonicalFile

  init {
    require(directory.isDirectory)
    require(maxStagingBytes >= 0)
  }

  /**
   * Solo Available dà accesso alla copia locale. Richiamare con il medesimo manifesto
   * e le vie aggiornate per riprendere. L'annullamento è cooperativo e conserva i blocchi
   * verificati. Al cambio di account il chiamante deve annullare il lavoro in corso.
   */
  fun receive(
    manifest: MediaManifest,
    sources: List<ReplicaSource>,
    allowMetered: Boolean = false,
    cancelled: () -> Boolean = { false },
  ): MediaReceipt {
    val key = manifest.storageKey()
    val destination = File(directory, "$key.media")
    if (!active.add(destination)) return MediaReceipt.InProgress
    try {
      if (cancelled()) return MediaReceipt.Cancelled
      val media = manifest.media
      val buffer by lazy { ByteArray(manifest.block(0).length) }
      val present = regularFileExists(destination)
      if (present && matchesFile(destination, media, buffer, cancelled)) {
        syncDirectory()
        return MediaReceipt.Available(destination)
      }
      if (cancelled()) return MediaReceipt.Cancelled
      if (media.byteCount > maxStagingBytes) return MediaReceipt.OverLimit

      val peers = ArrayDeque(sources.filter {
        it.accountId == manifest.accountId && it.media == media && (!it.metered || allowMetered)
      }.sortedBy { it.route })
      val partial = File(directory, "$key.part")
      if (!regularFileExists(partial) && !present && peers.none { it.permitted() }) return MediaReceipt.Waiting(0)
      val previous = if (present) RandomAccessFile(destination, "r") else null
      previous.use { original ->
        RandomAccessFile(partial, "rw").use { file ->
          syncDirectory()
          // Il parziale stesso è il registro. Dopo un arresto, riverificare ogni
          // intervallo anche oltre un blocco danneggiato o scritto a metà.
          for (index in 0 until manifest.blockCount) {
            if (cancelled()) return MediaReceipt.Cancelled
            val block = manifest.block(index)
            if (file.length() >= block.offset + block.length) {
              file.seek(block.offset)
              file.readFully(buffer, 0, block.length)
              if (block.matches(buffer)) continue
            }
            val recovered = if (original != null && original.length() >= block.offset + block.length) {
              original.seek(block.offset)
              original.readFully(buffer, 0, block.length)
              block.matches(buffer)
            } else false
            if (!recovered) peers.fetch(block, buffer, cancelled)?.let { return it }
            file.seek(block.offset)
            file.write(buffer, 0, block.length)
            if (index + 1 < manifest.blockCount) file.fd.sync()
          }
          if (file.length() > media.byteCount) file.setLength(media.byteCount)
          file.fd.sync()
        }
      }

      val valid = matchesFile(partial, media, buffer, cancelled)
      if (cancelled()) return MediaReceipt.Cancelled
      if (!valid) return MediaReceipt.Corrupt
      Files.move(partial.toPath(), destination.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
      syncDirectory()
      return MediaReceipt.Available(destination)
    } finally {
      active.remove(destination)
    }
  }

  private fun syncDirectory() {
    FileChannel.open(directory.toPath(), READ).use { it.force(true) }
  }

  // null indica che il buffer è pronto. Una via sana resta in testa anche
  // per il blocco successivo. Lo stesso intervallo si ritenta solo dopo un problema.
  private fun ArrayDeque<ReplicaSource>.fetch(
    block: MediaBlock,
    buffer: ByteArray,
    cancelled: () -> Boolean,
  ): MediaReceipt? {
    var failure: MediaReceipt = MediaReceipt.Waiting(block.offset)
    while (isNotEmpty()) {
      if (cancelled()) return MediaReceipt.Cancelled
      val peer = first()
      if (peer.permitted()) {
        val exact = try {
          DataInputStream(peer.openRange(block.offset, block.length)).use {
            it.readFully(buffer, 0, block.length)
            it.read() == -1
          }
        } catch (_: IOException) {
          // Solo errori della sorgente. Gli errori del disco devono risalire al chiamante.
          removeFirst()
          continue
        }
        if (cancelled()) return MediaReceipt.Cancelled
        if (!exact || !block.matches(buffer)) failure = MediaReceipt.Corrupt
        else if (peer.permitted()) return null
      }
      removeFirst()
    }
    return if (cancelled()) MediaReceipt.Cancelled else failure
  }

  private fun regularFileExists(file: File): Boolean {
    val path = file.toPath()
    if (Files.notExists(path, NOFOLLOW_LINKS)) return false
    if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) throw IOException("Percorso media non regolare")
    return true
  }

  private fun matchesFile(
    file: File,
    media: MediaVersion,
    buffer: ByteArray,
    cancelled: () -> Boolean,
  ): Boolean {
    if (file.length() != media.byteCount) return false
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
      while (true) {
        if (cancelled()) return false
        val read = input.read(buffer)
        if (read == -1) break
        digest.update(buffer, 0, read)
      }
    }
    return digest.digest().toHexString() == media.sha256
  }

  private companion object {
    val active = ConcurrentHashMap.newKeySet<File>()
  }
}
