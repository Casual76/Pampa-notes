package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.AudioLinks
import dev.pampa.pampanotes.quaderno.editor.NoteThumbnail
import dev.pampa.pampanotes.quaderno.editor.ThumbnailCache
import dev.pampa.pampanotes.quaderno.library.LibraryAction
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Lotto BU · With hundreds of notes the library opens at once: what was read is not read again. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1280dp-h1280dp-mdpi")
class LottoBULibraryAppTest {
  @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val directory = File(app.filesDir, "quaderno")
  private val store = NotebookStore(directory)
  @After fun clean() { ThumbnailCache.clear(); directory.deleteRecursively() }

  private fun until(what: String, done: () -> Boolean) {
    val end = System.nanoTime() + 20_000_000_000L
    while (!done()) { assertTrue(what, System.nanoTime() < end); ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); Thread.sleep(2) }
  }
  private fun note(id: String, words: String) = store.save(NotebookDocument(info = NoteInfo(id = id, title = id), pages = listOf(NotePage(text = PageText(words)))))
  private fun age() = directory.listFiles()!!.filter { it.extension == "pn" }.forEach { assertTrue(it.setLastModified(System.currentTimeMillis() - 60_000L)) }

  @Test fun startingReadsEveryNoteOnce() {
    val notes = List(8) { note("n$it", "Lezione $it") }
    age()
    val model = QuadernoViewModel(app, SavedStateHandle())
    until("started") { !model.busy && model.catalog.notes.size == notes.size }
    until("indexed") { model.searchIndex.search("lezione").noteHits.size == notes.size }
    assertEquals(notes.size, model.store.cardsRead)
  }

  @Test fun theTrashLeavesTheSearchAtOnceAndComesBackWithTheNote() {
    note("onde", "Interferenza"); note("altra", "Interferenza")
    age()
    val model = QuadernoViewModel(app, SavedStateHandle())
    fun found() = model.searchIndex.search("interferenza").noteHits.mapTo(hashSetOf()) { it.noteId }
    until("indexed") { !model.busy && found().size == 2 }
    model.manage(listOf("onde"), LibraryAction.Trash)
    until("trashed") { !model.busy && found() == setOf("altra") }
    model.manage(listOf("onde"), LibraryAction.Restore)
    until("restored") { !model.busy && found() == setOf("onde", "altra") }
    model.manage(listOf("onde", "altra"), LibraryAction.Trash); until("both") { !model.busy && found().isEmpty() }
    model.manage(listOf("onde"), LibraryAction.Purge)
    until("purged") { !model.busy && model.catalog.notes.map { it.id } == listOf("altra") }
    assertFalse(File(directory, "onde.pn").exists())
  }

  @Test fun aCardWhichComesBackOnTheScreenShowsThePictureItHad() {
    val note = note("onde", "Interferenza")
    val media = NotebookMedia(app, store)
    var shown by mutableStateOf(true)
    rule.setContent {
      PampaTheme(EngineSettings()) { Box(Modifier.size(200.dp)) { if (shown) NoteThumbnail(note.info, note.revision, store, media) } }
    }
    rule.waitUntil(20_000) { ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); ThumbnailCache[note.info, note.revision] != null }
    rule.waitForIdle()
    rule.onNodeWithContentDescription("onde").assertWidthIsAtLeast(150.dp)
    fun again(): Boolean {
      rule.runOnIdle { shown = false }
      rule.waitForIdle()
      rule.runOnIdle { shown = true }
      repeat(200) { ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); Thread.sleep(2) }
      rule.waitForIdle()
      return rule.onNodeWithContentDescription("onde").getUnclippedBoundsInRoot().width > 150.dp
    }
    // Another picture in its place says which one is shown: the one which was kept, and not one drawn again.
    ThumbnailCache.put(note.info, note.revision, Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) })
    assertTrue(again())
    val pixel = rule.runOnIdle {
      val view = rule.activity.window.decorView
      Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }.getPixel(100, 100)
    }
    assertEquals(Color.RED, pixel)
    // D54 · Protected by somebody else, with the library still showing the list of before: the picture does not come back.
    store.save(note.copy(info = note.info.copy(locked = true)))
    assertFalse(again())
    assertNull(ThumbnailCache[note.info, note.revision])
  }

  @Test fun aPictureIsOnlyOfItsRevisionAndNeverOfAProtectedNote() {
    fun picture() = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
    val info = NoteInfo(id = "a")
    ThumbnailCache.put(info, 1L, picture())
    assertNotNull(ThumbnailCache[info, 1L])
    assertNull(ThumbnailCache[info, 2L])
    assertNull(ThumbnailCache[info.copy(locked = true), 1L])
    assertNull(ThumbnailCache[info.copy(trashedAt = 1L), 1L])
    ThumbnailCache.put(info.copy(id = "b", locked = true), 1L, picture())
    assertNull(ThumbnailCache[info.copy(id = "b"), 1L])
    ThumbnailCache.forget("a")
    assertNull(ThumbnailCache[info, 1L])
  }

  @Test fun onlyTheNewPagesAreLookedAtForLinksToAVoice() {
    val plain = List(3) { NotePage(id = "p$it", text = PageText("Pagina $it")) }
    val linked = NotePage(id = "voce", text = PageText("Qui", anchors = listOf(TextAnchor(0, 3, AudioAnchor("parte", 10L)))))
    val links = AudioLinks()
    assertFalse(links.any(plain))
    assertTrue(links.any(plain + linked))
    assertTrue(links.any(listOf(linked) + plain))
    assertFalse(links.any(plain))
    assertFalse(links.any(listOf(linked.copy(text = PageText("Qui"))) + plain))
    assertFalse(links.any(emptyList()))
  }
}
