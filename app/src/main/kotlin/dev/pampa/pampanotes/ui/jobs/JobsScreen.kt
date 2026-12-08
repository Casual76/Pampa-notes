package dev.pampa.pampanotes.ui.jobs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidContextAction
import dev.antigravity.fluidengine.ui.fluid.FluidDisclosureGroup
import dev.antigravity.fluidengine.ui.fluid.rememberFluidDisclosureState
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.theme.FluidCard
import dev.antigravity.fluidengine.ui.theme.FluidEmptyState
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidStatusBadge
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.db.JobState
import dev.pampa.pampanotes.core.model.Dates
import dev.pampa.pampanotes.core.repo.FailureStanding
import dev.pampa.pampanotes.ui.common.Formats
import dev.pampa.pampanotes.ui.common.HolesOfferCard
import dev.pampa.pampanotes.ui.common.HolesOfferViewModel
import dev.pampa.pampanotes.ui.common.JobProgressBars
import dev.pampa.pampanotes.ui.common.TailscaleReminderCard
import dev.pampa.pampanotes.ui.common.TailscaleReminderViewModel
import dev.pampa.pampanotes.ui.common.jobErrorText
import dev.pampa.pampanotes.ui.common.jobPhaseText
import dev.pampa.pampanotes.ui.common.jobStateLabel
import dev.pampa.pampanotes.ui.common.rememberOnceOpened

