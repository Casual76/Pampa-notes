package dev.pampa.pampanotes.core.quaderno.search

import android.os.Build
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.quaderno.editing.findTyped
import dev.pampa.pampanotes.core.quaderno.model.*
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

/** Q01 checks ART's Unicode handling and a second reader in an empty private test directory. */
class LongSearchDeviceTest {
  @Test fun textAndCurrentVoiceStaySearchableBeyondTheFormerCut() {
    val runner = InstrumentationRegistry.getInstrumentation()
    val context = runner.targetContext
    require(context.packageName == "dev.pampa.pampanotes.core.test" && context.packageName == runner.context.packageName)
    val root = Files.createTempDirectory(context.cacheDir.toPath(), "long-search-").toFile()
    val term = "caffe\u0300 lunare"
    val body = "a".repeat(65_532) + "giada azzurra " + "moto ".repeat(26_880) + "👩\u200d🔬 e 👩, 🇮🇹 e 🇮. $term"
    val speech = "voce ".repeat(39_999) + "giroscopio"
    val note = NotebookDocument(
      info = NoteInfo(id = "s", title = "Lezione"),
      pages = listOf(NotePage(id = "p", text = PageText(body))),
      recordings = listOf(Recording(id = "r", parts = emptyList(), currentVersion = "v",
        versions = listOf(RecordingVersion(id = "v", text = speech, model = "test")))),
    )
    val cold: Long
    try {
      NotebookSearchIndex(root).use { it.upsert(note) }
      // Force the archived path on ART even with a large emulator heap.
      NotebookSearchIndex(root, maxResidentBytes = 0).use { index ->
        val start = System.nanoTime()
        val r = index.search("giada azzurra")
        cold = System.nanoTime() - start
        assertEquals(65_532, r.noteHits.single().matchStart)
        assertEquals(0L, index.retainedTextBytes)
        assertTrue(root.listFiles().orEmpty().none { it.extension == "tmp" })
        assertFalse(r.incomplete)
        val hit = index.search("caffè lunare").noteHits.single()
        assertEquals(body.indexOf(term), hit.matchStart)
        assertEquals(body.length, hit.matchEnd)
        assertEquals(term, hit.snippet.run { text.substring(highlightStart, highlightEnd) })
        val folded = note.findTyped("caffè lunare").matches.single()
        assertEquals(body.indexOf(term), folded.start)
        assertEquals(body.length, folded.end)
        for (emoji in listOf("👩", "🇮")) {
          val position = body.lastIndexOf(emoji)
          assertEquals(position, index.search(emoji).noteHits.single().matchStart)
          assertEquals(position, note.findTyped(emoji).matches.single().start)
        }
        val voice = index.search("giroscopio")
        assertTrue(voice.noteHits.isEmpty())
        assertEquals("r", voice.transcriptHits.single().recordingId)
        assertTrue(index.search("giroscopio", writtenOnly = true).isEmpty)
        index.upsert(note.copy(info = note.info.copy(locked = true), revision = note.revision + 1))
      }
      NotebookSearchIndex(root).use {
        assertTrue(it.search("giada").isEmpty)
        assertTrue(it.search("giroscopio").isEmpty)
      }
    } finally { check(root.deleteRecursively()) }
    runner.sendStatus(2, Bundle().apply {
      putString("qnLongSearch", "api=${Build.VERSION.SDK_INT} body=${body.length} voice=${speech.length} " +
        "archived=1 coldMs=${cold / 1e6} verified=1")
    })
  }
}
