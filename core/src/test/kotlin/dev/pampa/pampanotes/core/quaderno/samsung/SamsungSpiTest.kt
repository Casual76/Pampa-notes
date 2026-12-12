package dev.pampa.pampanotes.core.quaderno.samsung

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Test

class SamsungSpiTest {
  private val fixture = SamsungFixture()

  private fun spi(
    width: Int = 2133,
    height: Int = 1600,
    lengths: List<Int> = listOf(10, 11, 12, 13),
  ): ByteArray {
    val data = ByteBuffer.allocate(28 + lengths.sum())
    data.order(ByteOrder.LITTLE_ENDIAN).putInt(20)
    data.put(byteArrayOf(0xaa.toByte(), 1, 0, 0, 0, 20, 0, 0, 0, 0, 0))
    data.order(ByteOrder.BIG_ENDIAN).putShort(width.toShort()).putShort(height.toShort())
    data.put(4).putShort(((height + 63) / 64).toShort()).putShort(0xe0)
    data.order(ByteOrder.LITTLE_ENDIAN).putInt(lengths.sum())
    data.order(ByteOrder.BIG_ENDIAN)
    lengths.forEachIndexed { index, length ->
      data.putShort(0xaa02.toShort()).putInt(length).putShort(0).put(index.toByte())
      repeat(length - 9) { data.put(it.toByte()) }
    }
    return data.array()
  }

  private fun copy(data: ByteArray, expected: SamsungSpiInfo?, name: String = "test.spi") = with(fixture) {
    zip(entries(media = mapOf(1 to (name to data)))) {
      val target = ByteArrayOutputStream()
      val reader = SdocxReader(it)
      val verified = reader.copyMedia(1, target)
      assertArrayEquals(data, target.toByteArray())
      assertEquals(data.size.toLong(), verified.bytes)
      assertEquals(expected, verified.spi)
      assertEquals(verified, reader.copyMedia(1))
    }
  }

  @Test fun recognizesUnsignedDimensionsAndInclusiveLengthsOnlyForSpi() {
    for ((width, height) in listOf(2133 to 1600, 1080 to 2290, 1600 to 3393, 1 to 1, 65535 to 65535)) {
      copy(spi(width, height), SamsungSpiInfo(width, height, listOf(10L, 11L, 12L, 13L)))
    }
    copy(spi(), null, "other.png")
  }

  @Test fun handlesEverySplitOfAPacketHeaderAndBodiesSpanningSeveralBuffers() {
    val block = 64 * 1024
    for (split in 0..9) {
      val lengths = listOf(block - 28 - split, 2 * block + 5, 10, 11)
      val data = spi(lengths = lengths)
      copy(data, SamsungSpiInfo(2133, 1600, lengths.map { it.toLong() }))
      data[block - split + 8] = 0
      copy(data, null)
    }
  }

  @Test fun acceptsTheFullUnsignedPayloadOnlyWhenTheLastBodyIsComplete() {
    val payload = 0xffff_ffffL
    val lastLength = payload - 10 - 11 - 12
    val data = spi()
    ByteBuffer.wrap(data).putInt(24, -1).putInt(28 + 10 + 11 + 12 + 2, lastLength.toInt())
    val parser = SamsungSpi(28 + payload)
    val block = ByteArray(64 * 1024)
    for (byte in data) {
      block[0] = byte
      parser.update(block, 1)
    }
    // Simula il resto del corpo riutilizzando sempre lo stesso blocco.
    var left = 28 + payload - data.size
    while (left > 1) {
      val size = minOf(left - 1, block.size.toLong()).toInt()
      parser.update(block, size)
      left -= size
    }
    assertNull(parser.finish())
    parser.update(block, 1)
    assertEquals(SamsungSpiInfo(2133, 1600, listOf(10L, 11L, 12L, lastLength)), parser.finish())
  }

  @Test fun rejectsBadHeadersWithoutChangingOpaqueBytes() {
    for (offset in (0..14) + (19..27) + (28..36)) {
      val data = spi()
      data[offset] = (data[offset].toInt() xor 1).toByte()
      copy(data, null)
    }
    copy(spi(width = 0), null)
    copy(spi(height = 0), null)
    copy(byteArrayOf(), null)
    copy(spi().copyOf(27), null)
  }

  @Test fun requiresExactlyFourNonemptyPacketsCoveringTheDeclaredPayload() {
    copy(spi(lengths = listOf(20, 20, 20)), null)
    copy(spi(lengths = listOf(10, 11, 12, 13, 14)), null)
    copy(spi(lengths = listOf(10, 11, 12, 9)), null)
    val last = 28 + 10 + 11 + 12
    for (length in listOf(0, 8, 12, 14, Int.MAX_VALUE, Int.MIN_VALUE, -1)) {
      val data = spi()
      ByteBuffer.wrap(data).putInt(last + 2, length)
      copy(data, null)
    }
    val truncated = spi().copyOf(last + 8)
    ByteBuffer.wrap(truncated).order(ByteOrder.LITTLE_ENDIAN).putInt(24, truncated.size - 28)
    copy(truncated, null)
  }

  @Test fun unknownSpiStillRequiresBothShaAndCrc() = with(fixture) {
    val data = spi().apply { this[0] = 0 }
    val members = entries(media = mapOf(1 to ("bad.spi" to data)))
    members["media/bad.spi"] = data.copyOf().apply { this[lastIndex] = 99 }
    zip(members) { zip ->
      // I byte alterati corrispondono al CRC dello ZIP, quelli iniziali allo SHA dell'indice.
      val sha = assertThrows(SdocxReadException::class.java) { SdocxReader(zip).copyMedia(1) }
      assertEquals(SdocxFailure.INTEGRITY, sha.reason)
      val wrongCrc = object : ZipFile(zip.name) {
        override fun getInputStream(entry: ZipEntry) =
          if (entry.name == "media/bad.spi") data.inputStream() else super.getInputStream(entry)
      }
      wrongCrc.use {
        val crc = assertThrows(SdocxReadException::class.java) { SdocxReader(it).copyMedia(1) }
        assertEquals(SdocxFailure.INTEGRITY, crc.reason)
      }
    }
  }
}
