package dev.pampa.pampanotes.core.quaderno.conversion

import dev.pampa.pampanotes.core.quaderno.archives.ArchiveLimits
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.withSourcePage
import dev.pampa.pampanotes.core.quaderno.samsung.*
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.EnumMap
import java.util.UUID
import java.util.zip.ZipFile

class PreparedSamsung internal constructor(
  val document: NotebookDocument,
  val assets: Map<String, File>,
  val warnings: Map<SamsungWarning, Int>,
  val pageWarnings: Map<Int, Map<SamsungWarning, Int>>,
  internal val pageKeys: List<UUID>? = null,
)

enum class SamsungWarning {
  RENDERING_UNVERIFIED, LAYERS_FLATTENED, STACKING_ORDER_UNVERIFIED, UNKNOWN_OBJECT_SKIPPED,
  INK_UNVERIFIED, BRUSH_FALLBACK, STROKE_STYLE_ADJUSTED, STROKE_SKIPPED,
  PRESSURE_CLAMPED, TILT_CLAMPED, ORIENTATION_CLAMPED, TIME_ADJUSTED,
  TITLE_TRUNCATED, TITLE_STYLE_SKIPPED, TEXT_LAYOUT_UNVERIFIED, TEXT_ON_FIRST_PAGE,
  TEXT_STYLE_SKIPPED, PARAGRAPH_STYLE_SKIPPED, INDENT_DIRECTION_UNVERIFIED,
  INLINE_SKIPPED, CROP_SKIPPED, SPI_IMAGE_SKIPPED,
  IMAGE_TRANSFORM_SKIPPED, IMAGE_UNAVAILABLE, IMAGE_PLACEMENT_UNVERIFIED,
  PDF_UNAVAILABLE, PDF_UNVERIFIED, AUDIO_UNVERIFIED, AUDIO_SKIPPED, AUDIO_LINK_SKIPPED,
  MEDIA_SOURCE_ONLY,
}

object SamsungImport {
  fun prepare(source: File, scratch: File, checkCancelled: () -> Unit = {}): PreparedSamsung =
    prepare(source, scratch, ImportBudget(), checkCancelled)

  internal fun prepare(
    source: File,
    scratch: File,
    allocations: ImportBudget,
    checkCancelled: () -> Unit,
  ): PreparedSamsung {
    checkCancelled()
    require(source.isFile && scratch.isDirectory)
    val limits = SdocxLimits()
    val size = source.length()
    budget(size in 1..limits.maxTotalBytes)
    val snapshot = File.createTempFile("source-", null, scratch)
    val original = copySource(source, snapshot, size, checkCancelled)
    return decode(snapshot, original, scratch, allocations, checkCancelled)
  }

