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
import dev.pampa.pampanotes.ui.share.PampaLinks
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
 * Wave C · Le pagine che Aria vede (`AiAssistPage`, `assistente-vede-la-pagina`): **le righe sono cio' che e' in vista**,
 * **la selezione e' solo quella vera**. Prima ogni nota e ogni trascrizione passavano i primi 2.000 caratteri del testo
 * come `selection`, cioe' come se l'utente li avesse scelti: Aria rispondeva sull'inizio della nota anche a chi ne stava
 * leggendo la fine.
 *
 * - [forNote]: cartella, quanti audio e allegati, la sezione in vista (dallo scorrimento: [AriaVisibleText]) o, nelle
 *   schede Audio e Fonti, le righe in vista; `selection` solo col testo scelto con «Chiedi ad Aria» dal menu della
 *   selezione ([AriaSelectionCapture]); `address` = `pampanotes://note/<id>`.
 * - [forSession]: il momento in ascolto (`positionMs`) e il paragrafo che lo contiene (o quello in vista), il capitolo;
 *   `address` = `pampanotes://session/<id>?at=<ms>` oltre l'inizio.
 * - [forFolder]: la materia, i numeri, i titoli delle note recenti; **null** per una cartella di Registrazioni bloccata.
 * - [forSource]: il file aperto, il tipo, la nota madre (`address`), un estratto locale per testo e Markdown.
 *
 * Solo `AllScopes` (testo e pagina), nessun `ScopeFile` (D-07): `AiAssistRequest.file` resta null anche con R36, che
 * lo permetterebbe (PN-03), perche' Pampa Notes non manda file a PampAI. Tutto sta nei tetti del protocollo (2.400
 * caratteri, 8 righe da 160).
 */
object PampaAriaPages {
  /** Quanto testo «in vista» si prova a far entrare nelle righe prima del taglio della pagina. */
  const val VisibleChars = 720

  fun forNote(
    noteId: String,
    title: String,
    folderPath: String,
    body: String,
    sessionCount: Int,
    sourceCount: Int,
    /** Il paragrafo del corpo in cima alla lettura ([AriaVisibleText.paragraphAt]); 0 = l'inizio. */
    visibleParagraph: Int = 0,
    /** Le righe in vista nelle schede Audio e Fonti: se ci sono, prendono il posto dell'estratto del testo. */
    visibleItems: List<String> = emptyList(),
    /** Il testo scelto con «Chiedi ad Aria» dal menu della selezione; null se nessuno ha selezionato niente. */
    selectedText: String? = null,
    language: String = FluidLanguage.current.tag,
  ): AiAssistPage {
    val words = AriaWords.of(language)
    val lines = buildList {
      if (folderPath.isNotBlank()) add(folderPath)
      val meta = buildList {
        if (sessionCount > 0) add("$sessionCount ${words.audio}")
        if (sourceCount > 0) add("$sourceCount ${words.attachments}")
      }.joinToString(" · ")
      if (meta.isNotEmpty()) add(meta)
      if (visibleItems.isNotEmpty()) {
        visibleItems.filter { it.isNotBlank() }.forEach(::add)
      } else {
        val blocks = AriaVisibleText.blocks(body)
        val index = visibleParagraph.coerceIn(0, (blocks.size - 1).coerceAtLeast(0))
        AriaVisibleText.headingBefore(body, blocks, index)?.let { add("${words.section}: $it") }
        val excerpt = AriaVisibleText.excerptFrom(body, blocks, index, VisibleChars)
        if (excerpt.isNotEmpty()) addAll(AriaVisibleText.chunks("${words.onScreen}: $excerpt", maxLines = AiAssistPage.MaxLines - size))
      }
    }
    return AiAssistPage(
      title = title.ifBlank { words.note },
      lines = lines,
      selection = AriaSelection.clean(selectedText),
      kind = words.kindNote,
      address = PampaLinks.note(noteId),
    )
  }

