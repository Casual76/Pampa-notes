package dev.pampa.pampanotes.core.quaderno.replica

import dev.pampa.pampanotes.core.quaderno.conversion.SamsungImport
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Paths
import java.util.UUID
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class ReplicaVolumeTest {
  private class Counter : OutputStream() {
    var count = 0L
      private set
    override fun write(b: Int) { count++ }
    override fun write(b: ByteArray, off: Int, len: Int) { count += len }
    override fun close() = Unit
  }

  @Test fun countOnlyNeverStoreOrTransmitTheReferenceContent() {
    val directory = System.getenv("PAMPA_SDOCX_SAMPLES")
    assumeTrue(!directory.isNullOrBlank())
    val root = Paths.get(directory).toRealPath()
    val pattern = System.getenv("PAMPA_SDOCX_SAMPLE_GLOB") ?: "*.sdocx"
    val files = Files.newDirectoryStream(root, pattern).use { it.take(22) }
    check(files.size == 21)
    val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    val account = UUID.randomUUID()
    val collection = UUID.randomUUID()
    fun bytes(note: NotebookDocument): Long {
      val counter = Counter()
      val address = ReplicaAddress(account, collection, UUID.fromString(note.info.id), UUID.randomUUID(), 1)
      NotebookReplica.send(address, key, note, counter) { ReplicaAccess.ORDINARY }
      return counter.count
    }
    var total = 0L
    var overRow = 0
    var largest = 0L
    var afterChange = 0L
    var packedBytes = 0L
    var packedLargest = 0L
    var sameNotePacked = 0L
    var changeBytes = 0L
    var fullUpdated = 0L
    var overPacked = 0
    var largestChange = 0L
    for (file in files) {
      check(!Files.isSymbolicLink(file) && Files.isRegularFile(file))
      val scratch = Files.createTempDirectory("qn-size-").toFile()
      try {
        val note = SamsungImport.prepare(file.toFile(), scratch).document.copy(revision = 1)
        check(scratch.deleteRecursively())
        val count = bytes(note)
        total += count
        if (count > 1_900_000) overRow++
        val address = ReplicaAddress(account, collection, UUID.fromString(note.info.id), UUID.randomUUID(), 1)
        val packed = ByteArrayOutputStream()
        NotebookReplica.sendCompact(address, key, note, packed) { ReplicaAccess.ORDINARY }
        packedBytes += packed.size()
        packedLargest = maxOf(packedLargest, packed.size().toLong())
        if (packed.size() > 1_900_000) overPacked++
        val received = NotebookReplica.receiveCompact(address, key, packed.toByteArray().inputStream()) {
          ReplicaAccess.ORDINARY
        }
        check(received.pages == note.pages && received.info == note.info)
        check(received.missingMedia == note.assets().map { it.sha256 }.toSet())
        if (count > largest) {
          largest = count
          sameNotePacked = packed.size().toLong()
          val dot = PenStroke(points = InkPoints.Builder(1).apply { add(250f, 230f, 0) }.build())
          val updated = note.pages.toMutableList()
          updated[0] = updated[0].copy(strokes = updated[0].strokes + dot)
          val next = note.copy(pages = updated, revision = 2)
          afterChange = bytes(next)
          val later = address.copy(generation = UUID.randomUUID(), parent = address.generation)
          val compactFull = Counter()
          NotebookReplica.sendCompact(later, key, next, compactFull) { ReplicaAccess.ORDINARY }
          fullUpdated = compactFull.count
          val changes = ByteArrayOutputStream()
          NotebookReplica.sendCompact(later, key, next, changes, ReplicaBase(address, note)) { ReplicaAccess.ORDINARY }
          changeBytes = changes.size().toLong()
          val restored = NotebookReplica.receiveCompact(later, key, changes.toByteArray().inputStream(),
            ReplicaBase(address, received)) { ReplicaAccess.ORDINARY }
          check(restored.pages == next.pages && restored.info == next.info)
          check(restored.missingMedia == received.missingMedia)
          val rename = Counter()
          NotebookReplica.sendCompact(later, key, note.copy(info = note.info.copy(title = "Other title"), revision = 2),
            rename, ReplicaBase(address, note)) { ReplicaAccess.ORDINARY }
          largestChange = rename.count
        }
      } catch (failure: Exception) {
        throw AssertionError("Reference sizing failed: " + failure.javaClass.simpleName)
      } finally {
        if (scratch.exists()) check(scratch.deleteRecursively())
      }
    }
    assertTrue(total > largest && afterChange > largest)
    assertTrue(packedBytes in 1 until total)
    assertTrue(changeBytes in 1 until fullUpdated)
    assertTrue(largestChange in 1 until sameNotePacked)
    println("NOTES=21 PROTOCOL_BYTES=$total LARGEST=$largest WITH_DOT=$afterChange ABOVE_ROW=$overRow " +
      "PACKED=$packedBytes PACKED_MAX=$packedLargest PACKED_ABOVE_ROW=$overPacked " +
      "ORIGINAL_LARGEST_PACKED=$sameNotePacked UPDATED_PACKED=$fullUpdated DOT=$changeBytes TITLE=$largestChange")
  }
}
