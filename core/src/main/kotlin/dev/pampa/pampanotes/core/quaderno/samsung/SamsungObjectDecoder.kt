package dev.pampa.pampanotes.core.quaderno.samsung

/** La stessa catena di cornici compare sulla pagina e dentro il testo. */
internal class SamsungObjectDecoder(
  private val strings: Map<Int, String>,
  private val media: Map<Int, SamsungMedia>,
  private var samplesLeft: Int,
  private val checkCancelled: () -> Unit,
) {
  fun decode(kind: Int, bytes: ByteArray): SamsungElement {
    if (kind != 1 && kind != 3) return SamsungUnknown(kind, bytes.size)
    val data = Binary(bytes)
    val base = data.frame(0)
    // Rettangolo in quattro double nella parte fissa della base, prima dei campi opzionali.
    supported(data.position - base.flex.size == 105)
    val rect = Binary(bytes)
    rect.skip(68)
    val bounds = SamsungBounds(rect.double(), rect.double(), rect.double(), rect.double())
    val element = if (kind == 1) {
      val rawBase = bytes.copyOf(data.position)
      stroke(data.frame(1), bounds, rawBase)
    } else {
      data.frame(6)
      image(data.frame(7), data.frame(3), bounds, bytes)
    }
    data.end()
    return element
  }

  private fun image(
    shape: SamsungFrame,
    image: SamsungFrame,
    bounds: SamsungBounds,
    raw: ByteArray,
  ): SamsungImage {
    // Non usare un offset relativo al primo campo se la maschera ne antepone altri.
    val fill = if (shape.fields and 0x3fL == 0x20L) {
      val record = shape.flex.block()
      if (record.short() == 2) record.int() else null
    } else null
    supported(!image.has(0))
    val hasCrop = image.has(1)
    val crop = if (hasCrop) {
      val data = image.flex
      SamsungCrop(data.int(), data.int(), data.int(), data.int())
    } else null
    val original = if (hasCrop && image.has(18) && image.fields ushr 19 == 0L) {
      val data = image.flex
      data.skip(data.remaining - 4)
      data.int()
    } else null
    val kind = media[fill]?.kind
    val status = when {
      fill == null -> ImageStatus.UNSUPPORTED_FILL
      kind == null -> ImageStatus.MISSING_FILL
      crop != null -> ImageStatus.UNVERIFIED_CROP
      kind == SamsungMediaKind.SPI -> ImageStatus.UNRESOLVED_SPI
      kind == SamsungMediaKind.PNG || kind == SamsungMediaKind.JPEG -> ImageStatus.INDEXED_FILL
      else -> ImageStatus.UNSUPPORTED_FILL
    }
    return SamsungImage(bounds, fill, crop, original, status, raw)
  }

  private fun stroke(
    frame: SamsungFrame,
    bounds: SamsungBounds,
    rawBase: ByteArray,
  ): SamsungStroke {
    val data = frame.fixed
    val n = data.short()
    expect(n > 0)
    budget(n <= samplesLeft)
    samplesLeft -= n
    val compressed = frame.properties and 1L != 0L
    val channelBytes = if (compressed) 32 + 12 * (n - 1) else 32 * n
    expect(data.remaining >= channelBytes)
    supported(data.remaining == channelBytes || data.remaining == channelBytes + 2)
    val fields = mutableMapOf<Int, Int>()
    for (bit in 0..63) if (frame.has(bit)) fields[bit] = frame.flex.int()
    frame.flex.end()
    fields[3]?.let { expect(Float.fromBits(it).isFinite()) }

    val x = DoubleArray(n)
    val y = DoubleArray(n)
    for (i in 0 until n) {
      if (i % 1024 == 0) checkCancelled()
      if (i == 0 || !compressed) {
        x[i] = data.double()
        y[i] = data.double()
      } else {
        x[i] = x[i - 1] + delta(data.short()) / 32.0
        y[i] = y[i - 1] + delta(data.short()) / 32.0
      }
    }
    // Solo x/y sono intercalati. Ciascun canale successivo ricomincia dal proprio valore assoluto.
    val pressure = scalar(data, n, compressed)
    // Interpretazione osservata: u32 iniziale e incrementi u16. Nessuna conversione di unità.
    val time = LongArray(n)
    for (i in 0 until n) {
      time[i] = if (i == 0 || !compressed) data.uint() else time[i - 1] + data.short()
    }
    val tilt = scalar(data, n, compressed)
    val orientation = scalar(data, n, compressed)
    return SamsungStroke(
      bounds, rawBase, frame.properties, fields, strings[fields[7]], x, y, pressure,
      time, tilt, orientation, data.bytes(),
    )
  }

  private fun scalar(data: Binary, n: Int, compressed: Boolean): FloatArray {
    var value = 0.0
    return FloatArray(n) { i ->
      value = if (i == 0 || !compressed) data.float().toDouble() else value + delta(data.short()) / 4096.0
      value.toFloat()
    }
  }

  private fun delta(word: Int): Int = if (word and 0x8000 == 0) word else -(word and 0x7fff)
}
