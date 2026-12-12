package dev.pampa.pampanotes.quaderno

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.*
import dev.pampa.pampanotes.core.quaderno.transcription.*
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w360dp-h720dp-mdpi")
class TranscriptionReviewPanelTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val ledger = TranscriptionLedger(File(app.noBackupFilesDir, "review"), TranscriptionOwner("course", "phone"))
  private val audio = File(app.cacheDir, "fixture.wav").apply { writeText("synthetic") }
  private val asset = Asset(NotebookArchive.sha256(audio), audio.length(), "audio/wav")
  private var route = TranscriptionPreferences(paired = true, local = LocalMode.CHARGING)
  private val policy = NotebookTranscriptions(ledger, { route }, { true })
  private lateinit var model: QuadernoViewModel
  private lateinit var ids: List<String>

  private fun ready() {
    rule.waitUntil(10_000) {
      ShadowLooper.idleMainLooper()
      !model.busy
    }
    rule.waitForIdle()
  }

  private fun start(rtl: Boolean = false) {
    val store = NotebookStore(File(app.filesDir, "quaderno"), policy)
    ids = List(3) { index ->
      val part = RecordingPart(asset = asset, durationMs = 1000, needsReview = index == 2)
      val note = NotebookDocument(recordings = listOf(Recording(parts = listOf(part))),
        missingMedia = if (index == 1) setOf(asset.sha256) else emptySet())
      store.save(note, mapOf(asset.sha256 to audio)).info.id
    }
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle(), transcriptions = policy) }
    rule.setContent {
      CompositionLocalProvider(LocalDensity provides Density(1f, 2f),
        LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
        QuadernoApp(model)
      }
    }
    ready()
    rule.runOnIdle { model.reviewTranscription(ids) }
    ready()
  }

  private fun press(label: Int, vararg fields: Any) {
    rule.onNodeWithText(app.getString(label, *fields)).performScrollTo().assertIsDisplayed().performClick()
    ready()
  }

  @Test fun noOrdersBeforeApprovalAndCancellationRequiresItsOwnChoice() {
    start(rtl = true)
    assertTrue(ledger.read().jobs.isEmpty())
    val route = app.getString(R.string.qn_import_voice_dual_charging)
    rule.onNodeWithText(app.getString(R.string.qn_import_voice_count, 2, route)).performScrollTo().assertIsDisplayed()
    rule.onNodeWithText(app.getString(R.string.qn_orders_waiting, 1)).performScrollTo().assertIsDisplayed()
    rule.onNodeWithText(app.getString(R.string.qn_orders_unchecked, 1)).performScrollTo().assertIsDisplayed()
    press(R.string.qn_orders_start, 2)
    assertEquals(2, ledger.read().jobs.size)
    assertTrue(ledger.read().jobs.values.all { it.pc == Phase.QUEUED && it.localMode == LocalMode.CHARGING })
    rule.onNodeWithText(app.getString(R.string.qn_orders_start, 2)).assertDoesNotExist()
    press(R.string.qn_orders_cancel, 2)
    assertTrue(ledger.read().jobs.values.none { it.cancelled })
    press(R.string.qn_orders_keep)
    press(R.string.qn_orders_cancel, 2)
    press(R.string.qn_orders_cancel_confirm)
    assertTrue(ledger.read().jobs.values.all { it.cancelled })
    press(R.string.qn_close)
    assertNull(model.transcriptionReview)
    assertEquals(3, model.store.list().size)
  }

  @Test @Config(qualifiers = "en-w780dp-h360dp-mdpi")
  fun escapeAtDoubleSizeClosesWithoutSubmittingTheFolder() {
    start()
    rule.onNodeWithText(app.getString(R.string.qn_orders_start, 2)).performScrollTo().assertIsDisplayed()
    rule.onRoot().performKeyInput { pressKey(Key.Escape) }
    ready()
    assertNull(model.transcriptionReview)
    assertTrue(ledger.read().jobs.isEmpty())
  }

  @Test fun aChangedDestinationRequiresANewDecision() {
    start()
    route = TranscriptionPreferences(paired = false, local = LocalMode.ALWAYS)
    press(R.string.qn_orders_start, 2)
    assertEquals(app.getString(R.string.qn_orders_changed), model.message)
    assertNull(model.transcriptionReview)
    assertTrue(ledger.read().jobs.isEmpty())
  }

  @Test fun aStaleEditorCannotOrderUnseenRecordings() {
    start()
    rule.runOnIdle {
      model.dismissTranscription()
      model.open(ids.first())
    }
    ready()
    val original = model.store.load(ids.first())
    val second = model.store.load(ids[1])
    model.store.save(original.copy(recordings = original.recordings + second.recordings))
    rule.runOnIdle { model.transcribeAll() }
    ready()
    assertTrue(ledger.read().jobs.isEmpty())
    assertNull(model.transcriptionReview)
    assertEquals(app.getString(R.string.qn_orders_changed), model.message)
  }

  @Test fun aNoteChangedBeforeTheTapIsNotSentAndThePanelIsRetired() {
    start()
    val note = model.store.load(ids.first())
    model.store.save(note.copy(info = note.info.copy(title = "Rivista")))
    press(R.string.qn_orders_start, 2)
    assertEquals(app.getString(R.string.qn_orders_changed), model.message)
    assertNull(model.transcriptionReview)
    assertTrue(ledger.read().jobs.isEmpty())
  }
}
