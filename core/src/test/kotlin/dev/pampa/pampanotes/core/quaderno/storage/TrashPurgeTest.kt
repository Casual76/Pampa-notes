package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** D52 · Solo il cestino perde una nota per sempre, e lo spazio torna libero. */
class TrashPurgeTest {
  @get:Rule val folder = TemporaryFolder()
  private val directory by lazy { folder.newFolder() }
  private val store by lazy { NotebookStore(directory) }

  private fun heavy(title: String): NotebookDocument {
    val photo = folder.newFile().apply { writeBytes(java.util.Random(title.hashCode().toLong()).let { random -> ByteArray(256 * 1024).also(random::nextBytes) }) }
    val asset = Asset(NotebookArchive.sha256(photo), photo.length(), "image/png")
    val image = PageImage(asset = asset, left = 0f, top = 0f, width = 100f, height = 100f)
    val note = NotebookDocument(info = NoteInfo(title = title), pages = listOf(NotePage(images = listOf(image))))
    return store.save(note, mapOf(asset.sha256 to photo))
  }

  private fun bytes() = directory.walkTopDown().filter(File::isFile).sumOf(File::length)

  @Test fun aTrashedNoteLeavesForGoodAndFreesItsSpace() {
    val kept = heavy("Resta")
    val note = heavy("Va via")
    val trashed = store.save(note.copy(info = note.info.copy(trashedAt = 10L)))
    val before = bytes()
    store.purge(trashed.info.id, trashed.revision)
    assertEquals(listOf(kept.info.id), store.catalog().notes.map { it.id })
    assertTrue(bytes() < before - 200 * 1024)
    assertFalse(File(directory, "${note.info.id}.pn").exists())
    // Ripetere non fa danni: la nota non c'e' piu'.
    store.purge(trashed.info.id, trashed.revision)
  }

  /** L5 · Ogni eliminazione definitiva lascia una lapide durevole, e un rifiuto non ne lascia. */
  @Test fun aPurgeLeavesADurableTombstoneAndARefusalLeavesNone() {
    val kept = heavy("Resta")
    val note = heavy("Va via")
    assertThrows(IllegalArgumentException::class.java) { store.purge(kept.info.id, kept.revision, 5L) }
    val trashed = store.save(note.copy(info = note.info.copy(trashedAt = 10L)))
    store.purge(trashed.info.id, trashed.revision, purgedAt = 77L)
    assertEquals(listOf(PurgedNote(trashed.info.id, trashed.revision, 77L)), store.purged())
    File(directory, "purged.jsonl").appendText("{rotta\n")
    assertEquals(listOf(PurgedNote(trashed.info.id, trashed.revision, 77L)), NotebookStore(directory).purged())
    assertEquals(listOf(kept.info.id), store.catalog().notes.map { it.id })
  }

  @Test fun onlyTheTrashTheSameRevisionAndAnAllowedFolderArePurged() {
    val active = heavy("Attiva")
    assertThrows(IllegalArgumentException::class.java) { store.purge(active.info.id, active.revision) }
    val trashed = store.save(active.copy(info = active.info.copy(trashedAt = 10L)))
    assertThrows(StaleRevision::class.java) { store.purge(active.info.id, active.revision) }
    assertThrows(SecurityException::class.java) { store.purge(trashed.info.id, trashed.revision, 1L) { false } }
    assertEquals(1, store.catalog().notes.size)
  }

  @Test fun aNoteStillRecordingNeverReachesThePurge() {
    val note = heavy("In registrazione")
    val recording = store.save(note.copy(draft = CaptureDraft()))
    // Il modello non lascia andare nel cestino una nota che registra, e la purga non la tocca.
    assertThrows(IllegalArgumentException::class.java) {
      store.save(recording.copy(info = recording.info.copy(trashedAt = 10L)))
    }
    assertThrows(IllegalArgumentException::class.java) { store.purge(recording.info.id, recording.revision) }
    assertEquals(1, store.catalog().notes.size)
  }

  @Test fun recordingsWithoutWritingAreRecognisedWithoutReadingTheInk() {
    val wave = folder.newFile().apply { writeText("audio") }
    val asset = Asset(NotebookArchive.sha256(wave), wave.length(), "audio/wav")
    fun recording() = Recording(parts = listOf(RecordingPart(asset = asset, durationMs = 1_000)))
    fun save(page: NotePage, title: String, trashed: Boolean = false, folderId: String = NoteInfo.ROOT) =
      store.save(NotebookDocument(info = NoteInfo(title = title, folderId = folderId, trashedAt = if (trashed) 5L else null),
        pages = listOf(page), recordings = listOf(recording())), mapOf(asset.sha256 to wave))
    val voice = save(NotePage(), "Solo voce")
    val typed = save(NotePage(text = PageText("Appunti")), "Con testo")
    val inked = save(NotePage(strokes = listOf(PenStroke(points = InkPoints.Builder().apply { add(1f, 1f, 0) }.build()))), "Con tratti")
    val blank = save(NotePage(text = PageText("   \n")), "Spazi", folderId = "hidden")
    val gone = save(NotePage(), "Nel cestino", trashed = true)
    val silent = store.save(NotebookDocument(info = NoteInfo(title = "Vuota")))
    val ids = listOf(voice, typed, inked, blank, gone, silent).map { it.info.id }
    assertEquals(setOf(voice.info.id, blank.info.id), store.recordingsOnly(ids))
    assertEquals(setOf(voice.info.id), store.recordingsOnly(ids, allowed = { it.folderId != "hidden" }))
    assertEquals(emptySet<String>(), store.recordingsOnly(listOf("absent")))
  }

}
