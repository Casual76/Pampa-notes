package dev.pampa.pampanotes.core.quaderno.transcription

import dev.pampa.pampanotes.core.quaderno.model.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class TranscriptionBatchTest {
  private val owner = TranscriptionOwner("account", "tablet")
  private val order = TranscriptionOrder(owner, "transaction", Origin.TRANSCRIBE_ALL, paired = true,
    options = mapOf("language" to "it", "style" to "faithful"))
  private val part = RecordingPart("part", Asset("a".repeat(64), 100, "audio/mp4"), 2_000)
  private val recording = Recording("session", parts = listOf(part))
  private val doc = NotebookDocument(NoteInfo("note"), revision = 1, recordings = listOf(recording))
  private val source = TranscriptionSource(doc, recording.id, authorized = true)
  private val online = Conditions(owner, PcAvailability.ONLINE)
  private val queue = TranscriptionQueue(owner)

  private fun other(id: String) = source.copy(document = doc.copy(info = NoteInfo("note$id"),
    recordings = listOf(recording.copy(id = id, parts = listOf(part.copy(id = "part$id"))))), recordingId = id)

  @Test fun pcKeyDependsOnAccountOrderedAudioEffectiveOptionsAndExplicitRedoOnly() {
    fun key(request: TranscriptionOrder = order, input: TranscriptionSource = source) =
      request.prepare(input)!!.key(Pass.PC)
    val shared = key()
    assertEquals("e2d16ed19c62c468b70f7ceabda46900d591e68e14c715ff8911ff9bd6616ed9", shared)
    val notes = order.copy(owner = owner.copy(deviceId = "phone"), origin = Origin.NOTES_RECORDING,
      operationId = "other", local = LocalMode.CHARGING, options = order.options.entries.reversed().associate { it.toPair() })
    assertEquals(shared, key(notes, source.copy(document = doc.copy(info = NoteInfo("elsewhere"), revision = 5))))
    assertEquals(shared, key(order.copy(origin = Origin.IMPROVE_ON_PC, pc = false)))
    assertNotEquals(shared, order.prepare(source)!!.key(Pass.LOCAL))
    assertNotEquals(shared, key(order.copy(owner = owner.copy(accountId = "other"))))
    assertNotEquals(shared, key(order.copy(options = order.options + ("language" to "en"))))
    assertNotEquals(shared, key(input = source.copy(editRevision = "trim")))
    assertNotEquals(shared, key(input = other("second")))
    val redo = order.copy(origin = Origin.REDO)
    assertNotEquals(shared, key(redo))
    assertNotEquals(key(redo), key(redo.copy(operationId = "redo2")))
    assertEquals(key(redo), key(redo))
    assertNotEquals(key(order.copy(options = mapOf("a=b" to "c"))),
      key(order.copy(options = mapOf("a" to "b=c"))))
  }

  @Test fun equivalentReceiptArrivingAfterConfirmationSupersedesWaitingOrRunningWork() {
    val both = order.copy(local = LocalMode.ALWAYS)
    val pending = both.prepare(source)!!
    val queued = queue.confirm(order.operationId, listOf(pending), listOf(source)).queue
    val ready = RecordingVersion("ready", "Text", "desktop")
    val audio = recording.copy(versions = listOf(ready), currentVersion = ready.id)
    val replica = source.copy(document = doc.copy(recordings = listOf(audio)),
      validResults = mapOf(pending.key(Pass.PC) to ready.id))
    val key = pending.requestKey
    val offline = online.copy(pc = PcAvailability.OFFLINE, localAvailable = true)
    assertEquals(Action.DONE, queued.next(key, replica, offline).action)
    val running = queued.next(key, source, offline)
    val ignored = running.queue.complete(running.ticket!!, replica, offline, ready.copy(id = "local"))
    assertNull(ignored.document)
    assertEquals(Action.DONE, ignored.queue.next(key, replica, online).action)
    val confirmed = queued.confirm(order.operationId, listOf(pending), listOf(replica))
    assertEquals(1, confirmed.available)
    assertTrue(confirmed.queue.jobs.getValue(key).finished)
    val opening = queued.next(key, source, online.copy(launch = Launch.NEEDS_OPEN, notifications = true))
    assertFalse(opening.queue.next(key, replica, online).queue.openRequested)
    val provisional = replica.copy(validResults = mapOf(pending.key(Pass.LOCAL) to ready.id))
    assertEquals(Action.WAIT_PC, queued.next(key, provisional, offline).action)
    val missing = replica.copy(validResults = mapOf(pending.key(Pass.PC) to "absent"))
    assertEquals(Action.START, queued.next(key, missing, online).action)
  }

  @Test fun tabletAndPhoneShareTheCompanionKeyButCannotSettleEachOthersLocalTickets() {
    fun start(order: TranscriptionOrder): Decision {
      val intent = order.prepare(source)!!
      return TranscriptionQueue(order.owner).confirm(order.operationId, listOf(intent), listOf(source))
        .queue.next(intent.requestKey, source, online.copy(owner = order.owner))
    }
    val tablet = start(order)
    val phone = start(order.copy(owner = owner.copy(deviceId = "phone")))
    assertEquals(tablet.ticket!!.key, phone.ticket!!.key)
    assertEquals(tablet.queue, tablet.queue.report(phone.ticket, Outcome.FAILED))
    assertNull(tablet.queue.complete(phone.ticket, source, online, RecordingVersion("v", "Test", "pc")).document)
  }

  @Test fun batchCountsExistingWorkValidPassesAndMissingMediaWithoutRepeatingLocalOnAnotherDevice() {
    val first = order.prepare(source)!!
    val queued = queue.confirm("transaction", listOf(first), listOf(source)).queue
    val absent = other("absent").copy(media = Media.MISSING)
    val new = other("new")
    val local = RecordingVersion("local", "First", "small")
    fun ready(id: String, pass: Pass): TranscriptionSource {
      val other = other(id)
      val version = local.copy(id = "v$id")
      val audio = other.document.recordings.single().copy(versions = listOf(version), currentVersion = version.id)
      return other.copy(document = other.document.copy(recordings = listOf(audio)),
        validResults = mapOf(order.prepare(other)!!.key(pass) to version.id))
    }
    val complete = ready("complete", Pass.PC)
    val provisional = ready("provisional", Pass.LOCAL)
    val inputs = listOf(source, absent, new, complete, provisional, other("locked").copy(authorized = false))
    val all = order.copy(local = LocalMode.ALWAYS)
    val pending = inputs.mapNotNull(all::prepare)
    val batch = queued.confirm("transaction", pending + first, inputs)
    assertEquals(2, batch.added)
    assertEquals(1, batch.available)
    assertEquals(1, batch.inProgress)
    assertEquals(1, batch.waitingMedia)
    assertEquals(4, batch.queue.jobs.size)
    val offline = online.copy(pc = PcAvailability.OFFLINE, localAvailable = true)
    fun key(input: TranscriptionSource) = all.prepare(input)!!.requestKey
    assertEquals(Action.WAIT_PC, batch.queue.next(key(provisional), provisional, offline).action)
    assertEquals(Pass.PC, batch.queue.next(key(provisional), provisional, online).ticket!!.pass)
    assertEquals(Action.WAIT_MEDIA, batch.queue.next(key(absent), absent, online).action)
    assertEquals(Action.START, batch.queue.next(key(absent), absent.copy(media = Media.READY), online).action)
    val broken = batch.queue.next(key(new), new.copy(media = Media.DAMAGED), online)
    assertEquals(Action.ERROR, broken.action)
    assertEquals(Action.ERROR, broken.queue.next(key(new), new, online).action)
    val retried = broken.queue.retryErrors(batch.queue.jobs.keys)
    assertEquals(Action.START, retried.next(key(new), new, online).action)
    assertEquals(Action.WAIT_MEDIA, retried.next(key(absent), absent, online).action)
    assertEquals(Action.CANCELLED, retried.cancel(batch.queue.jobs.keys).next(key(new), new, online).action)
  }

  @Test fun oneOpeningRequestForTheWholeQueuePersistsUntilStartAndNoPermissionSimplyDefers() {
    val another = other("another")
    val inputs = listOf(source, another)
    val pending = inputs.mapNotNull(order::prepare)
    val confirmed = queue.confirm(order.operationId, pending, inputs).queue
    val restricted = online.copy(launch = Launch.NEEDS_OPEN, notifications = true)
    val a = pending.first().requestKey
    val b = pending.last().requestKey
    assertEquals(Action.DEFER, confirmed.next(a, source, restricted.copy(notifications = false)).action)
    assertEquals(Action.DEFER, confirmed.next(a, source, online.copy(launch = Launch.DEFER)).action)
    assertEquals(Action.DEFER, confirmed.next(a, source, online.copy(migrating = true)).action)
    val opening = confirmed.next(a, source, restricted)
    assertEquals(Action.REQUEST_OPEN, opening.action)
    assertTrue(opening.queue.openRequested)
    val recovered = Json.decodeFromString<TranscriptionQueue>(Json.encodeToString(opening.queue))
    assertEquals(Action.DEFER, recovered.next(b, another, restricted).action)
    assertEquals(Action.DEFER, recovered.next(a, source, restricted).action)
    val start = recovered.next(a, source, online)
    assertEquals(Action.START, start.action)
    assertFalse(start.queue.openRequested)
    assertFalse(recovered.cancel(recovered.jobs.keys).openRequested)
  }

  @Test fun aLaterExplicitPcUpgradeCanAttachToLocalOnlyWithoutDoingLocalAgain() {
    val localOnly = order.copy(paired = false, local = LocalMode.ALWAYS)
    val local = localOnly.prepare(source)!!
    val confirmed = queue.confirm(order.operationId, listOf(local), listOf(source)).queue
    val start = confirmed.next(local.requestKey, source, online.copy(localAvailable = true))
    val done = start.queue.complete(start.ticket!!, source, online, RecordingVersion("v", "Text", "small"))
    val updated = source.copy(document = done.document!!.copy(revision = 2))
    val improve = order.copy(origin = Origin.IMPROVE_ON_PC, operationId = "upgrade", pc = false)
    val work = improve.prepare(updated)!!
    val upgrade = done.queue.confirm("upgrade", listOf(work), listOf(updated))
    assertEquals(1, upgrade.added)
    assertEquals(1, upgrade.queue.jobs.size)
    val pc = upgrade.queue.next(work.requestKey, updated, online)
    assertEquals(Pass.PC, pc.ticket!!.pass)
    assertEquals(work.key(Pass.PC), pc.ticket.key)
    val replay = pc.queue.confirm(order.operationId, listOf(local), listOf(source))
    assertEquals(pc.queue, replay.queue)
  }

  @Test fun retryAndCancelAreScopedToTheBatchAndDoNotCountFailuresAsRunning() {
    val outside = order.prepare(source)!!
    val previous = queue.confirm(order.operationId, listOf(outside), listOf(source)).queue
    val items = listOf(other("error"), other("cancelled"), other("inflight"))
    val pending = items.mapNotNull(order::prepare)
    val batch = previous.confirm(order.operationId, pending, items)
    val failure = batch.queue.next(pending.first().requestKey, items.first(), online)
    val changed = failure.queue.report(failure.ticket!!, Outcome.FAILED)
      .cancel(setOf(pending[1].requestKey))
    val replay = changed.confirm(order.operationId, pending, items)
    assertEquals(1, replay.inProgress)
    assertEquals(1, replay.failed)
    assertEquals(1, replay.cancelled)
    assertEquals(0, replay.added)
    assertEquals(batch.queue.jobs.getValue(outside.requestKey),
      replay.queue.cancel(replay.requests.keys).jobs.getValue(outside.requestKey))
    val retry = replay.queue.retryErrors(replay.requests.keys)
    assertEquals(Action.START, retry.next(pending.first().requestKey, items.first(), online).action)
    assertEquals(Action.CANCELLED, retry.next(pending[1].requestKey, items[1], online).action)
  }
}
