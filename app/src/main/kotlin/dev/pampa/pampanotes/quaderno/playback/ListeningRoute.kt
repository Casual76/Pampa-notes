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
  fun acquire(onLoss: () -> Unit): Boolean
  fun release()
}

internal class AndroidListeningRoute(private val context: Context) : ListeningRoute {
  private val manager by lazy { requireNotNull(context.getSystemService(AudioManager::class.java)) }
  private var focus: AudioFocusRequest? = null
  @Volatile private var route: BroadcastReceiver? = null

  override fun acquire(onLoss: () -> Unit): Boolean {
    if (focus != null) return true
    val receiver = object : BroadcastReceiver() {
      override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && route === this) onLoss()
      }
    }
    val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
      .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
      .setWillPauseWhenDucked(true)
      .setOnAudioFocusChangeListener { change ->
        if (change < 0 && route === receiver) onLoss()
      }.build()
    route = receiver
    try {
      ContextCompat.registerReceiver(context, receiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
        ContextCompat.RECEIVER_NOT_EXPORTED)
      if (manager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
        release()
        return false
      }
      focus = request
      return true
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
