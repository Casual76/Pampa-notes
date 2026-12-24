package dev.pampa.pampanotes.quaderno.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidConfirmationDialog
import dev.antigravity.fluidengine.ui.fluid.FluidContextAction
import dev.antigravity.fluidengine.ui.fluid.FluidSelectionMode
import dev.antigravity.fluidengine.ui.fluid.FluidSelectionState
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidButtonRole
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidToolbarPlacement
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidToolbarScope
import dev.antigravity.fluidengine.ui.fluid.toolbar.selection
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.quaderno.MAX_JOINED_NOTES
import dev.pampa.pampanotes.quaderno.MAX_SHARED_NOTES
import dev.pampa.pampanotes.core.quaderno.model.DocumentKind
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.ui.common.SelectionState
import dev.pampa.pampanotes.ui.common.rememberSelectionLabels

@Composable
internal fun librarySelectionToolbar(
  choice: SelectionState,
  ids: List<String>,
  chosen: List<NoteInfo>,
  inTrash: Boolean,
  canMove: Boolean,
  onMove: () -> Unit,
  onCover: (String) -> Unit,
  onExport: () -> Unit,
  onTranscribe: (() -> Unit)?,
  onAria: (() -> Unit)?,
  onManage: ((LibraryAction) -> Unit)?,
  onShare: ((String) -> Unit)? = null,
  onShareMany: ((List<String>) -> Unit)? = null,
  onJoin: ((List<String>) -> Unit)? = null,
  unsupportedIds: Set<String> = emptySet(),
  onBatchTags: (() -> Unit)? = null,
  onDetails: ((String) -> Unit)? = null,
  onRename: ((String) -> Unit)? = null,
): FluidToolbarScope.() -> Unit {
  val count = chosen.size
  val hasUnsupported = chosen.any { it.id in unsupportedIds || !DocumentKind.isSupported(it.kind) }
  val canAct = count > 0 && !hasUnsupported
  // Lo snapshot di un mese può essere completo senza comprendere l'intera vista.
  // La barra deve ancora offrire «Seleziona tutto», anche dopo l'arrivo di nuove note.
  val toolbarState = if (choice.engineState.isAllExcept && count < ids.size) {
    remember(chosen) { FluidSelectionState(FluidSelectionMode.Explicit(chosen.mapTo(linkedSetOf()) { it.id })) }
  } else choice.engineState
  val countLabel = pluralStringResource(R.plurals.qlibrary_selected, count, count)
  val labels = rememberSelectionLabels().copy(
    done = stringResource(R.string.qlibrary_cancel),
    none = countLabel,
    count = { countLabel },
  )
  val move = stringResource(R.string.qlibrary_move_notes)
  val trash = stringResource(R.string.qlibrary_trash)
  val restore = stringResource(R.string.qlibrary_restore)
  val cover = stringResource(R.string.qlibrary_cover)
  val more = stringResource(R.string.qlibrary_more)
  val export = stringResource(R.string.qlibrary_save_as)
  val share = stringResource(R.string.qn6_share)
  val details = stringResource(R.string.qlottoe_details_action)
  val rename = stringResource(R.string.qlottobw_rename)
  val batchTags = stringResource(R.string.qlottoe_batch_tags_action)
  val transcribe = stringResource(R.string.qn_transcribe_all)
  val aria = stringResource(R.string.qn_aria_open)
  val duplicate = stringResource(R.string.qlibrary_duplicate)
  val lock = chosen.any { !it.locked }
  val protection = chosen.count { it.locked != lock }.let { pluralStringResource(if (lock) R.plurals.qlottocb_lock else R.plurals.qlottocb_unlock, it) }
  val pin = chosen.any { !it.pinned }
  val favorite = stringResource(if (pin) R.string.qlibrary_pin else R.string.qlibrary_unpin)
  val join = stringResource(R.string.qlottobz_join)
  // The question is about these notes. If in the meantime others are chosen, it has no answer any more.
  var joining by rememberSaveable { mutableStateOf(emptyList<String>()) }
  val asked = chosen.map { it.id }
  LaunchedEffect(asked) { if (joining.isNotEmpty() && asked.isNotEmpty() && joining.toSet() != asked.toSet()) joining = emptyList() }
  if (onJoin != null && joining.isNotEmpty() && joining.toSet() == asked.toSet()) FluidAlert(
    onDismissRequest = { joining = emptyList() },
    title = pluralStringResource(R.plurals.qlottobz_question, count, count),
    message = stringResource(R.string.qlottobz_detail),
    actions = listOf(
      FluidAlertAction(label = labels.done, onClick = { joining = emptyList() }),
      FluidAlertAction(label = join, emphasis = FluidAlertAction.Emphasis.Preferred, onClick = {
        val notes = joining
        joining = emptyList()
        if (notes.isNotEmpty()) onJoin(notes)
      }),
    ),
  )
  var confirming by rememberSaveable { mutableStateOf(false) }
  val purge = stringResource(R.string.qnav_purge)
  if (onManage != null && inTrash) {
    FluidConfirmationDialog(
      visible = confirming && count > 0,
      onDismissRequest = { confirming = false },
      title = pluralStringResource(R.plurals.qnav_purge_detail, count, count),
      cancelLabel = labels.done,
      actions = listOf(FluidAlertAction(
        label = purge,
        emphasis = FluidAlertAction.Emphasis.Destructive,
        onClick = { onManage(LibraryAction.Purge) },
      )),
    )
  }
  if (onManage != null && !inTrash) {
    FluidConfirmationDialog(
      visible = confirming && count > 0,
      onDismissRequest = { confirming = false },
      title = pluralStringResource(R.plurals.qlibrary_trash_question, count, count),
      cancelLabel = labels.done,
      actions = listOf(FluidAlertAction(
        label = stringResource(R.string.qlibrary_confirm_trash),
        emphasis = FluidAlertAction.Emphasis.Destructive,
        onClick = { onManage(LibraryAction.Trash) },
      )),
    )
  }
  return {
    selection(
      state = toolbarState,
      count = count,
      onSelectAll = if (ids.isEmpty()) null else ({ choice.selectAll(ids) }),
      onDone = choice::exit,
      labels = labels,
    ) {
      if (inTrash && onManage != null) {
        button("restore", FluidIcons.RestoreFromTrash, restore, caption = restore,
          enabled = canAct, onClick = { onManage(LibraryAction.Restore) })
        button("purge", FluidIcons.DeleteForever, purge, caption = purge, role = FluidButtonRole.Destructive,
          placement = FluidToolbarPlacement.BottomBar, enabled = canAct, onClick = { confirming = true })
      } else if (!inTrash) {
        if (onAria != null) {
          button("aria", FluidIcons.AutoAwesome, aria, caption = aria, enabled = canAct, onClick = onAria)
        }
        if (onManage != null) {
          button("move-notes", FluidIcons.DriveFileMove, move, caption = move,
            enabled = canMove && canAct, onClick = onMove)
          button("trash", FluidIcons.Delete, trash, caption = trash, role = FluidButtonRole.Destructive,
            placement = FluidToolbarPlacement.BottomBar, enabled = canAct, onClick = { confirming = true })
        }
        if (count == 1 && !chosen.single().locked && !hasUnsupported) {
          button("cover", FluidIcons.PhotoAlbum, cover, onClick = { onCover(chosen.single().id) })
        }
        action("more", FluidIcons.MoreHoriz, more) {
          buildList {
            if (count == 1 && !chosen.single().locked && !hasUnsupported && onRename != null) {
              add(FluidContextAction(rename, icon = FluidIcons.Edit) { onRename(chosen.single().id) })
            }
            if (count == 1 && !chosen.single().locked && !hasUnsupported && onShare != null) {
              add(FluidContextAction(share, icon = FluidIcons.Share) { onShare(chosen.single().id) })
            }
            if (count in 2..MAX_SHARED_NOTES && chosen.none { it.locked } && !hasUnsupported && onShareMany != null) {
              add(FluidContextAction(share, icon = FluidIcons.Share) { onShareMany(chosen.map { it.id }) })
            }
            if (count in 2..MAX_JOINED_NOTES && chosen.none { it.locked } && !hasUnsupported && onJoin != null) {
              add(FluidContextAction(join, icon = FluidIcons.Layers) { joining = chosen.map { it.id } })
            }
            if (count == 1 && !hasUnsupported && onDetails != null) {
              add(FluidContextAction(details, icon = FluidIcons.Info) { onDetails(chosen.single().id) })
            }
            if (onBatchTags != null && !hasUnsupported && chosen.any { !it.locked }) {
              add(FluidContextAction(batchTags, icon = FluidIcons.Label, onClick = onBatchTags))
            }
            add(FluidContextAction(export, icon = FluidIcons.Save, enabled = canAct, onClick = onExport))
            if (onTranscribe != null && !hasUnsupported) {
              add(FluidContextAction(transcribe, icon = FluidIcons.GraphicEq, onClick = onTranscribe))
            }
            if (onManage != null) {
              add(FluidContextAction(duplicate, icon = FluidIcons.ContentCopy, enabled = canAct) {
                onManage(LibraryAction.Duplicate)
              })
              add(FluidContextAction(favorite, icon = if (pin) FluidIcons.Star else FluidIcons.Filled.Star, enabled = canAct) {
                onManage(LibraryAction.Pin(pin))
              })
              if (!hasUnsupported) add(FluidContextAction(protection, icon = if (lock) FluidIcons.Lock else FluidIcons.LockOpen, enabled = canAct) {
                onManage(LibraryAction.Protect(lock))
              })
            }
          }
        }
      }
    }
  }
}
