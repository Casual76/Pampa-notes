package dev.pampa.pampanotes.ui.more

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.feedback.FluidFeedbackTags
import dev.antigravity.fluidengine.feedback.LocalFluidFeedback
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.icons.AutoAwesome
import dev.antigravity.fluidengine.ui.fluid.icons.Checklist
import dev.antigravity.fluidengine.ui.fluid.icons.Cloud
import dev.antigravity.fluidengine.ui.fluid.icons.CloudUpload
import dev.antigravity.fluidengine.ui.fluid.icons.Computer
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Forum
import dev.antigravity.fluidengine.ui.fluid.icons.Group
import dev.antigravity.fluidengine.ui.fluid.icons.Info
import dev.antigravity.fluidengine.ui.fluid.icons.IosShare
import dev.antigravity.fluidengine.ui.fluid.icons.Language
import dev.antigravity.fluidengine.ui.fluid.icons.Link
import dev.antigravity.fluidengine.ui.fluid.icons.Lock
import dev.antigravity.fluidengine.ui.fluid.icons.Mic
import dev.antigravity.fluidengine.ui.fluid.icons.Palette
import dev.antigravity.fluidengine.ui.fluid.icons.Save
import dev.antigravity.fluidengine.ui.fluid.icons.Storage
import dev.antigravity.fluidengine.ui.fluid.icons.Sync
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidStatusBadge
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.export.ExportScope
import dev.pampa.pampanotes.core.settings.TranscriptionProviderId
import dev.pampa.pampanotes.security.LockSafePampaAccountRow
import dev.pampa.pampanotes.ui.cloudcost.CloudCostsSheet
import dev.pampa.pampanotes.ui.common.RowIcon
import dev.pampa.pampanotes.ui.common.UpdateViewModel
import dev.pampa.pampanotes.ui.common.rememberOnceOpened
import dev.pampa.pampanotes.ui.export.ExportSheet
import dev.pampa.pampanotes.ui.home.SyncAttention
import dev.pampa.pampanotes.ui.home.SyncAttentionRow
import dev.pampa.pampanotes.ui.nav.SettingsSection
import dev.pampa.pampanotes.ui.settings.AccountSignIn
import dev.pampa.pampanotes.ui.settings.RemoteFlagsViewModel

/** Wave B · Una riga dell'indice di Altro. [section] e' la pagina che apre (null: un'azione, non una pagina). */
enum class MoreEntry(val section: SettingsSection?) {
  ACCOUNT(null),
  JOBS(null),
  EXPORT_ALL(null),
  WHO_TRANSCRIBES(SettingsSection.TRANSCRIPTION),
  LANGUAGE(SettingsSection.TRANSCRIPTION),
  REFINEMENT(SettingsSection.REFINEMENT),
  CLOUD_COSTS(null),
  SYNC(SettingsSection.SYNC),
  COMPUTER(SettingsSection.SERVICES),
  BACKUP(SettingsSection.BACKUP),
  STORAGE(SettingsSection.STORAGE),
  SHARES(SettingsSection.SHARES),
  GUESTS(SettingsSection.GUESTS),
  EXPORT_SETTINGS(SettingsSection.EXPORT),
  APPEARANCE(SettingsSection.APPEARANCE),
  RECORDINGS(SettingsSection.SECURITY),
  HELP(null),
  ABOUT(SettingsSection.ABOUT),
}

/** I gruppi di Altro: in cima l'account e il lavoro, poi Trascrizione, I tuoi dati, App. */
enum class MoreGroupKey { TOP, TRANSCRIPTION, DATA, APP }

data class MoreGroup(val key: MoreGroupKey, val entries: List<MoreEntry>)

/**
 * Wave B · L'indice di Altro, che dalla 4.0 **e'** l'indice delle impostazioni: due livelli (Altro → la pagina) invece
 * di tre (Altro → Impostazioni → la pagina). Raffinamento c'e' solo con `Flags.Refinement` acceso (Wave A, B5); «Aiuto
 * e segnala un problema» solo se l'app ha il modulo del feedback. Pura.
 */
