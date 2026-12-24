package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.core.content.IntentCompat
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Lotto BY · Pages go to another note, and only those which are chosen leave the app. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [32], application = Application::class, qualifiers = "it-w1280dp-h800dp-land-mdpi")
class LottoBYPagesAppTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val directory = File(app.filesDir, "quaderno")
  private val store by lazy { NotebookStore(directory) }
  private lateinit var model: QuadernoViewModel
  private val shared = CopyOnWriteArrayList<Intent>()

  @Before fun receivers() {
    // Every test has folders of its own, and the provider of the files would remember those of the test before.
    val cache = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
    (cache.get(null) as MutableMap<*, *>).clear()
    org.robolectric.Shadows.shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
  }
  @After fun clean() {
    File(app.cacheDir, "quaderno-share").deleteRecursively()
    runBlocking { app.libraryPreferences.updateData { LibraryPreferences() } }
    directory.deleteRecursively()
    app.getSharedPreferences("quaderno.device", Application.MODE_PRIVATE).edit().clear().commit()
  }

  private fun text(id: Int, vararg values: Any) = app.getString(id, *values)
  private fun plural(id: Int, count: Int, vararg values: Any) = app.resources.getQuantityString(id, count, *values)
  private fun note(id: String, title: String, pages: Int, info: NoteInfo.() -> NoteInfo = { this }) = store.save(NotebookDocument(
    info = NoteInfo(id = id, title = title, createdAt = 1L, updatedAt = 1L).info(), paginated = pages > 1,
    pages = List(pages) { NotePage(id = "$id-$it", text = PageText("$title ${it + 1}")) }))

  private fun ready() {
    rule.waitUntil(20_000L) { ShadowLooper.idleMainLooper(); !model.busy }
    rule.mainClock.advanceTimeBy(800)
    rule.waitForIdle()
  }
  private fun launch(open: String? = null) {
    rule.runOnUiThread {
      model = QuadernoViewModel(app, SavedStateHandle(), printWriter = { note, file -> file.writeText(note.pages.joinToString { it.text.value }) })
    }
    rule.setContent { QuadernoApp(model, onShareIntent = { shared += it }) }
    ready()
    if (open != null) { rule.runOnIdle { model.open(open) }; ready() }
    assertNull(model.message)
  }
  private fun tap(label: String) {
    rule.onAllNodes((hasContentDescription(label) or hasText(label)) and hasClickAction()).onFirst().performClick()
    ready()
  }
  private fun tap(label: Int) = tap(text(label))
  private fun exists(label: String) = rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
  private fun words(id: String) = store.load(id).pages.map { it.text.value }

  private fun shot(name: String) {
    val folder = System.getenv("QUADERNO_SHOTS") ?: return
    File(folder).mkdirs()
    rule.runOnUiThread {
      val view = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single().window.decorView
      val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
      view.draw(Canvas(image))
      File(folder, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
  }

  /** Opens the grid with these pages chosen, and the menu of what can be done with them. */
  private fun choose(vararg pages: Int) {
    val current = model.session!!.state.value.index
    val count = model.session!!.state.value.document.pages.size
    tap(text(R.string.qn_page, current + 1, count))
    tap(R.string.qpage_select)
    for (page in pages) if (page != current) tapPage(page, count)
    if (current !in pages) tapPage(current, count)
    shot("pagine-scelte")
    tap(R.string.qlibrary_more)
  }
  private fun tapPage(index: Int, count: Int) {
    val label = text(R.string.qn_page, index + 1, count)
    rule.onAllNodes(hasClickAction() and (hasContentDescription(label, substring = true) or hasText(label, substring = true))).onLast()
      .performClick()
    ready()
  }

  @Test fun pagesMoveToAnotherNoteAndUndoBringsThemBack() {
    note("a", "Fisica", 4)
    note("b", "Ripasso", 1)
    launch(open = "b")
    rule.runOnIdle { model.switchTo("a") }
    ready()
    choose(1, 2)
    shot("pagine-menu")
    tap(R.string.qlottoby_move)
    assertTrue(exists(plural(R.plurals.qlottoby_move_title, 2, 2)))
    shot("pagine-dove")
    tap("Ripasso")
    rule.waitUntil(20_000) { ShadowLooper.idleMainLooper(); !model.busy && model.sentPages != null }
    rule.waitForIdle()
    assertTrue(exists(plural(R.plurals.qlottoby_moved, 2, 2, "Ripasso")))
    assertEquals(listOf("Fisica 1", "Fisica 4"), words("a"))
    assertEquals(listOf("Ripasso 1", "Fisica 2", "Fisica 3"), words("b"))
    rule.runOnIdle { model.session!!.undo() }
    assertEquals(4, model.session!!.state.value.document.pages.size)
    // From the notice one goes to see them.
    tap(R.string.qlottoby_open)
    rule.waitUntil(20_000) { ShadowLooper.idleMainLooper(); !model.busy && model.session?.noteId == "b" }
    assertEquals(3, model.session!!.state.value.document.pages.size)
  }

  @Test fun pagesBecomeANewNoteInTheSameFolder() {
    note("a", "Fisica", 3)
    launch(open = "a")
    choose(0, 2)
    tap(R.string.qlottoby_copy)
    tap(R.string.qlibrary_new_note)
    rule.waitUntil(20_000) { ShadowLooper.idleMainLooper(); !model.busy && model.sentPages != null }
    val made = model.catalog.notes.single { it.id != "a" }
    assertEquals("Fisica · pagine 1, 3", made.title)
    assertEquals(NoteInfo.ROOT, made.folderId)
    assertEquals(listOf("Fisica 1", "Fisica 3"), words(made.id))
    assertEquals("copied, they are also here", listOf("Fisica 1", "Fisica 2", "Fisica 3"), words("a"))
    assertNull(model.message)
  }

  @Test fun onlyTheChosenPagesAreShared() {
    note("a", "Fisica", 5)
    launch(open = "a")
    choose(1, 2, 3)
    tap(R.string.qlottoby_share)
    rule.waitUntil(30_000) { ShadowLooper.idleMainLooper(); shared.isNotEmpty() }
    val send = IntentCompat.getParcelableExtra(shared.single(), Intent.EXTRA_INTENT, Intent::class.java)!!
    assertEquals(Intent.ACTION_SEND, send.action)
    assertEquals("Fisica · pagine 2–4", send.getStringExtra(Intent.EXTRA_SUBJECT))
    assertEquals(listOf("Fisica 2, Fisica 3, Fisica 4"), File(app.cacheDir, "quaderno-share").listFiles()!!.map { it.readText() })
    assertEquals("the note stays whole", 5, store.load("a").pages.size)
  }

  @Test fun aNoteWhichIsBeingRecordedOrProtectedKeepsItsPages() {
    note("a", "Fisica", 3)
    note("b", "Ripasso", 1) { copy(locked = true) }
    launch(open = "a")
    assertTrue(runBlocking { model.recentPageTargets() + model.folderPageTargets() }.none { it.id == "b" })
    rule.runOnIdle { model.sendPages(setOf("a-1"), "b", move = true) }
    ready()
    assertEquals(text(R.string.qlock_action_blocked), model.message)
    assertEquals(3, model.session!!.state.value.document.pages.size)
    rule.runOnIdle { model.dismissMessage() }
    assertTrue(model.session!!.reserveRecording(CaptureDraft(partId = "voce", title = "Lezione")))
    rule.runOnIdle { model.sendPages(setOf("a-1"), null, move = true) }
    ready()
    assertNotNull(model.message)
    assertNull(model.sentPages)
    assertEquals(2, model.catalog.notes.size)
  }

  @Test fun moreNotesAreSharedTogether() {
    note("a", "Fisica", 1); note("b", "Chimica", 2); note("c", "Segreta", 1) { copy(locked = true) }
    launch()
    rule.runOnIdle { model.shareNotes(listOf("a", "b")) }
    rule.waitUntil(30_000) { ShadowLooper.idleMainLooper(); shared.isNotEmpty() || model.message != null }
    assertNull(model.message)
    val send = IntentCompat.getParcelableExtra(shared.single(), Intent.EXTRA_INTENT, Intent::class.java)!!
    assertEquals(Intent.ACTION_SEND_MULTIPLE, send.action)
    assertEquals(2, IntentCompat.getParcelableArrayListExtra(send, Intent.EXTRA_STREAM, Uri::class.java)!!.size)
    assertEquals(2, send.clipData!!.itemCount)
    ready()
    val files = File(app.cacheDir, "quaderno-share").listFiles()!!.toSet()
    rule.runOnIdle { model.shareNotes(listOf("a", "c")) }
    ready()
    assertEquals(text(R.string.qlock_action_blocked), model.message)
    assertEquals("nothing is left of the one which could go", files, File(app.cacheDir, "quaderno-share").listFiles()!!.toSet())
    assertEquals(1, shared.size)
  }

  @Test fun pagesAreCountedLikePeopleDo() {
    assertEquals("3", numberRanges(listOf(3)))
    assertEquals("2, 3", numberRanges(listOf(2, 3)))
    assertEquals("1, 3–5, 9", numberRanges(listOf(1, 3, 4, 5, 9)))
  }
}
