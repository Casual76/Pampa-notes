package dev.pampa.pampanotes.ui.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import kotlin.math.roundToInt
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.unit.dp
import dev.pampa.pampanotes.ui.common.RowIcon
import dev.pampa.pampanotes.ui.common.rememberAppearanceStrings
import dev.pampa.pampanotes.ui.common.rememberUpdateStrings
import dev.pampa.pampanotes.ui.theme.PampaNotesBrand
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.pampa.pampanotes.security.LockSafePampaAccountRow
import dev.antigravity.fluidengine.diagnostics.FluidDiagnostics
import dev.antigravity.fluidengine.diagnostics.FluidDiagnosticsConsent
import dev.antigravity.fluidengine.diagnostics.FluidDiagnosticsDataPage
import dev.antigravity.fluidengine.diagnostics.FluidDiagnosticsKind
import dev.antigravity.fluidengine.diagnostics.FluidDiagnosticsLabels
import dev.antigravity.fluidengine.diagnostics.FluidDiagnosticsLicenses
import dev.antigravity.fluidengine.diagnostics.FluidDiagnosticsRecord
import dev.antigravity.fluidengine.diagnostics.FluidDiagnosticsSettingsGroup
import dev.antigravity.fluidengine.diagnostics.FluidDiagnosticsTags
import dev.antigravity.fluidengine.feedback.FluidFeedbackRow
import dev.antigravity.fluidengine.feedback.LocalFluidFeedback
import dev.antigravity.fluidengine.ink.FluidInkLicenses
import dev.antigravity.fluidengine.playback.FluidPlaybackLicenses
import dev.antigravity.fluidengine.qr.FluidQrLicenses
import dev.antigravity.fluidengine.scan.FluidScanLicenses
import dev.antigravity.fluidengine.security.FluidAppLockSettingsGroup
import dev.antigravity.fluidengine.security.FluidBiometrics
import dev.antigravity.fluidengine.security.rememberFluidSystemAuthenticator
import dev.antigravity.fluidengine.vault.VaultAuthResult
import dev.antigravity.fluidengine.foundation.audio.FluidRecordingQuality
import dev.antigravity.fluidengine.ui.fluid.FluidRecordingQualityRow
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import dev.antigravity.fluidengine.viewer.office.FluidOfficeLicenses
import dev.antigravity.fluidengine.viewer.pdf.FluidPdfLicenses
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidConfirmationDialog
import dev.antigravity.fluidengine.ui.fluid.FluidEngineLicenses
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSheet
import dev.antigravity.fluidengine.ui.fluid.FluidIcon
import dev.antigravity.fluidengine.ui.fluid.FluidLicense
import dev.antigravity.fluidengine.ui.fluid.FluidSheetDetent
import dev.antigravity.fluidengine.ui.fluid.FluidSheetScaffold
import dev.antigravity.fluidengine.ui.fluid.fluidFormatLocale
import dev.antigravity.fluidengine.ui.fluid.fluidGroupedItems
import dev.antigravity.fluidengine.ui.fluid.fluidLanguage
import dev.antigravity.fluidengine.ui.fluid.fluidLicensesSection
import dev.antigravity.fluidengine.ui.fluid.fluidAppearanceSection
import dev.antigravity.fluidengine.ui.fluid.icons.Delete
import dev.antigravity.fluidengine.ui.fluid.icons.Insights
import dev.antigravity.fluidengine.ui.fluid.icons.PhoneAndroid
import dev.antigravity.fluidengine.ui.fluid.icons.Shield
import dev.antigravity.fluidengine.ui.fluid.icons.Speed
import dev.antigravity.fluidengine.ui.fluid.icons.Warning
import dev.antigravity.fluidengine.ui.theme.FluidEmptyState
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import dev.antigravity.fluidengine.ui.fluid.FluidUpdateStrings
import dev.antigravity.fluidengine.ui.fluid.FluidAppearanceStrings
import dev.antigravity.fluidengine.ui.fluid.FluidChoiceRow
import dev.antigravity.fluidengine.ui.fluid.FluidToggleRow
import dev.antigravity.fluidengine.ui.fluid.FluidChip
import dev.pampa.pampanotes.core.audio.ChunkPolicy
import dev.pampa.pampanotes.core.transcription.CompanionModels
import dev.pampa.pampanotes.core.transcription.CompanionSaveResult
import dev.pampa.pampanotes.core.transcription.CompanionStatus
import dev.pampa.pampanotes.core.transcription.TranscriptMode
import dev.pampa.pampanotes.core.transcription.VramMode
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.foundation.EngineBuild
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidSegmentedControl
import dev.antigravity.fluidengine.ui.fluid.FluidSelect
import dev.antigravity.fluidengine.ui.fluid.FluidSelectOption
import dev.antigravity.fluidengine.ui.fluid.FluidDisclosureGroup
import dev.antigravity.fluidengine.ui.fluid.FluidPickerOption
import dev.antigravity.fluidengine.ui.fluid.FluidPickerRow
import dev.antigravity.fluidengine.ui.fluid.FluidSliderRow
import dev.antigravity.fluidengine.ui.fluid.rememberFluidDisclosureState
import dev.antigravity.fluidengine.ui.fluid.FluidSwitch
import dev.antigravity.fluidengine.ui.fluid.FluidTextField
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidStatusBadge
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.BuildConfig
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.ui.common.rememberDraft
import dev.pampa.pampanotes.ui.common.UpdateViewModel
import dev.pampa.pampanotes.ui.common.updatesSection
import dev.pampa.pampanotes.update.UpdateUiState
import dev.pampa.pampanotes.core.export.ExportOptions
import dev.pampa.pampanotes.core.settings.PampaSettings
import dev.pampa.pampanotes.core.settings.RefinementPreset
import dev.pampa.pampanotes.core.settings.SpeakerSeparation
import dev.pampa.pampanotes.core.settings.TranscriptionProviderId
import dev.pampa.pampanotes.ui.common.jobErrorText
import dev.pampa.pampanotes.ui.export.ExportChoices
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.SystemUpdateAlt
import dev.antigravity.fluidengine.ui.fluid.icons.Computer
import androidx.compose.material3.Icon
import androidx.compose.runtime.saveable.rememberSaveable
import dev.pampa.pampanotes.ui.nav.SettingsSection

/** Wave B · Il tag della riga «PC collegato · Cambia» di Servizi, per i test. */
const val SERVICES_COMPUTER_SUMMARY_TAG = "services-computer-summary"

/**
 * Le sezioni, nell'ordine in cui si leggono.
 *
 * Prima quello che riguarda il testo che entra — servizi, trascrizione, raffinamento — poi quello
 * che esce, poi l'app. Non e' l'ordine dell'enum: quello e' l'ordine in cui sono state scritte.
 */
/** B5 · Le sezioni dell'indice: Raffinamento solo se `Flags.Refinement` e' acceso. */
internal fun visibleSettingsSections(refinementAvailable: Boolean): List<SettingsSection> =
  if (refinementAvailable) settingsSections else settingsSections - SettingsSection.REFINEMENT

private val settingsSections = listOf(
  SettingsSection.SERVICES,
  SettingsSection.TRANSCRIPTION,
  SettingsSection.REFINEMENT,
  SettingsSection.EXPORT,
  SettingsSection.BACKUP,
  SettingsSection.STORAGE,
  SettingsSection.SYNC,
  SettingsSection.SHARES,
  SettingsSection.GUESTS,
  SettingsSection.SECURITY,
  SettingsSection.APPEARANCE,
  SettingsSection.ABOUT,
)

/**
 * L'indice delle impostazioni: una riga per sezione, e la sezione e' una pagina sua.
 *
 * Era una pagina sola con trentasei voci di fila, e si leggeva come un muro. Cinque righe si
 * riconoscono; sul tablet l'indice sta a sinistra e la sezione a destra.
 */
@Composable
fun SettingsRoute(
  onBack: () -> Unit,
  onOpenSection: (SettingsSection) -> Unit,
  flags: RemoteFlagsViewModel = hiltViewModel(),
) {
  // B5 · Raffinamento spento da remoto (`Flags.Refinement`): la sezione non c'e' nell'indice.
  val refinementAvailable by flags.refinementAvailable.collectAsStateWithLifecycle()
  val sections = remember(refinementAvailable) { visibleSettingsSections(refinementAvailable) }
  FluidScreen(
    title = stringResource(R.string.settings_title),
    onBack = onBack,
    ambient = FluidAmbient(tone = FluidHeroTone.PrimaryToSecondary),
  ) {
    item(key = "pampa_account") {
      FluidListGroup {
        LockSafePampaAccountRow()
      }
    }
    item {
      FluidListGroup {
        sections.forEachIndexed { index, section ->
          if (index > 0) FluidListDivider()
          FluidListRow(
            title = section.label(),
            subtitle = section.detail(),
            meta = if (section == SettingsSection.ABOUT) BuildConfig.VERSION_NAME else null,
            onClick = { onOpenSection(section) },
          )
        }
      }
    }
  }
}

@Composable
fun SettingsSection.label(): String = stringResource(
  when (this) {
    SettingsSection.SERVICES -> R.string.settings_section_services
    SettingsSection.TRANSCRIPTION -> R.string.settings_section_transcription
    SettingsSection.REFINEMENT -> R.string.settings_section_refinement
    SettingsSection.EXPORT -> R.string.settings_section_export
    SettingsSection.BACKUP -> R.string.settings_section_backup
    SettingsSection.APPEARANCE -> R.string.settings_section_appearance
    SettingsSection.SECURITY -> R.string.settings_section_security
    SettingsSection.STORAGE -> R.string.settings_section_storage
    SettingsSection.SYNC -> R.string.settings_section_sync
    SettingsSection.SHARES -> R.string.settings_section_shares
    SettingsSection.GUESTS -> R.string.settings_section_guests
    SettingsSection.ABOUT -> R.string.settings_section_about
    SettingsSection.DIAGNOSTICS -> R.string.settings_section_diagnostics
    SettingsSection.INSTALL -> R.string.install_title
  },
)

