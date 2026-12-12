package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidScreenDefaults
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.NotePage

@Composable
internal fun WaitingMedia(page: NotePage, missingMedia: Set<String>) {
  if (missingMedia.isEmpty()) return
  val pdf = page.pdf?.let { it.asset.sha256 in missingMedia } == true
  val images = page.images.count { it.asset.sha256 in missingMedia }
  val message = when {
    pdf && images > 0 -> pluralStringResource(R.plurals.qn_waiting_pdf_images, images, images)
    pdf -> stringResource(R.string.qn_waiting_pdf)
    images > 0 -> pluralStringResource(R.plurals.qn_waiting_images, images, images)
    else -> return
  }
  Text(
    text = message,
    modifier = Modifier.padding(horizontal = FluidScreenDefaults.HorizontalPadding, vertical = 4.dp)
      .semantics { liveRegion = LiveRegionMode.Polite },
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurface,
  )
}
