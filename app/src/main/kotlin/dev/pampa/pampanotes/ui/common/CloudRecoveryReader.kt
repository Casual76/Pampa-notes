package dev.pampa.pampanotes.ui.common

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPortal
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPresentation
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidSpinner
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.repo.TranscriptionRepository
import dev.pampa.pampanotes.core.transcription.RecoveredCloudWork
import dev.pampa.pampanotes.core.transcription.RecoveryWindowState
import kotlinx.coroutines.flow.map
import javax.inject.Inject

private sealed interface RecoveryLoadState {
  data object Loading : RecoveryLoadState
  data class Loaded(val work: RecoveredCloudWork?) : RecoveryLoadState
}

@HiltViewModel
class CloudRecoveryViewModel @Inject constructor(private val repository: TranscriptionRepository) : ViewModel() {
  fun observe(jobId: String) = repository.observeCloudRecovery(jobId)
}

/** Exact received text can be read/selected/copied without an upload or a transcript write. */
@Composable
fun CloudRecoveryReader(
  jobId: String?,
  onDismiss: () -> Unit,
  redacted: Boolean = false,
  viewModel: CloudRecoveryViewModel = hiltViewModel(),
) {
  val effectiveJobId = if (redacted) null else jobId
  val liveState: RecoveryLoadState? = if (effectiveJobId != null) {
    key(effectiveJobId) {
      val flow = remember(effectiveJobId) { viewModel.observe(effectiveJobId).map<RecoveredCloudWork?, RecoveryLoadState>(RecoveryLoadState::Loaded) }
      flow.collectAsStateWithLifecycle(initialValue = RecoveryLoadState.Loading).value
    }
  } else {
    null
  }
  var lastClosedState by remember { mutableStateOf<RecoveryLoadState>(RecoveryLoadState.Loading) }
  if (redacted) {
    lastClosedState = RecoveryLoadState.Loading
  } else if (liveState != null) {
    lastClosedState = liveState
  }
  val shownState = if (redacted) RecoveryLoadState.Loading else (liveState ?: lastClosedState)
  val openState = rememberUpdatedState(effectiveJobId != null)
  FluidGlassModalPortal(
    visible = effectiveJobId != null,
    onDismissRequest = { if (openState.value) onDismiss() },
    presentation = FluidGlassModalPresentation.FullScreen,
    paneTitle = stringResource(R.string.cloud_recovery_title),
    footer = {
      val interactive = openState.value
      PageActions {
        FluidButton(
          text = stringResource(R.string.action_close),
          onClick = { if (openState.value) onDismiss() },
          enabled = interactive,
          style = FluidButtonStyle.Plain,
        )
      }
    },
  ) {
    if (redacted) return@FluidGlassModalPortal
    SheetBody(scrollable = false) {
      Text(stringResource(R.string.cloud_recovery_intro), style = MaterialTheme.typography.bodyMedium)
      when (shownState) {
        RecoveryLoadState.Loading -> FluidSpinner()
        is RecoveryLoadState.Loaded -> {
          val value = shownState.work
          if (value == null) {
            Text(stringResource(R.string.cloud_recovery_unavailable), style = MaterialTheme.typography.bodyMedium)
          } else {
            if (value.uncertain) Text(stringResource(R.string.cloud_request_uncertain), style = MaterialTheme.typography.bodyMedium)
            value.windows.forEach { window ->
              val endMs = window.endMs
              FluidSectionHeader(title = if (endMs != null) stringResource(R.string.cloud_recovery_window,
                window.part, Formats.duration(window.startMs), Formats.duration(endMs))
                else stringResource(R.string.cloud_recovery_part, window.part))
              when (window.state) {
                RecoveryWindowState.RECEIVED -> SelectionContainer {
                  Text(window.text?.takeUnless { it.isEmpty() } ?: stringResource(R.string.cloud_recovery_empty),
                    style = MaterialTheme.typography.bodyLarge)
                }
                else -> Text(stringResource(when (window.state) {
                  RecoveryWindowState.UNCERTAIN -> R.string.cloud_recovery_window_uncertain
                  RecoveryWindowState.UNAVAILABLE -> R.string.cloud_recovery_window_unavailable
                  else -> R.string.cloud_recovery_missing
                }), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
              }
            }
          }
        }
      }
    }
  }
}