@Composable
private fun SettingsSection.detail(): String = stringResource(
  when (this) {
    SettingsSection.SERVICES -> R.string.settings_section_services_detail
    SettingsSection.TRANSCRIPTION -> R.string.settings_section_transcription_detail
    SettingsSection.REFINEMENT -> R.string.settings_section_refinement_detail
    SettingsSection.APPEARANCE -> R.string.settings_section_appearance_detail
    SettingsSection.SECURITY -> R.string.settings_section_security_detail
    SettingsSection.ABOUT -> R.string.settings_section_about_detail
    SettingsSection.DIAGNOSTICS -> R.string.settings_section_diagnostics_detail
    SettingsSection.EXPORT -> R.string.settings_section_export_detail
    SettingsSection.BACKUP -> R.string.settings_section_backup_detail
    SettingsSection.STORAGE -> R.string.settings_section_storage_detail
    SettingsSection.SYNC -> R.string.settings_section_sync_detail
    SettingsSection.SHARES -> R.string.settings_section_shares_detail
    SettingsSection.GUESTS -> R.string.settings_section_guests_detail
    SettingsSection.INSTALL -> R.string.install_row_detail
  },
)

/**
 * Una sezione delle impostazioni: la sua pagina, con dentro solo le sue voci.
 *
 * Backup e archiviazione hanno un ViewModel loro e stanno in un file loro: scrivono su disco e
 * cancellano file, cioe' fanno un mestiere diverso dal salvare una preferenza, e tenerli qui
 * avrebbe fatto di [SettingsViewModel] il posto da cui passa tutto.
 */
@Composable
fun SettingsSectionRoute(
  section: SettingsSection,
  onBack: () -> Unit,
  /** Da una sezione a un'altra: Archiviazione manda a Servizi chi non ha ancora collegato il computer. */
  onOpenSection: (SettingsSection) -> Unit = {},
) {
  when (section) {
    SettingsSection.BACKUP -> BackupSectionRoute(onBack = onBack)
    SettingsSection.STORAGE -> StorageSectionRoute(onBack = onBack, onOpenServices = { onOpenSection(SettingsSection.SERVICES) })
    SettingsSection.SYNC -> SyncSectionRoute(onBack = onBack)
    SettingsSection.SHARES -> SharesSectionRoute(onBack = onBack)
    SettingsSection.GUESTS -> GuestsSectionRoute(onBack = onBack)
    SettingsSection.DIAGNOSTICS -> DiagnosticsSectionRoute(onBack = onBack)
    SettingsSection.INSTALL -> InstallCompanionRoute(onBack = onBack)
    SettingsSection.SECURITY -> SecuritySectionRoute(onBack = onBack)
    else -> PreferencesSectionRoute(section = section, onBack = onBack, onOpenSection = onOpenSection)
  }
}

@Composable
private fun PreferencesSectionRoute(
  section: SettingsSection,
  onBack: () -> Unit,
  onOpenSection: (SettingsSection) -> Unit,
  viewModel: SettingsViewModel = hiltViewModel(),
) {
  val engine by viewModel.engineSettings.collectAsStateWithLifecycle()
  val appearanceOrigin by viewModel.appearanceOrigin.collectAsStateWithLifecycle()
  val settings by viewModel.settings.collectAsStateWithLifecycle()
  val updates: UpdateViewModel = hiltViewModel()
  val update by updates.state.collectAsStateWithLifecycle()
  val services by viewModel.services.collectAsStateWithLifecycle()
  val exportDefaults by viewModel.exportDefaults.collectAsStateWithLifecycle()
  val refinementAvailable by viewModel.refinementAvailable.collectAsStateWithLifecycle()

  var groqKey by remember { mutableStateOf("") }
  var openRouterKey by remember { mutableStateOf("") }
  var mistralKey by remember { mutableStateOf("") }
  var endpointUrl by remember(settings.endpointUrl) { mutableStateOf(settings.endpointUrl) }
  var endpointRemoteUrl by remember(settings.endpointRemoteUrl) { mutableStateOf(settings.endpointRemoteUrl) }
  var endpointToken by remember { mutableStateOf("") }

  val companion by viewModel.companionState.collectAsStateWithLifecycle()
  // «Computer di casa, avanzate» aperto o chiuso: resta com'era tornando indietro da un'altra pagina.
  var advancedOpen by rememberSaveable { mutableStateOf(false) }

  // Le parole dei pezzi dell'engine, nella lingua dell'app.
  val appearanceStrings = rememberAppearanceStrings()
  val updateStrings = rememberUpdateStrings()
  val subjectNote = stringResource(R.string.settings_subject_accent_detail)
  val licensesTitle = stringResource(R.string.licenses_title)
  val licensesNote = stringResource(R.string.licenses_note, EngineBuild.VERSION)
  val diagnostics = remember { FluidDiagnostics.get() }
  val diagnosticsLabels = rememberLocalDiagnosticsLabels(diagnostics)
  val hasFeedback = LocalFluidFeedback.current != null
  // Android chiede il permesso di installare una volta: di ritorno dalle sue impostazioni l'installazione riparte.
  if (section == SettingsSection.ABOUT) {
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { updates.onResume() }
  }

  // B5 · Con `Flags.Refinement` spento il catalogo di Groq non si chiede: non c'e' niente da scegliere.
  if (section == SettingsSection.REFINEMENT) {
    LaunchedEffect(refinementAvailable) { if (refinementAvailable) viewModel.loadRefinementModels() }
  }
  // La memoria video si chiede al computer entrando in Trascrizione, e solo se un computer c'e':
  // le impostazioni arrivano da DataStore un attimo dopo la pagina, da qui la chiave.
  if (section == SettingsSection.TRANSCRIPTION) {
    LaunchedEffect(settings.hasEndpoint) { if (settings.hasEndpoint) viewModel.loadCompanion() }
  }

  if (section == SettingsSection.SERVICES || section == SettingsSection.TRANSCRIPTION) {
    LaunchedEffect(services.openRouterKeyPresent) {
      if (services.openRouterKeyPresent) viewModel.loadOpenRouterModels()
    }
  }

  var setupProvider by rememberSaveable(settings.transcriptionProvider) { mutableStateOf(settings.transcriptionProvider) }
  // Wave B · Con un computer gia' collegato la pagina mostra una riga («PC collegato · Cambia»), non i campi aperti.
  var editingComputer by rememberSaveable { mutableStateOf(false) }
  FluidScreen(
    title = section.label(),
    onBack = onBack,
    ambient = FluidAmbient(tone = FluidHeroTone.PrimaryToSecondary),
  ) {
    when (section) {
      SettingsSection.SERVICES -> {
        // Browsing setup is independent of the active provider and the privacy restriction.
        item { FluidSectionFootnote(text = stringResource(R.string.services_setup_detail)) }
        item {
          val options = listOf(
            FluidSelectOption(TranscriptionProviderId.GROQ, stringResource(R.string.provider_groq)),
            FluidSelectOption(TranscriptionProviderId.OPENROUTER, stringResource(R.string.provider_openrouter)),
            FluidSelectOption(TranscriptionProviderId.MISTRAL, stringResource(R.string.provider_mistral)),
            FluidSelectOption(TranscriptionProviderId.CUSTOM, stringResource(R.string.provider_custom)),
          )
          FluidSelect(
            options = options,
            selected = setupProvider,
            onSelect = { setupProvider = it },
            modifier = Modifier.fillMaxWidth(),
          )
        }
        // Wave B · «Chi trascrive» si sceglie in un posto solo (Trascrizione): qui si configurano i servizi.
        if (setupProvider == TranscriptionProviderId.OPENROUTER) {
          openRouterSettings(settings, services, openRouterKey, { openRouterKey = it }, {
            viewModel.saveOpenRouterKey(openRouterKey)
            openRouterKey = ""
          }, viewModel)
        }
        if (setupProvider == TranscriptionProviderId.MISTRAL) {
          mistralSettings(settings, services, mistralKey, { mistralKey = it }, {
            viewModel.saveMistralKey(mistralKey)
            mistralKey = ""
          }, viewModel)
        }
        servicesSection(
          provider = setupProvider,
          services = services,
          groqKey = groqKey,
          onGroqKeyChange = { groqKey = it },
          onVerifyGroq = {
            viewModel.saveGroqKey(groqKey)
            groqKey = ""
          },
          endpointUrl = endpointUrl,
          onEndpointUrlChange = { endpointUrl = it },
          endpointRemoteUrl = endpointRemoteUrl,
          onEndpointRemoteUrlChange = { endpointRemoteUrl = it },
          endpointToken = endpointToken,
          onEndpointTokenChange = { endpointToken = it },
          onTestEndpoint = {
            viewModel.saveAndTestEndpoint(endpointUrl, endpointRemoteUrl, endpointToken)
          },
          onInstall = { onOpenSection(SettingsSection.INSTALL) },
          computerLinked = settings.hasEndpoint && !editingComputer,
          computerAddress = settings.endpointUrl.ifBlank { settings.endpointRemoteUrl },
          onChangeComputer = { editingComputer = true },
        )
      }

      SettingsSection.TRANSCRIPTION -> transcriptionSection(
        settings = settings,
        companion = companion,
        services = services,
        advancedOpen = advancedOpen,
        onToggleAdvanced = { advancedOpen = !advancedOpen },
        onOpenServices = { onOpenSection(SettingsSection.SERVICES) },
        viewModel = viewModel,
      )
      SettingsSection.REFINEMENT -> refinementSection(
        settings = settings,
        services = services,
        available = refinementAvailable,
        viewModel = viewModel,
      )
      SettingsSection.APPEARANCE -> appearanceSection(
        engine = engine,
        settings = settings,
        appearanceOrigin = appearanceOrigin,
        strings = appearanceStrings,
        subjectNote = subjectNote,
        viewModel = viewModel,
      )
      SettingsSection.ABOUT -> aboutSection(
        update = update,
        updates = updates,
        updateStrings = updateStrings,
        diagnostics = diagnostics,
        diagnosticsLabels = diagnosticsLabels,
        hasFeedback = hasFeedback,
        onOpenDiagnostics = { onOpenSection(SettingsSection.DIAGNOSTICS) },
        licensesTitle = licensesTitle,
        licensesNote = licensesNote,
      )
      SettingsSection.EXPORT -> exportSection(defaults = exportDefaults, viewModel = viewModel)
      // Hanno una pagina loro, e qui non ci si arriva mai.
      SettingsSection.BACKUP, SettingsSection.STORAGE, SettingsSection.SYNC, SettingsSection.SHARES, SettingsSection.GUESTS,
      SettingsSection.SECURITY, SettingsSection.DIAGNOSTICS, SettingsSection.INSTALL -> Unit
    }
  }
}

