package dev.pampa.pampanotes.ui.more

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.Icon
import dev.antigravity.fluidengine.feedback.FluidFeedbackLabels
import dev.antigravity.fluidengine.feedback.FluidFeedbackTags
import dev.antigravity.fluidengine.feedback.LocalFluidFeedback
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.fluidLanguage
import dev.antigravity.fluidengine.ui.fluid.icons.Checklist
import dev.antigravity.fluidengine.ui.fluid.icons.CloudUpload
import dev.antigravity.fluidengine.ui.fluid.icons.Download
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Forum
import dev.antigravity.fluidengine.ui.fluid.icons.Info
import dev.antigravity.fluidengine.ui.fluid.icons.Search
import dev.antigravity.fluidengine.ui.fluid.icons.Tune
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidStatusBadge
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.ui.common.RowIcon
import dev.pampa.pampanotes.ui.common.rememberOnceOpened
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.ui.common.UpdateViewModel
import dev.pampa.pampanotes.core.export.ExportScope
import dev.pampa.pampanotes.ui.export.ExportSheet

/**
 * Tutto il resto: cerca, lavori, export, backup, impostazioni.
 *
 * Esiste perche' la barra in basso regge tre schede, non sei: quello che si usa ogni giorno sta
 * nelle prime due, e questa e' la porta per il resto.
 */
@Composable
fun MoreRoute(
  onOpenSearch: () -> Unit,
  onOpenJobs: () -> Unit,
  onOpenSettings: () -> Unit,
  onImport: () -> Unit,
  /** Impostazioni → Informazioni, dove stanno gli aggiornamenti. */
  onOpenAbout: () -> Unit = onOpenSettings,
  viewModel: MoreViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val updates: UpdateViewModel = hiltViewModel()
  val update by updates.state.collectAsStateWithLifecycle()
  var exporting by remember { mutableStateOf(false) }

  FluidScreen(
    title = stringResource(R.string.more_title),
    ambient = FluidAmbient(tone = FluidHeroTone.SecondaryToTertiary),
  ) {
    item { FluidSectionHeader(title = stringResource(R.string.more_section_work)) }
    item {
      FluidListGroup {
        FluidListRow(
          title = stringResource(R.string.search_title),
          subtitle = stringResource(R.string.more_search_detail),
          leading = { RowIcon(FluidIcons.Search, FluidTone.Primary) },
          leadingTile = false,
          onClick = onOpenSearch,
        )
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.jobs_title),
          subtitle = stringResource(R.string.more_jobs_detail),
          leading = { RowIcon(FluidIcons.Checklist, FluidTone.Info) },
          leadingTile = false,
          badge = if (state.activeJobs > 0) {
            { FluidStatusBadge(label = state.activeJobs.toString(), tone = FluidTone.Warning) }
          } else {
            null
          },
          onClick = onOpenJobs,
        )
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.action_import),
          subtitle = stringResource(R.string.more_import_detail),
          leading = { RowIcon(FluidIcons.Download, FluidTone.Success) },
          leadingTile = false,
          onClick = onImport,
        )
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.action_export),
          subtitle = stringResource(R.string.more_export_detail),
          leading = { RowIcon(FluidIcons.CloudUpload, FluidTone.Primary) },
          leadingTile = false,
          onClick = { exporting = true },
        )
      }
    }

    item { FluidSectionHeader(title = stringResource(R.string.more_section_app)) }
    item {
      val feedback = LocalFluidFeedback.current
      val feedbackLabels = FluidFeedbackLabels.of(fluidLanguage())
      FluidListGroup {
        FluidListRow(
          title = stringResource(R.string.settings_title),
          subtitle = stringResource(R.string.more_settings_detail),
          leading = { RowIcon(FluidIcons.Tune, FluidTone.Primary) },
          leadingTile = false,
          onClick = onOpenSettings,
        )
        if (feedback != null) {
          FluidListDivider()
          FluidListRow(
            title = feedbackLabels.title,
            subtitle = feedbackLabels.rowSubtitle,
            leading = { RowIcon(FluidIcons.Forum, FluidTone.Primary) },
            leadingTile = false,
            modifier = Modifier.testTag(FluidFeedbackTags.Row),
            onClick = { feedback.open() },
          )
        }
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.settings_version),
          // Una versione nuova si vede anche qui, dove si guarda la versione.
          subtitle = update.available?.let { stringResource(R.string.more_version_update, state.versionName, it.version) } ?: state.versionName,
          leading = { RowIcon(FluidIcons.Info, if (update.available != null) FluidTone.Primary else FluidTone.Neutral) },
          leadingTile = false,
          meta = "Fluid Engine ${state.engineVersion}",
          onClick = onOpenAbout,
        )
      }
    }
  }

  if (rememberOnceOpened(exporting)) {
    ExportSheet(
      scope = if (exporting) ExportScope.Everything else null,
      onDismiss = { exporting = false },
    )
  }
}
