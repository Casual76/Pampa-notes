package dev.pampa.pampanotes.quaderno

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.storage.BatchAction
import dev.pampa.pampanotes.core.quaderno.storage.TranscriptionReview

@Composable
internal fun TranscriptionReviewPanel(
  review: TranscriptionReview, busy: Boolean, dismiss: () -> Unit,
  refresh: () -> Unit, perform: (BatchAction) -> Unit,
) {
  val title = stringResource(R.string.qn_transcribe_all)
  var cancel by remember(review) { mutableStateOf(false) }
  val back = {
    if (!busy) {
      if (cancel) cancel = false else dismiss()
    }
  }
  FluidGlassModalPortal(visible = true, onDismissRequest = back,
    presentation = FluidGlassModalPresentation.Sheet, paneTitle = title) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(review, cancel) { focus.requestFocus() }
    FluidSheetScaffold(title = title, scrollable = false, modifier = Modifier.onPreviewKeyEvent {
      if (it.key != Key.Escape || it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
      back()
      true
    }) {
      val scroll = rememberScrollState()
      LaunchedEffect(review, cancel) { scroll.scrollTo(0) }
      Column(Modifier.fillMaxWidth().verticalScroll(scroll).focusRequester(focus).focusable(),
        verticalArrangement = Arrangement.spacedBy(FluidSheetScaffoldDefaults.ActionGap)) {
        if (cancel) {
          Text(stringResource(R.string.qn_orders_cancel_detail, review.pending), style = MaterialTheme.typography.bodyMedium)
          FluidButton(stringResource(R.string.qn_orders_keep), back, enabled = !busy, fillWidth = true)
          FluidButton(stringResource(R.string.qn_orders_cancel_confirm), { perform(BatchAction.CANCEL) },
            style = FluidButtonStyle.Destructive, enabled = !busy, fillWidth = true)
        } else {
          Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
            Text(stringResource(R.string.qn_orders_notes, review.notes), style = MaterialTheme.typography.titleSmall)
            if (review.recordings > 0) TranscriptionDestination(review.recordings, review.route)
            else Text(stringResource(R.string.qn_orders_no_audio), style = MaterialTheme.typography.bodyMedium)
            if (review.available > 0) Text(stringResource(R.string.qn_orders_ready, review.available))
            if (review.pending > 0) Text(stringResource(R.string.qn_orders_pending, review.pending))
            if (review.waitingMedia > 0) Text(stringResource(R.string.qn_orders_waiting, review.waitingMedia))
            if (review.cancelled > 0) Text(stringResource(R.string.qn_orders_cancelled, review.cancelled))
          }
          if (!review.route.computer && (review.pending > 0 || review.toAdd > 0 || review.recordings > 0)) {
            FluidInlineMessage(
              message = stringResource(R.string.qlottof_q7_offline_notice),
              tone = FluidTone.Info,
            )
          }
          if (review.excluded > 0) FluidInlineMessage(
            message = stringResource(R.string.qn_orders_unchecked, review.excluded), tone = FluidTone.Warning)
          if (review.incompatible > 0) FluidInlineMessage(
            message = stringResource(R.string.qn_orders_other_route, review.incompatible), tone = FluidTone.Warning)
          if (review.toAdd > 0) FluidButton(stringResource(R.string.qn_orders_start, review.toAdd),
            { perform(BatchAction.START) }, enabled = !busy, fillWidth = true, grip = FluidPressGrip.YieldsToScroll)
          if (review.failed > 0) FluidButton(stringResource(R.string.qn_orders_retry, review.failed),
            { perform(BatchAction.RETRY) }, style = FluidButtonStyle.Tinted, enabled = !busy, fillWidth = true)
          if (review.cancelled > 0) FluidButton(stringResource(R.string.qlottodd_restart_cancelled, review.cancelled),
            { perform(BatchAction.RESTART) }, style = FluidButtonStyle.Tinted, enabled = !busy, fillWidth = true)
          if (review.pending > 0) {
            FluidButton(stringResource(R.string.qn_orders_refresh), refresh,
              style = FluidButtonStyle.Tinted, enabled = !busy, fillWidth = true)
            FluidButton(stringResource(R.string.qn_orders_cancel, review.pending), { cancel = true },
              style = FluidButtonStyle.Plain, enabled = !busy, fillWidth = true)
          }
          FluidButton(stringResource(R.string.qn_close), dismiss, style = FluidButtonStyle.Plain,
            enabled = !busy, fillWidth = true)
        }
      }
    }
  }
}
