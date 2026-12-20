package dev.pampa.pampanotes.quaderno

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.media.AudioManager
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.quaderno.capture.MicPhase
import dev.pampa.pampanotes.quaderno.capture.NotebookCapture
import java.io.File
import java.util.UUID
import kotlinx.coroutines.delay
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Lotto BA · A lesson, the phone rings out, the call ends. The recorder, the microphone and the call are those of Android:
 * the modem of the emulator answers by itself. Only on an emulator, which pays for no call.
 */
class LottoBACallDeviceTest : LongNoteDeviceBench() {
  private val state get() = NotebookCapture.state.value

  private fun shell(command: String): String {
    val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
    return ParcelFileDescriptor.AutoCloseInputStream(output).bufferedReader().use { it.readText() }
  }

  @Test fun ba01TheVoiceGoesOnAfterACall() = probe("BA01", generate = false) {
    assumeTrue(emulated)
    val real = context.baseContext
    val part = "ba01-${UUID.randomUUID()}"
    val wave = File(real.filesDir, "voice-drafts/$part.wav").apply { parentFile!!.mkdirs() }
    fun told() = real.getSystemService(NotificationManager::class.java).activeNotifications
      .mapNotNull { it.notification.extras.getCharSequence("android.text")?.toString() }
    fun wait(what: String, seconds: Int = 120, done: () -> Boolean) {
      val end = SystemClock.elapsedRealtime() + seconds * 1_000L
      while (!done()) {
        check(SystemClock.elapsedRealtime() < end) { "$what: $state ${told()}" }
        SystemClock.sleep(100)
      }
    }
    fun call() {
      shell("am start -a android.intent.action.CALL -d tel:5550142")
      wait("the call takes the microphone") { state.phase == MicPhase.PAUSED }
    }
    // Without a call that key turns the screen off, and whatever runs next finds no window.
    fun hangUp() {
      if (real.getSystemService(AudioManager::class.java).mode != AudioManager.MODE_NORMAL) shell("input keyevent KEYCODE_ENDCALL")
    }

    shell("pm grant ${real.packageName} android.permission.RECORD_AUDIO")
    try {
      ActivityScenario.launch<QuadernoActivity>(
        Intent(Intent.ACTION_MAIN).setComponent(ComponentName(real, QuadernoActivity::class.java)),
      ).use {
        // The service has three seconds to come forward. Without acceleration a single frame of the app can take longer:
        // whoever sees that the recording did not begin touches again.
        var opened = false
        for (attempt in 1..12) {
          InstrumentationRegistry.getInstrumentation().waitForIdleSync()
          opened = NotebookCapture.start(real, part, wave)
          if (opened) break
          NotebookCapture.release(part)
          wave.delete()
          delay(5_000)
        }
        assertTrue("the microphone opens: $state", opened)
        wait("the voice grows") { NotebookCapture.elapsedMs() >= 3_000 }

        call()
        wait("it says that it waits") { state.waiting && real.getString(R.string.qcapture_waiting) in told() }
        val before = NotebookCapture.elapsedMs()
        // As long as the call lasts nothing starts again.
        val end = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < end) {
          assertEquals(MicPhase.PAUSED, state.phase)
          SystemClock.sleep(200)
        }
        assertEquals(before, NotebookCapture.elapsedMs())
        hangUp()
        wait("it goes on by itself") { state.phase == MicPhase.RECORDING }
        val away = state.awayMs
        assertTrue("$away", away >= 15_000)
        wait("it says that it went on") { real.getString(R.string.qcapture_went_on) in told() }
        wait("the voice grows again") { NotebookCapture.elapsedMs() >= before + 3_000 }

        // «Resta in pausa» while the call is still there.
        call()
        NotebookCapture.pause(part)
        wait("it does not wait any more") { state.phase == MicPhase.PAUSED && !state.waiting }
        hangUp()
        val quiet = NotebookCapture.elapsedMs()
        SystemClock.sleep(12_000)
        assertEquals(MicPhase.PAUSED, state.phase)
        assertEquals(quiet, NotebookCapture.elapsedMs())

        NotebookCapture.finish(part)
        wait("the end") { state.phase == MicPhase.STOPPED || state.phase == MicPhase.FAILED }
        assertEquals(MicPhase.STOPPED, state.phase)
        assertEquals("one file with all the voice", 44 + quiet * 32, wave.length(), 32L * 200)
        report("phase=verified awayMs=$away heardMs=$quiet calls=2 wentOn=1 stayed=1")
      }
    } finally {
      hangUp()
      shell("input keyevent KEYCODE_WAKEUP")
      NotebookCapture.finish(part)
      val end = SystemClock.elapsedRealtime() + 20_000
      while (state.partId == part && state.phase != MicPhase.STOPPED && state.phase != MicPhase.FAILED &&
        SystemClock.elapsedRealtime() < end) SystemClock.sleep(100)
      NotebookCapture.release(part)
      wave.delete()
    }
  }

  private fun assertEquals(message: String, expected: Long, actual: Long, tolerance: Long) =
    assertTrue("$message: $expected, $actual", actual in expected - tolerance..expected + tolerance)
}
