package dev.pampa.pampanotes.quaderno.media

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.scan.FluidDocumentScanner
import dev.antigravity.fluidengine.scan.FluidScanCamera
import dev.antigravity.fluidengine.scan.FluidScanOptions
import dev.antigravity.fluidengine.scan.FluidScanOutput
import dev.antigravity.fluidengine.scan.FluidScanResult
import dev.antigravity.fluidengine.scan.rememberFluidCameraXScanCamera
import dev.antigravity.fluidengine.scan.rememberFluidScanState
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidBackHandler
import dev.antigravity.fluidengine.ui.fluid.FluidSpinner
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.quaderno.MAX_SHARED_FILES

internal enum class QuadernoScanFormat { PHOTOS, PDF }

internal sealed interface ScanFormat {
  data class Enter(val format: QuadernoScanFormat) : ScanFormat
  data object Ask : ScanFormat
  data object Nothing : ScanFormat
}

/** One sheet is a picture where it was asked for. More of them are pictures or a PDF, as one likes; not during a lesson, when a PDF,
 * which is a note of its own, would have nowhere to open. */
internal fun scanFormat(images: Int, pdf: Boolean, photosOnly: Boolean): ScanFormat = when {
  images > 1 && pdf && !photosOnly -> ScanFormat.Ask
  images > 0 -> ScanFormat.Enter(QuadernoScanFormat.PHOTOS)
  pdf && !photosOnly -> ScanFormat.Enter(QuadernoScanFormat.PDF)
  else -> ScanFormat.Nothing
}

/**
 * N6 · Scanner documenti e fotocamera di Quaderno: riusa direttamente `FluidDocumentScanner` di `engine-scan`
 * (senza dipendere dal database della release) e restituisce pagine ritagliate come foto o PDF.
 *
 * H2 / M8 / L5: allinea `maxPages` a `MAX_SHARED_FILES`, passa `state::clear` al ViewModel così i file temporanei di
 * `cacheDir/fluid-scan/` vengano rimossi dopo lo staging, e tiene il dialogo di scelta nel ViewModel per sopravvivere
 * alle rotazioni.
 */
@Composable
internal fun QuadernoScanOverlay(
  visible: Boolean,
  busy: Boolean,
  pendingChoice: FluidScanResult?,
  onOfferChoice: (FluidScanResult?) -> Unit,
  onCancel: () -> Unit,
  onAccept: (FluidScanResult, QuadernoScanFormat, () -> Unit) -> Unit,
  camera: FluidScanCamera? = null,
  /** One picture instead of sheets. */
  photo: Boolean = false,
  onPhoto: (Bitmap) -> Unit = { it.recycle() },
  photosOnly: () -> Boolean = { false },
) {
  if (!visible) return
  val activeCamera = camera ?: rememberFluidCameraXScanCamera()
  if (photo) {
    QuadernoCamera(activeCamera, busy, onCancel, onPhoto)
    return
  }
  val options = remember { FluidScanOptions(output = FluidScanOutput.PdfAndImages, maxPages = MAX_SHARED_FILES) }
  val state = rememberFluidScanState(options)
  val scrimColor = MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f)

  fun finishWith(result: FluidScanResult, format: QuadernoScanFormat) {
    onOfferChoice(null)
    onAccept(result, format) { state.clear() }
  }

  Box(Modifier.fillMaxSize()) {
    FluidDocumentScanner(
      state = state,
      camera = activeCamera,
      onDone = { result ->
        if (busy) return@FluidDocumentScanner
        val imageCount = maxOf(result.imageFiles.size, result.images.size)
        val hasPdf = result.pdfFile != null || result.pdf != null
        when (val format = scanFormat(imageCount, hasPdf, photosOnly())) {
          ScanFormat.Ask -> onOfferChoice(result)
          ScanFormat.Nothing -> {
            state.clear()
            onCancel()
          }
          is ScanFormat.Enter -> finishWith(result, format.format)
        }
      },
      onCancel = {
        if (!busy) {
          onOfferChoice(null)
          state.clear()
          onCancel()
        }
      },
      modifier = Modifier.fillMaxSize(),
    )
    if (busy) {
      Box(
        modifier = Modifier
          .fillMaxSize()
          .background(scrimColor)
          .pointerInput(Unit) {
            awaitPointerEventScope {
              while (true) {
                awaitPointerEvent().changes.forEach { it.consume() }
              }
            }
          },
        contentAlignment = Alignment.Center,
      ) {
        FluidSpinner()
      }
      FluidBackHandler(enabled = true) {}
    }
  }

  pendingChoice?.let { result ->
    FluidAlert(
      onDismissRequest = { onOfferChoice(null) },
      title = stringResource(R.string.qn6_scan_document),
      message = stringResource(R.string.qn6_scan_choose_format),
      actions = listOf(
        FluidAlertAction(
          label = stringResource(R.string.qn6_scan_as_photos),
          emphasis = FluidAlertAction.Emphasis.Preferred,
          onClick = { finishWith(result, QuadernoScanFormat.PHOTOS) },
        ),
        FluidAlertAction(
          label = stringResource(R.string.qn6_scan_as_pdf),
          onClick = { finishWith(result, QuadernoScanFormat.PDF) },
        ),
        FluidAlertAction(
          label = stringResource(R.string.qn_cancel),
          onClick = { onOfferChoice(null) },
        ),
      ),
    )
  }
}
