package dev.pampa.pampanotes.core.quaderno.search

import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.CancellationException
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SearchSpoolTest {
  @get:Rule val temp = TemporaryFolder()

  // Solo nelle prove: ispeziona il descrittore anonimo e simula un troncamento.
  private fun SearchSpool.handle() = SearchSpool::class.java.getDeclaredField("file").run {
    isAccessible = true
    get(this@handle) as RandomAccessFile?
  }

  @Test fun lazyAnonymousFileClosesOnLastReleaseClearAndClose() {
    val directory = temp.newFolder()
    SearchSpool(directory).use { spool ->
      assertNull(spool.handle())
      val empty = spool.write {}
      assertNull(spool.handle())
      val first = spool.write {
        it.write(ByteArray(8192))
        assertTrue(directory.list()!!.isEmpty())
      }
      val file = spool.handle()!!
      val second = spool.write { it.writeInt(7) }
      assertSame(file, spool.handle())
      assertTrue(directory.list()!!.isEmpty())
      spool.release(first)
      assertTrue(file.fd.valid())
      spool.release(second)
      assertFalse(file.fd.valid())
      assertEquals(-1, spool.read(empty) { it.read() })
      val old = spool.write { it.writeInt(8) }
      val beforeClear = spool.handle()!!
      spool.clear()
      assertFalse(beforeClear.fd.valid())
      val fresh = spool.write { it.writeInt(9) }
      assertThrows(IllegalStateException::class.java) { spool.read(old) { it.readInt() } }
      assertThrows(IllegalStateException::class.java) { spool.read(empty) { it.read() } }
      assertEquals(9, spool.read(fresh) { it.readInt() })
      val last = spool.handle()!!
      spool.close()
      assertFalse(last.fd.valid())
      assertThrows(IllegalStateException::class.java) { spool.read(fresh) { it.readInt() } }
      assertThrows(IllegalStateException::class.java) { spool.write {} }
    }
    assertTrue(directory.list()!!.isEmpty())
  }

  @Test fun exactBoundsForEmptyPartialAndMultiPageReads() {
    val bytes = Random(21).nextBytes(12_370)
    SearchSpool(temp.root).use { spool ->
      val empty = spool.write {}
      val record = spool.write {
        it.writeByte(255)
        it.write(bytes, 2, bytes.size - 4)
        it.writeUTF("città 📝")
      }
      spool.write { it.writeLong(-1L) }
      spool.read(empty) {
        assertEquals(0, it.read(bytes, 0, 0))
        assertEquals(-1, it.read())
      }
      assertThrows(IOException::class.java) { spool.read(record) { it.readByte() } }
      assertThrows(EOFException::class.java) { spool.read(record) { it.readFully(ByteArray(13_000)) } }
      repeat(2) {
        spool.read(record) {
          assertEquals(255, it.read())
          val copy = ByteArray(bytes.size - 4)
          it.readFully(copy)
          assertArrayEquals(bytes.copyOfRange(2, bytes.size - 2), copy)
          assertEquals("città 📝", it.readUTF())
          assertEquals(0, it.available())
          assertEquals(-1, it.read())
        }
      }
    }
  }

  @Test fun staleForeignAndEscapedReferencesCannotAccessReusedSpace() {
    SearchSpool(temp.root).use { spool ->
      SearchSpool(temp.root).use { other ->
        lateinit var escaped: DataOutputStream
        val old = spool.write {
          escaped = it
          it.writeInt(1)
        }
        val neighbor = spool.write { it.writeInt(2) }
        val foreign = other.write { it.writeInt(3) }
        val input = spool.read(old) {
          it.readInt()
          it
        }
        spool.release(old)
        val fresh = spool.write { it.writeInt(4) }
        spool.release(old)
        spool.release(foreign)
        assertThrows(IllegalStateException::class.java) { spool.read(old) { it.readInt() } }
        assertThrows(IllegalStateException::class.java) { spool.read(foreign) { it.readInt() } }
        assertThrows(IllegalStateException::class.java) { input.read() }
        assertThrows(IllegalStateException::class.java) { escaped.writeInt(5) }
        assertEquals(2, spool.read(neighbor) { it.readInt() })
        assertEquals(3, other.read(foreign) { it.readInt() })
        assertEquals(4, spool.read(fresh) { it.readInt() })
      }
    }
  }

  @Test fun interruptedCodecsPropagateAndRollBackOnlyUnpublishedPages() {
    val cancelled = CancellationException("interrotto")
    val failure = IOException("codec")
    val bytes = ByteArray(32_768) { it.toByte() }
    SearchSpool(temp.root).use { spool ->
      assertSame(cancelled, assertThrows(CancellationException::class.java) {
        spool.write {
          it.write(bytes)
          throw cancelled
        }
      })
      assertNull(spool.handle())
      val keep = spool.write { it.writeLong(42) }
      assertSame(failure, assertThrows(IOException::class.java) {
        spool.write {
          it.write(bytes)
          throw failure
        }
      })
      val length = spool.handle()!!.length()
      val record = spool.write { it.write(bytes) }
      assertEquals(length, spool.handle()!!.length())
      assertSame(cancelled, assertThrows(CancellationException::class.java) {
        spool.read(record) {
          it.readInt()
          throw cancelled
        }
      })
      assertSame(failure, assertThrows(IOException::class.java) {
        spool.read(record) { throw failure }
      })
      assertEquals(42L, spool.read(keep) { it.readLong() })
      spool.read(record) { assertArrayEquals(bytes, it.readBytes()) }
    }
  }

  @Test fun failedOpenAndTruncatedPageAreIoErrors() {
    val directory = temp.newFile()
    SearchSpool(directory).use { spool ->
      assertThrows(IOException::class.java) { spool.write { it.writeInt(1) } }
      assertTrue(directory.delete() && directory.mkdir())
      val keep = spool.write { it.writeLong(17) }
      val record = spool.write { it.write(ByteArray(8193)) }
      val file = spool.handle()!!
      file.setLength(file.length() - 1)
      assertThrows(EOFException::class.java) {
        spool.read(record) { it.readFully(ByteArray(8193)) }
      }
      assertEquals(17L, spool.read(keep) { it.readLong() })
      spool.release(record)
      val next = spool.write { it.writeLong(18) }
      assertEquals(18L, spool.read(next) { it.readLong() })
    }
  }

  @Test fun failedWriteCannotPublishAnIncompleteRecordEvenIfTheCodecCatchesTheError() {
    val page = ByteArray(4096)
    SearchSpool(temp.root).use { spool ->
      lateinit var cause: IOException
      val error = assertThrows(IOException::class.java) {
        spool.write { out ->
          out.write(page)
          spool.handle()!!.close()
          cause = assertThrows(IOException::class.java) { out.write(page) }
        }
      }
      assertSame(cause, error)
      assertNull(spool.handle())
      val record = spool.write { it.writeInt(123) }
      assertEquals(123, spool.read(record) { it.readInt() })
    }
  }

  @Test fun thousandsOfUnevenUpdatesReuseHolesBetweenLiveRecords() {
    val random = Random(343)
    SearchSpool(temp.root).use { spool ->
      val live = List(12) { ByteArray(0) to spool.write {} }.toMutableList()
      repeat(4000) {
        val i = random.nextInt(live.size)
        val (expected, old) = live[i]
        spool.read(old) { assertArrayEquals(expected, it.readBytes()) }
        val bytes = random.nextBytes(random.nextInt(24_577))
        live[i] = bytes to spool.write { it.write(bytes) }
        spool.release(old)
      }
      // Al massimo 13 record simultanei, ciascuno di non più di 24 KiB.
      assertTrue(spool.handle()!!.length() <= 13L * 24 * 1024)
      for ((bytes, record) in live) {
        spool.read(record) { assertArrayEquals(bytes, it.readBytes()) }
        spool.release(record)
      }
      assertNull(spool.handle())
    }
  }

  @Test fun streamsExactly32MiBAndRejectsAnExtraByte() {
    // Eseguibile anche con heap JVM di 16 MiB.
    val chunk = Random(16).nextBytes(8192 - 4)
    SearchSpool(temp.root).use { spool ->
      fun fill(out: DataOutputStream) {
        repeat(4096) {
          out.writeInt(it)
          out.write(chunk)
        }
      }
      assertThrows(IOException::class.java) {
        spool.write {
          fill(it)
          it.writeByte(1)
        }
      }
      assertNull(spool.handle())
      val record = spool.write(::fill)
      val read = ByteArray(chunk.size)
      spool.read(record) { input ->
        repeat(4096) {
          assertEquals(it, input.readInt())
          input.readFully(read)
          assertArrayEquals(chunk, read)
        }
      }
    }
  }
}
