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
  /** Who has the sound now, or waits for it. */
  private class Held(val listener: ListeningRoute.Listener) { var focus: AudioFocusRequest? = null }
  @Volatile private var held: Held? = null
  /** One for the whole listening: news of the headphones already on its way must not find a turn which is gone. */
  private var headphones: BroadcastReceiver? = null

  override fun acquire(listener: ListeningRoute.Listener): ListeningRoute.Turn {
    val next = Held(listener)
    val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
      .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
      // Two voices together: neither is understood.
      .setWillPauseWhenDucked(true)
      .setAcceptsDelayedFocusGain(true)
      .setOnAudioFocusChangeListener { change ->
        // Our own new request also takes the sound from the old one: that is not news.
        if (held === next) when (change) {
          AudioManager.AUDIOFOCUS_GAIN -> listener.returned()
          AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> listener.lent()
          AudioManager.AUDIOFOCUS_LOSS -> listener.lost()
        }
      }.build()
    next.focus = request
    val before = held
    held = next
    try {
      if (headphones == null) {
        val receiver = object : BroadcastReceiver() {
          override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) held?.listener?.lost()
          }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
          ContextCompat.RECEIVER_NOT_EXPORTED)
        headphones = receiver
      }
      val answer = manager.requestAudioFocus(request)
      before?.abandon()
      if (answer == AudioManager.AUDIOFOCUS_REQUEST_FAILED) {
        release()
        return ListeningRoute.Turn.NEVER
      }
      return if (answer == AudioManager.AUDIOFOCUS_REQUEST_DELAYED) ListeningRoute.Turn.LATER else ListeningRoute.Turn.NOW
    } catch (error: Exception) {
      before?.abandon()
      release()
      throw error
    }
  }

  private fun Held.abandon() {
    focus?.let { request -> runCatching { manager.abandonAudioFocusRequest(request) } }
    focus = null
  }

  override fun release() {
    val old = held
    held = null
    headphones?.let { receiver -> runCatching { context.unregisterReceiver(receiver) } }
    headphones = null
    old?.abandon()
  }
}
