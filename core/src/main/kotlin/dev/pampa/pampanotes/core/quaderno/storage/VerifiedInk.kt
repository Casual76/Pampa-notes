package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.importing.PampaNoteContainer
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.Collections
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * A decoded block is reusable only after reading its bytes again from the current archive.
 * No object produced by the writer or by the editor can be used as a decoded block.
 */
internal class VerifiedInk private constructor(
  val digest: String, val size: Int, val strokes: List<PenStroke>, private val points: Int,
) {
  fun forWriting() = NotebookArchive.Block(digest, size, strokes)

  companion object {
    fun read(
      zip: ZipFile, digest: String, budget: InkBlocks.Budget, known: VerifiedInk? = null,
      checkpoint: () -> Unit,
    ): VerifiedInk {
      val cached = known?.takeIf { it.digest == digest }
      val buffer = verifiedPayload(zip, digest, InkBlocks.MAX_BYTES.toLong(), cached?.size, checkpoint)
      if (buffer == null) {
        checkNotNull(cached)
        require(cached.strokes.size <= budget.strokes && cached.points <= budget.points)
        budget.strokes -= cached.strokes.size
        budget.points -= cached.points
        return cached
      }
      val before = budget.points
      val strokes = InkBlocks.decode(buffer, budget)
      return VerifiedInk(digest, buffer.size, Collections.unmodifiableList(strokes), before - budget.points)
    }
  }
}

private const val CHUNK = 64 * 1024

/**
 * Read exactly once into the final buffer. A known decoded group of the same size only needs a
 * small scratch buffer for integrity checks. A null result acknowledges that group and nothing else.
 */
internal fun verifiedPayload(
  zip: ZipFile, digest: String, limit: Long, verifiedSize: Int? = null, checkpoint: () -> Unit,
): ByteArray? {
  require(PampaNoteContainer.hashPattern.matches(digest))
  val entry = requireNotNull(zip.getEntry(NotebookArchive.blob(digest)))
  require(!entry.isDirectory && entry.size in 1L..minOf(limit, Int.MAX_VALUE.toLong()) && entry.crc in 0..0xffffffffL)
  require(entry.method == ZipEntry.STORED || entry.method == ZipEntry.DEFLATED)
  checkpoint()
  val size = entry.size.toInt()
  val reuse = verifiedSize == size
  val buffer = ByteArray(if (!reuse) size else minOf(CHUNK, size))
  val crc = CRC32()
  val sha = MessageDigest.getInstance("SHA-256")
  zip.getInputStream(entry).use { input ->
    var position = 0
    while (position < size) {
      checkpoint()
      if (Thread.currentThread().isInterrupted) throw InterruptedIOException("PN read interrupted")
      val offset = if (!reuse) position else 0
      val count = input.read(buffer, offset, minOf(size - position, CHUNK))
      require(count > 0) { "Incomplete PN block" }
      crc.update(buffer, offset, count)
      sha.update(buffer, offset, count)
      position += count
    }
    checkpoint()
    require(input.read() == -1 && crc.value == entry.crc && sha.digest().toHexString() == digest) {
      "Notebook block integrity mismatch"
    }
  }
  checkpoint()
  return if (reuse) null else buffer
}
