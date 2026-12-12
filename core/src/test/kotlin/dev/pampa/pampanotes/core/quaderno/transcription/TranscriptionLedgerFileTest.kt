package dev.pampa.pampanotes.core.quaderno.transcription

import dev.pampa.pampanotes.core.quaderno.model.*
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TranscriptionLedgerFileTest {
  @get:Rule val folder = TemporaryFolder()
  private val owner = TranscriptionOwner("synthetic-owner", "synthetic-device")
  private val order = TranscriptionOrder(owner, "transaction", Origin.NOTES_RECORDING, paired = true)
  private val part = RecordingPart("part", Asset("b".repeat(64), 100, "audio/mp4"), 2_000)
  private val audio = Recording("recording", title = "Synthetic title", parts = listOf(part))
  private val note = NotebookDocument(NoteInfo("note"), revision = 1, recordings = listOf(audio))
  private val source = TranscriptionSource(note, audio.id, authorized = true)
  private val pending = order.prepare(source)!!

  private fun ledger() = TranscriptionLedger(folder.root, owner)
  private fun file() = folder.root.listFiles()!!.single { it.extension == "ledger" }

  @Test fun noDocumentContentOrClearOwnerInPrivateFilesAndNoRecoveryFromStagingBytesAlone() {
    val marker = ledger().stage(listOf(pending))!!
    val committed = file()
    val staged = File(committed.path + ".next")
    committed.copyTo(staged)
    val queued = ledger().confirmPublished(marker, listOf(source))
    val done = ledger().update {
      val conditions = Conditions(owner, PcAvailability.ONLINE)
      val running = it.next(pending.requestKey, source, conditions)
      running.queue.complete(running.ticket!!, source, conditions,
        RecordingVersion("v", "Synthetic words", "desktop")).queue
    }
    assertNotEquals(queued, done)
    for (file in folder.root.listFiles()!!) {
      val content = file.name + file.readText()
      for (value in listOf(owner.accountId, owner.deviceId, audio.title, part.asset.sha256, "Synthetic words")) {
        assertFalse(content.contains(value))
      }
    }
    staged.writeBytes(byteArrayOf(1))
    assertEquals(done, ledger().read())
    assertEquals(done, ledger().recover { _, _ -> error("Already done") })
  }

  @Test fun corruptionTruncationAndOversizeFailClosedWithoutOverwritingTheOnlyCopy() {
    ledger().stage(listOf(pending))
    val file = file()
    val original = file.readBytes()
    for (damage in listOf(original.copyOf(10), original.copyOf(original.size - 1),
      original.clone().apply { this[lastIndex / 2] = (this[lastIndex / 2].toInt() xor 1).toByte() })) {
      file.writeBytes(damage)
      assertThrows(IOException::class.java) { ledger().read() }
      assertThrows(IOException::class.java) { ledger().update { it } }
      assertArrayEquals(damage, file.readBytes())
    }
    RandomAccessFile(file, "rw").use { it.setLength(1L shl 32) }
    assertThrows(IOException::class.java) { ledger().recover { _, _ -> error("Damaged") } }
  }

  @Test fun aValidChecksumDoesNotPermitAnotherOwnerOrAnUnknownFormat() {
    val marker = ledger().stage(listOf(pending))!!
    val original = file()
    val other = owner.copy(accountId = "second")
    val foreign = TranscriptionLedger(folder.root, other)
    foreign.stage(listOf(order.copy(owner = other).prepare(source)!!))
    val otherFile = folder.root.listFiles()!!.single { it.extension == "ledger" && it != original }
    original.copyTo(otherFile, overwrite = true)
    assertThrows(IOException::class.java) { foreign.confirmPublished(marker, listOf(source)) }

    val bytes = original.readBytes()
    val payload = bytes.decodeToString(32).replace("\"version\":1", "\"version\":2").encodeToByteArray()
    original.writeBytes(MessageDigest.getInstance("SHA-256").digest(payload) + payload)
    assertThrows(IOException::class.java) { ledger().read() }
  }

  @Test fun failedTransformAndFailedFileReplacementPreserveThePreviousStateAndPendingBatch() {
    val marker = ledger().stage(listOf(pending))!!
    val original = file().readBytes()
    assertThrows(IllegalStateException::class.java) { ledger().update { error("Stop") } }
    val blocked = File(file().path + ".next")
    assertTrue(blocked.mkdir())
    val child = File(blocked, "occupied")
    assertTrue(child.createNewFile())
    assertThrows(IOException::class.java) { ledger().confirmPublished(marker, listOf(source)) }
    assertArrayEquals(original, file().readBytes())
    assertTrue(ledger().read().jobs.isEmpty())
    assertTrue(child.delete())
    assertTrue(blocked.delete())
    assertEquals(pending, ledger().recover({ marker }) { _, _ -> source }.jobs.values.single().pending)
  }

  @Test fun concurrentInstancesDoNotLoseStagedOperationsOrCancellations() {
    val pool = Executors.newFixedThreadPool(4)
    try {
      val jobs = (1..10).map { n ->
        order.copy(origin = Origin.REDO, operationId = "redo$n").prepare(source)!!
      }
      jobs.map { request ->
        pool.submit {
          val marker = ledger().stage(listOf(request))!!
          ledger().confirmPublished(marker, listOf(source))
        }
      }.forEach { it.get() }
      assertEquals(jobs.map { it.requestKey }.toSet(), ledger().read().jobs.keys)
      jobs.map { request ->
        pool.submit { ledger().update { it.cancel(setOf(request.requestKey)) } }
      }.forEach { it.get() }
      assertEquals(jobs.size, ledger().read().jobs.values.count { it.cancelled })
    } finally {
      pool.shutdownNow()
    }
  }
}
