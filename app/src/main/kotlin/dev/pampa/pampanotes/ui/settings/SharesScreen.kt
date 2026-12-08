package dev.pampa.pampanotes.ui.settings

import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import dev.antigravity.fluidengine.security.LocalFluidAppLock
import dev.antigravity.fluidengine.ui.fluid.share.FluidShareItem
import dev.antigravity.fluidengine.ui.fluid.share.FluidShareSheet
import dev.pampa.pampanotes.security.LocalRecordingsLock
import dev.pampa.pampanotes.security.rememberShareSheetLockGuard
import dev.pampa.pampanotes.security.startExternalSafe
import dev.pampa.pampanotes.ui.common.ConfirmDestructive
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidContextAction
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidNotification
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationTone
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.LocalFluidNotificationHostState
import dev.antigravity.fluidengine.ui.theme.FluidEmptyState
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.ui.common.Formats
import dev.pampa.pampanotes.ui.common.LocalAppCoroutineScope
import dev.pampa.pampanotes.ui.nav.SettingsSection
import dev.pampa.pampanotes.ui.share.shareStatus
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/**
 * Condivisioni: i link che si sono dati in giro. Titolo, quando, quante volte e' stato aperto,
 * quanto audio tiene in cloud, e la revoca. E' l'unico posto dove si vede tutto insieme: dalla
 * nota si vede solo il suo link.
 */
@Composable
fun SharesSectionRoute(
  onBack: () -> Unit,
  viewModel: SharesViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val notifications = LocalFluidNotificationHostState.current
  val localScope = rememberCoroutineScope()
  val notifyScope = LocalAppCoroutineScope.current ?: localScope
  val copied = stringResource(R.string.share_copied)
  val copyLabel = stringResource(R.string.share_copy)
  val sendLabel = stringResource(R.string.share_send)
  val openLabel = stringResource(R.string.share_open)
  val revokeLabel = stringResource(R.string.share_revoke)
  var revoking by remember { mutableStateOf<String?>(null) }
  revoking?.let { shareId ->
    ConfirmDestructive(
      title = stringResource(R.string.share_revoke_title),
      message = stringResource(R.string.share_revoke_message),
      confirmLabel = revokeLabel,
      onConfirm = { viewModel.revoke(shareId) },
      onDismiss = { revoking = null },
    )
  }

  fun copy(url: String) {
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

  val appLock = LocalFluidAppLock.current
  val recordingsLock = LocalRecordingsLock.current
  var sharingItem by rememberSaveable(stateSaver = FluidShareItem.Saver) { mutableStateOf<FluidShareItem?>(null) }
  val shareLockGuard = rememberShareSheetLockGuard(sharingItem != null)

  fun send(title: String, url: String) {
    sharingItem = FluidShareItem.link(url = url, title = title.ifBlank { url })
      .copy(subject = title.ifBlank { null })
  }

  FluidShareSheet(
    item = sharingItem,
    onShared = shareLockGuard::onOutcome,
    onDismissRequest = { sharingItem = null },
  )

  fun open(url: String) {
    runCatching {
      startExternalSafe(
        context,
        Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        appLock,
        recordingsLock,
      )
    }
  }

  FluidScreen(
    title = SettingsSection.SHARES.label(),
    onBack = onBack,
    ambient = FluidAmbient(tone = FluidHeroTone.PrimaryToSecondary),
    isRefreshing = state.loading,
    onRefresh = if (state.configured) viewModel::load else null,
  ) {
    item { FluidSectionFootnote(text = stringResource(R.string.shares_intro)) }

    when {
      !state.configured -> item {
        FluidInlineMessage(
          title = stringResource(R.string.share_not_configured_title),
          message = stringResource(R.string.share_not_configured_detail),
          tone = FluidTone.Warning,
        )
      }

      !state.loading && state.shares.isEmpty() && state.error == null -> item {
        FluidEmptyState(
          title = stringResource(R.string.shares_empty_title),
          detail = stringResource(R.string.shares_empty_detail),
        )
      }

      state.shares.isNotEmpty() -> item {
        FluidListGroup {
          state.shares.forEachIndexed { index, share ->
            if (index > 0) FluidListDivider()
            FluidListRow(
              title = share.title,
              subtitle = shareStatus(share.opens, share.openedAt, share.audioBytes),
              eyebrow = stringResource(R.string.shares_created, Formats.relativeDate(share.createdAt)),
              onClick = { open(share.url) },
              contextActions = {
                listOf(
                  FluidContextAction(label = openLabel) { open(share.url) },
                  FluidContextAction(label = copyLabel) { copy(share.url) },
                  FluidContextAction(label = sendLabel) { send(share.title, share.url) },
                  FluidContextAction(label = revokeLabel, destructive = true) { revoking = share.shareId },
                )
              },
            )
          }
        }
      }
    }

    state.error?.let { error ->
      item { FluidInlineMessage(title = stringResource(R.string.share_error_title), message = error, tone = FluidTone.Danger) }
    }

    if (state.configured) {
      item {
        FluidButton(
          text = stringResource(R.string.shares_refresh),
          onClick = viewModel::load,
          style = FluidButtonStyle.Tinted,
          loading = state.loading,
          fillWidth = true,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    }
    item { FluidSectionFootnote(text = stringResource(R.string.shares_footnote)) }
  }
}
