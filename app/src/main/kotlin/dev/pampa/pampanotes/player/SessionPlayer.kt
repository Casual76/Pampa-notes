package dev.pampa.pampanotes.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.snapshotFlow
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import dev.antigravity.fluidengine.playback.FluidPlaybackController
import dev.antigravity.fluidengine.playback.FluidPlaybackItem
import dev.antigravity.fluidengine.playback.toMediaItem
import dev.pampa.pampanotes.core.transcription.SessionAssembler
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Una parte da suonare: il file su disco e quanto dura. */
data class PlayablePart(
  val id: String,
  val file: File,
  val durationMs: Long,
)

data class PlaybackState(
  val playing: Boolean = false,
  /** Millisecondi dall'inizio della **sessione**, non della parte: e' il tempo che la UI conosce. */
  val positionMs: Long = 0,
  val durationMs: Long = 0,
  val partIndex: Int = 0,
  val speed: Float = 1f,
  val ready: Boolean = false,
  val error: Boolean = false,
  /** Quando scatta il timer di spegnimento (`System.currentTimeMillis`), o null. */
  val sleepAtMillis: Long? = null,
  /** Vero se il timer di spegnimento scatta a fine parte. */
  val sleepAtEndOfItem: Boolean = false,
  /** Vero quando questa sessione e' attiva nel servizio e si puo' fermare subito (togliendo la notifica). */
  val canStop: Boolean = false,
) {
  val fraction: Float get() = if (durationMs <= 0) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
  val hasSleepTimer: Boolean get() = sleepAtMillis != null || sleepAtEndOfItem
}

/** Codifica senza ambiguita' `(sessionId, partId)` anche per ID importati che contengono `:` o `|`. */
internal fun encodePartMediaId(sessionId: String, partId: String): String =
  "${Uri.encode(sessionId)}|${Uri.encode(partId)}"

internal fun decodePartMediaId(mediaId: String): Pair<String, String>? {
  val sep = mediaId.indexOf('|')
  if (sep <= 0 || sep >= mediaId.lastIndex) return null
  return Uri.decode(mediaId.substring(0, sep)) to Uri.decode(mediaId.substring(sep + 1))
}

/**
 * Le parti di una sessione suonate come se fossero un file solo, sopra `engine-playback`
 * ([FluidPlaybackController] + `FluidPlaybackService`).
 *
 * Tutto quello che entra ed esce e' in tempo di sessione. Aprire questa pagina non sostituisce mai
 * una coda di un'altra sessione (ne' in riproduzione, ne' in pausa, ne' interrotta da una chiamata)
 * e non pubblica una notifica finche' l'utente non interagisce esplicitamente con Play, Seek o
 * Riprendi su questa sessione. Il timer di spegnimento agisce sul servizio condiviso senza
 * interrompere un'altra sessione in ascolto.
 */
