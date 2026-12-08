package dev.pampa.pampanotes.ui.recording

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.security.LocalFluidAppLock
import dev.pampa.pampanotes.security.LocalRecordingsLock
import dev.pampa.pampanotes.security.rememberAppLockSafeLauncher
import dev.pampa.pampanotes.security.startExternalSafe
import dev.antigravity.fluidengine.ui.fluid.ContinuousCornerShape
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidBackHandler
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleShape
import dev.antigravity.fluidengine.ui.fluid.FluidGlass
import dev.antigravity.fluidengine.ui.fluid.FluidGlassIconButton
import dev.antigravity.fluidengine.ui.fluid.FluidIcon
import dev.antigravity.fluidengine.ui.fluid.FluidNotification
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationAction
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationTone
import dev.antigravity.fluidengine.ui.fluid.FluidRadius
import dev.antigravity.fluidengine.ui.fluid.FluidRecorderClock
import dev.antigravity.fluidengine.ui.fluid.FluidRecorderPhase
import dev.antigravity.fluidengine.ui.fluid.FluidRecorderStrings
import dev.antigravity.fluidengine.ui.fluid.FluidSpinner
import dev.antigravity.fluidengine.ui.fluid.FluidVoiceRecorder
import dev.antigravity.fluidengine.ui.fluid.GlassBackdropState
import dev.antigravity.fluidengine.ui.fluid.GlassDefaults
import dev.antigravity.fluidengine.ui.fluid.GlassRole
import dev.antigravity.fluidengine.ui.fluid.LocalFluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.fluidGlass
import dev.antigravity.fluidengine.ui.fluid.fluidGlassPanel
import dev.antigravity.fluidengine.ui.fluid.fluidLanguage
import dev.antigravity.fluidengine.ui.fluid.fluidPressable
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.icons.Close
import dev.antigravity.fluidengine.ui.fluid.icons.Delete
import dev.antigravity.fluidengine.ui.fluid.icons.ExpandMore
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.recording.SavedRecordingResult
import dev.pampa.pampanotes.recording.VoiceRecorderController

/**
 * Overlay Liquid Glass del registratore vocale nativo (`engine-audio` + `FluidVoiceRecorder`).
 *
 * - Quando e' aperto in primo piano mostra il tasto rosso (a riposo) che si trasforma nel pannello
 *   completo con onda dal vivo (`FluidAudioTimeline`), orologio tabulare (`FluidRecorderClock`),
 *   pausa/ripresa, «Fine» e «Scarta» (con conferma oltre 3 secondi).
 * - Quando e' ridotto a icona durante una registrazione attiva mostra una pillola rossa fluttuante
 *   che lascia leggere e modificare gli appunti mentre si registra la lezione.
 * - Chiede `RECORD_AUDIO` solo al tocco del tasto Registra, passando da `rememberFluidLockSafeLauncher`
 *   cosi' non fa mai scattare il blocco biometrico al rientro dal dialogo di sistema.
 */
