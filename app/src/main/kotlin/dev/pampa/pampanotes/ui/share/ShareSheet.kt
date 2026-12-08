package dev.pampa.pampanotes.ui.share

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.account.ui.FluidPeopleRow
import dev.antigravity.fluidengine.account.ui.rememberPampaPeopleRow
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPortal
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPresentation
import dev.antigravity.fluidengine.ui.fluid.FluidNotification
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationTone
import dev.antigravity.fluidengine.ui.fluid.FluidProgressBar
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.LocalFluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.share.FluidShareItem
import dev.antigravity.fluidengine.ui.fluid.share.FluidShareSheet
import dev.pampa.pampanotes.security.rememberShareSheetLockGuard
import dev.pampa.pampanotes.ui.common.ConfirmDestructive
import dev.antigravity.fluidengine.ui.theme.FluidCard
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.share.ShareStage
import dev.pampa.pampanotes.ui.common.Formats
import dev.pampa.pampanotes.ui.common.LocalAppCoroutineScope
import dev.pampa.pampanotes.ui.common.PageActions
import dev.pampa.pampanotes.ui.common.SheetBody
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/**
 * «Condividi con un link»: la pagina che un compagno apre e ascolta.
 *
 * Prima di fare, si dice cosa comporta — soprattutto quanto audio sale, perche' e' l'unica cosa che
 * costa. Il testo e la trascrizione sono gia' nell'indice; l'audio va caricato una volta e resta
 * finche' il link e' vivo. Il link e' la chiave: chi ce l'ha entra, e revocarlo lo spegne.
 */