fun moreIndex(refinementAvailable: Boolean, hasFeedback: Boolean): List<MoreGroup> = listOf(
  MoreGroup(MoreGroupKey.TOP, listOf(MoreEntry.ACCOUNT, MoreEntry.JOBS, MoreEntry.EXPORT_ALL)),
  MoreGroup(
    MoreGroupKey.TRANSCRIPTION,
    listOfNotNull(
      MoreEntry.WHO_TRANSCRIBES,
      MoreEntry.LANGUAGE,
      MoreEntry.REFINEMENT.takeIf { refinementAvailable },
      MoreEntry.CLOUD_COSTS,
    ),
  ),
  MoreGroup(
    MoreGroupKey.DATA,
    listOf(
      MoreEntry.SYNC,
      MoreEntry.COMPUTER,
      MoreEntry.BACKUP,
      MoreEntry.STORAGE,
      MoreEntry.SHARES,
      MoreEntry.GUESTS,
      MoreEntry.EXPORT_SETTINGS,
    ),
  ),
  MoreGroup(
    MoreGroupKey.APP,
    listOfNotNull(MoreEntry.APPEARANCE, MoreEntry.RECORDINGS, MoreEntry.HELP.takeIf { hasFeedback }, MoreEntry.ABOUT),
  ),
)

/** I tag di prova di Altro. */
object MoreTags {
  fun group(key: MoreGroupKey): String = "more-group-${key.name.lowercase()}"
  fun entry(entry: MoreEntry): String = "more-entry-${entry.name.lowercase()}"
}

/**
 * Altro: l'account, i lavori, l'esportazione, e tutte le impostazioni in tre gruppi.
 *
 * Wave B (4.0) · Prima qui c'era una riga «Impostazioni» che apriva un indice di dodici sezioni, che aprivano la loro
 * pagina: tre livelli per cambiare la lingua. Adesso le sezioni stanno qui, raggruppate per quello che toccano
 * (Trascrizione, I tuoi dati, App), con l'icona e lo stato in una parola al posto dei sottotitoli. La rotta
 * `Routes.SETTINGS` resta per chi ci arriva da un link o da un test, ma dalla navigazione di tutti i giorni no.
 */
@Composable
fun MoreRoute(
  onOpenJobs: () -> Unit,
  onOpenSection: (SettingsSection) -> Unit,
  viewModel: MoreViewModel = hiltViewModel(),
  flags: RemoteFlagsViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val syncOffer by viewModel.syncOffer.collectAsStateWithLifecycle()
  val refinementAvailable by flags.refinementAvailable.collectAsStateWithLifecycle()
  val updates: UpdateViewModel = hiltViewModel()
  val update by updates.state.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val storeAccount by remember(context) { PampaAccount.state(context) }.collectAsStateWithLifecycle()
  val syncAttention = state.sync.attention(
    storeSignedIn = storeAccount is AccountState.SignedIn,
    isOfficialUrl = { url -> AccountSignIn.isOfficialSyncUrl(url) },
  )
  val feedback = LocalFluidFeedback.current
  MoreScreen(
    state = state,
    refinementAvailable = refinementAvailable,
    hasFeedback = feedback != null,
    updateAvailable = update.available?.version,
    accountRow = { LockSafePampaAccountRow() },
    syncAttention = syncAttention,
    syncOffer = syncOffer,
    onSyncClick = { attention -> if (attention == SyncAttention.OFFER_ENABLE) viewModel.enableSync(context) else onOpenSection(SettingsSection.SYNC) },
    onDismissSyncOffer = viewModel::dismissSyncOffer,
    onOpenJobs = onOpenJobs,
    onOpenSection = onOpenSection,
    onOpenFeedback = { feedback?.open() },
  )
}