  /** The store has already verified the private copy against its length and SHA-256. */
  internal fun decode(
    snapshot: File,
    original: Asset,
    scratch: File,
    allocations: ImportBudget,
    checkCancelled: () -> Unit,
  ): PreparedSamsung {
    val limits = SdocxLimits()
    budget(original.bytes in 1..limits.maxTotalBytes && snapshot.length() == original.bytes)
    ArchiveLimits.check(snapshot, allowSamsungTrailer = true)
    val result = ZipFile(snapshot).use { zip ->
      val reader = SdocxReader(zip, limits, checkCancelled)
      expect(reader.pageCount > 0)
      budget(reader.pageCount <= NotebookDocument.MAX_PAGES)
      val keys = reader.pageKeys()
      val report = ImportReport()
      val media = ImportMedia(reader, scratch, report, checkCancelled)
      val note = reader.note
      val title = note.title.value
      if (title.length > 2048) report.warn(SamsungWarning.TITLE_TRUNCATED)
      val titleEnd = if (title.getOrNull(2048)?.isLowSurrogate() == true) 2047 else minOf(2048, title.length)
      val info = NoteInfo(title = title.substring(0, titleEnd))
      validateText(info.title, checkCancelled)
      val pages = List(reader.pageCount) { index ->
        report.page = index
        allocations.metadata(512)
        report.warn(SamsungWarning.RENDERING_UNVERIFIED)
        val body = if (index == 0) {
          convertText(note, reader.pageCount, report, allocations, checkCancelled)
        } else PageText()
        val strokes = mutableListOf<PenStroke>()
        val images = mutableListOf<PageImage>()
        val page = reader.readPage(index, onHeader = {
          budget(it.width <= 100_000 && it.height <= 10_000_000)
          if (it.layers > 1) report.warn(SamsungWarning.LAYERS_FLATTENED)
        }) { placement ->
          allocations.objectRead()
          when (val item = placement.element) {
            is SamsungStroke -> {
              allocations.stroke(item.x.size)
              if (placement.parentOrdinal != null) report.warn(SamsungWarning.STROKE_SKIPPED)
              else convertStroke(item, report, checkCancelled)?.let(strokes::add)
            }
            is SamsungImage -> {
              val image = media.image(item, placement.parentOrdinal != null)
              if (image != null) {
                allocations.metadata(512)
                images.add(image)
              }
            }
            is SamsungUnknown -> report.warn(SamsungWarning.UNKNOWN_OBJECT_SKIPPED)
          }
        }
        if (strokes.isNotEmpty() && images.isNotEmpty()) report.warn(SamsungWarning.STACKING_ORDER_UNVERIFIED)
        NotePage(id = keys?.get(index)?.let { pageId(original, it) } ?: newId(),
          width = page.width.toFloat(), height = page.height.toFloat(), text = body,
          strokes = strokes, images = images, pdf = page.pdf?.let(media::pdf))
      }
      report.page = null
      val recordings = note.voices.mapNotNull { voice ->
        checkCancelled()
        media.recording(voice)?.also {
          allocations.metadata(512 + it.title.length * 6)
          validateText(it.title, checkCancelled)
        }
      }
      val assets = media.finish() + (original.sha256 to snapshot)
      val notice = report.notice()
      val document = NotebookDocument(info = info.copy(conversion = notice),
        // What is said about a page is about that one, also when others have been put before it.
        pages = if (notice.pages.isEmpty()) pages else pages.mapIndexed { i, page -> page.withSourcePage(i) },
        // A handout of one page is a page: as a roll it would grow under the pen, and take the PDF with it.
        paginated = pages.size > 1 || pages.any { it.pdf != null },
        recordings = recordings, originals = listOf(original))
      checkCancelled()
      document.validate()
      PreparedSamsung(document, assets, report.totals, report.pages, keys)
    }
    checkCancelled()
    return result
  }

  /** A repeat conversion of the exact private source must identify the local pages
   * even after a reorder or a duplication. Never expose a raw Samsung page UUID. */
  private fun pageId(original: Asset, key: UUID): String {
    val bytes = MessageDigest.getInstance("SHA-256")
      .digest("quaderno.samsung-page.v1/${original.sha256}/$key".encodeToByteArray())
    bytes[6] = ((bytes[6].toInt() and 15) or 0x80).toByte()
    bytes[8] = ((bytes[8].toInt() and 63) or 0x80).toByte()
    return ByteBuffer.wrap(bytes).run { UUID(long, long).toString() }
  }

  private fun copySource(source: File, target: File, size: Long, checkCancelled: () -> Unit): Asset {
    val digest = MessageDigest.getInstance("SHA-256")
    source.inputStream().use { input ->
      target.outputStream().use { output ->
        val buffer = ByteArray(65536)
        var left = size
        while (true) {
          checkCancelled()
          val n = input.read(buffer)
          if (n < 0) break
          integrity(n <= left)
          output.write(buffer, 0, n)
          digest.update(buffer, 0, n)
          left -= n
        }
        integrity(left == 0L)
      }
    }
    return Asset(digest.digest().toHexString(), size, "application/sdocx")
  }
}

internal class ImportReport {
  val totals = EnumMap<SamsungWarning, Int>(SamsungWarning::class.java)
  val pages = linkedMapOf<Int, EnumMap<SamsungWarning, Int>>()
  var page: Int? = null

