package dev.pampa.pampanotes.quaderno.playback

import android.app.ActivityManager
import android.app.Application
import android.app.Notification
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.quaderno.QuadernoActivity
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager

/** Lotto BN · The voice behind another app: what the phone shows, what its commands do, and when it is over. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "it")
class NotebookListeningServiceTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val voice = MutableStateFlow(Playback("lezione", 60_000, 3_600_000, playing = true, wanted = true, trimStartMs = 30_000, trimEndMs = 3_000_000))
  private val player = mockk<NotebookPlayer>(relaxUnitFun = true) { every { state } returns voice }
  private val controller = Robolectric.buildService(NotebookListeningService::class.java).create()
  private val service = controller.get()

  private fun importance(value: Int) = shadowOf(app.getSystemService(ActivityManager::class.java)).setProcesses(listOf(
    ActivityManager.RunningAppProcessInfo().apply { pid = Process.myPid(); importance = value }))
  private fun inFront() = importance(ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND)
  private fun behind() = importance(ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE)
  private fun rest(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
  private fun shown(): Notification = requireNotNull(shadowOf(service).lastForegroundNotification)
  private fun over() = shadowOf(service).isStoppedBySelf
  private fun Notification.says() = extras.getCharSequence(Notification.EXTRA_TEXT).toString()
  private fun tell(command: Intent) = service.onStartCommand(command, 0, 9)
  private fun press(index: Int) = tell(shadowOf(shown().actions[index].actionIntent).savedIntent)
  private val awake get() = ShadowPowerManager.getLatestWakeLock()?.isHeld == true

  private fun request(): Intent {
    NotebookListeningService.keep(app, player)
    return requireNotNull(shadowOf(app).nextStartedService)
  }
  private fun begin() {
    assertEquals(Service.START_NOT_STICKY, service.onStartCommand(request(), 0, 1))
    rest()
  }

  @Before fun open() = inFront()
  @After fun close() {
    NotebookListeningService.letGo(player)
    controller.destroy()
    assertFalse(NotebookListeningService.keeps(player))
    assertFalse("nothing keeps the phone awake", awake)
  }

  @Test fun onlyInFrontOfTheAppAndOnlyOnce() {
    behind()
    NotebookListeningService.keep(app, player)
    assertNull(shadowOf(app).nextStartedService)
    assertFalse(NotebookListeningService.keeps(player))
    inFront()
    begin()
    assertTrue(NotebookListeningService.keeps(player))
    NotebookListeningService.keep(app, player)
    assertNull(shadowOf(app).nextStartedService)
    assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK, service.foregroundServiceType)
    assertTrue(awake)
  }

  @Test fun theNotificationHasTheCommandsAndNothingOfTheNote() {
    begin()
    val playing = shown()
    assertEquals("In ascolto", playing.says())
    assertEquals(listOf(R.string.qn_listen_earlier, R.string.qn_listen_pause, R.string.qlottoe_playback_forward_10s)
      .map(app::getString), playing.actions.map { it.title.toString() })
    assertNotNull(playing.extras.get(Notification.EXTRA_MEDIA_SESSION))
    assertTrue(playing.flags and Notification.FLAG_ONGOING_EVENT != 0)
    assertEquals(QuadernoActivity::class.java.name, shadowOf(playing.contentIntent).savedIntent.component?.className)
    for (intent in playing.actions.map { it.actionIntent } + playing.contentIntent + playing.deleteIntent) assertTrue(intent.isImmutable)
    assertFalse(playing.extras.toString().contains("lezione"))
    press(0); press(1); press(2)
    verify(exactly = 1) { player.seek(50_000); player.pause(); player.seek(70_000) }
    // Ten seconds never leave the kept part.
    voice.value = voice.value.copy(positionMs = 31_000)
    press(0)
    voice.value = voice.value.copy(positionMs = 2_999_000)
    press(2)
    verify(exactly = 1) { player.seek(30_000); player.seek(3_000_000) }
  }

  @Test fun pausedInFrontOfTheAppItGoesAwayBehindItStaysTenMinutes() {
    begin()
    behind()
    val late = shadowOf(shown().actions[1].actionIntent).savedIntent
    voice.value = voice.value.copy(playing = false, wanted = false)
    rest()
    assertFalse(over())
    // Headphones pulled out a moment before «Pausa» arrives: it stays a pause.
    tell(late)
    verify(exactly = 1) { player.pause() }
    verify(exactly = 0) { player.resume() }
    press(1)
    verify(exactly = 1) { player.resume(); player.pause() }
    assertEquals("Ascolto in pausa", shown().says())
    assertEquals(app.getString(R.string.qn_listen_resume), shown().actions[1].title)
    assertFalse("it can be swiped away", shown().flags and Notification.FLAG_ONGOING_EVENT != 0)
    assertFalse(awake)
    assertTrue(NotebookListeningService.keeps(player))
    voice.value = voice.value.copy(playing = true, wanted = true)
    repeat(25) {
      voice.value = voice.value.copy(positionMs = voice.value.positionMs + 60_000)
      rest(60_000L)
      assertTrue("minute $it: the phone is still awake", awake)
    }
    assertFalse("playing has no limit", over())
    voice.value = voice.value.copy(playing = false, wanted = false)
    rest(9 * 60_000L)
    assertFalse(over())
    rest(2 * 60_000L)
    assertTrue(over())
    assertFalse(NotebookListeningService.keeps(player))
  }

  /** It is asked for with the finger, before the player has said anything: silence is not yet the end. */
  @Test fun theServiceWaitsForAVoiceWhichHasJustBeenAskedFor() {
    voice.value = Playback()
    begin()
    rest(3_000)
    assertFalse(over())
    assertFalse(awake)
    voice.value = Playback("lezione", loading = true, wanted = true)
    rest(60_000)
    assertFalse(over())
    assertTrue(awake)
    voice.value = Playback("lezione", failed = true)
    rest()
    assertTrue(over())
  }

  @Test fun aVoiceWhichNeverComesLeavesNothing() {
    voice.value = Playback("vecchia", failed = true)
    begin()
    rest(9_000)
    assertFalse(over())
    rest(2_000)
    assertTrue(over())
    assertFalse(NotebookListeningService.keeps(player))
    verify(exactly = 0) { player.pause() }
  }

  @Test fun aLessonWhichIsStillLoadingIsCarriedToo() {
    voice.value = voice.value.copy(playing = false, loading = true)
    begin()
    behind()
    rest(60_000)
    assertFalse(over())
    assertEquals("In ascolto", shown().says())
    assertTrue(awake)
    // Paused from the headphones before it is ready: the phone may sleep, whatever still loads.
    voice.value = voice.value.copy(wanted = false)
    rest()
    assertFalse(awake)
    assertEquals("Ascolto in pausa", shown().says())
    assertEquals(android.media.session.PlaybackState.STATE_PAUSED, NotebookListeningService.playbackState(app, voice.value).state)
    voice.value = voice.value.copy(wanted = true, waiting = true)
    rest()
    assertFalse("a call while it loads", awake)
    assertEquals(app.getString(R.string.qlisten_waiting), shown().says())
    voice.value = voice.value.copy(waiting = false)
    rest()
    assertTrue(awake)
  }

  @Test fun pausedInFrontOfTheAppNothingStays() {
    begin()
    voice.value = voice.value.copy(playing = false, wanted = false)
    rest()
    assertTrue(over())
    assertFalse(NotebookListeningService.keeps(player))
    verify(exactly = 0) { player.pause() }
  }

  @Test fun duringACallItSaysThatItGoesOnByItself() {
    begin()
    voice.value = voice.value.copy(playing = false, waiting = true)
    rest(11 * 60_000L)
    assertFalse(over())
    assertEquals(app.getString(R.string.qlisten_waiting), shown().says())
    assertFalse(awake)
    voice.value = voice.value.copy(playing = true, waiting = false)
    rest()
    assertEquals("In ascolto", shown().says())
    assertTrue(awake)
    voice.value = voice.value.copy(playing = false, waiting = true)
    rest(61 * 60_000L)
    assertTrue("an hour later the lesson is over", over())
    verify(exactly = 1) { player.pause() }
  }

  @Test fun theNoteClosesOrItsVoiceBreaks() {
    begin()
    voice.value = Playback()
    rest()
    assertTrue(over())
    assertFalse(NotebookListeningService.keeps(player))
  }

  @Test fun aProtectedNoteIsLetGoWithoutStoppingItsVoice() {
    begin()
    val play = shadowOf(shown().actions[1].actionIntent).savedIntent.let { Intent(it).setAction(it.action!!.replace("PAUSE", "PLAY")) }
    tell(play)
    verify(exactly = 1) { player.resume() }
    NotebookListeningService.letGo(player)
    assertFalse(NotebookListeningService.keeps(player))
    // The notification is still there for a moment: its commands no longer reach the note.
    tell(play); press(0); press(2)
    verify(exactly = 1) { player.resume() }
    verify(exactly = 0) { player.seek(any()) }
    rest()
    assertTrue(over())
    verify(exactly = 0) { player.pause(); player.stop() }
  }

  @Test fun swipedAwayItStaysPausedInTheNote() {
    begin()
    behind()
    voice.value = voice.value.copy(playing = false, wanted = false)
    rest()
    tell(shadowOf(shown().deleteIntent).savedIntent)
    assertTrue(over())
    verify(exactly = 0) { player.stop() }
  }

  @Test fun aRequestWhichIsLateOrUnknownIsShownAndClosed() {
    val late = request()
    NotebookListeningService.letGo(player)
    service.onStartCommand(late, 0, 1)
    rest()
    assertTrue("Android wants to see it first", shadowOf(service).lastForegroundNotificationId > 0)
    assertTrue(over())
    verify(exactly = 0) { player.pause(); player.resume() }
  }

  @Test fun anOldRequestDoesNotTouchTheVoiceOfToday() {
    val old = request()
    NotebookListeningService.letGo(player)
    begin()
    service.onStartCommand(old, 0, 2)
    rest()
    assertFalse(over())
    assertTrue(NotebookListeningService.keeps(player))
    press(1)
    verify(exactly = 1) { player.pause() }
  }

  @Test fun theAppRemovedFromTheRecentsIsSilent() {
    begin()
    service.onTaskRemoved(null)
    verify(exactly = 1) { player.stop() }
  }

  @Test fun theHeadphonesCountInTheTimeOfTheKeptPart() {
    val now = NotebookListeningService.playbackState(app, voice.value.copy(speed = 1.5f))
    assertEquals(30_000L, now.position)
    assertEquals(1.5f, now.playbackSpeed)
    assertEquals(android.media.session.PlaybackState.STATE_PLAYING, now.state)
    val still = NotebookListeningService.playbackState(app, voice.value.copy(playing = false, wanted = false))
    assertEquals(0f, still.playbackSpeed)
    assertEquals(android.media.session.PlaybackState.STATE_PAUSED, still.state)
  }
}
