package dev.pampa.pampanotes.core.quaderno.storage

import java.io.Closeable
import java.io.File

/** A private workspace. Its note files enter the library only on explicit approval. */
class NotebookBatch internal constructor(
  internal val location: File,
  private val publish: (Map<String, Long>, Boolean, TranscriptionPreferences?, () -> Unit) -> Unit,
  private val release: () -> Unit,
) : Closeable {
  val store = NotebookStore(location)
  private var closed = false

  @Synchronized fun commit(
    expected: Map<String, Long>,
    transcribe: Boolean = false,
    consentPath: TranscriptionPreferences? = null,
    checkCancelled: () -> Unit = {},
  ) {
    check(!closed)
    try {
      publish(expected.toMap(), transcribe, consentPath, checkCancelled)
    } finally {
      if (!location.exists()) close()
    }
  }

  @Synchronized override fun close() {
    if (!closed) {
      closed = true
      release()
    }
  }
}
