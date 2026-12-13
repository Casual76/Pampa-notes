package dev.pampa.pampanotes.quaderno.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences

/**
 * N3 · Le tre conferme del riordino: eliminare una cartella (conta quello che va nel cestino), ripristinarne una dal
 * cestino, svuotare il cestino. Ognuna si chiude prima di agire, così un doppio tocco non la ripete.
 */
@Composable
internal fun LibraryHousekeepingDialogs(
  raw: LibraryPreferences,
  collection: LibraryNotes,
  names: Map<String, String>,
  deleting: String?,
  onDismissDelete: () -> Unit,
  onDelete: (String) -> Unit,
  restoring: String?,
  onDismissRestore: () -> Unit,
  onRestore: (String) -> Unit,
  /** Quante note e quante cartelle eliminate se ne andrebbero: le stesse che il cestino mostra. */
  emptying: Pair<Int, Int>?,
  onDismissEmpty: () -> Unit,
  onEmpty: () -> Unit,
) {
  val cancel = stringResource(R.string.qlibrary_cancel)
  when {
    deleting != null -> {
      val (notes, subfolders) = remember(raw, collection, deleting) {
        val scope = raw.subtree(deleting)
        collection.active.count { it.folderId in scope } to scope.size - 1
      }
      val message = buildList {
        add(pluralStringResource(R.plurals.qnav_delete_folder_notes, notes, notes))
        if (subfolders > 0) add(pluralStringResource(R.plurals.qnav_delete_folder_subfolders, subfolders, subfolders))
        add(stringResource(R.string.qnav_delete_folder_rule))
      }.joinToString(" ")
      FluidAlert(
        onDismissRequest = onDismissDelete,
        title = stringResource(R.string.qnav_delete_folder_title, names[deleting].orEmpty()),
        message = message,
        actions = listOf(
          FluidAlertAction(cancel, onDismissDelete),
          FluidAlertAction(stringResource(R.string.qnav_delete_folder), { onDelete(deleting) },
            FluidAlertAction.Emphasis.Destructive),
        ),
      )
    }
    restoring != null -> FluidAlert(
      onDismissRequest = onDismissRestore,
      title = stringResource(R.string.qnav_restore_folder_title, names[restoring].orEmpty()),
      message = stringResource(R.string.qnav_restore_folder_detail),
      actions = listOf(
        FluidAlertAction(cancel, onDismissRestore),
        FluidAlertAction(stringResource(R.string.qlibrary_restore), { onRestore(restoring) },
          FluidAlertAction.Emphasis.Preferred),
      ),
    )
    emptying != null -> FluidAlert(
      onDismissRequest = onDismissEmpty,
      title = stringResource(R.string.qnav_empty_trash_title),
      message = buildList {
        val (notes, folders) = emptying
        if (notes > 0 || folders == 0) add(pluralStringResource(R.plurals.qnav_purge_notes, notes, notes))
        if (folders > 0) add(pluralStringResource(R.plurals.qnav_purge_folders, folders, folders))
        add(stringResource(R.string.qnav_purge_final))
      }.joinToString(" "),
      actions = listOf(
        FluidAlertAction(cancel, onDismissEmpty),
        FluidAlertAction(stringResource(R.string.qnav_empty_trash), onEmpty, FluidAlertAction.Emphasis.Destructive),
      ),
    )
  }
}