/** Altro senza ViewModel: i test la compongono con uno stato scritto a mano. */
@Composable
internal fun MoreScreen(
  state: MoreUiState,
  refinementAvailable: Boolean,
  hasFeedback: Boolean,
  updateAvailable: String?,
  accountRow: @Composable () -> Unit,
  syncAttention: SyncAttention?,
  syncOffer: dev.pampa.pampanotes.ui.home.SyncOfferState,
  onSyncClick: (SyncAttention) -> Unit,
  onDismissSyncOffer: () -> Unit,
  onOpenJobs: () -> Unit,
  onOpenSection: (SettingsSection) -> Unit,
  onOpenFeedback: () -> Unit,
  exportSheet: @Composable (ExportScope?, () -> Unit) -> Unit = { scope, dismiss -> ExportSheet(scope = scope, onDismiss = dismiss) },
  cloudCostsSheet: @Composable (Boolean, () -> Unit) -> Unit = { visible, dismiss -> CloudCostsSheet(visible = visible, onDismiss = dismiss) },
) {
  var exporting by remember { mutableStateOf(false) }
  var showingCloudCosts by remember { mutableStateOf(false) }
  val groups = remember(refinementAvailable, hasFeedback) { moreIndex(refinementAvailable, hasFeedback) }

  FluidScreen(
    title = stringResource(R.string.more_title),
    ambient = FluidAmbient(tone = FluidHeroTone.SecondaryToTertiary),
  ) {
    groups.forEach { group ->
      groupTitle(group.key)?.let { titleRes -> item(key = "header-${group.key}") { FluidSectionHeader(title = stringResource(titleRes)) } }
      item(key = "group-${group.key}") {
        FluidListGroup(modifier = Modifier.testTag(MoreTags.group(group.key))) {
          group.entries.forEachIndexed { index, entry ->
            if (index > 0) FluidListDivider()
            when (entry) {
              MoreEntry.ACCOUNT -> accountRow()
              else -> EntryRow(
                entry = entry,
                state = state,
                updateAvailable = updateAvailable,
                onClick = {
                  when (entry) {
                    MoreEntry.JOBS -> onOpenJobs()
                    MoreEntry.EXPORT_ALL -> { exporting = true }
                    MoreEntry.CLOUD_COSTS -> { showingCloudCosts = true }
                    MoreEntry.HELP -> onOpenFeedback()
                    else -> entry.section?.let(onOpenSection)
                  }
                },
              )
            }
          }
        }
      }
      // L'offerta della sincronizzazione a un tocco (o l'avviso di una sincronizzazione ferma), subito sotto l'account.
      if (group.key == MoreGroupKey.TOP) {
        syncAttention?.let { attention ->
          item(key = "sync-attention") {
            SyncAttentionRow(attention = attention, offer = syncOffer, onClick = { onSyncClick(attention) }, onDismiss = onDismissSyncOffer)
          }
        }
      }
    }
  }

  if (rememberOnceOpened(exporting)) {
    exportSheet(if (exporting) ExportScope.Everything else null) { exporting = false }
  }
  if (rememberOnceOpened(showingCloudCosts)) {
    cloudCostsSheet(showingCloudCosts) { showingCloudCosts = false }
  }
}

private fun groupTitle(key: MoreGroupKey): Int? = when (key) {
  MoreGroupKey.TOP -> null
  MoreGroupKey.TRANSCRIPTION -> R.string.settings_section_transcription
  MoreGroupKey.DATA -> R.string.more_section_data
  MoreGroupKey.APP -> R.string.more_section_app
}

/** Una riga dell'indice: icona, nome, e a destra lo stato in una parola (o un contatore), niente sottotitoli. */
@Composable
private fun EntryRow(entry: MoreEntry, state: MoreUiState, updateAvailable: String?, onClick: () -> Unit) {
  val (icon, tone) = entryIcon(entry)
  val badge: (@Composable () -> Unit)? = when {
    entry == MoreEntry.JOBS && state.activeJobs > 0 -> {
      { FluidStatusBadge(label = state.activeJobs.toString(), tone = FluidTone.Info) }
    }
    entry == MoreEntry.JOBS && state.failedJobs > 0 -> {
      { FluidStatusBadge(label = state.failedJobs.toString(), tone = FluidTone.Danger) }
    }
    entry == MoreEntry.ABOUT && updateAvailable != null -> {
      { FluidStatusBadge(label = stringResource(R.string.more_update_badge), tone = FluidTone.Primary) }
    }
    else -> null
  }
  FluidListRow(
    title = entryTitle(entry),
    // Niente sottotitoli: lo stato, quando c'e', e' una parola a destra.
    subtitle = "",
    meta = entryMeta(entry, state),
    leading = { RowIcon(icon, tone) },
    leadingTile = false,
    badge = badge,
    onClick = onClick,
    // La riga dell'aiuto tiene il tag dell'engine, come prima (il modulo del feedback la cerca cosi').
    modifier = Modifier.testTag(if (entry == MoreEntry.HELP) FluidFeedbackTags.Row else MoreTags.entry(entry)),
  )
}