  fun notice(): ConversionNotice {
    fun count(map: Map<SamsungWarning, Int>, vararg types: SamsungWarning) = types.sumOf { map[it] ?: 0 }
    val actionableWarnings = setOf(
      SamsungWarning.IMAGE_UNAVAILABLE,
      SamsungWarning.SPI_IMAGE_SKIPPED,
      SamsungWarning.CROP_SKIPPED,
      SamsungWarning.IMAGE_TRANSFORM_SKIPPED,
      SamsungWarning.UNKNOWN_OBJECT_SKIPPED,
      SamsungWarning.STROKE_SKIPPED,
      SamsungWarning.PDF_UNAVAILABLE,
      SamsungWarning.AUDIO_SKIPPED,
      SamsungWarning.AUDIO_LINK_SKIPPED,
    )
    val pageIssues = pages.entries
      .sortedBy { it.key }
      .mapNotNull { (pageIndex, map) ->
        val missing = count(
          map,
          SamsungWarning.IMAGE_UNAVAILABLE,
          SamsungWarning.SPI_IMAGE_SKIPPED,
          SamsungWarning.CROP_SKIPPED,
          SamsungWarning.IMAGE_TRANSFORM_SKIPPED,
        )
        val skipped = count(
          map,
          SamsungWarning.UNKNOWN_OBJECT_SKIPPED,
          SamsungWarning.STROKE_SKIPPED,
          SamsungWarning.PDF_UNAVAILABLE,
          SamsungWarning.AUDIO_SKIPPED,
        )
        val audioUncertain = (map[SamsungWarning.AUDIO_LINK_SKIPPED] ?: 0) > 0
        if (missing == 0 && skipped == 0 && !audioUncertain) return@mapNotNull null
        val codes = map.keys
          .filter { it in actionableWarnings && (map[it] ?: 0) > 0 }
          .map { it.name }
          .take(16)
        ConversionPageIssue(
          pageIndex = pageIndex,
          missingImages = missing,
          skippedObjects = skipped,
          warnings = codes,
        )
      }
      .take(ConversionNotice.MAX_REPORTED_PAGES)
    return ConversionNotice(
      missingImages = count(
        totals,
        SamsungWarning.IMAGE_UNAVAILABLE,
        SamsungWarning.SPI_IMAGE_SKIPPED,
        SamsungWarning.CROP_SKIPPED,
        SamsungWarning.IMAGE_TRANSFORM_SKIPPED,
      ),
      skippedObjects = count(
        totals,
        SamsungWarning.UNKNOWN_OBJECT_SKIPPED,
        SamsungWarning.STROKE_SKIPPED,
        SamsungWarning.PDF_UNAVAILABLE,
        SamsungWarning.AUDIO_SKIPPED,
      ),
      uncertainTiming = SamsungWarning.AUDIO_LINK_SKIPPED in totals,
      pages = pageIssues,
    )
  }

  fun warn(warning: SamsungWarning) {
    totals[warning] = (totals[warning] ?: 0) + 1
    page?.let {
      val local = pages.getOrPut(it) { EnumMap(SamsungWarning::class.java) }
      local[warning] = (local[warning] ?: 0) + 1
    }
  }
}

internal class ImportBudget(
  heap: Long = Runtime.getRuntime().maxMemory(),
  maxPoints: Int = minOf(NotebookDocument.MAX_POINTS.toLong(), heap / 128).toInt(),
) {
  private var objectsLeft = NotebookDocument.MAX_STROKES
  private var strokesLeft = minOf(NotebookDocument.MAX_STROKES.toLong(), heap / 2048)
  private var pointsLeft = maxPoints
  private var metadataLeft = minOf(12L shl 20, heap / 16)

  fun objectRead() {
    budget(--objectsLeft >= 0)
  }

  fun stroke(count: Int) {
    budget(--strokesLeft >= 0 && count <= pointsLeft)
    pointsLeft -= count
  }

  fun metadata(bytes: Int) {
    budget(bytes in 0..metadataLeft)
    metadataLeft -= bytes
  }
}
