package dev.pampa.pampanotes.quaderno.voiceexport

import android.net.Uri
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.audio.PcmDecoder
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.NotebookFiles
import dev.pampa.pampanotes.quaderno.UnsupportedVoice
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Lotto CT · The recordings of other apps come in, and can be heard: three seconds of the same note, in seven ways. */
class OtherSoundsDeviceTest {
  @Test fun ct01TheRecordingsOfOtherAppsComeIn() = runBlocking {
    val tools = InstrumentationRegistry.getInstrumentation()
    val app = tools.targetContext
    val room = File(app.cacheDir, "ct01-${System.nanoTime()}").apply { mkdirs() }
    try {
      val store = NotebookStore(File(room, "library"))
      val files = NotebookFiles(app, store, NotebookMedia(app, store))
      val said = StringBuilder()
      for (name in listOf("voce.mp3", "messaggio.ogg", "studio.flac", "radio.aac", "vecchio.amr", "film.mp4", "iphone.m4a")) {
        val source = File(room, name).apply { outputStream().use { out -> tools.context.assets.open("lottoct/$name").use { it.copyTo(out) } } }
        val before = source.length()
        val started = System.nanoTime()
        val preview = files.prepare(Uri.fromFile(source), NoteInfo.ROOT)
        val part = preview.documents.single().recordings.single().parts.single()
        assertEquals("$name: ${part.durationMs}", true, abs(part.durationMs - 3_000) < 250)
        assertEquals(name, "audio/mp4", part.asset.mime)
        val own = preview.files.getValue(part.asset.sha256)
        assertNotNull("$name is as the ones of here", VoiceImport.acceptableTimes(part.asset, own, room) {})
        var loudest = 0
        var samples = 0L
        var rate = 0
        PcmDecoder.stream(own) { mono, hertz -> samples += mono.size; rate = hertz; for (one in mono) loudest = maxOf(loudest, abs(one.toInt())) }
        assertTrue("$name: $loudest", loudest > 1_000)
        assertTrue("$name: $samples at $rate", samples.toDouble() / rate in 2.7..3.4)
        assertEquals("the one which was chosen is not touched", before, source.length())
        said.append(" ${name.substringAfterLast('.')}=${(System.nanoTime() - started) / 1_000_000}")
        preview.directory.deleteRecursively()
      }
      val silent = File(room, "muto.mp4").apply { outputStream().use { out -> tools.context.assets.open("lottoct/muto.mp4").use { it.copyTo(out) } } }
      try {
        files.prepare(Uri.fromFile(silent), NoteInfo.ROOT)
        fail("a film without a voice")
      } catch (_: UnsupportedVoice) { }
      tools.sendStatus(2, Bundle().apply { putString("stream", "\nQUADERNO_H test=CT01 phase=verified ms:$said\n") })
    } finally { room.deleteRecursively() }
  }
}
