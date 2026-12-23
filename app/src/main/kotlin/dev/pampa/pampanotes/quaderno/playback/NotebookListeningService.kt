package dev.pampa.pampanotes.quaderno.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ServiceCompat
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.quaderno.QuadernoActivity
import dev.pampa.pampanotes.quaderno.capture.onScreen
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The voice of the open note may go on when the app leaves the screen. Never a protected one: it is covered. */
@Composable
internal fun KeepListening(player: NotebookPlayer, allowed: Boolean) {
  val context = LocalContext.current.applicationContext
  LaunchedEffect(player, allowed) {
    if (!allowed) NotebookListeningService.letGo(player)
    // From when it is asked for: the screen can go off while a long lesson loads, or during a call.
    else player.state.map { it.wanted }.distinctUntilChanged().collect { wanted ->
      if (wanted) NotebookListeningService.keep(context, player)
    }
  }
}

/**
 * A lesson is listened to with the screen off, or with a book open in another app. The phone shows its usual commands:
 * notification, lock screen, headphones. They say nothing of the note.
 */
class NotebookListeningService : Service() {
  private class Hold(val player: NotebookPlayer) {
    val token = UUID.randomUUID().toString()
    val over = CompletableDeferred<Unit>()
    /** The voice was asked for before this service: until it is known, silence is not the end. */
    var begun = false

    /** A note which has just been protected no longer answers, even before its commands disappear. */
    fun ask(command: (NotebookPlayer) -> Unit) { if (held === this) command(player) }
  }

  private enum class Rest(val limit: Long) { STARTING(10_000L), PAUSED(10 * 60_000L), WAITING(60 * 60_000L) }

  private val scope = MainScope()
  private var hold: Hold? = null
  private var work: Job? = null
  private var media: MediaSession? = null
  private var lastStart = 0
  private var shown: Playback? = null
  private var told = 0L
  private var rest: Rest? = null
  private var limit: Job? = null
  private var awakeAt = 0L
  private val lock by lazy {
    getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pampa:listening")
      ?.apply { setReferenceCounted(false) }
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    lastStart = startId
    val token = intent?.data?.schemeSpecificPart
    val current = hold
    if (intent?.action == START) begin(token)
    else if (current == null) stopSelf(startId)
    else if (token == current.token) when (intent?.action) {
      PLAY -> current.ask { it.resume() }
      PAUSE -> current.ask { it.pause() }
      BACK -> current.ask { move(it, -STEP) }
      FORWARD -> current.ask { move(it, STEP) }
      LEAVE -> {
        current.ask { it.pause() }
        close()
      }
    }
    return START_NOT_STICKY
  }

  private fun begin(token: String?) {
    val next = held?.takeIf { it.token == token }
    val session = media ?: MediaSession(this, "Quaderno").also { media = it }
    try {
      val channel = NotificationChannel(CHANNEL, getString(R.string.qlisten_channel), NotificationManager.IMPORTANCE_LOW)
      checkNotNull(getSystemService(NotificationManager::class.java)).createNotificationChannel(channel)
      // Android expects it after every request, even when the voice is already over.
      val current = next ?: hold
      show(current?.token ?: token.orEmpty(), session, current?.player?.state?.value ?: Playback())
    } catch (_: Exception) {
      // Without this service the voice stops when the app leaves the screen.
      if (next != null && !onScreen()) next.player.pause()
      if (next != null) hold = next
      close()
      return
    }
    if (next == null) {
      if (hold == null) close()
      return
    }
    work?.cancel()
    hold = next
    shown = null
    session.setCallback(Commands(next))
    session.setMetadata(null)
    session.isActive = true
    work = scope.launch {
      launch {
        next.over.await()
        close()
      }
      next.player.state.collect { follow(next, session, it) }
    }
  }