@Composable
private fun entryTitle(entry: MoreEntry): String = stringResource(
  when (entry) {
    MoreEntry.ACCOUNT -> R.string.more_row_account
    MoreEntry.JOBS -> R.string.jobs_title
    MoreEntry.EXPORT_ALL -> R.string.more_row_export_all
    MoreEntry.WHO_TRANSCRIBES -> R.string.settings_provider_header
    MoreEntry.LANGUAGE -> R.string.more_row_language
    MoreEntry.REFINEMENT -> R.string.settings_section_refinement
    MoreEntry.CLOUD_COSTS -> R.string.cloud_cost_title
    MoreEntry.SYNC -> R.string.settings_section_sync
    MoreEntry.COMPUTER -> R.string.provider_custom
    MoreEntry.BACKUP -> R.string.settings_section_backup
    MoreEntry.STORAGE -> R.string.settings_section_storage
    MoreEntry.SHARES -> R.string.settings_section_shares
    MoreEntry.GUESTS -> R.string.settings_section_guests
    MoreEntry.EXPORT_SETTINGS -> R.string.settings_section_export
    MoreEntry.APPEARANCE -> R.string.settings_section_appearance
    MoreEntry.RECORDINGS -> R.string.more_row_recordings
    MoreEntry.HELP -> R.string.more_row_help
    MoreEntry.ABOUT -> R.string.more_row_about
  },
)

/** Lo stato in una parola, dove ce n'e' uno vero: chi trascrive, la lingua, il computer, la versione. */
@Composable
private fun entryMeta(entry: MoreEntry, state: MoreUiState): String? = when (entry) {
  MoreEntry.WHO_TRANSCRIBES -> stringResource(
    when (state.provider) {
      TranscriptionProviderId.GROQ -> R.string.provider_groq
      TranscriptionProviderId.OPENROUTER -> R.string.provider_openrouter
      TranscriptionProviderId.MISTRAL -> R.string.provider_mistral
      TranscriptionProviderId.CUSTOM -> R.string.provider_custom
    },
  )
  MoreEntry.LANGUAGE -> if (state.language == "auto") stringResource(R.string.language_auto) else state.language.uppercase()
  MoreEntry.COMPUTER -> if (state.hasEndpoint) stringResource(R.string.more_computer_linked) else null
  MoreEntry.ABOUT -> state.versionName
  else -> null
}

private fun entryIcon(entry: MoreEntry): Pair<ImageVector, FluidTone> = when (entry) {
  MoreEntry.ACCOUNT -> FluidIcons.Sync to FluidTone.Primary
  MoreEntry.JOBS -> FluidIcons.Checklist to FluidTone.Info
  MoreEntry.EXPORT_ALL -> FluidIcons.IosShare to FluidTone.Primary
  MoreEntry.WHO_TRANSCRIBES -> FluidIcons.Mic to FluidTone.Primary
  MoreEntry.LANGUAGE -> FluidIcons.Language to FluidTone.Info
  MoreEntry.REFINEMENT -> FluidIcons.AutoAwesome to FluidTone.Primary
  MoreEntry.CLOUD_COSTS -> FluidIcons.Cloud to FluidTone.Warning
  MoreEntry.SYNC -> FluidIcons.Sync to FluidTone.Info
  MoreEntry.COMPUTER -> FluidIcons.Computer to FluidTone.Success
  MoreEntry.BACKUP -> FluidIcons.Save to FluidTone.Success
  MoreEntry.STORAGE -> FluidIcons.Storage to FluidTone.Neutral
  MoreEntry.SHARES -> FluidIcons.Link to FluidTone.Primary
  MoreEntry.GUESTS -> FluidIcons.Group to FluidTone.Info
  MoreEntry.EXPORT_SETTINGS -> FluidIcons.CloudUpload to FluidTone.Primary
  MoreEntry.APPEARANCE -> FluidIcons.Palette to FluidTone.Primary
  MoreEntry.RECORDINGS -> FluidIcons.Lock to FluidTone.Neutral
  MoreEntry.HELP -> FluidIcons.Forum to FluidTone.Primary
  MoreEntry.ABOUT -> FluidIcons.Info to FluidTone.Neutral
}
