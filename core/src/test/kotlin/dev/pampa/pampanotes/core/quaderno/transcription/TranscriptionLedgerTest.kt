package dev.pampa.pampanotes.core.quaderno.transcription

import dev.pampa.pampanotes.core.quaderno.model.*
import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TranscriptionLedgerTest {
  @get:Rule val folder = TemporaryFolder()
  private val owner = TranscriptionOwner("account", "tablet")
  private val order = TranscriptionOrder(owner, "first", Origin.NOTES_RECORDING, paired = true,
    options = mapOf("language" to "it", "style" to "faithful"))
  private val online = Conditions(owner, PcAvailability.ONLINE)
  private val first = source("one")
  private val second = source("two")
  private val request = order.prepare(first)!!

  private fun ledger(who: TranscriptionOwner = owner) = TranscriptionLedger(folder.root, who)

  private fun source(id: String): TranscriptionSource {
    val part = RecordingPart("part$id", Asset("a".repeat(64), 100, "audio/mp4"), 2_000)
    val recording = Recording("recording$id", parts = listOf(part))
    val note = NotebookDocument(NoteInfo("note$id"), revision = 2, recordings = listOf(recording))
    return TranscriptionSource(note, recording.id, authorized = true)
  }

  private fun publish(): TranscriptionQueue {
    val marker = ledger().stage(listOf(request))!!
    return ledger().confirmPublished(marker, listOf(first))
  }

  @Test fun anExplicitBatchMustReserveRoomForLaterUpdatesAndCancellation() {
    val batch = order.copy(origin = Origin.TRANSCRIBE_ALL)
    val baseline = folder.newFolder()
    TranscriptionLedger(baseline, owner).requestExisting(batch, listOf(first))
    val size = baseline.listFiles()!!.single { it.extension == "ledger" }.length().toInt() - 32
    val limited = TranscriptionLedger(folder.newFolder(), owner, size)
    assertThrows(IllegalArgumentException::class.java) { limited.requestExisting(batch, listOf(first)) }
    assertTrue(limited.read().jobs.isEmpty())
    val roomy = TranscriptionLedger(folder.newFolder(), owner, size + 500)
    roomy.requestExisting(batch, listOf(first))
    assertTrue(roomy.update { it.cancel(it.jobs.keys) }.jobs.values.single().cancelled)
  }

  @Test fun stageByItselfCannotAuthorizeEvenTheSameNoteGenerationAndAudio() {
    assertEquals(TranscriptionQueue(owner), ledger().read())
    val marker = ledger().stage(listOf(request))!!
    assertEquals(marker, ledger().stage(listOf(request, request)))
    assertTrue(ledger().read().jobs.isEmpty())
    assertTrue(ledger().recover { _, _ -> first }.jobs.isEmpty())
    assertTrue(ledger().recover({ "another-operation" }) { _, _ -> first }.jobs.isEmpty())
    assertTrue(ledger().recover({ marker }) { _, _ -> first }.jobs.isEmpty())
  }

  @Test fun onlyTheWinnerOfTwoCompetingSavesIsRecoveredAfterDeathBeforeConfirmation() {
    val lost = ledger().stage(listOf(request))
    val winner = order.copy(operationId = "second", local = LocalMode.CHARGING).prepare(first)!!
    val marker = ledger().stage(listOf(winner))!!
    assertNotEquals(lost, marker)
    val recovered = ledger().recover({ marker }) { note, recording ->
      assertEquals(first.document.info.id, note)
      assertEquals(first.recordingId, recording)
      first
    }
    assertEquals(winner, recovered.jobs.values.single().pending)
    assertEquals(recovered, ledger().read())
    assertEquals(recovered, ledger().recover({ error("Consumed") }) { _, _ -> first })
    assertEquals(recovered, ledger().confirmPublished(marker, listOf(first)))
  }

  @Test fun anImportNeedsItsOwnConsentAndACommonPublicationForAllTheNotes() {
    val disabled = order.copy(origin = Origin.IMPORT)
    assertNull(disabled.prepare(first))
    assertNull(ledger().stage(emptyList()))
    assertTrue(ledger().recover({ error("No batch") }) { _, _ -> error("No order") }.jobs.isEmpty())
    for (origin in listOf(Origin.IMPORT, Origin.PN_REIMPORT, Origin.RESTORE, Origin.CONVERSION, Origin.SYNC, Origin.PC_RECOVERY)) {
      val forged = request.copy(order = order.copy(origin = origin))
      assertThrows(IllegalArgumentException::class.java) { ledger().stage(listOf(forged)) }
    }
    val batch = listOf(first, second).map { disabled.copy(importConsent = true).prepare(it)!! }
    val partial = ledger().stage(batch)!!
    fun lookup(note: String, recording: String) = listOf(first, second).single {
      it.document.info.id == note && it.recordingId == recording
    }
    assertTrue(ledger().recover({ if (it == first.document) partial else null }, ::lookup).jobs.isEmpty())
    assertTrue(ledger().recover({ partial }, ::lookup).jobs.isEmpty())

    val marker = ledger().stage(batch)!!
    assertNotEquals(marker, partial)
    assertThrows(IOException::class.java) {
      ledger().recover({ marker }) { note, recording ->
        if (note == second.document.info.id) throw IOException()
        lookup(note, recording)
      }
    }
    assertTrue(ledger().read().jobs.isEmpty())
    val restored = ledger().recover({ marker }, ::lookup)
    assertEquals(batch.toSet(), restored.jobs.values.map { it.pending }.toSet())
    assertEquals(restored, ledger().read())
  }

  @Test fun missingRevokedReplacedOrWrongGenerationIsConsumedWithoutStartingLater() {
    val doc = first.document
    for (invalid in listOf(null, second, first.copy(authorized = false), first.copy(editRevision = "cut"),
      first.copy(document = doc.copy(info = doc.info.copy(trashedAt = 123))),
      first.copy(document = doc.copy(recordings = emptyList())),
      first.copy(document = doc.copy(revision = 1)), first.copy(document = doc.copy(revision = 3)))) {
      val marker = ledger().stage(listOf(request))!!
      assertTrue(ledger().recover({ marker }) { _, _ -> invalid }.jobs.isEmpty())
      assertTrue(ledger().recover({ marker }) { _, _ -> first }.jobs.isEmpty())
    }
    val marker = ledger().stage(listOf(request))!!
    val waiting = ledger().recover({ marker }) { _, _ -> first.copy(media = Media.MISSING) }
    assertEquals(Phase.QUEUED, waiting.jobs.values.single().pc)
    assertTrue(ledger().recover { _, _ -> null }.jobs.values.single().cancelled)
    assertTrue(ledger().recover { _, _ -> first }.jobs.values.single().cancelled)
  }

  @Test fun partialLiveConfirmationLeavesTheBatchRecoverableAndRevocationExcludesOnlyThatNote() {
    val imported = order.copy(origin = Origin.IMPORT, importConsent = true)
    val batch = listOf(first, second).map { imported.prepare(it)!! }
    val marker = ledger().stage(batch)!!
    assertTrue(ledger().confirmPublished(marker, listOf(first)).jobs.isEmpty())
    val recovered = ledger().recover({ marker }) { note, _ ->
      if (note == first.document.info.id) first else second.copy(authorized = false)
    }
    assertEquals(batch.first(), recovered.jobs.values.single().pending)
    assertEquals(recovered, ledger().confirmPublished(marker, listOf(first, second)))
  }

  @Test fun aConcurrentCancellationDuringLookupCannotBeOverwrittenByRecovery() {
    publish()
    assertThrows(ConcurrentModificationException::class.java) {
      ledger().recover { _, _ ->
        ledger().update { it.cancel(it.jobs.keys) }
        first
      }
    }
    assertTrue(ledger().read().jobs.values.single().cancelled)
  }

  @Test fun staleUpdatesCannotReplaceTheCancellationOrInjectAnUnconfirmedImport() {
    val old = publish()
    val cancelled = ledger().update { it.cancel(it.jobs.keys) }
    assertThrows(IllegalArgumentException::class.java) { ledger().update { old } }
    val imported = order.copy(origin = Origin.IMPORT, importConsent = true).prepare(second)!!
    assertThrows(IllegalArgumentException::class.java) {
      ledger().update { it.confirm(order.operationId, listOf(imported), listOf(second)).queue }
    }
    assertEquals(cancelled, ledger().read())
  }

  @Test fun confirmedWorkSurvivesRenamingButARevocationClearsTheSingleOpenRequest() {
    publish()
    val restricted = online.copy(launch = Launch.NEEDS_OPEN, notifications = true)
    val waiting = ledger().update { it.next(request.requestKey, first, restricted).queue }
    assertTrue(waiting.openRequested)
    val doc = first.document
    val newer = first.copy(document = doc.copy(info = doc.info.copy(title = "Other"), revision = 3))
    assertEquals(waiting, ledger().recover { _, _ -> newer })
    val cancelled = ledger().recover { _, _ -> newer.copy(authorized = false) }
    assertFalse(cancelled.openRequested)
    assertTrue(cancelled.jobs.values.single().cancelled)
    assertEquals(cancelled, publish())
    assertEquals(cancelled, ledger().read())
  }

  @Test fun liveConfirmationLeavesRunningWorkAloneAndOnlyRecoveryInterruptsIt() {
    val queued = publish()
    val running = queued.next(request.requestKey, first, online)
    ledger().update { running.queue }
    val other = order.copy(operationId = "second").prepare(second)!!
    val marker = ledger().stage(listOf(other))!!
    val live = ledger().confirmPublished(marker, listOf(second))
    assertEquals(Phase.RUNNING, live.jobs.getValue(request.requestKey).pc)
    assertEquals(live, ledger().read())
    val restarted = ledger().recover { id, _ -> if (id == first.document.info.id) first else second }
    assertEquals(Phase.UNCERTAIN, restarted.jobs.getValue(request.requestKey).pc)
    assertEquals(Phase.QUEUED, restarted.jobs.getValue(other.requestKey).pc)
    val checking = restarted.next(request.requestKey, first, online)
    assertEquals(Action.RECONCILE, checking.action)
    assertEquals(running.ticket!!.key, checking.ticket!!.key)
    assertEquals(restarted, ledger().read())
  }

  @Test fun receiptAfterACrashAndReplayedOrdersCannotRestartACompletedPass() {
    val running = publish().next(request.requestKey, first, online)
    ledger().update { running.queue }
    val version = RecordingVersion("v", "Synthetic", "desktop")
    val result = running.queue.complete(running.ticket!!, first, online, version)
    val saved = first.copy(document = result.document!!.copy(revision = 3),
      validResults = mapOf(request.key(Pass.PC) to version.id))
    assertEquals(result.queue, ledger().recover { _, _ -> saved })
    assertEquals(result.queue, publish())
    assertEquals(result.queue, ledger().recover { _, _ -> error("Terminal job") })
    assertEquals(result.queue, ledger().read())
  }

  @Test fun switchingAccountOrDeviceCannotReadConfirmOrReplaceAnotherQueue() {
    val marker = ledger().stage(listOf(request))!!
    for (other in listOf(owner.copy(accountId = "other"), owner.copy(deviceId = "phone"))) {
      val foreign = ledger(other)
      assertTrue(foreign.recover({ marker }) { _, _ -> error("Wrong owner") }.jobs.isEmpty())
      assertThrows(IllegalArgumentException::class.java) { foreign.stage(listOf(request)) }
      assertThrows(IllegalArgumentException::class.java) { foreign.update { TranscriptionQueue(owner) } }
      val own = order.copy(owner = other).prepare(first)!!
      foreign.confirmPublished(foreign.stage(listOf(own))!!, listOf(first))
      assertEquals(own, ledger(other).read().jobs.values.single().pending)
    }
    val recovered = ledger().recover({ marker }) { _, _ -> first }
    assertEquals(request, recovered.jobs.values.single().pending)
    assertThrows(IllegalArgumentException::class.java) {
      ledger().update { it.copy(jobs = mapOf("wrong" to it.jobs.values.single())) }
    }
    assertEquals(recovered, ledger().read())
  }

  @Test fun anOlderUpdateCannotMakeARequestWithLostAcknowledgementRunAgain() {
    val started = publish().next(request.requestKey, first, online)
    ledger().update { started.queue }
    val lost = ledger().update { it.report(started.ticket!!, Outcome.UNKNOWN) }
    assertThrows(IllegalArgumentException::class.java) { ledger().update { started.queue } }
    assertEquals(Action.RECONCILE, ledger().read().next(request.requestKey, first, online).action)
    assertEquals(lost, ledger().read())
  }

  @Test fun stagingChecksRoomForConfirmedJobsBeforeAcceptingALargeOperation() {
    val directory = folder.newFolder()
    val bounded = TranscriptionLedger(directory, owner, maxBytes = 4800)
    val requests = List(8) { order.prepare(source("index-$it"))!! }
    assertThrows(IllegalArgumentException::class.java) { bounded.stage(requests) }
    assertTrue(bounded.read().jobs.isEmpty())
    val accepted = requireNotNull(bounded.stage(requests.take(2)))
    assertEquals(2, bounded.confirmPublished(accepted, listOf(source("index-0"), source("index-1"))).jobs.size)
  }
}
