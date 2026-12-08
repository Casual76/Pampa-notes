package dev.pampa.pampanotes.ui.session

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.FluidChoiceRow
import dev.antigravity.fluidengine.ui.fluid.FluidCompactAdaptation
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPortal
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPresentation
import dev.antigravity.fluidengine.ui.fluid.FluidPresentationMode
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSheetScaffold
import dev.antigravity.fluidengine.ui.fluid.FluidTransitionSource
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.player.SessionPlayer
import kotlinx.coroutines.delay

/**
 * Minuti residui del timer di spegnimento, aggiornati dal vivo mentre [sleepAtMillis] e' attivo.
 */
@Composable
internal fun rememberRemainingSleepMinutes(
  sleepAtMillis: Long?,
  nowMillis: () -> Long = System::currentTimeMillis,
): Int? {
  val latestNow = rememberUpdatedState(nowMillis)
  val remaining by produceState<Int?>(initialValue = remainingMinutesOf(sleepAtMillis, latestNow.value()), sleepAtMillis) {
    if (sleepAtMillis == null) {
      value = null
      return@produceState
    }
    while (true) {
      val now = latestNow.value()
      val leftMs = (sleepAtMillis - now).coerceAtLeast(0L)
      value = remainingMinutesOf(sleepAtMillis, now)
      if (leftMs <= 0L) break
      val nextBoundary = (leftMs % 60_000L).takeIf { it > 0L } ?: 60_000L
      delay(nextBoundary.coerceAtMost(15_000L))
    }
  }
  return remaining
}

private fun remainingMinutesOf(sleepAtMillis: Long?, nowMs: Long): Int? {
  if (sleepAtMillis == null) return null
  val left = (sleepAtMillis - nowMs).coerceAtLeast(0L)
  return ((left + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
}

/**
 * Il timer di spegnimento della sessione (da `engine-playback`): spento, dopo tot minuti, o alla
 * fine della parte corrente.
 */
@Composable
internal fun SleepTimerSheet(
  visible: Boolean,
  sleepAtMillis: Long?,
  sleepAtEndOfItem: Boolean,
  source: FluidTransitionSource? = null,
  onSelectMinutes: (Int) -> Unit,
  onSelectEndOfPart: () -> Unit,
  onCancel: () -> Unit,
  onDismiss: () -> Unit,
) {
  val openState = rememberUpdatedState(visible)
  val title = stringResource(R.string.player_sleep_timer)
  val remainingMinutes = rememberRemainingSleepMinutes(if (visible && !sleepAtEndOfItem) sleepAtMillis else null)

  FluidGlassModalPortal(
    visible = visible,
    onDismissRequest = { if (openState.value) onDismiss() },
    presentation = FluidGlassModalPresentation.Popover,
    source = source,
    compactAdaptation = FluidCompactAdaptation.Sheet,
    mode = FluidPresentationMode.Modal,
    paneTitle = title,
  ) {
    val interactive = openState.value
    FluidSheetScaffold(
      title = title,
      insetBottom = false,
    ) {
      if (remainingMinutes != null && !sleepAtEndOfItem) {
        FluidInlineMessage(
          message = stringResource(R.string.player_sleep_active_remaining, remainingMinutes),
          tone = FluidTone.Info,
        )
      }
      FluidListGroup(modifier = Modifier.fillMaxWidth()) {
        FluidChoiceRow(
          title = stringResource(R.string.player_sleep_off),
          selected = sleepAtMillis == null && !sleepAtEndOfItem,
          enabled = interactive,
          onSelect = {
            if (!openState.value) return@FluidChoiceRow
            onCancel()
            onDismiss()
          },
        )
        SessionPlayer.SLEEP_TIMER_MINUTES.forEach { minutes ->
          FluidListDivider()
          // I preset avviano un nuovo conto alla rovescia da adesso: non vengono spuntati in base
          // ai minuti residui, che altrimenti sposterebbero la spunta sul preset sbagliato col tempo.
          FluidChoiceRow(
            title = stringResource(R.string.player_sleep_minutes, minutes),
            selected = false,
            enabled = interactive,
            onSelect = {
              if (!openState.value) return@FluidChoiceRow
              onSelectMinutes(minutes)
              onDismiss()
            },
          )
        }
        FluidListDivider()
        FluidChoiceRow(
          title = stringResource(R.string.player_sleep_end_of_part),
          selected = sleepAtEndOfItem,
          enabled = interactive,
          onSelect = {
            if (!openState.value) return@FluidChoiceRow
            onSelectEndOfPart()
            onDismiss()
          },
        )
      }
      FluidSectionFootnote(text = stringResource(R.string.player_sleep_footnote))
    }
  }
}