// -------------------------------------------------------------------------------------------------
// Servizi
// -------------------------------------------------------------------------------------------------

private fun LazyListScope.servicesSection(
  provider: TranscriptionProviderId,
  services: ServicesUiState,
  groqKey: String,
  onGroqKeyChange: (String) -> Unit,
  onVerifyGroq: () -> Unit,
  endpointUrl: String,
  onEndpointUrlChange: (String) -> Unit,
  endpointRemoteUrl: String,
  onEndpointRemoteUrlChange: (String) -> Unit,
  endpointToken: String,
  onEndpointTokenChange: (String) -> Unit,
  onTestEndpoint: () -> Unit,
  onInstall: () -> Unit,
  /** Wave B · Il computer di casa e' gia' collegato e non lo si sta cambiando: una riga, non il modulo. */
  computerLinked: Boolean = false,
  computerAddress: String = "",
  onChangeComputer: () -> Unit = {},
) {
  if (provider == TranscriptionProviderId.GROQ) {
    item {
      FluidListGroup {
        FluidListRow(
          title = stringResource(R.string.settings_groq),
          subtitle = when {
            services.groqVerified -> stringResource(R.string.settings_groq_verified)
            services.groqKeyPresent -> stringResource(R.string.settings_groq_unverified)
            else -> stringResource(R.string.settings_groq_missing)
          },
          badge = if (services.groqVerified) {
            { FluidStatusBadge(label = stringResource(R.string.settings_ok), tone = FluidTone.Success) }
          } else {
            null
          },
        )
      }
    }

    item {
      FluidTextField(
        value = groqKey,
        onValueChange = onGroqKeyChange,
        label = stringResource(R.string.settings_groq_key),
        placeholder = "gsk_…",
        secret = true,
        supportingText = stringResource(R.string.settings_groq_key_hint),
        modifier = Modifier.fillMaxWidth(),
      )
    }

    item {
      FluidButton(
        text = stringResource(R.string.settings_verify),
        onClick = onVerifyGroq,
        enabled = groqKey.isNotBlank() && services.groqCheck !is CheckState.Running,
        loading = services.groqCheck is CheckState.Running,
        fillWidth = true,
        modifier = Modifier.fillMaxWidth(),
      )
    }

    (services.groqCheck as? CheckState.Failed)?.let { failed ->
      item {
        FluidInlineMessage(
          message = jobErrorText(failed.reason, null),
          title = stringResource(R.string.settings_groq),
          tone = FluidTone.Danger,
        )
      }
    }
    (services.groqCheck as? CheckState.Ok)?.let { ok ->
      item {
        FluidInlineMessage(
          message = stringResource(R.string.settings_groq_ok, ok.detail),
          title = stringResource(R.string.settings_groq),
          tone = FluidTone.Success,
        )
      }
    }

  }
  if (provider != TranscriptionProviderId.CUSTOM) return

  item {
    FluidSectionHeader(
      title = stringResource(R.string.settings_endpoint),
      detail = stringResource(R.string.settings_endpoint_detail).takeUnless { computerLinked },
    )
  }
  if (computerLinked) {
    // Wave B · «PC collegato · Cambia»: l'indirizzo in una riga, «Prova» per vedere se risponde, «Cambia» apre i campi.
    item(key = "computer-linked") {
      FluidListGroup(modifier = Modifier.testTag(SERVICES_COMPUTER_SUMMARY_TAG)) {
        FluidListRow(
          title = stringResource(R.string.services_computer_linked),
          subtitle = computerAddress,
          leading = { RowIcon(FluidIcons.Computer, FluidTone.Success) },
          leadingTile = false,
          badge = { FluidStatusBadge(label = stringResource(R.string.services_computer_change), tone = FluidTone.Primary) },
          onClick = onChangeComputer,
        )
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.settings_test_connection),
          subtitle = "",
          onClick = if (services.endpointCheck !is CheckState.Running) onTestEndpoint else null,
        )
      }
    }
  } else {
  // Prima dei campi: chi non ha ancora il companion non ha niente da scriverci.
  item {
    FluidListGroup {
      FluidListRow(
        title = stringResource(R.string.install_title),
        subtitle = stringResource(R.string.install_row_detail),
        leading = { RowIcon(FluidIcons.SystemUpdateAlt, FluidTone.Primary) },
        leadingTile = false,
        onClick = onInstall,
      )
    }
  }

  item {
    FluidTextField(
      value = endpointUrl,
      onValueChange = onEndpointUrlChange,
      label = stringResource(R.string.settings_endpoint_url),
      placeholder = "192.168.1.10:8765",
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
      modifier = Modifier.fillMaxWidth(),
    )
  }
  item {
    FluidTextField(
      value = endpointRemoteUrl,
      onValueChange = onEndpointRemoteUrlChange,
      label = stringResource(R.string.settings_endpoint_remote_url),
      placeholder = "100.x.y.z:8765",
      supportingText = stringResource(R.string.settings_endpoint_remote_hint),
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
      modifier = Modifier.fillMaxWidth(),
    )
  }
  item {
    FluidTextField(
      value = endpointToken,
      onValueChange = onEndpointTokenChange,
      label = stringResource(R.string.settings_endpoint_token),
      placeholder = stringResource(R.string.settings_endpoint_token_hint),
      secret = true,
      modifier = Modifier.fillMaxWidth(),
    )
  }
  item {
    FluidButton(
      text = stringResource(R.string.settings_test_connection),
      onClick = onTestEndpoint,
      enabled = (endpointUrl.isNotBlank() || endpointRemoteUrl.isNotBlank()) && services.endpointCheck !is CheckState.Running,
      loading = services.endpointCheck is CheckState.Running,
      style = FluidButtonStyle.Tinted,
      fillWidth = true,
      modifier = Modifier.fillMaxWidth(),
    )
  }
  }
  (services.endpointCheck as? CheckState.Ok)?.let { ok ->
    item {
      FluidInlineMessage(
        message = stringResource(if (ok.detail == SettingsViewModel.ENDPOINT_VIA_REMOTE) R.string.settings_endpoint_ok_remote else R.string.settings_endpoint_ok_lan, ok.latencyMs) + " · " +
          pluralStringResource(R.plurals.settings_endpoint_models, ok.modelCount, ok.modelCount),
        title = stringResource(R.string.settings_endpoint),
        tone = FluidTone.Success,
      )
    }
  }
  (services.endpointCheck as? CheckState.Failed)?.let { failed ->
    item {
      FluidInlineMessage(
        message = jobErrorText(failed.reason, null, TranscriptionProviderId.CUSTOM.id),
        title = stringResource(R.string.settings_endpoint),
        tone = FluidTone.Danger,
      )
    }
  }
}

// -------------------------------------------------------------------------------------------------
// Trascrizione
// -------------------------------------------------------------------------------------------------

/**
 * La pagina Trascrizione, in cinque gruppi e nell'ordine in cui ci si pensa: chi trascrive, cosa
 * deve sentire, se deve dire chi parla, e solo dopo le regolazioni fini — quelle del computer di casa
 * chiuse dietro una riga, quelle di Groq solo se Groq si puo' usare.
 *
 * Era una fila unica di undici voci, con i pezzi di Groq prima della lingua e la memoria video in
 * mezzo a «Chi parla»: chi entrava per cambiare la lingua passava davanti a due slider e una scheda
 * video. Il comportamento e' lo stesso; cambia solo dove sta ogni cosa.
 */
/**
 * La scelta «pulito/fedele» ha effetto solo con Cohere sul computer di casa: con il computer come
 * servizio, e con un computer che Cohere ce l'ha. Finche' lo stato del computer non si sa la riga
 * resta, per non farla comparire e sparire.
 */
internal fun offersTranscriptMode(settings: PampaSettings, companion: CompanionUiState): Boolean =
  settings.transcriptionProvider == TranscriptionProviderId.CUSTOM && settings.hasEndpoint &&
    ((companion.status as? CompanionStatus.Ready)?.offersCohere ?: true)

