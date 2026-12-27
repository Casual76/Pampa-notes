package dev.pampa.pampanotes.quaderno

import android.app.Application
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** The first moments: whoever has three hundred notes must not read that there are none. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1280dp-h800dp-land-mdpi")
class AtTheStartTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val directory = File(app.filesDir, "quaderno")
  private val none = app.getString(R.string.qlibrary_empty)

  @After fun clean() { directory.deleteRecursively() }

  private fun shown(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

  private fun startWhile(gate: CompletableDeferred<Unit>): QuadernoViewModel {
    // The last writer of before is still closing its files.
    ClosingNotebooks.release(directory) { gate.await() }
    lateinit var model: QuadernoViewModel
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.setContent { QuadernoApp(model) }
    repeat(20) { ShadowLooper.idleMainLooper(); Thread.sleep(10); rule.waitForIdle() }
    assertTrue(model.busy)
    return model
  }

  @Test fun theLibraryNeverSaysThatThereAreNoNotesBeforeLooking() {
    NotebookStore(directory).save(NotebookDocument(info = NoteInfo(title = "Analisi, lezione 12"), pages = listOf(NotePage(text = PageText("Limiti")))))
    val gate = CompletableDeferred<Unit>()
    val model = startWhile(gate)
    assertFalse(shown(none))
    gate.complete(Unit)
    rule.waitUntil(30_000) { ShadowLooper.idleMainLooper(); !model.busy }
    rule.waitForIdle()
    assertTrue(shown("Analisi, lezione 12"))
    assertFalse(shown(none))
  }

  @Test fun whoHasNoneIsToldAsSoonAsItIsKnown() {
    val gate = CompletableDeferred<Unit>()
    val model = startWhile(gate)
    assertFalse(shown(none))
    gate.complete(Unit)
    rule.waitUntil(30_000) { ShadowLooper.idleMainLooper(); !model.busy }
    rule.waitForIdle()
    assertTrue(shown(none))
  }
}
