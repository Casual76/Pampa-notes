package dev.pampa.pampanotes.core.quaderno.samsung

import java.io.IOException

/** Valori sorgente della nota. Nessuna di queste strutture certifica la resa grafica. */
class SamsungNote internal constructor(
  val version: Int,
  val title: SamsungText,
  val body: SamsungText,
  val strings: Map<Int, String>,
  val voices: List<SamsungVoice>,
)

/** I due estremi grezzi sono candidati. Non autorizzano una sincronizzazione o una riscalatura. */
class SamsungVoice internal constructor(
  val mediaId: Int,
  val label: String,
  val durationLabel: String,
  val candidateStart: Long?,
  val candidateEnd: Long?,
)

class SamsungText internal constructor(
  val value: String,
  val styles: List<SamsungRange>,
  val paragraphs: List<SamsungRange>,
  val sections: List<SamsungSection>,
  val embedded: List<SamsungInline>,
  val defaults: ByteArray,
  val fieldMask: Long,
  val extraFields: ByteArray,
)

/**
 * Intervalli semiaperti. Gli stili di carattere usano unità UTF-16, quelli di paragrafo indici di paragrafo.
 * Si conservano tipo, flag e bit originali anche per gli stili non interpretati.
 * [extra] conserva gli eventuali byte del font successivi a [value], senza decodificarli.
 */
class SamsungRange internal constructor(
  val kind: Int,
  val start: Int,
  val endExclusive: Int,
  val flags: Int,
  val value: Long,
  val paragraph: Boolean,
  val extra: ByteArray? = null,
) {
  private fun style(type: Int) = !paragraph && kind == type
  // Solo il primo byte è booleano. Gli altri bit, incluso il colore della linea, restano in value.
  private fun booleanByte(type: Int): Boolean? {
    if (!style(type)) return null
    return when (value.toInt() and 0xff) {
      0 -> false
      1 -> true
      else -> null
    }
  }

  val candidateTime: Long? get() = value.takeIf { style(19) }
  val candidateSize: Float? get() = Float.fromBits(value.toInt()).takeIf { style(3) && it.isFinite() }
  val candidateArgb: Int? get() = value.toInt().takeIf { style(1) }
  val candidateBold: Boolean? get() = (value != 0L).takeIf { style(5) }
  val candidateItalic: Boolean? get() = (value != 0L).takeIf { style(6) }
  val candidateUnderline: Boolean? get() = booleanByte(7)
  val candidateHighlight: Int? get() = value.toInt().takeIf { style(17) }
  val candidateStrike: Boolean? get() = booleanByte(20)
}

data class SamsungSection(val start: Int, val length: Int)
class SamsungInline internal constructor(
  val group: Int,
  val offset: Int,
  val atPlaceholder: Boolean,
  val element: SamsungElement,
  val extra: ByteArray,
)

/** Tipo indicato dall'estensione nell'indice. Non implica che i byte siano decodificabili. */
enum class SamsungMediaKind { JPEG, PNG, SPI, PDF, AUDIO, OTHER }

class SamsungMedia internal constructor(
  val id: Int,
  val kind: SamsungMediaKind,
  val byteCount: Long,
  internal val entryName: String,
  internal val sha256: ByteArray,
)

/** Le lunghezze includono le intestazioni dei pacchetti. Il contenuto resta opaco. */
data class SamsungSpiInfo(val width: Int, val height: Int, val packetBytes: List<Long>)

/** [spi] è presente solo per una struttura SPI riconosciuta e verificata per intero. */
data class VerifiedMedia(val bytes: Long, val spi: SamsungSpiInfo?)

/** Dimensioni sorgente del foglio intero. Non usarle come dimensioni di una bitmap. */
data class SamsungPage(
  val index: Int,
  val version: Int,
  val width: Int,
  val height: Int,
  val layers: Int,
  val pdf: SamsungPdf?,
  val fieldMask: Int,
)

/** [pageIndex] parte da zero. [indexedPdf] verifica il riferimento, non l'albero del PDF. */
data class SamsungPdf(val mediaId: Int, val pageIndex: Int, val indexedPdf: Boolean)

/** Ordinale progressivo nell'intera pagina, inclusi i gruppi e gli oggetti sconosciuti. */
class SamsungPlacement internal constructor(
  val layer: Int,
  val ordinal: Int,
  val parentOrdinal: Int?,
  val element: SamsungElement,
)

sealed interface SamsungElement
class SamsungUnknown internal constructor(val kind: Int, val byteCount: Int) : SamsungElement
data class SamsungBounds(val left: Double, val top: Double, val right: Double, val bottom: Double)

/**
 * Canali in unità Samsung, senza correzioni o tagli ai margini. Il tempo è il valore iniziale
 * senza segno più gli scarti, senza collegamento implicito con l'audio. [base] conserva la
 * cornice comune per le trasformazioni da verificare. [fields] usa il numero del bit sorgente.
 */
class SamsungStroke internal constructor(
  val bounds: SamsungBounds,
  val base: ByteArray,
  val properties: Long,
  val fields: Map<Int, Int>,
  val penName: String?,
  val x: DoubleArray,
  val y: DoubleArray,
  val pressure: FloatArray,
  val time: LongArray,
  val tilt: FloatArray,
  val orientation: FloatArray,
  val channelTail: ByteArray,
) : SamsungElement {
  val styleId: Int? get() = fields[1]
  val penId: Int? get() = fields[7]
  val argb: Int? get() = fields[2]
  val size: Float? get() = fields[3]?.let { Float.fromBits(it) }
}

data class SamsungCrop(val left: Int, val top: Int, val right: Int, val bottom: Int)
enum class ImageStatus { INDEXED_FILL, MISSING_FILL, UNVERIFIED_CROP, UNRESOLVED_SPI, UNSUPPORTED_FILL }

/**
 * Occorrenza distinta dai byte della risorsa. [candidateOriginalId] non è un sostituto del
 * riempimento: potrebbe esporre i pixel esterni al ritaglio. Le cornici originali conservano
 * anche trasformazioni e maschere di cui non è accertata l'interpretazione.
 */
class SamsungImage internal constructor(
  val bounds: SamsungBounds,
  val fillId: Int?,
  val candidateCrop: SamsungCrop?,
  val candidateOriginalId: Int?,
  val status: ImageStatus,
  val frames: ByteArray,
) : SamsungElement

enum class SdocxFailure { FORMAT, LIMIT, INTEGRITY, UNSUPPORTED_VERSION, UNSUPPORTED_LAYOUT }
class SdocxReadException(val reason: SdocxFailure) : IOException(reason.name)

data class SdocxLimits(
  val maxEntries: Int = 16_384,
  val maxTotalBytes: Long = 1L shl 30,
  val maxMetadataBytes: Int = 8 shl 20,
  val maxPageBytes: Int = 128 shl 20,
  val maxObjectBytes: Int = 4 shl 20,
  val maxLayers: Int = 256,
  val maxObjectsPerPage: Int = 250_000,
  val maxSamplesPerPage: Int = 8_000_000,
  val maxSamplesInText: Int = 250_000,
  val maxDepth: Int = 32,
  val maxTextRecords: Int = 100_000,
)