  private fun follow(hold: Hold, session: MediaSession, now: Playback) {
    if (this.hold !== hold) return
    val alive = now.playing || now.wanted
    if (alive) hold.begun = true
    // In front of the app its own bar is enough. Behind, who paused from the headphones must be able to go on.
    if (hold.begun && (now.partId == null || now.failed || !alive && onScreen())) {
      close()
      return
    }
    stayAwake(now.going)
    rest(if (!hold.begun) Rest.STARTING else if (now.waiting) Rest.WAITING else if (alive) null else Rest.PAUSED, hold)
    val before = shown
    val time = SystemClock.elapsedRealtime()
    val expected = if (before == null) 0L else before.positionMs + if (before.playing) ((time - told) * before.speed).toLong() else 0L
    val same = before != null && now.copy(positionMs = 0L) == before.copy(positionMs = 0L)
    // The phone counts by itself between one change and the next.
    if (same && abs(now.positionMs - expected) < 1_000L) return
    shown = now
    told = time
    if (before == null || before.partId != now.partId || before.length != now.length) {
      session.setMetadata(MediaMetadata.Builder()
        .putString(MediaMetadata.METADATA_KEY_TITLE, getString(R.string.qlisten_title))
        .putString(MediaMetadata.METADATA_KEY_ARTIST, getString(R.string.app_name))
        .putLong(MediaMetadata.METADATA_KEY_DURATION, now.length)
        .build())
    }
    session.setPlaybackState(playbackState(this, now))
    if (before == null || before.going != now.going || before.waiting != now.waiting) {
      // A notification which is not updated is not a reason to stop.
      runCatching { show(hold.token, session, now) }
    }
  }

  private fun rest(next: Rest?, hold: Hold) {
    if (next == rest) return
    rest = next
    limit?.cancel()
    limit = next?.let {
      scope.launch {
        delay(it.limit)
        if (it != Rest.STARTING) hold.player.pause()
        close()
      }
    }
  }

  private fun stayAwake(awake: Boolean) {
    val lock = lock ?: return
    runCatching {
      if (!awake) {
        awakeAt = 0L
        if (lock.isHeld) lock.release()
        return
      }
      val time = SystemClock.elapsedRealtime()
      if (awakeAt != 0L && time - awakeAt < AWAKE / 2) return
      awakeAt = time
      // Renewed while the voice goes on: nothing which breaks can keep the phone awake for long.
      lock.acquire(AWAKE)
    }
  }

  private fun show(token: String, session: MediaSession, state: Playback) {
    val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
    ServiceCompat.startForeground(this, NOTIFICATION, notification(this, token, session.sessionToken, state), type)
  }

  private fun close() {
    work?.cancel()
    work = null
    limit?.cancel()
    limit = null
    rest = null
    shown = null
    stayAwake(false)
    hold?.let { if (held === it) held = null }
    hold = null
    media?.release()
    media = null
    stopForeground(STOP_FOREGROUND_REMOVE)
    // Another request may already be on its way: it must find the service.
    stopSelf(lastStart)
  }

  override fun onTaskRemoved(rootIntent: Intent?) {
    hold?.player?.stop()
    super.onTaskRemoved(rootIntent)
  }

  override fun onDestroy() {
    val player = hold?.player
    close()
    if (player != null && !onScreen()) player.pause()
    scope.cancel()
    super.onDestroy()
  }

  private inner class Commands(private val hold: Hold) : MediaSession.Callback() {
    override fun onPlay() = hold.ask { it.resume() }
    override fun onPause() = hold.ask { it.pause() }
    override fun onStop() = hold.ask { it.pause() }
    override fun onSeekTo(pos: Long) = hold.ask { it.seek(it.state.value.trimStartMs + pos.coerceAtLeast(0L)) }
    override fun onRewind() = hold.ask { move(it, -STEP) }
    override fun onFastForward() = hold.ask { move(it, STEP) }
    override fun onCustomAction(action: String, extras: Bundle?) {
      if (action == BACK) onRewind() else if (action == FORWARD) onFastForward()
    }
  }

