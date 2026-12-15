package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.NotePage

private class TransferRequest(val ids: Set<String>, val copy: Boolean)

/** The dock owns the request. Only the editor can commit it against the current session. */
@Composable
internal fun PageTransferPanel(
  pages: List<NotePage>,
  sourceId: String,
  selected: Set<String>,
  work: SelectionWork,
  onTransfer: (Set<String>, String, Boolean) -> Unit,
) {
  var request by remember { mutableStateOf<TransferRequest?>(null) }
  val copyTitle = stringResource(R.string.qn_transfer_copy)
  val moveTitle = stringResource(R.string.qn_transfer_move)
  val working = work.busy
  if (working) {
    // Keep the delete and close targets in place while the editor is busy.
    val size = FluidFloatingCapsuleDefaults.ActionSize
    val label = stringResource(R.string.qn_working)
    Box(Modifier.size(size * 2 + FluidFloatingCapsuleDefaults.Spacing, size), contentAlignment = Alignment.Center) {
      FluidSpinner(Modifier.semantics {
        contentDescription = label
        liveRegion = LiveRegionMode.Polite
      })
    }
  } else {
    FluidCapsuleAction(FluidIcons.Layers, copyTitle, {
      if (!work.busy) request = TransferRequest(selected.toSet(), copy = true)
    }, grip = FluidPressGrip.YieldsToScroll)
    FluidCapsuleAction(FluidIcons.DriveFileMove, moveTitle, {
      if (!work.busy) request = TransferRequest(selected.toSet(), copy = false)
    }, grip = FluidPressGrip.YieldsToScroll)
  }
  val cancel = { request = null }
  FluidGlassModalPortal(
    item = request, onDismissRequest = cancel, presentation = FluidGlassModalPresentation.Sheet,
    paneTitle = if (request?.copy == true) copyTitle else moveTitle,
  ) { pending ->
    var destination by remember(pending) { mutableStateOf<String?>(null) }
    val sourceIndex = pages.indexOfFirst { it.id == sourceId }
    val index = pages.indexOfFirst { it.id == destination && it.id != sourceId }
    val confirm = when {
      index < 0 -> stringResource(if (pending.copy) R.string.qn_transfer_copy_action else R.string.qn_transfer_move_action)
      pending.copy -> stringResource(R.string.qn_transfer_copy_to, index + 1)
      else -> stringResource(R.string.qn_transfer_move_to, index + 1)
    }
    FluidSheetScaffold(
      title = if (pending.copy) copyTitle else moveTitle,
      modifier = Modifier.dismissPageSheetOnEscape(cancel),
      scrollable = false,
      actions = {
        FluidButton(confirm, {
          // The portal retains its content during dismissal. Consume this request only once.
          if (request === pending && !work.busy && sourceIndex >= 0 && index >= 0) {
            request = null
            onTransfer(pending.ids, pages[index].id, pending.copy)
          }
        }, enabled = !working && sourceIndex >= 0 && index >= 0, loading = working, fillWidth = true)
        FluidButton(stringResource(R.string.qn_cancel), cancel, style = FluidButtonStyle.Plain, fillWidth = true)
      },
    ) {
      PageRows(pages, rememberLazyListState(), selectedId = destination, excludeIndex = sourceIndex) {
        destination = pages[it].id
      }
    }
  }
}
