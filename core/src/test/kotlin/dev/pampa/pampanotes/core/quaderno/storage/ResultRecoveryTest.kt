package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.transcription.*
import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ResultRecoveryTest {
  @get:Rule val folder = TemporaryFolder()
  private val root by lazy { folder.newFolder() }
  private val jobs by lazy { folder.newFolder() }
  private val owner = TranscriptionOwner("school", "tablet")
  private val ledger get() = TranscriptionLedger(jobs, owner)
  private val offline = Conditions(owner, PcAvailability.OFFLINE, localAvailable = true)
  private val online = offline.copy(pc = PcAvailability.ONLINE)
  private val local = RecordingVersion(text = "Prima stesura", model = "Device")
  private val pc = RecordingVersion(text = "Seconda stesura", model = "Desktop")

  private class Stopped : Error()

  private fun open(beforeConfirm: () -> Unit = {}) = NotebookStore(root, NotebookTranscriptions(
    ledger, { TranscriptionPreferences(paired = true, local = LocalMode.ALWAYS) }, { true }, beforeConfirm))

  private fun reopen() = open().also { assertFalse(it.catalog().transcriptionUnavailable) }

  private fun failFirstConfirmation(): NotebookStore {
    var fail = true
    return open {
      if (fail) {
        fail = false
        throw IOException("confirmation interrupted")
      }
    }
  }

  private fun NotebookStore.enqueue(): Pair<String, String> {
    val file = folder.newFile().apply { writeText("synthetic sound") }
    val audio = Asset(NotebookArchive.sha256(file), file.length(), "audio/wav")
    val recording = Recording(parts = listOf(RecordingPart(asset = audio, durationMs = 1000)))
    val note = save(NotebookDocument(recordings = listOf(recording)), mapOf(audio.sha256 to file))
    val id = note.info.id
    return id to requestTranscription(listOf(id)).requests.keys.single()
  }

  private fun NotebookStore.start(key: String, conditions: Conditions, pass: Pass): Ticket {
    val step = nextTranscription(key, conditions)
    assertEquals(Action.START, step.action)
    return requireNotNull(step.ticket).also { assertEquals(pass, it.pass) }
  }

  private fun job(key: String) = ledger.read().jobs.getValue(key)

  @Test fun restartRecoversLocalOnceAndOnlyThePcPassRemains() {
    val store = open { throw Stopped() }
    val (id, key) = store.enqueue()
    val first = store.start(key, offline, Pass.LOCAL)
    assertThrows(Stopped::class.java) { store.completeTranscription(first, offline, local) { false } }
    assertEquals(Phase.RUNNING, job(key).local)

    val fresh = reopen()
    val saved = fresh.load(id)
    assertEquals(listOf(local), saved.recordings.single().versions)
    assertEquals(local.id, saved.recordings.single().currentVersion)
    assertEquals(Phase.DONE, job(key).local)
    assertEquals(local.id, job(key).localVersion)
    assertEquals(Phase.QUEUED, job(key).pc)
    assertEquals(Action.WAIT_PC, fresh.nextTranscription(key, offline).action)
    fresh.completeTranscription(first, offline, local) { false }
    assertEquals(saved, fresh.load(id))

    val second = fresh.start(key, online, Pass.PC)
    assertEquals(TranscriptDelivery.ALREADY_SAVED, fresh.completeTranscription(first, offline, local) { false })
    assertEquals(TranscriptDelivery.CANCELLED, fresh.completeTranscription(first.copy(attempt = second.attempt),
      offline, local) { false })
    fresh.completeTranscription(second, online, pc) { false }
    val again = reopen()
    val recording = again.load(id).recordings.single()
    assertEquals(listOf(local, pc), recording.versions)
    assertEquals(pc.id, recording.currentVersion)
    assertEquals(Phase.DONE, job(key).pc)
    assertEquals(pc.id, job(key).pcVersion)
    assertEquals(Action.DONE, again.nextTranscription(key, online).action)
  }

  @Test fun restartConfirmsPcWithoutReplacingTheUsersCorrection() {
    val store = open()
    val (id, key) = store.enqueue()
    store.completeTranscription(store.start(key, offline, Pass.LOCAL), offline, local) { false }
    val note = store.load(id)
    val recording = note.recordings.single()
    val correction = RecordingVersion(text = "Testo corretto", model = "Device")
    val edited = recording.copy(versions = recording.versions + correction,
      currentVersion = correction.id, manuallySelected = true)
    store.save(note.copy(recordings = listOf(edited)))

    val interrupted = open { throw Stopped() }
    val second = interrupted.start(key, online, Pass.PC)
    assertThrows(Stopped::class.java) { interrupted.completeTranscription(second, online, pc) { false } }
    assertEquals(Phase.RUNNING, job(key).pc)

    val fresh = reopen()
    assertEquals(Phase.DONE, job(key).pc)
    assertEquals(pc.id, job(key).pcVersion)
    assertEquals(local.id, job(key).localVersion)
    assertEquals(Action.DONE, fresh.nextTranscription(key, online).action)
    assertEquals(edited.copy(versions = listOf(local, correction, pc)), fresh.load(id).recordings.single())
  }

  @Test fun liveRecoveryIgnoresALateFailureAndKeepsTheOtherTicketRunning() {
    val store = failFirstConfirmation()
    val (id, key) = store.enqueue()
    val (otherId, otherKey) = store.enqueue()
    val first = store.start(key, offline, Pass.LOCAL)
    val other = store.start(otherKey, online, Pass.PC)
    val running = job(otherKey)
    assertEquals(Phase.RUNNING, running.pc)
    assertThrows(UnconfirmedPublication::class.java) {
      store.completeTranscription(first, offline, local) { false }
    }
    store.reportTranscription(first, Outcome.FAILED)
    assertEquals(Action.WAIT_PC, store.nextTranscription(key, offline).action)
    assertEquals(Phase.DONE, job(key).local)
    assertEquals(local.id, job(key).localVersion)
    assertEquals(listOf(local), store.load(id).recordings.single().versions)
    assertEquals(running, job(otherKey))
    assertEquals(Action.IN_PROGRESS, store.nextTranscription(otherKey, online).action)
    store.completeTranscription(other, online, pc) { false }
    assertEquals(Phase.DONE, job(otherKey).pc)
    assertEquals(pc.id, store.load(otherId).recordings.single().currentVersion)
  }

  @Test fun retryAfterPcConfirmationErrorCannotPublishAnotherVersion() {
    val store = failFirstConfirmation()
    val (id, key) = store.enqueue()
    val ticket = store.start(key, online, Pass.PC)
    assertThrows(UnconfirmedPublication::class.java) {
      store.completeTranscription(ticket, online, pc) { false }
    }
    val published = store.load(id)
    assertEquals(listOf(pc), published.recordings.single().versions)
    assertEquals(pc.id, published.recordings.single().currentVersion)
    val retry = RecordingVersion(text = "Risposta tardiva", model = "Desktop")
    store.completeTranscription(ticket, online, retry) { false }
    assertEquals(published, store.load(id))
    assertEquals(Phase.DONE, job(key).pc)
    assertEquals(pc.id, job(key).pcVersion)
    assertEquals(Action.DONE, store.nextTranscription(key, online).action)
    assertEquals(published, reopen().load(id))
  }
}
