package dev.pampa.pampanotes.quaderno

import android.os.Handler
import android.os.HandlerThread
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.checkWordListening
import dev.pampa.pampanotes.quaderno.playback.AndroidListeningRoute
import dev.pampa.pampanotes.quaderno.playback.AndroidTrack
import dev.pampa.pampanotes.quaderno.playback.LocalTrack
import dev.pampa.pampanotes.quaderno.playback.NotebookPlayer
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.Test

class LottoAQListeningDeviceTest : LongNoteDeviceBench() {
  @Test fun aq01AWordPlaysWithoutAskingForEachStroke() = probe("AQ01", generate = false) {
    withContext(Dispatchers.Main.immediate) { checkWordListening(context) }
    report("phase=verified taps=6 recordings=2 edges=2")
  }

  /** Silence with no microphone, media library, or existing recording involved. */
  @Test fun aq02TheAndroidDecoderStartsAtTheKeptEdge() = probe("AQ02", generate = false) {
    val rate = 16000
    val size = 12 * rate * 2
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
      put("RIFF".encodeToByteArray())
      putInt(36 + size)
      put("WAVEfmt ".encodeToByteArray())
      putInt(16)
      putShort(1)
      putShort(1)
      putInt(rate)
      putInt(rate * 2)
      putShort(2)
      putShort(16)
      put("data".encodeToByteArray())
      putInt(size)
    }
    val wave = File(context.cacheDir, "silence.wav")
    RandomAccessFile(wave, "rw").use { file ->
      file.write(header.array())
      file.setLength(size + 44L)
    }
    val asset = Asset(NotebookArchive.sha256(wave), wave.length(), "audio/wav")
    val material = RecordingPart("lesson", asset, 12_000L, trimStartMs = 2_000L, trimEndMs = 10_000L)
    val recording = Recording(parts = listOf(material))
    val store = NotebookStore(library)
    val note = store.save(NotebookDocument(recordings = listOf(recording)), mapOf(asset.sha256 to wave))
    val decoded = Channel<Long>(Channel.UNLIMITED)
    val quit = CompletableDeferred<Unit>()
    val thread = HandlerThread("Quaderno AQ02")
    val player = NotebookPlayer(store, { context.cacheDir }, {
      thread.start()
      Handler(thread.looper).asCoroutineDispatcher()
    }, Dispatchers.IO, {
      val real = AndroidTrack()
      object : LocalTrack by real {
        override fun start() {
          val position = real.positionMs
          real.start()
          decoded.trySend(position)
        }
      }
    }, { thread.quitSafely(); quit.complete(Unit) }, AndroidListeningRoute(context))
    val positions = mutableListOf<Long>()
    try {
      // Cue before the trim, inside it, past the end, then past the end with no lead.
      for ((anchor, lead, expected) in listOf(
        Triple(500L, 2, 2_000L), Triple(7_500L, 2, 5_500L),
        Triple(11_500L, 2, 8_000L), Triple(11_500L, 0, 9_999L),
      )) {
        player.playLinked(note, AudioAnchor("lesson", anchor), lead)
        val actual = withTimeout(45_000) { decoded.receive() }
        positions += actual
        assertTrue("Decoder start $actual, expected $expected", abs(actual - expected) <= 250)
        assertTrue("Decoder outside trim at $actual", actual in 2_000L until 10_000L)
      }
    } finally {
      player.close()
      withTimeout(15_000) { quit.await() }
    }
    assertEquals(note, store.load(note.info.id))
    report("phase=verified samples=4 decoderMs=" + positions.joinToString(","))
  }
}