@Composable
fun VoiceRecorderOverlay(
  controller: VoiceRecorderController,
  backdrop: GlassBackdropState?,
  recordingsLocked: Boolean = false,
  onOpenSaved: (SavedRecordingResult) -> Unit,
  modifier: Modifier = Modifier,
) {
  val state by controller.uiState.collectAsStateWithLifecycle()
  val fallbackBackdrop = rememberGlassBackdrop()
  val activeBackdrop = backdrop ?: fallbackBackdrop
  val context = LocalContext.current
  val appLock = LocalFluidAppLock.current
  val recordingsLock = LocalRecordingsLock.current
  val notifications = LocalFluidNotificationHostState.current

  var confirmingDiscard by remember { mutableStateOf(false) }
  var permissionDeniedDialog by remember { mutableStateOf(false) }

  val micPermissionLauncher = rememberAppLockSafeLauncher(
    ActivityResultContracts.RequestPermission(),
  ) { granted ->
    if (granted) {
      controller.startRecording()
    } else {
      permissionDeniedDialog = true
    }
  }

  fun requestAndStart() {
    val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
      PackageManager.PERMISSION_GRANTED
    if (granted) {
      controller.startRecording()
    } else {
      micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }
  }

  // Notifica di salvataggio con azione rapida «Apri» (oscurata se la nota personale e' protetta).
  val savedTitle = stringResource(R.string.recorder_saved_notice_title)
  val openLabel = stringResource(R.string.action_open)
  LaunchedEffect(state.lastSaved, recordingsLocked) {
    val saved = state.lastSaved ?: return@LaunchedEffect
    controller.consumeLastSaved()
    val redactSaved = recordingsLocked && saved.isPersonal
    notifications?.show(
      FluidNotification(
        id = "voice-recording-saved-${saved.sessionId}",
        title = savedTitle,
        message = if (redactSaved) "" else saved.title,
        tone = FluidNotificationTone.Success,
        inlineActions = if (!redactSaved && saved.sessionId.isNotBlank()) {
          listOf(FluidNotificationAction(label = openLabel) { onOpenSaved(saved) })
        } else {
          emptyList()
        },
      ),
    )
  }

  // Conferma prima di scartare una registrazione piu' lunga di 3 secondi (animazione uscita F8.136).
  val discardTitle = stringResource(R.string.recorder_discard_title)
  val discardMessage = stringResource(R.string.recorder_discard_message)
  val discardConfirm = stringResource(R.string.recorder_discard_confirm)
  val cancelLabel = stringResource(R.string.action_cancel)
  FluidAlert(
    item = if (confirmingDiscard) Unit else null,
    onDismissRequest = { confirmingDiscard = false },
    title = { discardTitle },
    message = { discardMessage },
    actions = {
      listOf(
        FluidAlertAction(
          label = discardConfirm,
          emphasis = FluidAlertAction.Emphasis.Destructive,
          onClick = {
            confirmingDiscard = false
            controller.discard()
          },
        ),
        FluidAlertAction(
          label = cancelLabel,
          emphasis = FluidAlertAction.Emphasis.Preferred,
          onClick = { confirmingDiscard = false },
        ),
      )
    },
  )

  // Permesso microfono negato: guida pulita verso le impostazioni di sistema senza ri-bloccare l'app.
  val permTitle = stringResource(R.string.recorder_permission_title)
  val permMessage = stringResource(R.string.recorder_permission_message)
  val permSettings = stringResource(R.string.recorder_open_settings)
  FluidAlert(
    item = if (permissionDeniedDialog) Unit else null,
    onDismissRequest = { permissionDeniedDialog = false },
    title = { permTitle },
    message = { permMessage },
    actions = {
      listOf(
        FluidAlertAction(
          label = permSettings,
          emphasis = FluidAlertAction.Emphasis.Preferred,
          onClick = {
            permissionDeniedDialog = false
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
              data = Uri.fromParts("package", context.packageName, null)
              addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startExternalSafe(context, intent, appLock, recordingsLock)
          },
        ),
        FluidAlertAction(
          label = cancelLabel,
          onClick = { permissionDeniedDialog = false },
        ),
      )
    },
  )

  if (!state.open && !state.isActive) return

  if (state.minimized && state.isActive) {
    // Pillola compatta in alto: consente di consultare o modificare gli appunti mentre si registra.
    val red = MaterialTheme.colorScheme.error
    val pillLabel = stringResource(
      if (state.phase == FluidRecorderPhase.Recording) R.string.recorder_pill_recording
      else R.string.recorder_pill_paused,
    )
    Box(
      modifier = modifier
        .fillMaxSize()
        .statusBarsPadding()
        .padding(top = 8.dp, start = 16.dp, end = 16.dp),
      contentAlignment = Alignment.TopCenter,
    ) {
      Row(
        modifier = Modifier
          .testTag(TAG_MINIMIZED_PILL)
          .fluidGlass(FluidGlass.Regular, FluidCapsuleShape, activeBackdrop)
          .fluidPressable(onClick = controller::restore, role = Role.Button)
          .semantics { contentDescription = pillLabel }
          .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Box(
          modifier = Modifier
            .size(10.dp)
            .clip(CircleShape)
            .background(if (state.phase == FluidRecorderPhase.Recording) red else MaterialTheme.colorScheme.onSurfaceVariant),
        )
        Text(
          text = pillLabel,
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.onSurface,
        )
        FluidRecorderClock(
          elapsedMillis = controller::elapsedMillis,
          advancing = state.phase == FluidRecorderPhase.Recording,
          style = MaterialTheme.typography.labelLarge,
          color = if (state.phase == FluidRecorderPhase.Recording) red else MaterialTheme.colorScheme.onSurface,
        )
      }
    }
    return
  }

  // Indietro minimizza se sta registrando, chiude se a riposo.
  FluidBackHandler(enabled = state.open) {
    if (state.isActive) controller.minimize() else controller.closeIfIdle()
  }

  val recorderStrings = FluidRecorderStrings.of(fluidLanguage())
  val redactTarget = recordingsLocked && state.targetIsPersonal
  val displayedTitle = if (redactTarget) recorderStrings.newRecording else state.title.ifBlank { recorderStrings.newRecording }
  val displayedSubtitle = if (redactTarget) null else state.subtitle.takeIf { it.isNotBlank() }
  val discardLabel = stringResource(R.string.recorder_action_discard)
  val minimizeLabel = stringResource(R.string.recorder_action_minimize)
  val closeLabel = stringResource(R.string.action_close)

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.28f))
      .navigationBarsPadding()
      .padding(horizontal = 12.dp, vertical = 12.dp),
    contentAlignment = Alignment.BottomCenter,
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .widthIn(max = 560.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      state.errorRes?.let { res ->
        FluidInlineMessage(
          message = stringResource(res),
          tone = FluidTone.Danger,
        )
      }

      if (state.phase == FluidRecorderPhase.Idle) {
        // Pannello compatto a riposo: destinazione, qualita', pulsante chiudi e tasto rosso dell'engine.
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .fluidGlassPanel(
              backdrop = activeBackdrop,
              tint = GlassDefaults.modalTint(),
              shape = ContinuousCornerShape(FluidRadius.Sheet),
              role = GlassRole.Modal,
            )
            .padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
          Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = displayedTitle,
                  style = MaterialTheme.typography.titleMedium,
                  color = MaterialTheme.colorScheme.onSurface,
                )
                if (!displayedSubtitle.isNullOrBlank()) {
                  Text(
                    text = displayedSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }
              }
              FluidGlassIconButton(
                onClick = controller::closeIfIdle,
                backdrop = activeBackdrop,
                modifier = Modifier.semantics { contentDescription = closeLabel },
              ) {
                FluidIcon(FluidIcons.Close, null)
              }
            }
            if (state.saving) {
              Spacer(Modifier.height(8.dp))
              FluidSpinner()
              Text(
                text = stringResource(R.string.recorder_saving),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              Spacer(Modifier.height(4.dp))
            } else {
              FluidVoiceRecorder(
                phase = FluidRecorderPhase.Idle,
                onRecord = ::requestAndStart,
                onPause = controller::pause,
                onResume = controller::resume,
                onDone = controller::finish,
                envelope = controller.envelope,
                elapsedMillis = controller::elapsedMillis,
                title = displayedTitle,
                subtitle = displayedSubtitle,
                backdrop = activeBackdrop,
                strings = recorderStrings,
              )
            }
          }
        }
      } else {
        FluidVoiceRecorder(
          phase = state.phase,
          onRecord = ::requestAndStart,
          onPause = controller::pause,
          onResume = controller::resume,
          onDone = {
            if (!state.saving) controller.finish()
          },
          envelope = controller.envelope,
          elapsedMillis = controller::elapsedMillis,
          title = displayedTitle,
          subtitle = displayedSubtitle,
          backdrop = activeBackdrop,
          clipping = state.clipping,
          interrupted = state.interrupted,
          strings = recorderStrings,
          leading = {
            FluidGlassIconButton(
              onClick = controller::minimize,
              backdrop = activeBackdrop,
              modifier = Modifier.semantics { contentDescription = minimizeLabel },
            ) {
              FluidIcon(FluidIcons.ExpandMore, null)
            }
          },
          bottomStart = {
            FluidGlassIconButton(
              onClick = {
                if (state.saving) return@FluidGlassIconButton
                if (controller.elapsedMillis() > DISCARD_CONFIRM_THRESHOLD_MS) {
                  confirmingDiscard = true
                } else {
                  controller.discard()
                }
              },
              backdrop = activeBackdrop,
              modifier = Modifier.semantics { contentDescription = discardLabel },
            ) {
              FluidIcon(FluidIcons.Delete, null)
            }
          },
          bottomEnd = if (state.saving) {
            { FluidSpinner() }
          } else {
            null
          },
        )
      }
    }
  }
}

private const val DISCARD_CONFIRM_THRESHOLD_MS = 3_000L
internal const val TAG_MINIMIZED_PILL = "pampa-recorder:pill"
