package dev.pampa.pampanotes.quaderno.capture

import android.content.Context
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Build
import dev.antigravity.fluidengine.audio.FluidMicrophoneFailure
import dev.antigravity.fluidengine.audio.FluidPcmSource

/**
 * During a call, or with the microphone switched off, Android hands over exact silence instead of an error. The engine
 * hears about it when it changes, not when a lesson begins or resumes there: it would record zeros to the end.
 * Some phones turn a quiet room into zeros too, so after a second of them [muted] has the last word.
 */
internal class HeardMicrophone(
  private val source: FluidPcmSource,
  private val muted: () -> Boolean,
) : FluidPcmSource by source {
  private var rate = 0
  private var zeros = 0
  private var taken = false
  override val failure get() = if (taken) FluidMicrophoneFailure.Busy else source.failure

  override fun start(sampleRate: Int): Boolean {
    rate = sampleRate
    zeros = 0
    taken = false
    return source.start(sampleRate)
  }

  override fun read(frame: ShortArray): Int {
    val count = source.read(frame)
    for (i in 0 until count) if (frame[i] != 0.toShort()) {
      zeros = 0
      return count
    }
    zeros += maxOf(count, 0)
    if (zeros < rate) return count
    zeros = 0
    taken = muted()
    return if (taken) -1 else count
  }
}

/**
 * The assistant listens from sources of its own, and is silenced while the lesson is recorded. So is another recorder left
 * open behind it: Android does not say which client is ours, but if one like ours is heard it is not a reason to stop.
 * Before Android 10 only a call tells who has the microphone.
 */
internal fun Context.microphoneMuted(): Boolean {
  val audio = getSystemService(AudioManager::class.java) ?: return false
  if (audio.isMicrophoneMute) return true
  if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
    return audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION
  }
  val ours = audio.activeRecordingConfigurations.filter {
    it.clientAudioSource == MediaRecorder.AudioSource.MIC && it.clientFormat.sampleRate == SAMPLE_RATE
  }
  return ours.isNotEmpty() && ours.all { it.isClientSilenced }
}