@Composable
fun ShareSheet(
  noteId: String?,
  onDismiss: () -> Unit,
  visible: Boolean = noteId != null,
  /** Wave C · La nota sta in Registrazioni: verso una persona si manda solo dopo un si' esplicito. */
  personal: Boolean = false,
  viewModel: ShareViewModel = hiltViewModel(),
) {
  var lastNoteId by remember { mutableStateOf(noteId) }
  if (noteId != null) lastNoteId = noteId
  val shownNoteId = lastNoteId
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  var revoking by remember { mutableStateOf(false) }
  var sharingItem by rememberSaveable(stateSaver = FluidShareItem.Saver) { mutableStateOf<FluidShareItem?>(null) }
  if (revoking && shownNoteId != null) {
    ConfirmDestructive(
      title = stringResource(R.string.share_revoke_title),
      message = stringResource(R.string.share_revoke_message),
      confirmLabel = stringResource(R.string.share_revoke),
      onConfirm = { viewModel.revoke(shownNoteId) },
      onDismiss = { revoking = false },
    )
  }
  val context = LocalContext.current
  val notifications = LocalFluidNotificationHostState.current
  val localScope = rememberCoroutineScope()
  val notifyScope = LocalAppCoroutineScope.current ?: localScope
  val copied = stringResource(R.string.share_copied)
  val isOpen = visible && shownNoteId != null

  LaunchedEffect(visible, shownNoteId) {
    if (visible && shownNoteId != null) viewModel.start(shownNoteId)
  }

  fun copy() {
    if (!isOpen) return
    val url = state.result?.url ?: return
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Pampa Notes", url))
    notifyScope.launch(start = CoroutineStart.UNDISPATCHED) {
      notifications?.show(
        FluidNotification(
          id = "share-copied-${java.util.UUID.randomUUID()}",
          title = "",
          message = copied,
          tone = FluidNotificationTone.Success,
          replaceGroup = "share-copied",
        ),
      )
    }
  }

  fun send() {
    if (!isOpen) return
    val result = state.result ?: return
    sharingItem = FluidShareItem.link(url = result.url, title = result.title.ifBlank { result.url })
      .copy(subject = result.title.ifBlank { null })
  }

  // Wave C · La fila delle persone di Pampa Store sopra le app (F10.6): «I tuoi dispositivi» ricevono l'indirizzo nativo
  // della nota (F8.12), le persone e i gruppi il link pubblico. Senza Store la fila e' vuota e non compare (P1).
  val peopleRow = rememberPampaPeopleRow()
  // Una nota di Registrazioni verso una persona: prima si chiude il foglio, poi si chiede.
  var confirmingPerson by remember { mutableStateOf<PeopleShareTarget.Person?>(null) }
  fun deliver(target: PeopleShareTarget) {
    notifyScope.launch(start = CoroutineStart.UNDISPATCHED) {
      val outcome = PampaDeviceHandoff.send(context, target)
      notifications?.show(
        FluidNotification(
          id = "share-people-${java.util.UUID.randomUUID()}",
          title = "",
          message = PampaDeviceHandoff.message(context, target, outcome),
          tone = outcome.tone,
          replaceGroup = "share-people",
        ),
      )
    }
  }
  val peopleSlot: (@Composable (FluidShareItem, () -> Unit) -> Unit)? = if (peopleRow.isEmpty()) {
    null
  } else {
    { _, dismiss ->
      FluidPeopleRow(
        entries = peopleRow,
        onPick = { entry ->
          val result = state.result
          if (isOpen && result != null) {
            val target = PampaDeviceHandoff.targetFor(
              entry = entry,
              noteId = shownNoteId,
              linkUrl = result.url,
              title = result.title.ifBlank { result.url },
            )
            if (PampaDeviceHandoff.needsPersonalConfirm(target, personal)) {
              confirmingPerson = target as PeopleShareTarget.Person
            } else {
              deliver(target)
            }
          }
          dismiss()
        },
      )
    }
  }

  val shareLockGuard = rememberShareSheetLockGuard(sharingItem != null)
  FluidShareSheet(
    item = sharingItem,
    onShared = shareLockGuard::onOutcome,
    onDismissRequest = { sharingItem = null },
    people = peopleSlot,
  )

  LaunchedEffect(visible) {
    if (!visible) confirmingPerson = null
  }

  if (isOpen) {
    confirmingPerson?.let { target ->
      FluidAlert(
        onDismissRequest = { confirmingPerson = null },
        title = stringResource(R.string.people_personal_confirm_title, target.name),
        message = stringResource(R.string.people_personal_confirm_message),
        actions = listOf(
          FluidAlertAction(
            label = stringResource(R.string.people_personal_confirm_action),
            emphasis = FluidAlertAction.Emphasis.Preferred,
            onClick = {
              confirmingPerson = null
              deliver(target)
            },
          ),
          FluidAlertAction(label = stringResource(R.string.action_cancel), onClick = { confirmingPerson = null }),
        ),
      )
    }
  }

  val openState = rememberUpdatedState(isOpen)
  FluidGlassModalPortal(
    visible = isOpen,
    // A meta' caricamento il pannello resta: chiuderlo vuol dire fermare, e c'e' un tasto per quello.
    onDismissRequest = { if (openState.value && !state.running) onDismiss() },
    presentation = FluidGlassModalPresentation.FullScreen,
    paneTitle = stringResource(R.string.share_title),
    footer = {
      val interactive = openState.value
      PageActions {
        val result = state.result
        when {
          state.running -> FluidButton(
            text = stringResource(R.string.action_cancel),
            onClick = { if (openState.value) viewModel.cancel() },
            enabled = interactive,
            style = FluidButtonStyle.Plain,
            fillWidth = true,
            modifier = Modifier.fillMaxWidth(),
          )

          result != null -> {
            FluidButton(text = stringResource(R.string.share_send), onClick = { if (openState.value) send() }, enabled = interactive, fillWidth = true, modifier = Modifier.fillMaxWidth())
            FluidButton(text = stringResource(R.string.share_copy), onClick = { if (openState.value) copy() }, enabled = interactive, style = FluidButtonStyle.Tinted, fillWidth = true, modifier = Modifier.fillMaxWidth())
            FluidButton(text = stringResource(R.string.action_done), onClick = { if (openState.value) onDismiss() }, enabled = interactive, style = FluidButtonStyle.Plain, fillWidth = true, modifier = Modifier.fillMaxWidth())
          }

          else -> {
            FluidButton(
              text = stringResource(R.string.share_create),
              onClick = { if (openState.value) shownNoteId?.let(viewModel::share) },
              enabled = interactive && !state.loading && state.plan?.configured == true && shownNoteId != null,
              fillWidth = true,
              modifier = Modifier.fillMaxWidth(),
            )
            FluidButton(text = stringResource(R.string.action_cancel), onClick = { if (openState.value) onDismiss() }, enabled = interactive, style = FluidButtonStyle.Plain, fillWidth = true, modifier = Modifier.fillMaxWidth())
          }
        }
      }
    },
  ) {
    val interactive = openState.value
    // Il pannello a pagina intera scorre gia' da solo: un secondo scorrimento dentro e' un crash a misura infinita.
    SheetBody(scrollable = false) {
      FluidSectionFootnote(text = stringResource(R.string.share_intro))

      val plan = state.plan
      val result = state.result
      val progress = state.progress
      when {
        state.running && progress != null -> {
          val label = when (progress.stage) {
            ShareStage.SYNCING -> stringResource(R.string.share_stage_syncing)
            ShareStage.CREATING -> stringResource(R.string.share_stage_creating)
            ShareStage.FETCHING -> stringResource(R.string.share_stage_fetching, progress.partName)
            ShareStage.UPLOADING -> stringResource(R.string.share_stage_uploading, progress.partName)
            ShareStage.DONE -> stringResource(R.string.share_stage_done)
          }
          Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
            Text(text = label, style = MaterialTheme.typography.bodyMedium)
            FluidProgressBar(progress = { progress.fraction })
          }
        }

        result != null -> {
          FluidCard {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
              Text(text = result.title, style = MaterialTheme.typography.titleMedium)
              Text(text = result.url, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
              Text(
                text = shareStatus(result.opens, result.openedAt, result.audioBytes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
          }
          if (plan != null && plan.parts > 0 && result.audioBytes == 0L) {
            FluidInlineMessage(
              title = stringResource(R.string.share_audio_missing_title),
              message = stringResource(R.string.share_audio_missing_detail),
              tone = FluidTone.Warning,
            )
            FluidButton(
              text = stringResource(R.string.share_upload_audio),
              onClick = { if (openState.value) shownNoteId?.let(viewModel::share) },
              enabled = interactive && shownNoteId != null,
              style = FluidButtonStyle.Tinted,
              fillWidth = true,
              modifier = Modifier.fillMaxWidth(),
            )
          }
          FluidButton(text = stringResource(R.string.share_revoke), onClick = { if (openState.value) revoking = true }, enabled = interactive, style = FluidButtonStyle.Plain, fillWidth = true, modifier = Modifier.fillMaxWidth())
          FluidSectionFootnote(text = stringResource(R.string.share_link_hint))
        }

        plan != null && !plan.configured -> FluidInlineMessage(
          title = stringResource(R.string.share_not_configured_title),
          message = stringResource(R.string.share_not_configured_detail),
          tone = FluidTone.Warning,
        )

        plan != null -> {
          FluidListGroup {
            FluidListRow(
              title = stringResource(R.string.share_text_row),
              subtitle = stringResource(R.string.share_text_detail),
            )
            FluidListDivider()
            FluidListRow(
              title = stringResource(R.string.share_audio_row),
              subtitle = if (plan.parts == 0) {
                stringResource(R.string.share_audio_none)
              } else {
                pluralStringResource(R.plurals.share_audio_detail, plan.parts, plan.parts, Formats.bytes(plan.bytes))
              },
              meta = if (plan.parts == 0) null else Formats.bytes(plan.bytes),
            )
          }
          if (plan.unavailable > 0) {
            FluidInlineMessage(
              title = stringResource(R.string.share_unavailable_title),
              message = pluralStringResource(R.plurals.share_unavailable_detail, plan.unavailable, plan.unavailable),
              tone = FluidTone.Warning,
            )
          }
          FluidSectionFootnote(text = stringResource(R.string.share_link_hint))
        }
      }

      state.error?.let { error ->
        FluidInlineMessage(
          title = stringResource(R.string.share_error_title),
          message = error,
          tone = FluidTone.Danger,
        )
      }
    }
  }
}

/** «Aperto 3 volte, l'ultima oggi · 120 MB di audio», o «Mai aperto». */
@Composable
fun shareStatus(opens: Int, openedAt: Long?, audioBytes: Long): String {
  val opened = if (opens > 0 && openedAt != null) {
    pluralStringResource(R.plurals.share_opened, opens, opens, Formats.relativeDate(openedAt))
  } else {
    stringResource(R.string.share_never_opened)
  }
  val audio = if (audioBytes > 0) stringResource(R.string.share_audio_size, Formats.bytes(audioBytes)) else stringResource(R.string.share_audio_none_short)
  return "$opened · $audio"
}
