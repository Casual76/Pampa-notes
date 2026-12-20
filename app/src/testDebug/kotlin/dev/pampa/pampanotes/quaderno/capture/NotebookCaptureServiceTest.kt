package dev.pampa.pampanotes.quaderno.capture

import android.Manifest
import android.app.ActivityManager
import android.app.Application
import android.app.Notification
import android.app.Service
import android.content.Intent
import android.os.Looper
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.quaderno.QuadernoActivity
import java.io.File
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NotebookCaptureServiceTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val part = "private-note"
  private val token = "session-a"

  private fun importance(value: Int) {
    val process = ActivityManager.RunningAppProcessInfo().apply {
      pid = Process.myPid()
      importance = value
    }
    shadowOf(app.getSystemService(ActivityManager::class.java)).setProcesses(listOf(process))
  }

  @Test fun ilPermessoDaSoloNonConsenteLavvioInBackground() {
    importance(ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND)
    shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
    assertFalse(app.canStartCapture())
    shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
    assertTrue(app.canStartCapture())
    importance(ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE)
    assertFalse(app.canStartCapture())
    importance(ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED)
    assertFalse(app.canStartCapture())
  }

  @Test fun notifichePrivateConComandiImmutabiliEDistintiPerSessione() {
    val recording = NotebookCaptureService.notification(app, token, MicState(part, MicPhase.RECORDING))
    val paused = NotebookCaptureService.notification(app, token, MicState(part, MicPhase.PAUSED, true))
    val next = NotebookCaptureService.notification(app, "session-b", MicState(part, MicPhase.RECORDING))
    assertEquals(Notification.VISIBILITY_PRIVATE, recording.visibility)
    assertTrue(recording.flags and Notification.FLAG_ONGOING_EVENT != 0)
    assertTrue(checkNotNull(recording.publicVersion).actions.isNullOrEmpty())
    val open = checkNotNull(recording.contentIntent)
    assertEquals(QuadernoActivity::class.java.name, shadowOf(open).savedIntent.component?.className)
    assertTrue(open.isImmutable)
    assertEquals(listOf(R.string.qcapture_pause, R.string.qcapture_finish).map { app.getString(it) },
      recording.actions.map { it.title.toString() })
    assertEquals(app.getString(R.string.qcapture_resume), paused.actions.first().title)
    assertEquals(app.getString(R.string.qcapture_interrupted), paused.extras.getString(Notification.EXTRA_TEXT))
    val busy = NotebookCaptureService.notification(app, token, MicState(part, MicPhase.PAUSED, true, busy = true))
    assertEquals(app.getString(R.string.qn_record_busy), busy.extras.getString(Notification.EXTRA_TEXT))
    assertEquals(paused.actions.map { it.title.toString() }, busy.actions.map { it.title.toString() })
    val waiting = NotebookCaptureService.notification(app, token, MicState(part, MicPhase.PAUSED, true, busy = true, waiting = true))
    assertEquals(app.getString(R.string.qcapture_waiting), waiting.extras.getString(Notification.EXTRA_TEXT))
    // The voice comes back under a finger: nothing changes place, nor meaning.
    assertEquals(recording.actions.map { it.title.toString() to it.actionIntent }, waiting.actions.map { it.title.toString() to it.actionIntent })
    val back = NotebookCaptureService.notification(app, token, MicState(part, MicPhase.RECORDING, awayMs = 4_000))
    assertEquals(app.getString(R.string.qcapture_went_on), back.extras.getString(Notification.EXTRA_TEXT))
    assertEquals(recording.actions.map { it.title.toString() }, back.actions.map { it.title.toString() })
    assertNotEquals(recording.actions.first().actionIntent, paused.actions.first().actionIntent)
    assertNotEquals(recording.actions.last().actionIntent, next.actions.last().actionIntent)
    for (notification in listOf(recording, paused)) {
      for (version in listOf(notification, checkNotNull(notification.publicVersion))) {
        assertFalse(version.extras.getCharSequence(Notification.EXTRA_TITLE).toString().contains(part))
        assertFalse(version.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains(part))
      }
      for (action in notification.actions) {
        assertTrue(checkNotNull(action.actionIntent).isImmutable)
        val command = shadowOf(action.actionIntent).savedIntent
        assertEquals(NotebookCaptureService::class.java.name, command.component?.className)
        assertEquals(token, command.data?.schemeSpecificPart)
        assertNull(command.extras)
      }
    }
  }

  @Test fun riavvioSenzaRichiestaEComandiScadutiNonApronoIlMicrofono() {
    val controller = Robolectric.buildService(NotebookCaptureService::class.java).create()
    val service = controller.get()
    try {
      val old = NotebookCaptureService.notification(app, token, MicState(part, MicPhase.PAUSED))
      val resume = shadowOf(old.actions.first().actionIntent).savedIntent
      assertNull(service.onBind(null))
      assertEquals(Service.START_NOT_STICKY, service.onStartCommand(null, 0, 1))
      assertEquals(Service.START_NOT_STICKY, service.onStartCommand(resume, 0, 2))
      assertTrue(shadowOf(service).isStoppedBySelf)
      assertNull(shadowOf(service).lastForegroundNotification)
      assertEquals(MicState(), NotebookCapture.state.value)
    } finally {
      controller.destroy()
    }
  }

  @Test fun ilServizioControllaSoloIlPcmConfermatoEChiudeLaBozzaSeDistrutto() = runBlocking {
    importance(ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND)
    shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
    val controller = Robolectric.buildService(NotebookCaptureService::class.java).create()
    val service = controller.get()
    val source = FakePcm()
    val directory = File(app.filesDir, "voice-drafts").apply { mkdirs() }
    val target = File(directory, "$part.wav")
    val intent = CompletableDeferred<Intent>()
    val started = async {
      notebookRecorder.start(part, target, app.filesDir, { true }, {
        NotebookCaptureService.request(app, it.token)
        intent.complete(checkNotNull(shadowOf(app).nextStartedService))
      }) { source }
    }
    var destroyed = false
    try {
      val start = withTimeout(5_000) { intent.await() }
      assertEquals(0, source.starts)
      assertEquals(Service.START_NOT_STICKY, service.onStartCommand(start, 0, 1))
      awaitMain { started.isCompleted }
      assertTrue(started.await())
      val initial = checkNotNull(shadowOf(service).lastForegroundNotification)
      val old = NotebookCaptureService.notification(app, token, MicState(part, MicPhase.RECORDING))
      service.onStartCommand(shadowOf(old.actions.last().actionIntent).savedIntent, 0, 2)
      service.onStartCommand(start, 0, 3)
      source.send(ShortArray(320))
      awaitMain { NotebookCapture.elapsedMs() == 20L }
      service.onStartCommand(shadowOf(initial.actions.first().actionIntent).savedIntent, 0, 4)
      awaitMain {
        shadowOf(service).lastForegroundNotification?.actions?.firstOrNull()?.title == app.getString(R.string.qcapture_resume)
      }
      assertEquals(MicPhase.PAUSED, NotebookCapture.state.value.phase)
      val paused = checkNotNull(shadowOf(service).lastForegroundNotification)
      service.onStartCommand(shadowOf(paused.actions.first().actionIntent).savedIntent, 0, 5)
      awaitMain { NotebookCapture.state.value.phase == MicPhase.RECORDING }
      assertEquals(2, source.starts)
      controller.destroy()
      destroyed = true
      awaitMain { NotebookCapture.state.value.phase == MicPhase.FAILED }
      assertEquals(20L, NotebookCapture.state.value.durationMs)
      assertTrue(NotebookCapture.state.value.interrupted)
      assertEquals(684L, target.length())
      assertEquals(2, source.stops)
    } finally {
      if (!destroyed) controller.destroy()
      NotebookCapture.finish(part)
      awaitMain { notebookRecorder.session(part) == null }
      NotebookCapture.release(part)
    }
  }

  private suspend fun awaitMain(condition: () -> Boolean) = withTimeout(5_000) {
    while (!condition()) {
      shadowOf(Looper.getMainLooper()).idle()
      delay(5)
    }
  }

  @Test fun lateStartIsPromotedThenClosedWithoutEverOpeningTheMicrophone() {
    importance(ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND)
    shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
    val controller = Robolectric.buildService(NotebookCaptureService::class.java).create()
    val service = controller.get()
    try {
      NotebookCaptureService.request(app, "missing-session")
      val intent = requireNotNull(shadowOf(app).nextStartedService)
      assertEquals(Service.START_NOT_STICKY, service.onStartCommand(intent, 0, 1))
      assertTrue(shadowOf(service).isStoppedBySelf)
      assertTrue(shadowOf(service).lastForegroundNotificationId > 0)
      assertEquals(MicState(), NotebookCapture.state.value)
    } finally {
      controller.destroy()
    }
  }
}