/** La coda: cosa sta girando, a che punto, e cosa e' andato storto. */
@Composable
fun JobsRoute(
  onBack: () -> Unit,
  onOpenSession: (String) -> Unit,
  viewModel: JobsViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  var recoveryJob by remember { mutableStateOf<String?>(null) }
  // Se Registrazioni si richiude mentre il lettore di recupero cloud e' aperto su un lavoro
  // personale, revoca subito `activeRecoveryJob` e oscura il contenuto del portale.
  val activeRecoveryJob = recoveryJob?.takeIf { id ->
    (state.active + state.finished).any { it.job.id == id && it.recoveryAvailable }
  }
  LaunchedEffect(activeRecoveryJob) {
    if (recoveryJob != null && activeRecoveryJob == null) {
      recoveryJob = null
    }
  }
  if (rememberOnceOpened(activeRecoveryJob != null)) {
    dev.pampa.pampanotes.ui.common.CloudRecoveryReader(
      jobId = activeRecoveryJob,
      redacted = state.hidePersonal && activeRecoveryJob == null,
      onDismiss = { recoveryJob = null },
    )
  }
  val holes: HolesOfferViewModel = hiltViewModel()
  val offer by holes.offer.collectAsStateWithLifecycle()
  val tailscale: TailscaleReminderViewModel = hiltViewModel()
  val tailscaleCard by tailscale.card.collectAsStateWithLifecycle()

  val cancelLabel = stringResource(R.string.action_cancel)
  val retryLabel = stringResource(R.string.action_retry)
  val deleteLabel = stringResource(R.string.action_delete)

  FluidScreen(
    title = stringResource(R.string.jobs_title),
    subtitle = null,
    onBack = onBack,
    ambient = FluidAmbient(tone = FluidHeroTone.Tertiary),
  ) {
    // Le trascrizioni aspettano il computer, e fuori casa con Tailscale spento non lo vedranno mai.
    tailscaleCard?.let { card ->
      item(key = "tailscale") { TailscaleReminderCard(card, onTurnOn = tailscale::turnOn, onOpen = tailscale::open) }
    }

    // Le lezioni da rifare dopo la correzione dei buchi: in cima, anche con la coda vuota — e' qui
    // che si viene a vedere cosa fa il computer.
    offer?.let { found ->
      item(key = "holes") {
        HolesOfferCard(offer = found, onRetranscribe = { holes.retranscribe(found) }, onDismiss = holes::dismiss)
      }
    }

    if (state.isEmpty) {
      if (offer != null) return@FluidScreen
      item {
        FluidEmptyState(
          title = stringResource(R.string.jobs_empty_title),
          detail = stringResource(R.string.jobs_empty_detail),
        )
      }
      return@FluidScreen
    }

    if (state.active.isNotEmpty()) {
      item { FluidSectionHeader(title = stringResource(R.string.jobs_section_active)) }
      items(state.active, key = { it.job.id }) { row ->
        ActiveJobCard(
          row = row,
          onCancel = { viewModel.cancel(row.job.id) },
          cancelLabel = cancelLabel,
          onOpen = { onOpenSession(row.job.sessionId) }.takeIf { row.sessionExists },
        )
      }
    }

    // Wave B · Prima quello su cui c'e' da fare qualcosa, coi suoi tasti in vista: un lavoro fallito con «Riprova»
    // nascosto nel menu tenendo premuto sembrava un lavoro da buttare.
    val actionable = state.actionable
    if (actionable.isNotEmpty()) {
      item { FluidSectionHeader(title = stringResource(R.string.jobs_section_attention)) }
      items(actionable, key = { "failed-${it.job.id}" }) { row ->
        FailedJobCard(
          row = row,
          retryLabel = retryLabel,
          deleteLabel = deleteLabel,
          onRetry = if (row.standing == FailureStanding.RETRYABLE) {
            { viewModel.retry(row.job.id) }
          } else {
            null
          },
          onDelete = { viewModel.delete(row.job.id) },
          onRecover = { recoveryJob = row.job.id }.takeIf { row.recoveryAvailable },
          onOpen = { onOpenSession(row.job.sessionId) }.takeIf { row.sessionExists },
        )
      }
      // Si contano solo quelli che il tasto rimanderebbe: non i superati, non le registrazioni mute, non le
      // sessioni cancellate.
      val failed = state.retryable
      if (failed > 1) {
        item {
          FluidButton(
            text = stringResource(R.string.jobs_retry_failed),
            onClick = viewModel::retryAllFailed,
            style = FluidButtonStyle.Tinted,
            fillWidth = true,
            modifier = Modifier.fillMaxWidth(),
          )
        }
      }
    }

    // Wave B · La cronologia, sobria e chiusa: si apre se si vuole sapere com'e' andata. Righe e divisori dentro la
    // sezione richiudibile, senza un secondo gruppo dentro il suo vetro.
    val history = state.history
    if (history.isNotEmpty()) {
      item(key = "history") {
        val disclosure = rememberFluidDisclosureState(initiallyExpanded = false)
        FluidDisclosureGroup(
          title = stringResource(R.string.jobs_section_finished),
          state = disclosure,
          summary = pluralStringResource(R.plurals.jobs_history_count, history.size, history.size),
          modifier = Modifier.testTag(JobsTags.HISTORY),
        ) {
          history.forEachIndexed { index, row ->
            if (index > 0) FluidListDivider()
            // Un fallimento che una trascrizione piu' recente ha gia' rimediato non e' un guasto da
            // guardare: «Superato», nel grigio. Una registrazione muta nemmeno: e' la risposta.
            val superseded = row.superseded
            val silent = row.silent
            FluidListRow(
              title = jobTitle(row),
              subtitle = when {
                superseded -> stringResource(R.string.job_superseded_detail)
                silent -> stringResource(R.string.job_no_speech_title)
                else -> row.job.errorCode?.let { jobErrorText(it, row.job.errorMessage, row.job.provider) } ?: jobStateLabel(row.job.state)
              },
              eyebrow = sessionDateLabel(row.sessionDate),
              tone = when {
                superseded || silent -> FluidTone.Neutral
                row.job.state == JobState.DONE -> FluidTone.Success
                row.job.state == JobState.FAILED -> FluidTone.Danger
                else -> FluidTone.Neutral
              },
              badge = {
                when {
                  superseded -> FluidStatusBadge(label = stringResource(R.string.job_state_superseded), tone = FluidTone.Neutral)
                  silent -> FluidStatusBadge(label = stringResource(R.string.recordings_silent), tone = FluidTone.Neutral)
                  else -> FluidStatusBadge(label = jobStateLabel(row.job.state), tone = toneOf(row.job.state))
                }
              },
              onClick = { onOpenSession(row.job.sessionId) }.takeIf { row.sessionExists },
              contextActions = { listOf(FluidContextAction(label = deleteLabel, destructive = true) { viewModel.delete(row.job.id) }) },
            )
          }
          FluidListDivider()
          // Il tasto e la nota stanno dentro il vetro del gruppo: coi margini, o toccano il bordo arrotondato.
          Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            FluidButton(
              text = stringResource(R.string.jobs_clear_finished),
              onClick = viewModel::clearFinished,
              style = FluidButtonStyle.Plain,
              fillWidth = true,
              modifier = Modifier.fillMaxWidth(),
            )
            Text(
              stringResource(R.string.cloud_recovery_clear_detail),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      }
    }
  }
}

/** Wave B · I tag di prova della pagina Lavori. */
object JobsTags {
  const val HISTORY = "jobs-history"
  const val FAILED = "jobs-failed"
}

@Composable
private fun jobTitle(row: JobRow): String = when {
  row.redactedPersonal -> stringResource(R.string.recordings_title)
  row.noteTitle.isNotBlank() -> row.noteTitle
  else -> stringResource(R.string.jobs_unknown_note)
}

/**
 * Wave B · Un lavoro finito su cui c'e' qualcosa da fare: il perche' in parole, e i tasti in vista — «Riprova» dove
 * serve davvero (la regola di «Riprova tutti»), «Elimina» sempre, e il recupero del testo dal cloud se c'e'.
 */
@Composable
private fun FailedJobCard(
  row: JobRow,
  retryLabel: String,
  deleteLabel: String,
  onRetry: (() -> Unit)?,
  onDelete: () -> Unit,
  onRecover: (() -> Unit)?,
  onOpen: (() -> Unit)?,
) {
  FluidCard(modifier = Modifier.testTag(JobsTags.FAILED)) {
    FluidListRow(
      title = jobTitle(row),
      subtitle = when {
        row.standing == FailureStanding.UNCERTAIN -> stringResource(R.string.cloud_request_uncertain)
        else -> row.job.errorCode?.let { jobErrorText(it, row.job.errorMessage, row.job.provider) } ?: jobStateLabel(row.job.state)
      },
      eyebrow = sessionDateLabel(row.sessionDate),
      tone = if (row.job.state == JobState.FAILED) FluidTone.Danger else FluidTone.Neutral,
      onClick = onOpen,
    )
    if (onRecover != null) {
      FluidButton(
        text = stringResource(R.string.cloud_recovery_open),
        onClick = onRecover,
        style = FluidButtonStyle.Plain,
        fillWidth = true,
        modifier = Modifier.fillMaxWidth(),
      )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      FluidButton(
        text = deleteLabel,
        onClick = onDelete,
        style = FluidButtonStyle.Plain,
        fillWidth = true,
        modifier = Modifier.weight(1f),
      )
      if (onRetry != null) {
        FluidButton(
          text = retryLabel,
          onClick = onRetry,
          style = FluidButtonStyle.Tinted,
          fillWidth = true,
          modifier = Modifier.weight(1f),
        )
      }
    }
  }
}

@Composable
private fun ActiveJobCard(row: JobRow, onCancel: () -> Unit, cancelLabel: String, onOpen: (() -> Unit)?) {
  FluidCard {
    FluidListRow(
      title = when {
        row.redactedPersonal -> stringResource(R.string.recordings_title)
        row.noteTitle.isNotBlank() -> row.noteTitle
        else -> stringResource(R.string.jobs_unknown_note)
      },
      subtitle = jobPhaseText(row.job),
      eyebrow = jobStateLabel(row.job.state),
      meta = sessionDateLabel(row.sessionDate),
      onClick = onOpen,
    )
    // La sessione intera, e sotto il passo in corso: determinata quando il computer dice a che punto
    // e', che scorre quando si sta solo aspettando una risposta — fingere una percentuale mentre il
    // server pensa e' peggio che non mostrarla.
    JobProgressBars(row.job)
    FluidButton(
      text = cancelLabel,
      onClick = onCancel,
      style = FluidButtonStyle.Plain,
      enabled = row.job.state != JobState.CANCEL_REQUESTED,
      fillWidth = true,
      modifier = Modifier.fillMaxWidth(),
    )
  }
}

private fun toneOf(state: JobState): FluidTone = when (state) {
  JobState.DONE -> FluidTone.Success
  JobState.FAILED -> FluidTone.Danger
  JobState.CANCELLED -> FluidTone.Neutral
  else -> FluidTone.Info
}

/** «oggi», «ieri», «14 mar»: la data di una sessione e' salvata come `2026-09-23`, e cosi' si leggeva. */
@Composable
private fun sessionDateLabel(iso: String): String? {
  if (iso.isBlank()) return null
  return Dates.parseOrNull(iso)?.let { Formats.relativeDate(it) } ?: iso
}