@OptIn(UnstableApi::class)
class SessionPlayer private constructor(
  private val scope: CoroutineScope,
  private val sessionId: String,
  private val coordinator: PlaybackCoordinator?,
  private val ownsControllerLifecycle: Boolean,
  private val connectController: suspend () -> FluidPlaybackController?,
  private val dispatchSleepMinutes: (FluidPlaybackController, Int) -> Unit = { c, m -> c.setSleepTimer(m) },
  private val dispatchSleepEndOfItem: (FluidPlaybackController) -> Unit = { c -> c.sleepAtEndOfItem() },
  private val dispatchCancelSleep: (FluidPlaybackController) -> Unit = { c -> c.cancelSleepTimer() },
) {

  constructor(
    scope: CoroutineScope,
    sessionId: String,
    coordinator: PlaybackCoordinator,
  ) : this(
    scope = scope,
    sessionId = sessionId,
    coordinator = coordinator,
    ownsControllerLifecycle = false,
    connectController = { coordinator.acquireController() },
  )

  private sealed interface PendingSleep {
    data object Off : PendingSleep
    data class Minutes(val minutes: Int) : PendingSleep
    data object EndOfItem : PendingSleep
  }

  private val _state = MutableStateFlow(PlaybackState())
  val state: StateFlow<PlaybackState> = _state.asStateFlow()

  private var controller: FluidPlaybackController? = null
  private var parts: List<SessionAssembler.Part> = emptyList()
  private var items: List<FluidPlaybackItem> = emptyList()
  private var ticker: Job? = null
  private var connectJob: Job? = null
  private var extrasJob: Job? = null

  private var pendingPlay = false
  private var pendingSeekMs: Long? = null
  private var pendingPrimePositionMs: Long? = null
  private var pendingResumeFallbackMs: Long? = null
  private var pendingResumeFinished = false
  private var pendingSleep: PendingSleep? = null
  private var timerArmedByThisPage = false
  private var localPositionMs = 0L
  private var localSpeed = 1f
  private var connectFailed = false
  private var pausedAtEndOfPartIndex: Int? = null
  private var released = false
  private var isPersonalSession = false

  private val listener = object : Player.Listener {
    override fun onIsPlayingChanged(isPlaying: Boolean) = publishFromController()
    override fun onPlaybackStateChanged(playbackState: Int) = publishFromController()
    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
      val ctrl = controller
      if (ctrl != null && ownsQueue(ctrl) && !playWhenReady &&
        reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM
      ) {
        if (ctrl.sleepAtEndOfItem) dispatchCancelSleep(ctrl)
        timerArmedByThisPage = false
        pausedAtEndOfPartIndex = ctrl.player.currentMediaItemIndex
      }
      publishFromController()
    }
    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
      pausedAtEndOfPartIndex = null
      publishFromController()
    }
    override fun onTimelineChanged(timeline: Timeline, reason: Int) = publishFromController()
    override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) = publishFromController()
    override fun onPlayerErrorChanged(error: PlaybackException?) = publishFromController()
  }

  init {
    startConnect()
  }

  /**
   * Aggiorna le parti della sessione.
   *
   * - Se il servizio tiene gia' questa sessione e le parti sono cambiate (es. riordino), cattura
   *   prima il `mediaId` e la posizione nella parte corrente (usando la vecchia lista di parti) e
   *   riposiziona sulla stessa parte nella lista nuova.
   * - Se il servizio e' vuoto o tiene un'altra sessione, NON lo tocca e non pubblica nessuna notifica:
   *   la pagina mostra durata e posizione dallo stato locale finche' l'utente non tocca Play o Seek.
   */
  fun load(
    playable: List<PlayablePart>,
    title: String = "",
    subtitle: String? = null,
    personal: Boolean = false,
  ) {
    isPersonalSession = personal
    val nextParts = playable.map { SessionAssembler.Part(it.id, it.durationMs) }
    val nextItems = playable.mapIndexed { index, part ->
      val partTitle = when {
        playable.size > 1 && title.isNotBlank() -> "$title (${index + 1}/${playable.size})"
        title.isNotBlank() -> title
        else -> part.file.nameWithoutExtension
      }
      FluidPlaybackItem(
        id = encodePartMediaId(sessionId, part.id),
        uri = Uri.fromFile(part.file),
        title = partTitle,
        subtitle = subtitle?.takeIf { it.isNotBlank() },
        durationMillis = part.durationMs.takeIf { it > 0L },
      )
    }

    val ctrl = controller
    // Cattura posizione e parte corrente PRIMA di sostituire `parts` (evita il salto sul riordino).
    val previousParts = parts
    val previousMediaId = if (ctrl != null && ownsQueue(ctrl)) ctrl.player.currentMediaItem?.mediaId else null
    val previousPartOffsetMs = if (ctrl != null && ownsQueue(ctrl)) ctrl.player.currentPosition.coerceAtLeast(0L) else 0L
    val previousSessionPosMs = if (ctrl != null && ownsQueue(ctrl)) currentSessionPosition(ctrl, previousParts) else localPositionMs

    val totalDuration = SessionAssembler.totalDurationMs(nextParts)
    parts = nextParts
    items = nextItems
    localPositionMs = localPositionMs.coerceIn(0L, totalDuration.coerceAtLeast(0L))

    if (ctrl == null) {
      publishDisconnected()
      return
    }

    if (ownsQueue(ctrl)) {
      if (sameQueueIdsAndUris(ctrl, nextItems) && !_state.value.error) {
        // Aggiorna i metadati della notifica (es. sessione/nota rinominata) senza interrompere l'audio.
        updateMetadataInPlace(ctrl, nextItems)
      } else if (nextItems.isNotEmpty()) {
        val wasPlaying = isControllerPlaying(ctrl)
        val preservedIndex = previousMediaId?.let { id -> nextItems.indexOfFirst { it.id == id } }?.takeIf { it >= 0 }
        val (startIndex, startOffsetMs) = if (preservedIndex != null) {
          val maxDur = nextParts[preservedIndex].durationMs.coerceAtLeast(0L)
          preservedIndex to previousPartOffsetMs.coerceIn(0L, maxDur)
        } else {
          val target = SessionAssembler.locate(nextParts, previousSessionPosMs)
          (target?.partIndex ?: 0) to (target?.offsetInPartMs ?: 0L)
        }
        val desiredSpeed = localSpeed
        pausedAtEndOfPartIndex = null
        coordinator?.recordRememberedSessionPrivacy(sessionId, isPersonalSession)
        ctrl.setItems(
          items = nextItems,
          startIndex = startIndex,
          startPositionMillis = startOffsetMs,
          play = wasPlaying,
        )
        localSpeed = desiredSpeed
        ctrl.changePlaybackSpeed(desiredSpeed)
      }
    }

    val hasPending = pendingPlay ||
      pendingSeekMs != null ||
      pendingPrimePositionMs != null ||
      pendingResumeFallbackMs != null ||
      pendingResumeFinished
    if (hasPending && nextItems.isNotEmpty()) {
      flushPending(ctrl)
    }
    publishFromController()
  }

  fun playPause() {
    val ctrl = controller
    if (ctrl == null) {
      pendingPlay = !pendingPlay
      ensureConnecting()
      return
    }
    if (ownsQueue(ctrl) && isControllerPlaying(ctrl)) {
      pendingPlay = false
      ctrl.pause()
      publishFromController()
    } else {
      play()
    }
  }

  fun pause() {
    pendingPlay = false
    val ctrl = controller ?: return
    if (ownsQueue(ctrl)) {
      ctrl.pause()
      publishFromController()
    }
  }

  /** Parte, prendendo il controllo del servizio per questa sessione. */
  fun play() {
    pendingPrimePositionMs = null
    val ctrl = controller
    if (ctrl == null || items.isEmpty()) {
      pendingPlay = true
      ensureConnecting()
      return
    }
    takeOverIfNeeded(ctrl, startPosMs = localPositionMs)
    playOnController(ctrl)
    publishFromController()
  }

  /**
   * Riprende questa sessione da [fallbackPositionMs] (o dall'inizio se [fallbackFinished] e' vero)
   * senza riportare indietro una sessione che stava gia' suonando in sottofondo.
   */
  fun resumeFrom(fallbackPositionMs: Long?, fallbackFinished: Boolean = false) {
    pendingPrimePositionMs = null
    val ctrl = controller
    if (ctrl == null || items.isEmpty()) {
      pendingResumeFallbackMs = fallbackPositionMs
      pendingResumeFinished = fallbackFinished
      pendingPlay = true
      ensureConnecting()
      return
    }
    val alreadyLoaded = sameQueueIdsAndUris(ctrl, items)
    if (alreadyLoaded) {
      // Se questa sessione sta gia' suonando in sottofondo (anche oltre il 95%, quando `LastListened`
      // segna `finished = true`), non riportarla mai all'inizio ne' interromperla.
      if (isControllerPlaying(ctrl)) {
        publishFromController()
        return
      }
      val pbState = ctrl.player.playbackState
      val total = SessionAssembler.totalDurationMs(parts)
      val livePos = currentSessionPosition(ctrl, parts)
      val livePausedMidway = pbState != Player.STATE_IDLE &&
        pbState != Player.STATE_ENDED &&
        coordinator?.wasSessionEnded(sessionId) != true &&
        livePos > 0L &&
        (total <= 0L || livePos < total - END_SLACK_MS)
      if (livePausedMidway) {
        playOnController(ctrl)
        publishFromController()
        return
      }
    }
    val endedPreviously = fallbackFinished || coordinator?.wasSessionEnded(sessionId) == true
    val targetMs = if (endedPreviously) 0L else (fallbackPositionMs ?: 0L).coerceAtLeast(0L)
    takeOverIfNeeded(ctrl, startPosMs = targetMs)
    seekOnController(ctrl, targetMs)
    playOnController(ctrl)
    publishFromController()
  }

  /** Ferma la riproduzione e toglie subito la notifica di sistema, tenendo coda e posizione. */
  fun stop() {
    pendingPlay = false
    val ctrl = controller ?: return
    if (ownsQueue(ctrl)) {
      // Media3 1.11.1 mantiene `playWhenReady = true` su `stop()`: pausa prima, cosi' un seek
      // successivo (che chiama `prepare()`) non fa ripartire da solo la registrazione fermata.
      ctrl.pause()
      ctrl.stop()
      pausedAtEndOfPartIndex = null
      publishFromController()
    }
  }

  /** Ferma e svuota la coda se il servizio tiene questa sessione (prima di cancellare file/sessione). */
  fun stopAndClear() {
    pendingPlay = false
    pendingSeekMs = null
    pendingPrimePositionMs = null
    pendingResumeFallbackMs = null
    pendingResumeFinished = false
    val ctrl = controller ?: return
    if (ownsQueue(ctrl)) {
      ctrl.pause()
      ctrl.stop()
      ctrl.setItems(emptyList())
      pausedAtEndOfPartIndex = null
      publishFromController()
    }
  }

  /**
   * Posiziona la vista su [sessionMs] all'apertura da ricerca o statistiche SENZA sostituire la coda
   * di un'altra sessione nel servizio ne' preparare il player / mostrare notifiche.
   * Se il servizio tiene gia' questa sessione, sposta direttamente la testina.
   */
  fun primePosition(sessionMs: Long) {
    val total = SessionAssembler.totalDurationMs(parts)
    val clamped = if (total > 0L) sessionMs.coerceIn(0L, total) else sessionMs.coerceAtLeast(0L)
    localPositionMs = clamped
    pausedAtEndOfPartIndex = null
    val ctrl = controller
    if (ctrl != null && ownsQueue(ctrl) && items.isNotEmpty()) {
      pendingPrimePositionMs = null
      seekOnController(ctrl, clamped)
      publishFromController()
      return
    }
    // Se il controller non e' ancora connesso (o le parti non sono ancora arrivate), tieni il
    // punto richiesto cosi' `onConnected` non lo sovrascrive con una coda ripristinata di questa sessione.
    pendingPrimePositionMs = if (ctrl == null || items.isEmpty()) clamped else null
    val partIndex = SessionAssembler.locate(parts, clamped)?.partIndex ?: 0
    _state.update { it.copy(positionMs = clamped, partIndex = partIndex) }
  }

  /** Salta al millisecondo della sessione: la parte giusta e il punto giusto dentro di lei. */
  fun seekTo(sessionMs: Long) {
    val total = SessionAssembler.totalDurationMs(parts)
    val clamped = if (total > 0L) sessionMs.coerceIn(0L, total) else sessionMs.coerceAtLeast(0L)
    localPositionMs = clamped
    pendingPrimePositionMs = null
    pausedAtEndOfPartIndex = null
    val ctrl = controller
    if (ctrl == null || items.isEmpty()) {
      pendingSeekMs = clamped
      if (ctrl == null) ensureConnecting()
      _state.update { it.copy(positionMs = clamped) }
      return
    }
    takeOverIfNeeded(ctrl, startPosMs = clamped)
    seekOnController(ctrl, clamped)
    publishFromController()
  }

  /** Avanti o indietro di qualche secondo, attraversando i confini fra parti. */
  fun skip(deltaMs: Long) = seekTo((_state.value.positionMs + deltaMs).coerceIn(0L, _state.value.durationMs))

  fun setSpeed(speed: Float) {
    if (!speed.isFinite() || speed <= 0f) return
    localSpeed = speed
    val ctrl = controller
    if (ctrl != null && ownsQueue(ctrl)) {
      ctrl.changePlaybackSpeed(speed)
      publishFromController()
    } else {
      _state.update { it.copy(speed = speed) }
    }
  }

  /** Timer di spegnimento del servizio fra [minutes] minuti (0 lo spegne): non interrompe altre sessioni. */
  fun setSleepTimer(minutes: Int) {
    val clean = minutes.coerceAtLeast(0)
    val command = if (clean == 0) PendingSleep.Off else PendingSleep.Minutes(clean)
    applyOrQueueSleep(command)
  }

  /** Timer di spegnimento del servizio alla fine della parte corrente: non interrompe altre sessioni. */
  fun sleepAtEndOfItem() = applyOrQueueSleep(PendingSleep.EndOfItem)

  /** Spegne il timer di spegnimento del servizio. */
  fun cancelSleepTimer() = applyOrQueueSleep(PendingSleep.Off)

  private fun applyOrQueueSleep(command: PendingSleep) {
    timerArmedByThisPage = command != PendingSleep.Off
    val ctrl = controller
    if (ctrl == null) {
      pendingSleep = command
      ensureConnecting()
      return
    }
    // «Alla fine della parte» riguarda le parti di QUESTA sessione: se il servizio sta tenendo
    // un'altra sessione non lo armiamo su quella (altrimenti la metterebbe in pausa e si consumerebbe
    // prima che questa sessione subentri). Lo applicheremo al subentro in `takeOverIfNeeded`.
    if (command == PendingSleep.EndOfItem && !ownsQueue(ctrl)) {
      pendingSleep = PendingSleep.EndOfItem
      publishFromController()
      return
    }
    pendingSleep = null
    when (command) {
      PendingSleep.Off -> dispatchCancelSleep(ctrl)
      is PendingSleep.Minutes -> dispatchSleepMinutes(ctrl, command.minutes)
      PendingSleep.EndOfItem -> dispatchSleepEndOfItem(ctrl)
    }
    publishFromController()
  }

  /**
   * Scollega questa vista dal controller quando la pagina si chiude.
   *
   * Non ferma `FluidPlaybackService`: se l'utente sta ascoltando, la riproduzione continua in
   * sottofondo sotto la guardia di [PlaybackCoordinator].
   */
  fun release() {
    released = true
    stopTicking()
    extrasJob?.cancel()
    extrasJob = null
    connectJob?.cancel()
    connectJob = null
    controller?.let { ctrl ->
      ctrl.player.removeListener(listener)
      if (ownsControllerLifecycle) ctrl.close()
    }
    controller = null
  }

  private fun startConnect() {
    if (released || controller != null || connectJob?.isActive == true) return
    connectFailed = false
    connectJob = scope.launch {
      val connected = connectController()
      if (released) {
        if (connected != null && ownsControllerLifecycle) connected.close()
        return@launch
      }
      if (connected == null) {
        connectFailed = true
        publishDisconnected()
        return@launch
      }
      onConnected(connected)
    }
  }

  private fun ensureConnecting() {
    if (!released && controller == null && connectJob?.isActive != true) {
      startConnect()
    }
  }

  private fun onConnected(ctrl: FluidPlaybackController) {
    connectFailed = false
    controller = ctrl
    ctrl.player.addListener(listener)
    extrasJob?.cancel()
    extrasJob = scope.launch {
      snapshotFlow { Triple(ctrl.sleepAtMillis, ctrl.sleepAtEndOfItem, ctrl.error) }.collect {
        publishFromController()
      }
    }
    flushPending(ctrl)
    publishFromController()
  }

  private fun flushPending(ctrl: FluidPlaybackController) {
    pendingSleep?.let { command ->
      if (command != PendingSleep.EndOfItem || ownsQueue(ctrl)) {
        pendingSleep = null
        when (command) {
          PendingSleep.Off -> dispatchCancelSleep(ctrl)
          is PendingSleep.Minutes -> dispatchSleepMinutes(ctrl, command.minutes)
          PendingSleep.EndOfItem -> dispatchSleepEndOfItem(ctrl)
        }
      }
    }
    if (items.isEmpty()) return

    val explicitSeek = pendingSeekMs
    val primedSeek = pendingPrimePositionMs
    val resumeFallback = pendingResumeFallbackMs
    val resumeFinished = pendingResumeFinished
    val wantPlay = pendingPlay
    pendingSeekMs = null
    pendingPrimePositionMs = null
    pendingResumeFallbackMs = null
    pendingResumeFinished = false
    pendingPlay = false

    when {
      explicitSeek != null -> {
        takeOverIfNeeded(ctrl, startPosMs = explicitSeek)
        seekOnController(ctrl, explicitSeek)
        if (wantPlay) playOnController(ctrl)
      }
      wantPlay && (resumeFallback != null || resumeFinished) -> {
        resumeFrom(resumeFallback, resumeFinished)
      }
      wantPlay -> {
        takeOverIfNeeded(ctrl, startPosMs = localPositionMs)
        playOnController(ctrl)
      }
      primedSeek != null && ownsQueue(ctrl) -> {
        // Il servizio ha ripristinato questa stessa sessione dopo `primePosition`: porta subito la
        // testina sul punto cercato senza far partire la riproduzione.
        seekOnController(ctrl, primedSeek)
      }
    }
  }

  private fun takeOverIfNeeded(ctrl: FluidPlaybackController, startPosMs: Long) {
    if (items.isEmpty()) return
    if (ownsQueue(ctrl) && sameQueueIdsAndUris(ctrl, items) && !_state.value.error) {
      updateMetadataInPlace(ctrl, items)
      return
    }
    // Se si sostituisce la coda di un'altra sessione, azzera l'eventuale timer rimasto armato su
    // quella, ma NON annullare un timer che l'utente ha appena impostato da questa pagina prima di Play.
    if (!ownsQueue(ctrl) && !timerArmedByThisPage && ctrl.player.mediaItemCount > 0 &&
      (ctrl.sleepAtMillis != null || ctrl.sleepAtEndOfItem)
    ) {
      dispatchCancelSleep(ctrl)
    }
    val desiredSpeed = localSpeed
    pausedAtEndOfPartIndex = null
    val target = SessionAssembler.locate(parts, startPosMs)
    coordinator?.recordRememberedSessionPrivacy(sessionId, isPersonalSession)
    ctrl.setItems(
      items = items,
      startIndex = target?.partIndex ?: 0,
      startPositionMillis = target?.offsetInPartMs ?: 0L,
      play = false,
    )
    // Applica sempre la velocita' di questa pagina (anche 1x), non quella della sessione precedente:
    // `setItems` puo' emettere subito un evento con i `playbackParameters` della sessione uscente.
    localSpeed = desiredSpeed
    ctrl.changePlaybackSpeed(desiredSpeed)
    // Se l'utente aveva armato «Alla fine della parte» su questa pagina prima del subentro, applicalo ora.
    if (pendingSleep == PendingSleep.EndOfItem) {
      pendingSleep = null
      dispatchSleepEndOfItem(ctrl)
    }
  }

  private fun playOnController(ctrl: FluidPlaybackController) {
    val player = ctrl.player
    val curIdx = player.currentMediaItemIndex
    val curDur = parts.getOrNull(curIdx)?.durationMs ?: ctrl.durationMillis
    val atPartEnd = pausedAtEndOfPartIndex == curIdx ||
      (curDur != null && curDur > 0L && player.currentPosition >= curDur - END_SLACK_MS)

    when {
      player.playbackState == Player.STATE_ENDED || coordinator?.wasSessionEnded(sessionId) == true -> {
        player.seekTo(0, 0L)
      }
      atPartEnd && curIdx < player.mediaItemCount - 1 -> {
        // Fine parte raggiunta col timer «a fine parte»: consuma il timer e passa alla parte successiva
        // invece di far ripetere la stessa parte dal ramo `atEnd` di FluidPlaybackController.play().
        if (ctrl.sleepAtEndOfItem) dispatchCancelSleep(ctrl)
        timerArmedByThisPage = false
        player.seekTo(curIdx + 1, 0L)
      }
      atPartEnd && curIdx == player.mediaItemCount - 1 -> {
        if (ctrl.sleepAtEndOfItem) dispatchCancelSleep(ctrl)
        timerArmedByThisPage = false
        player.seekTo(0, 0L)
      }
    }
    pausedAtEndOfPartIndex = null
    coordinator?.markSessionActive(sessionId)
    ctrl.play()
  }

  private fun seekOnController(ctrl: FluidPlaybackController, sessionMs: Long) {
    val target = SessionAssembler.locate(parts, sessionMs) ?: return
    val player = ctrl.player
    if (player.mediaItemCount == 0) return
    if (player.playbackState == Player.STATE_IDLE) {
      // Non riavviare mai una registrazione fermata solo perche' si e' toccato il testo o lo scrubber.
      player.playWhenReady = false
      player.prepare()
    }
    player.seekTo(target.partIndex.coerceIn(0, player.mediaItemCount - 1), target.offsetInPartMs)
    pausedAtEndOfPartIndex = null
    coordinator?.markSessionActive(sessionId)
    ctrl.refresh()
  }

  private fun updateMetadataInPlace(ctrl: FluidPlaybackController, expected: List<FluidPlaybackItem>) {
    val player = ctrl.player
    if (!player.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) return
    if (player.mediaItemCount != expected.size) return
    for (i in expected.indices) {
      val current = player.getMediaItemAt(i)
      val next = expected[i]
      val titleChanged = current.mediaMetadata.title?.toString().orEmpty() != next.title
      val subtitleChanged = current.mediaMetadata.artist?.toString() != next.subtitle
      if (titleChanged || subtitleChanged) {
        player.replaceMediaItem(i, next.toMediaItem())
      }
    }
  }

  private fun ownsQueue(ctrl: FluidPlaybackController): Boolean {
    if (sessionId.isEmpty()) return false
    val player = ctrl.player
    val count = player.mediaItemCount
    if (count == 0) return false
    for (i in 0 until count) {
      val decoded = decodePartMediaId(player.getMediaItemAt(i).mediaId) ?: return false
      if (decoded.first != sessionId) return false
    }
    return true
  }

  private fun sameQueueIdsAndUris(ctrl: FluidPlaybackController, expected: List<FluidPlaybackItem>): Boolean {
    val player = ctrl.player
    if (player.mediaItemCount != expected.size) return false
    for (i in expected.indices) {
      val current = player.getMediaItemAt(i)
      val currentUri = current.localConfiguration?.uri ?: current.requestMetadata.mediaUri
      if (current.mediaId != expected[i].id || currentUri != expected[i].uri) return false
    }
    return true
  }

  private fun isControllerPlaying(ctrl: FluidPlaybackController): Boolean {
    val player = ctrl.player
    val state = player.playbackState
    return player.isPlaying || (
      player.playWhenReady &&
        state != Player.STATE_IDLE &&
        state != Player.STATE_ENDED &&
        player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
      )
  }

  private fun currentSessionPosition(ctrl: FluidPlaybackController, activeParts: List<SessionAssembler.Part>): Long {
    val total = SessionAssembler.totalDurationMs(activeParts)
    if (activeParts.isEmpty()) return 0L
    val index = ctrl.player.currentMediaItemIndex.coerceIn(0, activeParts.lastIndex)
    val offset = activeParts.take(index).sumOf { it.durationMs }
    val pos = offset + ctrl.player.currentPosition.coerceAtLeast(0L)
    return if (total > 0L) pos.coerceIn(0L, total) else pos
  }

  private fun publishDisconnected() {
    stopTicking()
    val totalDuration = SessionAssembler.totalDurationMs(parts)
    val clamped = localPositionMs.coerceIn(0L, totalDuration.coerceAtLeast(0L))
    val partIndex = SessionAssembler.locate(parts, clamped)?.partIndex ?: 0
    _state.update {
      PlaybackState(
        playing = false,
        positionMs = clamped,
        durationMs = totalDuration,
        partIndex = partIndex,
        speed = localSpeed,
        ready = !connectFailed && items.isNotEmpty(),
        error = connectFailed,
        sleepAtMillis = null,
        sleepAtEndOfItem = false,
        canStop = false,
      )
    }
  }

  private fun publishFromController() {
    val totalDuration = SessionAssembler.totalDurationMs(parts)
    val ctrl = controller
    if (ctrl == null) {
      publishDisconnected()
      return
    }

    ctrl.refresh()
    if (pendingSleep == null && ctrl.sleepAtMillis == null && !ctrl.sleepAtEndOfItem && ownsQueue(ctrl)) {
      timerArmedByThisPage = false
    }
    if (!ownsQueue(ctrl)) {
      stopTicking()
      val clamped = localPositionMs.coerceIn(0L, totalDuration.coerceAtLeast(0L))
      val partIndex = SessionAssembler.locate(parts, clamped)?.partIndex ?: 0
      _state.update {
        PlaybackState(
          playing = false,
          positionMs = clamped,
          durationMs = totalDuration,
          partIndex = partIndex,
          speed = localSpeed,
          ready = items.isNotEmpty(),
          error = false,
          // Il timer e' del servizio (piu' un eventuale «a fine parte» differito per questa pagina).
          sleepAtMillis = if (pendingSleep == PendingSleep.EndOfItem) null else ctrl.sleepAtMillis,
          sleepAtEndOfItem = pendingSleep == PendingSleep.EndOfItem || ctrl.sleepAtEndOfItem,
          canStop = false,
        )
      }
      return
    }

    val player = ctrl.player
    val index = if (parts.isEmpty()) 0 else player.currentMediaItemIndex.coerceIn(0, parts.lastIndex)
    val position = currentSessionPosition(ctrl, parts)
    localPositionMs = position

    val isPlaying = isControllerPlaying(ctrl)
    val pbState = player.playbackState
    val hasError = player.playerError != null
    val isReady = !hasError && (
      pbState == Player.STATE_READY ||
        pbState == Player.STATE_ENDED ||
        pbState == Player.STATE_BUFFERING ||
        (pbState == Player.STATE_IDLE && items.isNotEmpty())
      )
    val canStop = !hasError && (pbState == Player.STATE_READY || pbState == Player.STATE_BUFFERING)
    val speed = player.playbackParameters.speed.takeIf { it.isFinite() && it > 0f } ?: localSpeed
    localSpeed = speed

    if (isPlaying) startTicking() else stopTicking()

    _state.update {
      PlaybackState(
        playing = isPlaying,
        positionMs = position,
        durationMs = totalDuration,
        partIndex = index,
        speed = speed,
        ready = isReady,
        error = hasError,
        sleepAtMillis = ctrl.sleepAtMillis,
        sleepAtEndOfItem = ctrl.sleepAtEndOfItem,
        canStop = canStop,
      )
    }
  }

  private fun startTicking() {
    if (ticker?.isActive == true) return
    ticker = scope.launch {
      while (true) {
        delay(TICK_MS)
        publishFromController()
      }
    }
  }

  private fun stopTicking() {
    ticker?.cancel()
    ticker = null
  }

  companion object {
    /** Cinque volte al secondo: sotto non si vede, sopra si sente sulla batteria e non si vede lo stesso. */
    private const val TICK_MS = 200L

    /** Stessa tolleranza di `FluidPlaybackController.EndSlackMillis` per riconoscere la fine di una parte. */
    private const val END_SLACK_MS = 500L

    /**
     * Quanto salta un tocco sulle frecce: dieci secondi, quelli che le icone dicono. Erano quindici
     * sotto un'icona con scritto 10, e un tasto che fa un'altra cosa da quella che dice non si impara.
     */
    const val SKIP_MS = 10_000L

    /** Le velocita' che si possono scegliere: una lezione a 1,5 si ascolta, a 3 non si capisce. */
    val SPEEDS = listOf(1f, 1.25f, 1.5f, 2f)

    /** I minuti offerti dal timer di spegnimento. */
    val SLEEP_TIMER_MINUTES = listOf(15, 30, 45, 60)

    internal fun partMediaId(sessionId: String, partId: String): String = encodePartMediaId(sessionId, partId)

    @VisibleForTesting
    internal fun forTesting(
      scope: CoroutineScope,
      sessionId: String,
      controller: FluidPlaybackController,
      dispatchSleepMinutes: (FluidPlaybackController, Int) -> Unit = { c, m -> c.setSleepTimer(m) },
      dispatchSleepEndOfItem: (FluidPlaybackController) -> Unit = { c -> c.sleepAtEndOfItem() },
      dispatchCancelSleep: (FluidPlaybackController) -> Unit = { c -> c.cancelSleepTimer() },
    ): SessionPlayer = SessionPlayer(
      scope = scope,
      sessionId = sessionId,
      coordinator = null,
      ownsControllerLifecycle = true,
      connectController = { controller },
      dispatchSleepMinutes = dispatchSleepMinutes,
      dispatchSleepEndOfItem = dispatchSleepEndOfItem,
      dispatchCancelSleep = dispatchCancelSleep,
    )

    @VisibleForTesting
    internal fun forTestingConnector(
      scope: CoroutineScope,
      sessionId: String,
      connector: suspend () -> FluidPlaybackController?,
    ): SessionPlayer = SessionPlayer(
      scope = scope,
      sessionId = sessionId,
      coordinator = null,
      ownsControllerLifecycle = true,
      connectController = connector,
    )
  }
}
