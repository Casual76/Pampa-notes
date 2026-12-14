package dev.pampa.pampanotes.quaderno

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidMetrics
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidScreenDefaults
import dev.antigravity.fluidengine.ui.fluid.icons.Description
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Slideshow
import dev.antigravity.fluidengine.ui.fluid.icons.TableChart
import dev.antigravity.fluidengine.ui.theme.FluidCard
import dev.antigravity.fluidengine.ui.theme.FluidToneTile
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.DocumentKind
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo

/**
 * NUCLEO §5.1 / §5.4 · Stato in sola lettura aperto dalla rotta `editor:<id>` per documenti di tipo o versione
 * contenitore più nuovi di questa app: informa l'utente senza mai modificare o riscrivere il file su disco.
 */
internal data class UnsupportedDocumentView(
  val info: NoteInfo,
  val containerVersion: Int,
)

internal fun documentKindIcon(kind: String): ImageVector = when (kind) {
  DocumentKind.SHEET -> FluidIcons.TableChart
  DocumentKind.SLIDES -> FluidIcons.Slideshow
  else -> FluidIcons.Description
}

@Composable
internal fun documentKindLabel(kind: String): String = when (kind) {
  DocumentKind.NOTE -> stringResource(R.string.qmulti_kind_note)
  DocumentKind.SHEET -> stringResource(R.string.qmulti_kind_sheet)
  DocumentKind.SLIDES -> stringResource(R.string.qmulti_kind_slides)
  else -> stringResource(R.string.qmulti_kind_other, kind)
}

@Composable
internal fun UnsupportedDocumentPage(
  document: UnsupportedDocumentView,
  onBack: () -> Unit,
) {
  val title = document.info.title.ifBlank { stringResource(R.string.note_untitled) }
  val kindLabel = documentKindLabel(document.info.kind)
  val versionLabel = stringResource(R.string.qmulti_container_version, document.containerVersion)
  FluidScreen(
    title = title,
    onBack = onBack,
  ) {
    item("unsupported-card") {
      FluidCard(
        modifier = Modifier.fillMaxWidth().padding(top = FluidScreenDefaults.HorizontalPadding),
        glass = true,
      ) {
        Column(
          modifier = Modifier.fillMaxWidth().padding(FluidMetrics.GlassSpacing),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
        ) {
          FluidToneTile(color = MaterialTheme.colorScheme.secondaryContainer) {
            Icon(
              imageVector = documentKindIcon(document.info.kind),
              contentDescription = kindLabel,
              tint = MaterialTheme.colorScheme.onSecondaryContainer,
              modifier = Modifier.size(28.dp),
            )
          }
          Text(
            text = stringResource(R.string.qmulti_unsupported_title),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
          )
          Text(
            text = "$kindLabel · $versionLabel",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.Center,
          )
          Text(
            text = stringResource(R.string.qmulti_unsupported_detail),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
          )
          FluidButton(
            text = stringResource(R.string.qmulti_back_to_library),
            onClick = onBack,
            modifier = Modifier.padding(top = FluidMetrics.GlassSpacing),
          )
        }
      }
    }
  }
}
