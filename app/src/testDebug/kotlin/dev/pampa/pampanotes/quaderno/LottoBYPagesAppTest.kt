package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.core.content.IntentCompat
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import dev.pampa.pampanotes.quaderno.output.ContinuousSheetInfo
import dev.pampa.pampanotes.quaderno.output.NotebookPrint
import dev.pampa.pampanotes.quaderno.output.PdfPaginationPreviewSheet
import dev.pampa.pampanotes.quaderno.output.printSlices
import dev.pampa.pampanotes.quaderno.output.printsWhole
import dev.pampa.pampanotes.ui.theme.PampaTheme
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
  private val restore = StateRestorationTester(rule)
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val directory = File(app.filesDir, "quaderno")
  private val store by lazy { NotebookStore(directory) }
  private lateinit var model: QuadernoViewModel
  private val shared = CopyOnWriteArrayList<Intent>()
  private val written = CopyOnWriteArrayList<NotebookDocument>()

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
      model = QuadernoViewModel(app, SavedStateHandle(), printWriter = { note, file -> written += note; file.writeText(note.pages.joinToString { it.text.value }) })
    }
    restore.setContent { QuadernoApp(model, onShareIntent = { shared += it }) }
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

  private fun sheet(): NotebookSheet {
    fun find(view: View): NotebookSheet? {
      if (view is NotebookSheet) return view
      if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
      return null
    }
    return checkNotNull(find(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single().window.decorView))
  }
  private fun pen(action: Int, x: Float, y: Float, at: Long, tool: Int = MotionEvent.TOOL_TYPE_STYLUS) {
    val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool })
    val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f })
    val event = MotionEvent.obtain(1_000, at, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, if (tool == MotionEvent.TOOL_TYPE_FINGER) InputDevice.SOURCE_TOUCHSCREEN else InputDevice.SOURCE_STYLUS, 0)
    try { sheet().dispatchTouchEvent(event) } finally { event.recycle() }
  }

  /** With a finger which draws, a dot is known only when it lifts. */
  @Test fun aFingerOnThePageHoldsItToo() {
    note("a", "Fisica", 3); note("b", "Ripasso", 1)
    launch(open = "a")
    rule.runOnIdle { model.device.chooseDrawWithFinger(true) }
    rule.waitForIdle()
    rule.runOnUiThread {
      pen(MotionEvent.ACTION_DOWN, 300f, 300f, 1_000, MotionEvent.TOOL_TYPE_FINGER)
      model.sendPages(setOf("a-0"), "b", move = true)
    }
    rule.waitUntil(20_000) { ShadowLooper.idleMainLooper(); !model.busy && model.sentPages != null }
    assertFalse(model.sentPages!!.moved)
    rule.runOnUiThread { pen(MotionEvent.ACTION_UP, 300f, 300f, 1_060, MotionEvent.TOOL_TYPE_FINGER) }
    rule.waitForIdle()
    assertEquals(1, model.session!!.state.value.document.pages.first { it.id == "a-0" }.strokes.size)
  }

  /** The pen has come back to the page before it could go. */
  @Test fun aPageOnWhichThePenIsWritingStays() {
    note("a", "Fisica", 3); note("b", "Ripasso", 1)
    launch(open = "a")
    rule.runOnUiThread {
      pen(MotionEvent.ACTION_DOWN, 300f, 300f, 1_000)
      pen(MotionEvent.ACTION_MOVE, 360f, 330f, 1_016)
      model.sendPages(setOf("a-0"), "b", move = true)
    }
    rule.waitUntil(20_000) { ShadowLooper.idleMainLooper(); !model.busy && model.sentPages != null }
    assertEquals(text(R.string.qlottoby_only_copied), model.message)
    assertFalse(model.sentPages!!.moved)
    rule.runOnUiThread { pen(MotionEvent.ACTION_MOVE, 420f, 360f, 1_032); pen(MotionEvent.ACTION_UP, 420f, 360f, 1_048) }
    rule.waitForIdle()
    val page = model.session!!.state.value.page
    assertEquals("a-0", page.id)
    assertEquals(1, page.strokes.size)
    assertEquals(listOf("Ripasso 1", "Fisica 1"), words("b"))
  }

  @Test fun theNoteAtTheSideShowsThePagesWhichArrive() {
    note("a", "Fisica", 3); note("b", "Ripasso", 1)
    launch(open = "a")
    rule.runOnIdle { model.openReference("b") }
    ready()
    assertEquals(1, model.referenceDoc!!.pages.size)
    rule.runOnIdle { model.sendPages(setOf("a-1", "a-2"), "b", move = false) }
    rule.waitUntil(20_000) { ShadowLooper.idleMainLooper(); !model.busy && model.sentPages != null }
    assertEquals(3, model.referenceDoc!!.pages.size)
    // From the library too the notice goes there.
    rule.runOnIdle { model.close() }
    rule.waitUntil(20_000) { ShadowLooper.idleMainLooper(); !model.busy && model.session == null }
    rule.waitForIdle()
    tap(R.string.qlottoby_open)
    rule.waitUntil(20_000) { ShadowLooper.idleMainLooper(); !model.busy && model.session?.noteId == "b" }
  }

  @Test fun aVeryLongNameIsShortened() {
    val long = "\uD83D\uDE00".repeat(1_024)
    note("a", long, 40)
    launch(open = "a")
    rule.runOnIdle { model.sendPages((0 until 40 step 2).mapTo(hashSetOf()) { "a-$it" }, null, move = false) }
    rule.waitUntil(20_000) { ShadowLooper.idleMainLooper(); !model.busy && model.sentPages != null }
    val made = model.catalog.notes.single { it.id != "a" }.title
    assertTrue(made, made.length < 300 && made.contains("…") && made.codePoints().noneMatch { it in 0xD800..0xDFFF })
    assertEquals("abc", "abc".shortened(3))
    assertEquals("ab…", "abcd".shortened(3))
    assertEquals("a…", "a\uD83D\uDE00bc".shortened(3))
  }

  private fun model(): QuadernoViewModel { rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }; ready(); return model }

  /** A roll which has received pages: a PDF has no page as long as it, and it goes on over more. */
  @Test fun aLongRollAmongThePagesCanStillBeAPdf() {
    val roll = NotePage(height = 20_000f, strokes = List(100) { i ->
      PenStroke(points = InkPoints.Builder(2).apply { add(10f, 100f + i * 190f, 0, .5f); add(60f, 110f + i * 190f, 8, .5f) }.build())
    })
    val book = NotebookDocument(paginated = true, pages = listOf(roll, NotePage(height = 14_400f), NotePage()))
    assertEquals(listOf(false, true, true), book.pages.map(book::printsWhole))
    assertFalse(book.copy(paginated = false).printsWhole(NotePage()))
    // Counted, cut and scaled as the roll it was: how it looks is for a device, see BY01.
    val plan = runBlocking { NotebookPrint(app, model().media).dryRunPdf(listOf(book)) }
    val sheet = plan.continuousSheets.single()
    assertEquals(roll.id to 1, sheet.pageId to sheet.number)
    fun plan(pages: List<NotePage>) = runBlocking { NotebookPrint(app, model.media).dryRunPdf(listOf(NotebookDocument(paginated = pages.size > 1, pages = pages))) }
    assertNull(plan(listOf(roll)).continuousSheets.single().number)
    assertEquals("two alike are told apart", listOf(1, 4), plan(book.pages + roll.copy(id = "altro")).continuousSheets.map { it.number })
    assertEquals(printSlices(roll, paginated = false).size + 2, plan.outputPages)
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

  @Test fun aPhotoWhichIsMissingElsewhereDoesNotStopThesePages() {
    val asset = Asset("c".repeat(64), 500L, "image/png")
    store.save(NotebookDocument(info = NoteInfo(id = "a", title = "Fisica"), paginated = true, missingMedia = setOf(asset.sha256), pages = listOf(
      NotePage(id = "a-0", text = PageText("Uno")),
      NotePage(id = "a-1", images = listOf(PageImage(asset = asset, left = 0f, top = 0f, width = 9f, height = 4f))),
    )))
    launch(open = "a")
    rule.runOnIdle { model.sharePages(setOf("a-0")) }
    rule.waitUntil(30_000) { ShadowLooper.idleMainLooper(); shared.isNotEmpty() || model.message != null }
    assertNull(model.message)
    assertEquals(setOf(emptySet<String>()), written.mapTo(hashSetOf()) { it.missingMedia })
    written.forEach { it.validate() }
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
    tap(R.string.qnav_all)
    rule.onAllNodesWithText("Fisica").onFirst().performTouchInput { longClick() }
    ready()
    rule.onAllNodesWithText("Chimica").onFirst().performClick()
    ready()
    tap(R.string.qlibrary_more)
    tap(R.string.qn6_share)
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

  /** Heard one after the other, no two buttons of the two rolls are the same. */
  @Test fun theCutsOfTwoRollsSayWhoseTheyAre() {
    val rolls = listOf(1, 4).map { number ->
      ContinuousSheetInfo(noteId = "a", noteTitle = "Fisica", pageId = "p$number", pageWidth = 1080f, pageHeight = 3_600f, a4Capacity = 1_528f,
        autoBreaks = listOf(1_500f), slices = printSlices(NotePage(height = 3_600f), paginated = false), number = number)
    }
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            PdfPaginationPreviewSheet(sheets = rolls, manualBreaks = emptyMap(), onUpdateBreaks = { _, _ -> }, onResetBreaks = {}, onDone = {})
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.waitForIdle()
    val names = rule.onAllNodes(hasClickAction()).fetchSemanticsNodes().map { node ->
      (node.config.getOrNull(SemanticsProperties.ContentDescription) ?: node.config.getOrNull(SemanticsProperties.Text)?.map { it.text }).orEmpty().joinToString()
    }.filter { it.isNotEmpty() }
    assertTrue("$names", names.count { "pagina 1" in it } >= 5 && names.count { "pagina 4" in it } >= 5)
    assertEquals("$names", names.size, names.distinct().size)
  }

  @Test fun wholeNotesAreJoinedFromTheOldest() {
    note("a", "Seconda lezione", 1) { copy(createdAt = 20L, tags = setOf("fisica", "Esame")) }
    note("b", "Prima lezione", 2) { copy(createdAt = 10L, tags = setOf("Fisica")) }
    note("c", "Altra", 1)
    launch()
    tap(R.string.qnav_all)
    rule.onAllNodesWithText("Seconda lezione").onFirst().performTouchInput { longClick() }
    ready()
    rule.onAllNodesWithText("Prima lezione").onFirst().performClick()
    ready()
    tap(R.string.qlibrary_more)
    tap(R.string.qlottobz_join)
    assertTrue(exists(plural(R.plurals.qlottobz_question, 2, 2)))
    shot("unisci")
    // Turned around, it asks the same. With other notes it asks nothing.
    restore.emulateSavedInstanceStateRestore()
    ready()
    assertTrue(exists(plural(R.plurals.qlottobz_question, 2, 2)))
    rule.onAllNodes(hasText(text(R.string.qlottobz_join)) and hasClickAction()).onLast().performClick()
    rule.waitUntil(20_000) { ShadowLooper.idleMainLooper(); !model.busy && model.session != null }
    assertNull(model.message)
    val joined = model.session!!.state.value.document
    assertEquals("Prima lezione e un’altra", joined.info.title)
    assertEquals(setOf("Fisica", "Esame"), joined.info.tags)
    assertEquals(listOf("Prima lezione 1", "Prima lezione 2", "Seconda lezione 1"), joined.pages.map { it.text.value })
    assertEquals(4, model.catalog.notes.size)
    assertEquals(listOf("Seconda lezione 1"), words("a"))
  }

  /** Lotto CL · The dates can be the ones of an import: the order is the one which is chosen, and the first says where the new note goes. */
  @Test fun theOrderOfTheNotesCanBeChanged() {
    note("a", "Venerdì", 1) { copy(createdAt = 10L) }
    note("b", "Lunedì", 1) { copy(createdAt = 20L) }
    launch()
    tap(R.string.qnav_all)
    rule.onAllNodesWithText("Venerdì").onFirst().performTouchInput { longClick() }
    ready()
    rule.onAllNodesWithText("Lunedì").onFirst().performClick()
    ready()
    tap(R.string.qlibrary_more)
    tap(R.string.qlottobz_join)
    rule.onNodeWithContentDescription(text(R.string.qlottocl_join_up, "Lunedì")).performClick()
    ready()
    assertTrue(exists("1. Lunedì") && exists("2. Venerdì"))
    rule.onNodeWithContentDescription(text(R.string.qlottocl_join_up, "Lunedì")).assertIsNotEnabled()
    rule.onAllNodes(hasText(text(R.string.qlottobz_join)) and hasClickAction()).onLast().performClick()
    rule.waitUntil(20_000) { ShadowLooper.idleMainLooper(); !model.busy && model.session != null }
    assertEquals(listOf("Lunedì 1", "Venerdì 1"), model.session!!.state.value.document.pages.map { it.text.value })
    assertEquals("Lunedì e un’altra", model.session!!.state.value.document.info.title)
  }

  @Test fun pagesAreCountedLikePeopleDo() {
    assertEquals("3", numberRanges(listOf(3)))
    assertEquals("2, 3", numberRanges(listOf(2, 3)))
    assertEquals("1, 3–5, 9", numberRanges(listOf(1, 3, 4, 5, 9)))
  }
}
