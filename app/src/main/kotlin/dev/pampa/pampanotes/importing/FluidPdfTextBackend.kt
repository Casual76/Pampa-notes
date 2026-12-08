package dev.pampa.pampanotes.importing

import android.content.Context
import androidx.annotation.VisibleForTesting
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageTextLayout
import dev.antigravity.fluidengine.viewer.pdf.FluidPdfDocument
import dev.antigravity.fluidengine.viewer.pdf.FluidPdfIsolation
import dev.pampa.pampanotes.core.db.SourceStatus
import dev.pampa.pampanotes.core.importing.ExtractedText
import dev.pampa.pampanotes.core.importing.PdfTextBackend
import dev.pampa.pampanotes.core.importing.PlainTextExtractor
import java.io.Closeable
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Estrazione testo dai PDF tramite `engine-viewer-pdf` (`FluidPdfDocument`, PDFium nel processo
 * isolato `android:isolatedProcess`), sostituendo `pdfbox-android` senza mai portare codice nativo
 * di parsing PDF nel processo principale dell'app.
 */
@Singleton
class FluidPdfTextBackend private constructor(
  private val openDocument: suspend (File) -> PdfPagesHandle?,
) : PdfTextBackend {

  @Inject
  constructor(@ApplicationContext context: Context) : this(
    openDocument = { file ->
      if (!FluidPdfIsolation.enabled || android.os.Build.FINGERPRINT == "robolectric") {
        null
      } else {
        val doc = FluidPdfDocument.open(context, file)
        object : PdfPagesHandle {
          override val pageCount: Int get() = doc.count
          override val locked: Boolean get() = doc.locked
          override suspend fun pageLayout(index: Int): FluidPageTextLayout = doc.pageText(index)
          override fun close() = doc.close()
        }
      }
    },
  )

  internal interface PdfPagesHandle : Closeable {
    val pageCount: Int
    val locked: Boolean
    suspend fun pageLayout(index: Int): FluidPageTextLayout
  }

  override suspend fun extract(file: File, maxPages: Int): ExtractedText = withContext(Dispatchers.IO) {
    val handle = try {
      openDocument(file)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: Exception) {
      return@withContext ExtractedText("", SourceStatus.FAILED, error.message ?: "PDF illeggibile")
    } ?: return@withContext ExtractedText("", SourceStatus.FAILED, "Lettore PDF non disponibile")

    try {
      handle.use { doc ->
        if (doc.locked) {
          return@withContext ExtractedText("", SourceStatus.FAILED, "PDF protetto da password")
        }
        val total = doc.pageCount
        if (total <= 0) {
          return@withContext ExtractedText("", SourceStatus.FAILED, "Nessun testo: il PDF e' fatto di immagini")
        }
        val last = minOf(total, maxPages.coerceAtLeast(1))
        val out = StringBuilder()
        var skippedPages = 0
        var consecutiveErrors = 0
        var stoppedEarlyAt = last
        var lastError: String? = null
        for (page in 0 until last) {
          currentCoroutineContext().ensureActive()
          val layout = try {
            doc.pageLayout(page).also { consecutiveErrors = 0 }
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (error: Exception) {
            // Una pagina molto densa puo' superare il limite Binder o fallire da sola: teniamo il
            // testo estratto dalle altre pagine e ci fermiamo solo se il motore cede di continuo.
            skippedPages++
            consecutiveErrors++
            lastError = error.message
            if (consecutiveErrors >= MAX_CONSECUTIVE_PAGE_ERRORS) {
              stoppedEarlyAt = page + 1
              break
            }
            continue
          }
          val formatted = formatPageLayout(layout)
          if (formatted.isEmpty()) continue
          if (out.isNotEmpty()) out.append("\n\n")
          out.append(formatted)
        }
        val text = out.toString().trim()
        val unvisited = (last - stoppedEarlyAt).coerceAtLeast(0)
        val totalSkipped = skippedPages + unvisited
        when {
          text.isEmpty() -> ExtractedText(
            "",
            SourceStatus.FAILED,
            if (skippedPages > 0) (lastError ?: "PDF illeggibile") else "Nessun testo: il PDF e' fatto di immagini",
          )
          totalSkipped > 0 && last < total -> ExtractedText(
            text,
            SourceStatus.PARTIAL,
            "Prime $last pagine di $total ($totalSkipped saltate)",
          )
          totalSkipped > 0 -> ExtractedText(
            text,
            SourceStatus.PARTIAL,
            if (totalSkipped == 1) "1 pagina saltata" else "$totalSkipped pagine saltate",
          )
          last < total -> ExtractedText(text, SourceStatus.PARTIAL, "Prime $last pagine di $total")
          else -> ExtractedText(text)
        }
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: Exception) {
      ExtractedText("", SourceStatus.FAILED, error.message ?: "PDF illeggibile")
    }
  }

  companion object {
    private const val MAX_CONSECUTIVE_PAGE_ERRORS = 3
    private const val PARAGRAPH_GAP_RATIO = 0.65f

    @VisibleForTesting
    internal fun forTesting(openDocument: suspend (File) -> PdfPagesHandle?): FluidPdfTextBackend =
      FluidPdfTextBackend(openDocument)

    /**
     * Ricostruisce le interruzioni di paragrafo (`\n\n`) usando le coordinate verticali delle righe
     * restituite da PDFium ([FluidPageTextLayout.box]): quando lo spazio verticale fra due righe
     * supera l'interlinea normale (o la riga successiva risale in una nuova colonna), inserisce una
     * riga vuota come faceva PdfBox con `paragraphStart`.
     */
    internal fun formatPageLayout(layout: FluidPageTextLayout): String {
      val raw = layout.text
      if (raw.isBlank()) return ""
      val lines = extractLines(raw, layout)
      if (lines.isEmpty()) return ""
      val heights = lines.mapNotNull { it.height?.takeIf { h -> h > 0f } }.sorted()
      val medianHeight = heights.getOrNull(heights.size / 2) ?: 0f

      val out = StringBuilder(raw.length)
      var prev: MeasuredLine? = null
      for (line in lines) {
        if (prev != null) {
          val paragraphBreak = line.hadBlankLineBefore || isVisualParagraphBreak(prev, line, medianHeight)
          out.append(if (paragraphBreak) "\n\n" else "\n")
        }
        out.append(line.text)
        prev = line
      }
      return PlainTextExtractor.normalizeNewlines(out.toString()).trim()
    }

    private data class MeasuredLine(
      val text: String,
      val minTop: Float?,
      val maxBottom: Float?,
      val hadBlankLineBefore: Boolean,
    ) {
      val height: Float? get() = if (minTop != null && maxBottom != null) (maxBottom - minTop).takeIf { it > 0f } else null
    }

    private fun extractLines(raw: String, layout: FluidPageTextLayout): List<MeasuredLine> {
      val result = ArrayList<MeasuredLine>()
      var index = 0
      var sawBlankSinceLast = false
      while (index <= raw.length) {
        var end = index
        while (end < raw.length && raw[end] != '\n' && raw[end] != '\r') end++
        val slice = raw.substring(index, end).trim()
        if (slice.isEmpty()) {
          if (result.isNotEmpty()) sawBlankSinceLast = true
        } else {
          var minTop = Float.POSITIVE_INFINITY
          var maxBottom = Float.NEGATIVE_INFINITY
          var hasBox = false
          for (i in index until end) {
            if (raw[i].isWhitespace()) continue
            val box = layout.box(i) ?: continue
            if (box.top < minTop) minTop = box.top
            if (box.bottom > maxBottom) maxBottom = box.bottom
            hasBox = true
          }
          result += MeasuredLine(
            text = slice,
            minTop = if (hasBox) minTop else null,
            maxBottom = if (hasBox) maxBottom else null,
            hadBlankLineBefore = sawBlankSinceLast,
          )
          sawBlankSinceLast = false
        }
        if (end >= raw.length) break
        index = if (raw[end] == '\r' && end + 1 < raw.length && raw[end + 1] == '\n') end + 2 else end + 1
      }
      return result
    }

    private fun isVisualParagraphBreak(prev: MeasuredLine, curr: MeasuredLine, medianHeight: Float): Boolean {
      val prevTop = prev.minTop ?: return false
      val prevBottom = prev.maxBottom ?: return false
      val currTop = curr.minTop ?: return false
      val refHeight = maxOf(prev.height ?: 0f, curr.height ?: 0f, medianHeight)
      if (refHeight <= 0f) return false
      // Salto di colonna: la riga successiva riparte piu' in alto della precedente.
      if (currTop < prevTop - refHeight * 0.5f) return true
      val verticalGap = currTop - prevBottom
      return verticalGap > refHeight * PARAGRAPH_GAP_RATIO
    }
  }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class PdfTextBackendModule {
  @Binds
  abstract fun bindPdfTextBackend(impl: FluidPdfTextBackend): PdfTextBackend
}
