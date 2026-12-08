package dev.pampa.pampanotes.ui.aria

import android.content.Context
import android.content.Intent
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistClient
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistConsentAnswer
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistConsentState
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistEntry
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistError
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistPage
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistProgress
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistReceipt
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistRequest
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistStatus
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistTask
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistTexts
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaNote
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaNoteKind
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaRequest
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaTurn
import dev.antigravity.fluidengine.aiui.aria.fluidAskAriaState
import dev.antigravity.fluidengine.foundation.FluidLanguage
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Adattatore leggero su `AiAssistClient` per consentire test JVM/Robolectric deterministici
 * senza richiedere un processo PampAI installato.
 *
 * Scelta esplicita D-07: usa solo `AllScopes` (testo + `AiAssistPage`), nessun `ScopeFile`.
 */
interface AskAriaClientBridge {
  suspend fun check(): AiAssistStatus
  fun ask(request: AiAssistRequest): Flow<AiAssistProgress>
  fun consentIntent(page: Boolean): Intent?
  fun installIntent(): Intent?
  fun openIntent(): Intent?
  fun openChatIntent(chatId: String): Intent?
}

@Singleton
class AndroidAskAriaClientBridge @Inject constructor(
  @ApplicationContext context: Context,
) : AskAriaClientBridge {
  private val client = AiAssistClient(context)

  override suspend fun check(): AiAssistStatus = client.check()
  override fun ask(request: AiAssistRequest): Flow<AiAssistProgress> = client.ask(request)
  override fun consentIntent(page: Boolean): Intent? = client.consentIntent(page = page, file = false)
  override fun installIntent(): Intent? = client.installIntent()
  override fun openIntent(): Intent? = client.openIntent()
  override fun openChatIntent(chatId: String): Intent? = client.openChatIntent(chatId)
}

/** Richiesta di consenso pendente da aprire con `StartActivityForResult` verso PampAI. */
data class PendingAriaConsent(
  val request: FluidAskAriaRequest,
  val page: AiAssistPage?,
  val language: String,
  val needsPage: Boolean,
  val intent: Intent,
)

/**
 * Sessione di «Chiedi ad Aria» tenuta nel ViewModel (sopravvive a rotazioni e cambi tema, come da
 * `ai-ui-chiedi-ad-aria.md`). Ogni schermata (`NoteViewModel`, `SessionViewModel`) tiene la sua.
 */
class AskAriaSession(
  private val client: AskAriaClientBridge,
  private val scope: CoroutineScope,
) {
  private val _status = MutableStateFlow<AiAssistStatus?>(null)
  val status: StateFlow<AiAssistStatus?> = _status.asStateFlow()

  private val _turn = MutableStateFlow<FluidAskAriaTurn?>(null)
  val turn: StateFlow<FluidAskAriaTurn?> = _turn.asStateFlow()

  /** Segnale one-shot per aprire il foglio di consenso di PampAI: consumato con [markConsentLaunched]. */
  private val _pendingConsent = MutableStateFlow<PendingAriaConsent?>(null)
  val pendingConsent: StateFlow<PendingAriaConsent?> = _pendingConsent.asStateFlow()

  /** Contesto trattenuto finche' il foglio di consenso e' aperto: impedisce doppi lanci su ricreazione. */
  private var awaitingConsent: PendingAriaConsent? = null

  private val _releasedRequestId = MutableStateFlow<String?>(null)
  val releasedRequestId: StateFlow<String?> = _releasedRequestId.asStateFlow()

  private val _lastChatId = MutableStateFlow<String?>(null)
  val lastChatId: StateFlow<String?> = _lastChatId.asStateFlow()

  private var activeJob: Job? = null
  private var lastRequest: FluidAskAriaRequest? = null
  private var lastPage: AiAssistPage? = null
  private var lastLanguage: String = FluidLanguage.current.tag

  fun refreshStatus() {
    scope.launch {
      _status.value = runCatching { client.check() }.getOrElse {
        if (it is CancellationException) throw it
        null
      }
    }
  }

  fun ask(request: FluidAskAriaRequest, page: AiAssistPage?, language: String) {
    lastRequest = request
    lastPage = page
    lastLanguage = language
    _releasedRequestId.value = null
    _lastChatId.value = null
    activeJob?.cancel()
    activeJob = scope.launch {
      // Controllo rapido se lo stato non e' ancora noto: evita errori evitabili al primo tocco.
      val currentStatus = _status.value ?: runCatching { client.check() }.getOrNull()?.also { _status.value = it }
      if (currentStatus != null && !AiAssistEntry.of(currentStatus, language).enabled) {
        _releasedRequestId.value = request.id
        return@launch
      }
      val assistRequest = AiAssistRequest(
        task = AiAssistTask.answer(request.text),
        page = page,
        tools = AiAssistRequest.ToolsCaller,
        language = language,
      )
      try {
        client.ask(assistRequest).collect { progress ->
          val err = progress.error
          if (err?.code == AiAssistError.ConsentRequired) {
            if (awaitingConsent != null) return@collect
            val wantsPage = page != null && (AiAssistError.NeedsPage in err.needs || currentStatus?.pageConsent != AiAssistConsentState.Allowed)
            val intent = client.consentIntent(page = wantsPage)
            if (intent != null) {
              // Non rilasciamo ancora `request.id`: se il consenso riesce ripartiamo con lo stesso
              // identificatore (niente testo duplicato nel campo); se viene negato o annullato,
              // `onConsentResult` rilascia `request.id` riportando il testo nel campo.
              val pending = PendingAriaConsent(
                request = request,
                page = page,
                language = language,
                needsPage = wantsPage,
                intent = intent,
              )
              awaitingConsent = pending
              _pendingConsent.value = pending
              return@collect
            }
            _releasedRequestId.value = request.id
          }
          progress.chatId?.let { _lastChatId.value = it }
          _turn.value = progress.toAskAriaTurn(request, language)
        }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Throwable) {
        _turn.value = FluidAskAriaTurn(
          id = request.id,
          question = request.text,
          state = fluidAskAriaState(finished = true, failed = true, hasText = false, thinking = false),
          error = AiAssistTexts.message(AiAssistError(AiAssistError.Failed), language),
          retryable = true,
        )
      }
    }
  }

  /** Chiamato subito prima di `consentLauncher.launch(...)`: evita un secondo lancio dopo una ricreazione. */
  fun markConsentLaunched() {
    _pendingConsent.value = null
  }

  fun onConsentResult(answer: AiAssistConsentAnswer?) {
    val pending = awaitingConsent ?: _pendingConsent.value
    awaitingConsent = null
    _pendingConsent.value = null
    refreshStatus()
    if (pending == null) return
    if (answer == null || answer.app != AiAssistConsentState.Allowed) {
      _releasedRequestId.value = pending.request.id
      return
    }
    val allowedPage = if (answer.page == AiAssistConsentState.Allowed) pending.page else null
    ask(
      request = pending.request,
      page = allowedPage,
      language = pending.language,
    )
  }

  fun consumeReleasedRequest() {
    _releasedRequestId.value = null
  }

  fun retry() {
    val req = lastRequest ?: return
    ask(
      request = FluidAskAriaRequest(id = java.util.UUID.randomUUID().toString(), text = req.text),
      page = lastPage,
      language = lastLanguage,
    )
  }

  fun stop() {
    activeJob?.cancel()
    activeJob = null
    awaitingConsent?.let { _releasedRequestId.value = it.request.id }
    awaitingConsent = null
    _pendingConsent.value = null
    val current = _turn.value
    if (current != null && !current.finished) {
      _turn.value = current.copy(
        state = fluidAskAriaState(
          finished = true,
          failed = false,
          hasText = current.answer.isNotBlank(),
          thinking = false,
        ),
        status = null,
      )
    }
  }

  fun clear() {
    activeJob?.cancel()
    activeJob = null
    _turn.value = null
    _lastChatId.value = null
    awaitingConsent = null
    _pendingConsent.value = null
  }

  fun installIntent(): Intent? = client.installIntent()
  fun openIntent(): Intent? = client.openIntent()
  fun openChatIntent(chatId: String): Intent? = client.openChatIntent(chatId)
}

