package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.transcription.*
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

class TranscriptionReviewTest {
  @get:Rule val folder = TemporaryFolder()
  private val owner = TranscriptionOwner("school", "phone")
  private val ledger by lazy { TranscriptionLedger(folder.newFolder(), owner) }
  private val root by lazy { folder.newFolder() }
  private var route = TranscriptionPreferences(paired = true)
  private var permit = true
  private val policy by lazy { NotebookTranscriptions(ledger, { route }, { permit }) }
  private val store by lazy { NotebookStore(root, policy) }
  private val file by lazy { folder.newFile().apply { writeText("synthetic sound") } }
  private val audio by lazy { Asset(NotebookArchive.sha256(file), file.length(), "audio/wav") }
  private fun voice(review: Boolean = false) =
    Recording(parts = listOf(RecordingPart(asset = audio, durationMs = 0, needsReview = review)))
  private fun reviewed(text: String = "Presente"): Recording {
    val version = RecordingVersion(text = text, model = "Device")
    return voice().copy(versions = listOf(version), currentVersion = version.id)
  }
  private fun save(vararg voices: Recording, missing: Boolean = false) =
    store.save(NotebookDocument(recordings = voices.toList(), missingMedia = if (missing)
      setOf(audio.sha256) else emptySet()), mapOf(audio.sha256 to file))

  @Test fun anExplicitBatchOmitsReviewedAndAlreadyWrittenPartsAndCountsMissingAudioExactlyOnce() {
    val first = save(voice(), voice(review = true), reviewed())
    val other = save(voice(), missing = true)
    val noAudio = save()
    val ids = listOf(first.info.id, other.info.id, noAudio.info.id)
    val before = store.reviewTranscription(ids) { true }
    assertEquals(3, before.notes)
    assertEquals(3, before.recordings)
    assertEquals(1, before.available)
    assertEquals(1, before.excluded)
    assertEquals(1, before.waitingMedia)
    assertEquals(2, before.toAdd)
    assertEquals(0, before.pending)
    assertTrue(ledger.read().jobs.isEmpty())
    val after = store.applyTranscription(before, BatchAction.START) { true }
    assertEquals(0, after.toAdd)
    assertEquals(2, after.pending)
    assertEquals(1, after.waitingMedia)
    val jobs = ledger.read().jobs.values
    assertEquals(2, jobs.size)
    assertEquals(setOf(first.info.id, other.info.id), jobs.map { it.pending.noteId }.toSet())
    assertTrue(jobs.all { it.pc == Phase.QUEUED && it.local == Phase.SKIPPED })
    assertThrows(ChangedTranscriptionReview::class.java) {
      store.applyTranscription(before, BatchAction.START) { true }
    }
    assertEquals(2, ledger.read().jobs.size)
    val repeated = store.reviewTranscription(ids) { true }
    assertEquals(0, repeated.toAdd)
    assertEquals(2, repeated.pending)
    assertEquals(first, store.load(first.info.id))
  }

  @Test fun accessRevocationRouteChangeAndNewAudioAreCheckedBeforeAnyOrder() {
    val a = save(voice())
    val b = save(voice())
    val ids = listOf(a.info.id, b.info.id)
    val before = store.reviewTranscription(ids) { true }
    fun refused() = store.applyTranscription(before, BatchAction.START) { true }
    assertThrows(SecurityException::class.java) {
      store.applyTranscription(before, BatchAction.START) { it.id != b.info.id }
    }
    permit = false
    assertThrows(SecurityException::class.java) { refused() }
    permit = true
    route = TranscriptionPreferences(paired = false, local = LocalMode.CHARGING)
    assertThrows(ChangedTranscriptionRoute::class.java) { refused() }
    route = before.route
    store.save(a.copy(recordings = a.recordings + voice()))
    assertThrows(ChangedTranscriptionReview::class.java) { refused() }
    assertTrue(ledger.read().jobs.isEmpty())
    assertEquals(3, store.reviewTranscription(ids) { true }.toAdd)
  }

  @Test fun cancellationAndRetryAreConfinedToTheDisplayedRecordingSet() {
    val a = save(voice())
    val b = save(voice())
    val outside = save(voice())
    val selection = listOf(a.info.id, b.info.id)
    val initial = store.reviewTranscription(selection) { true }
    val active = store.applyTranscription(initial, BatchAction.START) { true }
    store.requestTranscription(listOf(outside.info.id))
    val entries = ledger.read().jobs.entries.associate { it.value.pending.noteId to it.key }
    val failed = entries.getValue(a.info.id)
    val keep = entries.getValue(outside.info.id)
    val source = TranscriptionSource(a, a.recordings.single().id, true)
    ledger.update {
      val start = it.next(failed, source, Conditions(owner, PcAvailability.ONLINE))
      start.queue.report(requireNotNull(start.ticket), Outcome.FAILED)
    }
    assertThrows(ChangedTranscriptionReview::class.java) {
      store.applyTranscription(active, BatchAction.CANCEL) { true }
    }
    val snapshot = store.reviewTranscription(selection) { true }
    assertEquals(1, snapshot.failed)
    val restarted = store.applyTranscription(snapshot, BatchAction.RETRY) { true }
    assertEquals(0, restarted.failed)
    assertEquals(2, restarted.pending)
    assertEquals(Phase.QUEUED, ledger.read().jobs.getValue(failed).pc)
    val stopped = store.applyTranscription(restarted, BatchAction.CANCEL) { true }
    assertEquals(2, stopped.cancelled)
    assertEquals(0, stopped.pending)
    assertEquals(0, stopped.toAdd)
    assertEquals(Phase.QUEUED, ledger.read().jobs.getValue(keep).pc)
  }

