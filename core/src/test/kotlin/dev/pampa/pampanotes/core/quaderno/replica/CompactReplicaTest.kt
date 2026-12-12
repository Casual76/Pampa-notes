package dev.pampa.pampanotes.core.quaderno.replica

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.merge.NotebookMerge
import dev.pampa.pampanotes.core.quaderno.merge.MergeResult
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.UUID
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Test

class CompactReplicaTest {
  @get:Rule val folder = TemporaryFolder()
  private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
  private val initial = ReplicaAddress(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 1)
  private val update = initial.copy(generation = UUID.randomUUID(), parent = initial.generation)
  private val granted = { _: ReplicaAddress -> ReplicaAccess.ORDINARY }
  private val audio = Asset("a".repeat(64), 5L shl 30, "audio/wav")
  private val voice = Recording(parts = listOf(RecordingPart(asset = audio, durationMs = 45_000)),
    versions = listOf(RecordingVersion(id = "a", text = "Older voice", model = "one"),
      RecordingVersion(id = "b", text = "Active", model = "two")), currentVersion = "b")
  private val original by lazy {
    val strokes = List(750) { index ->
      PenStroke(id = "stroke-$index", points = InkPoints.Builder(120).apply {
        repeat(120) { i -> add(60f + i * .2f, 20f + index * 2f, i * 7, .54f, .41f, .2f) }
      }.build())
    }
    NotebookDocument(info = NoteInfo(id = initial.note.toString(), title = "Notebook marker", tags = setOf("b", "a")),
      revision = 18, recordings = listOf(voice), pages = listOf(NotePage(strokes = strokes)))
  }

  private fun send(note: NotebookDocument, at: ReplicaAddress = initial, base: ReplicaBase? = null) =
    ByteArrayOutputStream().also { NotebookReplica.sendCompact(at, key, note, it, base, granted) }.toByteArray()

  private fun read(raw: ByteArray, at: ReplicaAddress = initial, base: ReplicaBase? = null) =
    NotebookReplica.receiveCompact(at, key, raw.inputStream(), base, granted)

  private fun edit(source: NotebookDocument, signal: Float = 100f): NotebookDocument {
    val page = source.pages.first()
    val dot = PenStroke(id = "added", points = InkPoints.Builder().apply { add(signal, 34f, 0) }.build())
    return source.copy(revision = source.revision + 1, pages = listOf(page.copy(strokes = page.strokes + dot)) + source.pages.drop(1))
  }

  @Test fun fullThenOneStrokeAndAnOfflineCorrectionReuseOnlyKnownRecords() {
    val full = send(original)
    assertTrue(full.size < 1_000_000)
    assertFalse(full.decodeToString().contains(original.info.title))
    assertFalse(full.contentEquals(send(original)))
    val first = read(full)
    assertEquals(original.pages, first.pages)
    assertEquals(setOf(audio.sha256), first.missingMedia)
    assertEquals(listOf("b"), first.recordings.single().versions.map { it.id })
    assertEquals(listOf("a"), first.recordings.single().deferred.map { it.id })
    val updated = edit(original)
    val patch = send(updated, update, ReplicaBase(initial, original))
    assertTrue(patch.size < full.size / 3)
    val peer = ReplicaBase(initial, first.copy(revision = 1, info = first.info.copy(tags = setOf("a", "b"))))
    assertEquals(read(send(updated)), read(patch, update, peer))
    val typed = updated.copy(info = updated.info.copy(title = "Summary"), revision = 20)
    val next = update.copy(generation = UUID.randomUUID(), parent = update.generation)
    val rename = send(typed, next, ReplicaBase(update, updated))
    assertTrue(rename.size < 1_500)
    val receiver = ReplicaBase(update, read(patch, update, peer))
    assertEquals(read(send(typed)), read(rename, next, receiver))
  }

