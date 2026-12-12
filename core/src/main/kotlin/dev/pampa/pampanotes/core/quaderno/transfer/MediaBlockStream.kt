package dev.pampa.pampanotes.core.quaderno.transfer

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * One private media version over a caller-owned, already authenticated and
 * encrypted peer connection. No addresses, discovery or fallback transport.
 * The caller pins the peer to the account and version, bounds I/O time and
 * closes the connection on return or revocation. A fresh connection can
 * continue with the same receiver and starts from its verified blocks.
 */
internal class MediaBlockStream(
  input: InputStream,
  output: OutputStream,
  private val authorized: () -> Boolean,
) {
  private val reader = DataInputStream(input.buffered(BUFFER))
  private val writer = DataOutputStream(output.buffered(BUFFER))

  /** Send only blocks explicitly requested from this one authorized source. */
  fun provide(manifest: MediaManifest, source: ReplicaSource): Int {
    fun guard() = ensure(authorized() && source.permitted())
    guard()
    ensure(manifest.accountId == source.accountId && manifest.media == source.media)
    val binding = manifest.storageKey().hexToByteArray()
    expectBinding(binding)
    guard()
    writeBinding(binding)
    writer.writeInt(manifest.blockSize)
    for (index in 0 until manifest.blockCount) {
      if (index % 256 == 0) guard()
      writer.write(manifest.hashBytes(index))
    }
    guard()
    writer.flush()
    val buffer = ByteArray(BUFFER)
    var previous = -1
    var sent = 0
    while (true) {
      guard()
      val index = reader.readInt()
      if (index == FINISHED) return sent
      ensure(index > previous && index < manifest.blockCount)
      guard()
      val block = manifest.block(index)
      source.openRange(block.offset, block.length).use { raw ->
        guard()
        writer.writeInt(index)
        var left = block.length
        while (left > 0) {
          guard()
          val n = raw.read(buffer, 0, minOf(left, buffer.size))
          ensure(n > 0)
          guard()
          writer.write(buffer, 0, n)
          left -= n
        }
        ensure(raw.read() == -1)
      }
      guard()
      writer.writeInt(BLOCK_END)
      writer.flush()
      previous = index
      sent++
    }
  }

  fun fetch(
    account: String, media: MediaVersion, route: PrivateRoute, metered: Boolean, receiver: PrivateMediaReceiver,
    allowMetered: Boolean = false, known: MediaManifest? = null, cancelled: () -> Boolean = { false },
  ): MediaReceipt {
    if (cancelled()) return MediaReceipt.Cancelled
    if (!authorized()) return MediaReceipt.Waiting(0)
    fun stopped() = cancelled() || !authorized()
    if (metered && !allowMetered) {
      val local = known?.takeIf { it.accountId == account && it.media == media } ?: return MediaReceipt.Waiting(0)
      return receiver.receive(local, emptyList(), cancelled = ::stopped)
    }
    // Only translate errors from the connection, never a failure writing the local note.
    val manifest = try {
      readManifest(account, media, ::stopped) ?: return MediaReceipt.Cancelled
    } catch (failure: IOException) {
      if (stopped()) return MediaReceipt.Cancelled
      throw failure
    }
    receivedManifest = manifest
    val size = manifest.blockSize
    val buffer by lazy { ByteArray(manifest.block(0).length) }
    var healthy = true
    val peer = ReplicaSource(account, media, route, metered, { healthy && authorized() }) { offset, length ->
      healthy = false
      ensure(authorized() && !cancelled())
      val index = (offset / size).toInt()
      ensure(index in 0 until manifest.blockCount && manifest.block(index).length == length && offset == index.toLong() * size)
      writer.writeInt(index)
      writer.flush()
      ensure(reader.readInt() == index)
      // The receiver checks the digest and writes only complete blocks. Never
      // let it see bytes from a truncated reply or the next frame.
      val bytes = buffer
      var cursor = 0
      while (cursor < length) {
        ensure(authorized() && !cancelled())
        val n = minOf(BUFFER, length - cursor)
        reader.readFully(bytes, cursor, n)
        cursor += n
      }
      ensure(reader.readInt() == BLOCK_END && authorized() && !cancelled())
      healthy = true
      ByteArrayInputStream(bytes, 0, length)
    }
    val result = receiver.receive(manifest, listOf(peer), allowMetered, ::stopped)
    if (healthy && !stopped()) {
      // The peer does not need a receipt to retain its data. A lost close
      // notification cannot turn a published local file into a failed copy.
      try {
        writer.writeInt(FINISHED)
        writer.flush()
      } catch (_: IOException) {
        // The owner closes the channel in either case.
      }
    }
    return result
  }

  /** Available after a complete header. Retain the verified manifest in the
   * same private scope to inspect progress without contacting a metered peer. */
  var receivedManifest: MediaManifest? = null
    private set

  private fun readManifest(account: String, media: MediaVersion, stopped: () -> Boolean): MediaManifest? {
    val binding = media.storageKey(account).hexToByteArray()
    writeBinding(binding)
    writer.flush()
    expectBinding(binding)
    val size = reader.readInt()
    ensure(size in 1..1_048_576)
    val count = (media.byteCount - 1L) / size + 1
    ensure(count in 1..65_536L)
    val digest = ByteArray(32)
    val hashes = List(count.toInt()) { index ->
      if (index % 256 == 0 && stopped()) return null
      reader.readFully(digest)
      digest.toHexString()
    }
    if (stopped()) return null
    return MediaManifest(account, media, size, hashes)
  }

  private fun writeBinding(bytes: ByteArray) {
    writer.writeInt(MAGIC)
    writer.write(bytes)
  }

  private fun expectBinding(bytes: ByteArray) {
    ensure(reader.readInt() == MAGIC)
    val actual = ByteArray(32)
    reader.readFully(actual)
    ensure(bytes.contentEquals(actual))
  }

  private fun ensure(condition: Boolean) {
    if (!condition) throw IOException("Private media stream unavailable")
  }

  private companion object {
    const val MAGIC = 0x514D4201
    const val BUFFER = 64 * 1024
    const val BLOCK_END = 0x514D4542
    const val FINISHED = -1
  }
}