  @Test fun openingASummaryRequiresNoInkMediaOrRetainedTranscriptText() {
    val stroke = PenStroke(points = InkPoints.Builder().apply { repeat(16_000) { add(100f, 20f, it) } }.build())
    val doc = store.save(NotebookDocument(pages = listOf(NotePage(strokes = listOf(stroke))),
      recordings = listOf(reviewed("x".repeat(1_000_000)), voice())), mapOf(audio.sha256 to file))
    val stored = File(policy.library(root), doc.info.id + ".pn")
    var entries = 0
    val reduced = object : ZipFile(stored) {
      override fun getInputStream(entry: ZipEntry): java.io.InputStream {
        assertNotEquals(NotebookArchive.blob(audio.sha256), entry.name)
        entries++
        return super.getInputStream(entry)
      }
    }.use { NotebookArchive.orderSummary(it, doc.info.id) { true } }
    assertEquals(4, entries)
    assertTrue(reduced.pages.single().strokes.isEmpty())
    assertEquals("", reduced.recordings.first().versions.single().text)
    assertEquals(doc.recordings.first().currentVersion, reduced.recordings.first().currentVersion)
    assertEquals(doc.recordings.last().parts, reduced.recordings.last().parts)
  }

  @Test fun staleFolderDraftOrCancellationCannotQueueTheRestOfTheBatch() {
    val a = save(voice())
    val b = save(voice())
    val ids = listOf(a.info.id, b.info.id)
    val before = store.reviewTranscription(ids) { true }
    assertThrows(CancellationException::class.java) {
      store.reviewTranscription(ids, { throw CancellationException() }) { true }
    }
    assertThrows(IllegalArgumentException::class.java) { store.reviewTranscription(ids + ids.first()) { true } }
    val draft = store.save(b.copy(draft = CaptureDraft()))
    assertThrows(ChangedTranscriptionReview::class.java) {
      store.applyTranscription(before, BatchAction.START) { true }
    }
    store.save(draft.copy(draft = null, info = b.info.copy(trashedAt = 123)))
    assertThrows(SecurityException::class.java) { store.reviewTranscription(ids) { true } }
    assertTrue(ledger.read().jobs.isEmpty())
  }

  @Test fun addingAComputerNeverExpandsOrBypassesTheReviewedChargingConstraint() {
    val note = save(voice())
    val ids = listOf(note.info.id)
    route = TranscriptionPreferences(false, local = LocalMode.ALWAYS)
    store.requestTranscription(ids)
    route = TranscriptionPreferences(true, local = LocalMode.CHARGING)
    val review = store.reviewTranscription(ids) { true }
    store.applyTranscription(review, BatchAction.START) { true }
    val source = TranscriptionSource(note, note.recordings.single().id, true)
    val queue = ledger.read()
    val key = queue.jobs.keys.single()
    val offline = Conditions(owner, PcAvailability.OFFLINE, localAvailable = true)
    assertEquals(Action.WAIT_DEVICE, queue.next(key, source, offline).action)
    assertEquals(Pass.LOCAL, queue.next(key, source, offline.copy(charging = true)).ticket?.pass)
    assertEquals(Pass.PC, queue.next(key, source, offline.copy(pc = PcAvailability.ONLINE)).ticket?.pass)
  }

  @Test fun failedLocalAttemptCannotHideAnActivePcPass() {
    val note = save(voice())
    val ids = listOf(note.info.id)
    route = TranscriptionPreferences(true, local = LocalMode.ALWAYS)
    store.requestTranscription(ids)
    val source = TranscriptionSource(note, note.recordings.single().id, true)
    val key = ledger.read().jobs.keys.single()
    ledger.update {
      val start = it.next(key, source, Conditions(owner, PcAvailability.OFFLINE, localAvailable = true))
      start.queue.report(start.ticket!!, Outcome.FAILED)
        .next(key, source, Conditions(owner, PcAvailability.ONLINE)).queue
    }
    assertEquals(Phase.RUNNING, ledger.read().jobs.getValue(key).pc)
    val review = store.reviewTranscription(ids) { true }
    assertEquals(1, review.pending)
    store.applyTranscription(review, BatchAction.CANCEL) { true }
    assertTrue(ledger.read().jobs.getValue(key).cancelled)
  }

  @Test fun aFailureWithDifferentSettingsCannotBlockACompatibleRetry() {
    fun failOne(): String {
      val note = save(voice())
      val id = note.info.id
      val source = TranscriptionSource(note, note.recordings.single().id, true)
      val key = store.requestTranscription(listOf(id)).requests.keys.single()
      ledger.update { queue ->
        val start = queue.next(key, source, Conditions(owner, PcAvailability.ONLINE))
        start.queue.report(start.ticket!!, Outcome.FAILED)
      }
      return id
    }
    val older = failOne()
    route = TranscriptionPreferences(true, local = LocalMode.CHARGING)
    val current = failOne()
    val review = store.reviewTranscription(listOf(older, current)) { true }
    assertEquals(1, review.failed)
    assertEquals(1, review.incompatible)
    val result = store.applyTranscription(review, BatchAction.RETRY) { true }
    assertEquals(0, result.failed)
    val jobs = ledger.read().jobs.values.associateBy { it.pending.noteId }
    assertEquals(Phase.FAILED, jobs.getValue(older).pc)
    assertEquals(Phase.QUEUED, jobs.getValue(current).pc)
  }
}
