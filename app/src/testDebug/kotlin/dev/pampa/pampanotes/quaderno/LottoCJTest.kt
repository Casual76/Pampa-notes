package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.ClipboardManager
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
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Lotto CJ · What changes place is not lost on the way. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [32], application = Application::class, qualifiers = "it-w1280dp-h1280dp-mdpi")
class LottoCJTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val store by lazy { NotebookStore(File(app.filesDir, "quaderno")) }
  private lateinit var model: QuadernoViewModel
  private val manager get() = app.getSystemService(ClipboardManager::class.java)
  private val minute = AudioAnchor("parte", 720L, 900L)
  private val yes = NoteAuthenticator { _, _ -> NoteAuthOutcome.SUCCESS }

  @Before fun receivers() {
    val cache = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
    (cache.get(null) as MutableMap<*, *>).clear()
    org.robolectric.Shadows.shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
  }
  private fun sheet(): NotebookSheet {
    fun find(view: View): NotebookSheet? {
      if (view is NotebookSheet) return view
      if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
      return null
    }
    return checkNotNull(find(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single().window.decorView))
  }
  private fun ready() {
    rule.waitUntil(60_000L) { ShadowLooper.idleMainLooper(); !model.busy }
    rule.waitForIdle()
  }
  private fun open(text: PageText, locked: Boolean = false) {
    val file = File(app.cacheDir, "voce.m4a").apply { writeBytes(ByteArray(500) { it.toByte() }) }
    val voice = Asset(NotebookArchive.sha256(file), file.length(), "audio/mp4")
    store.save(NotebookDocument(info = NoteInfo(id = "n", title = "Lezione", locked = locked), pages = listOf(NotePage(id = "a", text = text)), paginated = true,
      recordings = listOf(Recording(id = "voce", parts = listOf(RecordingPart("parte", voice, 3_000L))))), mapOf(voice.sha256 to file))
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.setContent { QuadernoApp(model) }
    ready()
    rule.runOnIdle { model.open("n", yes) }
    ready()
    rule.onNodeWithContentDescription(app.getString(R.string.qtools_keyboard)).performScrollTo().performClick()
    ready()
  }
  private val text get() = requireNotNull(model.session).state.value.page.text
  private fun select(start: Int, end: Int = start) = rule.runOnIdle { sheet().editor.setSelection(start, end) }
  private fun press(code: Int) {
    rule.runOnIdle { for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) sheet().dispatchKeyEvent(KeyEvent(0L, 0L, action, code, 0, KeyEvent.META_CTRL_ON)) }
    rule.waitForIdle()
    ready()
  }

  @Test fun aSentenceWhichChangesPlaceKeepsItsMinute() {
    open(PageText("titolo\nuno\nprincipio di inerzia", anchors = listOf(TextAnchor(11, 31, minute))))
    select(21, 31)
    press(KeyEvent.KEYCODE_X)
    assertEquals("titolo\nuno\nprincipio ", text.value)
    select(7)
    press(KeyEvent.KEYCODE_V)
    assertEquals("titolo\ndi inerziauno\nprincipio ", text.value)
    assertEquals(listOf(TextAnchor(7, 17, minute), TextAnchor(21, 31, minute)), text.anchors)
    // A second time it is a copy, and says nothing about when.
    select(0)
    press(KeyEvent.KEYCODE_V)
    assertEquals("di inerziatitolo\ndi inerziauno\nprincipio ", text.value)
    assertEquals(listOf(17, 31), text.anchors.map { it.start })
  }

  @Test fun whatWasCutFromAProtectedNoteIsInItWhenItCloses() {
    val before = PageText("primo\nsecondo paragrafo\nterzo", anchors = listOf(TextAnchor(6, 23, minute)))
    open(before, locked = true)
    select(6, 24)
    press(KeyEvent.KEYCODE_X)
    assertEquals("primo\nterzo", text.value)
    rule.runOnUiThread { model.close() }
    ready()
    assertEquals(before, store.load("n").pages.single().text)
    assertEquals(app.getString(R.string.qlottocj_words_back), model.message)
    assertNotEquals("secondo paragrafo\n", manager.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString())
  }

  /** From the review: the clipboard of a protected note is emptied also when it is covered, and when it is not protected any more. */
  @Test fun whatWasCutIsInTheNoteAlsoBehindAnotherAppAndWithoutProtection() {
    val before = PageText("primo\nsecondo paragrafo\nterzo", anchors = listOf(TextAnchor(6, 23, minute)))
    open(before, locked = true)
    select(6, 24)
    press(KeyEvent.KEYCODE_X)
    rule.runOnUiThread { model.onAppBackground() }
    rule.waitUntil(20_000) { ShadowLooper.idleMainLooper(); store.load("n").pages.single().text == before }
    assertNull("nothing of it is kept under the cover", model.editorDrafts.cutWords)
    assertNull("nothing is said over the cover", model.message)
    rule.runOnUiThread { model.onAppResume(); model.unlockActiveNote(yes) }
    ready()
    assertEquals(before, text)
    assertEquals(app.getString(R.string.qlottocj_words_back), model.message)
    rule.runOnUiThread { model.dismissMessage() }
    // The keys are for the words again as soon as the note can be seen.
    var seen = ""
    try {
      rule.waitUntil(20_000) {
        ShadowLooper.idleMainLooper()
        rule.runOnIdle {
          val words = sheet().editor
          seen = "attached=${words.isAttachedToWindow} window=${words.hasWindowFocus()} shown=${words.isShown} enabled=${words.isEnabled} focusable=${words.isFocusable} focused=${sheet().rootView.findFocus()}"
          words.hasFocus() || words.requestFocus()
        }
      }
    } catch (late: Throwable) { throw AssertionError(seen, late) }
    select(6, 24)
    press(KeyEvent.KEYCODE_X)
    assertEquals(rule.runOnIdle { "${model.message} focus=${sheet().editor.hasFocus()} from=${sheet().editor.selectionStart} to=${sheet().editor.selectionEnd}" }, "primo\nterzo", text.value)
    rule.runOnUiThread { model.toggleActiveNoteLock(yes) }
    ready()
    assertFalse(requireNotNull(model.session).state.value.document.info.locked)
    assertEquals(before, text)
  }

  /** Here the note is not protected, but who has written it in the meantime did it: with what is written here goes also what was cut. */
  @Test fun whatWasCutIsInTheVersionWhichIsKeptInAConflict() {
    val before = PageText("primo\nsecondo paragrafo\nterzo")
    open(before)
    val seen = store.load("n")
    store.save(seen.copy(info = seen.info.copy(locked = true), pages = listOf(seen.pages.single().copy(text = PageText("dal telefono")))))
    select(6, 24)
    press(KeyEvent.KEYCODE_X)
    rule.waitUntil(20_000) { ShadowLooper.idleMainLooper(); requireNotNull(model.session).state.value.save == SaveState.CONFLICT }
    rule.runOnUiThread { model.resolveConflictKeepLocal(yes) }
    ready()
    val kept = store.load("n")
    assertTrue(kept.info.locked)
    assertEquals(before, kept.pages.single().text)
  }

  /** Cut, taken elsewhere, and the first note is protected later: they have changed note, and do not come back. */
  @Test fun whatHasGoneElsewhereDoesNotComeBack() {
    open(PageText("uno\ndue\ntre"))
    select(4, 8)
    press(KeyEvent.KEYCODE_X)
    rule.runOnUiThread { model.close() }
    ready()
    rule.runOnIdle { model.open("n", yes) }
    ready()
    rule.runOnUiThread { model.toggleActiveNoteLock(yes) }
    ready()
    rule.runOnUiThread { model.close() }
    ready()
    assertEquals("uno\ntre", store.load("n").pages.single().text.value)
  }

  @Test fun whatWasPastedDoesNotComeBackTwice() {
    open(PageText("primo\nsecondo paragrafo\nterzo"), locked = true)
    select(6, 24)
    press(KeyEvent.KEYCODE_X)
    select(0)
    press(KeyEvent.KEYCODE_V)
    assertEquals("secondo paragrafo\nprimo\nterzo", text.value)
    rule.runOnUiThread { model.close() }
    ready()
    assertEquals("secondo paragrafo\nprimo\nterzo", store.load("n").pages.single().text.value)
    assertNull(model.message)
  }

  /** The note is not protected: its words stay in the clipboard, to be pasted somewhere else. */
  @Test fun whatWasCutFromAnyOtherNoteStaysInTheClipboard() {
    open(PageText("primo\nsecondo paragrafo\nterzo"))
    select(6, 24)
    press(KeyEvent.KEYCODE_X)
    rule.runOnUiThread { model.close() }
    ready()
    assertEquals("primo\nterzo", store.load("n").pages.single().text.value)
    assertEquals("secondo paragrafo\n", manager.primaryClip?.getItemAt(0)?.text?.toString())
    assertNull(model.message)
  }

  private fun undo() {
    rule.runOnIdle { requireNotNull(model.session).undo() }
    ready()
  }

  @Test fun undoGivesBackTheTableWhichWasOnTheScreen() {
    open(PageText("\n", tables = listOf(TextTable("t", 0, listOf(listOf("Lun", ""), listOf("", ""))))))
    rule.runOnUiThread { model.editorDrafts.editingTable = "a" to "t" }
    ready()
    rule.onNode(hasSetTextAction() and hasAnyAncestor(hasContentDescription(app.getString(R.string.qn6_table_cell_label, 1, 2)))).performScrollTo().performTextReplacement("Fisica")
    rule.onNodeWithText(app.getString(R.string.qn6_table_delete)).performScrollTo().performClick()
    ready()
    assertTrue(text.tables.isEmpty())
    undo()
    assertEquals(listOf(listOf("Lun", "Fisica"), listOf("", "")), text.tables.single().rows)
    undo()
    assertEquals("the cells are a step of their own", listOf(listOf("Lun", ""), listOf("", "")), text.tables.single().rows)
  }
}