  @Test fun missingOrDifferentBaseNeverActsAsAnInstructionToDelete() {
    val expected = ReplicaBase(initial, original)
    val patch = send(edit(original), update, expected)
    assertThrows(Exception::class.java) { read(patch, update) }
    val wrongText = original.pages.first().copy(text = PageText("local"))
    val wrong = expected.copy(note = original.copy(pages = listOf(wrongText)))
    assertThrows(Exception::class.java) { read(patch, update, wrong) }
    for (parent in listOf(initial.copy(generation = UUID.randomUUID()), initial.copy(epoch = 2),
      initial.copy(account = UUID.randomUUID()), initial.copy(collection = UUID.randomUUID()),
      initial.copy(note = UUID.randomUUID()))) {
      val incompatible = expected.copy(address = parent)
      assertThrows(Exception::class.java) { send(edit(original), update, incompatible) }
      assertThrows(Exception::class.java) { read(patch, update, incompatible) }
    }
    assertThrows(SecurityException::class.java) {
      NotebookReplica.receiveCompact(update, key, patch.inputStream(), expected) {
        if (it == initial) ReplicaAccess.PROTECTED else ReplicaAccess.ORDINARY
      }
    }
    assertEquals("local", wrong.note.pages.single().text.value)
  }

  @Test fun packetLengthsOrderFinalBytesAndRevisionAreBoundToTheTransfer() {
    val full = send(original)
    assertThrows(Exception::class.java) { NotebookReplica.receive(initial, key, full.inputStream(), granted) }
    assertThrows(Exception::class.java) { read(full, initial.copy(epoch = 2)) }
    for (offset in listOf(0, 4, 20, 24, 28, full.size / 2, full.lastIndex)) {
      val modified = full.copyOf()
      modified[offset] = (modified[offset].toInt() xor 2).toByte()
      assertThrows(Exception::class.java) { read(modified) }
    }
    assertThrows(Exception::class.java) { read(full + 0) }
    assertThrows(Exception::class.java) { read(full.copyOf(full.size - 1)) }
    var checks = 0
    assertThrows(SecurityException::class.java) {
      NotebookReplica.receiveCompact(initial, key, full.inputStream()) {
        if (++checks > 6) ReplicaAccess.REVOKED else ReplicaAccess.ORDINARY
      }
    }
  }

  @Test fun zlibBoundariesAndIncompressiblePacketsAreExact() {
    val random = ByteArray(256 * 1024).also(java.util.Random(742)::nextBytes)
    assertNull(ReplicaCompression.smaller(random, 0, random.size))
    val sample = ByteArray(177_777) { (it % 45).toByte() }
    val compressed = requireNotNull(ReplicaCompression.smaller(sample, 0, sample.size))
    val restored = ByteArray(sample.size + 10) { -1 }
    ReplicaCompression.inflate(compressed, restored, 5, sample.size)
    assertArrayEquals(sample, restored.copyOfRange(5, 5 + sample.size))
    assertEquals(-1, restored[4].toInt())
    assertEquals(-1, restored.last().toInt())
    for (data in listOf(compressed.copyOf(compressed.size - 1), compressed + 0, compressed + compressed)) {
      assertThrows(Exception::class.java) { ReplicaCompression.inflate(data, restored, 0, sample.size) }
    }
    assertThrows(Exception::class.java) { ReplicaCompression.inflate(compressed, restored, 0, sample.size - 1) }
    assertThrows(Exception::class.java) { ReplicaCompression.inflate(compressed, restored, 0, sample.size + 1) }
  }

