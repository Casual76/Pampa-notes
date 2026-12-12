package dev.pampa.pampanotes.core.quaderno.replica

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.*
import dev.pampa.pampanotes.core.quaderno.transfer.*
import java.io.ByteArrayOutputStream
import java.util.UUID
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NotebookReplicaTest {
  @get:Rule val folder = TemporaryFolder()
  private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
  private val address = ReplicaAddress(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 1)
  private val permitted = { _: ReplicaAddress -> ReplicaAccess.ORDINARY }
  private val media = "Audio esclusivo fra dispositivi".repeat(4096).encodeToByteArray()
  private val voice by lazy { folder.newFile().also { it.writeBytes(media) } }
  private val asset by lazy { Asset(NotebookArchive.sha256(voice), voice.length(), "audio/wav") }

  private fun mixed(points: Int = 1): NotebookDocument {
    val part = RecordingPart(asset = asset, durationMs = 7000)
    val version = RecordingVersion(text = "Trascrizione attiva", model = "Locale")
    val old = RecordingVersion(text = "Superata", model = "Originario")
    val recording = Recording(parts = listOf(part), versions = listOf(version, old), currentVersion = version.id)
    val gesture = PenStroke(
      audio = AudioAnchor(part.id, 100, 1600),
      points = InkPoints.Builder(points).apply {
        repeat(points) { sample -> add(sample % 900f, sample / 100f, sample, .7f, .8f, -.3f) }
      }.build(),
    )
    val body = PageText("Appunti di laboratorio", spans = listOf(TextSpan(0, 7, TextStyle(bold = true))),
      anchors = listOf(TextAnchor(0, 7, AudioAnchor(part.id, 1000))))
    return NotebookDocument(info = NoteInfo(id = address.note.toString(), title = "Argomento riservato"),
      revision = 1, pages = listOf(NotePage(text = body, strokes = listOf(gesture))), recordings = listOf(recording))
  }

  private fun encode(document: NotebookDocument): ByteArray = ByteArrayOutputStream().let { sink ->
    NotebookReplica.send(address, key, document, sink, permitted)
    sink.toByteArray()
  }

  @Test fun encryptedNoteOpensOnAnotherClientBeforeItsAudioAndRemainsEditable() {
    val note = mixed()
    val sealed = encode(note)
    assertFalse(sealed.decodeToString().contains(note.info.title))
    assertFalse(sealed.decodeToString().contains(asset.sha256))
    assertFalse(sealed.decodeToString().contains(address.account.toString()))
    assertFalse(sealed.contentEquals(encode(note)))
    assertTrue(sealed.size < media.size / 10)
    assertTrue(voice.delete())
    val received = NotebookReplica.receive(address, key, sealed.inputStream(), permitted)
    assertEquals(note.pages, received.pages)
    assertEquals(note.info, received.info)
    assertEquals(setOf(asset.sha256), received.missingMedia)
    assertEquals(listOf("Trascrizione attiva"), received.recordings.single().versions.map { it.text })
    assertEquals(note.recordings.single().versions.last().id, received.recordings.single().deferred.single().id)
    val phone = folder.newFolder()
    val store = NotebookStore(phone)
    val copy = store.save(received.copy(revision = 0))
    val updated = store.save(copy.copy(info = copy.info.copy(title = "Su telefono")))
    assertEquals(updated, NotebookStore(phone).load(note.info.id))
    assertThrows(IllegalArgumentException::class.java) {
      store.export(listOf(note.info.id), folder.newFile(), audio = { _, _, _ -> error("no audio to project") })
    }

    val metadata = MediaVersion("audio", "one", asset.bytes, asset.sha256)
    val account = address.account.toString()
    val manifest = MediaManifest(account, metadata, media.size, listOf(asset.sha256))
    val receiver = PrivateMediaReceiver(folder.newFolder(), asset.bytes)
    val sender = ReplicaSource(account, metadata, PrivateRoute.LAN, false, { true }) { offset, length ->
      media.inputStream(offset.toInt(), length)
    }
    val complete = receiver.receive(manifest, listOf(sender)) as MediaReceipt.Available
    val current = store.attachReplicaMedia(note.info.id, asset, complete.file)
    assertTrue(current.missingMedia.isEmpty())
    assertEquals("Su telefono", current.info.title)
    assertEquals(note.pages, current.pages)
    assertEquals(current, store.attachReplicaMedia(note.info.id, asset, complete.file))
    assertThrows(IllegalArgumentException::class.java) {
      store.save(current.copy(missingMedia = setOf(asset.sha256)))
    }
    val out = ByteArrayOutputStream()
    store.copyAsset(note.info.id, asset, out)
    assertArrayEquals(media, out.toByteArray())
  }

  @Test fun mediaSizeDoesNotAffectTheNumberOfBytesReadFromAnySource() {
    val normal = mixed()
    val recording = normal.recordings.single()
    val huge = recording.parts.single().copy(asset = asset.copy(bytes = 32L shl 30))
    val other = normal.copy(recordings = listOf(recording.copy(parts = listOf(huge))))
    assertTrue(kotlin.math.abs(encode(normal).size - encode(other).size) < 32)
    assertTrue(NotebookReplica.receive(address, key, encode(other).inputStream(), permitted).missingMedia.contains(asset.sha256))
  }

  @Test fun wrongAccountRevisionOrKeyTruncationTamperingAndExtraBytesAllFailBeforeUse() {
    val note = mixed(55_000)
    val bytes = encode(note)
    assertTrue(bytes.size > 1_000_000)
    val saved = NotebookReplica.receive(address, key, bytes.inputStream(), permitted)
    assertEquals(note.pages, saved.pages)
    for (other in listOf(address.copy(account = UUID.randomUUID()), address.copy(note = UUID.randomUUID()),
      address.copy(collection = UUID.randomUUID()), address.copy(generation = UUID.randomUUID()),
      address.copy(epoch = 2), address.copy(parent = UUID.randomUUID()))) {
      assertThrows(Exception::class.java) { NotebookReplica.receive(other, key, bytes.inputStream(), permitted) }
    }
    val anotherKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    assertThrows(Exception::class.java) { NotebookReplica.receive(address, anotherKey, bytes.inputStream(), permitted) }
    for (sample in listOf(bytes.copyOf(0), bytes.copyOf(300_000), bytes.copyOf(bytes.size - 1), bytes + 0,
      bytes.clone().apply { this[lastIndex / 2] = (this[lastIndex / 2].toInt() xor 2).toByte() })) {
      assertThrows(Exception::class.java) { NotebookReplica.receive(address, key, sample.inputStream(), permitted) }
    }
  }

  @Test fun authorizationAppliesToEveryPacketAndTheFinalPublication() {
    val note = mixed(26_000)
    val bytes = encode(note)
    for (reason in ReplicaAccess.entries.filterNot { it == ReplicaAccess.ORDINARY }) {
      val sink = ByteArrayOutputStream()
      assertThrows(SecurityException::class.java) { NotebookReplica.send(address, key, note, sink) { reason } }
      assertEquals(0, sink.size())
      var granted = true
      assertThrows(SecurityException::class.java) {
        NotebookReplica.receive(address, key, bytes.inputStream()) {
          if (granted) { granted = false; ReplicaAccess.ORDINARY } else reason
        }
      }
    }
    assertThrows(IllegalArgumentException::class.java) { encode(note.copy(revision = 0)) }
    assertThrows(IllegalArgumentException::class.java) {
      encode(note.copy(draft = dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft()))
    }
  }

  @Test fun mergeUsesOnlyTheExpectedLocalRevisionAndRetainsVersionsWhenRestoringPendingMedia() {
    val note = mixed()
    val addressId = note.info.id
    val tablet = NotebookStore(folder.newFolder())
    val base = tablet.save(note.copy(revision = 0), mapOf(asset.sha256 to voice))
    val local = tablet.save(base.copy(info = base.info.copy(title = "Rinominata")))
    val remote = NotebookReplica.receive(address, key, encode(base).inputStream(), permitted)
    val changed = remote.copy(revision = local.revision + 1, pages = remote.pages.map { page ->
      page.copy(paper = Paper.GRID)
    })
    val computed = dev.pampa.pampanotes.core.quaderno.merge.NotebookMerge.reconcile(base, local, changed)
      as dev.pampa.pampanotes.core.quaderno.merge.MergeResult.Merged
    assertEquals(0L, computed.note.revision)
    assertEquals(note.recordings, computed.note.recordings)
    val latest = tablet.save(local.copy(info = local.info.copy(pinned = true)))
    assertThrows(StaleRevision::class.java) {
      dev.pampa.pampanotes.core.quaderno.merge.NotebookMerge.publish(tablet, base, local, changed)
    }
    assertThrows(StaleRevision::class.java) { tablet.save(computed.note) }
    assertEquals(latest, tablet.load(addressId))
    val merged = dev.pampa.pampanotes.core.quaderno.merge.NotebookMerge.publish(tablet, base, latest, changed)
      as dev.pampa.pampanotes.core.quaderno.merge.MergeResult.Merged
    assertTrue(merged.note.info.pinned)
    assertTrue(merged.note.missingMedia.isEmpty())
    assertEquals(note.recordings, merged.note.recordings)
    assertEquals(Paper.GRID, merged.note.pages.single().paper)
    assertEquals(merged.note, tablet.load(addressId))
  }

  @Test fun bothClientsCanEditTheSamePageBeforeTheMediaArrives() {
    val source = mixed()
    val base = NotebookReplica.receive(address, key, encode(source).inputStream(), permitted)
    val second = NotebookStore(folder.newFolder())
    val previous = second.save(base.copy(revision = 0L))
    val page = previous.pages.single()
    val input = second.save(previous.copy(pages = listOf(page.copy(text = PageText("Appunti offline")))))
    val remote = base.copy(pages = listOf(page.copy(strokes = page.strokes + page.strokes.single().copy(id = "new"))))
    val result = dev.pampa.pampanotes.core.quaderno.merge.NotebookMerge.publish(second, previous, input, remote)
      as dev.pampa.pampanotes.core.quaderno.merge.MergeResult.Merged
    assertEquals(setOf(asset.sha256), result.note.missingMedia)
    val rehydrated = second.attachReplicaMedia(source.info.id, asset, voice)
    assertEquals(2, rehydrated.pages.single().strokes.size)
    assertEquals("Appunti offline", rehydrated.pages.single().text.value)
    assertTrue(rehydrated.missingMedia.isEmpty())
  }
}