private fun LazyListScope.transcriptionSection(
  settings: PampaSettings,
  companion: CompanionUiState,
  services: ServicesUiState,
  advancedOpen: Boolean,
  onToggleAdvanced: () -> Unit,
  onOpenServices: () -> Unit,
  viewModel: SettingsViewModel,
) {
  item { dev.pampa.pampanotes.ui.cloudcost.CloudCostsEntry() }
  // --- 0. Registrazione vocale in-app (`engine-audio`, D-06) -----------------------------------
  item { FluidSectionHeader(title = stringResource(R.string.settings_recording_header)) }
  item {
    val selectedQuality = FluidRecordingQuality.byId(settings.recordingQualityId) ?: FluidRecordingQuality.Standard
    FluidListGroup {
      FluidRecordingQualityRow(
        selected = selectedQuality,
        onSelected = viewModel::setRecordingQuality,
      )
      FluidListDivider()
      FluidToggleRow(
        title = stringResource(R.string.settings_recording_trim_silence),
        subtitle = stringResource(R.string.settings_recording_trim_silence_detail),
        checked = settings.recordingTrimSilence,
        onCheckedChange = viewModel::setRecordingTrimSilence,
      )
    }
  }
  // --- 1. Chi trascrive ------------------------------------------------------------------------
  item { FluidSectionHeader(title = stringResource(R.string.settings_provider_header)) }
  item {
    FluidListGroup {
      // Con «solo il computer di casa» la scelta non esiste piu': la riga sparisce invece di
      // restare li' a proporre Groq come se contasse.
      if (!settings.customOnly) {
        FluidPickerRow(
          title = stringResource(R.string.settings_provider_row),
          selectedKey = settings.preferredProvider,
          options = listOf(
            FluidPickerOption(TranscriptionProviderId.GROQ, stringResource(R.string.provider_groq)),
            FluidPickerOption(TranscriptionProviderId.OPENROUTER, stringResource(R.string.provider_openrouter)),
            FluidPickerOption(TranscriptionProviderId.MISTRAL, stringResource(R.string.provider_mistral)),
            FluidPickerOption(TranscriptionProviderId.CUSTOM, stringResource(R.string.provider_custom)),
          ),
          onSelected = viewModel::setPreferredProvider,
        )
        FluidListDivider()
      }
      FluidToggleRow(
        title = stringResource(R.string.settings_custom_only),
        subtitle = stringResource(if (settings.hasEndpoint || settings.customOnly) R.string.settings_custom_only_detail else R.string.storage_archive_no_endpoint),
        checked = settings.customOnly,
        onCheckedChange = viewModel::setCustomOnly,
        enabled = settings.hasEndpoint || settings.customOnly,
      )
      FluidListDivider()
      FluidToggleRow(
        title = stringResource(R.string.settings_auto_transcribe),
        subtitle = stringResource(R.string.settings_auto_transcribe_detail),
        checked = settings.autoTranscribeOnImport,
        onCheckedChange = viewModel::setAutoTranscribe,
      )
    }
  }

  if (settings.transcriptionProvider == TranscriptionProviderId.MISTRAL) {
    item { FluidListGroup {
      FluidListRow(title = stringResource(R.string.provider_mistral),
        subtitle = stringResource(if (services.mistralKeyPresent) R.string.mistral_key_saved else R.string.mistral_key_hint), onClick = onOpenServices)
    } }
    item { FluidSectionHeader(title = stringResource(R.string.mistral_model)) }
    item { FluidListGroup {
      dev.pampa.pampanotes.core.transcription.MistralTranscriptionProvider.MODELS.forEachIndexed { index, model ->
        if (index > 0) FluidListDivider()
        FluidChoiceRow(title = model, selected = model == settings.mistralTranscriptionModel, onSelect = { viewModel.setMistralModel(model) })
      }
    } }
  }
  if (settings.transcriptionProvider == TranscriptionProviderId.OPENROUTER) {
    item {
      FluidListGroup {
        FluidListRow(title = stringResource(R.string.provider_openrouter),
          subtitle = stringResource(if (services.openRouterKeyPresent) R.string.openrouter_key_saved else R.string.openrouter_key_hint),
          onClick = onOpenServices)
      }
    }
    if (services.openRouterCheck is CheckState.Running) {
      item { FluidSectionFootnote(text = stringResource(R.string.openrouter_loading)) }
    }
    (services.openRouterCheck as? CheckState.Failed)?.let { failed ->
      item { FluidInlineMessage(message = jobErrorText(failed.reason, null), tone = FluidTone.Danger) }
    }
    if (services.openRouterModels.isNotEmpty()) {
      item {
        FluidListGroup {
          services.openRouterModels.forEachIndexed { index, model ->
            if (index > 0) FluidListDivider()
            FluidChoiceRow(title = model, selected = model == settings.openRouterTranscriptionModel,
              onSelect = { viewModel.setOpenRouterModel(model) })
          }
        }
      }
    }
  } else if (settings.transcriptionProvider != TranscriptionProviderId.MISTRAL) {
    item {
      val onComputer = settings.transcriptionProvider == TranscriptionProviderId.CUSTOM
      FluidListGroup {
        FluidListRow(
          title = stringResource(if (onComputer) R.string.provider_custom else R.string.provider_groq),
          subtitle = stringResource(when {
            onComputer && !settings.hasEndpoint -> R.string.services_computer_missing
            onComputer -> R.string.services_computer_setup
            !services.groqKeyPresent -> R.string.settings_groq_missing
            services.groqVerified -> R.string.settings_groq_verified
            else -> R.string.settings_groq_unverified
          }),
          onClick = onOpenServices,
        )
      }
    }
  }

  // --- 2. Cosa si sente ------------------------------------------------------------------------
  if (settings.transcriptionProvider == TranscriptionProviderId.GROQ) {
    item { FluidSectionHeader(title = stringResource(R.string.cloud_job_model)) }
    item { FluidListGroup {
      listOf("whisper-large-v3-turbo", "whisper-large-v3").forEachIndexed { index, model ->
        if (index > 0) FluidListDivider()
        FluidChoiceRow(title = model, selected = model == settings.groqTranscriptionModel, onSelect = { viewModel.setGroqModel(model) })
      }
    } }
  }
  item { FluidSectionHeader(title = stringResource(R.string.settings_hearing_header)) }
  // La lingua e' una riga che si apre nelle sue alternative (`FluidPickerRow`): prima era un selettore
  // staccato sotto una riga che non si toccava.
  item {
    val autoLabel = stringResource(R.string.language_auto)
    FluidListGroup {
      FluidPickerRow(
        title = stringResource(R.string.settings_language_header),
        selectedKey = settings.language,
        options = listOf("auto", "it", "en", "fr", "de", "es", "la").map { code ->
          FluidPickerOption(key = code, label = if (code == "auto") autoLabel else code.uppercase())
        },
        onSelected = viewModel::setLanguage,
      )
      // «Testo» pulito o fedele: lo decide Cohere Transcribe 2 sul computer di casa, quindi la riga
      // c'e' solo quando trascrive il computer e il computer ha Cohere (o non lo si sa ancora). Per
      // dispositivo, e parte con ogni richiesta al computer che lo sa.
      if (offersTranscriptMode(settings, companion)) {
        FluidListDivider()
        FluidPickerRow(
          title = stringResource(R.string.settings_transcript_mode),
          selectedKey = settings.transcriptMode,
          options = listOf(
            FluidPickerOption(TranscriptMode.CLEAN, stringResource(R.string.settings_transcript_mode_clean), stringResource(R.string.settings_transcript_mode_clean_detail)),
            FluidPickerOption(TranscriptMode.VERBATIM, stringResource(R.string.settings_transcript_mode_verbatim), stringResource(R.string.settings_transcript_mode_verbatim_detail)),
          ),
          onSelected = viewModel::setTranscriptMode,
        )
      }
    }
  }
  if (offersTranscriptMode(settings, companion)) {
    item { FluidSectionFootnote(text = stringResource(R.string.settings_transcript_mode_note)) }
  }
  item {
    var vocabulary by rememberDraft(settings.vocabulary, viewModel::setVocabulary)
    FluidTextField(
      value = vocabulary,
      onValueChange = { vocabulary = it },
      enabled = settings.transcriptionProvider != TranscriptionProviderId.OPENROUTER,
      label = stringResource(R.string.settings_vocabulary),
      placeholder = stringResource(R.string.settings_vocabulary_hint),
      // La spiegazione sta sotto il campo, non in una nota a parte.
      supportingText = stringResource(
        if (settings.transcriptionProvider == TranscriptionProviderId.OPENROUTER) R.string.openrouter_vocabulary_ignored else R.string.settings_vocabulary_detail,
      ),
      singleLine = false,
      minLines = 3,
      showClearButton = false,
      modifier = Modifier.fillMaxWidth(),
    )
  }
  // Cohere Transcribe 2 non ha un prompt: con lui il vocabolario arriva solo a Whisper, quando fa da ripiego.
  if (settings.transcriptionProvider == TranscriptionProviderId.CUSTOM && (companion.status as? CompanionStatus.Ready)?.usesCohere == true) {
    item { FluidSectionFootnote(text = stringResource(R.string.settings_vocabulary_cohere)) }
  }

  // --- 3. Chi parla ----------------------------------------------------------------------------
  speakersSection(settings = settings, companion = companion, onOpenServices = onOpenServices, viewModel = viewModel)

  // --- 4. Computer di casa, avanzate -----------------------------------------------------------
  // Pezzi, memoria video e modello interessano a chi ha un computer, e a lui non tutti i giorni: una
  // riga che si apre, invece di tre schermate di regolazioni fra la lingua e la fine della pagina.
  if (settings.hasEndpoint) {
    item {
      // La sezione richiudibile dell'engine (`FluidDisclosureGroup`): il vetro del contenuto nasce dalla riga.
      val disclosure = rememberFluidDisclosureState(initiallyExpanded = advancedOpen)
      FluidDisclosureGroup(
        title = stringResource(R.string.settings_custom_advanced),
        state = disclosure,
        summary = stringResource(R.string.settings_custom_advanced_detail),
        onExpandedChange = { open -> if (open != advancedOpen) onToggleAdvanced() },
      ) {
        CustomChunkPicker(settings = settings, viewModel = viewModel)
        FluidListDivider()
        VramSection(companion, viewModel)
      }
    }
  }

  // --- 5. Groq, avanzate -----------------------------------------------------------------------
  // Solo se Groq si puo' usare: con «solo il computer di casa», o senza una chiave, i pezzi di Groq
  // non contano, e restare li' li farebbe sembrare importanti.
  if (!settings.customOnly && settings.transcriptionProvider != TranscriptionProviderId.MISTRAL && (services.groqKeyPresent || settings.transcriptionProvider == TranscriptionProviderId.OPENROUTER)) {
    item { FluidSectionHeader(title = stringResource(if (settings.transcriptionProvider == TranscriptionProviderId.OPENROUTER) R.string.openrouter_chunks else R.string.settings_groq_advanced)) }
    // Ogni scelta subito sotto la sua riga: prima le due righe stavano insieme e i due selettori
    // sotto, e «25 · 100» sembrava la risposta a «Durata di un pezzo».
    item {
      FluidListGroup {
        FluidListRow(
          title = stringResource(R.string.settings_chunk_minutes),
          subtitle = stringResource(R.string.settings_chunk_minutes_detail),
          meta = "${settings.chunkMinutes} min",
        )
      }
    }
    item {
      FluidSegmentedControl(
        options = listOf(5, 10, 15),
        selected = settings.chunkMinutes,
        onSelect = viewModel::setChunkMinutes,
        label = { "$it min" },
      )
    }
    if (settings.transcriptionProvider != TranscriptionProviderId.OPENROUTER) {
    item {
      FluidListGroup {
        FluidListRow(
          title = stringResource(R.string.settings_groq_limit),
          subtitle = stringResource(R.string.settings_groq_limit_detail),
          meta = "${settings.groqMaxUploadMb} MB",
        )
      }
    }
    item {
      FluidSegmentedControl(
        options = listOf(25, 100),
        selected = settings.groqMaxUploadMb,
        onSelect = viewModel::setGroqMaxUploadMb,
        label = { "$it MB" },
      )
    }
    }
  }
}

