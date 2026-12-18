package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VerifiedInkTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()
  private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
  private val stroke = PenStroke(id = "s", points = InkPoints.Builder(6500).apply {
    repeat(6500) { i -> add(50f + i / 3, 45f, i * 4, .35f, .52f, 1.05f) }
  }.buildOwned(), storedAttributes = listOf("next" to "preserved"))
  private val payload = InkBlocks.encode(listOf(stroke))
  private val digest = hash(payload)

  private fun archive(bytes: ByteArray = payload, stored: Boolean = false, name: String = digest): File {
    val result = folder.newFile()
    ZipOutputStream(result.outputStream()).use { zip ->
      val blob = ZipEntry(NotebookArchive.blob(name))
      if (stored) {
        blob.method = ZipEntry.STORED
        blob.size = bytes.size.toLong()
        blob.crc = CRC32().apply { update(bytes) }.value
      }
      zip.putNextEntry(blob)
      zip.write(bytes)
      zip.closeEntry()
    }
    return result
  }

  private fun budget() = InkBlocks.Budget(1, stroke.points.size)

  @Test fun storedAndCompressedZipEntriesChargeTheExactDecodedBudget() {
    for (stored in listOf(false, true)) ZipFile(archive(stored = stored)).use { zip ->
      val budget = budget()
      var checks = 0
      val block = VerifiedInk.read(zip, digest, budget) { checks++ }
      assertEquals(listOf(stroke), block.strokes)
      assertEquals(digest, block.digest)
      assertEquals(payload.size, block.size)
      assertTrue(checks >= 4)
      assertEquals(0, budget.points)
      assertEquals(0, budget.strokes)
      assertThrows(IllegalArgumentException::class.java) { VerifiedInk.read(zip, digest, budget, block) {} }
    }
  }

  @Test fun everyReusedGroupStillReadsVerifiesAndChargesTheNewBytes() {
    val known = ZipFile(archive()).use { VerifiedInk.read(it, digest, budget()) {} }
    ZipFile(archive(stored = true)).use { zip ->
      val budget = budget()
      val reused = VerifiedInk.read(zip, digest, budget, known) {}
      assertSame(known, reused)
      assertEquals(0, budget.strokes)
      assertEquals(0, budget.points)
      val short = InkBlocks.Budget(2, 6499)
      assertThrows(IllegalArgumentException::class.java) { VerifiedInk.read(zip, digest, short, known) {} }
      val other = InkBlocks.encode(listOf(stroke.copy(id = "t")))
      val unrelated = ZipFile(archive(other, name = hash(other))).use { VerifiedInk.read(it, hash(other), budget()) {} }
      assertNotSame(unrelated, VerifiedInk.read(zip, digest, budget(), unrelated) {})
      assertThrows(UnsupportedOperationException::class.java) { (known.strokes as MutableList).clear() }
      assertThrows(UnsupportedOperationException::class.java) { (known.strokes.single().storedAttributes as MutableList).clear() }
    }
    val replaced = payload.copyOf().apply { this[lastIndex] = 65 }
    ZipFile(archive(replaced)).use { zip ->
      for (prior in listOf(null, known)) {
        val budget = budget()
        assertThrows(IllegalArgumentException::class.java) { VerifiedInk.read(zip, digest, budget, prior) {} }
        assertEquals(1, budget.strokes)
        assertEquals(6500, budget.points)
      }
    }
  }

  @Test fun zipCrcIsIndependentOfTheLogicalHashOnNewAndRememberedGroups() {
    val target = archive(stored = true)
    val existing = ZipFile(target).use { VerifiedInk.read(it, digest, budget()) {} }
    val bytes = target.readBytes()
    val directory = (bytes.size - 46 downTo 0).first { offset ->
      bytes[offset] == 80.toByte() && bytes[offset + 1] == 75.toByte() &&
        bytes[offset + 2] == 1.toByte() && bytes[offset + 3] == 2.toByte()
    }
    bytes[directory + 16] = (bytes[directory + 16].toInt() xor 1).toByte()
    target.writeBytes(bytes)
    ZipFile(target).use { zip ->
      for (prior in listOf(null, existing)) {
        val problem = runCatching { VerifiedInk.read(zip, digest, budget(), prior) {} }.exceptionOrNull()
        assertTrue(problem is IllegalArgumentException || problem is IOException)
      }
    }
  }

  @Test fun aCancelledReadCannotReturnOrChargeAnUnverifiedGroup() {
    ZipFile(archive()).use { zip ->
      val known = VerifiedInk.read(zip, digest, budget()) {}
      for (prior in listOf(null, known)) {
        var calls = 0
        val budget = budget()
        assertThrows(CancellationException::class.java) {
          VerifiedInk.read(zip, digest, budget, prior) { if (++calls == 3) throw CancellationException() }
        }
        assertEquals(1, budget.strokes)
        assertEquals(6500, budget.points)
      }
      assertThrows(IllegalArgumentException::class.java) { VerifiedInk.read(zip, "bad", budget()) {} }
      assertThrows(IllegalArgumentException::class.java) { VerifiedInk.read(zip, "a".repeat(64), budget()) {} }
    }
  }

  @Test fun limitsApplyBeforeAllocatingOrConsideringAReusedGroup() {
    for (bytes in listOf(ByteArray(0), ByteArray(InkBlocks.MAX_BYTES + 1))) {
      ZipFile(archive(bytes)).use { zip ->
        assertThrows(IllegalArgumentException::class.java) { VerifiedInk.read(zip, digest, budget()) {} }
      }
    }
  }
}
