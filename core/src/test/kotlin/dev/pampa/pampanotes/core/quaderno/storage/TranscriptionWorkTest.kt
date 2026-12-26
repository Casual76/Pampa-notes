package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.transcription.*
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.core.quaderno.voice.TranscriptCorrections
import dev.pampa.pampanotes.core.quaderno.voice.attachCapture
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TranscriptionWorkTest {
  @get:Rule val folder = TemporaryFolder()
  private val owner = TranscriptionOwner("school", "tablet")
  private val ledger by lazy { TranscriptionLedger(folder.newFolder(), owner) }
  private val library by lazy { folder.newFolder() }
  private var allowed = true
  private var policy = TranscriptionPreferences(true, local = LocalMode.CHARGING)
  private fun open() = NotebookStore(library, NotebookTranscriptions(ledger, { policy }, { allowed }))
  private val store by lazy { open() }
  private val file by lazy { folder.newFile().apply { writeBytes(ByteArray(256 * 1024) { (it * 17).toByte() }) } }
  private val asset by lazy { Asset(NotebookArchive.sha256(file), file.length(), "audio/wav") }
  private val online = Conditions(owner, PcAvailability.ONLINE, localAvailable = true)
  private val offline = online.copy(pc = PcAvailability.OFFLINE)
  private val plugged = offline.copy(charging = true)
  private val draft = CaptureDraft()
  private val sample by lazy { RecordingPart(draft.partId, asset = asset, durationMs = 1000) }
  private val original by lazy {
    val reserved = store.save(NotebookDocument(draft = draft))
    store.save(reserved.attachCapture(sample), mapOf(asset.sha256 to file))
  }
  private val id get() = original.info.id
  private val key by lazy {
    original
    ledger.read().jobs.keys.single()
  }
  private val job get() = ledger.read().jobs.getValue(key)
  private fun text(word: String, start: Long = 120) = RecordingVersion(text = word, model = "Synthetic",
    anchors = listOf(TextAnchor(0, word.length, AudioAnchor(draft.partId, start, 960))),
    voices = listOf(VoiceSpan(0, word.length, draft.partId, "A")))

  @Test fun chargingThenPcAfterManualEditNeverExportsAnOlderOrUnselectedVersion() {
    val saved = original
    assertEquals(Action.WAIT_DEVICE, store.nextTranscription(key, offline).action)
    val local = requireNotNull(store.nextTranscription(key, plugged).ticket)
    assertEquals(Pass.LOCAL, local.pass)
    assertEquals(Phase.RUNNING, job.local)
    val first = text("Luce")
    assertEquals(TranscriptDelivery.APPLIED, store.completeTranscription(local, plugged, first) { false })
    val next = store.load(id)
    assertEquals(saved.revision + 1, next.revision)
    val change = requireNotNull(TranscriptCorrections.replace(first, 0, 4, "Onde"))
    val rec = next.recordings.single().copy(versions = listOf(first, change),
      manuallySelected = true, currentVersion = change.id)
    store.save(next.copy(recordings = listOf(rec), info = next.info.copy(title = "Ottica")))

    val blocked = online.copy(launch = Launch.NEEDS_OPEN, notifications = true)
    assertEquals(Action.REQUEST_OPEN, store.nextTranscription(key, blocked).action)
    val revived = open()
    assertEquals(Action.DEFER, revived.nextTranscription(key, blocked).action)
    val pc = requireNotNull(revived.nextTranscription(key, online).ticket)
    assertEquals(Pass.PC, pc.pass)
    val better = text("Fotoni", 350)
    assertEquals(TranscriptDelivery.COMPARE, revived.completeTranscription(pc, online, better) { false })
    val committed = revived.load(id)
    assertEquals("Ottica", committed.info.title)
    assertEquals(listOf(first, change, better), committed.recordings.single().versions)
    assertEquals(change.id, committed.recordings.single().currentVersion)
    assertEquals(Phase.DONE, job.pc)
    assertEquals(Action.DONE, revived.nextTranscription(key, online).action)
    val target = folder.newFile()
    revived.export(listOf(id), target, audio = AudioProjection { _, input, out ->
      input.copyTo(out, overwrite = true)
      "audio/wav"
    })
    val sent = NotebookArchive.readCurrent(target).single().recordings.single()
    assertEquals(listOf(change), sent.versions)
    assertEquals(change.id, sent.currentVersion)
    ZipFile(target).use { zip ->
      for (entry in zip.entries()) {
        val raw = zip.getInputStream(entry).use { it.readBytes() }.decodeToString()
        assertFalse(raw.contains(pc.key) || raw.contains("Fotoni") || raw.contains("Luce"))
      }
    }
  }

  @Test fun anActiveEditorDefersDeliveryWhileTheLatestSavedPageWins() {
    val first = original
    val ticket = requireNotNull(store.nextTranscription(key, online).ticket)
    val result = text("Prova")
    assertEquals(TranscriptDelivery.DEFERRED, store.completeTranscription(ticket, online, result) { it == id })
    assertEquals(first, store.load(id))
    assertEquals(Phase.RUNNING, job.pc)
    val page = first.pages.single().copy(text = PageText("Appunti in corso"))
    store.save(first.copy(pages = listOf(page)))
    assertEquals(TranscriptDelivery.APPLIED, store.completeTranscription(ticket, online, result) { false })
    assertEquals(page, store.load(id).pages.single())
    val finished = store.load(id)
    store.completeTranscription(ticket, online, text("Un duplicato")) { false }
    assertEquals(finished, store.load(id))
  }

  @Test fun aCancelledOrEditedSourceCannotBeResurrectedByALateReply() {
    val before = original
    val ticket = requireNotNull(store.nextTranscription(key, online).ticket)
    val rec = before.recordings.single()
    val piece = rec.parts.single().copy(durationMs = 998)
    val edited = store.save(before.copy(recordings = listOf(rec.copy(parts = listOf(piece)))))
    assertEquals(TranscriptDelivery.CANCELLED, store.completeTranscription(ticket, online, text("no")) { false })
    assertEquals(edited, store.load(id))
    assertTrue(job.cancelled)
  }

  @Test fun restoringFromTrashNeedsANewRequestAndCannotReviveTheOldTicket() {
    val old = requireNotNull(store.nextTranscription(key, online).ticket)
    val ids = listOf(id)
    store.updateInfo(id) { it.copy(trashedAt = 123) }
    assertEquals(Action.CANCELLED, store.nextTranscription(key, online).action)
    assertThrows(SecurityException::class.java) { store.reviewTranscription(ids) { true } }
    store.updateInfo(id) { it.copy(trashedAt = null) }
    val review = store.reviewTranscription(ids) { true }
    assertEquals(1, review.cancelled)
    assertEquals(0, review.toAdd)
    assertEquals(Action.CANCELLED, store.nextTranscription(key, online).action)

    val other = store.duplicate(id, "Copia")
    val mixed = store.reviewTranscription(ids + other.info.id) { true }
    val restarted = store.applyTranscription(mixed, BatchAction.RESTART) { true }
    assertEquals(1, restarted.pending)
    assertEquals(1, restarted.toAdd)
    assertEquals(0, restarted.cancelled)
    assertThrows(ChangedTranscriptionReview::class.java) {
      store.applyTranscription(mixed, BatchAction.RESTART) { true }
    }
    assertEquals(setOf(key), ledger.read().jobs.keys)
    val current = requireNotNull(store.nextTranscription(key, online).ticket)
    assertEquals(old.key, current.key)
    assertTrue(current.attempt > old.attempt)
    assertEquals(TranscriptDelivery.CANCELLED, store.completeTranscription(old, online, text("Prima")) { false })
    assertEquals(TranscriptDelivery.APPLIED, store.completeTranscription(current, online, text("Dopo")) { false })
    assertEquals("Dopo", store.load(id).recordings.single().versions.single().text)
  }

  /** The words were already in the note when it was cancelled, or came from another request: nobody is asked for them again. */
  @Test fun aCancelledRequestWhoseWordsAreThereIsNotOffered() {
    val asked = setOf(key)
    ledger.update { it.cancel(asked) }
    val ids = listOf(id)
    assertEquals(1, store.reviewTranscription(ids) { true }.cancelled)
    val note = store.load(id)
    val words = text("Arrivate comunque")
    store.save(note.copy(recordings = note.recordings.map { it.copy(versions = listOf(words), currentVersion = words.id) }))
    val review = store.reviewTranscription(ids) { true }
    assertEquals(0, review.cancelled)
    assertEquals(1, review.available)
  }

  @Test fun aRecordingMissingAtStartupCanBeRequestedAgainOnlyWhileAccessible() {
    val removed = store.save(original.copy(recordings = emptyList()))
    val fresh = open()
    fresh.catalog()
    assertTrue(job.cancelled)
    val restored = fresh.save(removed.copy(recordings = original.recordings), mapOf(asset.sha256 to file))
    val review = fresh.reviewTranscription(listOf(id)) { true }
    fun restart() = fresh.applyTranscription(review, BatchAction.RESTART) { true }
    policy = policy.copy(local = LocalMode.OFF)
    assertThrows(ChangedTranscriptionRoute::class.java) { restart() }
    policy = review.route
    val locked = fresh.save(restored.copy(info = restored.info.copy(locked = true)))
    assertThrows(SecurityException::class.java) { restart() }
    assertTrue(job.cancelled)
    fresh.save(locked.copy(info = restored.info))
    assertThrows(ChangedTranscriptionReview::class.java) { restart() }
    val checked = fresh.reviewTranscription(listOf(id)) { true }
    assertEquals(1, fresh.applyTranscription(checked, BatchAction.RESTART) { true }.pending)
    assertEquals(setOf(key), ledger.read().jobs.keys)
  }

  @Test fun aManualCancellationSurvivesOrdinaryRequestsAndRestartKeepsTheLocalResult() {
    val local = requireNotNull(store.nextTranscription(key, plugged).ticket)
    val version = text("Locale")
    assertEquals(TranscriptDelivery.APPLIED, store.completeTranscription(local, plugged, version) { false })
    val ids = listOf(id)
    val active = store.reviewTranscription(ids) { true }
    store.applyTranscription(active, BatchAction.CANCEL) { true }
    assertEquals(1, store.requestTranscription(ids).cancelled)
    val stopped = store.reviewTranscription(ids) { true }
    assertEquals(0, stopped.toAdd)
    assertEquals(0, stopped.failed)
    assertEquals(Action.CANCELLED, store.nextTranscription(key, online).action)
    store.applyTranscription(stopped, BatchAction.RESTART) { true }
    assertEquals(Action.WAIT_PC, store.nextTranscription(key, plugged).action)
    assertEquals(TranscriptDelivery.ALREADY_SAVED, store.completeTranscription(local, plugged, version) { false })
    assertEquals(Pass.PC, store.nextTranscription(key, online).ticket?.pass)
  }

  @Test fun anUncertainResultCanOnlyBeCheckedWithTheOriginalStableKey() {
    val ticket = requireNotNull(store.nextTranscription(key, online).ticket)
    store.reportTranscription(ticket, Outcome.UNKNOWN)
    assertEquals(Phase.UNCERTAIN, job.pc)
    val fresh = open()
    val check = fresh.nextTranscription(key, online)
    assertEquals(Action.RECONCILE, check.action)
    val active = requireNotNull(check.ticket)
    assertEquals(active.key, ticket.key)
    assertNotEquals(active.attempt, ticket.attempt)
    fresh.reportTranscription(active, Outcome.ACCEPTED)
    fresh.reportTranscription(ticket, Outcome.FAILED)
    fresh.completeTranscription(ticket, online, text("troppo tardi")) { false }
    assertEquals(original, fresh.load(id))
    assertEquals(Phase.RUNNING, job.pc)
    assertEquals(TranscriptDelivery.APPLIED, fresh.completeTranscription(active, online, text("valido")) { false })
    assertEquals("valido", fresh.load(id).recordings.single().versions.single().text)
  }

  @Test fun aForeignOwnerOrPausedMigrationCannotStartOrDeliverWork() {
    val other = online.copy(owner = owner.copy(deviceId = "other"))
    val paused = online.copy(migrating = true)
    for (conditions in listOf(other, paused)) {
      assertEquals(Action.DEFER, store.nextTranscription(key, conditions).action)
    }
    assertEquals(Phase.QUEUED, job.pc)
    val pc = requireNotNull(store.nextTranscription(key, online).ticket)
    for (conditions in listOf(other, paused)) {
      assertEquals(TranscriptDelivery.DEFERRED, store.completeTranscription(pc, conditions, text("privato")) { false })
      assertEquals(original, store.load(id))
      assertEquals(Phase.RUNNING, job.pc)
    }
    allowed = false
    assertEquals(TranscriptDelivery.CANCELLED, store.completeTranscription(pc, online, text("no")) { false })
    assertEquals(original, store.load(id))
    assertTrue(job.cancelled)
  }

  @Test fun badTimesAndBlankOrOversizedResultsAreRetryableWithoutTouchingTheNote() {
    val first = original
    val invalid = listOf(text("tempo sbagliato").copy(
      anchors = listOf(TextAnchor(0, 3, AudioAnchor(draft.partId, 120, 1001)))),
      RecordingVersion(text = "   ", model = "Invalid"),
      RecordingVersion(text = "x".repeat(16 * 1024 * 1024), model = "Too long"))
    for ((i, result) in invalid.withIndex()) {
      if (i > 0) {
        val review = store.reviewTranscription(listOf(id)) { true }
        assertEquals(1, review.failed)
        store.applyTranscription(review, BatchAction.RETRY) { true }
      }
      val ticket = requireNotNull(store.nextTranscription(key, online).ticket)
      assertEquals(TranscriptDelivery.REJECTED, store.completeTranscription(ticket, online, result) { false })
      assertEquals(Phase.FAILED, job.pc)
      assertEquals(first, store.load(id))
    }
  }

  @Test fun cancellingLocalAuthorizationMustStillAllowThePcResultToCommit() {
    val first = requireNotNull(store.nextTranscription(key, plugged).ticket)
    policy = policy.copy(local = LocalMode.OFF)
    assertEquals(TranscriptDelivery.CANCELLED, store.completeTranscription(first, plugged, text("no")) { false })
    val pc = requireNotNull(store.nextTranscription(key, online).ticket)
    assertEquals(Pass.PC, pc.pass)
    assertEquals(TranscriptDelivery.APPLIED, store.completeTranscription(pc, online, text("sì")) { false })
    assertEquals(Phase.DONE, job.pc)
    assertEquals(Phase.CANCELLED, job.local)
    assertEquals("sì", store.load(id).recordings.single().versions.single().text)
    assertEquals(Action.DONE, store.nextTranscription(key, online).action)
  }

  @Test fun differentAttemptsOrMadeUpDataCannotClaimAcknowledgementOfTheSavedReply() {
    val active = requireNotNull(store.nextTranscription(key, online).ticket)
    val version = text("una volta")
    assertEquals(TranscriptDelivery.APPLIED, store.completeTranscription(active, online, version) { false })
    assertEquals(TranscriptDelivery.ALREADY_SAVED, store.completeTranscription(active, online, version) { false })
    assertEquals(TranscriptDelivery.CANCELLED,
      store.completeTranscription(active.copy(attempt = active.attempt + 1), online, version) { false })
    assertEquals(TranscriptDelivery.CANCELLED,
      store.completeTranscription(active, online, version.copy(text = "Non è lo stesso testo")) { false })
    assertEquals(listOf(version), store.load(id).recordings.single().versions)
  }

  @Test fun anExplicitCancellationBeforePcDeliveryBlocksTheResultWhileKeepingTheLocalPass() {
    val local = requireNotNull(store.nextTranscription(key, plugged).ticket)
    val version = text("Locale")
    store.completeTranscription(local, plugged, version) { false }
    val pc = requireNotNull(store.nextTranscription(key, online).ticket)
    val review = store.reviewTranscription(listOf(id)) { true }
    store.applyTranscription(review, BatchAction.CANCEL) { true }
    assertEquals(TranscriptDelivery.CANCELLED, store.completeTranscription(pc, online, text("PC")) { false })
    assertEquals(listOf(version), store.load(id).recordings.single().versions)
    val state = open().also { it.catalog() }
    assertEquals(Action.CANCELLED, state.nextTranscription(key, online).action)
  }

  @Test fun onlyTheRequestedPartIsReadableAndAccessEndsWithTheCall() {
    val step = store.nextTranscription(key, online)
    assertEquals(listOf(sample), step.parts)
    val pc = requireNotNull(step.ticket)
    assertThrows(SecurityException::class.java) {
      store.useTranscriptionPart(pc, "other", { online }) { fail("unexpected bytes") }
    }
    lateinit var retained: java.io.InputStream
    val received = store.useTranscriptionPart(pc, sample.id, { online }) {
      retained = it
      it.readBytes()
    }
    assertArrayEquals(file.readBytes(), received)
    assertThrows(java.io.IOException::class.java) { retained.read() }
    store.reportTranscription(pc, Outcome.UNKNOWN)
    val fresh = requireNotNull(store.nextTranscription(key, online).ticket)
    assertThrows(SecurityException::class.java) {
      store.useTranscriptionPart(fresh, sample.id, { online }) { fail("a check cannot send audio") }
    }
    store.reportTranscription(fresh, Outcome.ACCEPTED)
    assertThrows(SecurityException::class.java) {
      store.useTranscriptionPart(pc, sample.id, { online }) { fail("previous attempt") }
    }
  }

  @Test fun revocationCancellationOrUnpluggingInterruptsAnOpenPart() {
    val ticket = requireNotNull(store.nextTranscription(key, plugged).ticket)
    var environment = plugged
    fun deniedWhen(change: () -> Unit) {
      assertThrows(SecurityException::class.java) {
        store.useTranscriptionPart(ticket, sample.id, { environment }) {
          assertEquals(0, it.read())
          change()
          it.read(ByteArray(16))
          fail("audio remained readable")
        }
      }
    }
    deniedWhen { environment = offline }
    environment = plugged
    deniedWhen { allowed = false }
    allowed = true
    deniedWhen {
      val review = store.reviewTranscription(listOf(id)) { true }
      store.applyTranscription(review, BatchAction.CANCEL) { true }
    }
    assertEquals(Phase.CANCELLED, job.local)
  }

  @Test fun theDecoderNeverOwnsTheEditorsLockAndStopsOnARevisionChange() {
    val pc = requireNotNull(store.nextTranscription(key, online).ticket)
    val changed = original.copy(info = original.info.copy(title = "Rinomina"))
    val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
    try {
      assertThrows(StaleRevision::class.java) {
        store.useTranscriptionPart(pc, sample.id, { online }) { audio ->
          assertEquals(0, audio.read())
          worker.submit<NotebookDocument> { store.save(changed) }.get(5, java.util.concurrent.TimeUnit.SECONDS)
          audio.read()
          fail("stale audio returned")
        }
      }
    } finally {
      worker.shutdownNow()
    }
    assertEquals("Rinomina", store.load(id).info.title)
    assertEquals(17, store.useTranscriptionPart(pc, sample.id, { online }) { it.read(); it.read() })
  }

  @Test fun revokingThePairedMachineDuringLocalWorkCannotStartThePcWhenItReturns() {
    val ticket = requireNotNull(store.nextTranscription(key, plugged).ticket)
    val revoked = plugged.copy(pc = PcAvailability.REVOKED)
    assertEquals(Action.IN_PROGRESS, store.nextTranscription(key, revoked).action)
    assertEquals(Phase.CANCELLED, job.pc)
    assertEquals(TranscriptDelivery.APPLIED, store.completeTranscription(ticket, plugged, text("qui")) { false })
    val fresh = open()
    assertEquals(Action.CANCELLED, fresh.nextTranscription(key, online).action)
    assertEquals(Phase.DONE, job.local)
  }

  @Test fun theOnlyReportOfPcRevocationMayArriveWithLocalCompletion() {
    val ticket = requireNotNull(store.nextTranscription(key, plugged).ticket)
    val revoked = plugged.copy(pc = PcAvailability.REVOKED)
    assertEquals(TranscriptDelivery.APPLIED, store.completeTranscription(ticket, revoked, text("qui")) { false })
    assertEquals(Phase.CANCELLED, job.pc)
    assertEquals(Action.CANCELLED, open().nextTranscription(key, online).action)
  }

  @Test fun checkedAcceptanceNeverGrantsANewAudioRead() {
    val first = requireNotNull(store.nextTranscription(key, online).ticket)
    store.reportTranscription(first, Outcome.UNKNOWN)
    val check = requireNotNull(store.nextTranscription(key, online).ticket)
    store.reportTranscription(check, Outcome.ACCEPTED)
    assertThrows(SecurityException::class.java) {
      store.useTranscriptionPart(check, sample.id, { online }) { fail("accepted work already has the input") }
    }
    assertEquals(TranscriptDelivery.APPLIED, store.completeTranscription(check, online, text("già pronto")) { false })
  }

  @Test fun aRevisedChargingLimitInterruptsAnOpenAudioStreamEvenIfPreferencesChangeAgain() {
    policy = TranscriptionPreferences(false, local = LocalMode.ALWAYS)
    val first = requireNotNull(store.nextTranscription(key, offline).ticket)
    assertThrows(SecurityException::class.java) {
      store.useTranscriptionPart(first, sample.id, { offline }) {
        assertEquals(0, it.read())
        policy = TranscriptionPreferences(true, local = LocalMode.CHARGING)
        val review = store.reviewTranscription(listOf(id)) { true }
        store.applyTranscription(review, BatchAction.START) { true }
        assertEquals(LocalMode.CHARGING, job.localMode)
        policy = policy.copy(local = LocalMode.ALWAYS)
        it.read()
        fail("the confirmed job still requires charging")
      }
    }
    assertEquals(Action.PAUSE, store.nextTranscription(key, offline).action)
  }

  @Test fun aSecondRecordingCannotPreventPausingTheFirstWhenPowerIsLost() {
    val local = requireNotNull(store.nextTranscription(key, plugged).ticket)
    val capturing = store.save(original.copy(draft = CaptureDraft()))
    assertEquals(Action.PAUSE, store.nextTranscription(key, offline).action)
    store.reportTranscription(local, Outcome.PAUSED)
    assertEquals(Phase.PAUSED, job.local)
    assertEquals(Action.DEFER, store.nextTranscription(key, plugged).action)
    val finished = store.save(capturing.attachCapture(null))
    assertEquals(Action.RESUME, store.nextTranscription(key, plugged).action)
    assertEquals(finished, store.load(id))
  }

  @Test fun aLocalAcknowledgementKeepsItsOwnAttemptWhileThePcIsRunning() {
    val local = requireNotNull(store.nextTranscription(key, plugged).ticket)
    val first = text("prima")
    store.completeTranscription(local, plugged, first) { false }
    val fresh = open()
    val pc = requireNotNull(fresh.nextTranscription(key, online).ticket)
    assertNotEquals(pc.attempt, local.attempt)
    assertEquals(TranscriptDelivery.ALREADY_SAVED, fresh.completeTranscription(local, online, first) { false })
    assertEquals(TranscriptDelivery.CANCELLED,
      fresh.completeTranscription(local.copy(attempt = pc.attempt), online, first) { false })
    assertEquals(Phase.RUNNING, job.pc)
  }

  @Test fun retainedInkBoundariesNeverTurnAnAcceptedReplyIntoAnUnsaveableJob() {
    val points = InkPoints.Builder(1).apply { add(1f, 1f, 0) }.build()
    val strokes = List(257) { PenStroke(points = points) }
    val page = original.pages.single().copy(strokes = strokes)
    val many = store.save(original.copy(pages = listOf(page)))
    val few = store.save(many.copy(pages = listOf(page.copy(strokes = listOf(strokes[0], strokes[128], strokes[256])))))
    val ticket = requireNotNull(store.nextTranscription(key, online).ticket)
    val voice = few.recordings.single()
    val v = RecordingVersion(text = "x", model = "Device")
    val candidate = few.copy(revision = few.revision + 1,
      recordings = listOf(voice.copy(versions = listOf(v), currentVersion = v.id)))
    val plan = NotebookArchive.Plan(listOf(candidate), NotebookArchive.Profile.PRIVATE,
      publication = ticket.publication(id, candidate.revision, v), received = "0".repeat(64))
    val sample = folder.newFile()
    java.util.zip.ZipOutputStream(sample.outputStream()).use { out ->
      plan.write(out, emptySet()) { file.inputStream() }
    }
    val total = ZipFile(sample).use { zip ->
      val ignored = setOf("pampa-note.json", NotebookArchive.blob(asset.sha256),
        NotebookArchive.blob(plan.blocks.values.single().digest))
      zip.entries().asSequence().filterNot { it.name in ignored }.sumOf { it.size }.toInt()
    }
    val close = v.copy(text = "x".repeat(NotebookArchive.MAX_METADATA - total - 22))
    val result = store.completeTranscription(ticket, online, close) { false }
    assertEquals(TranscriptDelivery.APPLIED, result)
    assertEquals(Phase.DONE, job.pc)
    assertEquals(close.id, store.load(id).recordings.single().currentVersion)
  }
}
