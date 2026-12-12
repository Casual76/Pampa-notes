package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.transcription.*
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OriginalImportTest {
  @get:Rule val folder = TemporaryFolder()
  private val library by lazy { folder.newFolder() }
  private val store by lazy { NotebookStore(library) }
  private val first by lazy { folder.newFile().also { it.writeText("one") } }
  private val second by lazy { folder.newFile().also { it.writeText("two") } }
  private fun source(file: File) = Asset(NotebookArchive.sha256(file), file.length(), "application/sdocx")
  private fun note(file: File) = NotebookDocument(
    info = NoteInfo(title = "Esercizi", conversion = ConversionNotice()),
    originals = listOf(source(file)),
  )

  @Test fun identicalSamsungImportIsNotAnInstructionToOverwriteOrDuplicate() {
    val result = store.importSamsung(note(first), "root") { first.inputStream() }
    val edited = store.save(result.copy(info = result.info.copy(title = "Modificato", folderId = "folder"),
      pages = listOf(NotePage(text = PageText("Aggiunto a mano")))))
    val reopened = NotebookStore(library)
    val digest = source(first).sha256
    assertEquals(setOf(digest), reopened.samsungSources())
    assertThrows(SamsungAlreadyImported::class.java) {
      reopened.importSamsung(note(first), "different") { error("Must not re-copy the source") }
    }
    assertEquals(edited, reopened.load(edited.info.id))
    assertEquals(1, reopened.list().size)
    val changed = reopened.importSamsung(note(second), "root") { second.inputStream() }
    assertNotEquals(edited.info.id, changed.info.id)
    assertEquals(2, reopened.list().size)
    reopened.duplicate(edited.info.id, "Explicit copy")
    assertEquals(3, reopened.list().size)
  }

  @Test fun anExistingSourceInTheTrashDoesNotSilentlyComeBackAsANewNote() {
    val initial = store.importSamsung(note(first), "root") { first.inputStream() }
    val trashed = store.save(initial.copy(info = initial.info.copy(trashedAt = 123)))
    assertThrows(SamsungAlreadyImported::class.java) {
      store.importSamsung(note(first), "root") { first.inputStream() }
    }
    assertEquals(trashed, store.load(trashed.info.id))
    assertEquals(1, store.list().size)
  }

  @Test fun aCleanPortableCopyWithoutTheSourceDoesNotBlockTheFirstRealConversion() {
    val original = store.save(note(first), mapOf(source(first).sha256 to first))
    val output = folder.newFile()
    store.export(listOf(original.info.id), output)
    val destination = NotebookStore(folder.newFolder())
    destination.importCurrent(output)
    assertTrue(destination.samsungSources().isEmpty())
    destination.importSamsung(note(first), "root") { first.inputStream() }
    assertEquals(2, destination.list().size)
  }

  @Test fun aLateImportOfTheSameSourceStopsTheBatchBeforeAnyNoteOrOrderIsPublished() {
    val ledger = TranscriptionLedger(folder.newFolder(), TranscriptionOwner("demo", "android"))
    val policy = NotebookTranscriptions(ledger, { TranscriptionPreferences(true) }, { true })
    val target = NotebookStore(library, policy)
    target.beginBatch().use { batch ->
      val item = batch.store.save(note(first), mapOf(source(first).sha256 to first))
      val audio = Asset(NotebookArchive.sha256(second), second.length(), "audio/wav")
      val voice = Recording(parts = listOf(RecordingPart(asset = audio, durationMs = 20)))
      val other = batch.store.save(NotebookDocument(recordings = listOf(voice)), mapOf(audio.sha256 to second))
      val existing = target.importSamsung(note(first), "root") { first.inputStream() }
      assertThrows(SamsungAlreadyImported::class.java) {
        batch.commit(mapOf(item.info.id to item.revision, other.info.id to other.revision), true)
      }
      assertEquals(listOf(existing.info), target.list())
      assertTrue(ledger.read().jobs.isEmpty())
    }
  }

  @Test fun aCollectionRejectsTwoCopiesOfTheSameSamsungSourceBeforePublication() {
    store.beginBatch().use { batch ->
      val docs = List(2) { batch.store.save(note(first), mapOf(source(first).sha256 to first)) }
      assertThrows(SamsungAlreadyImported::class.java) {
        batch.commit(docs.associate { it.info.id to it.revision })
      }
      assertTrue(store.list().isEmpty())
    }
  }

  @Test fun anUnreadableLibraryDoesNotSilentlyTurnAnUncertainMatchIntoANewNote() {
    val broken = File(library, "unknown.pn").also { it.writeText("interrupted") }
    assertThrows(SamsungCheckUnavailable::class.java) {
      store.importSamsung(note(first), "root") { first.inputStream() }
    }
    assertTrue(store.list().isEmpty())
    val accepted = store.importSamsung(note(first), "root", allowUnverifiedCopy = true) { first.inputStream() }
    assertEquals("interrupted", broken.readText())
    assertEquals(listOf(accepted.info), store.list())
    assertThrows(SamsungAlreadyImported::class.java) {
      store.importSamsung(note(first), "root", allowUnverifiedCopy = true) { first.inputStream() }
    }
  }

  @Test fun anUnavailableAssetMustNotBeMistakenForANewConversion() {
    val saved = store.importSamsung(note(first), "root") { first.inputStream() }
    val archive = File(library, saved.info.id + ".pn")
    val bad = folder.newFile()
    java.util.zip.ZipFile(archive).use { zip ->
      java.util.zip.ZipOutputStream(bad.outputStream()).use { out ->
        for (entry in zip.entries()) {
          out.putNextEntry(java.util.zip.ZipEntry(entry.name))
          if (entry.name == NotebookArchive.blob(source(first).sha256)) out.write("bad".toByteArray())
          else zip.getInputStream(entry).use { it.copyTo(out) }
          out.closeEntry()
        }
      }
    }
    bad.copyTo(archive, overwrite = true)
    assertThrows(SamsungCheckUnavailable::class.java) {
      store.importSamsung(note(first), "root") { first.inputStream() }
    }
    assertEquals(1, store.list().size)
    val result = store.importSamsung(note(first), "root", allowUnverifiedCopy = true) { first.inputStream() }
    store.verifyAsset(result.info.id, source(first))
    assertEquals(2, store.list().size)
  }
}