/**
 * «Chi parla»: quando chiedere al computer di separare le voci. Di serie solo le Registrazioni — una
 * lezione ha una voce sola — e sempre e solo col computer di casa: Groq non lo fa.
 *
 * La riga sotto la scelta dice lo stato vero, uno per volta: senza computer la scelta non vale niente
 * e si dice dove collegarlo (e il selettore si spegne); poi «sto chiedendo», «non risponde», «il
 * programma sul computer e' vecchio», «lo decide il proprietario» per chi usa il computer di un
 * altro, e il token che manca. Prima una frase sola copriva tutti i casi e non aiutava in nessuno.
 */
private fun LazyListScope.speakersSection(
  settings: PampaSettings,
  companion: CompanionUiState,
  onOpenServices: () -> Unit,
  viewModel: SettingsViewModel,
) {
  val status = companion.status
  val noComputer = !settings.hasEndpoint || status == CompanionStatus.Unconfigured
  item {
    FluidListGroup {
      FluidPickerRow(
        title = stringResource(R.string.settings_speakers_header),
        subtitle = stringResource(R.string.settings_speakers_detail),
        selectedKey = settings.speakerSeparation,
        options = listOf(
          FluidPickerOption(SpeakerSeparation.PERSONAL, stringResource(R.string.settings_speakers_personal)),
          FluidPickerOption(SpeakerSeparation.ALWAYS, stringResource(R.string.settings_speakers_always)),
          FluidPickerOption(SpeakerSeparation.NEVER, stringResource(R.string.settings_speakers_never)),
        ),
        onSelected = viewModel::setSpeakerSeparation,
        enabled = !noComputer,
      )
    }
  }
  if (noComputer) {
    item {
      FluidListGroup {
        FluidListRow(
          title = stringResource(R.string.settings_speakers_no_computer),
          subtitle = stringResource(R.string.settings_speakers_no_computer_detail),
          onClick = onOpenServices,
        )
      }
    }
    return
  }
  item {
    val ready = status as? CompanionStatus.Ready
    val note = when {
      companion.loading || status == null -> R.string.settings_speakers_loading
      status == CompanionStatus.Unreachable -> R.string.settings_speakers_unreachable
      status == CompanionStatus.Unsupported || ready?.speakersKnown == false -> R.string.settings_speakers_outdated
      ready?.diarize == true -> R.string.settings_speakers_ready
      ready?.canEdit == false -> R.string.settings_speakers_guest
      else -> R.string.settings_speakers_needs_token
    }
    FluidSectionFootnote(text = stringResource(note))
  }
}

/**
 * Quanto lunghi i pezzi del computer di casa: «Automatico», o uno slider da 10 minuti a «intera».
 *
 * Automatico e' la scelta di serie: prima di ogni lezione il computer la decide da quanto va veloce
 * (`max_minutes=auto`). Lo slider allora resta a vista ma fermo, e dice cosa ha scelto l'ultima volta:
 * un numero che cambia da solo e che non si puo' toccare deve almeno spiegare da dove viene. Spento,
 * lo slider e' la scelta: dieci minuti a passi di cinque, e in fondo «intera».
 */
@Composable
private fun CustomChunkPicker(settings: PampaSettings, viewModel: SettingsViewModel) {
  val auto = settings.customChunkAuto
  // L'ultima scelta del computer: 0 o mai = intera, com'e' di serie.
  val shown = if (auto) settings.customLastMaxMinutes?.takeIf { it > 0 } else settings.customMaxMinutes
  var index by remember(shown, auto) { mutableFloatStateOf(chunkIndexOf(shown).toFloat()) }
  val minutes = chunkMinutesAt(index.roundToInt())
  // Il valore e' anche quello che TalkBack legge come stato dello slider: «30 minuti», non «48%».
  val value = when {
    auto && settings.customLastMaxMinutes == null -> stringResource(R.string.settings_custom_chunk_auto_never)
    auto -> minutes?.let { stringResource(R.string.settings_custom_chunk_auto_last, it) } ?: stringResource(R.string.settings_custom_chunk_auto_last_whole)
    else -> minutes?.let { stringResource(R.string.settings_custom_chunk_title, it) } ?: stringResource(R.string.settings_custom_chunk_whole)
  }
  FluidToggleRow(
    title = stringResource(R.string.settings_custom_chunk_auto),
    subtitle = stringResource(R.string.settings_custom_chunk_auto_detail),
    checked = auto,
    onCheckedChange = viewModel::setCustomChunkAuto,
  )
  FluidListDivider()
  // La riga con lo slider dell'engine (`FluidSliderRow`), a gradini: maniglia che si fa lente sotto il dito,
  // e un colpo solo quando si posa su una fermata.
  FluidSliderRow(
    title = stringResource(R.string.settings_custom_chunk_slider),
    value = index,
    onValueChange = { index = it },
    // A destra il valore corto («30 min», «Intero»); sotto, in automatico, cosa ha scelto il computer l'ultima
    // volta, altrimenti cosa vuol dire il tetto.
    valueLabel = minutes?.let { "$it min" } ?: stringResource(R.string.settings_custom_chunk_whole),
    subtitle = if (auto) {
      value
    } else {
      minutes?.let {
        stringResource(R.string.settings_custom_chunk_capped, it + (ChunkPolicy.COMPUTER_TOLERANCE_MS / 60_000L).toInt(), it)
      } ?: stringResource(R.string.settings_custom_chunk_whole_detail)
    },
    valueRange = 0f..CHUNK_STOPS.lastIndex.toFloat(),
    snapValues = CHUNK_STOP_POSITIONS,
    enabled = !auto,
    onValueChangeFinished = { viewModel.setCustomMaxMinutes(chunkMinutesAt(index.roundToInt())) },
  )
}

/** Le fermate dello slider: 10–120 minuti a passi di cinque, e in fondo null = intera. */
private val CHUNK_STOPS: List<Int?> = (10..120 step 5).toList() + listOf(null)

/** Le posizioni delle fermate sullo slider: una per fermata, e la maniglia si posa sempre su una. */
private val CHUNK_STOP_POSITIONS: List<Float> = CHUNK_STOPS.indices.map { it.toFloat() }

private fun chunkMinutesAt(index: Int): Int? = CHUNK_STOPS[index.coerceIn(0, CHUNK_STOPS.lastIndex)]

/** La fermata piu' vicina a [minutes]: un valore di prima (30, 60, 120) cade esatto, gli altri accanto. */
private fun chunkIndexOf(minutes: Int?): Int {
  if (minutes == null) return CHUNK_STOPS.lastIndex
  return CHUNK_STOPS.withIndex().filter { it.value != null }.minBy { kotlin.math.abs(it.value!! - minutes) }.index
}

/** I modelli che la pagina propone, dal piu' preciso al piu' leggero, con la riga che li distingue. */
private val vramModels = listOf(
  "large-v3" to R.string.settings_vram_model_large,
  "medium" to R.string.settings_vram_model_medium,
  "small" to R.string.settings_vram_model_small,
)

/** I tetti che si possono indicare a mano, fino alla scheda che c'e'. */
private val vramChoicesGb = listOf(2.0, 3.0, 4.0, 6.0, 8.0, 10.0, 12.0, 16.0, 20.0, 24.0, 32.0, 48.0)

/**
 * La memoria video del computer di casa: che scheda c'e', quanto si pensa di usare, e le due scelte
 * che la cambiano — il tetto e il modello.
 *
 * Tutto quello che arriva dal companion e' facoltativo: se non risponde, o e' di prima, una riga lo
 * dice e la sezione finisce li'. Le scelte si provano con la stima del companion prima di salvarle,
 * perche' «large-v3 non ci sta» e' una cosa da sapere prima, non alla prossima lezione.
 */
@Composable
private fun VramSection(companion: CompanionUiState, viewModel: SettingsViewModel) {
  Column(
    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    VramSectionContent(companion, viewModel)
  }
}

