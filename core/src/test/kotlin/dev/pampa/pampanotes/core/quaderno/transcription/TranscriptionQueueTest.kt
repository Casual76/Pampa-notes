package dev.pampa.pampanotes.core.quaderno.transcription

import dev.pampa.pampanotes.core.quaderno.model.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class TranscriptionQueueTest {
  private val owner = TranscriptionOwner("account", "tablet")
  private val first = RecordingPart("part1", Asset("a".repeat(64), 100, "audio/mp4"), 2_000)
  private val second = RecordingPart("part2", Asset("b".repeat(64), 80, "audio/mp4"), 1_000)
  private val audio = Recording("session", parts = listOf(first, second),
    bookmarks = listOf(Bookmark("bookmark", "start", AudioAnchor("part1", 1))))
  private val local = RecordingVersion("local", "Testo", "small",
    listOf(TextAnchor(0, 5, AudioAnchor("part1", 20, 200))))
  private val pc = RecordingVersion("pc", "Rivisto", "large",
    listOf(TextAnchor(0, 7, AudioAnchor("part2", 30, 600))))
  private val doc = NotebookDocument(NoteInfo("note"), revision = 2, recordings = listOf(audio))
  private val source = TranscriptionSource(doc, audio.id, authorized = true)
  private val order = TranscriptionOrder(owner, "save", Origin.NOTES_RECORDING, paired = true)
  private val both = order.copy(local = LocalMode.ALWAYS)
  private val online = Conditions(owner, PcAvailability.ONLINE, localAvailable = true)
  private val offline = online.copy(pc = PcAvailability.OFFLINE)
  private val empty = TranscriptionQueue(owner)

  private fun withAudio(value: Recording) = source.copy(document = doc.copy(recordings = listOf(value)))

  private fun queue(request: TranscriptionOrder = order, input: TranscriptionSource = source): TranscriptionQueue {
    val pending = listOfNotNull(request.prepare(input))
    return TranscriptionQueue(request.owner).confirm(request.operationId, pending, listOf(input)).queue
  }

  private fun TranscriptionQueue.step(
    conditions: Conditions = online,
    input: TranscriptionSource = source,
  ) = next(jobs.keys.single(), input, conditions)

  private fun TranscriptionQueue.restart() =
    Json.decodeFromString<TranscriptionQueue>(Json.encodeToString(this)).recoverInterrupted()

  @Test fun onlyANewNotesRecordingHasDefaultConsentAndFirstPairingNeverDrainsOldAudio() {
    assertEquals(LocalMode.OFF, order.local)
    assertTrue(order.pc)
    assertEquals(Action.WAIT_PC, queue().step(offline).action)
    assertEquals(Pass.PC, queue().step().ticket!!.pass)
    assertTrue(queue(order.copy(paired = false)).jobs.isEmpty())
    assertTrue(queue(order.copy(pc = false)).jobs.isEmpty())
    assertEquals(Pass.LOCAL, queue(both.copy(paired = false)).step().ticket!!.pass)
    assertEquals(Pass.LOCAL, queue(both.copy(pc = false)).step().ticket!!.pass)
    for (origin in listOf(Origin.IMPORT, Origin.PN_REIMPORT, Origin.RESTORE, Origin.CONVERSION,
      Origin.SYNC, Origin.PC_RECOVERY)) {
      assertNull(both.copy(origin = origin).prepare(source))
    }
    assertNull(order.prepare(source.copy(authorized = false)))
    assertNull(order.prepare(source.copy(recordingId = "discarded")))
  }

  @Test fun privateJournalRequiresTheExactPublishedImportAndSurvivesDeathBeforeEnqueue() {
    val import = both.copy(origin = Origin.IMPORT, importConsent = true)
    val journal = listOfNotNull(import.prepare(source))
    val encoded = Json.encodeToString(journal)
    val pending = Json.decodeFromString<List<PendingTranscription>>(encoded)
    assertTrue(pending.single().order.importConsent)
    assertFalse(encoded.contains(first.asset.sha256))
    assertFalse(encoded.contains("bookmark"))
    assertTrue(empty.confirm("aborted", pending, listOf(source)).queue.jobs.isEmpty())
    assertTrue(empty.confirm("save", pending, emptyList()).queue.jobs.isEmpty())
    for (wrong in listOf(source.copy(document = doc.copy(revision = 3)),
      source.copy(document = doc.copy(info = NoteInfo("other"))), source.copy(authorized = false),
      source.copy(editRevision = "cut"), withAudio(audio.copy(parts = listOf(first))))) {
      assertTrue(empty.confirm("save", pending, listOf(wrong)).queue.jobs.isEmpty())
    }
    assertTrue(TranscriptionQueue(owner.copy(deviceId = "other"))
      .confirm("save", pending, listOf(source)).queue.jobs.isEmpty())
    val confirmed = empty.confirm("save", pending, listOf(source))
    assertEquals(1, confirmed.added)
    val running = confirmed.queue.restart().step()
    assertEquals(Action.START, running.action)
    assertEquals(running.queue, running.queue.confirm("save", pending, listOf(source)).queue)
    assertEquals(Action.IN_PROGRESS, running.queue.step().action)
    assertNull(order.copy(origin = Origin.IMPORT).prepare(source))
  }

  @Test fun pcWinsEvenWhenChargingAndAnUnreachableComputerNeverUsesAnErrorRetry() {
    val charging = queue(order.copy(local = LocalMode.CHARGING))
    val waiting = charging.step(offline)
    assertEquals(Action.WAIT_DEVICE, waiting.action)
    assertEquals(charging, waiting.queue)
    assertEquals(Pass.PC, waiting.queue.step(online.copy(charging = true)).ticket!!.pass)
    assertEquals(Pass.LOCAL, waiting.queue.step(offline.copy(charging = true)).ticket!!.pass)
    assertEquals(Action.WAIT_DEVICE, queue(both).step(offline.copy(localAvailable = false)).action)
    assertEquals(Action.WAIT_DEVICE, queue(both).step(offline.copy(localAllowed = false)).action)
    val start = queue(both).step()
    assertEquals(Action.IN_PROGRESS, start.queue.step(offline).action)
    val done = start.queue.complete(start.ticket!!, source, online, pc)
    assertEquals(pc.id, done.document!!.recordings.single().currentVersion)
    assertEquals(Action.DONE, done.queue.restart().step(offline, source.copy(document = done.document)).action)
  }

  @Test fun unpluggingRequiresASafePauseBeforeHandingOverOrResumingTheSameLocalPass() {
    val powered = offline.copy(charging = true)
    val start = queue(order.copy(local = LocalMode.CHARGING)).step(powered)
    val pause = start.queue.step(offline)
    assertEquals(Action.PAUSE, pause.action)
    assertEquals(start.ticket, pause.ticket)
    assertEquals(Action.IN_PROGRESS, pause.queue.step().action)
    val paused = pause.queue.report(pause.ticket!!, Outcome.PAUSED)
    assertEquals(Action.WAIT_DEVICE, paused.step(offline).action)
    val resume = paused.restart().step(powered)
    assertEquals(Action.RESUME, resume.action)
    assertEquals(start.ticket!!.key, resume.ticket!!.key)
    assertEquals(Pass.PC, paused.step().ticket!!.pass)
    assertEquals(Action.PAUSE, resume.queue.step(powered.copy(localAllowed = false)).action)
    assertNull(resume.queue.complete(start.ticket, source, powered, local).document)
  }

  @Test fun localThenPcOnlyOnceWithTheirOwnWordsAndAnchorsEvenWhenPcReturnsEarly() {
    val start = queue(both).step(offline)
    assertEquals(Pass.LOCAL, start.ticket!!.pass)
    assertEquals(Action.IN_PROGRESS, start.queue.step(online).action)
    val ready = start.queue.complete(start.ticket, source, online, local)
    val provisional = source.copy(document = ready.document!!)
    assertEquals(local.id, provisional.document.recordings.single().currentVersion)
    assertFalse(Json.encodeToString(ready.queue).contains(local.text))
    val waiting = ready.queue.restart().step(offline, provisional)
    assertEquals(Action.WAIT_PC, waiting.action)
    val improve = waiting.queue.step(online, provisional)
    assertEquals(Pass.PC, improve.ticket!!.pass)
    assertNotEquals(start.ticket.key, improve.ticket.key)
    val final = improve.queue.complete(improve.ticket, provisional, online, pc)
    val actual = final.document!!.recordings.single()
    assertEquals(audio.copy(versions = listOf(local, pc), currentVersion = pc.id), actual)
    assertFalse(final.compare)
    final.document.validate()
    val updated = source.copy(document = final.document)
    assertNull(final.queue.complete(improve.ticket, updated, online, pc).document)
    assertEquals(Action.DONE, final.queue.restart().step(online, updated).action)
    assertNull(improve.queue.complete(start.ticket, provisional, online, local).document)
  }

  @Test fun failureOrCancellationOfTheFuturePcPassLeavesLocalReadableAndRetryIsExplicit() {
    val start = queue(both).step(offline)
    val ready = start.queue.complete(start.ticket!!, source, offline, local)
    val provisional = source.copy(document = ready.document!!)
    val keys = ready.queue.jobs.keys
    val cancelled = ready.queue.cancel(keys)
    assertEquals(Action.CANCELLED, cancelled.restart().step(online, provisional).action)
    val improve = ready.queue.step(online, provisional)
    val failed = improve.queue.report(improve.ticket!!, Outcome.FAILED)
    assertEquals(Action.ERROR, failed.restart().step(online, provisional).action)
    assertEquals(local, provisional.document.recordings.single().versions.single())
    val retry = failed.retryErrors(keys).step(online, provisional)
    assertEquals(Pass.PC, retry.ticket!!.pass)
    assertEquals(improve.ticket.key, retry.ticket.key)
    assertEquals(retry.queue, retry.queue.report(improve.ticket, Outcome.FAILED))
    assertEquals(cancelled, cancelled.retryErrors(keys))
    assertNull(improve.queue.cancel(keys).complete(improve.ticket, provisional, online, pc).document)
  }

  @Test fun correctedOrExplicitlyChosenVersionStaysCurrentWithPcAvailableForComparison() {
    val start = queue(both).step(offline)
    val ready = start.queue.complete(start.ticket!!, source, offline, local)
    val original = ready.document!!.recordings.single()
    val provisional = source.copy(document = ready.document)
    val improve = ready.queue.step(online, provisional)
    val another = local.copy(id = "preferred")
    for (changed in listOf(provisional.copy(protectCurrent = true),
      withAudio(original.copy(versions = listOf(local.copy(text = "Manual")))),
      withAudio(original.copy(versions = listOf(local.copy(anchors = emptyList())))),
      withAudio(original.copy(versions = listOf(local, another), currentVersion = another.id)))) {
      val result = improve.queue.complete(improve.ticket!!, changed, online, pc)
      val before = changed.document.recordings.single()
      assertEquals(before.copy(versions = before.versions + pc), result.document!!.recordings.single())
      assertTrue(result.compare)
    }
    assertNull(improve.queue.complete(improve.ticket!!, source, online, pc).document)
  }

  @Test fun lostAcceptanceOrCrashReconcilesBeforeAnyRetryAndOnlyMissingCanRestart() {
    val start = queue(both).step()
    val lost = start.queue.report(start.ticket!!, Outcome.UNKNOWN)
    for (uncertain in listOf(lost, start.queue.restart(), lost.restart())) {
      assertEquals(Action.WAIT_PC, uncertain.step(offline).action)
      val check = uncertain.step()
      assertEquals(Action.RECONCILE, check.action)
      assertEquals(start.ticket.key, check.ticket!!.key)
      assertEquals(Action.IN_PROGRESS, check.queue.step().action)
      val existing = check.queue.report(check.ticket, Outcome.ACCEPTED)
      assertEquals(Action.IN_PROGRESS, existing.step().action)
      assertEquals(existing, existing.report(check.ticket, Outcome.MISSING))
      assertNotNull(existing.complete(check.ticket, source, online, pc).document)
      val retry = check.queue.report(check.ticket, Outcome.MISSING).step()
      assertEquals(Action.START, retry.action)
      assertEquals(start.ticket.key, retry.ticket!!.key)
      assertNull(retry.queue.complete(start.ticket, source, online, pc).document)
    }
    val localStart = queue(both).step(offline)
    val check = localStart.queue.restart().step(online)
    assertEquals(Action.RECONCILE, check.action)
    assertEquals(localStart.ticket!!.key, check.ticket!!.key)
  }

  @Test fun unauthorizedStaleOrDeletedSourcesCannotLaunchOrAdoptWhileRenamingIsSafe() {
    val queued = queue()
    val start = queued.step()
    val invalid = listOf(
      source.copy(authorized = false),
      source.copy(document = doc.copy(info = NoteInfo("other"))),
      source.copy(document = doc.copy(recordings = emptyList())),
      source.copy(document = doc.copy(revision = 1)),
      source.copy(editRevision = "trim-map-2"),
      withAudio(audio.copy(parts = audio.parts.reversed())),
      withAudio(audio.copy(parts = listOf(first.copy(durationMs = 300), second))),
      withAudio(audio.copy(parts = listOf(first.copy(asset = second.asset), second))),
      withAudio(audio.copy(parts = listOf(first.copy(id = "changed"), second))),
    )
    for (input in invalid) {
      assertEquals(Action.CANCELLED, queued.step(online, input).action)
      assertNull(start.queue.complete(start.ticket!!, input, online, pc).document)
    }
    for (conditions in listOf(online.copy(owner = owner.copy(accountId = "other")),
      online.copy(owner = owner.copy(deviceId = "phone")), online.copy(migrating = true),
      online.copy(pc = PcAvailability.REVOKED))) {
      assertNull(queued.step(conditions).ticket)
      assertNull(start.queue.complete(start.ticket!!, source, conditions, pc).document)
    }
    val renamed = source.copy(document = doc.copy(info = doc.info.copy(title = "New", folderId = "archive"),
      revision = 10, recordings = listOf(audio.copy(title = "Lecture"))))
    val update = start.queue.complete(start.ticket!!, renamed, online, pc).document!!
    assertEquals(renamed.document.info, update.info)
    assertEquals("Lecture", update.recordings.single().title)
  }

  @Test fun invalidAnchorsOrDuplicateIdsNeverEnterTheDocument() {
    val start = queue().step()
    for (bad in listOf(pc.copy(id = audio.id),
      pc.copy(anchors = listOf(TextAnchor(0, 1, AudioAnchor("part2", 1001)))),
      pc.copy(anchors = listOf(TextAnchor(0, 8, AudioAnchor("part1", 5)))))) {
      val result = start.queue.complete(start.ticket!!, source, online, bad)
      assertNull(result.document)
      assertEquals(Action.ERROR, result.queue.step().action)
    }
  }

  @Test fun replayAfterPublishingBeforeAcknowledgementDoesNotAppendOrSwitchASecondTime() {
    val start = queue(both).step(offline)
    val ready = start.queue.complete(start.ticket!!, source, offline, local)
    val saved = source.copy(document = ready.document!!.copy(revision = 3))
    val check = start.queue.restart().step(offline, saved)
    val recovered = check.queue.complete(check.ticket!!, saved, offline, local)
    assertNull(recovered.document)
    assertEquals(Action.WAIT_PC, recovered.queue.step(offline, saved).action)
    val improve = recovered.queue.step(online, saved)
    val finished = improve.queue.complete(improve.ticket!!, saved, online, pc)
    assertEquals(pc.id, finished.document!!.recordings.single().currentVersion)
    val collision = check.queue.complete(check.ticket, saved, offline, local.copy(text = "Other"))
    assertNull(collision.document)
    assertTrue(collision.queue.jobs.values.single().failed)
  }

  @Test fun revocationWhileAcceptanceIsUnknownNeverAllowsBlindRetry() {
    val start = queue().step()
    val lost = start.queue.report(start.ticket!!, Outcome.UNKNOWN)
    for (pending in listOf(start.queue, lost, lost.step().queue)) {
      val denied = pending.step(online.copy(pc = PcAvailability.REVOKED))
      assertEquals(Action.ERROR, denied.action)
      assertNull(denied.queue.complete(start.ticket, source, online, pc).document)
      val resumed = denied.queue.retryErrors(denied.queue.jobs.keys).step()
      assertEquals(Action.RECONCILE, resumed.action)
      assertEquals(start.ticket.key, resumed.ticket!!.key)
    }
  }

  @Test fun cancellingJustTheUpcomingPcPassDoesNotDiscardLocalWork() {
    val start = queue(both).step(offline)
    val localOnly = start.queue.cancelPc(start.queue.jobs.keys)
    val finished = localOnly.complete(start.ticket!!, source, online, local)
    val saved = source.copy(document = finished.document!!)
    assertEquals(local.id, saved.document.recordings.single().currentVersion)
    assertEquals(Action.CANCELLED, finished.queue.restart().step(online, saved).action)
    assertEquals(Phase.DONE, finished.queue.jobs.values.single().local)
  }

  @Test fun disallowReconciliationWhenATranscriptWasExplicitlyCleared() {
    val first = queue().step()
    val done = first.queue.complete(first.ticket!!, source, online, pc)
    assertNotNull(done.document)
    val noLongerWanted = source.copy(document = doc.copy(revision = 4), protectCurrent = true)
    val recovery = first.queue.restart()
    assertEquals(Action.CANCELLED, recovery.step(online, noLongerWanted).action)
    val checking = recovery.step(online, source)
    val stale = checking.queue.complete(checking.ticket!!, noLongerWanted, online, pc)
    assertNull(stale.document)
    assertTrue(stale.queue.jobs.values.single().cancelled)
  }

  @Test fun pcOnlyUpgradeCannotBroadenAnExistingChargingRestriction() {
    val original = queue(order.copy(paired = false, local = LocalMode.CHARGING))
    val upgrade = both.copy(origin = Origin.IMPROVE_ON_PC, operationId = "upgrade")
    val batch = original.confirm("upgrade", listOf(upgrade.prepare(source)!!), listOf(source))
    val saved = batch.queue.restart()
    assertEquals(Action.WAIT_DEVICE, saved.step(offline).action)
    assertEquals(Pass.PC, saved.step(online).ticket!!.pass)
    assertEquals(Pass.LOCAL, saved.step(offline.copy(charging = true)).ticket!!.pass)
  }

  @Test fun acceptedBeforeRepeatedResultDoesNotAppendAnAlreadyPublishedVersion() {
    val sent = queue().step(online)
    val done = sent.queue.complete(sent.ticket!!, source, online, pc)
    val published = source.copy(document = done.document!!.copy(revision = 3))
    val checking = sent.queue.restart().step(online, published)
    val running = checking.queue.report(checking.ticket!!, Outcome.ACCEPTED)
    val replay = running.complete(checking.ticket, published, online, pc)
    assertNull(replay.document)
    assertEquals(Action.DONE, replay.queue.step(online, published).action)
  }

  @Test fun definitiveMissingPcRestoresLocalOptionAndPausedCheckpoints() {
    fun recover(ready: TranscriptionQueue): Decision {
      val first = ready.step(online)
      val uncertain = first.queue.report(first.ticket!!, Outcome.UNKNOWN)
      val checking = uncertain.step(online)
      return checking.queue.report(checking.ticket!!, Outcome.MISSING).restart().step(offline)
    }
    val startLocal = recover(queue(both))
    assertEquals(Action.START, startLocal.action)
    assertEquals(Pass.LOCAL, startLocal.ticket!!.pass)
    val pause = startLocal.queue.step(offline.copy(localAllowed = false))
    val paused = pause.queue.report(pause.ticket!!, Outcome.PAUSED)
    assertEquals(Action.RESUME, recover(paused).action)
  }

  @Test fun localReceiptHasTheSameSelectionSemanticsAsUninterruptedCompletion() {
    val first = queue(both).step(offline)
    val done = first.queue.complete(first.ticket!!, source, offline, local)
    val published = source.copy(document = done.document!!.copy(revision = 3),
      validResults = mapOf(first.ticket.key to local.id))
    for (chosen in listOf(false, true)) {
      val saved = published.copy(protectCurrent = chosen)
      val plan = first.queue.restart().step(online, saved)
      val result = plan.queue.complete(plan.ticket!!, saved, online, pc)
      assertEquals(chosen, result.compare)
      assertEquals(if (chosen) local.id else pc.id, result.document!!.recordings.single().currentVersion)
    }
  }

  @Test fun explicitRequestDoesNotCountDeletedResultsAsAvailable() {
    val start = queue().step(online)
    val done = start.queue.complete(start.ticket!!, source, online, pc)
    val deleted = source.copy(document = doc.copy(revision = 4))
    val request = order.copy(origin = Origin.TRANSCRIBE_ALL, operationId = "again").prepare(deleted)!!
    val batch = done.queue.confirm("again", listOf(request), listOf(deleted))
    assertEquals(0, batch.available)
    assertEquals(1, batch.added)
    val retry = batch.queue.step(online, deleted)
    assertEquals(Action.START, retry.action)
    assertNotEquals(start.ticket, retry.ticket)
    assertNull(retry.queue.complete(start.ticket, deleted, online, pc).document)
  }
}
