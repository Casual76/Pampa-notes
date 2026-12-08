package dev.pampa.pampanotes.ui.export

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidChoiceRow
import dev.antigravity.fluidengine.ui.fluid.FluidDisclosureGroup
import dev.antigravity.fluidengine.ui.fluid.rememberFluidDisclosureState
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSelect
import dev.antigravity.fluidengine.ui.fluid.FluidSelectOption
import dev.antigravity.fluidengine.ui.fluid.FluidToggleRow
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.export.ExportFormat
import dev.pampa.pampanotes.core.export.ExportOptions
import dev.pampa.pampanotes.core.export.ExportTarget
import dev.pampa.pampanotes.core.export.TranscriptChoice
import dev.pampa.pampanotes.ui.common.Formats

/**
 * «Dove lo usi?» e «Personalizza»: le scelte di un export, uguali nel pannello e nelle impostazioni.
 *
 * Una domanda sola con una risposta gia' data, e una riga che dice cosa succede. Il resto sta dietro
 * «Personalizza», chiuso: chi non lo apre esporta la cosa giusta per dove sta andando, chi lo apre
 * trova solo gli interruttori che contano per quella destinazione, ognuno con una frase che dice
 * cosa cambia. Nelle impostazioni la stessa cosa sceglie da dove parte il pannello la prossima
 * volta: due posti con due linguaggi diversi per la stessa scelta sarebbero due cose da imparare.
 *
 * @param audioDurationMs quanto audio c'e' nell'ambito, per dire quanto pesano le registrazioni;
 *   `null` dove non c'e' un ambito (le impostazioni).
 */
@Composable
fun ExportChoices(
  options: ExportOptions,
  onOptions: (ExportOptions) -> Unit,
  modifier: Modifier = Modifier,
  audioDurationMs: Long? = null,
  enabled: Boolean = true,
) {
  val customize = rememberFluidDisclosureState()

  Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Text(text = stringResource(R.string.export_where_title), style = MaterialTheme.typography.titleMedium)
    FluidListGroup {
      FluidChoiceRow(
        title = ExportTarget.PAMPA.label(),
        subtitle = ExportTarget.PAMPA.detail(),
        selected = options.isPampa,
        enabled = enabled,
        onSelect = { if (enabled && !options.isPampa) onOptions(options.withTarget(ExportTarget.PAMPA)) },
      )
    }
    if (options.isPampa) {
      FluidSectionFootnote(text = stringResource(R.string.pn_export_contents))
      FluidSectionFootnote(text = stringResource(R.string.pn_export_lossless))
    }
    Text(text = stringResource(R.string.pn_export_ai_title), style = MaterialTheme.typography.titleMedium)
    FluidListGroup {
      ExportTarget.entries.filter { it != ExportTarget.PAMPA }.forEachIndexed { index, target ->
        if (index > 0) FluidListDivider()
        // Una scelta singola con la spunta a destra: niente freccia «›», che promette una pagina dietro,
        // e questa e' una scelta che si fa qui. Scegliere la destinazione gia' scelta non cambia niente.
        FluidChoiceRow(
          title = target.label(),
          subtitle = target.detail(),
          selected = !options.isPampa && options.target == target,
          enabled = enabled,
          onSelect = { if (enabled && (options.isPampa || options.target != target)) onOptions(options.withTarget(target)) },
        )
      }
    }

    if (!options.isPampa) {
      // «Personalizza» e' la sezione richiudibile dell'engine: chiusa dice se le scelte sono state cambiate,
      // aperta mostra gli interruttori che contano per la destinazione scelta (che dicono gia' tutto da se').
      FluidDisclosureGroup(
        title = stringResource(R.string.export_customize),
        state = customize,
        summary = if (options.isCustomized) stringResource(R.string.export_customized) else null,
        enabled = enabled,
      ) {
        Column(
          modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          CustomizeBody(options = options, onOptions = onOptions, audioDurationMs = audioDurationMs, enabled = enabled)
        }
      }
    }
  }
}

