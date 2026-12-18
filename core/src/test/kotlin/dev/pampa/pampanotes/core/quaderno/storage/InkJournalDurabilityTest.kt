package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.core.quaderno.storage.InkJournal.*
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InkJournalDurabilityTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()
  private val scope = Scope("lab", "generation", "note")
  private val base = Base(scope, UUID.randomUUID(), Index(1, "1".repeat(64)))
  private val candidate = Index(2, "2".repeat(64))
  private val point = InkPoints.Builder(1).apply { add(10f, 20f, 0) }.buildOwned()
  private fun addition(n: Long) = Addition(n, "p", 1500f, n, PenStroke(id = "s$n", points = point))
  private fun open(directory: File = folder.root, observe: (Step) -> Unit = {}) =
    InkJournal(directory, scope, observe) { true }

  private fun File.file(extension: String) = listFiles()!!.single { it.extension == extension }
  private val head get() = folder.root.file("head")
  private val records get() = folder.root.file("records")

  @Test fun failedFirstPublicationCanBeRetriedBeforeOrAfterRename() {
    for (cut in listOf(Step.HEAD_SYNCED, Step.RENAMED, Step.DIRECTORY_SYNCED)) {
      val directory = folder.newFolder()
      val interrupted = open(directory) { if (it == cut) throw IOException("Interruption") }
      assertThrows(IOException::class.java) { interrupted.start(base) }
      assertEquals(if (cut == Step.HEAD_SYNCED) null else base, open(directory).read()?.base)
      open(directory).start(base)
      assertEquals(base, open(directory).read()?.base)
    }
  }

  @Test fun failedGroupOrLostConfirmationLeavesOnlyWholeGroupsAndRetryIsDurable() {
    for (cut in Step.entries) {
      val directory = folder.newFolder()
      var fail = false
      val writer = open(directory) {
        if (fail && it == cut) throw IOException("Simulated ENOSPC")
      }.start(base)
      val first = listOf(addition(1))
      val group = listOf(addition(2), addition(3))
      writer.append(first)
      fail = true
      assertThrows(IOException::class.java) { writer.append(group) }
      val installed = cut == Step.RENAMED || cut == Step.DIRECTORY_SYNCED
      assertEquals(cut.name, if (installed) first + group else first, open(directory).read()?.additions)
      fail = false
      writer.append(group)
      assertEquals(first + group, open(directory).read()?.additions)
      assertFalse(directory.listFiles()!!.any { it.extension == "next" })
    }
  }

  @Test fun aTornStagingTailAndIncompleteNextHeadAreNeverCommandsOrReceipts() {
    var fail = false
    val writer = open { if (fail && it == Step.HEAD_SYNCED) throw IOException("Interrupted") }.start(base)
    writer.append(listOf(addition(1)))
    val old = open().read()
    val committedBytes = records.length()
    fail = true
    assertThrows(IOException::class.java) { writer.receipt(1, candidate) }
    val next = folder.root.file("next")
    RandomAccessFile(next, "rw").use { it.setLength(1) }
    RandomAccessFile(records, "rw").use { it.setLength(committedBytes + 4) }
    assertEquals(old, open().read())
    assertEquals(committedBytes + 4, records.length())
    val retry = open().start(base)
    retry.receipt(1, candidate)
    retry.barrier(2)
    val state = requireNotNull(open().read())
    assertEquals(candidate, state.receipts.single().candidate)
    assertEquals(2L, state.barrier)
    assertFalse(next.exists())
  }

  @Test fun aDamagedCommittedTailIsNeverShortenedOrTreatedAsAValidPrefix() {
    val writer = open().start(base)
    writer.append(listOf(addition(1)))
    val first = records.length().toInt()
    writer.append(listOf(addition(2)))
    val data = records.readBytes()
    val marker = head.readBytes()
    val corrupt = listOf(data.copyOf(first), data.copyOf(first + 3), data.copyOf(data.size - 1),
      data.clone().apply { this[first + 12]++ },
      data.clone().apply { ByteBuffer.wrap(this).putInt(first, 1) },
      data.clone().apply { ByteBuffer.wrap(this).putInt(first + 4, Int.MAX_VALUE) })
    for (bytes in corrupt) {
      records.writeBytes(bytes)
      assertThrows(IllegalArgumentException::class.java) { open().read() }
      assertThrows(IllegalArgumentException::class.java) { open().start(base) }
      assertArrayEquals(bytes, records.readBytes())
      assertArrayEquals(marker, head.readBytes())
    }
    records.writeBytes(data)
    assertEquals(listOf(addition(1), addition(2)), open().read()?.additions)
  }

  @Test fun replacingTheRecordsUnderALiveWriterCannotConfirmAnotherCommand() {
    val writer = open().start(base)
    writer.append(listOf(addition(1)))
    val other = folder.newFolder()
    open(other).start(base.copy(session = UUID.randomUUID())).append(listOf(addition(1)))
    val original = head.readBytes()
    Files.move(other.file("records").toPath(), records.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    assertThrows(IllegalArgumentException::class.java) { writer.append(listOf(addition(2))) }
    assertArrayEquals(original, head.readBytes())
  }

  @Test fun aValidChecksumDoesNotAuthorizeUnknownVersionsOrAbsurdLengths() {
    open().start(base).append(listOf(addition(1)))
    val valid = head.readBytes()
    fun reseal(edit: (ByteBuffer) -> Unit): ByteArray {
      val body = valid.copyOf(valid.size - 32)
      edit(ByteBuffer.wrap(body))
      return body + MessageDigest.getInstance("SHA-256").digest(body)
    }
    for (bytes in listOf(valid.copyOf(1), valid.copyOf(valid.size - 1), ByteArray(InkJournalCodec.MAX_HEAD_BYTES + 1),
      reseal { it.putInt(4, 99) }, reseal { it.putInt(it.limit() - 44, Int.MAX_VALUE) },
      reseal { it.putLong(it.limit() - 40, Long.MAX_VALUE) })) {
      head.writeBytes(bytes)
      assertThrows(IllegalArgumentException::class.java) { open().read() }
      assertThrows(IllegalArgumentException::class.java) { open().start(base) }
      assertArrayEquals(bytes, head.readBytes())
    }
    assertTrue(head.delete())
    assertThrows(IllegalArgumentException::class.java) { open().read() }
    assertThrows(IllegalArgumentException::class.java) { open().start(base) }
    assertTrue(records.length() > 0)
  }

  @Test fun revocationTakesPrecedenceOverDecodingAndStopsPublication() {
    var allowed = true
    var revoke = false
    val journal = InkJournal(folder.root, scope, { if (revoke && it == Step.HEAD_SYNCED) allowed = false }) { allowed }
    val writer = journal.start(base)
    writer.append(listOf(addition(1)))
    val original = head.readBytes()
    revoke = true
    assertThrows(SecurityException::class.java) { writer.append(listOf(addition(2))) }
    assertArrayEquals(original, head.readBytes())
    head.writeBytes(byteArrayOf(0))
    assertThrows(SecurityException::class.java) { journal.read() }
    assertThrows(SecurityException::class.java) { journal.start(base) }
    assertThrows(SecurityException::class.java) { writer.receipt(1, candidate) }
    head.writeBytes(original)
    allowed = true
    assertEquals(listOf(addition(1)), journal.read()?.additions)
  }

  // Keep the frame chain and head checksums valid so that structural checks have to catch the error.
  private fun replaceLastBody(previous: InkJournalCodec.Head, edit: (ByteArray) -> Unit) {
    val current = InkJournalCodec.readHead(head.readBytes())
    assertEquals(previous.count + 1, current.count)
    val data = records.readBytes()
    val start = previous.bytes.toInt() + 8
    val body = data.copyOfRange(start, data.size - 32).also(edit)
    val seal = MessageDigest.getInstance("SHA-256").digest(previous.tail.hexToByteArray() + body)
    records.writeBytes(data.copyOf(start) + body + seal)
    head.writeBytes(InkJournalCodec.writeHead(current.copy(tail = seal.toHexString())))
  }

  @Test fun aReceiptWithAnUnrelatedPrefixFailsEvenInAValidPhysicalChain() {
    val writer = open().start(base)
    writer.append(listOf(addition(1), addition(2)))
    val previous = InkJournalCodec.readHead(head.readBytes())
    writer.receipt(1, candidate)
    replaceLastBody(previous) { it[it.lastIndex]++ }
    assertThrows(IllegalArgumentException::class.java) { open().read() }
    assertThrows(IllegalArgumentException::class.java) { open().start(base) }
  }

  @Test fun accessIsCheckedAgainBetweenVerifyingTheFrameAndDecodingItsInk() {
    val writer = open().start(base)
    val previous = InkJournalCodec.readHead(head.readBytes())
    writer.append(listOf(addition(1)))
    val ink = InkBlocks.encode(listOf(addition(1).stroke))
    replaceLastBody(previous) { body ->
      val offset = body.size - ink.size
      assertArrayEquals(ink, body.copyOfRange(offset, body.size))
      ByteBuffer.wrap(body).putInt(offset, 99)
    }
    assertThrows(IllegalArgumentException::class.java) { open().read() }
    assertThrows(SecurityException::class.java) {
      DataInputStream(records.inputStream()).use { input ->
        InkJournalCodec.Cursor(base).read(input, records.length()) { throw SecurityException() }
      }
    }
  }

  @Test fun symbolicLinksCannotRedirectReadingOrPublication() {
    val external = folder.newFolder()
    val alias = folder.root.resolve("alias")
    Files.createSymbolicLink(alias.toPath(), external.toPath())
    assertThrows(IllegalArgumentException::class.java) { open(alias).start(base) }
    assertTrue(external.list()!!.isEmpty())
    val writer = open().start(base)
    writer.append(listOf(addition(1)))
    val outside = external.resolve("other")
    val path = records.toPath()
    val original = Files.readAllBytes(path)
    Files.move(path, outside.toPath())
    Files.createSymbolicLink(path, outside.toPath())
    assertThrows(IllegalArgumentException::class.java) { open().read() }
    assertThrows(IllegalArgumentException::class.java) { writer.append(listOf(addition(2))) }
    assertArrayEquals(original, outside.readBytes())
    Files.delete(path)
    Files.delete(alias.toPath())
  }

  @Test fun separateWritersCannotOverwriteTheCommittedPrefixOrBarrier() {
    val first = open().start(base)
    val second = open().start(base)
    first.append(listOf(addition(1)))
    assertThrows(IllegalArgumentException::class.java) { second.append(listOf(addition(1).copy(updatedAt = 9))) }
    second.append(listOf(addition(2)))
    first.barrier(3)
    assertThrows(IllegalArgumentException::class.java) { second.append(listOf(addition(3))) }
    assertEquals(listOf(addition(1), addition(2)), open().read()?.additions)
    assertEquals(3L, open().read()?.barrier)
  }

  @Test fun cumulativePointBudgetAlsoAppliesAcrossGroupsAndReopening() {
    val max = InkPoints.MAX_POINTS
    val points = InkPoints.Builder(max).apply { repeat(max) { add(0f, 0f, it) } }.buildOwned()
    val writer = open().start(base)
    fun long(n: Long) = addition(n).let { it.copy(stroke = it.stroke.copy(points = points)) }
    val limit = (InkJournalCodec.MAX_POINTS / max).toLong()
    for (n in 1..limit) writer.append(listOf(long(n)))
    val original = head.readBytes()
    assertThrows(IllegalArgumentException::class.java) { open().start(base).append(listOf(long(limit + 1))) }
    assertArrayEquals(original, head.readBytes())
    assertEquals(limit.toInt(), open().read()?.additions?.size)
  }
}
