package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.ComponentCallbacks2
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "it-w840dp-h665dp-mdpi")
class InkMemoryFlowTest {
  @get:Rule val rule = createComposeRule()
  private val app get() = ApplicationProvider.getApplicationContext<Application>()
  private val models = ViewModelStore()
  private val auth = NoteAuthenticator { _, _ -> NoteAuthOutcome.SUCCESS }
  private val model by lazy {
    val factory = viewModelFactory { initializer { QuadernoViewModel(app, SavedStateHandle()) } }
    ViewModelProvider(models, factory)[QuadernoViewModel::class.java]
  }

  @After fun close() { rule.runOnUiThread { models.clear() } }

  private fun ready(owner: QuadernoViewModel = model) {
    rule.waitUntil(20_000L) { ShadowLooper.idleMainLooper(); !owner.busy }
    assertNull(owner.message)
  }

  private fun otherWindow(): QuadernoViewModel {
    val factory = viewModelFactory { initializer { QuadernoViewModel(app, SavedStateHandle()) } }
    lateinit var other: QuadernoViewModel
    rule.runOnUiThread { other = ViewModelProvider(models, factory)["other", QuadernoViewModel::class.java] }
    ready(other)
    return other
  }

  private fun launch(folder: String = NoteInfo.ROOT) {
    val strokes = (0..256).map { x ->
      PenStroke(id = "s$x", points = InkPoints.Builder(1).apply { add(x.toFloat(), 300f, 0) }.buildOwned())
    }
    val store = NotebookStore(File(app.filesDir, "quaderno"))
    store.save(NotebookDocument(info = NoteInfo(id = "sample", title = "Analisi", folderId = folder),
      pages = listOf(NotePage(strokes = strokes))))
    rule.runOnUiThread { model }
    ready()
  }

  private fun open(): PenStroke {
    rule.runOnUiThread { model.open("sample", auth) }
    ready()
    val note = checkNotNull(model.session).state.value.document
    assertEquals("sample", note.info.id)
    assertEquals(257, note.pages.single().strokes.size)
    return note.pages.first().strokes[0]
  }

  private fun leave() {
    rule.runOnUiThread { model.close() }
    ready()
    assertNull(model.session)
  }

  @Test fun reopeningSharesUnchangedObjectsOnlyWithinOneForegroundVisit() {
    launch()
    val first = open()
    leave()
    assertSame(first, open())
    rule.runOnUiThread { model.onAppBackground(); model.onAppResume() }
    leave()
    val resumed = open()
    assertNotSame(first, resumed)
    leave()
    assertSame(resumed, open())
  }

  @Suppress("DEPRECATION")
  @Test fun trimmingMemoryDoesNotNeedToCloseTheCurrentEditor() {
    launch()
    val first = open()
    rule.runOnUiThread { app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) }
    assertSame(first, model.session!!.state.value.page.strokes[0])
    leave()
    assertNotSame(first, open())
  }

  @Test fun anUnlockedProtectedNoteDoesNotShareLoadedObjectsAcrossOpenings() {
    launch()
    val first = open()
    rule.runOnUiThread { model.toggleActiveNoteLock(auth) }
    rule.waitUntil(20_000L) { ShadowLooper.idleMainLooper(); !model.busy }
    assertTrue(model.activeLocked)
    rule.runOnUiThread { model.dismissMessage() }
    leave()
    val protected = open()
    assertNotSame(first, protected)
    leave()
    assertNotSame(protected, open())
  }

  @Test fun changingFolderAccessDiscardsTheOldWindow() {
    launch()
    val first = open()
    leave()
    runBlocking { app.libraryPreferences.updateData { it.put(newId(), LibraryFolder("Documenti")) } }
    rule.waitForIdle()
    assertNotSame(first, open())
  }

  @Test fun changingAClassificationTwiceWhileTheUiIsBusyStillRevokesTheWindow() {
    val id = newId()
    val folder = LibraryFolder("Documenti")
    runBlocking { app.libraryPreferences.updateData { it.put(id, folder) } }
    launch(id)
    val first = open()
    leave()
    rule.runOnUiThread {
      runBlocking {
        val lost = app.libraryPreferences.updateData { it.copy(folders = mapOf(id to folder.copy(reconstructed = true))) }
        assertFalse(lost.classified(id))
        val restored = app.libraryPreferences.updateData { it.copy(folders = mapOf(id to folder)) }
        assertTrue(restored.classified(id))
      }
    }
    assertNotSame(first, open())
  }

  @Test fun blockingInAnotherActivityRevokesPreviouslyDecodedInkEvenAfterUnlock() {
    launch()
    val other = otherWindow()
    open()
    rule.runOnUiThread { other.open("sample", auth) }
    ready(other)
    val earlier = other.session!!.state.value.page.strokes.first()
    rule.runOnUiThread { other.close() }
    ready(other)
    otherWindowSettled(other)
    for (locked in listOf(true, false)) {
      rule.runOnUiThread { model.toggleActiveNoteLock(auth) }
      rule.waitUntil(20_000L) { ShadowLooper.idleMainLooper(); !model.busy }
      assertEquals(locked, model.activeLocked)
      assertEquals(locked, other.store.inspect("sample").info.locked)
      rule.runOnUiThread { model.dismissMessage() }
    }
    rule.runOnUiThread { other.open("sample", auth) }
    ready(other)
    assertNotSame(earlier, other.session!!.state.value.page.strokes.first())
  }

  @Test fun delayedActivationInBackgroundPreservesTheOtherForegroundEditor() {
    launch()
    val other = otherWindow()
    val note = model.store.save(NotebookDocument(info = NoteInfo(id = "b", title = "Altra"),
      pages = model.store.load("sample").pages))
    rule.runOnUiThread { other.open(note.info.id, auth) }
    ready(other)
    val first = other.session!!.state.value.page.strokes.first()
    // Reading the note waits here: a quick disk could otherwise open it before this window goes to the background.
    val reading = NotebookStore::class.java.getDeclaredField("monitor").apply { isAccessible = true }.get(model.store)!!
    rule.runOnUiThread {
      synchronized(reading) {
        model.open("sample", auth)
        assertTrue(model.busy)
        model.onAppBackground()
      }
    }
    ready()
    assertNotNull(model.session)
    rule.runOnUiThread { other.close() }
    ready(other)
    otherWindowSettled(other)
    rule.runOnUiThread { other.open(note.info.id, auth) }
    ready(other)
    assertSame(first, other.session!!.state.value.page.strokes.first())
  }

  private fun otherWindowSettled(other: QuadernoViewModel) {
    rule.runOnUiThread { other.settled() }
  }
}
