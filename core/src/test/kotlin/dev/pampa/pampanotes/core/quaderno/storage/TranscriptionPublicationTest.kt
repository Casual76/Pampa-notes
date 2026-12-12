package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.transcription.*
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.core.quaderno.voice.attachCapture
import java.io.File
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TranscriptionPublicationTest {
  @get:Rule val folder = TemporaryFolder()
  private val directory by lazy { folder.newFolder() }
  private val jobs by lazy { folder.newFolder() }
  private val owner = TranscriptionOwner("school", "tablet")
  private val ledger get() = TranscriptionLedger(jobs, owner)
  private val audio by lazy { folder.newFile().also { it.writeText("audio placeholder") } }
  private val asset by lazy { Asset(NotebookArchive.sha256(audio), audio.length(), "audio/wav") }
  private var paired = true
  private var allowed = true
  private var local = LocalMode.OFF

  private class Stopped : Error()

  private fun open(beforeConfirm: () -> Unit = {}): NotebookStore {
    val policy = NotebookTranscriptions(ledger, { TranscriptionPreferences(paired = paired, local = local) },
      { allowed }, beforeConfirm)
    return NotebookStore(directory, policy)
  }

  private fun ready() = NotebookDocument(recordings = listOf(Recording(parts =
    listOf(RecordingPart(asset = asset, durationMs = 1000)))))

  private fun completed(started: NotebookDocument): NotebookDocument =
    started.attachCapture(RecordingPart(started.draft!!.partId, asset, 1000))

  private fun marker(id: String) = ZipFile(File(directory, "profile-${ledger.scope}/$id.pn")).use { archive ->
    NotebookArchive.publicationMarker(archive)
  }

  @Test fun onlyClosingAnActiveNotesRecordingStartsTheDefaultPcOrder() {
    val store = open()
    val unlinked = store.save(ready(), mapOf(asset.sha256 to audio))
    assertTrue(ledger.read().jobs.isEmpty())
    val reserved = store.save(unlinked.copy(draft = CaptureDraft()))
    assertTrue(ledger.read().jobs.isEmpty())
    val done = store.save(completed(reserved))
    val request = ledger.read().jobs.values.single()
    assertEquals(Origin.NOTES_RECORDING, request.pending.order.origin)
    assertEquals(done.recordings.last().id, request.pending.recordingId)
    assertEquals(Phase.QUEUED, request.pc)
    assertEquals(Phase.SKIPPED, request.local)
    val proof = requireNotNull(marker(done.info.id))
    val copy = store.duplicate(done.info.id, "Copy")
    assertNull(marker(copy.info.id))
    val file = folder.newFile()
    store.export(listOf(done.info.id), file, audio = { _, input, out ->
      input.copyTo(out, overwrite = true)
      "audio/wav"
    })
    ZipFile(file).use { zip ->
      val line = zip.getInputStream(zip.getEntry("records/00000000.jsonl")).use { it.readBytes().decodeToString() }
      assertFalse(line.contains(proof))
      assertFalse(line.contains("publication"))
    }
    store.save(done.copy(info = done.info.copy(title = "Edited")))
    assertNull(marker(done.info.id))
    assertEquals(1, ledger.read().jobs.size)
  }

  @Test fun deathBetweenPublishingAndEnqueueIsRecoveredOnceEvenBeforeANewEdit() {
    val store = open { throw Stopped() }
    val start = store.save(NotebookDocument(draft = CaptureDraft()))
    assertThrows(Stopped::class.java) { store.save(completed(start), mapOf(asset.sha256 to audio)) }
    assertTrue(ledger.read().jobs.isEmpty())
    val fresh = open()
    val saved = fresh.load(start.info.id)
    fresh.save(saved.copy(info = saved.info.copy(title = "Next")))
    assertEquals(1, ledger.read().jobs.size)
    assertNull(marker(start.info.id))
    open().catalog()
    assertEquals(1, ledger.read().jobs.size)
  }

  @Test fun aFailedSaveAndAnUnrelatedPublicationWithTheSameNumberDoNotLaunchAnything() {
    val store = open()
    val start = store.save(NotebookDocument(draft = CaptureDraft()))
    val end = completed(start)
    val wrong = folder.newFile().apply { writeText("corrupted") }
    assertThrows(Exception::class.java) { store.save(end, mapOf(asset.sha256 to wrong)) }
    paired = false
    open().save(end, mapOf(asset.sha256 to audio))
    paired = true
    open().catalog()
    assertTrue(ledger.read().jobs.isEmpty())
  }

  @Test fun importIsOptInAndConsentedMultiNoteBatchSurvivesProcessDeath() {
    val single = open().importCopies(listOf(ready()), "root") { audio.inputStream() }.single()
    assertNull(marker(single.info.id))
    assertTrue(ledger.read().jobs.isEmpty())
    local = LocalMode.CHARGING
    val batch = listOf(ready(), ready(), NotebookDocument())
    val interrupted = open { throw Stopped() }
    assertThrows(Stopped::class.java) {
      interrupted.importCopies(batch, "root", transcribe = true) { audio.inputStream() }
    }
    assertTrue(ledger.read().jobs.isEmpty())
    val notes = open().catalog().notes
    assertEquals(4, notes.size)
    val pending = ledger.read().jobs.values
    assertEquals(2, pending.size)
    assertEquals(1, pending.map { it.pending.order.operationId }.distinct().size)
    assertTrue(pending.all { it.pending.order.importConsent && it.pending.order.origin == Origin.IMPORT })
    assertTrue(pending.all { it.localMode == LocalMode.CHARGING && it.pc == Phase.QUEUED })
    assertTrue(pending.none { it.pending.noteId == single.info.id })
    open().catalog()
    assertEquals(2, ledger.read().jobs.size)
  }

  @Test fun disconnectOrRevocationCannotTurnExistingAudioIntoImplicitWork() {
    paired = false
    val store = open()
    val start = store.save(NotebookDocument(draft = CaptureDraft()))
    val saved = store.save(completed(start), mapOf(asset.sha256 to audio))
    assertTrue(ledger.read().jobs.isEmpty())
    paired = true
    store.save(saved.copy(info = saved.info.copy(title = "changed")))
    assertTrue(ledger.read().jobs.isEmpty())
    allowed = false
    val declined = store.requestTranscription(listOf(saved.info.id))
    assertEquals(0, declined.added)
    allowed = true
    assertEquals(1, store.requestTranscription(listOf(saved.info.id)).added)
    assertEquals(1, store.requestTranscription(listOf(saved.info.id)).inProgress)
    assertEquals(1, ledger.read().jobs.size)
  }

  @Test fun revokingAccessBetweenPublicationAndRecoveryLeavesNoRunnableJob() {
    val store = open { throw Stopped() }
    val start = store.save(NotebookDocument(draft = CaptureDraft()))
    assertThrows(Stopped::class.java) { store.save(completed(start), mapOf(asset.sha256 to audio)) }
    allowed = false
    open().catalog()
    allowed = true
    open().catalog()
    assertTrue(ledger.read().jobs.isEmpty())
  }

  @Test fun anExternalDraftCannotMasqueradeAsANativeCapture() {
    val store = open()
    assertThrows(IllegalArgumentException::class.java) {
      store.importCopies(listOf(NotebookDocument(draft = CaptureDraft())), "root") { audio.inputStream() }
    }
    assertTrue(ledger.read().jobs.isEmpty())
    assertTrue(store.catalog().notes.isEmpty())
  }

  @Test fun aSecondOwnerOrAnonymousModeCannotEraseAnUnconfirmedOrder() {
    val store = open { throw Stopped() }
    val start = store.save(NotebookDocument(draft = CaptureDraft()))
    assertThrows(Stopped::class.java) { store.save(completed(start), mapOf(asset.sha256 to audio)) }
    val another = TranscriptionLedger(jobs, TranscriptionOwner("other", "tablet"))
    val second = NotebookStore(directory, NotebookTranscriptions(another, { TranscriptionPreferences(true) }, { true }))
    for (outsider in listOf(second, NotebookStore(directory))) {
      assertTrue(outsider.catalog().notes.isEmpty())
      assertThrows(Exception::class.java) { outsider.load(start.info.id) }
    }
    assertTrue(another.read().jobs.isEmpty())
    assertEquals(1, open().catalog().notes.size)
    assertEquals(1, ledger.read().jobs.size)
  }

  @Test fun aDamagedQueueLeavesUnrelatedNotesUsableAndProtectsUnconfirmedProof() {
    val first = open { throw Stopped() }
    val other = first.save(NotebookDocument())
    val start = first.save(NotebookDocument(draft = CaptureDraft()))
    assertThrows(Stopped::class.java) { first.save(completed(start), mapOf(asset.sha256 to audio)) }
    val file = jobs.listFiles()!!.single { it.extension == "ledger" }
    val good = file.readBytes()
    file.writeBytes(byteArrayOf(123))
    val reopened = open()
    val catalog = reopened.catalog()
    assertTrue(catalog.transcriptionUnavailable)
    assertEquals(2, catalog.notes.size)
    val updated = reopened.save(other.copy(info = other.info.copy(title = "still writable")))
    assertEquals(updated, reopened.load(other.info.id))
    val pending = reopened.load(start.info.id)
    assertThrows(Exception::class.java) { reopened.save(pending.copy(info = pending.info.copy(title = "blocked"))) }
    assertNotNull(marker(pending.info.id))
    file.writeBytes(good)
    assertFalse(reopened.catalog().transcriptionUnavailable)
    assertEquals(1, ledger.read().jobs.size)
  }

  @Test fun importingTheSameRecordingTwiceCreatesTwoIndependentDestinations() {
    val store = open()
    val original = ready()
    val copies = store.importCopies(listOf(original, original), "root") { audio.inputStream() }
    assertEquals(2, copies.map { it.recordings.single().id }.toSet().size)
    val result = store.requestTranscription(copies.map { it.info.id })
    assertEquals(2, result.added)
    assertEquals(1, store.requestTranscription(listOf(copies.last().info.id)).inProgress)
    assertEquals(copies.map { it.info.id }.toSet(), ledger.read().jobs.values.map { it.pending.noteId }.toSet())
  }

  @Test fun changingTheRouteAfterReviewNeverUsesTheOldConsent() {
    val source = ready()
    val store = open()
    val previous = TranscriptionPreferences(paired = true)
    store.beginBatch().use { review ->
      val staged = review.store.save(source, mapOf(asset.sha256 to audio))
      val expected = mapOf(staged.info.id to staged.revision)
      local = LocalMode.ALWAYS
      assertThrows(IllegalStateException::class.java) {
        review.commit(expected, transcribe = true, consentPath = previous)
      }
      assertTrue(store.list().isEmpty())
      assertTrue(ledger.read().jobs.isEmpty())
      review.commit(expected, transcribe = false)
      assertEquals(1, store.list().size)
      assertTrue(ledger.read().jobs.isEmpty())
    }
  }

  @Test fun failedPublicationFollowedByOptOutCannotReuseThePreviousMarker() {
    val store = open()
    store.beginBatch().use { review ->
      val copy = review.store.save(ready(), mapOf(asset.sha256 to audio))
      val expected = mapOf(copy.info.id to copy.revision)
      val path = File(review.location, copy.info.id + ".pn")
      assertThrows(java.io.IOException::class.java) {
        review.commit(expected, transcribe = true) {
          if (ZipFile(path).use { NotebookArchive.publicationMarker(it) } != null) {
            throw java.io.IOException("stop before directory move")
          }
        }
      }
      val file = jobs.listFiles()!!.single { it.extension == "ledger" }
      val bytes = file.readBytes()
      file.writeBytes(byteArrayOf(42))
      review.commit(expected, transcribe = false)
      assertNull(marker(copy.info.id))
      file.writeBytes(bytes)
    }
    assertEquals(1, open().catalog().notes.size)
    assertTrue(ledger.read().jobs.isEmpty())
  }

  @Test fun anInterruptedQueueConfirmationDoesNotRequirePublishingTheSameImportAgain() {
    val store = open { throw java.io.IOException("queue interrupted") }
    val item = store.importCopies(listOf(ready()), "root", transcribe = true) { audio.inputStream() }.single()
    assertEquals(item, store.load(item.info.id))
    store.beginBatch().use { review ->
      val staged = review.store.save(ready(), mapOf(asset.sha256 to audio))
      review.commit(mapOf(staged.info.id to staged.revision), transcribe = true)
    }
    assertEquals(2, open().list().size)
    assertEquals(2, ledger.read().jobs.size)
  }

  @Test fun onePortablePnWithAudioAlsoWaitsForExplicitConsent() {
    val start = NotebookStore(folder.newFolder())
    val note = start.save(ready(), mapOf(asset.sha256 to audio))
    val output = folder.newFile()
    start.export(listOf(note.info.id), output, audio = { _, file, target ->
      file.copyTo(target, overwrite = true)
      "audio/wav"
    })
    val target = open()
    val preview = PreparedCurrent.read(output)
    assertTrue(target.list().isEmpty())
    assertEquals(1, preview.documents.single().recordings.size)
    val declined = preview.commit(target, "root").single()
    assertTrue(ledger.read().jobs.isEmpty())
    assertNull(marker(declined.info.id))
    assertThrows(IllegalArgumentException::class.java) {
      preview.commit(target, "root", true, TranscriptionPreferences(paired = true))
    }
    val approved = PreparedCurrent.read(output).reviewAudio(folder.newFolder()) { _, _ -> 1000L..1000L }
      .commit(target, "root", true, TranscriptionPreferences(paired = true)).single()
    assertNotNull(marker(approved.info.id))
    val task = ledger.read().jobs.values.single()
    assertEquals(Origin.IMPORT, task.pending.order.origin)
    assertEquals(approved.recordings.single().id, task.pending.recordingId)
  }

  @Test fun revokingAccessAfterTheMoveCannotOfferAnAlreadyPublishedImportAgain() {
    var revoked = false
    val policy = NotebookTranscriptions(ledger, { TranscriptionPreferences(paired = true) },
      { if (revoked) throw SecurityException("revoked") else true }, { revoked = true })
    val target = NotebookStore(directory, policy)
    assertThrows(ImportAwaitingConfirmation::class.java) {
      target.importCopies(listOf(ready()), "root", transcribe = true) { audio.inputStream() }
    }
    val failed = target.catalog()
    assertEquals(1, failed.notes.size)
    assertTrue(failed.transcriptionUnavailable)
    revoked = false
    val reopened = open()
    assertEquals(failed.notes, reopened.list())
    assertEquals(1, ledger.read().jobs.size)
    assertEquals(failed.notes.single().id, ledger.read().jobs.values.single().pending.noteId)
    assertEquals(failed.notes, reopened.list())
    assertEquals(1, ledger.read().jobs.size)
  }

  @Test fun reviewingAudioFromAPortableCollectionExcludesOnlyTheUnusableRecording() {
    val start = NotebookStore(folder.newFolder())
    val healthy = ready().recordings.single()
    val unconfirmed = ready().recordings.single().copy(parts = listOf(RecordingPart(asset = asset, durationMs = 60_000)))
    val note = start.save(NotebookDocument(recordings = listOf(healthy, unconfirmed)), mapOf(asset.sha256 to audio))
    val output = folder.newFile()
    start.export(listOf(note.info.id), output, audio = { _, file, target ->
      file.copyTo(target, overwrite = true)
      "audio/wav"
    })
    val scratch = folder.newFolder()
    val preview = PreparedCurrent.read(output).reviewAudio(scratch) { _, file ->
      assertEquals(audio.readText(), file.readText())
      999L..1001L
    }
    assertTrue(scratch.list()!!.isEmpty())
    val target = open()
    val approved = preview.commit(target, "root", true, TranscriptionPreferences(paired = true)).single()
    val imported = target.load(approved.info.id)
    assertEquals(listOf(false, true), imported.recordings.map { it.parts.single().needsReview })
    assertEquals(imported.recordings.first().id, ledger.read().jobs.values.single().pending.recordingId)
    target.requestTranscription(listOf(imported.info.id))
    assertEquals(1, ledger.read().jobs.size)
    target.verifyAsset(imported.info.id, asset)
    assertThrows(IllegalArgumentException::class.java) {
      target.export(listOf(imported.info.id), folder.newFile(), audio = { _, _, _ -> error("Unverified audio") })
    }
  }
}