  @Test fun anAppendKeepsTheLastIncompleteBlockEvenWhenItContainsASingleLongStroke() {
    val part = voice.parts.single().id
    val anchor = AudioAnchor(part, 1100, 33100)
    val points = InkPoints.Builder(32_000).apply {
      repeat(32_000) { add(180f + it % 540, 100f + it / 42, it, .64f, .8f, -.3f) }
    }.build()
    val stroke = PenStroke(id = "long", points = points, audio = anchor)
    val page = NotePage(strokes = listOf(stroke), text = PageText("A", anchors = listOf(TextAnchor(0, 1, anchor))))
    val first = original.copy(pages = listOf(page))
    val peer = read(send(first))
    val later = edit(first)
    val patch = send(later, update, ReplicaBase(initial, first))
    assertTrue("Unexpected payload " + patch.size, patch.size < 1500)
    val loaded = read(patch, update, ReplicaBase(initial, peer))
    assertEquals(later.pages, loaded.pages)
    assertSame(peer.pages.first().strokes.first(), loaded.pages.first().strokes.first())
    assertEquals(anchor, loaded.pages.first().strokes.first().audio)
    assertEquals(page.text.anchors, loaded.pages.first().text.anchors)
    assertEquals(voice.currentWithReferences(), loaded.recordings.single())
    assertEquals(0, loaded.recordings.single().deferred.single().index)
    val undo = update.copy(generation = UUID.randomUUID(), parent = update.generation)
    val reverted = send(first.copy(revision = later.revision + 1), undo, ReplicaBase(update, later))
    assertTrue("Unexpected undo size " + reverted.size, reverted.size < 1500)
    assertEquals(first.pages, read(reverted, undo, ReplicaBase(update, loaded)).pages)
  }

  @Test fun addingInkDoesNotResendTheUnchangedTypedBodyOrActiveTranscript() {
    val text = java.util.Random(848)
    fun paragraph() = buildString { repeat(390_000) { append(('a'.code + text.nextInt(26)).toChar()) } }
    val version = voice.versions.last().copy(text = paragraph(), anchors = listOf(
      TextAnchor(20, 32, AudioAnchor(voice.parts.single().id, 117, 230))))
    val first = original.copy(info = original.info.copy(title = "Caffè"), paginated = true, pages = listOf(NotePage(),
      NotePage(text = PageText(paragraph()))), recordings = listOf(voice.copy(versions = listOf(voice.versions.first(), version))))
    val peer = read(send(first))
    val later = edit(first)
    val patch = send(later, update, ReplicaBase(initial, first))
    assertTrue("Unexpected payload " + patch.size, patch.size < 1500)
    val loaded = read(patch, update, ReplicaBase(initial, peer))
    assertEquals(later.pages, loaded.pages)
    assertEquals(listOf(version), loaded.recordings.single().versions)
    assertEquals(first.recordings.single().currentWithReferences().deferred, loaded.recordings.single().deferred)
  }

  @Test fun equivalentEscapedTitlesAndDifferentLocalRevisionHaveTheSameBasis() {
    val value = original.copy(info = original.info.copy(title = "Caffè"))
    val escaped = kotlinx.serialization.json.Json.decodeFromString<String>("\"Caff\\u00e8\"")
    val local = read(send(value))
    val stored = local.copy(revision = 42, info = local.info.copy(title = escaped))
    val patch = send(edit(value), update, ReplicaBase(initial, value))
    assertEquals(edit(value).pages, read(patch, update, ReplicaBase(initial, stored)).pages)
  }