  internal companion object {
    private const val CHANNEL = "quaderno_listening"
    private const val NOTIFICATION = 0x514c
    private const val STEP = 10_000L
    private const val AWAKE = 10 * 60_000L
    private const val START = "dev.pampa.pampanotes.quaderno.playback.START"
    private const val PLAY = "dev.pampa.pampanotes.quaderno.playback.PLAY"
    private const val PAUSE = "dev.pampa.pampanotes.quaderno.playback.PAUSE"
    private const val BACK = "dev.pampa.pampanotes.quaderno.playback.BACK"
    private const val FORWARD = "dev.pampa.pampanotes.quaderno.playback.FORWARD"
    private const val LEAVE = "dev.pampa.pampanotes.quaderno.playback.LEAVE"

    @Volatile private var held: Hold? = null

    /** The voice of [player] will go on when the app leaves the screen. */
    fun keeps(player: NotebookPlayer) = held?.player === player

    fun keep(context: Context, player: NotebookPlayer) {
      if (keeps(player) || !context.onScreen()) return
      val hold = Hold(player)
      held = hold
      val asked = runCatching { context.startForegroundService(command(context, hold.token, START)) }.getOrNull()
      if (asked == null && held === hold) held = null
    }

    fun letGo(player: NotebookPlayer) {
      val hold = held?.takeIf { it.player === player } ?: return
      held = null
      hold.over.complete(Unit)
    }

    private val Playback.length get() = (trimEndMs - trimStartMs).coerceAtLeast(0L)

    private fun move(player: NotebookPlayer, step: Long) {
      val now = player.state.value
      if (now.partId != null) player.seek((now.positionMs + step).coerceIn(now.trimStartMs, maxOf(now.trimStartMs, now.trimEndMs)))
    }

    private fun command(context: Context, token: String, action: String) =
      Intent(context, NotebookListeningService::class.java)
        .setAction(action)
        .setData(Uri.fromParts("qlisten", token, null))

    fun playbackState(context: Context, now: Playback): PlaybackState {
      val state = when {
        now.playing -> PlaybackState.STATE_PLAYING
        now.going -> PlaybackState.STATE_BUFFERING
        else -> PlaybackState.STATE_PAUSED
      }
      return PlaybackState.Builder()
        .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
          PlaybackState.ACTION_STOP or PlaybackState.ACTION_SEEK_TO or
          PlaybackState.ACTION_REWIND or PlaybackState.ACTION_FAST_FORWARD)
        .setState(state, (now.positionMs - now.trimStartMs).coerceAtLeast(0L), if (now.playing) now.speed else 0f)
        .addCustomAction(BACK, context.getString(R.string.qn_listen_earlier), android.R.drawable.ic_media_rew)
        .addCustomAction(FORWARD, context.getString(R.string.qlottoe_playback_forward_10s), android.R.drawable.ic_media_ff)
        .build()
    }

    fun notification(context: Context, token: String, session: MediaSession.Token, state: Playback): Notification {
      fun pending(name: String) = PendingIntent.getService(
        context, 0, command(context, token, name), PendingIntent.FLAG_IMMUTABLE,
      )
      fun action(icon: Int, label: Int, name: String) =
        Notification.Action.Builder(Icon.createWithResource(context, icon), context.getString(label), pending(name)).build()
      val open = Intent(context, QuadernoActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
      val goes = state.going
      return Notification.Builder(context, CHANNEL)
        .setSmallIcon(android.R.drawable.ic_media_play)
        .setContentTitle(context.getString(R.string.qlisten_title))
        .setContentText(context.getString(when {
          state.waiting -> R.string.qlisten_waiting
          goes -> R.string.qlisten_playing
          else -> R.string.qlisten_paused
        }))
        .setCategory(Notification.CATEGORY_TRANSPORT)
        // Nothing here belongs to the note: the commands can stay on the lock screen.
        .setVisibility(Notification.VISIBILITY_PUBLIC)
        .setOngoing(goes || state.waiting)
        .setOnlyAlertOnce(true)
        .setShowWhen(false)
        .setContentIntent(PendingIntent.getActivity(context, NOTIFICATION, open, PendingIntent.FLAG_IMMUTABLE))
        .setDeleteIntent(pending(LEAVE))
        .addAction(action(android.R.drawable.ic_media_rew, R.string.qn_listen_earlier, BACK))
        .addAction(if (goes) action(android.R.drawable.ic_media_pause, R.string.qn_listen_pause, PAUSE)
          else action(android.R.drawable.ic_media_play, R.string.qn_listen_resume, PLAY))
        .addAction(action(android.R.drawable.ic_media_ff, R.string.qlottoe_playback_forward_10s, FORWARD))
        .setStyle(Notification.MediaStyle().setMediaSession(session).setShowActionsInCompactView(0, 1, 2))
        .build()
    }
  }
}