/** Il contenuto di [VramSection], nella colonna della sezione richiudibile: niente vetri dentro il vetro. */
@Composable
private fun VramSectionContent(companion: CompanionUiState, viewModel: SettingsViewModel) {
  FluidSectionHeader(title = stringResource(R.string.settings_vram_header), detail = stringResource(R.string.settings_vram_length))

  val status = companion.status
  if (companion.loading || status == null) {
    FluidSectionFootnote(text = stringResource(R.string.settings_vram_loading))
    return
  }
  when (status) {
    CompanionStatus.Unconfigured -> return
    CompanionStatus.Unreachable -> {
      FluidSectionFootnote(text = stringResource(R.string.settings_vram_unreachable))
      return
    }
    CompanionStatus.Unsupported -> {
      FluidSectionFootnote(text = stringResource(R.string.settings_vram_unsupported))
      return
    }
    is CompanionStatus.Ready -> Unit
  }
  val ready = status as CompanionStatus.Ready
  val estimate = companion.shownEstimate
  val draft = companion.draft

  // Dentro il vetro della sezione richiudibile: righe e divisori in una colonna, niente pannello nel pannello.
  Column {
    val gpu = ready.gpu
    FluidListRow(
      title = if (gpu != null) {
        stringResource(R.string.settings_vram_card, listOfNotNull(gpuShortName(gpu.name), gpu.totalGb?.let { gigabytes(it) }).joinToString(" · "))
      } else {
        stringResource(R.string.settings_vram_no_gpu)
      },
      subtitle = when {
        gpu == null -> stringResource(R.string.settings_vram_cpu)
        gpu.freeGb != null -> stringResource(R.string.settings_vram_free, gigabytes(gpu.freeGb!!))
        else -> gpu.name
      },
    )
    if (estimate != null) {
      FluidListDivider()
      val model = (draft?.model ?: estimate.model)?.let { modelLabel(it) }
      val detail = buildList {
        if (model != null && estimate.batchSize != null) add(stringResource(R.string.settings_vram_estimate_detail, model, estimate.batchSize!!))
        else if (model != null) add(model)
        estimate.budgetGb?.let { add(stringResource(R.string.settings_vram_estimate_budget, gigabytes(it))) }
      }.joinToString(" · ")
      FluidListRow(
        title = stringResource(R.string.settings_vram_estimate, gigabytes(estimate.estimateGb)),
        subtitle = detail.ifBlank { stringResource(R.string.settings_vram_header) },
        tone = if (estimate.exceedsBudget) FluidTone.Warning else FluidTone.Neutral,
      )
    }
  }

  if (estimate?.exceedsBudget == true) {
    FluidInlineMessage(
      message = stringResource(R.string.settings_vram_over),
      title = stringResource(R.string.settings_vram_header),
      tone = FluidTone.Warning,
    )
  }

  if (!ready.canEdit || draft == null) {
    FluidSectionFootnote(text = stringResource(R.string.settings_vram_read_only))
    return
  }

  val labels = mapOf(
    VramMode.AUTO to stringResource(R.string.settings_vram_mode_auto),
    VramMode.MANUAL to stringResource(R.string.settings_vram_mode_manual),
  )
  FluidSegmentedControl(
    options = VramMode.entries.toList(),
    selected = draft.vramMode,
    onSelect = { mode ->
      viewModel.updateCompanionDraft { current ->
        // Passando a mano si parte da un numero sensato: quello di prima, o quanto la scheda ha.
        val gb = current.vramGb ?: ready.vram?.budgetGb?.let { kotlin.math.floor(it) } ?: ready.gpu?.totalGb?.let { kotlin.math.floor(it) }
        current.copy(vramMode = mode, vramGb = if (mode == VramMode.MANUAL) gb else current.vramGb)
      }
    },
    label = { labels.getValue(it) },
  )
  if (draft.vramMode == VramMode.AUTO) {
    FluidSectionFootnote(text = stringResource(R.string.settings_vram_mode_auto_detail))
  } else {
    FluidSectionFootnote(text = stringResource(R.string.settings_vram_mode_manual_detail))
    val total = ready.gpu?.totalGb
    val choices = (vramChoicesGb.filter { total == null || it <= total + 0.5 } + listOfNotNull(draft.vramGb)).distinct().sorted()
    Row(
      modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      choices.forEach { gb ->
        FluidChip(
          label = gigabytes(gb),
          selected = draft.vramGb == gb,
          onClick = { viewModel.updateCompanionDraft { it.copy(vramGb = gb) } },
        )
      }
    }
  }

  FluidSectionHeader(title = stringResource(R.string.settings_vram_model))
  // Un modello scelto sul computer che non e' fra i tre (un «large-v3-turbo») resta visibile:
  // sparire vorrebbe dire far credere che sia stato cambiato. Cohere Transcribe 2 va per primo, ma
  // solo se il computer lo ha (companion 1.2.0): sceglierlo senza vorrebbe dire trascrivere con Whisper.
  val offered = (if (ready.offersCohere) listOf(CompanionModels.COHERE to R.string.settings_vram_model_cohere) else emptyList()) + vramModels
  val known = offered.map { it.first }
  val models = offered + listOfNotNull(companion.saved?.model?.takeIf { it !in known }?.let { it to R.string.settings_vram_model_other })
  Column {
    models.forEachIndexed { index, (model, detail) ->
      if (index > 0) FluidListDivider()
      FluidChoiceRow(
        title = modelLabel(model),
        subtitle = stringResource(detail),
        selected = draft.model == model,
        onSelect = { viewModel.updateCompanionDraft { it.copy(model = model) } },
      )
    }
  }

  FluidButton(
    text = stringResource(R.string.settings_vram_save),
    onClick = viewModel::saveCompanion,
    enabled = companion.dirty && !companion.saving,
    loading = companion.saving,
    style = FluidButtonStyle.Tinted,
    fillWidth = true,
    modifier = Modifier.fillMaxWidth(),
  )
  when (val result = companion.saveResult) {
    is CompanionSaveResult.Saved -> {
      FluidInlineMessage(message = stringResource(R.string.settings_vram_saved), title = stringResource(R.string.settings_vram_header), tone = FluidTone.Success)
    }
    CompanionSaveResult.Forbidden -> {
      FluidInlineMessage(message = stringResource(R.string.settings_vram_forbidden), title = stringResource(R.string.settings_vram_header), tone = FluidTone.Danger)
    }
    is CompanionSaveResult.Failed -> {
      FluidInlineMessage(
        message = stringResource(R.string.settings_vram_failed, jobErrorText(result.code, null, TranscriptionProviderId.CUSTOM.id)),
        title = stringResource(R.string.settings_vram_header),
        tone = FluidTone.Danger,
      )
    }
    null -> Unit
  }
}

/** Il nome di un modello del computer come si legge: «Cohere Transcribe 2», gli altri come sono. */
@Composable
private fun modelLabel(model: String): String =
  if (CompanionModels.isCohere(model)) stringResource(R.string.settings_vram_model_cohere_title) else model

/** «NVIDIA GeForce RTX 4070 Ti» → «RTX 4070 Ti»: la marca non aiuta a riconoscere la scheda. */
private fun gpuShortName(name: String): String =
  name.replace(Regex("^(NVIDIA\\s+)?(GeForce\\s+)?|^AMD\\s+(Radeon\\s+)?", RegexOption.IGNORE_CASE), "").trim().ifEmpty { name }

/** «12 GB», «5,9 GB»: un decimale solo quando dice qualcosa, nella lingua del telefono. */
@Composable
private fun gigabytes(value: Double): String {
  val rounded = kotlin.math.round(value)
  val number = if (kotlin.math.abs(value - rounded) < 0.05) {
    rounded.toLong().toString()
  } else {
    String.format(LocalConfiguration.current.locales[0], "%.1f", value)
  }
  return stringResource(R.string.settings_gb, number)
}

// -------------------------------------------------------------------------------------------------
// Raffinamento
// -------------------------------------------------------------------------------------------------

private fun LazyListScope.refinementSection(
  settings: PampaSettings,
  services: ServicesUiState,
  available: Boolean,
  viewModel: SettingsViewModel,
) {
  // B5 · Spento da remoto (`Flags.Refinement`): la pagina lo dice e basta, niente scelte che non valgono.
  if (!available) {
    item {
      FluidInlineMessage(
        title = stringResource(R.string.settings_section_refinement),
        message = stringResource(R.string.refine_unavailable),
        tone = FluidTone.Neutral,
      )
    }
    return
  }
  item { FluidSectionFootnote(text = stringResource(R.string.refine_explain)) }
  item {
    FluidListGroup {
      FluidPickerRow(
        title = stringResource(R.string.refine_preset_row),
        selectedKey = settings.refinementPreset,
        options = listOf(
          FluidPickerOption(RefinementPreset.CLEAN, stringResource(R.string.refine_preset_clean)),
          FluidPickerOption(RefinementPreset.STRUCTURED, stringResource(R.string.refine_preset_structured)),
          FluidPickerOption(RefinementPreset.CUSTOM, stringResource(R.string.refine_preset_custom)),
        ),
        onSelected = viewModel::setRefinementPreset,
      )
    }
  }

  item { FluidSectionHeader(title = stringResource(R.string.settings_refinement_model)) }

  if (services.refinementModels.isEmpty()) {
    // Senza catalogo resta il campo libero: e' meglio di niente, e la riga sotto dice come avere l'elenco.
    item {
      var model by rememberDraft(settings.refinementModel, viewModel::setRefinementModel)
      FluidTextField(
        value = model,
        onValueChange = { model = it },
        label = stringResource(R.string.settings_refinement_model),
        placeholder = "openai/gpt-oss-120b",
        supportingText = stringResource(R.string.settings_models_missing),
        modifier = Modifier.fillMaxWidth(),
      )
    }
    return
  }

  item {
    FluidListGroup {
      FluidChoiceRow(
        title = stringResource(R.string.settings_model_auto),
        subtitle = services.refinementAuto?.let { stringResource(R.string.settings_model_auto_detail, it) }
          ?: stringResource(R.string.settings_refinement_model_detail),
        selected = settings.refinementModel.isBlank(),
        onSelect = { viewModel.setRefinementModel("") },
      )
      services.refinementModels.forEach { model ->
        FluidListDivider()
        FluidChoiceRow(
          // Il nome del modello e' gia' tutto quello che c'e' da dire: «openai/gpt-oss-120b» non
          // ha un sottotitolo che non sia una ripetizione.
          title = model.substringAfterLast('/'),
          subtitle = model,
          selected = settings.refinementModel == model,
          onSelect = { viewModel.setRefinementModel(model) },
        )
      }
    }
  }
}

// -------------------------------------------------------------------------------------------------
// Esportazione
// -------------------------------------------------------------------------------------------------

/**
 * Da dove parte il pannello di export.
 *
 * Le stesse scelte del pannello, con le stesse parole: «Dove lo usi?» e «Personalizza». Erano
 * quattro interruttori e un formato senza spiegazione, e chi apriva la pagina non sapeva quale
 * combinazione serviva a cosa. Si riscrivono da sole dopo ogni export riuscito: questa pagina serve
 * a cambiarle senza dover esportare qualcosa per farlo.
 */
