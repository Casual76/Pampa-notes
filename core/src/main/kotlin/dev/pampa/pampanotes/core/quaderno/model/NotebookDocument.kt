@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package dev.pampa.pampanotes.core.quaderno.model

import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import java.util.UUID
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encoding.Decoder

fun newId(): String = UUID.randomUUID().toString()

enum class Paper { PLAIN, RULED, GRID, DOTS }
enum class Brush { FOUNTAIN, MONOLINE, PENCIL, HIGHLIGHTER, BRUSH, TAPE }
enum class Cover { COAST, HILLS, NIGHT, SUNRISE, BOTANICAL, GEOMETRIC, PAPER_CRAFT, AURORA }

@Serializable
data class NoteInfo(
  val id: String = newId(),
  val title: String = "",
  val folderId: String = ROOT,
  val createdAt: Long = System.currentTimeMillis(),
  val updatedAt: Long = createdAt,
  val pinned: Boolean = false,
  val tags: Set<String> = emptySet(),
  val cover: Cover? = null,
  val conversion: ConversionNotice? = null,
  @EncodeDefault(EncodeDefault.Mode.NEVER) val trashedAt: Long? = null,
  /** D54 · Nota bloccata con impronta o PIN: nascosta da anteprime, miniature, ricerca, Aria e appunti di sistema. */
  @EncodeDefault(EncodeDefault.Mode.NEVER) val locked: Boolean = false,
  /** NUCLEO §5.1 · Tipo di documento nel contenitore (`note` di serie, omesso dal JSON; futuri `sheet`, `slides`, ecc.). */
  @EncodeDefault(EncodeDefault.Mode.NEVER) val kind: String = DocumentKind.NOTE,
) {
  init {
    require(DocumentKind.isValid(kind)) { "Invalid document kind: $kind" }
  }

  companion object {
    const val ROOT = "root"
  }
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ConversionPageIssue(
  val pageIndex: Int,
  @EncodeDefault(EncodeDefault.Mode.NEVER) val missingImages: Int = 0,
  @EncodeDefault(EncodeDefault.Mode.NEVER) val skippedObjects: Int = 0,
  @EncodeDefault(EncodeDefault.Mode.NEVER) val warnings: List<String> = emptyList(),
) {
  init {
    require(pageIndex in 0 until NotebookDocument.MAX_PAGES)
    require(missingImages >= 0 && skippedObjects >= 0)
    require(warnings.size <= 16 && warnings.all { it.length in 1..64 })
  }
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ConversionNotice(
  val missingImages: Int = 0,
  val skippedObjects: Int = 0,
  val uncertainTiming: Boolean = false,
  @EncodeDefault(EncodeDefault.Mode.NEVER) val pages: List<ConversionPageIssue> = emptyList(),
) {
  init {
    require(missingImages >= 0 && skippedObjects >= 0)
    require(pages.size <= MAX_REPORTED_PAGES)
    var lastIndex = -1
    for (issue in pages) {
      require(issue.pageIndex > lastIndex)
      lastIndex = issue.pageIndex
    }
  }

  /** Confronto compatibile con le note salvate prima del Lotto C (senza dettaglio per-pagina). */
  fun equivalentTotals(other: ConversionNotice?): Boolean {
    if (other == null) return false
    return missingImages == other.missingImages &&
      skippedObjects == other.skippedObjects &&
      uncertainTiming == other.uncertainTiming
  }

  companion object {
    const val MAX_REPORTED_PAGES = 256
  }
}

@Serializable
data class Asset(val sha256: String, val bytes: Long, val mime: String)

@Serializable
data class AudioAnchor(val partId: String, val startMs: Long, val endMs: Long = startMs)

enum class TextScript { NORMAL, SUPERSCRIPT, SUBSCRIPT }
enum class ParagraphAlignment { START, CENTER, END }
enum class ParagraphList { NONE, BULLET, NUMBERED, CHECKLIST }

/**
 * NUCLEO §1.2 · Famiglie di carattere offline disponibili nel testo di Quaderno.
 * [DEFAULT] ha `id = null` (omesso nel JSON PN v2 per compatibilità al byte).
 * Eventuali chiavi future sconosciute si conservano in [TextStyle.font] e ripiegano su [DEFAULT] in resa.
 */
enum class TextFont(val id: String?) {
  DEFAULT(null),
  SERIF("serif"),
  MONOSPACE("mono");

  companion object {
    fun fromId(id: String?): TextFont = when (id) {
      SERIF.id -> SERIF
      MONOSPACE.id -> MONOSPACE
      else -> DEFAULT
    }

    /** Restituisce `null` per una chiave futura sconosciuta, così la UI non la segna come [DEFAULT]. */
    fun knownOrNull(id: String?): TextFont? = when (id) {
      null -> DEFAULT
      SERIF.id -> SERIF
      MONOSPACE.id -> MONOSPACE
      else -> null
    }

    /** M9 · Valida che una chiave font non sia vuota/solo spazi, controlli o surrogati UTF-16 spaiati. */
    fun isValidId(id: String): Boolean =
      id.length in 1..64 && id.isNotBlank() && id.none(Char::isISOControl) && validTableUtf16(id)
  }
}

@Serializable
data class TextStyle(
  val bold: Boolean = false,
  val italic: Boolean = false,
  val underline: Boolean = false,
  val strike: Boolean = false,
  val fontSize: Float? = null,
  val color: Int? = null,
  val highlight: Int? = null,
  @EncodeDefault(EncodeDefault.Mode.NEVER) val script: TextScript = TextScript.NORMAL,
  @EncodeDefault(EncodeDefault.Mode.NEVER) val font: String? = null,
)

@Serializable
data class TextSpan(val start: Int, val end: Int, val style: TextStyle)

@Serializable
data class ParagraphStyle(
  @EncodeDefault(EncodeDefault.Mode.NEVER) val alignment: ParagraphAlignment = ParagraphAlignment.START,
  @EncodeDefault(EncodeDefault.Mode.NEVER) val indent: Int = 0,
  @EncodeDefault(EncodeDefault.Mode.NEVER) val list: ParagraphList = ParagraphList.NONE,
  @EncodeDefault(EncodeDefault.Mode.NEVER) val checked: Boolean = false,
  @EncodeDefault(EncodeDefault.Mode.NEVER) val lineSpacing: Int = 100,
  @EncodeDefault(EncodeDefault.Mode.NEVER) val quote: Boolean = false,
) {
  init {
    require(indent in 0..MAX_INDENT)
    require(!checked || list == ParagraphList.CHECKLIST)
    require(lineSpacing == 100 || lineSpacing == 115 || lineSpacing == 150 || lineSpacing == 200)
  }

  companion object {
    const val MAX_INDENT = 6
  }
}

@Serializable
data class ParagraphSpan(
  val start: Int,
  val style: ParagraphStyle,
  @EncodeDefault(EncodeDefault.Mode.NEVER) val continuation: Boolean = false,
  @EncodeDefault(EncodeDefault.Mode.NEVER) val numberStart: Int = 1,
  @EncodeDefault(EncodeDefault.Mode.NEVER) val rtl: Boolean? = null,
) {
  init {
    require(!continuation || style.list != ParagraphList.NONE)
    require(numberStart >= 1 && (numberStart == 1 || style.list == ParagraphList.NUMBERED))
  }
}

@Serializable
data class TextAnchor(val start: Int, val end: Int, val audio: AudioAnchor)

/** A block after the line ending at [offset] (UTF-16, the LF itself). [height] is extra
 * space in paper units, including padding. Pinning the image keeps just the spacing. */
@Serializable
data class TextFigure(val offset: Int, val height: Int, val imageId: String? = null)

/**
 * N6 / NUCLEO §5.5 · Tabella semplice come blocco del testo, ancorata al ritorno a capo [offset] (come [TextFigure]).
 * Resta testo puro a righe e colonne (non un foglio di calcolo) e sopravvive a riapertura, PDF, Word, ricerca e undo.
 */
@Serializable
data class TextTable(
  val id: String = newId(),
  val offset: Int,
  val rows: List<List<String>>,
  @EncodeDefault(EncodeDefault.Mode.NEVER) val headerRow: Boolean = true,
) {
  init {
    require(NotebookDocument.validId(id))
    require(offset >= 0)
    require(rows.size in 1..MAX_ROWS)
    val cols = rows.first().size
    require(cols in 1..MAX_COLS)
    var total = 0L
    for (row in rows) {
      require(row.size == cols)
      for (cell in row) {
        require(cell.length <= MAX_CELL_CHARS && validTableUtf16(cell))
        total += cell.length
      }
    }
    require(total <= MAX_TABLE_CHARS)
  }

  val columnCount: Int get() = rows.first().size

  companion object {
    const val MAX_ROWS = 50
    const val MAX_COLS = 12
    const val MAX_CELL_CHARS = 2_000
    const val MAX_TABLE_CHARS = 100_000L
    const val MAX_TABLES_PER_PAGE = 100
  }
}

private fun validTableUtf16(text: String): Boolean {
  for (i in text.indices) {
    val c = text[i]
    if (c.isHighSurrogate() && text.getOrNull(i + 1)?.isLowSurrogate() != true) return false
    if (c.isLowSurrogate() && (i == 0 || !text[i - 1].isHighSurrogate())) return false
  }
  return true
}

/** Only a private PN reader may resolve a slice. External formats still see a normal string. */
internal object NotebookString : KSerializer<String> by String.serializer() {
  internal interface Values { fun resolve(value: String): String }

  override fun deserialize(decoder: Decoder): String {
    val value = decoder.decodeString()
    val values = decoder.serializersModule.getContextual(String::class) as? Values
    return values?.resolve(value) ?: value
  }
}

@Serializable
data class PageText(
  @Serializable(with = NotebookString::class) val value: String = "",
  val spans: List<TextSpan> = emptyList(),
  val anchors: List<TextAnchor> = emptyList(),
  @EncodeDefault(EncodeDefault.Mode.NEVER) val paragraphs: List<ParagraphSpan> = emptyList(),
  @EncodeDefault(EncodeDefault.Mode.NEVER) val figures: List<TextFigure> = emptyList(),
  @EncodeDefault(EncodeDefault.Mode.NEVER) val tables: List<TextTable> = emptyList(),
) {
  init {
    var previous = -1
    for (paragraph in paragraphs) {
      val start = paragraph.start
      require(start > previous && start <= value.length && (start == 0 || value[start - 1] == '\n'))
      previous = start
    }
    val figureOffsets = if (figures.isNotEmpty()) hashSetOf<Int>() else null
    if (figures.isNotEmpty()) {
      require(figures.size <= 10_000)
      var last = -1
      var total = 0L
      val assigned = hashSetOf<String>()
      for (figure in figures) {
        require(figure.offset > last && value.getOrNull(figure.offset) == '\n')
        require(figure.height in 1..150_000)
        if (figure.imageId != null) require(NotebookDocument.validId(figure.imageId) && assigned.add(figure.imageId))
        total += figure.height
        last = figure.offset
        figureOffsets?.add(figure.offset)
      }
      require(total <= 10_000_000L)
    }
    if (tables.isNotEmpty()) {
      require(tables.size <= TextTable.MAX_TABLES_PER_PAGE)
      var last = -1
      val ids = hashSetOf<String>()
      for (table in tables) {
        require(table.offset > last && value.getOrNull(table.offset) == '\n')
        require(figureOffsets == null || table.offset !in figureOffsets)
        require(ids.add(table.id))
        last = table.offset
      }
    }
  }
}

@Serializable
data class Crop(val left: Float = 0f, val top: Float = 0f, val right: Float = 1f, val bottom: Float = 1f)

@Serializable
data class PageImage(
  val id: String = newId(),
  val asset: Asset,
  val left: Float,
  val top: Float,
  val width: Float,
  val height: Float,
  val crop: Crop = Crop(),
  val rotation: Float = 0f,
  val locked: Boolean = false,
)

@Serializable
data class PdfBackground(val asset: Asset, val index: Int)

data class PenStroke(
  val id: String = newId(),
  val brush: Brush = Brush.FOUNTAIN,
  val color: Int = 0xff000000.toInt(),
  val width: Float = 3.5f,
  val points: InkPoints,
  val audio: AudioAnchor? = null,
  /** Solo per [Brush.TAPE]. Null sui nastri scritti prima del motivo e su quelli importati da Samsung. */
  val tape: TapeStyle? = null,
  /**
   * Gli attributi letti dal blocco, nell'ordine, quando non sono la forma che questa versione
   * scriverebbe da sé (chiavi o valori di uno scrittore più nuovo). Un tratto che non cambia li
   * riscrive identici. Vuoto in tutti gli altri casi.
   */
  val storedAttributes: List<Pair<String, String>> = emptyList(),
) {
  // Parse only once per stroke. Drawing and hit testing can visit every sample.
  internal val cutRadii = if (storedAttributes.isEmpty()) null else CutRadii.read(this)
}

/** Il motivo stampato sul nastro di ripasso. [PLAIN] e' la tinta piena dei nastri di prima. */
enum class TapePattern {
  PLAIN,
  DOTS, CROSSES, STRIPES, CHECKS, WAVES, GRID, ZIGZAG, CONFETTI,
  FLOWERS, LEAVES, HEARTS, STARS_MOONS,
  TARTAN, GINGHAM, HOUNDSTOOTH, LINEN,
  RULED_PAPER, MILLIMETER, STAMPS,
}

/** Gli attributi del nastro oltre a colore e spessore. Il valore di serie non aggiunge niente al documento. */
data class TapeStyle(val pattern: TapePattern = TapePattern.PLAIN) {
  val isDefault get() = pattern == TapePattern.PLAIN
}

data class NotePage(
  val id: String = newId(),
  val width: Float = 1080f,
  val height: Float = 1528f,
  val paper: Paper = Paper.PLAIN,
  val text: PageText = PageText(),
  val strokes: List<PenStroke> = emptyList(),
  val images: List<PageImage> = emptyList(),
  val pdf: PdfBackground? = null,
  /**
   * PN v2 · Attributi di pagina nella forma degli attributi dell'inchiostro: chiave e valore testuali, nell'ordine in
   * cui sono arrivati. Quelli che questa versione non conosce restano com'erano. Vuoti non si scrivono.
   */
  val attributes: Map<String, String> = emptyMap(),
)

@Serializable
data class RecordingPart(
  val id: String = newId(),
  val asset: Asset,
  val durationMs: Long,
  @EncodeDefault(EncodeDefault.Mode.NEVER) val needsReview: Boolean = false,
  @EncodeDefault(EncodeDefault.Mode.NEVER) val trimStartMs: Long = 0L,
  @EncodeDefault(EncodeDefault.Mode.NEVER) val trimEndMs: Long? = null,
) {
  val effectiveStartMs: Long get() = trimStartMs.coerceIn(0L, durationMs.coerceAtLeast(0L))
  val effectiveEndMs: Long get() = (trimEndMs ?: durationMs).coerceIn(effectiveStartMs, durationMs.coerceAtLeast(0L))
  val effectiveDurationMs: Long get() = (effectiveEndMs - effectiveStartMs).coerceAtLeast(0L)
  val isTrimmed: Boolean get() = trimStartMs > 0L || (trimEndMs != null && trimEndMs < durationMs)
}

@Serializable
data class VoiceSpan(val start: Int, val end: Int, val partId: String, val label: String)

@Serializable
data class RecordingVersion(
  val id: String = newId(),
  @Serializable(with = NotebookString::class) val text: String,
  val model: String,
  val anchors: List<TextAnchor> = emptyList(),
  @EncodeDefault(EncodeDefault.Mode.NEVER) val voices: List<VoiceSpan> = emptyList(),
)

@Serializable
data class Bookmark(val id: String = newId(), val label: String, val audio: AudioAnchor)

@Serializable
data class DeferredVersion(val id: String, val index: Int, val digest: String)

@Serializable
data class Recording(
  val id: String = newId(),
  val title: String = "",
  val parts: List<RecordingPart>,
  val versions: List<RecordingVersion> = emptyList(),
  val currentVersion: String? = null,
  val bookmarks: List<Bookmark> = emptyList(),
  @EncodeDefault(EncodeDefault.Mode.NEVER) val startedAt: Long? = null,
  @EncodeDefault(EncodeDefault.Mode.NEVER) val manuallySelected: Boolean = false,
  @EncodeDefault(EncodeDefault.Mode.NEVER) val deferred: List<DeferredVersion> = emptyList(),
) {
  val canTranscribe get() = parts.isNotEmpty() && parts.none { it.needsReview }
}

data class NotebookDocument(
  val info: NoteInfo = NoteInfo(),
  val revision: Long = 0,
  val pages: List<NotePage> = listOf(NotePage()),
  val paginated: Boolean = false,
  val recordings: List<Recording> = emptyList(),
  val originals: List<Asset> = emptyList(),
  val draft: CaptureDraft? = null,
  val missingMedia: Set<String> = emptySet(),
) {
  // Provenance of this exact private snapshot. A data-class copy deliberately drops it.
  internal var privateIndexSha256: String? = null

  fun assets(): List<Asset> {
    val result = linkedMapOf<String, Asset>()
    fun include(asset: Asset) {
      require(asset.sha256.matches(DIGEST) && asset.bytes in 1..MAX_ASSET && asset.mime.length in 1..160)
      val old = result.putIfAbsent(asset.sha256, asset)
      require(old == null || old.bytes == asset.bytes)
    }
    pages.forEach { page ->
      page.images.forEach { include(it.asset) }
      page.pdf?.let { include(it.asset) }
    }
    recordings.forEach { session -> session.parts.forEach { include(it.asset) } }
    originals.forEach(::include)
    return result.values.toList()
  }

  fun validate() {
    val ids = mutableSetOf<String>()
    fun identity(id: String) = require(validId(id) && ids.add(id)) { "Invalid or duplicate identifier" }
    identity(info.id)
    require(info.kind == DocumentKind.NOTE) { "Unsupported document kind: ${info.kind}" }
    require(validId(info.folderId) && revision >= 0)
    require(info.trashedAt == null || info.trashedAt >= 0 && draft == null)
    require(info.title.length <= 2048 && info.tags.size <= 256 && info.tags.all { it.length <= 256 })
    require(pages.size in 1..MAX_PAGES && (paginated || pages.size == 1))
    require(pages.sumOf { it.strokes.size.toLong() } <= MAX_STROKES)
    require(pages.sumOf { page -> page.strokes.sumOf { it.points.size.toLong() } } <= MAX_POINTS)
    val partIds = hashMapOf<String, Long>()
    draft?.let { active ->
      if (active.append) {
        require(validId(active.recordingId) && recordings.any { it.id == active.recordingId })
      } else {
        identity(active.recordingId)
      }
      identity(active.partId)
      require(active.title.length <= 2048 && active.startedAt >= 0L)
      partIds[active.partId] = 86_400_000L
      active.bookmarks.forEach { identity(it.id); it.audio.check(partIds) }
    }
    recordings.forEach { session ->
      identity(session.id)
      require(session.startedAt == null || session.startedAt >= 0L)
      require(session.parts.isNotEmpty() || session.versions.isNotEmpty())
      val local = session.parts.associate { part ->
        identity(part.id)
        require(part.durationMs >= 0 && part.asset.mime.startsWith("audio/"))
        require(part.trimStartMs in 0L..part.durationMs)
        part.trimEndMs?.let { end -> require(end in part.trimStartMs..part.durationMs) }
        if (part.isTrimmed) require(part.effectiveDurationMs > 0L)
        partIds[part.id] = part.durationMs
        part.id to part.durationMs
      }
      session.bookmarks.forEach { identity(it.id); it.audio.check(local) }
      session.versions.forEach { version ->
        identity(version.id)
        version.anchors.forEach { it.check(version.text, local) }
        version.voices.forEach { voice ->
          checkRange(version.text, voice.start, voice.end)
          require(voice.partId in local && voice.label.isNotBlank() && voice.label.length <= 256)
        }
      }
      if (session.deferred.isNotEmpty()) {
        val positions = hashSetOf<Int>()
        for (reference in session.deferred) {
          identity(reference.id)
          require(reference.index in 0 until session.versions.size + session.deferred.size &&
            positions.add(reference.index) && reference.digest.matches(DIGEST))
        }
      }
      require(if (session.versions.isEmpty()) session.currentVersion == null
        else session.versions.any { it.id == session.currentVersion })
    }
    pages.forEach { page ->
      identity(page.id)
      require(page.width in 1f..100_000f && page.height in 1f..10_000_000f)
      require(page.attributes.size <= MAX_PAGE_ATTRIBUTES && page.attributes.all { (key, value) ->
        key.length in 1..128 && value.length <= 1024
      })
      page.pdf?.let { require(it.index >= 0 && it.asset.mime == "application/pdf") }
      page.images.forEach { image ->
        identity(image.id)
        require(image.asset.mime.startsWith("image/") && image.rotation.isFinite())
        require(image.width in 0.01f..100_000f && image.height in 0.01f..100_000f)
        require(image.left in -100_000f..100_000f && image.top in -100_000f..10_000_000f)
        with(image.crop) {
          require(left >= 0f && right <= 1f && left < right && top >= 0f && bottom <= 1f && top < bottom)
        }
      }
      page.strokes.forEach { stroke ->
        identity(stroke.id)
        require(stroke.width in 0.01f..1024f)
        stroke.audio?.check(partIds)
      }
      val text = page.text
      if (text.figures.isNotEmpty()) {
        val images = page.images.mapTo(hashSetOf()) { it.id }
        require(text.figures.all { it.imageId == null || it.imageId in images })
      }
      text.tables.forEach { identity(it.id) }
      text.spans.forEach { span ->
        checkRange(text.value, span.start, span.end)
        span.style.fontSize?.let { require(it in 1f..512f) }
        span.style.font?.let { require(TextFont.isValidId(it)) }
      }
      text.anchors.forEach { it.check(text.value, partIds) }
    }
    val allAssets = assets()
    if (missingMedia.isNotEmpty()) require(allAssets.mapTo(hashSetOf()) { it.sha256 }.containsAll(missingMedia))
  }

  private fun AudioAnchor.check(parts: Map<String, Long>) =
    require(startMs >= 0 && startMs <= endMs && endMs <= (parts[partId] ?: -1L))

  private fun TextAnchor.check(text: String, parts: Map<String, Long>) {
    checkRange(text, start, end)
    audio.check(parts)
  }

  private fun checkRange(text: String, start: Int, end: Int) {
    require(start >= 0 && end <= text.length && start < end)
    require(!text[start].isLowSurrogate() && (end == text.length || !text[end].isLowSurrogate()))
  }

  companion object {
    const val MAX_PAGES = 10_000
    const val MAX_PAGE_ATTRIBUTES = 32
    const val MAX_STROKES = 500_000
    const val MAX_POINTS = 8_000_000
    internal val editablePoints get() = minOf(MAX_POINTS.toLong(), Runtime.getRuntime().maxMemory() / 128).toInt()
    internal val editableStrokes get() = minOf(MAX_STROKES.toLong(), Runtime.getRuntime().maxMemory() / 2048).toInt()
    const val MAX_ASSET = 64L * 1024 * 1024 * 1024
    private val ID = Regex("[a-zA-Z0-9_-]{1,128}")
    private val DIGEST = Regex("[0-9a-f]{64}")
    fun validId(value: String) = value.matches(ID)
  }
}
