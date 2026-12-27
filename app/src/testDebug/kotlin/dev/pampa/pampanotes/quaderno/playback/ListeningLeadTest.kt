package dev.pampa.pampanotes.quaderno.playback

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.RecordingPart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
    assertTrue(1.75f in NotebookPlayer.SPEEDS && 2.5f in NotebookPlayer.SPEEDS)
    for (speed in listOf(0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f)) {
      ListeningLead(app).speed = speed
      assertEquals(speed, ListeningLead(app).speed)
    }
    ListeningLead(app).speed = 7f
    assertEquals(1f, ListeningLead(app).speed)
  }

  @Test fun followSheetPersistsAndSurvivesCorruptedPreference() {
    val lead = ListeningLead(app)
    assertFalse(lead.followSheet)
    lead.followSheet = true
    assertTrue(ListeningLead(app).followSheet)
    lead.followSheet = false
    assertFalse(ListeningLead(app).followSheet)
    app.getSharedPreferences("quaderno.listening", Context.MODE_PRIVATE).edit().putString("followSheet", "bad").commit()
    assertFalse(ListeningLead(app).followSheet)
  }

  @Test fun resumingAfterThirtySecondsBacksUpWithinLeadAndBounds() {
    val lead = ListeningLead(app)
    val untrimmed = RecordingPart("p1", Asset("a".repeat(64), 100, "audio/mp4"), 120_000)
    val trimmed = untrimmed.copy(trimStartMs = 30_000, trimEndMs = 90_000)
    val place = ListeningPlace("n", "r", "p1", positionMs = 45_000, heardMs = 45_000, at = 100_000)

    lead.seconds = 5
    assertEquals("short pause stays exact", 45_000L, lead.resumeStartMs(place, untrimmed, nowMs = 129_999))
    assertEquals("clock moved back stays exact", 45_000L, lead.resumeStartMs(place, untrimmed, nowMs = 50_000))
    assertEquals("extreme negative clock never underflows", 45_000L,
      ListeningLead.resumeStartMs(45_000L, leftAtMs = 100_000L, minStartMs = 0L, leadSeconds = 5, nowMs = Long.MIN_VALUE))
    assertEquals("equal timestamp stays exact", 45_000L, lead.resumeStartMs(place, untrimmed, nowMs = 100_000))
    assertEquals("at 30s caps backup at 3s", 42_000L, lead.resumeStartMs(place, untrimmed, nowMs = 130_000))

    lead.seconds = 2
    assertEquals("respects smaller chosen lead", 43_000L, lead.resumeStartMs(place, untrimmed, nowMs = 160_000))

    lead.seconds = 0
    assertEquals("zero lead means zero backup", 45_000L, lead.resumeStartMs(place, untrimmed, nowMs = 160_000))

    lead.seconds = 10
    val nearStart = place.copy(positionMs = 1_500)
    assertEquals("never drops below part start", 0L, lead.resumeStartMs(nearStart, untrimmed, nowMs = 160_000))
    val nearTrim = place.copy(positionMs = 31_200)
    assertEquals("never drops below trim start", 30_000L, lead.resumeStartMs(nearTrim, trimmed, nowMs = 160_000))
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