private fun LazyListScope.exportSection(defaults: ExportOptions, viewModel: SettingsViewModel) {
  item { FluidSectionFootnote(text = stringResource(R.string.settings_export_explain)) }
  item { ExportChoices(options = defaults, onOptions = viewModel::setExportDefaults) }
}

// -------------------------------------------------------------------------------------------------
// Aspetto
// -------------------------------------------------------------------------------------------------

private fun LazyListScope.appearanceSection(
  engine: EngineSettings,
  settings: PampaSettings,
  appearanceOrigin: dev.antigravity.fluidengine.foundation.EngineAppearanceOrigin?,
  strings: FluidAppearanceStrings,
  subjectNote: String,
  viewModel: SettingsViewModel,
) {
  // La sezione e' dell'engine: tema (con «nero pieno» come interruttore, che prima era anche una quarta
  // voce del selettore), accento e vibrazione, gia' mappati su `EngineSettings`. L'accento offre il marchio e
  // i colori di sistema, cioe' quello che faceva l'interruttore «Colori dallo sfondo»: i sei colori di
  // `pampaAccentPresets` non sono nel selettore (`presets = emptyList()`), e la materia vince solo con il marchio.
  fluidAppearanceSection(
    settings = engine,
    onSettingsChange = { next -> viewModel.setEngineSettings(shown = engine, next = next) },
    brand = PampaNotesBrand,
    presets = emptyList(),
    strings = strings,
    footnote = subjectNote,
    shared = appearanceOrigin,
    onFollowShared = viewModel::followSharedAppearance,
  )
  // B5 · Con il tema condiviso di Pampa Store la materia colora l'app lo stesso, finche' questo e' acceso.
  item(key = "subject-accent-override") {
    FluidListGroup {
      FluidToggleRow(
        title = stringResource(R.string.settings_subject_accent_shared),
        subtitle = stringResource(R.string.settings_subject_accent_shared_detail),
        checked = settings.subjectAccentOverride,
        onCheckedChange = viewModel::setSubjectAccentOverride,
      )
    }
  }
}

// -------------------------------------------------------------------------------------------------
// Informazioni e diagnostica
// -------------------------------------------------------------------------------------------------

/** Tutte le licenze di terze parti dei moduli Fluid Engine inclusi in Pampa Notes. */
internal val PampaLicenses: List<FluidLicense>
  get() {
    val english = dev.antigravity.fluidengine.foundation.FluidLanguage.current ==
      dev.antigravity.fluidengine.foundation.FluidLanguage.English
    val inkLicenses = if (!english) {
      FluidInkLicenses
    } else {
      FluidInkLicenses.map { item ->
        when {
          item.name.contains("Jetpack Ink", ignoreCase = true) ->
            item.copy(role = "Low-latency ink strokes, brushes, and drawing/annotation rendering.")
          item.name.contains("Motion Prediction", ignoreCase = true) ->
            item.copy(role = "One-frame stroke prediction for lower stylus and touch latency.")
          else -> item
        }
      }
    }
    val scanLicenses = if (!english) {
      FluidScanLicenses
    } else {
      FluidScanLicenses.map { item ->
        if (item.name.contains("CameraX", ignoreCase = true)) {
          item.copy(role = "Camera backend for the in-app document scanner.")
        } else {
          item
        }
      }
    }
    val qrLicenses = if (!english) {
      FluidQrLicenses
    } else {
      FluidQrLicenses.map { item ->
        if (item.name.contains("ZXing", ignoreCase = true)) {
          item.copy(role = "QR code generation for shared links and text in the share sheet.")
        } else {
          item
        }
      }
    }
    return FluidEngineLicenses +
      FluidPlaybackLicenses +
      FluidDiagnosticsLicenses +
      FluidPdfLicenses +
      FluidOfficeLicenses +
      inkLicenses +
      scanLicenses +
      qrLicenses
  }

/**
 * Sezione Impostazioni → Sicurezza (`engine-security`, D-05):
 * - blocco completo dell'app con impronta, volto, codice del telefono o PIN dell'app (`FluidAppLockSettingsGroup`);
 * - protezione opzionale dedicata alla sola sezione «Registrazioni» (con verifica biometrica prima di spegnerla).
 */
@Composable
internal fun SecuritySectionRoute(
  onBack: () -> Unit,
  viewModel: SettingsViewModel = hiltViewModel(),
) {
  val settings by viewModel.settings.collectAsStateWithLifecycle()
  val appLockSettings by viewModel.appLock.settings.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val authenticator = rememberFluidSystemAuthenticator()
  var capability by remember { mutableStateOf(FluidBiometrics.capability(context)) }
  var authError by remember { mutableStateOf(false) }

  LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
    capability = FluidBiometrics.capability(context)
  }

  val confirmDisableTitle = stringResource(R.string.security_recordings_confirm_disable_title)
  val confirmDisableSubtitle = stringResource(R.string.security_recordings_confirm_disable_subtitle)

  FluidScreen(
    title = SettingsSection.SECURITY.label(),
    onBack = onBack,
    ambient = FluidAmbient(tone = FluidHeroTone.PrimaryToSecondary),
  ) {
    item(key = "app_lock_header") {
      FluidSectionHeader(title = stringResource(R.string.security_app_lock_header))
    }
    item(key = "app_lock_group") {
      FluidAppLockSettingsGroup(
        lock = viewModel.appLock,
        appName = stringResource(R.string.app_name),
      )
    }
    if (appLockSettings.enabled && !appLockSettings.hasPin) {
      item(key = "app_lock_pin_recommendation") {
        FluidInlineMessage(
          message = stringResource(R.string.security_app_lock_pin_tip),
          tone = FluidTone.Warning,
        )
      }
    }
    item(key = "app_lock_footnote") {
      FluidSectionFootnote(text = stringResource(R.string.security_app_lock_footnote))
    }
    item(key = "recordings_lock_header") {
      FluidSectionHeader(title = stringResource(R.string.security_recordings_header))
    }
    item(key = "recordings_lock_group") {
      val hasSystemAuth = capability.anyBiometrics || capability.deviceCredential
      val canProtectRecordings = hasSystemAuth || settings.lockRecordingsSection
      FluidListGroup {
        FluidToggleRow(
          title = stringResource(R.string.security_recordings_toggle),
          subtitle = stringResource(
            if (hasSystemAuth) R.string.security_recordings_toggle_detail
            else R.string.security_recordings_unavailable,
          ),
          checked = settings.lockRecordingsSection,
          enabled = canProtectRecordings,
          onCheckedChange = { wantEnabled ->
            authError = false
            if (wantEnabled) {
              if (hasSystemAuth) {
                dev.pampa.pampanotes.player.PlaybackCoordinator.mirrorLockRecordingsSync(context, true)
                viewModel.setLockRecordingsSection(true)
              }
            } else {
              // Spegnere la protezione di «Registrazioni» chiede prima chi sei, se il telefono ha
              // impronta o codice (come iOS / FluidAppLockSettingsGroup).
              if (!hasSystemAuth || authenticator == null) {
                dev.pampa.pampanotes.player.PlaybackCoordinator.mirrorLockRecordingsSync(context, false)
                viewModel.setLockRecordingsSection(false)
              } else {
                scope.launch {
                  viewModel.recordingsLock.allowLeaving()
                  when (authenticator.authenticateUser(confirmDisableTitle, confirmDisableSubtitle, null)) {
                    VaultAuthResult.Success -> {
                      viewModel.recordingsLock.cancelLeaving()
                      dev.pampa.pampanotes.player.PlaybackCoordinator.mirrorLockRecordingsSync(context, false)
                      viewModel.setLockRecordingsSection(false)
                    }
                    VaultAuthResult.Cancelled, VaultAuthResult.Fallback -> {
                      viewModel.recordingsLock.cancelLeaving()
                    }
                    else -> {
                      viewModel.recordingsLock.cancelLeaving()
                      authError = true
                    }
                  }
                }
              }
            }
          },
        )
      }
    }
    if (authError) {
      item(key = "recordings_lock_auth_error") {
        FluidInlineMessage(
          message = stringResource(R.string.security_auth_failed),
          tone = FluidTone.Danger,
        )
      }
    }
    item(key = "recordings_lock_footnote") {
      FluidSectionFootnote(text = stringResource(R.string.security_recordings_footnote))
    }
  }
}

@Composable
internal fun rememberLocalDiagnosticsLabels(diagnostics: FluidDiagnostics?): FluidDiagnosticsLabels {
  val base = FluidDiagnosticsLabels.of(fluidLanguage())
  if (diagnostics?.config?.endpoint != null) return base
  return base.copy(
    consentSends = stringResource(R.string.settings_diagnostics_local_sends),
    consentNever = stringResource(R.string.settings_diagnostics_local_never),
    settingTitle = stringResource(R.string.settings_diagnostics_local_title),
    settingSubtitle = stringResource(R.string.settings_diagnostics_local_subtitle),
    settingFootnote = stringResource(R.string.settings_diagnostics_local_footnote),
    emptyTitle = stringResource(R.string.settings_diagnostics_local_empty_title),
    emptyDetail = stringResource(R.string.settings_diagnostics_local_empty_detail),
    notSharedFootnote = stringResource(R.string.settings_diagnostics_local_not_collected),
  )
}

@Composable
internal fun DiagnosticsSectionRoute(
  onBack: () -> Unit,
  diagnostics: FluidDiagnostics? = remember { FluidDiagnostics.get() },
) {
  val labels = rememberLocalDiagnosticsLabels(diagnostics)
  when {
    diagnostics == null -> {
      FluidScreen(
        title = labels.dataTitle,
        onBack = onBack,
        ambient = FluidAmbient(tone = FluidHeroTone.PrimaryToSecondary),
      ) {
        item { FluidEmptyState(title = labels.emptyTitle, detail = labels.emptyDetail) }
      }
    }
    diagnostics.config.endpoint != null -> {
      FluidDiagnosticsDataPage(
        diagnostics = diagnostics,
        onBack = onBack,
        labels = labels,
      )
    }
    else -> {
      LocalDiagnosticsDataPage(
        diagnostics = diagnostics,
        onBack = onBack,
        labels = labels,
      )
    }
  }
}