  fun forSession(
    sessionId: String,
    title: String,
    noteTitle: String?,
    folderPath: String?,
    transcriptText: String?,
    wordCount: Int?,
    /** La posizione del lettore, in tempo di sessione; 0 = non partito. */
    positionMs: Long = 0L,
    /** Il paragrafo intorno a [positionMs] (o quello in vista, se il lettore e' fermo all'inizio). */
    momentText: String? = null,
    /** Dove comincia [momentText], per il `[mm:ss]` della riga. */
    momentStartMs: Long? = null,
    /** «Capitolo 3 di 12 · [13:58]», gia' composto; null senza capitoli. */
    chapterLine: String? = null,
    /** Il testo scelto con «Chiedi ad Aria» dal menu della selezione (la trascrizione ripulita); null senza. */
    selectedText: String? = null,
    language: String = FluidLanguage.current.tag,
  ): AiAssistPage {
    val words = AriaWords.of(language)
    val lines = buildList {
      noteTitle?.takeIf { it.isNotBlank() }?.let(::add)
      folderPath?.takeIf { it.isNotBlank() }?.let(::add)
      wordCount?.takeIf { it > 0 }?.let { add("$it ${words.words}") }
      if (positionMs > 0L) add("${words.listeningAt} ${AriaTime.stamp(positionMs)}")
      chapterLine?.takeIf { it.isNotBlank() }?.let(::add)
      val moment = momentText?.trim()?.takeIf { it.isNotEmpty() }
      if (moment != null) {
        val label = if (positionMs > 0L) words.aroundMoment else words.onScreen
        val stamp = momentStartMs?.let { " ${AriaTime.bracket(it)}" }.orEmpty()
        addAll(AriaVisibleText.chunks("$label$stamp: ${moment.take(VisibleChars)}", maxLines = AiAssistPage.MaxLines - size))
      } else {
        // Una trascrizione senza tempi (la ripulita): l'inizio, come riga in vista, mai come selezione.
        val start = transcriptText?.let(AriaVisibleText::plain)?.take(VisibleChars)?.takeIf { it.isNotEmpty() }
        if (start != null) addAll(AriaVisibleText.chunks("${words.onScreen}: $start", maxLines = AiAssistPage.MaxLines - size))
      }
    }
    return AiAssistPage(
      title = title.ifBlank { noteTitle?.takeIf { it.isNotBlank() } ?: words.recording },
      lines = lines,
      selection = AriaSelection.clean(selectedText),
      kind = words.kindTranscript,
      address = PampaLinks.session(sessionId, positionMs.takeIf { it > 0L }),
    )
  }

  /** Una nota recente di una materia, per [forFolder]. */
  data class FolderNote(val title: String, val sessions: Int = 0, val updatedAt: Long = 0L)

  /**
   * La materia aperta: nome, dove sta, quante note e sottocartelle, i titoli delle note piu' recenti. **Null** per una
   * cartella di Registrazioni mentre la sezione e' bloccata: niente nomi ne' titoli personali verso Aria.
   */
  fun forFolder(
    name: String,
    parentPath: String?,
    noteCount: Int,
    subfolderCount: Int,
    recentNotes: List<FolderNote>,
    personal: Boolean,
    recordingsLocked: Boolean,
    language: String = FluidLanguage.current.tag,
  ): AiAssistPage? {
    if (personal && recordingsLocked) return null
    val words = AriaWords.of(language)
    val lines = buildList {
      parentPath?.takeIf { it.isNotBlank() }?.let(::add)
      val meta = buildList {
        add("$noteCount ${words.notes}")
        if (subfolderCount > 0) add("$subfolderCount ${words.subfolders}")
      }.joinToString(" · ")
      add(meta)
      recentNotes
        .sortedByDescending { it.updatedAt }
        .take(AiAssistPage.MaxLines - size)
        .forEach { note ->
          val extra = if (note.sessions > 0) " · ${note.sessions} ${words.audio}" else ""
          add("${words.recent}: ${note.title.ifBlank { words.note }}$extra")
        }
    }
    return AiAssistPage(
      title = name.ifBlank { words.subject },
      lines = lines,
      kind = words.kindSubject,
    )
  }

  /**
   * La fonte aperta nel visore: titolo del file, tipo e MIME, la nota madre (`address` = `pampanotes://note/<id>`) e, per
   * testo e Markdown, un estratto letto qui ([excerpt]). Null per una fonte di Registrazioni mentre la sezione e' bloccata.
   */
  fun forSource(
    noteId: String,
    fileName: String,
    kindLabel: String,
    mime: String?,
    noteTitle: String?,
    excerpt: String?,
    personal: Boolean,
    recordingsLocked: Boolean,
    language: String = FluidLanguage.current.tag,
  ): AiAssistPage? {
    if (personal && recordingsLocked) return null
    val words = AriaWords.of(language)
    val lines = buildList {
      val type = listOfNotNull(kindLabel.takeIf { it.isNotBlank() }, mime?.takeIf { it.isNotBlank() }).distinct().joinToString(" · ")
      if (type.isNotEmpty()) add("${words.fileType}: $type")
      noteTitle?.takeIf { it.isNotBlank() }?.let { add("${words.parentNote}: $it") }
      val text = excerpt?.let(AriaVisibleText::plain)?.take(VisibleChars)?.takeIf { it.isNotEmpty() }
      if (text != null) addAll(AriaVisibleText.chunks("${words.excerpt}: $text", maxLines = AiAssistPage.MaxLines - size))
    }
    return AiAssistPage(
      title = fileName.ifBlank { words.source },
      lines = lines,
      kind = words.kindSource,
      address = noteId.takeIf { it.isNotBlank() }?.let(PampaLinks::note),
    )
  }

  /** «Capitolo 3 di 12 · [13:58]» per la riga della sessione. */
  fun chapterLine(number: Int, total: Int, startMs: Long, language: String = FluidLanguage.current.tag): String {
    val words = AriaWords.of(language)
    val of = if (AriaWords.isItalian(language)) "di" else "of"
    return "${words.chapter} $number $of $total · ${AriaTime.bracket(startMs)}"
  }
}
