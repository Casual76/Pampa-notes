package dev.pampa.pampanotes.quaderno.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.core.content.ContextCompat

internal interface ListeningRoute {
  /** [LATER]: a call has the sound now, and the phone says when it is over. */
  enum class Turn { NOW, LATER, NEVER }

  /** Called from any thread. */
  interface Listener {
    /** Another player, or headphones pulled out: only the person decides to go on. */
    fun lost()
    /** A message which chimes, a call, a direction of the navigator: the sound comes back. */
    fun lent()
    fun returned()
  }

  /** Asked again while a turn is still held, the new one takes its place without a gap. */
  fun acquire(listener: Listener): Turn
  fun release()
}

internal class AndroidListeningRoute(private val context: Context) : ListeningRoute {
  private val manager by lazy { requireNotNull(context.getSystemService(AudioManager::class.java)) }
  private var focus: AudioFocusRequest? = null
  @Volatile private var route: BroadcastReceiver? = null

  override fun acquire(listener: ListeningRoute.Listener): ListeningRoute.Turn {
    val receiver = object : BroadcastReceiver() {
      override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && route === this) listener.lost()
      }
    }
    val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
      .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
      // Two voices together: neither is understood.
      .setWillPauseWhenDucked(true)
      .setAcceptsDelayedFocusGain(true)
      .setOnAudioFocusChangeListener { change ->
        if (route === receiver) when (change) {
          AudioManager.AUDIOFOCUS_GAIN -> listener.returned()
          AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> listener.lent()
          AudioManager.AUDIOFOCUS_LOSS -> listener.lost()
        }
      }.build()
    try {
      // The new one listens before the old one stops: headphones pulled out in between are heard by one of them.
      ContextCompat.registerReceiver(context, receiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
        ContextCompat.RECEIVER_NOT_EXPORTED)
      val old = route
      route = receiver
      if (old != null) runCatching { context.unregisterReceiver(old) }
      val answer = manager.requestAudioFocus(request)
      if (answer == AudioManager.AUDIOFOCUS_REQUEST_FAILED) {
        release()
        return ListeningRoute.Turn.NEVER
      }
      val previous = focus
      focus = request
      if (previous != null) runCatching { manager.abandonAudioFocusRequest(previous) }
      return if (answer == AudioManager.AUDIOFOCUS_REQUEST_DELAYED) ListeningRoute.Turn.LATER else ListeningRoute.Turn.NOW
    } catch (error: Exception) {
      release()
      throw error
    }
  }

  override fun release() {
    val old = route
    route = null
    if (old != null) runCatching { context.unregisterReceiver(old) }
    val previous = focus
    focus = null
    if (previous != null) runCatching { manager.abandonAudioFocusRequest(previous) }
  }
}
