package dev.pampa.pampanotes.core.quaderno.replica

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.StaleRevision
import dev.pampa.pampanotes.core.quaderno.transfer.*
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReplicaExchangeTest {
  @get:Rule val folder = TemporaryFolder()
  private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
  private val scope = ReplicaScope(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 1)
  private val id = scope.note.toString()
  private val first = NotebookDocument(info = NoteInfo(id = id, title = "Lezione"),
    pages = listOf(NotePage(text = PageText("Piano di rifrazione"))))
  private val tablet by lazy { folder.newFolder() }
  private val phone by lazy { folder.newFolder() }
  private fun library(device: File) = NotebookStore(File(device, "notes"))
  private fun saved(device: File) = library(device).load(id)
  private fun exchange(
    device: File, access: (ReplicaAddress) -> ReplicaAccess = { ReplicaAccess.ORDINARY },
    allowed: (NoteInfo) -> Boolean = { true }, fault: (ReplicaStep) -> Unit = {},
  ) = ReplicaExchange(library(device), File(device, "exchange"), scope, key, access, allowed, fault)

  private fun packet(device: File, address: ReplicaAddress, full: Boolean = false): ByteArray =
    ByteArrayOutputStream().also { exchange(device).write(address, it, full) }.toByteArray()

  private fun deliver(from: File, to: File, full: Boolean = false): ReplicaAddress {
    val address = requireNotNull(exchange(from).outgoing())
    val content = packet(from, address, full)
    val result = exchange(to).receive(address, content.inputStream(), full)
    assertTrue(result is ReplicaResult.Applied)
    exchange(from).accepted(address)
    return address
  }

  private fun rename(device: File, title: String): NotebookDocument {
    val local = saved(device)
    return library(device).save(local.copy(info = local.info.copy(title = title)))
  }

  private fun draw(device: File, x: Float) {
    val local = saved(device)
    val page = local.pages.single()
    val stroke = PenStroke(points = InkPoints.Builder().apply { add(x, 500f, 0) }.build())
    library(device).save(local.copy(pages = listOf(page.copy(strokes = page.strokes + stroke))))
  }

  @Test fun divergingDevicesConvergeWithoutEchoEvenWhenLocalCountersDiffer() {
    library(tablet).save(first)
    val root = deliver(tablet, phone)
    assertNull(root.parent)
    assertNull(exchange(phone).outgoing())
    rename(phone, "Ottica")
    draw(phone, 310f)
    draw(tablet, 320f)
    val next = deliver(phone, tablet)
    assertEquals(root.generation, next.parent)
    val merged = saved(tablet)
    assertEquals("Ottica", merged.info.title)
    assertEquals(setOf(310f, 320f), merged.pages.single().strokes.map { it.points.x(0) }.toSet())
    assertEquals(next.generation, deliver(tablet, phone).parent)
    assertEquals(merged.pages, saved(phone).pages)
    assertNull(exchange(phone).outgoing())
    assertNull(exchange(tablet).outgoing())
    assertNull(exchange(phone).recover())
  }

  @Test fun eachCallDecodesEverySealedGenerationAtMostOnceAndRechecksBetweenCalls() {
    library(tablet).save(first)
    deliver(tablet, phone)
    draw(tablet, 291f)
    val endpoint = exchange(tablet)
    val address = endpoint.outgoing()!!
    assertEquals(1L, endpoint.decodedSnapshots)
    endpoint.write(address, ByteArrayOutputStream())
    assertEquals(3L, endpoint.decodedSnapshots)
    endpoint.accepted(address)
    assertEquals(5L, endpoint.decodedSnapshots)
    val sealed = File(tablet, "exchange").listFiles()!!.single()
    sealed.appendBytes(byteArrayOf(123))
    assertThrows(Exception::class.java) { endpoint.outgoing() }
  }

  @Test fun changesAtOppositeEndsOfAParagraphKeepBothCorrectionsWhenThePaperGrows() {
    val page = first.pages.single()
    library(tablet).save(first)
    deliver(tablet, phone)
    val a = saved(phone)
    library(phone).save(a.copy(pages = listOf(page.copy(text = PageText("Campo di rifrazione"), height = 3000f))))
    val b = saved(tablet)
    library(tablet).save(b.copy(pages = listOf(page.copy(text = PageText("Piano di incidenza")))))
    deliver(phone, tablet)
    deliver(tablet, phone)
    val merged = saved(tablet).pages.single()
    assertEquals("Campo di incidenza", merged.text.value)
    assertEquals(3000f, merged.height)
    assertEquals(merged, saved(phone).pages.single())
  }

  @Test fun inkAndTypingConvergeBeforeThePrivateMediaAndOldTranscriptArrive() {
    val blob = folder.newFile().apply { writeBytes(ByteArray(1024 * 1024 + 572) { (it * 73).toByte() }) }
    val audio = Asset(NotebookArchive.sha256(blob), blob.length(), "audio/wav")
    val part = RecordingPart(asset = audio, durationMs = 3200)
    val old = RecordingVersion(text = "Versione precedente", model = "Locale")
    val active = RecordingVersion(text = "Appunti", model = "PC",
      anchors = listOf(TextAnchor(0, 7, AudioAnchor(part.id, 1000))),
      voices = listOf(VoiceSpan(0, 7, part.id, "Voce 1")))
    val voice = Recording(parts = listOf(part), versions = listOf(old, active), currentVersion = active.id)
    library(tablet).save(first.copy(recordings = listOf(voice)), mapOf(audio.sha256 to blob))
    val generation = exchange(tablet).outgoing()!!
    val content = packet(tablet, generation)
    assertTrue(content.size < 10_000)
    exchange(phone).receive(generation, content.inputStream())
    exchange(tablet).accepted(generation)
    assertEquals(setOf(audio.sha256), saved(phone).missingMedia)
    val remote = saved(phone).recordings.single()
    assertEquals(listOf(active), remote.versions)
    assertEquals(old.id, remote.deferred.single().id)
    draw(phone, 215f)
    val tabletPage = saved(tablet).pages.single().copy(text = PageText("Legge della rifrazione"))
    library(tablet).save(saved(tablet).copy(pages = listOf(tabletPage)))
    deliver(phone, tablet)
    assertEquals(voice, saved(tablet).recordings.single())
    deliver(tablet, phone)
    val merged = saved(phone)
    assertEquals(tabletPage.text, merged.pages.single().text)
    assertEquals(215f, merged.pages.single().strokes.single().points.x(0))
    assertEquals(setOf(audio.sha256), merged.missingMedia)
    val sender = PrivateMediaSender(library(tablet), folder.newFolder(), 4L shl 20)
    val receiver = PrivateMediaReceiver(folder.newFolder(), 4L shl 20)
    val version = MediaVersion(newId(), newId(), audio.bytes, audio.sha256)
    sender.prepare(scope.account.toString(), id, saved(tablet).revision, version) { true }.use { source ->
      val route = source.source(PrivateRoute.LAN, false) { true }
      val arrived = receiver.receive(source.manifest, listOf(route)) as MediaReceipt.Available
      library(phone).attachReplicaMedia(id, audio, arrived.file)
    }
    assertTrue(saved(phone).missingMedia.isEmpty())
    assertNull(exchange(phone).outgoing())
    library(phone).verifyAsset(id, audio)
    rename(phone, "Svolgimento")
    deliver(phone, tablet)
    assertEquals(voice, saved(tablet).recordings.single())
    library(tablet).verifyAsset(id, audio)
  }

  @Test fun concurrentTrashAndAnnotationRequireAnExplicitChoiceAndAnOldPacketCannotRestoreTheNote() {
    library(tablet).save(first)
    val initial = exchange(tablet).outgoing()!!
    val initialBytes = packet(tablet, initial)
    exchange(phone).receive(initial, initialBytes.inputStream())
    exchange(tablet).accepted(initial)
    draw(phone, 450f)
    val current = saved(tablet)
    library(tablet).save(current.copy(info = current.info.copy(trashedAt = 555L)))
    val removed = exchange(tablet).outgoing()!!
    val conflict = exchange(phone).receive(removed, packet(tablet, removed).inputStream()) as ReplicaResult.Conflict
    assertEquals(1, conflict.local.pages.single().strokes.size)
    assertEquals(555L, conflict.remote.info.trashedAt)
    assertTrue(conflict.wholeDocument)
    assertThrows(IllegalArgumentException::class.java) { exchange(phone).resolve(conflict, keepLocal = false) }
    assertTrue(exchange(phone).resolve(conflict, keepLocal = false, wholeDocument = true) is ReplicaResult.Applied)
    assertNull(exchange(phone).outgoing())
    assertTrue(exchange(phone).receive(initial, initialBytes.inputStream()) is ReplicaResult.NeedParent)
    assertEquals(555L, saved(phone).info.trashedAt)
    assertTrue(library(phone).search("rifrazione").isEmpty())
  }

  @Test fun reapplyingTheSameGenerationAfterReceiptLossNeverDuplicatesOrOverwritesLocalWork() {
    library(tablet).save(first)
    val address = exchange(tablet).outgoing()!!
    val bytes = packet(tablet, address)
    assertTrue(exchange(phone).receive(address, bytes.inputStream()) is ReplicaResult.Applied)
    val local = rename(phone, "Telefono")
    val repeated = exchange(phone).receive(address, packet(tablet, address).inputStream())
    assertTrue(repeated is ReplicaResult.Seen)
    assertEquals(local, saved(phone))
    assertEquals(address, exchange(tablet).outgoing())
    rename(tablet, "Dopo l'invio")
    assertThrows(StaleRevision::class.java) { packet(tablet, address) }
    exchange(tablet).accepted(address)
    exchange(tablet).accepted(address)
    assertEquals(address.generation, exchange(tablet).outgoing()!!.parent)
  }

  @Test fun stoppedBeforeAndAfterPublicationPreservesExactlyOneCopyAndTheLaterEdits() {
    library(tablet).save(first)
    val address = exchange(tablet).outgoing()!!
    val bytes = packet(tablet, address)
    for (point in ReplicaStep.entries) {
      val other = folder.newFolder()
      val interrupted = exchange(other, fault = { if (it == point) throw IOException("stop") })
      assertThrows(IOException::class.java) { interrupted.receive(address, bytes.inputStream()) }
      if (point != ReplicaStep.WRITTEN) {
        assertTrue(library(other).list().isEmpty())
      } else {
        assertEquals(1L, saved(other).revision)
        rename(other, "Dopo")
      }
      val recovered = exchange(other).recover()
      if (point != ReplicaStep.WRITTEN) {
        assertTrue(recovered is ReplicaResult.Applied)
        assertEquals(1L, saved(other).revision)
      } else {
        assertTrue(recovered is ReplicaResult.Seen)
        assertEquals("Dopo", saved(other).info.title)
        assertEquals(2L, saved(other).revision)
      }
      assertNull(exchange(other).recover())
      assertEquals(1, library(other).list().size)
      assertTrue(exchange(other).receive(address, bytes.inputStream()) is ReplicaResult.Seen)
    }
  }

  @Test fun missingParentOrIncompleteStreamCannotMoveTheCursorOrResurrectAnOlderNote() {
    library(tablet).save(first)
    val parent = exchange(tablet).outgoing()!!
    val initial = packet(tablet, parent)
    exchange(tablet).accepted(parent)
    rename(tablet, "Più recente")
    val next = exchange(tablet).outgoing()!!
    val delta = packet(tablet, next)
    assertTrue(exchange(phone).receive(next, delta.inputStream()) is ReplicaResult.NeedParent)
    assertTrue(library(phone).list().isEmpty())
    assertTrue(exchange(phone).receive(parent, initial.inputStream()) is ReplicaResult.Applied)
    val before = saved(phone)
    for (broken in listOf(delta.copyOf(delta.size - 1), delta.clone().also { it[it.lastIndex]++ })) {
      assertTrue(runCatching { exchange(phone).receive(next, broken.inputStream()) }.isFailure)
      assertEquals(before, saved(phone))
      assertNull(exchange(phone).recover())
    }
    assertTrue(exchange(phone).receive(next, packet(tablet, next, true).inputStream(), true) is ReplicaResult.Applied)
    assertTrue(exchange(phone).receive(parent, initial.inputStream()) is ReplicaResult.NeedParent)
    assertEquals("Più recente", saved(phone).info.title)
  }

  @Test fun conflictRemainsRecoverableAndOnlyAnExplicitCurrentDecisionCanMovePastIt() {
    library(tablet).save(first)
    deliver(tablet, phone)
    rename(tablet, "Uno")
    rename(phone, "Due")
    val both = exchange(phone).outgoing()!!
    val address = exchange(tablet).outgoing()!!
    val raw = packet(tablet, address)
    val waiting = exchange(phone).receive(address, raw.inputStream()) as ReplicaResult.AwaitingReply
    assertEquals(both, waiting.address)
    exchange(phone).rejected(both)
    val conflict = exchange(phone).receive(address, raw.inputStream()) as ReplicaResult.Conflict
    exchange(tablet).accepted(address)
    assertEquals("Due", conflict.local.info.title)
    assertEquals("Uno", conflict.remote.info.title)
    assertEquals(conflict, exchange(phone).recover())
    assertThrows(IllegalStateException::class.java) { exchange(phone).outgoing() }
    val newer = rename(phone, "Tre")
    assertThrows(StaleRevision::class.java) { exchange(phone).resolve(conflict, keepLocal = false) }
    assertEquals(newer, saved(phone))
    val updated = exchange(phone).recover() as ReplicaResult.Conflict
    assertTrue(exchange(phone).resolve(updated, keepLocal = true) is ReplicaResult.Applied)
    assertNull(exchange(phone).recover())
    deliver(phone, tablet)
    assertEquals("Tre", saved(tablet).info.title)
    assertNull(exchange(tablet).outgoing())
  }

  @Test fun revisionRaceRetainsTheIncomingBranchAndDoesNotStealTheEditorsSave() {
    library(tablet).save(first)
    deliver(tablet, phone)
    draw(tablet, 200f)
    val address = exchange(tablet).outgoing()!!
    val raw = packet(tablet, address)
    val busy = exchange(phone, fault = { if (it == ReplicaStep.PREPARED) rename(phone, "Tardivo") })
    assertThrows(StaleRevision::class.java) { busy.receive(address, raw.inputStream()) }
    assertEquals("Tardivo", saved(phone).info.title)
    assertTrue(saved(phone).pages.single().strokes.isEmpty())
    assertTrue(exchange(phone).recover() is ReplicaResult.Applied)
    assertEquals("Tardivo", saved(phone).info.title)
    assertEquals(1, saved(phone).pages.single().strokes.size)
  }

  @Test fun choosingATitleCannotUndoAConcurrentRecordingOrItsOnlyMediaCopy() {
    val store = library(tablet)
    store.save(first)
    deliver(tablet, phone)
    val file = folder.newFile().apply { writeText("Only local copy") }
    val asset = Asset(NotebookArchive.sha256(file), file.length(), "audio/wav")
    val voice = Recording(parts = listOf(RecordingPart(asset = asset, durationMs = 1000)))
    val edited = rename(tablet, "Ottica")
    store.save(edited.copy(recordings = listOf(voice)), mapOf(asset.sha256 to file))
    file.delete()
    rename(phone, "Capitolo 2")
    val address = exchange(tablet).outgoing()!!
    val conflict = exchange(phone).receive(address, packet(tablet, address).inputStream()) as ReplicaResult.Conflict
    assertEquals(listOf("info/title"), conflict.paths)
    exchange(tablet).accepted(address)
    assertTrue(exchange(phone).resolve(conflict, keepLocal = true) is ReplicaResult.Applied)
    assertEquals(voice, saved(phone).recordings.single())
    assertEquals(asset.sha256, saved(phone).missingMedia.single())
    deliver(phone, tablet)
    assertEquals("Capitolo 2", saved(tablet).info.title)
    assertEquals(voice, saved(tablet).recordings.single())
    store.verifyAsset(id, asset)
  }

  @Test fun resolvingATitleAlsoKeepsNewlyDeliveredBodiesOfDeferredVersions() {
    val body = RecordingVersion(text = "Prima", model = "Locale")
    val other = RecordingVersion(text = "Seconda", model = "PC")
    val voice = Recording(parts = emptyList(), versions = listOf(body, other), currentVersion = other.id)
    val store = library(tablet)
    store.save(first.copy(recordings = listOf(voice)))
    deliver(tablet, phone)
    assertEquals(1, saved(phone).recordings.single().deferred.size)
    val a = rename(tablet, "A")
    store.save(a.copy(recordings = listOf(voice.copy(currentVersion = body.id, manuallySelected = true))))
    rename(phone, "B")
    val address = exchange(tablet).outgoing()!!
    val conflict = exchange(phone).receive(address, packet(tablet, address).inputStream()) as ReplicaResult.Conflict
    exchange(phone).resolve(conflict, keepLocal = true)
    val amended = saved(phone).recordings.single()
    assertEquals(body.id, amended.currentVersion)
    assertEquals(listOf(body, other), amended.versions)
    assertTrue(amended.deferred.isEmpty())
  }

  @Test fun revokingOnlyTheParentBeforeWritingLeavesTheLastGoodRevisionIntact() {
    library(tablet).save(first)
    val base = deliver(tablet, phone)
    val old = saved(phone)
    rename(tablet, "Da autorizzare")
    val child = exchange(tablet).outgoing()!!
    var stopped = false
    val endpoint = exchange(phone, access = {
      if (stopped && it == base) ReplicaAccess.REVOKED else ReplicaAccess.ORDINARY
    }, fault = { if (it == ReplicaStep.PREPARED) stopped = true })
    val bytes = packet(tablet, child)
    assertThrows(SecurityException::class.java) { endpoint.receive(child, bytes.inputStream()) }
    assertEquals(old, saved(phone))
    assertTrue(exchange(phone).recover() is ReplicaResult.Applied)
  }

  @Test fun anInvalidManualChoiceCannotOccupyThePendingSlotOnEitherDevice() {
    val asset = Asset("a".repeat(64), 100, "audio/wav")
    val orphan = Recording(parts = listOf(RecordingPart(asset = asset, durationMs = 1000)), manuallySelected = true)
    val impossible = first.copy(recordings = listOf(orphan), missingMedia = setOf(asset.sha256), revision = 1)
    val address = ReplicaAddress(scope.account, scope.collection, scope.note, UUID.randomUUID(), scope.epoch)
    assertThrows(IllegalArgumentException::class.java) {
      NotebookReplica.sendCompact(address, key, impossible, ByteArrayOutputStream()) { ReplicaAccess.ORDINARY }
    }
    assertNull(exchange(phone).recover())
  }

  @Test fun aMergedNoteTooLargeForOnePnBecomesARecoverableConflict() {
    val doc = first.copy(pages = listOf(NotePage(text = PageText("|"))))
    library(tablet).save(doc)
    deliver(tablet, phone)
    fun write(device: File, value: String) {
      val note = saved(device)
      library(device).save(note.copy(pages = listOf(note.pages.single().copy(text = PageText(value)))))
    }
    val count = 8 * 1024 * 1024
    write(tablet, "a".repeat(count) + "|")
    write(phone, "|" + "b".repeat(count))
    val address = exchange(tablet).outgoing()!!
    val result = exchange(phone).receive(address, packet(tablet, address).inputStream())
    assertTrue(result is ReplicaResult.Conflict)
    val reopened = exchange(phone).recover() as ReplicaResult.Conflict
    assertEquals(count + 1, reopened.local.pages.single().text.value.length)
    assertEquals(count + 1, reopened.remote.pages.single().text.value.length)
    assertEquals(count + 1, saved(phone).pages.single().text.value.length)
    assertTrue(reopened.wholeDocument)
    assertTrue(exchange(phone).resolve(reopened, keepLocal = false, wholeDocument = true) is ReplicaResult.Applied)
    assertEquals('a', saved(phone).pages.single().text.value.first())
    assertNull(exchange(phone).recover())
  }

  @Test fun protectedOrUnknownFoldersAreNeverSilentlyAdoptedAndARevokedDeviceCannotResume() {
    library(tablet).save(first.copy(info = first.info.copy(folderId = "scuola")))
    val address = exchange(tablet).outgoing()!!
    val bytes = packet(tablet, address)
    val blocked = exchange(phone, allowed = { it.folderId != "scuola" })
    assertThrows(SecurityException::class.java) { blocked.receive(address, bytes.inputStream()) }
    assertNull(exchange(phone).recover())
    for (access in ReplicaAccess.entries.filterNot { it == ReplicaAccess.ORDINARY }) {
      assertThrows(SecurityException::class.java) {
        exchange(phone, { access }).receive(address, bytes.inputStream())
      }
    }
    assertThrows(SecurityException::class.java) {
      exchange(phone).receive(address.copy(collection = UUID.randomUUID()), bytes.inputStream())
    }
    var authorized = true
    val changing = exchange(phone, allowed = { authorized }, fault = { if (it == ReplicaStep.PREPARED) authorized = false })
    assertThrows(SecurityException::class.java) { changing.receive(address, bytes.inputStream()) }
    assertTrue(library(phone).list().isEmpty())
    assertThrows(SecurityException::class.java) { exchange(phone, { ReplicaAccess.REVOKED }).recover() }
    assertTrue(exchange(phone).recover() is ReplicaResult.Applied)
  }

  @Test fun unauthenticatedOrOutOfScopeRepliesCannotAcknowledgeAQueuedUpload() {
    library(tablet).save(first)
    val pending = exchange(tablet).outgoing()!!
    val protected = exchange(tablet, allowed = { false })
    assertThrows(SecurityException::class.java) { protected.write(pending, ByteArrayOutputStream()) }
    assertThrows(SecurityException::class.java) { exchange(tablet, { ReplicaAccess.REVOKED }).accepted(pending) }
    assertThrows(Exception::class.java) { exchange(tablet).accepted(pending.copy(generation = UUID.randomUUID())) }
    assertEquals(pending, exchange(tablet).outgoing())
    exchange(tablet).rejected(pending)
    assertNotEquals(pending, exchange(tablet).outgoing())
  }

  @Test fun recordingInProgressDefersTheIncomingNoteWithoutCreatingAnotherRecordingOrAnOrder() {
    library(tablet).save(first)
    deliver(tablet, phone)
    rename(tablet, "Per casa")
    val address = exchange(tablet).outgoing()!!
    val local = saved(phone)
    val recording = library(phone).save(local.copy(draft = CaptureDraft()))
    val result = exchange(phone).receive(address, packet(tablet, address).inputStream())
    assertTrue(result is ReplicaResult.Recording)
    assertEquals(recording, saved(phone))
    assertTrue(exchange(phone).recover() is ReplicaResult.Recording)
    library(phone).save(recording.copy(draft = null))
    assertTrue(exchange(phone).recover() is ReplicaResult.Applied)
    assertEquals("Per casa", saved(phone).info.title)
  }
}
