package dev.pampa.pampanotes.core.quaderno.replica

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.replica.ReplicaSlot.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReplicaJournalTest {
  @get:Rule val folder = TemporaryFolder()
  private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
  private val first = ReplicaAddress(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 1)
  private val next = first.copy(generation = UUID.randomUUID(), parent = first.generation)
  private val scope = ReplicaScope(first.account, first.collection, first.note, first.epoch)
  private val granted = { _: ReplicaAddress -> ReplicaAccess.ORDINARY }
  private val note = NotebookDocument(info = NoteInfo(id = first.note.toString(), title = "Titolo riservato"), revision = 7)
  private val initial = ReplicaBase(first, note)
  private val updated = ReplicaBase(next, note.copy(revision = 8, info = note.info.copy(title = "Seconda stesura")))

  private fun open(root: File = folder.root, authorize: (ReplicaAddress) -> ReplicaAccess = granted) =
    ReplicaJournal(root, scope, key, authorize)

  private fun publish(root: File = folder.root, snapshot: ReplicaBase = initial) {
    open(root).stage(OUTGOING, snapshot)
    open(root).acknowledge(OUTGOING, snapshot.address)
  }

  @Test fun restartRetriesTheSameRequestAndLostAcknowledgementsNeverAdvanceANewerOne() {
    val sender = folder.newFolder()
    val peer = folder.newFolder()
    open(sender).stage(OUTGOING, initial)
    assertNull(open(sender).read(BASE))
    val request = requireNotNull(open(sender).read(OUTGOING))
    assertEquals(initial, request)
    for (slot in listOf(INCOMING, OUTGOING)) {
      assertThrows(IllegalStateException::class.java) { open(sender).stage(slot, initial) }
      assertThrows(IllegalStateException::class.java) { open(sender).stage(slot, updated) }
    }
    open(peer).stage(INCOMING, request)
    open(peer).acknowledge(INCOMING, first)
    // The reply was lost. Both devices restart before retrying.
    open(peer).acknowledge(INCOMING, requireNotNull(open(sender).read(OUTGOING)).address)
    val sealed = sender.listFiles()!!.single().readBytes()
    open(sender).acknowledge(OUTGOING, first)
    assertArrayEquals(sealed, sender.listFiles()!!.single().readBytes())
    assertEquals(initial, open(sender).read(BASE))
    assertNull(open(sender).read(OUTGOING))
    open(peer).stage(INCOMING, updated)
    open(peer).acknowledge(INCOMING, first)
    assertEquals(initial, open(peer).read(BASE))
    assertEquals(updated, open(peer).read(INCOMING))
    open(peer).acknowledge(INCOMING, next)
    assertEquals(updated, open(peer).read(BASE))
    assertNull(open(peer).read(INCOMING))
  }

  @Test fun linkedPhotoInkAndCurrentTranscriptSurviveWithoutMediaOrEarlierVersionBodies() {
    val image = PageImage("photo", Asset("a".repeat(64), 32000, "image/png"), 15f, 60f, 230f, 180f)
    val text = PageText("Prisma\nOnda\n", figures = listOf(TextFigure(6, 212, image.id), TextFigure(11, 32)))
    val dot = PenStroke(points = InkPoints.Builder().apply { add(100f, 98f, 3) }.build())
    val page = NotePage(text = text, images = listOf(image), strokes = listOf(dot))
    val audio = Asset("b".repeat(64), 3L shl 30, "audio/wav")
    val voice = Recording(parts = listOf(RecordingPart(asset = audio, durationMs = 9000)),
      versions = listOf(RecordingVersion(id = "old", text = "Prima trascrizione", model = "one"),
        RecordingVersion(id = "now", text = "Voce corrente", model = "two")), currentVersion = "now")
    val original = note.copy(pages = listOf(page), recordings = listOf(voice))
    publish(snapshot = ReplicaBase(first, original))
    val file = folder.root.listFiles()!!.single()
    val stored = file.readBytes().decodeToString()
    for (marker in listOf(note.info.id, note.info.title, text.value, image.asset.sha256, voice.versions.last().text)) {
      assertFalse(file.name.contains(marker))
      assertFalse(stored.contains(marker))
    }
    val restored = requireNotNull(open().read(BASE))
    assertEquals(original.pages, restored.note.pages)
    assertEquals(setOf(image.asset.sha256, audio.sha256), restored.note.missingMedia)
    assertEquals(listOf(voice.versions.last()), restored.note.recordings.single().versions)
    assertEquals("old", restored.note.recordings.single().deferred.single().id)
    val renamed = original.copy(info = updated.note.info, revision = 8)
    val patch = ByteArrayOutputStream()
    NotebookReplica.sendCompact(next, key, renamed, patch, ReplicaBase(first, original), granted)
    val received = NotebookReplica.receiveCompact(next, key, patch.toByteArray().inputStream(), restored, granted)
    open().stage(INCOMING, ReplicaBase(next, received))
    open().acknowledge(INCOMING, next)
    assertEquals(ReplicaBase(next, received), open().read(BASE))
  }

  @Test fun onlyTheExactRequestCanBePromotedOrDiscardedAndTheBaseIsNeverDiscarded() {
    val journal = open()
    assertThrows(IllegalArgumentException::class.java) { journal.stage(INCOMING, updated) }
    assertThrows(IllegalArgumentException::class.java) { journal.stage(BASE, initial) }
    assertThrows(IllegalArgumentException::class.java) {
      journal.stage(OUTGOING, initial.copy(note = NotebookDocument(revision = 1)))
    }
    assertNull(journal.read(OUTGOING))
    publish()
    for (address in listOf(first, next.copy(parent = null), next.copy(parent = UUID.randomUUID()))) {
      assertThrows(IllegalArgumentException::class.java) { journal.stage(INCOMING, updated.copy(address = address)) }
    }
    journal.stage(INCOMING, updated)
    for (wrong in listOf(next.copy(generation = UUID.randomUUID()), next.copy(parent = null), next.copy(epoch = 2))) {
      assertThrows(IllegalArgumentException::class.java) { journal.acknowledge(INCOMING, wrong) }
      assertThrows(IllegalArgumentException::class.java) { journal.discard(INCOMING, wrong) }
    }
    assertThrows(Exception::class.java) { journal.acknowledge(OUTGOING, next) }
    assertThrows(Exception::class.java) { journal.discard(OUTGOING, next) }
    assertThrows(IllegalArgumentException::class.java) { journal.acknowledge(BASE, first) }
    assertThrows(IllegalArgumentException::class.java) { journal.discard(BASE, first) }
    assertEquals(updated, open().read(INCOMING))
    open().discard(INCOMING, next)
    assertNull(open().read(INCOMING))
    assertEquals(initial, open().read(BASE))
    open().stage(OUTGOING, updated)
    assertEquals(updated, open().read(OUTGOING))
  }

  @Test fun onePrivateDirectorySeparatesAllFourCoordinatesEvenWithTheSameKey() {
    val other = listOf(first.copy(account = UUID.randomUUID()), first.copy(collection = UUID.randomUUID()),
      first.copy(note = UUID.randomUUID()), first.copy(epoch = 2))
    assertTrue(scope.accepts(next))
    assertThrows(IllegalArgumentException::class.java) { scope.copy(epoch = 0) }
    open().stage(OUTGOING, initial)
    val local = folder.root.listFiles()!!.single()
    for (address in other) {
      assertFalse(scope.accepts(address))
      val remoteScope = ReplicaScope(address.account, address.collection, address.note, address.epoch)
      val remote = ReplicaJournal(folder.root, remoteScope, key, granted)
      val snapshot = ReplicaBase(address, note.copy(info = note.info.copy(id = address.note.toString())))
      assertNull(remote.read(OUTGOING))
      assertThrows(IllegalArgumentException::class.java) { remote.stage(OUTGOING, initial) }
      val before = folder.root.listFiles()!!.toSet()
      remote.stage(OUTGOING, snapshot)
      val file = (folder.root.listFiles()!!.toSet() - before).single()
      assertEquals(snapshot, remote.read(OUTGOING))
      file.writeBytes(local.readBytes())
      assertThrows(Exception::class.java) { remote.read(OUTGOING) }
    }
    assertEquals(initial, open().read(OUTGOING))
  }

  @Test fun damagedRequestsCannotBeReadReplacedPromotedOrDiscardedOnAnUnverifiedAddress() {
    publish()
    val base = folder.root.listFiles()!!.single()
    open().stage(INCOMING, updated)
    val file = folder.root.listFiles()!!.single { it != base }
    val bytes = file.readBytes()
    val anotherKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    assertThrows(Exception::class.java) { ReplicaJournal(folder.root, scope, anotherKey, granted).read(INCOMING) }
    fun damaged(index: Int) = bytes.clone().apply { this[index] = (this[index].toInt() xor 1).toByte() }
    for (invalid in listOf(byteArrayOf(), damaged(0), damaged(12), damaged(28), damaged(bytes.lastIndex),
      bytes.copyOf(bytes.size - 1), bytes + 0)) {
      file.writeBytes(invalid)
      assertThrows(Exception::class.java) { open().read(INCOMING) }
      assertThrows(Exception::class.java) { open().acknowledge(INCOMING, next) }
      assertThrows(Exception::class.java) { open().discard(INCOMING, next) }
      assertThrows(IllegalStateException::class.java) { open().stage(OUTGOING, updated) }
      assertArrayEquals(invalid, file.readBytes())
      assertEquals(initial, open().read(BASE))
    }
    file.writeBytes(bytes)
    open().acknowledge(INCOMING, next)
    assertArrayEquals(bytes, base.readBytes())
    base.appendBytes(byteArrayOf(1))
    assertThrows(Exception::class.java) { open().acknowledge(INCOMING, next) }
  }

  @Test fun aValidRequestOnTheWrongParentFailsAgainAfterRestart() {
    publish()
    val base = folder.root.listFiles()!!.single()
    open().stage(OUTGOING, updated)
    val other = folder.newFolder()
    val unrelated = initial.copy(address = first.copy(generation = UUID.randomUUID()))
    publish(other, unrelated)
    base.writeBytes(other.listFiles()!!.single().readBytes())
    assertThrows(IllegalArgumentException::class.java) { open().read(OUTGOING) }
    assertThrows(IllegalArgumentException::class.java) { open().acknowledge(OUTGOING, next) }
    assertEquals(unrelated, open().read(BASE))
  }

  @Test fun interruptedStagingCleansOnlyThisScopesTemporaryAndNeverPublishesIt() {
    publish()
    val base = folder.root.listFiles()!!.single()
    val temporary = File(folder.root, base.nameWithoutExtension + ".part")
    val foreign = File(folder.root, ".replica-v1-" + "0".repeat(64) + ".part")
    foreign.writeText("other scope")
    var beforeRename: ByteArray? = null
    val interrupted = open {
      if (temporary.length() > 0) {
        beforeRename = temporary.readBytes()
        ReplicaAccess.REVOKED
      } else ReplicaAccess.ORDINARY
    }
    assertThrows(SecurityException::class.java) { interrupted.stage(INCOMING, updated) }
    assertFalse(temporary.exists())
    // Reproduce process death with a complete but uncommitted file, then with a partial one.
    val bytes = requireNotNull(beforeRename)
    for (orphan in listOf(bytes, bytes.copyOf(bytes.size / 2))) {
      temporary.writeBytes(orphan)
      assertNull(open().read(INCOMING))
      assertFalse(temporary.exists())
      assertEquals("other scope", foreign.readText())
      assertEquals(initial, open().read(BASE))
    }
    open().stage(INCOMING, updated)
    open().acknowledge(INCOMING, next)
    assertEquals(updated, open().read(BASE))
  }

  @Test fun failedRenameKeepsBothFilesAndFailedDirectorySyncCanBeAcknowledgedAgain() {
    val root = folder.newFolder()
    publish(root)
    val journal = open(root)
    journal.stage(INCOMING, updated)
    try {
      // Changing directory entries needs write permission.
      assumeTrue(root.setWritable(false, false) && !root.canWrite())
      assertThrows(IOException::class.java) { journal.acknowledge(INCOMING, next) }
    } finally {
      root.setWritable(true)
    }
    assertEquals(initial, open(root).read(BASE))
    assertEquals(updated, open(root).read(INCOMING))
    try {
      // Search and rename still work, but opening the directory for fsync fails.
      assumeTrue(root.setReadable(false, false) && !root.canRead() && root.canExecute())
      assertThrows(IOException::class.java) { journal.acknowledge(INCOMING, next) }
    } finally {
      root.setReadable(true)
    }
    assertNull(open(root).read(INCOMING))
    assertEquals(updated, open(root).read(BASE))
    open(root).acknowledge(INCOMING, next)
    assertEquals(updated, open(root).read(BASE))
  }

  @Test fun aRenamedOrSecondPendingFileCannotChangeTheDirectionOfARequest() {
    val local = folder.newFolder()
    val other = folder.newFolder()
    open(local).stage(OUTGOING, initial)
    open(other).stage(INCOMING, initial)
    val outgoing = local.listFiles()!!.single()
    val source = other.listFiles()!!.single()
    val incoming = source.copyTo(File(local, source.name))
    for (slot in listOf(INCOMING, OUTGOING)) {
      assertThrows(Exception::class.java) { open(local).read(slot) }
      assertThrows(Exception::class.java) { open(local).acknowledge(slot, first) }
    }
    assertTrue(incoming.delete())
    assertTrue(outgoing.renameTo(incoming))
    assertThrows(Exception::class.java) { open(local).read(INCOMING) }
    assertThrows(Exception::class.java) { open(local).acknowledge(INCOMING, first) }
    assertNull(open(local).read(BASE))
  }

  @Test fun revocationDuringWriteOrBeforeConfirmationLeavesTheLastCommittedState() {
    publish()
    var checks = 0
    val revoked = open {
      if (it == next && ++checks >= 4) ReplicaAccess.REVOKED else ReplicaAccess.ORDINARY
    }
    assertThrows(SecurityException::class.java) { revoked.stage(OUTGOING, updated) }
    assertEquals(1, folder.root.listFiles()!!.size)
    assertNull(open().read(OUTGOING))
    val parentBlocked = open { if (it == first) ReplicaAccess.REVOKED else ReplicaAccess.ORDINARY }
    assertThrows(SecurityException::class.java) { parentBlocked.stage(OUTGOING, updated) }
    open().stage(OUTGOING, updated)
    assertThrows(SecurityException::class.java) { parentBlocked.acknowledge(OUTGOING, next) }
    var childSeen = false
    val lateRevocation = open {
      if (it == next) childSeen = true
      if (it == first && childSeen) ReplicaAccess.REVOKED else ReplicaAccess.ORDINARY
    }
    assertThrows(SecurityException::class.java) { lateRevocation.acknowledge(OUTGOING, next) }
    for (reason in ReplicaAccess.entries.filterNot { it == ReplicaAccess.ORDINARY }) {
      val blocked = open { if (it == next) reason else ReplicaAccess.ORDINARY }
      assertThrows(SecurityException::class.java) { blocked.read(OUTGOING) }
      assertThrows(SecurityException::class.java) { blocked.acknowledge(OUTGOING, next) }
      assertThrows(SecurityException::class.java) { blocked.discard(OUTGOING, next) }
    }
    assertEquals(initial, open().read(BASE))
    assertEquals(updated, open().read(OUTGOING))
  }
}