@Composable
private fun CustomizeBody(
  options: ExportOptions,
  onOptions: (ExportOptions) -> Unit,
  audioDurationMs: Long?,
  enabled: Boolean,
) {
  val bestLabel = stringResource(R.string.export_transcript_best)
  val rawLabel = stringResource(R.string.export_transcript_raw)
  val inset = Modifier.padding(horizontal = 16.dp)
  FluidSelect(
    options = listOf(
      FluidSelectOption(TranscriptChoice.BEST, bestLabel),
      FluidSelectOption(TranscriptChoice.RAW, rawLabel),
    ),
    selected = options.transcript,
    onSelect = { if (enabled) onOptions(options.copy(transcript = it)) },
    enabled = enabled,
    label = stringResource(R.string.export_transcript_label),
    modifier = inset.fillMaxWidth(),
  )
  FluidSectionFootnote(
    text = stringResource(
      if (options.transcript == TranscriptChoice.BEST) R.string.export_transcript_best_effect else R.string.export_transcript_raw_effect,
    ),
  )

  // Dentro il vetro della sezione richiudibile: le righe senza un gruppo di vetro loro.
  Column {
    FluidToggleRow(
      title = stringResource(R.string.export_timestamps),
      subtitle = stringResource(R.string.export_timestamps_detail),
      checked = options.timestamps,
      enabled = enabled,
      onCheckedChange = { if (enabled) onOptions(options.copy(timestamps = it)) },
    )
    FluidListDivider()
    FluidToggleRow(
      title = stringResource(R.string.ec_option),
      subtitle = stringResource(R.string.ec_option_detail),
      checked = options.speechClock,
      enabled = enabled,
      onCheckedChange = { if (enabled) onOptions(options.copy(speechClock = it)) },
    )
    // Regole e allegati contano solo nello ZIP: i file sciolti hanno le regole in instructions.md
    // sempre, e il testo da incollare in cima. Un interruttore che non cambia niente e' un
    // interruttore che insegna a non fidarsi degli altri.
    if (options.carriesAttachments) {
      FluidListDivider()
      FluidToggleRow(
        title = stringResource(R.string.export_skill),
        subtitle = stringResource(R.string.export_skill_effect),
        checked = options.includeSkill,
        enabled = enabled,
        onCheckedChange = { if (enabled) onOptions(options.copy(includeSkill = it)) },
      )
      FluidListDivider()
      FluidToggleRow(
        title = stringResource(R.string.export_audio),
        subtitle = if (audioDurationMs != null && audioDurationMs > 0) {
          stringResource(R.string.export_audio_effect_size, Formats.durationShort(audioDurationMs))
        } else {
          stringResource(R.string.export_audio_effect)
        },
        checked = options.includeAudio,
        enabled = enabled,
        onCheckedChange = { if (enabled) onOptions(options.copy(includeAudio = it)) },
      )
      FluidListDivider()
      FluidToggleRow(
        title = stringResource(R.string.export_sources),
        subtitle = stringResource(R.string.export_sources_effect),
        checked = options.includeSources,
        enabled = enabled,
        onCheckedChange = { if (enabled) onOptions(options.copy(includeSources = it)) },
      )
    }
  }

  when (options.format) {
    ExportFormat.FILES -> FluidSectionFootnote(text = stringResource(R.string.export_files_no_attachments))
    ExportFormat.SINGLE -> FluidSectionFootnote(text = stringResource(R.string.export_single_no_attachments))
    ExportFormat.BUNDLE, ExportFormat.PAMPA -> Unit
  }

  if (options.isCustomized) {
    FluidButton(
      text = stringResource(R.string.export_reset_to, options.target.label()),
      onClick = { if (enabled) onOptions(options.target.defaults()) },
      enabled = enabled,
      style = FluidButtonStyle.Plain,
      fillWidth = true,
      modifier = inset.fillMaxWidth(),
    )
  }
}

@Composable
fun ExportTarget.label(): String = stringResource(
  when (this) {
    ExportTarget.CHAT -> R.string.export_target_chat
    ExportTarget.PROJECT -> R.string.export_target_project
    ExportTarget.AGENT -> R.string.export_target_agent
    ExportTarget.PASTE -> R.string.export_target_paste
    ExportTarget.PAMPA -> R.string.pn_export_target
  },
)

@Composable
private fun ExportTarget.detail(): String = stringResource(
  when (this) {
    ExportTarget.CHAT -> R.string.export_target_chat_detail
    ExportTarget.PROJECT -> R.string.export_target_project_detail
    ExportTarget.AGENT -> R.string.export_target_agent_detail
    ExportTarget.PASTE -> R.string.export_target_paste_detail
    ExportTarget.PAMPA -> R.string.pn_export_target_detail
  },
)
