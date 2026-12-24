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
import androidx.compose.ui.test.ComposeTimeoutException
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
import dev.pampa.pampanotes.quaderno.editor.renderThumbnail
import dev.pampa.pampanotes.quaderno.library.LibraryAction
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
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
  /** Only a note which nobody touched for two seconds is not read again, and a file cannot be told to be older than it is. */
  private fun age() = Thread.sleep(2_200)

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
    var card by mutableStateOf(note.info)
    rule.setContent {
      PampaTheme(EngineSettings()) { Box(Modifier.size(200.dp)) { if (shown) NoteThumbnail(card, note.revision, store, media) } }
    }
    rule.waitUntil(20_000) { ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); ThumbnailCache[note.info, note.revision] != null }
    rule.waitForIdle()
    rule.onNodeWithContentDescription("onde").assertWidthIsAtLeast(150.dp)
    /** Whether there is a picture, once there has been the time to put it there: less when it comes at once, more on a busy machine. */
    fun again(): Boolean {
      rule.runOnIdle { shown = false }
      rule.waitForIdle()
      rule.runOnIdle { shown = true }
      val end = System.nanoTime() + 5_000_000_000L
      var there = false
      while (!there && System.nanoTime() < end) {
        ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS)
        Thread.sleep(5)
        rule.waitForIdle()
        there = rule.onNodeWithContentDescription(card.title).getUnclippedBoundsInRoot().width > 150.dp
      }
      return there
    }
    fun pixel() = rule.runOnIdle {
      val view = rule.activity.window.decorView
      Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }.getPixel(100, 100)
    }
    fun red() = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
    // Another picture in its place says which one is shown: the one which was kept, and not one drawn again.
    ThumbnailCache.put(note.info, note.revision, checkNotNull(store.inspect("onde").content), red())
    assertTrue(again())
    assertEquals(Color.RED, pixel())
    // Another copy of the note is put in its place, with other pages and by chance the same revision: it has its own picture.
    val elsewhere = File(app.cacheDir, "altrove")
    val other = NotebookStore(elsewhere).save(NotebookDocument(info = note.info.copy(title = "copia"), pages = listOf(NotePage(text = PageText("Diffrazione")))))
    assertEquals(note.revision, other.revision)
    File(elsewhere, "onde.pn").copyTo(File(directory, "onde.pn"), overwrite = true)
    elsewhere.deleteRecursively()
    val pages = store.inspect("onde").content
    rule.runOnIdle { card = other.info }
    try {
      rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); ThumbnailCache[other.info, other.revision]?.content == pages }
    } catch (late: ComposeTimeoutException) {
      // It has happened twice, only among all the other tests: where is it?
      val busy = Thread.getAllStackTraces().filter { (_, stack) -> stack.any { "quaderno" in it.className } }
        .map { (thread, stack) -> thread.name + " " + stack.take(12).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" } }
      val drawn = runBlocking { withTimeoutOrNull(10_000) { runCatching { renderThumbnail(app, other.info, other.revision, store, media, allowed = { true }) { _, _ -> } } } }
      throw AssertionError("kept=${ThumbnailCache[other.info, other.revision]?.content} wanted=$pages now=${store.inspect("onde")} drawn=$drawn\n${busy.joinToString("\n")}", late)
    }
    assertTrue(again())
    assertNotEquals(Color.RED, pixel())
    // D54 · Protected by somebody else, with the library still showing the list of before: the picture does not come back.
    store.save(other.copy(info = other.info.copy(locked = true)))
    assertFalse(again())
    assertNull(ThumbnailCache[note.info, note.revision])
  }

  @Test fun aPictureIsOnlyOfItsRevisionAndNeverOfAProtectedNote() {
    fun picture() = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
    val info = NoteInfo(id = "a")
    ThumbnailCache.put(info, 1L, "pagine", picture())
    assertNotNull(ThumbnailCache[info, 1L])
    assertNull(ThumbnailCache[info, 2L])
    assertNull(ThumbnailCache[info.copy(locked = true), 1L])
    assertNull(ThumbnailCache[info.copy(trashedAt = 1L), 1L])
    ThumbnailCache.put(info.copy(id = "b", locked = true), 1L, "pagine", picture())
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
