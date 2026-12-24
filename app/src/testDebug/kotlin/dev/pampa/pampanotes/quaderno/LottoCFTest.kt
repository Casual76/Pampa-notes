package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper

/** Lotto CF · One touch less: what has been done is said in passing, what has not is said with its name, and nobody is sent away for it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [32], application = Application::class, qualifiers = "it-w1280dp-h800dp-land-mdpi")
class LottoCFTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val directory = File(app.filesDir, "quaderno")
  private val store by lazy { NotebookStore(directory) }
  private lateinit var model: QuadernoViewModel
  private val shared = CopyOnWriteArrayList<Intent>()
  private val written = CopyOnWriteArrayList<NotebookDocument>()

  @Before fun receivers() {
    val cache = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
    (cache.get(null) as MutableMap<*, *>).clear()
    org.robolectric.Shadows.shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
  }
  @After fun clean() {
    File(app.cacheDir, "quaderno-share").deleteRecursively()
    directory.deleteRecursively()
    for (name in listOf("quaderno.device", "quaderno.ink")) app.getSharedPreferences(name, Application.MODE_PRIVATE).edit().clear().commit()
  }

  private fun text(id: Int, vararg values: Any) = app.getString(id, *values)
  private fun ready() {
    rule.waitUntil(60_000L) { ShadowLooper.idleMainLooper(); !model.busy }
    rule.mainClock.advanceTimeBy(800)
    rule.waitForIdle()
  }
  private fun note(id: String, title: String, pages: Int = 1, text: PageText = PageText(), tags: Set<String> = emptySet()) = store.save(NotebookDocument(
    info = NoteInfo(id = id, title = title, tags = tags), paginated = pages > 1, pages = List(pages) { NotePage(id = "$id-$it", text = if (it == 0) text else PageText()) }))
  private fun launch(open: String? = null) {
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle(), printWriter = { note, file -> written += note; file.writeText("pdf") }) }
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
  private val state get() = model.session!!.state.value
  private fun sheet(): NotebookSheet {
    fun find(view: View): NotebookSheet? {
      if (view is NotebookSheet) return view
      if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
      return null
    }
    return checkNotNull(find(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single().window.decorView))
  }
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

  @Test fun aConfirmationGoesAwayByItselfAndTheLastOneTakesItsPlace() {
    note("a", "Fisica", 2)
    launch("a")
    tap(R.string.qn_options)
    tap(R.string.qlottoe_page_bookmark_add)
    assertNull("nothing to answer", model.message)
    assertTrue(exists(text(R.string.qlottoe_page_bookmarked_notice)))
    shot("conferma")
    tap(R.string.qn_options)
    tap(R.string.qlottoe_page_bookmark_remove)
    rule.mainClock.advanceTimeBy(400)
    rule.waitForIdle()
    assertTrue(exists(text(R.string.qlottoe_page_bookmark_removed_notice)))
    assertFalse(exists(text(R.string.qlottoe_page_bookmarked_notice)))
    repeat(8) { rule.mainClock.advanceTimeBy(1_000); rule.waitForIdle() }
    assertNull(model.passing)
    assertFalse(exists(text(R.string.qlottoe_page_bookmark_removed_notice)))
    // It is not said over the cover of a note, and neither after having left it.
    rule.runOnUiThread { model.say(R.string.qlottoe_saved_now); model.onAppBackground(); model.onAppResume() }
    ready()
    assertNull(model.passing)
    assertFalse(exists(text(R.string.qlottoe_saved_now)))
    rule.runOnUiThread { model.onAppBackground(); model.say(R.string.qlottoe_saved_now); model.onAppResume() }
    assertNull("late, to who has come back", model.passing)
    rule.runOnUiThread { model.say(R.string.qlottoe_saved_now) }
    rule.mainClock.advanceTimeBy(400)
    rule.waitForIdle()
    assertTrue(exists(text(R.string.qlottoe_saved_now)))
    rule.runOnUiThread { model.close() }
    ready()
    assertNull(model.session)
    assertFalse("it goes with its note", exists(text(R.string.qlottoe_saved_now)))
    // What did not succeed is still a message which stays.
    rule.runOnUiThread { model.say(R.string.qn_failed) }
    assertEquals(text(R.string.qn_failed), model.message)
  }

  @Test fun whileReadingSomePagesCanBeGivenToAFriend() {
    note("a", "Dispensa", 3)
    launch("a")
    tap(R.string.qn_reading)
    tap(text(R.string.qn_page, 1, 3))
    tap(R.string.qpage_select)
    rule.onAllNodes(hasClickAction() and hasContentDescription(text(R.string.qn_page, 3, 3), substring = true)).onLast().performClick()
    ready()
    shot("lettura-scegli")
    // Nothing which changes the note is offered.
    for (label in listOf(R.string.qpage_duplicate, R.string.qpage_delete, R.string.qpage_move)) rule.onNodeWithContentDescription(text(label)).assertDoesNotExist()
    tap(R.string.qlottoby_share)
    rule.waitUntil(60_000) { ShadowLooper.idleMainLooper(); shared.isNotEmpty() || model.message != null }
    assertNull(model.message)
    assertEquals(listOf("a-0", "a-2"), written.single().pages.map { it.id })
    assertEquals(3, store.load("a").pages.size)
    // Holding a page chooses it, as where they can be moved.
    tap(text(R.string.qn_page, 1, 3))
    rule.onNodeWithContentDescription(text(R.string.qlottoby_share)).assertDoesNotExist()
    rule.onAllNodes(hasClickAction() and hasContentDescription(text(R.string.qn_page, 2, 3), substring = true)).onLast().performTouchInput { longClick() }
    ready()
    rule.onNodeWithContentDescription(text(R.string.qlottoby_share)).assertExists()
  }

  @Test fun copiedWordsGoOnTheSheetWithTheKeysAlone() {
    note("a", "Fisica")
    launch("a")
    app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", "La forza è il prodotto"))
    rule.runOnUiThread {
      assertNotEquals(EditorTool.TEXT, sheet().tools.selected)
      sheet().requestFocus()
      for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
        sheet().dispatchKeyEvent(KeyEvent(0L, 0L, action, KeyEvent.KEYCODE_V, 0, KeyEvent.META_CTRL_ON))
      }
    }
    ready()
    assertNull(model.message)
    assertEquals("La forza è il prodotto", state.page.text.value)
    rule.runOnIdle { model.session!!.undo() }
    assertEquals("", state.page.text.value)
    // With nothing in the clipboard the sheet stays the sheet.
    app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", ""))
    rule.runOnUiThread {
      sheet().editor.clearFocus()
      sheet().requestFocus()
      sheet().dispatchKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_V, 0, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON))
      assertFalse(sheet().editor.isFocused)
    }
    ready()
    assertEquals(text(R.string.qn_clipboard_failed), model.message)
    // Who asks only for the words does not get a photo.
    rule.runOnUiThread { model.dismissMessage() }
    app.getSystemService(ClipboardManager::class.java).setPrimaryClip(
      ClipData("", arrayOf("image/png"), ClipData.Item(android.net.Uri.parse("content://altra.app/foto.png"))))
    rule.runOnUiThread {
      sheet().dispatchKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_V, 0, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON))
      assertFalse(sheet().editor.isFocused)
    }
    ready()
    assertEquals(text(R.string.qn_clipboard_failed), model.message)
    assertTrue(state.page.images.isEmpty())
  }

  /** Twenty-five things to do, and TalkBack offers twenty actions: the ones around what is seen. */
  @Test fun talkBackTicksTheBoxesWhichAreInSight() {
    // As long as each other: when one goes away, the next one is exactly where it was.
    val lines = List(60) { "Esercizio %02d".format(it + 1) }
    var at = 0
    note("a", "Compiti", text = PageText(lines.joinToString("\n"), paragraphs = lines.map { line ->
      ParagraphSpan(at, ParagraphStyle(list = ParagraphList.CHECKLIST)).also { at += line.length + 1 }
    }))
    launch("a")
    fun offered() = rule.runOnUiThread { sheet().createAccessibilityNodeInfo().actionList.filter { it.label?.contains("Esercizio") == true } }
    assertEquals("Esercizio 01", offered().first().label.toString().substringAfter("Esercizio").let { "Esercizio" + it.trimEnd('.', '»', '"', ' ') })
    rule.runOnUiThread { repeat(12) { sheet().scroll.page(true); ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS) } }
    rule.waitForIdle()
    val low = offered()
    assertEquals(20, low.size)
    val last = low.first { it.label.contains("Esercizio 60") }
    // The page moves again before the answer: it is still about what was said.
    rule.runOnUiThread {
      sheet().scroll.page(false)
      assertTrue(sheet().performAccessibilityAction(last.id, null))
    }
    ready()
    val ticked = { state.page.text.paragraphs.indices.filter { state.page.text.paragraphs[it].style.checked } }
    assertEquals(listOf(59), ticked())
    // A line goes away above: at the same place there is another one, and what was said is about neither.
    val first = offered().first()
    rule.runOnIdle {
      val page = state.page
      val cut = page.text.value.indexOf('\n') + 1
      model.session!!.edit(page.copy(text = PageText(page.text.value.substring(cut), paragraphs = page.text.paragraphs.drop(1).map { it.copy(start = it.start - cut) })))
    }
    ready()
    val before = ticked()
    rule.runOnUiThread { assertFalse(sheet().performAccessibilityAction(first.id, null)) }
    ready()
    assertEquals(before, ticked())
  }

  @Test fun aNoteWhichDoesNotOpenLeavesYouWhereYouWere() {
    note("a", "Fisica")
    note("b", "Chimica")
    note("c", "Storia")
    launch("a")
    rule.runOnIdle { model.switchTo("b") }
    ready()
    File(directory, "c.pn").delete()
    rule.runOnIdle { model.switchTo("c") }
    ready()
    assertEquals("b", model.session?.noteId)
    assertEquals(text(R.string.qlottocf_not_opened), model.message)
    rule.runOnUiThread { model.dismissMessage(); model.close() }
    ready()
    assertEquals("and the way back is the same", "a", model.session?.noteId)
    assertNull(model.message)
  }

  /** D54 · Who has gone away while the other note was being looked for finds the protected one covered. */
  @Test fun aProtectedNoteToWhichOneIsSentBackIsCoveredForWhoHasGoneAway() {
    store.save(NotebookDocument(info = NoteInfo(id = "a", title = "Diario", locked = true)))
    note("b", "Chimica")
    launch()
    val yes = NoteAuthenticator { _, _ -> NoteAuthOutcome.SUCCESS }
    for (away in listOf(false, true)) {
      rule.runOnIdle { model.open("a", yes) }
      ready()
      assertFalse(model.relocked)
      File(directory, "b.pn").delete()
      rule.runOnUiThread { model.switchTo("b", yes) }
      if (away) {
        // Between the two notes, when the first one has already been left.
        val end = System.nanoTime() + 60_000_000_000L
        while (model.session != null) { assertTrue(System.nanoTime() < end); shadowOf(Looper.getMainLooper()).runOneTask() }
        rule.runOnUiThread { model.onAppBackground(); model.onAppResume() }
      }
      ready()
      assertEquals("a", model.session?.noteId)
      assertEquals(away, model.relocked)
      rule.runOnUiThread { model.dismissMessage(); model.close() }
      ready()
      note("b", "Chimica")
    }
  }

  @Test fun aTagSaysWhichNotesDidNotTakeIt() {
    note("a", "Fisica")
    note("b", "Chimica", tags = setOf("Esame"))
    note("c", "Storia")
    launch()
    // Only the writing of this one fails.
    val stuck = File(directory, "c.pn.next").apply { mkdir(); resolve("occupato").createNewFile() }
    rule.runOnIdle { model.batchUpdateTags(listOf("a", "b", "c"), listOf("Esame"), emptyList()) }
    ready()
    assertEquals(app.resources.getQuantityString(R.plurals.qlottoe_batch_tags_updated, 1, 1) + "\n\n" +
      app.resources.getQuantityString(R.plurals.qlottocf_tags_failed, 1, 1) + "\n\n«Storia»", model.message)
    stuck.deleteRecursively()
    rule.runOnUiThread { model.dismissMessage(); model.batchUpdateTags(listOf("c"), listOf("Esame"), emptyList()) }
    ready()
    assertNull(model.message)
    assertEquals(setOf("Esame"), store.load("c").info.tags)
    rule.runOnUiThread { model.batchUpdateTags(listOf("a", "b", "c"), listOf("esame"), emptyList()) }
    ready()
    assertEquals(text(R.string.qlottocf_tags_same), model.passing?.text)
  }
}
