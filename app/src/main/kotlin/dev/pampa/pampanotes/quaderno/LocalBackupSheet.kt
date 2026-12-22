package dev.pampa.pampanotes.quaderno

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.Check
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Folder
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidStatusBadge
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.backup.BackupCatalog
import java.text.DateFormat
import java.util.Date
import java.util.UUID

internal enum class LocalBackupAction { CREATE, VERIFY, RESTORE }

/**
 * Q9c + Lotto F (`SYNC.md`, T20) · Foglio Impostazioni per backup locale cifrato via SAF:
 * - Mostra la cartella SAF persistita con azioni «Cambia cartella» / «Dimentica cartella».
 * - Elenca tutte le generazioni (`BackupCatalog.versions`) con data, conteggi note e badge D54 per scegliere
 *   quale generazione verificare o ripristinare.
 * - La frase segreta vive solo in memoria (`LocalSaveableStateRegistry provides null`) e viene azzerata in
 *   `LaunchedEffect(visible)` e su chiusura/scrim.
 */
@Composable
internal fun LocalBackupSheet(
  visible: Boolean,
  lastVerifiedLabel: String?,
  busy: Boolean,
  onRunAction: (LocalBackupAction, CharArray) -> Unit,
  onDismiss: () -> Unit,
  folderLabel: String? = null,
  catalog: BackupCatalog? = null,
  selectedGenerationId: UUID? = null,
  onSelectGeneration: ((UUID) -> Unit)? = null,
  onListGenerations: ((CharArray) -> Unit)? = null,
  onChangeFolder: (() -> Unit)? = null,
  onForgetFolder: (() -> Unit)? = null,
) {
  val title = stringResource(R.string.qlottob_backup_title)
  var passphrase by remember { mutableStateOf("") }
  var showError by remember { mutableStateOf(false) }

  LaunchedEffect(visible) {
    if (!visible) {
      passphrase = ""
      showError = false
    }
  }

  fun dismissClean() {
    passphrase = ""
    showError = false
    onDismiss()
  }

  FluidGlassSheet(
    visible = visible,
    onDismissRequest = ::dismissClean,
    paneTitle = title,
  ) {
    val locale = fluidFormatLocale()
    val dateFormat = remember(locale) { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale) }

    fun submit(action: LocalBackupAction) {
      if (passphrase.length < 6) {
        showError = true
        return
      }
      showError = false
      val chars = passphrase.toCharArray()
      passphrase = ""
      onRunAction(action, chars)
    }

    fun requestList() {
      if (passphrase.length < 6) {
        showError = true
        return
      }
      showError = false
      onListGenerations?.invoke(passphrase.toCharArray())
    }

    FluidSheetScaffold(
      title = title,
      message = stringResource(R.string.qlottob_backup_subtitle),
      actions = {
        FluidButton(
          text = stringResource(R.string.qn_cancel),
          onClick = ::dismissClean,
          style = FluidButtonStyle.Plain,
          fillWidth = true,
        )
      },
    ) {
      if (folderLabel != null || onChangeFolder != null || onForgetFolder != null) {
        FluidListGroup {
          FluidListRow(
            title = stringResource(R.string.qlottof_backup_folder_title),
            subtitle = folderLabel?.takeIf { it.isNotBlank() } ?: stringResource(R.string.qlottof_backup_folder_fallback),
            leading = { Icon(FluidIcons.Folder, contentDescription = null) },
            disclosure = false,
          )
        }
        if (onChangeFolder != null || onForgetFolder != null) {
          @OptIn(ExperimentalLayoutApi::class)
          FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
            verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing / 2),
          ) {
            if (onChangeFolder != null) {
              FluidButton(
                text = stringResource(R.string.qlottof_backup_change_folder),
                onClick = {
                  passphrase = ""
                  onChangeFolder()
                },
                enabled = !busy,
                style = FluidButtonStyle.Plain,
                grip = FluidPressGrip.YieldsToScroll,
                modifier = Modifier.testTag("qbackup:change-folder"),
              )
            }
            if (onForgetFolder != null) {
              FluidButton(
                text = stringResource(R.string.qlottof_backup_forget_folder),
                onClick = {
                  passphrase = ""
                  onForgetFolder()
                },
                enabled = !busy,
                style = FluidButtonStyle.Plain,
                grip = FluidPressGrip.YieldsToScroll,
                modifier = Modifier.testTag("qbackup:forget-folder"),
              )
            }
          }
        }
      }
      if (!lastVerifiedLabel.isNullOrBlank()) {
        FluidInlineMessage(
          message = stringResource(R.string.qlottob_backup_last_ok, lastVerifiedLabel),
          tone = FluidTone.Success,
        )
      }
      Text(
        text = stringResource(R.string.qlottob_backup_passphrase_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
        FluidTextField(
          value = passphrase,
          onValueChange = {
            passphrase = it
            if (showError && it.length >= 6) showError = false
          },
          label = stringResource(R.string.qlottob_backup_passphrase),
          keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password,
            autoCorrectEnabled = false,
          ),
          singleLine = true,
          secret = true,
          modifier = Modifier.fillMaxWidth().testTag("qbackup:passphrase"),
        )
      }
      if (showError) {
        FluidInlineMessage(
          message = stringResource(R.string.qlottob_backup_passphrase_short),
          tone = FluidTone.Danger,
          modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        )
      }
      if (onListGenerations != null) {
        FluidButton(
          text = stringResource(R.string.qlottof_backup_list_generations),
          onClick = ::requestList,
          enabled = !busy,
          style = FluidButtonStyle.Plain,
          fillWidth = true,
          grip = FluidPressGrip.YieldsToScroll,
          modifier = Modifier.testTag("qbackup:list-generations"),
        )
      }
      if (catalog != null) {
        val versions = catalog.versions
        Text(
          text = stringResource(R.string.qlottof_backup_generations_title, versions.size),
          style = MaterialTheme.typography.titleSmall,
          modifier = Modifier.semantics { heading() },
        )
        if (versions.isEmpty()) {
          Text(
            text = stringResource(R.string.qlottof_backup_generations_empty),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        } else {
          if (catalog.unreadable > 0) {
            FluidInlineMessage(
              message = stringResource(R.string.qlottof_backup_generations_unreadable, catalog.unreadable),
              tone = FluidTone.Warning,
            )
          }
          val activeId = selectedGenerationId ?: versions.first().id
          FluidListGroup {
            versions.forEachIndexed { idx, version ->
              if (idx > 0) FluidListDivider()
              val isSelected = version.id == activeId
              val hasD54 = version.needsProtection || version.lockedNotes > 0
              val d54Label = if (version.lockedNotes > 0) {
                pluralStringResource(R.plurals.qlottobi_backup_locked, version.lockedNotes, version.lockedNotes)
              } else {
                stringResource(R.string.qlottobi_backup_protected)
              }
              FluidListRow(
                title = dateFormat.format(Date(version.createdAt)),
                subtitle = pluralStringResource(
                  R.plurals.qlottof_backup_generation_detail,
                  version.notes,
                  version.notes,
                  version.written,
                  version.reused,
                ),
                selected = isSelected,
                leading = if (isSelected) ({ Icon(FluidIcons.Check, contentDescription = null) }) else null,
                badge = if (hasD54) ({
                  FluidStatusBadge(
                    label = d54Label,
                    tone = FluidTone.Warning,
                  )
                }) else null,
                disclosure = false,
                onClick = if (onSelectGeneration != null) ({ onSelectGeneration(version.id) }) else null,
                modifier = Modifier.testTag("qbackup:gen:${version.id}"),
              )
            }
          }
          versions.firstOrNull { it.id == activeId }?.let { chosen ->
            Text(
              text = stringResource(R.string.qlottof_backup_target_selected, dateFormat.format(Date(chosen.createdAt))),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.primary,
            )
          }
        }
      }
      FluidButton(
        text = stringResource(R.string.qlottob_backup_create),
        onClick = { submit(LocalBackupAction.CREATE) },
        enabled = !busy,
        fillWidth = true,
        grip = FluidPressGrip.YieldsToScroll,
        modifier = Modifier.testTag("qbackup:create"),
      )
      FluidButton(
        text = stringResource(R.string.qlottob_backup_verify),
        onClick = { submit(LocalBackupAction.VERIFY) },
        enabled = !busy,
        style = FluidButtonStyle.Tinted,
        fillWidth = true,
        grip = FluidPressGrip.YieldsToScroll,
        modifier = Modifier.testTag("qbackup:verify"),
      )
      FluidButton(
        text = stringResource(R.string.qlottob_backup_restore),
        onClick = { submit(LocalBackupAction.RESTORE) },
        enabled = !busy,
        style = FluidButtonStyle.Destructive,
        fillWidth = true,
        grip = FluidPressGrip.YieldsToScroll,
        modifier = Modifier.testTag("qbackup:restore"),
      )
    }
  }
}
