package dev.pampa.pampanotes.core.quaderno.backup

import dev.pampa.pampanotes.core.quaderno.backup.BackupKind.CONTENT
import dev.pampa.pampanotes.core.quaderno.backup.BackupKind.MANIFEST
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.FileAlreadyExistsException
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BackupObjectsTest {
  @get:Rule val folder = TemporaryFolder()
  private val account = UUID.randomUUID()
  private val library = UUID.randomUUID()
  private val id = UUID.randomUUID()
  private val key = newKey()
  private var allowed = true
  private val objects by lazy { store() }
  private val file get() = folder.root.resolve("$id.obj")

  private fun newKey() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

  private fun store(account: UUID = this.account, library: UUID = this.library, key: SecretKey = this.key) =
    BackupObjects(folder.root, account, library, key) { allowed }

  @Test fun oneByteManifestIsImmutableAndTheCallerKeepsItsStream() {
    objects.put(id, MANIFEST, 1) { it.write(255) }
    assertThrows(FileAlreadyExistsException::class.java) {
      objects.put(id, CONTENT, 1) { it.write(0) }
    }
    assertEquals(listOf(file), folder.root.listFiles()!!.toList())
    val output = object : ByteArrayOutputStream() {
      override fun close() = fail("Caller owns the output")
    }
    store().read(id, MANIFEST, 1, output)
    assertArrayEquals(byteArrayOf(-1), output.toByteArray())
  }

  @Test fun irregularWritesRoundTripMoreThanFortyMiBInFixedBlocks() {
    val source = ByteArray(100_003) { (it * 17).toByte() }
    val rounds = 430
    val size = rounds * source.size.toLong()
    val expected = MessageDigest.getInstance("SHA-256")
    objects.put(id, CONTENT, size) { out ->
      repeat(rounds) {
        source[0] = it.toByte()
        expected.update(source)
        out.write(source[0].toInt())
        out.write(source, 1, source.size - 1)
        out.flush()
      }
    }
    val actual = MessageDigest.getInstance("SHA-256")
    var received = 0L
    store().read(id, CONTENT, size, object : OutputStream() {
      override fun write(value: Int) = fail("Expected a block")
      override fun write(bytes: ByteArray, off: Int, len: Int) {
        assertEquals(minOf(BLOCK.toLong(), size - received), len.toLong())
        actual.update(bytes, off, len)
        received += len
      }
    })
    assertEquals(size, received)
    assertArrayEquals(expected.digest(), actual.digest())
  }

  @Test fun keyAccountLibraryIdAndKindAreRequiredBeforeAnyPlaintextIsReleased() {
    val text = "Manifesto privato di laboratorio"
    val plain = text.encodeToByteArray()
    val size = plain.size.toLong()
    objects.put(id, MANIFEST, size) { it.write(plain) }
    assertFalse(file.readBytes().decodeToString().contains(text))
    val other = UUID.randomUUID()
    file.copyTo(folder.root.resolve("$other.obj"))
    fun reject(reader: BackupObjects, name: UUID = id, kind: BackupKind = MANIFEST) {
      val sink = ByteArrayOutputStream()
      assertThrows(AEADBadTagException::class.java) { reader.read(name, kind, size, sink) }
      assertEquals(0, sink.size())
    }
    reject(store(key = newKey()))
    reject(store(account = other))
    reject(store(library = other))
    reject(objects, name = other)
    reject(objects, kind = CONTENT)
  }

  @Test fun freshIvsAndAuthenticatedPositionsSizesAndTagsProtectEvenIdenticalBlocks() {
    val block = ByteArray(BLOCK) { 42 }
    val size = 2L * BLOCK
    objects.put(id, CONTENT, size) { out -> repeat(2) { out.write(block) } }
    val saved = file.readBytes()
    val record = BLOCK + 12 + 16
    assertEquals(2 * record, saved.size)
    assertFalse(saved.copyOf(12).contentEquals(saved.copyOfRange(record, record + 12)))

    fun reject(bytes: ByteArray, declared: Long = size, verified: Int = 0) {
      file.writeBytes(bytes)
      val sink = ByteArrayOutputStream()
      assertThrows(AEADBadTagException::class.java) { objects.read(id, CONTENT, declared, sink) }
      assertEquals(verified, sink.size())
    }
    reject(saved.copyOf(record), declared = BLOCK.toLong())
    reject(saved.clone().apply { saved.copyInto(this, 0, record) })
    reject(saved.clone().apply { this[0] = (this[0].toInt() xor 1).toByte() })
    reject(saved.clone().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }, verified = BLOCK)
  }

  @Test fun truncatedAndExtendedObjectsFailEvenWithAnIntactFirstBlock() {
    val size = BLOCK + 5L
    objects.put(id, CONTENT, size) { it.write(ByteArray(size.toInt())) }
    val saved = file.readBytes()
    for (bytes in listOf(saved.copyOf(0), saved.copyOf(saved.size - 1), saved + 0)) {
      file.writeBytes(bytes)
      assertThrows(IOException::class.java) { objects.read(id, CONTENT, size, ByteArrayOutputStream()) }
    }
  }

  @Test fun sizeBoundsAndProducerFailuresLeaveNoObjectOrTemporaryFile() {
    val max = 64L shl 30
    for (invalid in listOf(-1L, 0L, max + 1, Long.MAX_VALUE)) {
      assertThrows(IllegalArgumentException::class.java) {
        objects.put(UUID.randomUUID(), CONTENT, invalid) { fail("Unexpected producer") }
      }
      assertThrows(IllegalArgumentException::class.java) {
        objects.read(id, CONTENT, invalid, ByteArrayOutputStream())
      }
    }
    assertThrows(IllegalArgumentException::class.java) {
      objects.put(UUID.randomUUID(), CONTENT, 2) { it.write(1) }
    }
    assertThrows(IllegalArgumentException::class.java) {
      objects.put(UUID.randomUUID(), CONTENT, 1) { it.write(byteArrayOf(1, 2)) }
    }
    assertThrows(IOException::class.java) {
      objects.put(id, CONTENT, max) {
        it.write(ByteArray(BLOCK) { 73 })
        assertFalse(file.exists())
        val partial = folder.root.listFiles()!!.single()
        assertFalse(partial.readBytes().decodeToString().contains("I".repeat(64)))
        throw IOException("Interrupted producer")
      }
    }
    assertTrue(folder.root.list()!!.isEmpty())
  }

  @Test fun aCaughtOverflowCannotPublishAnOtherwiseCompleteObject() {
    assertThrows(IllegalArgumentException::class.java) {
      objects.put(id, CONTENT, 1) { out ->
        out.write(1)
        assertThrows(IllegalArgumentException::class.java) { out.write(2) }
      }
    }
    assertTrue(folder.root.list()!!.isEmpty())
  }

  @Test fun denialAndRevocationBlockWritingAndPublication() {
    allowed = false
    assertThrows(SecurityException::class.java) { objects.checkAccess() }
    assertThrows(SecurityException::class.java) {
      objects.put(UUID.randomUUID(), CONTENT, 1) { fail("Unexpected producer") }
    }
    assertThrows(SecurityException::class.java) { objects.read(id, CONTENT, 1, ByteArrayOutputStream()) }
    for (revokeBeforeLast in listOf(true, false)) {
      allowed = true
      assertThrows(SecurityException::class.java) {
        objects.put(UUID.randomUUID(), CONTENT, 2L * BLOCK) { out ->
          val block = ByteArray(BLOCK)
          out.write(block)
          if (revokeBeforeLast) allowed = false
          out.write(block)
          if (revokeBeforeLast) fail("Continued after revocation")
          allowed = false
        }
      }
      assertTrue(folder.root.list()!!.isEmpty())
    }
  }

  @Test fun revocationInTheSinkStopsTheNextBlockAndAlsoInvalidatesTheFinalRead() {
    for (blocks in 1..2) {
      allowed = true
      val name = UUID.randomUUID()
      val size = blocks * BLOCK.toLong()
      objects.put(name, CONTENT, size) { it.write(ByteArray(size.toInt())) }
      val sink = object : ByteArrayOutputStream() {
        override fun write(bytes: ByteArray, off: Int, len: Int) {
          super.write(bytes, off, len)
          allowed = false
        }
      }
      assertThrows(SecurityException::class.java) { objects.read(name, CONTENT, size, sink) }
      assertEquals(BLOCK, sink.size())
    }
  }

  private companion object {
    const val BLOCK = 256 * 1024
  }
}