  @Test fun restartingEachTimeAndReceivingTheAudioMidChainDoNotChangeTheLogicalParent() {
    val directory = folder.newFolder()
    val file = folder.newFile().also { it.writeText("audio placeholder") }
    val wave = Asset(NotebookArchive.sha256(file), file.length(), "audio/wav")
    val current = voice.copy(parts = listOf(voice.parts.single().copy(asset = wave)))
    val secondAudio = Asset("d".repeat(64), 38, "audio/mp4")
    val second = Recording(parts = listOf(RecordingPart(asset = secondAudio, durationMs = 800)))
    var sender = original.copy(recordings = listOf(current), pages = listOf(
      original.pages.first().copy(strokes = original.pages.first().strokes.take(260)), NotePage()), paginated = true)
    var address = initial
    val received = read(send(sender))
    NotebookStore(directory).save(received.copy(revision = 0))
    repeat(14) { step ->
      val previous = sender
      val first = sender.pages.first()
      val mark = PenStroke(points = InkPoints.Builder(1).apply { add(100f + step, 280f, step) }.build())
      val changed = when (step % 5) {
        0 -> first.copy(strokes = first.strokes + mark)
        1 -> first.copy(text = PageText("Caffè e tè 🦊 " + step))
        2 -> first.copy(strokes = first.strokes.drop(1))
        3 -> first.copy(strokes = first.strokes.reversed())
        else -> first.copy(strokes = listOf(mark) + first.strokes)
      }
      val pages = listOf(changed, sender.pages.last())
      sender = sender.copy(pages = if (step % 3 == 2) pages.reversed() else pages, revision = sender.revision + 1)
      if (step == 8) sender = sender.copy(recordings = listOf(current, second))
      if (step == 12) sender = sender.copy(recordings = listOf(current))
      val next = address.copy(generation = UUID.randomUUID(), parent = address.generation)
      val peer = NotebookStore(directory)
      if (step == 6) peer.attachReplicaMedia(sender.info.id, wave, file)
      val local = peer.load(previous.info.id)
      val bytes = send(sender, next, ReplicaBase(address, previous))
      val decoded = read(bytes, next, ReplicaBase(address, local))
      assertEquals(read(send(sender)), decoded)
      val persisted = (NotebookMerge.publish(peer, local, local, decoded) as MergeResult.Merged).note
      val missing = buildSet {
        if (step < 6) add(wave.sha256)
        if (step in 8..11) add(secondAudio.sha256)
      }
      assertEquals(missing, persisted.missingMedia)
      if (step >= 6) peer.verifyAsset(local.info.id, wave)
      address = next
    }
    assertEquals(sender.pages, NotebookStore(directory).load(sender.info.id).pages)
  }

  @Test fun prefixAndSuffixCannotOverlapOrReadBeyondTheApprovedBody() {
    val random = java.util.Random(37)
    repeat(400) {
      val base = ByteArray(10 + random.nextInt(10_000)).also(random::nextBytes)
      val from = random.nextInt(base.size + 1)
      val until = from + random.nextInt(base.size - from + 1)
      val actual = base.copyOf(from) + ByteArray(random.nextInt(140)).also(random::nextBytes) +
        base.copyOfRange(until, base.size)
      val difference = ReplicaCompression.difference(base, actual)
      if (difference != null) {
        assertTrue(difference.size < actual.size)
        assertArrayEquals(actual, ReplicaCompression.reconstruct(base, difference, actual.size))
        assertThrows(IllegalArgumentException::class.java) {
          ReplicaCompression.reconstruct(base, difference, actual.size - 1)
        }
      }
    }
    for (lengths in listOf(5 to 18, -1 to 5, Int.MAX_VALUE to 8, 24 to 0, 0 to Int.MAX_VALUE)) {
      val data = java.nio.ByteBuffer.allocate(8).putInt(lengths.first).putInt(lengths.second).array()
      assertThrows(IllegalArgumentException::class.java) { ReplicaCompression.reconstruct(ByteArray(20), data, 32) }
    }
  }

  @Test fun preservingAnOldBoundaryCannotRejectAnUpdateThatFitsWithOrdinaryPacking() {
    val small = original.copy(pages = listOf(NotePage(strokes = original.pages.first().strokes.take(2))))
    val before = NotebookReplica.plan(initial, small, compact = true)
    val next = edit(small)
    val full = NotebookReplica.plan(update, next, compact = false)
    val preserving = NotebookReplica.plan(update, next, compact = true, previous = before)
    assertTrue(preserving.replicaMetadataBytes > full.replicaMetadataBytes)
    val chosen = NotebookReplica.plan(update, next, compact = true, previous = before,
      maxMetadata = full.replicaMetadataBytes)
    assertEquals(full.replicaMetadataBytes, chosen.replicaMetadataBytes)
    assertEquals(1, chosen.blocks.size)
    assertThrows(IllegalArgumentException::class.java) {
      NotebookReplica.plan(update, next, compact = true, previous = before, maxMetadata = full.replicaMetadataBytes - 1)
    }
  }
}
