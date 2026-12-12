package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.transcription.*
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NotebookBatchTest {
  @get:Rule val folder = TemporaryFolder()
  private val directory by lazy { folder.newFolder() }
  private val library by lazy { NotebookStore(directory) }

  @Test fun preparedFilesStayPrivateUntilTheWholeSelectionHasBeenApproved() {
    val existing = library.save(NotebookDocument())
    val batch = library.beginBatch()
    val staged = List(3) { batch.store.save(NotebookDocument(info = NoteInfo(title = "N$it"))) }
    assertEquals(listOf(existing.info), library.list())
    assertEquals(listOf(existing.info), NotebookStore(directory).list())
    val expected = staged.associate { it.info.id to it.revision }
    batch.commit(expected)
    batch.close()
    val live = NotebookStore(directory)
    assertEquals(4, live.list().size)
    staged.forEach { assertEquals(it, live.load(it.info.id)) }
    assertThrows(IllegalStateException::class.java) { batch.commit(expected) }
    assertTrue(directory.listFiles()!!.all { it.extension == "pn" })
  }

  @Test fun anUnexpectedOrChangedDocumentInvalidatesTheEntireReview() {
    library.beginBatch().use { batch ->
      val one = batch.store.save(NotebookDocument())
      val two = batch.store.save(NotebookDocument())
      assertThrows(Exception::class.java) { batch.commit(mapOf(one.info.id to one.revision)) }
      val both = mapOf(one.info.id to one.revision, two.info.id to two.revision)
      batch.store.save(two.copy(info = two.info.copy(title = "changed")))
      assertThrows(StaleRevision::class.java) { batch.commit(both) }
      assertTrue(library.list().isEmpty())
    }
    assertTrue(directory.listFiles()!!.isEmpty())
  }

  @Test fun damagedMediaOrAnExternalDraftCannotBePublishedFromAnImportBatch() {
    val raw = folder.newFile().also { it.writeText("audio placeholder") }
    val wave = Asset(NotebookArchive.sha256(raw), raw.length(), "audio/wav")
    val doc = NotebookDocument(recordings = listOf(Recording(parts =
      listOf(RecordingPart(asset = wave, durationMs = 1000)))))
    for (withDraft in listOf(false, true)) {
      library.beginBatch().use { batch ->
        val note = batch.store.save(doc.copy(draft = if (withDraft) CaptureDraft() else null), mapOf(wave.sha256 to raw))
        if (!withDraft) {
          val file = File(batch.location, note.info.id + ".pn")
          val rawZip = file.readBytes()
          val offset = rawZip.toString(Charsets.ISO_8859_1).indexOf(wave.sha256) + wave.sha256.length + 3
          rawZip[offset] = (rawZip[offset].toInt() xor 2).toByte()
          file.writeBytes(rawZip)
        }
        assertThrows(Exception::class.java) { batch.commit(mapOf(note.info.id to note.revision)) }
        assertTrue(library.list().isEmpty())
      }
    }
  }

  @Test fun oneApprovedGroupCreatesOneOrderForItsThreeRecordings() {
    val owner = TranscriptionOwner("private", "phone")
    val jobs = TranscriptionLedger(folder.newFolder(), owner)
    fun library() = NotebookStore(directory, NotebookTranscriptions(jobs, { TranscriptionPreferences(true) }, { true }))
    val raw = folder.newFile().also { it.writeText("test only") }
    val asset = Asset(NotebookArchive.sha256(raw), raw.length(), "audio/wav")
    library().beginBatch().use { group ->
      val notes = List(3) {
        val audio = Recording(parts = listOf(RecordingPart(asset = asset, durationMs = 1000L)))
        group.store.save(NotebookDocument(recordings = listOf(audio)), mapOf(asset.sha256 to raw))
      }
      assertTrue(jobs.read().jobs.isEmpty())
      group.commit(notes.associate { it.info.id to it.revision }, transcribe = true)
      val published = library().list()
      assertEquals(3, published.size)
      val active = jobs.read().jobs.values
      assertEquals(3, active.size)
      assertEquals(1, active.map { it.pending.order.operationId }.toSet().size)
      assertTrue(active.all { it.pending.order.importConsent && it.pending.order.origin == Origin.IMPORT })
    }
  }

  @Test fun anApprovedCollectionDoesNotHoldEveryTranscriptForQueueConfirmation() {
    val stress = System.getenv("PAMPA_QUADERNO_STRESS") == "1"
    val count = if (stress) 300 else 4
    val length = if (stress) 1 shl 20 else 8192
    val owner = TranscriptionOwner("private", "tablet")
    val jobs = TranscriptionLedger(folder.newFolder(), owner)
    val library = NotebookStore(directory, NotebookTranscriptions(jobs, { TranscriptionPreferences(true) }, { true }))
    val file = folder.newFile().also { it.writeText("audio placeholder") }
    val wave = Asset(NotebookArchive.sha256(file), file.length(), "audio/wav")
    val expected = linkedMapOf<String, Long>()
    library.beginBatch().use { review ->
      repeat(count) {
        val version = RecordingVersion(text = "a".repeat(length), model = "previous")
        val audio = Recording(parts = listOf(RecordingPart(asset = wave, durationMs = 1000)),
          versions = listOf(version), currentVersion = version.id)
        val note = review.store.save(NotebookDocument(recordings = listOf(audio)), mapOf(wave.sha256 to file))
        expected[note.info.id] = note.revision
      }
      review.commit(expected, transcribe = true)
    }
    assertEquals(count, jobs.read().jobs.size)
    assertEquals(count, library.list().size)
    assertEquals(length, library.load(expected.keys.last()).recordings.single().versions.single().text.length)
    if (stress) println("COUNT=$count CHARS=${count * length} HEAP=${Runtime.getRuntime().maxMemory()}")
  }
}
