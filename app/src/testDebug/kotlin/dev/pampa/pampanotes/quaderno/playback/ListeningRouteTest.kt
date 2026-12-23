package dev.pampa.pampanotes.quaderno.playback

import android.app.Application
import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Lotto BN · What Android says of the sound, and what the player hears of it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ListeningRouteTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val sound = shadowOf(app.getSystemService(AudioManager::class.java))
  private val route = AndroidListeningRoute(app)
  private val heard = mutableListOf<String>()
  private val listener = object : ListeningRoute.Listener {
    override fun lost() { heard += "lost" }
    override fun lent() { heard += "lent" }
    override fun returned() { heard += "returned" }
  }
  private fun change(value: Int) {
    val asked = requireNotNull(sound.lastAudioFocusRequest)
    // Android tells it to the listener of the request, which its public class does not show.
    val who = asked.listener ?: asked.audioFocusRequest.javaClass.getMethod("getOnAudioFocusChangeListener")
      .invoke(asked.audioFocusRequest) as AudioManager.OnAudioFocusChangeListener
    who.onAudioFocusChange(value)
  }

  @Test fun aChimeAndACallGiveTheSoundBackAnotherPlayerDoesNot() {
    assertEquals(ListeningRoute.Turn.NOW, route.acquire(listener))
    change(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
    change(AudioManager.AUDIOFOCUS_GAIN)
    change(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
    change(AudioManager.AUDIOFOCUS_GAIN)
    change(AudioManager.AUDIOFOCUS_LOSS)
    assertEquals(listOf("lent", "returned", "lent", "returned", "lost"), heard)
    app.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals("headphones", "lost", heard.last())
    assertEquals(6, heard.size)
    route.release()
    change(AudioManager.AUDIOFOCUS_GAIN)
    assertEquals("nobody listens any more", 6, heard.size)
  }

  @Test fun askedAgainTheNewTurnTakesThePlaceOfTheOldOne() {
    route.acquire(listener)
    val second = mutableListOf<String>()
    assertEquals(ListeningRoute.Turn.NOW, route.acquire(object : ListeningRoute.Listener {
      override fun lost() { second += "lost" }
      override fun lent() { second += "lent" }
      override fun returned() { second += "returned" }
    }))
    app.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
    shadowOf(Looper.getMainLooper()).idle()
    change(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
    assertEquals(listOf("lost", "lent"), second)
    assertEquals(emptyList<String>(), heard)
    route.release()
    app.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(2, second.size)
  }

  /** The main thread is busy: the news of the headphones is still on its way when another word is asked for. */
  @Test fun headphonesPulledOutJustBeforeAskingAgainAreStillHeard() {
    route.acquire(listener)
    app.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
    val second = mutableListOf<String>()
    route.acquire(object : ListeningRoute.Listener {
      override fun lost() { second += "lost" }
      override fun lent() { second += "lent" }
      override fun returned() { second += "returned" }
    })
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(listOf("lost"), heard + second)
  }

  @Test fun duringACallThePhoneAnswersLaterAndARefusalLeavesNothingBehind() {
    sound.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_DELAYED)
    assertEquals(ListeningRoute.Turn.LATER, route.acquire(listener))
    assertTrue(requireNotNull(sound.lastAudioFocusRequest?.audioFocusRequest).acceptsDelayedFocusGain())
    change(AudioManager.AUDIOFOCUS_GAIN)
    assertEquals(listOf("returned"), heard)
    route.release()
    sound.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
    assertEquals(ListeningRoute.Turn.NEVER, route.acquire(listener))
    app.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(1, heard.size)
  }
}
