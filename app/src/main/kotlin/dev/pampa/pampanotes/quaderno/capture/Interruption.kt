package dev.pampa.pampanotes.quaderno.capture

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager

/** What the phone knows of its microphone, besides the sound which comes out of it. */
internal interface PhoneAudio {
  /** Somebody has the microphone or the sound, and will give them back: a call, another recorder, a video. */
  fun taken(): Boolean

  /** Our microphone, still open, is silent for everybody and nobody has it: it was switched off from the panel of the phone. */
  fun switchedOff(): Boolean

  /** With the screen off nobody would be there to see a call end. */
  fun stayAwake(awake: Boolean) = Unit
}

/**
 * A lesson which the phone paused goes on by itself when the microphone is free: after a call nobody thinks of «Riprendi».
 * Never after «Pausa», never against the microphone switch, never [LIMIT] later, when the lesson is over.
 */
internal class Interruption(
  private val phone: PhoneAudio?,
  private val settle: Long = SETTLE,
  private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
  private var since: Long? = null
  /** Where the voice was lost, also if it came back for a moment: the hour and the gap are counted from here. */
  private var lost = 0L
  private var free: Long? = null
  private var resumed: Long? = null
  private var patience = settle
  /** «Pausa»: who asked for it does not want to be recorded after the call. */
  var held = false
    private set
  private var blamed = false
  @Volatile private var off = false
  var waiting = false
    private set
  /** How long the voice was away, the last time it came back by itself. */
  var awayMs = 0L
    private set

  /** Asked while our microphone is still open: closed, the phone does not say it any more, and a late notice says nothing. */
  fun arrived() {
    if (runCatching { phone?.switchedOff() }.getOrNull() == true) off = true
  }

  fun pausedByHand() {
    held = true
    awayMs = 0L
  }

  fun resumedByHand() {
    held = false
    off = false
    resumed = null
    awayMs = 0L
    leave()
  }

  /** One look a second. True when it is time to open the microphone again. */
  fun look(interrupted: Boolean): Boolean {
    val phone = phone ?: return false
    if (!interrupted) {
      leave()
      return false
    }
    val time = now()
    val from = since ?: time.also {
      since = it
      awayMs = 0L
      // Taken away again at once, it waits longer and longer: two apps must not fight over the microphone.
      if (resumed.let { last -> last == null || time - last >= STEADY }) {
        patience = settle
        lost = time
      }
    }
    // A phone which does not answer is not a reason to end the lesson, nor to open the microphone.
    val taken = runCatching { phone.taken() }.getOrDefault(true)
    // Not at once: the phone may still be counting our own microphone, just closed.
    blamed = blamed || taken && time - from >= 1_000
    waiting = !held && (blamed || !off) && time - lost < LIMIT
    stayAwake(waiting)
    if (!waiting || taken) {
      free = null
      return false
    }
    if (time - (free ?: time.also { free = it }) < patience) return false
    free = null
    off = false
    resumed = time
    patience = (patience * 2).coerceAtMost(PATIENCE)
    awayMs = time - lost
    return true
  }

  fun leave() {
    if (since == null) return
    since = null
    free = null
    blamed = false
    waiting = false
    stayAwake(false)
  }

  private fun stayAwake(awake: Boolean) {
    runCatching { phone?.stayAwake(awake) }
  }

  companion object {
    const val SETTLE = 2_000L
    const val STEADY = 10_000L
    const val PATIENCE = 60_000L
    const val LIMIT = 60 * 60_000L
  }
}

internal class AndroidPhoneAudio(context: Context) : PhoneAudio {
  private val audio = context.getSystemService(AudioManager::class.java)
  private val lock = context.getSystemService(PowerManager::class.java)
    ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pampa:voice")?.apply { setReferenceCounted(false) }

  /** What was heard first in this interruption: a call, or somebody who plays. */
  private var called = false
  private var played = false

  override fun taken(): Boolean {
    val audio = audio ?: return false
    val call = audio.mode != AudioManager.MODE_NORMAL ||
      audio.activePlaybackConfigurations.any { it.audioAttributes.usage in CALLING }
    val playing = audio.isMusicActive
    // The music which was on before the lesson starts again as soon as the call ends: it is not waited for, it stops again.
    if (call) called = true else if (playing && !called) played = true
    return call || playing && played || audio.isMicrophoneMute ||
      audio.activeRecordingConfigurations.any { it.clientAudioSource != HOTWORD }
  }

  override fun switchedOff(): Boolean {
    val audio = audio ?: return false
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || audio.mode != AudioManager.MODE_NORMAL || audio.isMicrophoneMute) return false
    val recorders = audio.activeRecordingConfigurations
    return recorders.isNotEmpty() && recorders.all { it.isClientSilenced }
  }

  @SuppressLint("WakelockTimeout") // Given back as soon as the voice goes on, is paused by hand, or ends.
  override fun stayAwake(awake: Boolean) {
    if (!awake) { called = false; played = false }
    val lock = lock ?: return
    if (awake == lock.isHeld) return
    if (awake) lock.acquire(Interruption.LIMIT) else lock.release()
  }

  private companion object {
    /** MediaRecorder.AudioSource.HOTWORD, hidden: the assistant which waits for its name does not need the microphone. */
    const val HOTWORD = 1999
    /** A music player is already heard by [AudioManager.isMusicActive], which a game left open does not deceive. */
    val CALLING = setOf(
      AudioAttributes.USAGE_ALARM,
      AudioAttributes.USAGE_NOTIFICATION_RINGTONE,
      AudioAttributes.USAGE_VOICE_COMMUNICATION,
      AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING,
    )
  }
}
