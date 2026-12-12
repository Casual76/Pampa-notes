package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.transcription.Conditions
import dev.pampa.pampanotes.core.quaderno.transcription.Ticket
import java.io.IOException
import java.io.InputStream

/** A decoder can read only the audio of its confirmed pass. An operation that
 * merely checks for a previous result cannot re-send audio. The stream expires
 * when [consume] returns, also on errors and cancellation. */
fun <T> NotebookStore.useTranscriptionPart(
  ticket: Ticket,
  partId: String,
  conditions: () -> Conditions,
  consume: (InputStream) -> T,
): T {
  val input = onTranscription<TranscriptionPart?>(ticket.requestKey, ticket.owner, null, null, full = false) {
    it.part(ticket, partId, conditions)
  } ?: throw SecurityException("Recording part unavailable")
  return readTranscriptionPart(input, consume)
}

internal class TranscriptionPart(
  val id: String,
  val revision: Long,
  val asset: Asset,
  val check: () -> Unit,
)

internal class GuardedAudio(
  private val input: InputStream,
  private val check: () -> Unit,
) : InputStream() {
  private var closed = false

  private inline fun guarded(read: () -> Int): Int {
    if (closed) throw IOException("Recording part closed")
    try {
      check()
      return read()
    } catch (error: Exception) {
      closed = true
      throw error
    }
  }

  override fun read(): Int = guarded { input.read() }

  override fun read(bytes: ByteArray, off: Int, len: Int): Int {
    if (off < 0 || len < 0 || off > bytes.size - len) throw IndexOutOfBoundsException()
    return guarded { input.read(bytes, off, minOf(len, 64 * 1024)) }
  }

  override fun close() {
    closed = true
  }
}