/** Traduce un [AiAssistProgress] nel valore immutabile di `FluidAskAria` (`ai-ui-chiedi-ad-aria.md`). */
fun AiAssistProgress.toAskAriaTurn(
  request: FluidAskAriaRequest,
  language: String = FluidLanguage.current.tag,
): FluidAskAriaTurn = FluidAskAriaTurn(
  id = request.id,
  question = request.text,
  state = fluidAskAriaState(
    finished = finished,
    failed = error != null,
    hasText = text.isNotEmpty(),
    thinking = status?.thinking != false,
  ),
  status = status?.line,
  answer = text,
  steps = steps,
  workMillis = workMillis,
  notes = receipts.map { receipt ->
    FluidAskAriaNote(
      text = receipt.line,
      kind = when (receipt.outcome) {
        AiAssistReceipt.OutcomeUncertain -> FluidAskAriaNoteKind.Uncertain
        AiAssistReceipt.OutcomeFailed -> FluidAskAriaNoteKind.Failed
        else -> FluidAskAriaNoteKind.Done
      },
    )
  },
  error = error?.message(language),
  retryable = retryable,
)

/**
 * Costruisce una `AiAssistPage` compatta (entro i 2.400 caratteri del protocollo, solo `AllScopes`,
 * nessun `ScopeFile` per D-07) per una nota o una trascrizione.
 */
object PampaAriaPages {
  fun forNote(
    noteId: String,
    title: String,
    folderPath: String,
    body: String,
    sessionCount: Int,
    sourceCount: Int,
  ): AiAssistPage {
    val lines = buildList {
      if (folderPath.isNotBlank()) add(folderPath)
      val meta = buildList {
        if (sessionCount > 0) add("$sessionCount audio")
        if (sourceCount > 0) add("$sourceCount allegati")
      }.joinToString(" · ")
      if (meta.isNotEmpty()) add(meta)
    }
    val excerpt = body.trim().takeIf { it.isNotEmpty() }?.take(AiAssistPage.MaxSelectionChars)
    return AiAssistPage(
      title = title.ifBlank { "Nota" },
      lines = lines,
      selection = excerpt,
      kind = "nota",
      address = "pampanotes://note/$noteId",
    )
  }

  fun forSession(
    sessionId: String,
    title: String,
    noteTitle: String?,
    folderPath: String?,
    transcriptText: String?,
    wordCount: Int?,
  ): AiAssistPage {
    val lines = buildList {
      noteTitle?.takeIf { it.isNotBlank() }?.let(::add)
      folderPath?.takeIf { it.isNotBlank() }?.let(::add)
      wordCount?.takeIf { it > 0 }?.let { add("$it parole") }
    }
    val excerpt = transcriptText?.trim()?.takeIf { it.isNotEmpty() }?.take(AiAssistPage.MaxSelectionChars)
    return AiAssistPage(
      title = title.ifBlank { noteTitle?.takeIf { it.isNotBlank() } ?: "Registrazione" },
      lines = lines,
      selection = excerpt,
      kind = "trascrizione",
      address = "pampanotes://session/$sessionId",
    )
  }
}
