package dev.pampa.pampanotes.player

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.antigravity.fluidengine.playback.FluidPlaybackController
import dev.pampa.pampanotes.core.db.AudioPartEntity
import dev.pampa.pampanotes.core.files.FilesInUse
import dev.pampa.pampanotes.core.repo.SessionRepository
import dev.pampa.pampanotes.core.settings.LastListened
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.core.transcription.SessionAssembler
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Proprietario condiviso del collegamento a `FluidPlaybackService` per l'intero processo.
 *
 * Risolve tre esigenze che una singola `SessionScreen` non puo' garantire da sola:
 *  1. **Invalidazione sicura prima di ogni cancellazione** (sessione, parte, nota, cartella, sync,
 *     unione): ferma e svuota subito la coda del servizio se contiene i file eliminati, cosi' la
 *     notifica sparisce e non suona mai da file rimossi.
 *  2. **Protezione `FilesInUse` per tutta la durata della coda viva** anche in sottofondo, senza
 *     dipendere dalla vita del ViewModel della schermata.
 *  3. **Aggiornamento continuo di `LastListened`** (incluso `finished` a fine coda) e consumo del
 *     timer «fine parte» anche a schermata chiusa.
 */
@Singleton
@OptIn(UnstableApi::class)
class PlaybackCoordinator internal constructor(
  private val appContext: Context?,
  private val sessionRepository: SessionRepository,
  private val settingsStore: PampaSettingsStore,
  private val inUse: FilesInUse,
  private val connector: suspend () -> FluidPlaybackController?,
) {

  @Inject
  constructor(
    @ApplicationContext context: Context,
    sessionRepository: SessionRepository,
    settingsStore: PampaSettingsStore,
    inUse: FilesInUse,
  ) : this(
    appContext = context.applicationContext,
    sessionRepository = sessionRepository,
    settingsStore = settingsStore,
    inUse = inUse,
    connector = {
      try {
        FluidPlaybackController.connect(context)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        Log.w(LOG_TAG, "FluidPlaybackController connect failed: ${error.javaClass.simpleName}")
        null
      }
    },
  )

  private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val connectLock = Mutex()

  @Volatile private var controller: FluidPlaybackController? = null
  private var watchJob: Job? = null
  private var backgroundSaveJob: Job? = null
  private var watchedSessionId: String? = null
  @Volatile private var watchedParts: List<AudioPartEntity> = emptyList()
  @Volatile private var heldFiles: Set<String> = emptySet()
  @Volatile private var lastSavedAtMs: Long = 0L
  @Volatile private var wasPlaying: Boolean = false

  /**
   * Sessioni appena arrivate a `STATE_ENDED`: permette a [SessionPlayer.resumeFrom] di non trattare
   * l'ultimo indice salvato da `FluidPlaybackService` come un punto vivo in mezzo alla lezione.
   */
  private val endedSessions = LinkedHashSet<String>()

  private val listener = object : Player.Listener {
    override fun onIsPlayingChanged(isPlaying: Boolean) = onControllerChanged()
    override fun onPlaybackStateChanged(playbackState: Int) = onControllerChanged()
    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
      val ctrl = controller
      if (ctrl != null && !playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM && ctrl.sleepAtEndOfItem) {
        // Mitiga il bug upstream in FluidPlaybackService: consuma subito il timer «a fine parte»
        // anche se SessionScreen e' chiusa.
        ctrl.cancelSleepTimer()
      }
      onControllerChanged()
    }
    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = onControllerChanged()
    override fun onTimelineChanged(timeline: Timeline, reason: Int) = onControllerChanged()
    override fun onPlayerErrorChanged(error: PlaybackException?) = onControllerChanged()
  }

  /** Restituisce il controller condiviso, collegandosi su richiesta (ritentando se fallito prima). */
  suspend fun acquireController(): FluidPlaybackController? = withContext(Dispatchers.Main.immediate) {
    controller?.let { return@withContext it }
    connectLock.withLock {
      controller?.let { return@withLock it }
      val connected = connector() ?: return@withLock null
      controller = connected
      connected.player.addListener(listener)
      onControllerChanged()
      connected
    }
  }

  /** Vero se la sessione ha terminato la coda in questo processo e non e' ancora ripartita. */
  fun wasSessionEnded(sessionId: String): Boolean = synchronized(endedSessions) { sessionId in endedSessions }

  /** Segna che la sessione e' tornata in ascolto attivo (non piu' conclusa). */
  fun markSessionActive(sessionId: String) {
    synchronized(endedSessions) { endedSessions.remove(sessionId) }
  }

  /**
   * All'avvio del processo: se esiste gia' una coda ricordata dal servizio (`fluid-playback-coda`),
   * si collega per agganciare subito la guardia Room (es. cancellazioni arrivate dal sync).
   * Se non c'e' alcuna coda ricordata, non sveglia il servizio finche' l'utente non ascolta audio.
   */
  fun startIfRememberedQueueExists() {
    val ctx = appContext ?: return
    val hasRemembered = runCatching {
      ctx.getSharedPreferences(REMEMBERED_QUEUE_PREFS, Context.MODE_PRIVATE).contains(REMEMBERED_QUEUE_KEY)
    }.getOrDefault(false)
    if (!hasRemembered) return
    mainScope.launch { acquireController() }
  }

  /**
   * Ferma e svuota subito la coda del servizio se uno dei suoi elementi punta a uno dei [fileNames]
   * in eliminazione su disco. Copre cancellazioni di note, cartelle, registrazioni e sync.
   */
  suspend fun invalidateAudioFiles(fileNames: Set<String>) {
    if (fileNames.isEmpty()) return
    withContext(Dispatchers.Main.immediate) {
      val ctrl = controller ?: run {
        val ctx = appContext
        val mightHaveQueue = ctx == null || runCatching {
          ctx.getSharedPreferences(REMEMBERED_QUEUE_PREFS, Context.MODE_PRIVATE).contains(REMEMBERED_QUEUE_KEY)
        }.getOrDefault(true)
        if (!mightHaveQueue) return@withContext
        withTimeoutOrNull(INVALIDATE_CONNECT_TIMEOUT_MS) { acquireController() } ?: return@withContext
      }
      val matches = (0 until ctrl.player.mediaItemCount).any { i ->
        val item = ctrl.player.getMediaItemAt(i)
        val uri = item.localConfiguration?.uri ?: item.requestMetadata.mediaUri
        uri?.lastPathSegment in fileNames
      }
      if (matches) {
        stopAndClear(ctrl)
      }
    }
  }

  /**
   * Ferma e svuota subito la coda del servizio se appartiene a una delle [sessionIds].
   * Da chiamare prima di cancellare sessioni, note o file audio su disco.
   */
  suspend fun invalidateSessions(sessionIds: Collection<String>) {
    val targets = sessionIds.filter { it.isNotBlank() }.toSet()
    if (targets.isEmpty()) return
    withContext(Dispatchers.Main.immediate) {
      val ctrl = controller ?: withTimeoutOrNull(INVALIDATE_CONNECT_TIMEOUT_MS) { acquireController() } ?: return@withContext
      val activeIds = queueSessionIds(ctrl.player)
      if (activeIds.any { it in targets }) {
        stopAndClear(ctrl)
      }
    }
  }

  /**
   * Ferma e svuota la coda del servizio se contiene la parte [partId].
   * Da chiamare prima di eliminare una parte audio su disco.
   */
  suspend fun invalidatePart(partId: String) {
    if (partId.isBlank()) return
    withContext(Dispatchers.Main.immediate) {
      val ctrl = controller ?: withTimeoutOrNull(INVALIDATE_CONNECT_TIMEOUT_MS) { acquireController() } ?: return@withContext
      val hasPart = (0 until ctrl.player.mediaItemCount).any { i ->
        decodePartMediaId(ctrl.player.getMediaItemAt(i).mediaId)?.second == partId
      }
      if (hasPart) {
        stopAndClear(ctrl)
      }
    }
  }

  private fun stopAndClear(ctrl: FluidPlaybackController) {
    ctrl.pause()
    ctrl.stop()
    ctrl.setItems(emptyList())
    releaseHeldFiles()
    stopWatching()
  }

  private fun onControllerChanged() {
    val ctrl = controller ?: return
    ctrl.refresh()
    val player = ctrl.player
    val sessionId = primarySessionId(player)
    if (sessionId == null) {
      wasPlaying = false
      stopBackgroundSaver()
      releaseHeldFiles()
      stopWatching()
      return
    }

    if (sessionId != watchedSessionId) {
      startWatching(sessionId)
    }

    val pbState = player.playbackState
    val isPlaying = player.isPlaying || (
      player.playWhenReady &&
        pbState != Player.STATE_IDLE &&
        pbState != Player.STATE_ENDED &&
        player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
      )

    if (pbState == Player.STATE_ENDED) {
      synchronized(endedSessions) { endedSessions.add(sessionId) }
      persistLastListened(sessionId, ctrl, finished = true)
      stopBackgroundSaver()
      releaseHeldFiles()
      wasPlaying = false
      return
    }

    if (isPlaying) {
      synchronized(endedSessions) { endedSessions.remove(sessionId) }
      refreshHeldFiles(watchedParts)
      startBackgroundSaver(sessionId)
    } else {
      if (wasPlaying) {
        persistLastListened(sessionId, ctrl, finished = false)
      }
      stopBackgroundSaver()
      if (pbState == Player.STATE_READY || pbState == Player.STATE_BUFFERING) {
        refreshHeldFiles(watchedParts)
      } else {
        releaseHeldFiles()
      }
    }
    wasPlaying = isPlaying
  }

  private fun startWatching(sessionId: String) {
    stopWatching()
    watchedSessionId = sessionId
    watchedParts = emptyList()
    watchJob = mainScope.launch {
      sessionRepository.observe(sessionId).collect { withParts ->
        val ctrl = controller ?: return@collect
        if (primarySessionId(ctrl.player) != sessionId) return@collect
        if (withParts == null) {
          // Sessione rimossa (cancellazione nota/cartella/sync/merge): ferma subito il servizio.
          stopAndClear(ctrl)
          return@collect
        }
        val parts = withParts.partsSorted
        watchedParts = parts
        val validPartIds = parts.mapTo(HashSet()) { it.id }
        val queueHasDeletedPart = (0 until ctrl.player.mediaItemCount).any { i ->
          val decoded = decodePartMediaId(ctrl.player.getMediaItemAt(i).mediaId)
          decoded != null && decoded.first == sessionId && decoded.second !in validPartIds
        }
        if (queueHasDeletedPart) {
          stopAndClear(ctrl)
          return@collect
        }
        val pbState = ctrl.player.playbackState
        if (pbState == Player.STATE_READY || pbState == Player.STATE_BUFFERING) {
          refreshHeldFiles(parts)
        }
      }
    }
  }

  private fun stopWatching() {
    watchJob?.cancel()
    watchJob = null
    watchedSessionId = null
    watchedParts = emptyList()
  }

  private fun startBackgroundSaver(sessionId: String) {
    if (backgroundSaveJob?.isActive == true) return
    backgroundSaveJob = mainScope.launch {
      while (true) {
        delay(SAVE_EVERY_MS)
        val ctrl = controller ?: break
        if (primarySessionId(ctrl.player) != sessionId) break
        refreshHeldFiles(watchedParts)
        persistLastListened(sessionId, ctrl, finished = false)
      }
    }
  }

  private fun stopBackgroundSaver() {
    backgroundSaveJob?.cancel()
    backgroundSaveJob = null
  }

  private fun persistLastListened(sessionId: String, ctrl: FluidPlaybackController, finished: Boolean) {
    val parts = watchedParts
    if (parts.isEmpty()) return
    val assemblerParts = parts.map { SessionAssembler.Part(it.id, it.durationMs) }
    val totalDuration = SessionAssembler.totalDurationMs(assemblerParts)
    if (totalDuration <= 0L) return
    val positionMs = if (finished) {
      totalDuration
    } else {
      // Identifica la parte attiva tramite il suo partId codificato nel mediaId invece dell'indice
      // della coda: se il sync ha riordinato le parti in Room in sottofondo, l'indice della coda
      // viva potrebbe riferirsi all'ordine vecchio.
      val currentMediaId = ctrl.player.currentMediaItem?.mediaId ?: return
      val decoded = decodePartMediaId(currentMediaId) ?: return
      if (decoded.first != sessionId) return
      val partIndex = assemblerParts.indexOfFirst { it.id == decoded.second }
      if (partIndex < 0) return
      val offset = assemblerParts.take(partIndex).sumOf { it.durationMs }
      (offset + ctrl.player.currentPosition.coerceAtLeast(0L)).coerceIn(0L, totalDuration)
    }
    val now = System.currentTimeMillis()
    if (!finished && now - lastSavedAtMs < MIN_SAVE_GAP_MS && wasPlaying) return
    lastSavedAtMs = now
    mainScope.launch(Dispatchers.IO) {
      runCatching {
        settingsStore.setLastListened(LastListened(sessionId, positionMs, now, totalDuration))
      }
    }
  }

  private fun refreshHeldFiles(parts: List<AudioPartEntity>) {
    val names = parts.mapTo(HashSet()) { FilesInUse.audio(it.fileName) }
    inUse.release(heldFiles - names, owner = this)
    if (names.isNotEmpty()) {
      inUse.hold(names, LIVE_QUEUE_HOLD_MS, owner = this)
    }
    heldFiles = names
  }

  private fun releaseHeldFiles() {
    if (heldFiles.isNotEmpty()) {
      inUse.release(heldFiles, owner = this)
      heldFiles = emptySet()
    }
  }

  private fun queueSessionIds(player: Player): Set<String> {
    val out = HashSet<String>()
    for (i in 0 until player.mediaItemCount) {
      decodePartMediaId(player.getMediaItemAt(i).mediaId)?.first?.let(out::add)
    }
    return out
  }

  private fun primarySessionId(player: Player): String? {
    if (player.mediaItemCount == 0) return null
    return decodePartMediaId(player.getMediaItemAt(0).mediaId)?.first
  }

  companion object {
    private const val LOG_TAG = "PlaybackCoordinator"
    private const val REMEMBERED_QUEUE_PREFS = "fluid-playback-coda"
    private const val REMEMBERED_QUEUE_KEY = "queue"
    private const val INVALIDATE_CONNECT_TIMEOUT_MS = 1_500L
    private const val SAVE_EVERY_MS = 15_000L
    private const val MIN_SAVE_GAP_MS = 1_000L
    private const val LIVE_QUEUE_HOLD_MS = 12 * 60 * 60 * 1000L

    @VisibleForTesting
    internal fun forTesting(
      sessionRepository: SessionRepository,
      settingsStore: PampaSettingsStore,
      inUse: FilesInUse,
      controller: FluidPlaybackController,
    ): PlaybackCoordinator = PlaybackCoordinator(
      appContext = null,
      sessionRepository = sessionRepository,
      settingsStore = settingsStore,
      inUse = inUse,
      connector = { controller },
    )
  }
}
