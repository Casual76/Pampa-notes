package dev.pampa.pampanotes.ui.aria

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.result.contract.ActivityResultContracts
import dev.antigravity.fluidengine.security.LocalFluidAppLock
import dev.pampa.pampanotes.security.LocalRecordingsLock
import dev.pampa.pampanotes.security.rememberAppLockSafeLauncher
import dev.pampa.pampanotes.security.startExternalSafe
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistConsent
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistEntry
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistPage
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistStatus
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistTexts
import dev.antigravity.fluidengine.aiui.aria.FluidAskAria
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaState
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaStrings
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaUnavailable
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSheet
import dev.antigravity.fluidengine.ui.fluid.FluidNotification
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationTone
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSheetDetent
import dev.antigravity.fluidengine.ui.fluid.FluidSheetScaffold
import dev.antigravity.fluidengine.ui.fluid.FluidToggleRow
import dev.antigravity.fluidengine.ui.fluid.GlassBackdropState
import dev.antigravity.fluidengine.ui.fluid.LocalFluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.fluidLanguage
import dev.antigravity.fluidengine.ui.theme.FluidCard
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.pampa.pampanotes.R
import kotlinx.coroutines.launch

/**
 * Costruisce [FluidAskAriaUnavailable] a partire da [AiAssistStatus], rispettando F9.11:
 * **Aria** e' l'assistente, **PampAI** e' l'app da installare/aggiornare/aprire.
 */
@Composable
fun rememberAriaUnavailable(
  status: AiAssistStatus?,
  session: AskAriaSession,
): FluidAskAriaUnavailable? {
  val context = LocalContext.current
  val appLock = LocalFluidAppLock.current
  val recordingsLock = LocalRecordingsLock.current
  val lang = fluidLanguage().tag
  val notifications = LocalFluidNotificationHostState.current
  val scope = rememberCoroutineScope()
  val fallbackNote = stringResource(R.string.aria_unavailable_fallback)

  if (status == null) return null
  val entry = AiAssistEntry.of(status, lang)
  if (entry.enabled) return null

  return FluidAskAriaUnavailable(
    note = entry.note ?: fallbackNote,
    actionLabel = entry.actionLabel,
    onAction = entry.action?.let { action ->
      {
        val intent = when (action) {
          AiAssistEntry.ActionInstall, AiAssistEntry.ActionUpdate -> session.installIntent()
          AiAssistEntry.ActionOpen -> session.openIntent()
          else -> null
        }
        if (intent != null) {
          runCatching { startExternalSafe(context, intent, appLock, recordingsLock) }
        } else if (action == AiAssistEntry.ActionInstall || action == AiAssistEntry.ActionUpdate) {
          scope.launch {
            notifications?.show(
              FluidNotification(
                id = "aria-install-hint",
                title = "",
                message = AiAssistTexts.installHint(lang),
                tone = FluidNotificationTone.Info,
              ),
            )
          }
        }
      }
    },
  )
}

/**
 * Monta la superficie [FluidAskAria] nello slot `overlay` di [dev.antigravity.fluidengine.ui.fluid.FluidScreen],
 * gestendo consenso `StartActivityForResult`, copia negli appunti e foglio «Cosa vede Aria».
 *
 * Wave C · [pageAt], se c'e', compone la pagina **nel momento** in cui si manda la domanda o si apre «Cosa vede Aria»
 * (la sessione: il minuto in ascolto adesso, senza ricomporre la schermata a ogni battito del lettore); altrimenti vale
 * [page].
 */
