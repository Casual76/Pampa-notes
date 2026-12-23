package dev.pampa.pampanotes.core.quaderno

import dev.pampa.pampanotes.core.quaderno.aria.AriaContext
import dev.pampa.pampanotes.core.quaderno.aria.NoteRevision
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.AudioProjection
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.File
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Lotto BO · What was cut from a recording is gone everywhere: in the library, in an exported copy, in what is read aloud. */
class LottoBOCutVoiceTest {
  @get:Rule val temp = TemporaryFolder()
  private val store by lazy { NotebookStore(temp.newFolder("notes")) }
  private val words = List(24) { "p${it}_" }

  /** Two minutes, a word every five seconds, and only the second minute is kept. */
  private fun lesson(vararg spoken: AudioAnchor, until: Long? = null): NotebookDocument {
    val file = temp.newFile().apply { writeBytes(ByteArray(64) { it.toByte() }) }
    val asset = Asset(NotebookArchive.sha256(file), file.length(), "audio/mp4")
    var at = 0
    val anchors = words.mapIndexed { i, word ->
      TextAnchor(at, at + word.length, AudioAnchor("voce", i * 5_000L, i * 5_000L + 4_000L)).also { at += word.length }
    }
    return store.save(NotebookDocument(
      info = NoteInfo(title = "Fisica"),
      pages = listOf(NotePage(id = "p1", strokes = spoken.mapIndexed { i, audio ->
        PenStroke(id = "s$i", audio = audio, points = InkPoints.Builder().apply { add(9f, 9f, 0); add(20f, 9f, 8) }.build())
      })),
      recordings = listOf(Recording(id = "r", title = "Lezione",
        parts = listOf(RecordingPart("voce", asset, 120_000L, trimStartMs = 60_000L, trimEndMs = until)),
        versions = listOf(RecordingVersion(id = "v", text = words.joinToString(""), anchors = anchors, model = "prova")),
        currentVersion = "v")),
    ), mapOf(asset.sha256 to file))
  }

  private fun read(note: NotebookDocument): List<Pair<AudioAnchor, String>> =
    store.transcriptCandidates(NoteRevision(note.info.id, note.revision), pageId = "p1") { true }.map { candidate ->
      candidate.window.interval to store.transcriptContext(candidate.window, limit = 1_000) { true }.excerpts.joinToString("") { it.text }
    }

  @Test fun theLibraryCountsWhatIsLeft() {
    val note = lesson()
    assertEquals(60_000L, store.catalog().durations[note.info.id])
    val whole = store.save(note.copy(recordings = note.recordings.map { r -> r.copy(parts = r.parts.map { it.copy(trimStartMs = 0L) }) }))
    assertEquals(120_000L, store.catalog().durations[whole.info.id])
  }

  @Test fun readingBeginsWhereTheVoiceBegins() {
    val (window, text) = read(lesson()).single()
    assertEquals(AudioAnchor("voce", 60_000L, 90_000L), window)
    assertEquals(words.subList(12, 18).joinToString(""), text)
  }

  @Test fun aroundAWordNothingOfTheCutIsRead() {
    // In the cut, close to it, and close to the end.
    val (first, last) = read(lesson(AudioAnchor("voce", 20_000L), AudioAnchor("voce", 65_000L), AudioAnchor("voce", 119_000L)))
    assertEquals(AudioAnchor("voce", 60_000L, 75_000L), first.first)
    assertEquals(words.subList(12, 15).joinToString(""), first.second)
    assertEquals(AudioAnchor("voce", 109_000L, 120_000L), last.first)
  }

  @Test fun theEndIsCutTooAndNothingAfterItIsRead() {
    val note = lesson(AudioAnchor("voce", 110_000L), AudioAnchor("voce", 98_000L), until = 100_000L)
    assertEquals(40_000L, store.catalog().durations[note.info.id])
    val (window, text) = read(note).single()
    assertEquals(AudioAnchor("voce", 88_000L, 100_000L), window)
    assertEquals(words.subList(18, 20).joinToString(""), text)
    assertThrows(IllegalArgumentException::class.java) {
      AriaContext.transcript(note, store.transcriptCandidates(NoteRevision(note.info.id, note.revision)) { true }.first().window
        .copy(interval = AudioAnchor("voce", 90_000L, 100_001L)), 1_000) { true }
    }
    // Shorter than a window: it stops at the end which was kept.
    assertEquals(AudioAnchor("voce", 60_000L, 75_000L), read(lesson(until = 75_000L)).single().first)
  }

  /** Two devices work out the same number by themselves. If a new version counted otherwise, they would refuse each other. */
  @Test fun betweenDevicesTheWholeFileIsStillCounted() {
    var index = ""
    val sent = lesson().let { note -> note.copy(missingMedia = note.recordings.flatMap { it.parts }.mapTo(hashSetOf()) { it.asset.sha256 }) }
    NotebookArchive.Plan(listOf(sent), NotebookArchive.Profile.PRIVATE, replica = true)
      .writeReplica(null) { record, _ -> if (index.isEmpty()) index = record.decodeToString() }
    assertTrue(index, "\"durationMs\":120000" in index)
  }

  @Test fun aWindowOverTheCutIsRefused() {
    val note = lesson()
    val window = store.transcriptCandidates(NoteRevision(note.info.id, note.revision)) { true }.single().window
    for (interval in listOf(AudioAnchor("voce", 59_999L, 70_000L), AudioAnchor("voce", 0L, 30_000L))) {
      assertThrows(IllegalArgumentException::class.java) {
        AriaContext.transcript(note, window.copy(interval = interval), 1_000) { true }
      }
    }
  }

  /** A compressed voice is cut between two packets: the copy says how long the file is, not how long the cut was asked. */
  @Test fun theCopySaysHowLongItsFileIs() {
    val note = lesson(AudioAnchor("voce", 119_000L, 120_000L))
    val copy = File(temp.root, "copia.pn")
    fun exported(lasting: Long?): NotebookDocument {
      store.export(listOf(note.info.id), copy, audio = object : AudioProjection {
        override fun project(part: RecordingPart, source: File, target: File): String {
          target.writeBytes(source.readBytes().copyOf(32))
          return "audio/mp4"
        }
        override fun lasting(written: File): Long? {
          assertEquals(32L, written.length())
          return lasting
        }
      })
      return ZipFile(copy).use { NotebookArchive.read(it, NotebookArchive.Profile.CURRENT, verifyAssets = true).single() }
    }
    val short = exported(59_957L)
    assertEquals(59_957L, short.recordings.single().parts.single().durationMs)
    assertEquals("nothing points after the end", AudioAnchor("voce", 59_000L, 59_957L), short.pages.single().strokes.single().audio)
    assertEquals(12, short.recordings.single().versions.single().anchors.size)
    assertEquals(60_000L, exported(null).recordings.single().parts.single().durationMs)
  }
}
