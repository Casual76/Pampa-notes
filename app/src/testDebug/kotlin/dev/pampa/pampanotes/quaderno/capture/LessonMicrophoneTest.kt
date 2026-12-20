package dev.pampa.pampanotes.quaderno.capture

import android.Manifest
import android.app.ActivityManager
import android.app.Application
import android.app.Notification
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Looper
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.voice.WaveDrafts
import dev.pampa.pampanotes.quaderno.CountingMicrophone
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioRecord
import org.robolectric.shadows.ShadowPowerManager

/** Lotto AW · The microphone of a whole lesson: taken away, given back, commanded from two places at once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LessonMicrophoneTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val audio = app.getSystemService(AudioManager::class.java)
  private val part = "lezione"
  private val directory = File(app.filesDir, "voice-drafts").apply { mkdirs() }
  private val wave = File(directory, "$part.wav")
  private val service = Robolectric.buildService(NotebookCaptureService::class.java).create()
  @Volatile private var voice: Short = 0

  @Before fun prepare() {
    shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
    shadowOf(app.getSystemService(ActivityManager::class.java)).setProcesses(listOf(
      ActivityManager.RunningAppProcessInfo().apply {
        pid = Process.myPid(); importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
      }))
    // The microphone of the phone, ten times faster than the lesson.
    ShadowAudioRecord.setSource(object : ShadowAudioRecord.AudioRecordSource {
      override fun readInShortArray(data: ShortArray, offset: Int, size: Int, blocking: Boolean): Int {
        Thread.sleep(2); data.fill(voice, offset, offset + size); return size
      }
    })
  }
  @After fun close() = runBlocking {
    NotebookCapture.finish(part)
    until { notebookRecorder.session(part) == null }
    NotebookCapture.release(part)
    audio.isMicrophoneMute = false
    ShadowAudioRecord.clearSource()
    service.destroy()
    Unit
  }

  private suspend fun until(done: () -> Boolean) = withTimeout(10_000) {
    while (!done()) { shadowOf(Looper.getMainLooper()).idle(); delay(2) }
  }
  private suspend fun until(phase: MicPhase) = until { NotebookCapture.state.value.phase == phase }
  private suspend fun listen(ms: Long) { val from = NotebookCapture.elapsedMs(); until { NotebookCapture.elapsedMs() >= from + ms } }

  /** As «Registra lezione» does, up to the first sound. */
  private suspend fun CoroutineScope.record() {
    val started = async(Dispatchers.IO) { NotebookCapture.start(app, part, wave) }
    var request: android.content.Intent? = null
    until { request = request ?: shadowOf(app).nextStartedService; request != null }
    service.get().onStartCommand(request, 0, 1)
    until { started.isCompleted }
    assertTrue(started.await())
  }

  @Test fun aMicrophoneSwitchedOffDoesNotRecordSilenceForTheWholeLesson() = runBlocking {
    audio.isMicrophoneMute = true
    record()
    until { NotebookCapture.state.value.phase == MicPhase.PAUSED || NotebookCapture.elapsedMs() > 5_000 }
    assertEquals(MicPhase.PAUSED, NotebookCapture.state.value.phase)
    assertTrue("as after a call", NotebookCapture.state.value.interrupted)
    assertTrue(NotebookCapture.elapsedMs() <= 1_100)
    // Still off: resuming says it again instead of going on in silence.
    NotebookCapture.resume(part); until(MicPhase.RECORDING); until(MicPhase.PAUSED)
    assertTrue(NotebookCapture.state.value.interrupted)
    audio.isMicrophoneMute = false
    voice = 900
    NotebookCapture.resume(part); until(MicPhase.RECORDING); listen(2_000)
    assertEquals(MicPhase.RECORDING, NotebookCapture.state.value.phase)
    NotebookCapture.finish(part); until(MicPhase.STOPPED)
    // Twice 49 blocks of 20 ms: the one which fills the second of zeros is not kept.
    assertTrue(checkNotNull(WaveDrafts(directory).inspect(part)).durationMs >= 3_960)
  }

  @Test fun aLessonBegunDuringACallWaitsForTheMicrophone() = runBlocking {
    fun silenced(source: Int) = shadowOf(audio).createActiveRecordingConfiguration(7, source, "").also {
      AudioRecordingConfiguration::class.java.getDeclaredField("mClientSilenced").apply { isAccessible = true }.set(it, true)
    }
    shadowOf(audio).setActiveRecordingConfigurations(listOf(silenced(MediaRecorder.AudioSource.MIC)), false)
    record()
    until { NotebookCapture.state.value.phase == MicPhase.PAUSED || NotebookCapture.elapsedMs() > 5_000 }
    assertEquals(MicPhase.PAUSED, NotebookCapture.state.value.phase)
    // Only the assistant is silenced, by this very lesson, and the room is so quiet that the phone writes zeros.
    shadowOf(audio).setActiveRecordingConfigurations(listOf(silenced(MediaRecorder.AudioSource.VOICE_RECOGNITION)), false)
    NotebookCapture.resume(part); until(MicPhase.RECORDING); listen(4_000)
    assertEquals(MicPhase.RECORDING, NotebookCapture.state.value.phase)
  }

  private fun client(session: Int, source: Int, silenced: Boolean) = shadowOf(audio).createActiveRecordingConfiguration(session, source, "").also {
    AudioRecordingConfiguration::class.java.getDeclaredField("mClientSilenced").apply { isAccessible = true }.set(it, silenced)
  }
  private suspend fun verdict(): MicPhase {
    until { NotebookCapture.state.value.phase == MicPhase.PAUSED || NotebookCapture.elapsedMs() > 5_000 }
    return NotebookCapture.state.value.phase
  }

  /** The microphone is ours: the silenced one is another recorder, left open behind this lesson. The room is quiet. */
  @Test fun anotherRecorderSilencedByTheLessonDoesNotStopIt() = runBlocking {
    shadowOf(audio).setActiveRecordingConfigurations(listOf(
      client(7, MediaRecorder.AudioSource.MIC, false), client(8, MediaRecorder.AudioSource.MIC, true)), false)
    record()
    assertEquals(MicPhase.RECORDING, verdict())
  }
  /** The other recorder has the microphone, this lesson has not. */
  @Test fun aRecorderWhichTookTheMicrophoneStopsTheLesson() = runBlocking {
    shadowOf(audio).setActiveRecordingConfigurations(listOf(
      client(7, MediaRecorder.AudioSource.MIC, true), client(8, MediaRecorder.AudioSource.CAMCORDER, false)), false)
    record()
    assertEquals(MicPhase.PAUSED, verdict())
  }
  /** Android 8 does not say who is silenced. */
  @Config(sdk = [26]) @Test fun aLessonBegunDuringACallOnAndroid8() = runBlocking {
    audio.mode = AudioManager.MODE_IN_CALL
    record()
    assertEquals(MicPhase.PAUSED, verdict())
  }
  @Config(sdk = [26]) @Test fun aQuietRoomOnAndroid8GoesOn() = runBlocking {
    record()
    assertEquals(MicPhase.RECORDING, verdict())
  }

  /** Whatever Android says of the microphone, a voice with short silences is being heard. */
  @Test fun aVoiceWithShortSilencesIsNeverPaused() = runBlocking {
    audio.isMicrophoneMute = true
    var reads = 0
    ShadowAudioRecord.setSource(object : ShadowAudioRecord.AudioRecordSource {
      override fun readInShortArray(data: ShortArray, offset: Int, size: Int, blocking: Boolean): Int {
        // Half a second of voice, half a second of nothing.
        Thread.sleep(2); data.fill(if (reads++ / 25 % 2 == 0) 900 else 0, offset, offset + size); return size
      }
    })
    record()
    assertEquals(MicPhase.RECORDING, verdict())
  }

  // ---------- Lotto BA · The phone gives the microphone back ----------

  /** As an app which starts to play, or the ring of a call. */
  private fun loseFocus(change: Int = AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
    val request = shadowOf(audio).lastAudioFocusRequest.audioFocusRequest
    val listener = request.javaClass.getMethod("getOnAudioFocusChangeListener").invoke(request) as AudioManager.OnAudioFocusChangeListener
    listener.onAudioFocusChange(change)
  }
  private suspend fun stays(phase: MicPhase, ms: Long) {
    val end = System.nanoTime() + ms * 1_000_000
    while (System.nanoTime() < end) {
      shadowOf(Looper.getMainLooper()).idle(); delay(20)
      assertEquals(phase, NotebookCapture.state.value.phase)
    }
  }
  private val awake get() = ShadowPowerManager.getLatestWakeLock()?.isHeld == true

  private suspend fun CoroutineScope.afterACall() {
    voice = 900
    record(); listen(500)
    assertFalse(awake)
    audio.mode = AudioManager.MODE_RINGTONE
    loseFocus(); until(MicPhase.PAUSED)
    assertTrue(NotebookCapture.state.value.waiting)
    assertTrue("with the screen off too", awake)
    audio.mode = AudioManager.MODE_IN_CALL
    val heard = NotebookCapture.elapsedMs()
    stays(MicPhase.PAUSED, 3_500)
    audio.mode = AudioManager.MODE_NORMAL
    until(MicPhase.RECORDING)
    assertTrue(NotebookCapture.state.value.run { awayMs >= 5_000 && !waiting && !interrupted })
    listen(500)
    assertFalse(awake)
    assertEquals(app.getString(R.string.qcapture_went_on),
      shadowOf(service.get()).lastForegroundNotification.extras.getString(Notification.EXTRA_TEXT))
    NotebookCapture.finish(part); until(MicPhase.STOPPED)
    assertTrue(checkNotNull(WaveDrafts(directory).inspect(part)).durationMs >= heard + 500)
  }
  @Test fun afterACallTheLessonGoesOnByItself() = runBlocking { afterACall() }
  @Config(sdk = [26]) @Test fun afterACallTheLessonGoesOnByItselfOnAndroid8() = runBlocking { afterACall() }

  @Test fun aLessonPausedByHandDuringTheCallStaysPaused() = runBlocking {
    voice = 900
    record(); listen(300)
    audio.mode = AudioManager.MODE_IN_CALL
    loseFocus(); until(MicPhase.PAUSED)
    NotebookCapture.pause(part); until { !NotebookCapture.state.value.waiting }
    assertFalse(awake)
    audio.mode = AudioManager.MODE_NORMAL
    stays(MicPhase.PAUSED, 4_500)
    assertFalse("a pause of one's own", NotebookCapture.state.value.interrupted)
    NotebookCapture.resume(part); until(MicPhase.RECORDING)
    assertEquals(0, NotebookCapture.state.value.awayMs)
  }

  @Test fun aVideoEndsAndTheLessonGoesOn() = runBlocking {
    voice = 900
    record(); listen(300)
    shadowOf(audio).setIsMusicActive(true)
    loseFocus(AudioManager.AUDIOFOCUS_LOSS); until(MicPhase.PAUSED)
    stays(MicPhase.PAUSED, 3_500)
    shadowOf(audio).setIsMusicActive(false)
    until(MicPhase.RECORDING)
  }

  /** On before the lesson, which had stopped it: Android gives it the sound back as soon as the call ends. */
  @Test fun theMusicOfBeforeTheLessonDoesNotHoldIt() = runBlocking {
    voice = 900
    record(); listen(300)
    audio.mode = AudioManager.MODE_IN_CALL
    loseFocus(); until(MicPhase.PAUSED)
    stays(MicPhase.PAUSED, 2_500)
    shadowOf(audio).setIsMusicActive(true); audio.mode = AudioManager.MODE_NORMAL
    until(MicPhase.RECORDING)
  }

  @Test fun aCallDuringAVideoLeavesTheVideo() = runBlocking {
    voice = 900
    record(); listen(300)
    shadowOf(audio).setIsMusicActive(true)
    loseFocus(AudioManager.AUDIOFOCUS_LOSS); until(MicPhase.PAUSED)
    stays(MicPhase.PAUSED, 1_500)
    shadowOf(audio).setIsMusicActive(false); audio.mode = AudioManager.MODE_IN_CALL
    stays(MicPhase.PAUSED, 1_500)
    shadowOf(audio).setIsMusicActive(true); audio.mode = AudioManager.MODE_NORMAL
    stays(MicPhase.PAUSED, 3_500)
    shadowOf(audio).setIsMusicActive(false)
    until(MicPhase.RECORDING)
  }

  /** A voice message in another app: the microphone is not taken back while it is being recorded. */
  @Test fun anotherRecorderIsWaitedFor() = runBlocking {
    voice = 900
    record(); listen(300)
    shadowOf(audio).setActiveRecordingConfigurations(listOf(client(8, MediaRecorder.AudioSource.MIC, false)), false)
    loseFocus(); until(MicPhase.PAUSED)
    stays(MicPhase.PAUSED, 3_500)
    // Only the assistant which waits for its name is left.
    shadowOf(audio).setActiveRecordingConfigurations(listOf(client(9, 1999, false)), false)
    until(MicPhase.RECORDING)
  }

  /** From the panel of the phone, which says it to nobody: trying again would ask to switch it on at every attempt. */
  @Test fun aMicrophoneSwitchedOffFromThePanelWaitsForWhoSwitchedItOff() = runBlocking {
    shadowOf(audio).setActiveRecordingConfigurations(listOf(client(7, MediaRecorder.AudioSource.MIC, true)), false)
    record(); until(MicPhase.PAUSED)
    shadowOf(audio).setActiveRecordingConfigurations(emptyList(), false)
    val heard = NotebookCapture.elapsedMs()
    stays(MicPhase.PAUSED, 4_500)
    assertTrue(NotebookCapture.state.value.run { interrupted && !waiting })
    assertEquals("no more silence in the lesson", heard, NotebookCapture.elapsedMs())
    assertFalse(awake)
    voice = 900
    NotebookCapture.resume(part); until(MicPhase.RECORDING); listen(1_500)
    assertEquals(MicPhase.RECORDING, NotebookCapture.state.value.phase)
  }

  /** Android leaves a notice in the queue also after we stopped listening: the switch must not be forgotten for it. */
  @Test fun theSwitchOfThePanelIsToldTwice() = runBlocking {
    voice = 900
    record(); listen(300)
    val field = shadowOf(audio).javaClass.getDeclaredField("audioRecordingCallbacks").apply { isAccessible = true }
    val notice = (field.get(shadowOf(audio)) as Collection<*>).single() as AudioManager.AudioRecordingCallback
    val session = notice.javaClass.declaredFields.single { it.type == Int::class.javaPrimitiveType }.apply { isAccessible = true }.getInt(notice)
    val ours = mutableListOf(client(session, MediaRecorder.AudioSource.MIC, true))
    shadowOf(audio).setActiveRecordingConfigurations(ours, false)
    notice.onRecordingConfigChanged(ours)
    shadowOf(audio).setActiveRecordingConfigurations(emptyList(), false)
    notice.onRecordingConfigChanged(ours)
    until(MicPhase.PAUSED)
    stays(MicPhase.PAUSED, 4_500)
    assertFalse(NotebookCapture.state.value.waiting)
  }

  /** The sound is over before anybody looks, and Android lists no recorder. */
  @Test fun aShortSoundIsEnough() = runBlocking {
    voice = 900
    record(); listen(300)
    loseFocus(); until(MicPhase.PAUSED); until(MicPhase.RECORDING)
  }

  /** The mode of the phone stays normal: only who plays says what it is. */
  @Test fun anAlarmIsWaitedFor() = runBlocking {
    voice = 900
    record(); listen(300)
    shadowOf(audio).setActivePlaybackConfigurationsFor(listOf(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()))
    loseFocus(); until(MicPhase.PAUSED)
    stays(MicPhase.PAUSED, 3_500)
    shadowOf(audio).setActivePlaybackConfigurationsFor(emptyList())
    until(MicPhase.RECORDING)
  }

  /** Muted by another app, not from the panel: Android says when it ends. */
  @Test fun aMicrophoneMutedByAnotherAppIsWaitedFor() = runBlocking {
    audio.isMicrophoneMute = true
    record(); until(MicPhase.PAUSED)
    stays(MicPhase.PAUSED, 3_500)
    voice = 900; audio.isMicrophoneMute = false
    until(MicPhase.RECORDING)
  }

  @Test fun pauseAndResumeInARowLoseAndRepeatNothing() = runBlocking {
    val mic = CountingMicrophone()
    val started = async(Dispatchers.IO) {
      notebookRecorder.start(part, wave, app.filesDir, { true }, { it.confirm { delay(1) } }) { mic }
    }
    until { started.isCompleted }
    // The bar of the note and the notification, each tapped in haste.
    coroutineScope {
      repeat(2) { hand ->
        launch(Dispatchers.Default) {
          repeat(40) {
            if ((it + hand) % 2 == 0) NotebookCapture.pause(part) else NotebookCapture.resume(part)
            delay((it * 7L + hand * 5) % 13)
          }
        }
      }
    }
    NotebookCapture.resume(part); until(MicPhase.RECORDING); listen(100)
    NotebookCapture.pause(part); NotebookCapture.finish(part); NotebookCapture.finish(part); NotebookCapture.resume(part)
    until(MicPhase.STOPPED)
    val bytes = wave.readBytes()
    val samples = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val count = (bytes.size - 44) / 2
    assertEquals(mic.heard, count.toLong())
    for (i in 0 until count) assertEquals("sample $i", (i % CountingMicrophone.PERIOD).toShort(), samples.getShort(44 + i * 2))
    assertEquals(count / 16L, NotebookCapture.state.value.durationMs)
  }

  @Test fun aNotificationWhichIsRefusedDoesNotEndTheLesson() = runBlocking {
    val started = async(Dispatchers.IO) {
      notebookRecorder.start(part, wave, app.filesDir, { true }, { it.confirm { error("Refused") } }) { CountingMicrophone() }
    }
    until { started.isCompleted }
    assertTrue(started.await())
    listen(300)
    NotebookCapture.pause(part); until(MicPhase.PAUSED)
    NotebookCapture.resume(part); until(MicPhase.RECORDING); listen(300)
    NotebookCapture.finish(part); until(MicPhase.STOPPED)
  }
}
