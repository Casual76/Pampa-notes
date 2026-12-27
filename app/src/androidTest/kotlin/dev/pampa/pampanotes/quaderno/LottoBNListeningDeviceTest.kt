package dev.pampa.pampanotes.quaderno

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.playback.NotebookListeningService
import dev.pampa.pampanotes.quaderno.playback.NotebookPlayer
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Lotto BN · A lesson goes on behind another app, with the screen off, after a chime and after a call, and obeys the
 * headphones. The service, the sound and the call are those of Android. The voice is silence. Only on an emulator.
 */
class LottoBNListeningDeviceTest : LongNoteDeviceBench() {
  private fun shell(command: String): String {
    val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
    return ParcelFileDescriptor.AutoCloseInputStream(output).bufferedReader().use { it.readText() }
  }

  @Test fun bn01TheLessonGoesOnBehindAnotherApp() = probe("BN01", generate = false) {
    assumeTrue(emulated)
    val real = context.baseContext
    val sound = real.getSystemService(AudioManager::class.java)
    val screen = real.getSystemService(PowerManager::class.java)
    val store = NotebookStore(library)
    val voice = File(context.cacheDir, "lesson.wav")
    val part = silence(voice, minutes = 15)
    val note = store.save(NotebookDocument(recordings = listOf(Recording(parts = listOf(part)))), mapOf(part.asset.sha256 to voice))
    val player = NotebookPlayer(real, store)
    val state = { player.state.value }
    fun told() = real.getSystemService(NotificationManager::class.java).activeNotifications
      .mapNotNull { it.notification.extras.getCharSequence("android.text")?.toString() }
    fun wait(what: String, seconds: Int = 120, done: () -> Boolean) {
      val end = SystemClock.elapsedRealtime() + seconds * 1_000L
      while (!done()) {
        check(SystemClock.elapsedRealtime() < end) { "$what: ${state()} ${told()}" }
        SystemClock.sleep(100)
      }
    }
    /** The voice is really going, not only said to be. */
    fun hears(what: String) {
      wait("$what: it plays") { state().playing }
      val from = state().positionMs
      wait("$what: it grows") { state().playing && state().positionMs >= from + 2_000 }
    }
    fun hangUp() {
      if (sound.mode != AudioManager.MODE_NORMAL) shell("input keyevent KEYCODE_ENDCALL")
    }
    try {
      ActivityScenario.launch<QuadernoActivity>(
        Intent(Intent.ACTION_MAIN).setComponent(ComponentName(real, QuadernoActivity::class.java)),
      ).use { app ->
        // The library is drawn once its notes have been read. A slow emulator needs more for that than Android 8 gives a service to answer.
        wait("the library is read") {
          var read = false
          app.onActivity { read = ViewModelProvider(it)[QuadernoViewModel::class.java].run { libraryRead && !busy } }
          read
        }
        var calm = 0
        wait("the app rests") {
          val from = SystemClock.elapsedRealtime()
          InstrumentationRegistry.getInstrumentation().runOnMainSync {}
          calm = if (SystemClock.elapsedRealtime() - from < 300) calm + 1 else 0
          calm >= 10
        }
        player.play(note, part.id)
        hears("in front")
        wait("the phone accepts it") { NotebookListeningService.keep(real, player); NotebookListeningService.keeps(player) }
        wait("it is in the notifications") { real.getString(R.string.qlisten_playing) in told() }

        shell("input keyevent KEYCODE_HOME")
        SystemClock.sleep(3_000)
        hears("behind the launcher")
        shell("input keyevent KEYCODE_SLEEP")
        wait("the screen is off") { !screen.isInteractive }
        SystemClock.sleep(10_000)
        hears("with the screen off")
        shell("input keyevent KEYCODE_WAKEUP")

        // Another client of the same sound, as a message which chimes.
        val chime = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
          .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build())
          .setOnAudioFocusChangeListener {}.build()
        assertEquals(AudioManager.AUDIOFOCUS_REQUEST_GRANTED, sound.requestAudioFocus(chime))
        wait("it gives way") { state().waiting && !state().playing }
        val under = state().positionMs
        SystemClock.sleep(2_000)
        assertEquals("nothing is lost under the chime", under, state().positionMs)
        sound.abandonAudioFocusRequest(chime)
        hears("after the chime")

        shell("am start -a android.intent.action.CALL -d tel:5550142")
        wait("the call takes the sound") { state().waiting && !state().playing }
        wait("it says so") { real.getString(R.string.qlisten_waiting) in told() }
        val before = state().positionMs
        SystemClock.sleep(8_000)
        assertEquals("the call is not covered", before, state().positionMs)
        hangUp()
        hears("after the call")

        shell("input keyevent KEYCODE_MEDIA_PAUSE")
        wait("the headphones pause it") { !state().playing && !state().waiting }
        wait("it says that it is paused") { real.getString(R.string.qlisten_paused) in told() }
        shell("input keyevent KEYCODE_MEDIA_PLAY")
        hears("the headphones resume it")

        player.stop()
        wait("nothing stays") { !NotebookListeningService.keeps(player) &&
          told().none { it == real.getString(R.string.qlisten_playing) || it == real.getString(R.string.qlisten_paused) } }
        report("phase=verified behind=1 screenOff=1 chime=1 call=1 keys=2 left=0")
      }
    } finally {
      hangUp()
      shell("input keyevent KEYCODE_WAKEUP")
      player.close()
    }
  }

  private fun silence(voice: File, minutes: Int): RecordingPart {
    val rate = 16_000
    val size = minutes * 60 * rate * 2
    RandomAccessFile(voice, "rw").use { file ->
      file.write(ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".encodeToByteArray()); putInt(36 + size); put("WAVEfmt ".encodeToByteArray()); putInt(16)
        putShort(1); putShort(1); putInt(rate); putInt(rate * 2); putShort(2); putShort(16)
        put("data".encodeToByteArray()); putInt(size)
      }.array())
      file.setLength(size + 44L)
    }
    return RecordingPart("lesson", Asset(NotebookArchive.sha256(voice), voice.length(), "audio/wav"), minutes * 60_000L)
  }
}