@Composable
fun BoxScope.PampaAskAriaOverlay(
  state: FluidAskAriaState,
  session: AskAriaSession,
  backdrop: GlassBackdropState,
  page: AiAssistPage?,
  suggestions: List<String>,
  pageAt: (() -> AiAssistPage?)? = null,
) {
  val context = LocalContext.current
  val language = fluidLanguage()
  val strings = FluidAskAriaStrings.of(language)
  val turn by session.turn.collectAsStateWithLifecycle()
  val pendingConsent by session.pendingConsent.collectAsStateWithLifecycle()
  val releasedId by session.releasedRequestId.collectAsStateWithLifecycle()
  val lastChatId by session.lastChatId.collectAsStateWithLifecycle()
  val notifications = LocalFluidNotificationHostState.current
  val scope = rememberCoroutineScope()
  val copiedText = stringResource(R.string.aria_answer_copied)

  var withPage by rememberSaveable { mutableStateOf(true) }
  // La pagina mostrata in «Cosa vede Aria»: la fotografia presa all'apertura del foglio.
  var shownPage by remember { mutableStateOf<AiAssistPage?>(null) }
  val latestPage by rememberUpdatedState(page)
  val latestPageAt by rememberUpdatedState(pageAt)
  val currentPage: () -> AiAssistPage? = { latestPageAt?.invoke() ?: latestPage }
  val hasPage = page != null || pageAt != null

  val consentLauncher = rememberAppLockSafeLauncher(ActivityResultContracts.StartActivityForResult()) { result ->
    session.onConsentResult(AiAssistConsent.resultOf(result.resultCode, result.data))
  }
  val chatLauncher = rememberAppLockSafeLauncher(ActivityResultContracts.StartActivityForResult()) { _ -> }

  LaunchedEffect(releasedId) {
    val id = releasedId ?: return@LaunchedEffect
    state.release(id)
    session.consumeReleasedRequest()
  }

  LaunchedEffect(pendingConsent) {
    val consent = pendingConsent ?: return@LaunchedEffect
    session.markConsentLaunched()
    runCatching { consentLauncher.launch(consent.intent) }.onFailure {
      session.onConsentResult(null)
    }
  }

  FluidAskAria(
    state = state,
    turn = turn,
    backdrop = backdrop,
    strings = strings,
    onSend = { request ->
      session.ask(
        request = request,
        page = if (withPage) currentPage() else null,
        language = language.tag,
      )
    },
    onStop = session::stop,
    onRetry = if (turn?.retryable == true) session::retry else null,
    onClose = session::clear,
    onNewChat = session::clear,
    suggestions = suggestions,
    onAdd = if (hasPage) ({ shownPage = currentPage() }) else null,
    onCopy = {
      val answer = turn?.answer?.takeIf { it.isNotBlank() } ?: return@FluidAskAria
      val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
      clipboard?.setPrimaryClip(ClipData.newPlainText(strings.ask, answer))
      scope.launch {
        notifications?.show(
          FluidNotification(
            id = "aria-copied",
            title = "",
            message = copiedText,
            tone = FluidNotificationTone.Success,
          ),
        )
      }
    },
    onContinue = lastChatId?.let { chatId ->
      session.openChatIntent(chatId)?.let { intent ->
        { runCatching { chatLauncher.launch(intent) } }
      }
    },
  )

  WhatAriaSeesSheet(
    page = shownPage,
    withPage = withPage,
    onWithPageChange = { withPage = it },
    onDismiss = { shownPage = null },
  )
}

@Composable
private fun WhatAriaSeesSheet(
  page: AiAssistPage?,
  withPage: Boolean,
  onWithPageChange: (Boolean) -> Unit,
  onDismiss: () -> Unit,
) {
  val title = stringResource(R.string.aria_page_sheet_title)
  val doneLabel = stringResource(R.string.action_done)
  FluidGlassSheet(
    item = page,
    onDismissRequest = onDismiss,
    detents = remember { setOf(FluidSheetDetent.Medium, FluidSheetDetent.Large) },
    paneTitle = title,
  ) { shown ->
    FluidSheetScaffold(
      title = title,
      actions = {
        FluidButton(
          text = doneLabel,
          onClick = onDismiss,
          style = FluidButtonStyle.Tinted,
          fillWidth = true,
        )
      },
    ) {
      Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FluidListGroup {
          FluidToggleRow(
            title = stringResource(R.string.aria_page_include_title),
            subtitle = stringResource(R.string.aria_page_include_detail, shown.length, AiAssistPage.MaxTotalChars),
            checked = withPage,
            onCheckedChange = onWithPageChange,
          )
        }
        if (withPage) {
          FluidCard(modifier = Modifier.fillMaxWidth()) {
            Text(
              text = shown.preview(),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
        FluidSectionFootnote(text = stringResource(R.string.aria_page_footnote))
      }
    }
  }
}
