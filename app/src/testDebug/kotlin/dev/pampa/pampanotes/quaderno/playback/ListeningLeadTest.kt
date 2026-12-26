package dev.pampa.pampanotes.quaderno.playback

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ListeningLeadTest {
  private val app = ApplicationProvider.getApplicationContext<Context>()

  @Test fun defaultUsesTwoSourceSecondsFromTheStartOfTheAnchorWithinItsPart() {
    val lead = ListeningLead(app)
    val word = AudioAnchor("second", 7_345, 8_900)
    assertEquals(2, lead.seconds)
    assertEquals(5_345L, lead.startMs(word))
    assertEquals(0L, lead.startMs(AudioAnchor("second", 1_999)))
    assertEquals(0L, lead.startMs(AudioAnchor("second", 2_000)))
    assertEquals(1L, lead.startMs(AudioAnchor("second", 2_001)))
    assertEquals(AudioAnchor("second", 7_345, 8_900), word)
  }

  @Test fun onlyASpeedWhichCanBeChosenIsKept() {
    assertEquals(1f, ListeningLead(app).speed)
    for (speed in NotebookPlayer.SPEEDS) {
      ListeningLead(app).speed = speed
      assertEquals(speed, ListeningLead(app).speed)
    }
    ListeningLead(app).speed = 7f
    assertEquals(1f, ListeningLead(app).speed)
  }

  @Test fun changesReachAnAlreadyOpenEditorAndSurviveReopening() {
    val editor = ListeningLead(app)
    val panel = ListeningLead(app)
    val stroke = AudioAnchor("part", 12_789)
    for (seconds in 0..10) {
      panel.seconds = seconds
      assertEquals(12_789L - seconds * 1_000L, editor.startMs(stroke))
      assertEquals(seconds, ListeningLead(app).seconds)
    }
    assertEquals(0L, editor.startMs(AudioAnchor("part", 9_999)))
  }

  @Test fun invalidSettingsCannotSeekPastTheAnchorOrOutsideTheRange() {
    val lead = ListeningLead(app)
    lead.seconds = Int.MIN_VALUE
    assertEquals(0, lead.seconds)
    lead.seconds = Int.MAX_VALUE
    assertEquals(10, lead.seconds)
    val prefs = app.getSharedPreferences("quaderno.listening", Context.MODE_PRIVATE)
    val key = prefs.all.keys.single()
    prefs.edit().putString(key, "invalid").apply()
    assertEquals(2, lead.seconds)
    prefs.edit().putInt(key, 99).apply()
    assertEquals(10, lead.seconds)
  }
}
