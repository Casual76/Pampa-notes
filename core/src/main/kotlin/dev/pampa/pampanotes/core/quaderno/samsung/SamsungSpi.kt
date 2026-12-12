package dev.pampa.pampanotes.core.quaderno.samsung

/** Riconosce il solo profilo osservato. Anche a cavallo dei blocchi conserva solo campi numerici. */
internal class SamsungSpi(byteCount: Long) {
  private var remaining = byteCount - HEADER_SIZE
  private var valid = remaining in MIN_PAYLOAD..0xffff_ffffL
  private var headerOffset = 0
  private var width = 0
  private var height = 0
  private val packetBytes = ArrayList<Long>(PACKETS)
  private var packetOffset = 0
  private var length = 0L
  private var bodyLeft = 0L

  fun update(buffer: ByteArray, size: Int) {
    var i = 0
    while (valid && i < size) {
      if (bodyLeft > 0) {
        val skip = minOf(bodyLeft, (size - i).toLong())
        bodyLeft -= skip
        i += skip.toInt()
      } else {
        val byte = buffer[i++].toInt() and 255
        if (headerOffset < HEADER_SIZE) header(byte) else packet(byte)
      }
    }
  }

  private fun header(byte: Int) {
    when (val offset = headerOffset++) {
      in 0..14 -> valid = byte == PREFIX[offset]
      15, 16 -> width = (width shl 8) or byte
      17, 18 -> height = (height shl 8) or byte
      19 -> valid = width > 0 && height > 0 && byte == PACKETS
      20, 21 -> {
        val rows = (height + 63) / 64
        valid = byte == if (offset == 20) rows ushr 8 else rows and 255
      }
      22 -> valid = byte == 0
      23 -> valid = byte == 0xe0
      // La lunghezza totale è u32 LE, a differenza di quelle dei pacchetti.
      in 24..27 -> valid = byte == ((remaining ushr (8 * (offset - 24))).toInt() and 255)
    }
  }

  private fun packet(byte: Int) {
    when (packetOffset++) {
      0 -> valid = packetBytes.size < PACKETS && byte == 0xaa
      1 -> valid = byte == 2
      in 2..5 -> length = (length shl 8) or byte.toLong()
      6, 7 -> valid = byte == 0
      8 -> {
        valid = byte == packetBytes.size && length > PACKET_HEADER && length <= remaining
        if (!valid) return
        packetBytes += length
        remaining -= length
        bodyLeft = length - PACKET_HEADER
        length = 0L
        packetOffset = 0
      }
    }
  }

  fun finish(): SamsungSpiInfo? =
    if (valid && packetBytes.size == PACKETS && remaining == 0L && bodyLeft == 0L) {
      SamsungSpiInfo(width, height, packetBytes)
    } else null

  private companion object {
    const val HEADER_SIZE = 28
    const val PACKETS = 4
    const val PACKET_HEADER = 9
    const val MIN_PAYLOAD = PACKETS * (PACKET_HEADER + 1L)
    val PREFIX = intArrayOf(20, 0, 0, 0, 0xaa, 1, 0, 0, 0, 20, 0, 0, 0, 0, 0)
  }
}