private val LocalDiagnosticsPrettyJson = Json { prettyPrint = true }

/**
 * Pagina «Dati di diagnostica» in modalita' solo locale (`endpoint == null`): mostra una sola
 * intestazione pulita sopra ciascun elenco (senza impilare `whatHeader` + `consentSends`), lo
 * stato vuoto locale, il JSON dei rapporti salvati e la cancellazione con conferma.
 */
@Composable
internal fun LocalDiagnosticsDataPage(
  diagnostics: FluidDiagnostics,
  onBack: () -> Unit,
  labels: FluidDiagnosticsLabels = rememberLocalDiagnosticsLabels(diagnostics),
  modifier: Modifier = Modifier,
) {
  val count by diagnostics.queue.count.collectAsStateWithLifecycle()
  val read by produceState<List<FluidDiagnosticsRecord>?>(initialValue = null, diagnostics, count) {
    value = withContext(Dispatchers.IO) {
      diagnostics.queue.refreshCount()
      diagnostics.queue.records().asReversed().distinctBy { it.id }
    }
  }
  val records = read.orEmpty()
  val locale = fluidFormatLocale()
  var shownId by rememberSaveable { mutableStateOf<String?>(null) }
  val shown = shownId?.let { id -> records.firstOrNull { it.id == id } }
  var confirmClear by rememberSaveable { mutableStateOf(false) }

  FluidScreen(
    title = labels.dataTitle,
    onBack = onBack,
    modifier = modifier.testTag(FluidDiagnosticsTags.DataPage),
  ) {
    item(key = "what") {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FluidSectionHeader(labels.consentSends)
        FluidListGroup {
          FluidListRow(
            title = labels.sendsCrashes, subtitle = "", disclosure = false, tone = FluidTone.Warning,
            leading = { FluidIcon(FluidIcons.Warning, contentDescription = null) },
          )
          FluidListDivider()
          FluidListRow(
            title = labels.sendsFrames, subtitle = "", disclosure = false, tone = FluidTone.Info,
            leading = { FluidIcon(FluidIcons.Speed, contentDescription = null) },
          )
          FluidListDivider()
          FluidListRow(
            title = labels.sendsDevice, subtitle = "", disclosure = false, tone = FluidTone.Neutral,
            leading = { FluidIcon(FluidIcons.PhoneAndroid, contentDescription = null) },
          )
        }
        FluidSectionHeader(labels.consentNever)
        FluidListGroup {
          FluidListRow(
            title = labels.neverDetail, subtitle = "", disclosure = false, tone = FluidTone.Success,
            leading = { FluidIcon(FluidIcons.Shield, contentDescription = null) },
          )
        }
      }
    }
    item(key = "phone") {
      Column {
        FluidSectionHeader(labels.onPhoneHeader)
        if (read?.isEmpty() == true) {
          FluidEmptyState(labels.emptyTitle, labels.emptyDetail, Modifier.testTag(FluidDiagnosticsTags.Empty))
        }
      }
    }
    fluidGroupedItems(count = records.size, key = { i -> "rapporto:${records[i].id}" }, animateItems = false) { i ->
      val record = records[i]
      val title = localDiagnosticsTitle(record, labels)
      val subtitle = localDiagnosticsSubtitle(record, labels, locale)
      FluidListRow(
        title = title,
        subtitle = subtitle,
        modifier = Modifier.testTag(FluidDiagnosticsTags.record(record.id)),
        leading = {
          FluidIcon(
            when (record.kind) {
              FluidDiagnosticsKind.Crash, FluidDiagnosticsKind.Exit -> FluidIcons.Warning
              FluidDiagnosticsKind.Frames -> FluidIcons.Speed
            },
            contentDescription = null,
          )
        },
        tone = when (record.kind) {
          FluidDiagnosticsKind.Crash -> FluidTone.Danger
          FluidDiagnosticsKind.Exit -> FluidTone.Warning
          FluidDiagnosticsKind.Frames -> FluidTone.Info
        },
        onClick = { shownId = record.id },
      )
    }
    item(key = "actions") {
      Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 8.dp)) {
        FluidButton(
          text = labels.clear,
          onClick = { confirmClear = true },
          modifier = Modifier.testTag(FluidDiagnosticsTags.Clear),
          style = FluidButtonStyle.Destructive,
          enabled = records.isNotEmpty(),
          fillWidth = true,
          leading = { FluidIcon(FluidIcons.Delete, contentDescription = null) },
        )
      }
    }
  }
  FluidGlassSheet(
    item = shown,
    onDismissRequest = { shownId = null },
    detents = remember { setOf(FluidSheetDetent.Medium, FluidSheetDetent.Large) },
    paneTitle = labels.dataTitle,
  ) { record ->
    FluidSheetScaffold(
      title = localDiagnosticsTitle(record, labels),
      message = localDiagnosticsSubtitle(record, labels, locale),
      actions = {
        FluidButton(text = labels.close, onClick = { shownId = null }, style = FluidButtonStyle.Tinted, fillWidth = true)
      },
    ) {
      Text(
        text = LocalDiagnosticsPrettyJson.encodeToString(JsonObject.serializer(), record.toJson()),
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag(FluidDiagnosticsTags.Json),
        style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace,
        softWrap = false,
      )
    }
  }
  FluidConfirmationDialog(
    visible = confirmClear,
    onDismissRequest = { confirmClear = false },
    title = labels.clearConfirmTitle,
    actions = listOf(FluidAlertAction(labels.clearConfirm, { diagnostics.clear() }, FluidAlertAction.Emphasis.Destructive)),
    cancelLabel = labels.cancel,
  )
}

private fun localDiagnosticsTitle(record: FluidDiagnosticsRecord, labels: FluidDiagnosticsLabels): String = when (record.kind) {
  FluidDiagnosticsKind.Crash -> labels.kindCrash
  FluidDiagnosticsKind.Exit -> labels.kindExit(record.exit?.reason.orEmpty())
  FluidDiagnosticsKind.Frames -> labels.kindFrames(record.frames?.page.orEmpty())
}

private fun localDiagnosticsSubtitle(
  record: FluidDiagnosticsRecord,
  labels: FluidDiagnosticsLabels,
  locale: java.util.Locale,
): String {
  val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale)
    .format(Date(record.hourMillis))
  val detail = when (record.kind) {
    FluidDiagnosticsKind.Crash -> record.crash?.type
    FluidDiagnosticsKind.Exit -> record.exit?.importance
    FluidDiagnosticsKind.Frames -> record.frames?.let { labels.framesDetail(it.frames, it.slow, it.hangs) }
  }
  return listOfNotNull(detail?.takeIf { it.isNotBlank() }, date).joinToString(" · ")
}

@Composable
internal fun LocalDiagnosticsSettingsGroup(
  diagnostics: FluidDiagnostics,
  onOpenData: () -> Unit,
  labels: FluidDiagnosticsLabels = rememberLocalDiagnosticsLabels(diagnostics),
  modifier: Modifier = Modifier,
) {
  if (diagnostics.config.endpoint != null) {
    FluidDiagnosticsSettingsGroup(
      diagnostics = diagnostics,
      onOpenData = onOpenData,
      modifier = modifier,
      labels = labels,
    )
    return
  }
  // Con endpoint nullo niente parte in automatico: l'interruttore riflette fedelmente `isCollecting`
  // (`consent != Denied`) invece di mostrarsi spento mentre la raccolta locale e' attiva.
  val consent by diagnostics.consent.collectAsStateWithLifecycle()
  val count by diagnostics.queue.count.collectAsStateWithLifecycle()
  val collecting = consent != FluidDiagnosticsConsent.Denied
  Column(modifier) {
    FluidListGroup {
      FluidToggleRow(
        title = labels.settingTitle,
        subtitle = labels.settingSubtitle,
        checked = collecting,
        onCheckedChange = { diagnostics.setConsent(it) },
        modifier = Modifier.testTag(FluidDiagnosticsTags.Toggle),
        leading = { FluidIcon(FluidIcons.Insights, contentDescription = null) },
        tone = FluidTone.Info,
      )
      FluidListDivider()
      FluidListRow(
        title = labels.dataTitle,
        subtitle = if (count == 0) labels.dataNone else labels.dataCount(count),
        modifier = Modifier.testTag(FluidDiagnosticsTags.DataRow),
        onClick = onOpenData,
      )
    }
    FluidSectionFootnote(if (collecting) labels.settingFootnote else labels.notSharedFootnote)
  }
}

private fun LazyListScope.aboutSection(
  update: UpdateUiState,
  updates: UpdateViewModel,
  updateStrings: FluidUpdateStrings,
  diagnostics: FluidDiagnostics?,
  diagnosticsLabels: FluidDiagnosticsLabels,
  hasFeedback: Boolean,
  onOpenDiagnostics: () -> Unit,
  licensesTitle: String,
  licensesNote: String,
) {
  item {
    FluidListGroup {
      FluidListRow(
        title = stringResource(R.string.settings_version),
        subtitle = BuildConfig.VERSION_NAME,
        meta = "Fluid Engine ${EngineBuild.VERSION}",
      )
    }
  }
  updatesSection(update, updates, updateStrings)
  if (hasFeedback) {
    item(key = "feedback") {
      FluidListGroup {
        FluidFeedbackRow()
      }
    }
  }
  if (diagnostics != null) {
    item(key = "diagnostics") {
      LocalDiagnosticsSettingsGroup(
        diagnostics = diagnostics,
        onOpenData = onOpenDiagnostics,
        labels = diagnosticsLabels,
      )
    }
  }
  // Dalla 3.0 l'engine porta codice GPL-3.0 (LibrePods) e l'app si distribuisce con la stessa licenza: la
  // pagina lo dice, con le parole dell'app e con dove stanno i sorgenti.
  fluidLicensesSection(title = licensesTitle, footnote = licensesNote, licences = PampaLicenses)
}
