package dev.pampa.pampanotes.quaderno

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.quaderno.capture.*
import dev.pampa.pampanotes.quaderno.editor.SideBySide
import dev.pampa.pampanotes.quaderno.editor.elapsedLabel
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Lotto BA · What the bar says while the phone has the microphone, and when the voice goes on by itself. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1280dp-h1280dp-mdpi")
class AfterTheCallTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
  private val desk by lazy {
    SideBySide(rule, ApplicationProvider.getApplicationContext(), { ShadowLooper.idleMainLooper(it, TimeUnit.MILLISECONDS) })
  }
  private val part = "dopo-la-chiamata"
  private val mic = CountingMicrophone()
  private val phone = object : PhoneAudio {
    @Volatile var call = false
    override fun taken() = call
    override fun switchedOff() = false
  }

  private fun tick() = ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS)
  private fun wait(done: () -> Boolean) = rule.waitUntil(20_000L) { tick(); done() }
  private fun phase(expected: MicPhase) = wait { NotebookCapture.state.value.phase == expected }
  private fun told(text: Int, vararg args: Any) =
    rule.onAllNodesWithText(desk.app.getString(text, *args)).fetchSemanticsNodes().isNotEmpty()
  private fun button(text: Int) = rule.onAllNodesWithContentDescription(desk.app.getString(text)).fetchSemanticsNodes().firstOrNull()

  @After fun silence() {
    NotebookCapture.finish(part)
    val end = System.nanoTime() + 5_000_000_000L
    while (NotebookCapture.state.value.phase !in setOf(MicPhase.IDLE, MicPhase.STOPPED, MicPhase.FAILED) && System.nanoTime() < end) tick()
    NotebookCapture.release(part)
  }

  private fun SideBySide.record() {
    val session = model.session!!
    assertTrue(session.reserveRecording(CaptureDraft(partId = part, title = "Lezione")))
    waitForTheFile()
    val wave = File(app.filesDir, "voice-drafts/$part.wav").apply { parentFile!!.mkdirs() }
    CoroutineScope(Dispatchers.IO).async {
      notebookRecorder.start(part, wave, app.filesDir, { true }, { it.confirm {} }, phone) { mic }
    }
    phase(MicPhase.RECORDING)
    wait { NotebookCapture.elapsedMs() >= 100 }; settle()
  }

  private fun call() { phone.call = true; mic.onInterrupted!!.invoke(); phase(MicPhase.PAUSED); desk.settle() }

  @Test fun theBarSaysThatItWaitsAndThenThatItWentOn() = desk.run {
    openBoth(); record()
    assertNull("nothing to hold", button(R.string.qn_record_stay))
    val pause = checkNotNull(button(R.string.qn_record_pause)).boundsInRoot
    call()
    assertTrue(told(R.string.qn_record_waits))
    assertFalse(told(R.string.qn_record_taken))
    // A finger which is coming down on «Riprendi» while the voice comes back must not pause it.
    assertEquals(pause, checkNotNull(button(R.string.qn_record_stay)).boundsInRoot)
    assertFalse(checkNotNull(button(R.string.qn_record_resume)).boundsInRoot.overlaps(pause))
    phone.call = false
    phase(MicPhase.RECORDING); settle()
    val away = NotebookCapture.state.value.awayMs
    assertTrue("$away", away in 2_000..19_000)
    assertTrue(told(R.string.qn_record_went_on, elapsedLabel(away)))
    assertFalse(told(R.string.qn_record_waits))
    assertNull(button(R.string.qn_record_stay))
    // The next pause is of who writes: nothing to say any more.
    NotebookCapture.pause(part); phase(MicPhase.PAUSED); settle()
    assertFalse(told(R.string.qn_record_waits))
    NotebookCapture.resume(part); phase(MicPhase.RECORDING); settle()
    assertFalse(told(R.string.qn_record_went_on, elapsedLabel(away)))
    NotebookCapture.finish(part); phase(MicPhase.IDLE); settle()
    assertNull(model.message)
  }

  /** On a phone the bar has room for a few words: they must be the ones which say what happens. */
  @Config(qualifiers = "it-w360dp-h780dp-xhdpi")
  @Test fun aNarrowBarSaysThatItWaits() = SideBySide(
    rule, ApplicationProvider.getApplicationContext(), { ShadowLooper.idleMainLooper(it, TimeUnit.MILLISECONDS) }, 360, 780,
  ).run {
    start()
    open(model.store.save(NotebookDocument(info = NoteInfo(title = "Lezione", folderId = NoteInfo.ROOT), pages = listOf(NotePage()))))
    record()
    phone.call = true; mic.onInterrupted!!.invoke(); phase(MicPhase.PAUSED); settle()
    val seen = rule.onNodeWithText(app.getString(R.string.qn_record_waits)).fetchSemanticsNode().boundsInRoot.width / density
    assertTrue("$seen dp", seen >= 60)
    NotebookCapture.finish(part); phase(MicPhase.IDLE); settle()
  }

  @Test fun whoWantsToStayPausedStaysPaused() = desk.run {
    openBoth(); record(); call()
    tap(R.string.qn_record_stay); settle()
    wait { !NotebookCapture.state.value.waiting }; settle()
    assertFalse(told(R.string.qn_record_waits)); assertFalse(told(R.string.qn_record_taken))
    assertTrue(told(R.string.qn_record_paused))
    phone.call = false
    val heard = NotebookCapture.elapsedMs()
    val end = System.nanoTime() + 4_500_000_000L
    while (System.nanoTime() < end) { tick(); Thread.sleep(20) }
    assertEquals(MicPhase.PAUSED, NotebookCapture.state.value.phase)
    assertEquals(heard, NotebookCapture.elapsedMs())
    tap(R.string.qn_record_resume); phase(MicPhase.RECORDING)
    NotebookCapture.finish(part); phase(MicPhase.IDLE); settle()
  }
}
