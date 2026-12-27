package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.quaderno.capture.MicPhase
import dev.pampa.pampanotes.quaderno.capture.NotebookCapture
import dev.pampa.pampanotes.quaderno.capture.notebookRecorder
import dev.pampa.pampanotes.quaderno.editor.NoteThumbnail
import dev.pampa.pampanotes.quaderno.editor.SideBySide
import dev.pampa.pampanotes.quaderno.editor.ThumbnailCache
import dev.pampa.pampanotes.quaderno.library.LibraryAction
import dev.pampa.pampanotes.quaderno.library.shownTitle
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Lotto DK · What the app does by itself: a blank note, a voice without a name, a long wait, a PDF during the lesson. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1280dp-h1280dp-mdpi")
class LottoDKTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
  private val desk by lazy {
    SideBySide(rule, ApplicationProvider.getApplicationContext(), { ShadowLooper.idleMainLooper(it, TimeUnit.MILLISECONDS) })
  }
  private val part = "dal-vivo"
  private fun wait(done: () -> Boolean) = rule.waitUntil(20_000L) { ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); done() }

  @After fun silence() {
    NotebookCapture.finish(part)
    val end = System.nanoTime() + 5_000_000_000L
    while (NotebookCapture.state.value.phase !in setOf(MicPhase.IDLE, MicPhase.STOPPED, MicPhase.FAILED) && System.nanoTime() < end) {
      ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); Thread.sleep(2)
    }
    NotebookCapture.release(part)
  }

  private fun SideBySide.did(what: QuadernoViewModel.() -> Unit) { rule.runOnUiThread { model.what() }; settle() }
  private fun SideBySide.says(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
  private fun SideBySide.trashed(id: String) = model.store.load(id).info.trashedAt != null
  private fun SideBySide.blank(paged: Boolean = false): String {
    did { if (paged) createPaged(NoteInfo.ROOT, Paper.PLAIN) else create(NoteInfo.ROOT, Paper.PLAIN) }
    return model.session!!.noteId
  }

  // ---------- 1 · A blank note ----------

  @Test fun aNoteLeftAsItWasBornGoesInTheTrashAndCanComeBack() = desk.run {
    start()
    val unused = app.getString(R.string.qlottodk_unused)
    for (born in listOf<SideBySide.() -> String>({ blank() }, { blank(paged = true) }, { did { createFromShortcut() }; model.session!!.noteId })) {
      val id = born()
      did { close() }
      assertNull(model.session)
      assertTrue(trashed(id))
      wait { says(unused) }
      assertFalse(model.catalog.notes.single { it.id == id }.trashedAt == null)
      did { settleUndo(undo!!, perform = true) }
      assertFalse(trashed(id))
      // Somebody wanted it: from now on it is a note like the others.
      did { open(id) }
      did { close() }
      assertFalse(trashed(id))
    }
    assertEquals(3, model.catalog.notes.size)
  }

  @Test fun whatSomebodyTouchedStays() = desk.run {
    start()
    val point = InkPoints.Builder().apply { add(10f, 10f, 0, .5f); add(20f, 20f, 8, .5f) }.build()
    val touches = linkedMapOf<String, NotebookSession.() -> Unit>(
      "a word" to { edit(state.value.page.copy(text = PageText("Onde"))) },
      "a stroke" to { edit(state.value.page.copy(strokes = listOf(PenStroke(points = point)))) },
      "a title" to { rename("Fisica") },
      "a star" to { favorite(true) },
      "another paper" to { edit(state.value.page.copy(paper = Paper.DOTS)) },
    )
    for ((what, touch) in touches) {
      val id = blank()
      rule.runOnUiThread { model.session!!.touch() }
      did { close() }
      assertFalse(what, trashed(id))
    }
    // A model has its own words, and one from before is not of today.
    did { createFromTemplate(NoteInfo.ROOT, NoteTemplateId.entries.first()) }
    did { close() }
    val old = model.store.save(NotebookDocument(info = NoteInfo(title = "")))
    open(old)
    did { close() }
    assertTrue(model.store.catalog().notes.none { it.trashedAt != null })
    assertNull(model.undo)
  }

  /** On a phone the whole sheet is in sight, and a finger which moves a little makes it longer. */
  @Test fun aBlankSheetPulledByAFingerIsStillBlank() = desk.run {
    start()
    val id = blank()
    rule.runOnUiThread { model.session!!.run { edit(state.value.page.copy(height = state.value.page.height + 400f)) } }
    assertFalse("nothing to go back to", model.session!!.state.value.canUndo)
    did { close() }
    assertTrue(trashed(id))
    // Written, and then taken away with Undo: somebody has been there.
    val written = blank()
    rule.runOnUiThread { model.session!!.run { edit(state.value.page.copy(text = PageText("Onde"))); undo() } }
    did { close() }
    assertFalse(trashed(written))
  }

  @Test fun fromTheWidgetTheBlankNoteGoesToo() = desk.run {
    start()
    val id = blank()
    did { openSearchFromShortcut() }
    assertNull(model.session)
    assertTrue(trashed(id))
  }

  @Test fun aNoteWhichAnotherProcessChangedStays() = desk.run {
    start()
    val id = blank()
    // As the exchange with another device would do.
    NotebookStore(File(app.filesDir, "quaderno")).updateInfo(id) { it.copy(tags = setOf("esame")) }
    did { close() }
    assertFalse(trashed(id))
    // Only its pages, with the same card.
    val other = blank()
    val outside = NotebookStore(File(app.filesDir, "quaderno"))
    val info = outside.load(other).info
    outside.save(outside.load(other).let { it.copy(pages = listOf(it.pages.single().copy(text = PageText("Da un altro dispositivo")))) })
    outside.updateInfo(other) { info }
    did { close() }
    assertFalse(trashed(other))
  }

  // ---------- 2 · A voice without a title ----------

  @Test fun aVoiceWithoutATitleIsCalledByItsDay() = desk.run {
    // Without a voice nothing changes.
    val written = NotebookStore(File(app.filesDir, "quaderno")).save(NotebookDocument(info = NoteInfo(title = ""), pages = listOf(NotePage(text = PageText("Onde")))))
    start()
    val id = blank()
    record()
    NotebookCapture.finish(part)
    wait { NotebookCapture.state.value.phase == MicPhase.IDLE }
    settle()
    did { close() }
    assertFalse("a voice is not a blank note", trashed(id))
    val note = model.catalog.notes.single { it.id == id }
    assertEquals("", note.title)
    val moment = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT, java.util.Locale.ITALIAN).format(note.createdAt)
    val name = app.getString(R.string.qlottodk_voice, moment)
    wait { says(name) }
    wait { says(app.getString(R.string.qlibrary_untitled)) }
    // The switch between the notes knows it by the same name.
    did { open(id) }; did { switchTo(written.info.id) }
    tap(R.string.qnav_switch)
    wait { says(name) }
    did { switchTo(id) }
    did { close() }
    did { close() }
    did { manage(listOf(id), LibraryAction.Protect(true), auth) }
    assertFalse("the day of a protected voice is not told", says(name))
  }

  /** D54 · When it was recorded is something of the note, wherever its name is asked for. */
  @Test fun theDayOfAProtectedVoiceIsNotTold() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    fun name(info: NoteInfo, voice: Boolean = true) = info.shownTitle(app.resources, java.util.Locale.ITALIAN, voice)
    val untitled = app.getString(R.string.qlibrary_untitled)
    val info = NoteInfo(createdAt = 1_766_650_000_000L)
    assertTrue(name(info).startsWith("Registrazione del "))
    assertEquals(untitled, name(info.copy(locked = true)))
    assertEquals(untitled, name(info, voice = false))
    assertEquals("Fisica", name(info.copy(title = "Fisica", locked = true)))
  }

  // ---------- 3 · A long wait ----------

  @Test fun theScreenStaysOnOnlyForALongWork() = desk.run {
    fun kept(view: View = root): Boolean = view.keepScreenOn || view is ViewGroup && (0 until view.childCount).any { kept(view.getChildAt(it)) }
    start()
    val busy = QuadernoViewModel::class.java.getDeclaredMethod("setBusy", Boolean::class.java).apply { isAccessible = true }
    rule.runOnUiThread { busy.invoke(model, true) }
    rule.waitForIdle()
    rule.mainClock.advanceTimeBy(2_000)
    assertFalse("a moment does not count", kept())
    rule.mainClock.advanceTimeBy(4_000); rule.waitForIdle()
    assertTrue(kept())
    // Whoever is asked for a fingerprint is awake, or has gone away.
    val asking = QuadernoViewModel::class.java.getDeclaredMethod("setAuthenticating", Boolean::class.java).apply { isAccessible = true }
    rule.runOnUiThread { asking.invoke(model, true) }
    rule.waitForIdle()
    assertFalse(kept())
    rule.runOnUiThread { asking.invoke(model, false) }
    rule.waitForIdle()
    rule.mainClock.advanceTimeBy(6_000); rule.waitForIdle()
    assertTrue(kept())
    rule.runOnUiThread { busy.invoke(model, false) }
    rule.waitForIdle()
    assertFalse(kept())
  }

  // ---------- 4 · The pictures of the library ----------

  /** While something else holds the note, the check of what was kept has to wait: what is shown before it is what is seen first. */
  @Test fun aPictureAlreadyDrawnIsThereFromTheFirstFrame() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val store = NotebookStore(File(app.filesDir, "quaderno"))
    val note = store.save(NotebookDocument(info = NoteInfo(title = "onde"), pages = listOf(NotePage(text = PageText("Interferenza")))))
    val media = NotebookMedia(app, store)
    var shown by mutableStateOf(true)
    rule.setContent { PampaTheme(EngineSettings()) { Box(Modifier.size(200.dp)) { if (shown) NoteThumbnail(note.info, note.revision, store, media) } } }
    wait { ThumbnailCache[note.info, note.revision]?.stamp != null }
    fun atOnce(): Boolean {
      rule.runOnIdle { shown = false }; rule.waitForIdle()
      val held = java.util.concurrent.CountDownLatch(1); val leave = java.util.concurrent.CountDownLatch(1)
      val other = kotlin.concurrent.thread { store.deliver(mapOf(note.info.id to store.inspect(note.info.id).revision)) { held.countDown(); leave.await() } }
      held.await()
      try {
        rule.runOnIdle { shown = true }; rule.waitForIdle()
        return rule.onNodeWithContentDescription("onde").getUnclippedBoundsInRoot().width > 150.dp
      } finally { leave.countDown(); other.join() }
    }
    assertTrue(atOnce())
    assertTrue("and it stays", rule.onNodeWithContentDescription("onde").getUnclippedBoundsInRoot().width > 150.dp)
    // D54 · Protected by somebody else, with the library still showing the list of before: not even for a frame.
    store.save(note.copy(info = note.info.copy(locked = true)))
    assertFalse(atOnce())
  }

  // ---------- 5 · A PDF during the lesson ----------

  private fun SideBySide.record() {
    val session = model.session!!
    assertTrue(session.reserveRecording(CaptureDraft(partId = part, title = "")))
    settle()
    wait { session.state.value.save != SaveState.SAVING }
    val wave = File(File(app.filesDir, "voice-drafts").apply { mkdirs() }, "$part.wav")
    CoroutineScope(Dispatchers.IO).async { notebookRecorder.start(part, wave, app.filesDir, { true }, { it.confirm {} }) { CountingMicrophone() } }
    wait { NotebookCapture.state.value.phase == MicPhase.RECORDING }
    val from = NotebookCapture.elapsedMs()
    wait { NotebookCapture.elapsedMs() >= from + 300 }
  }

  private fun SideBySide.arrived(note: NotebookDocument) {
    val set = QuadernoViewModel::class.java.getDeclaredMethod("setAddedPdf", String::class.java).apply { isAccessible = true }
    rule.runOnUiThread { set.invoke(model, note.info.id) }
    wait { says(app.getString(R.string.qn_pdf_in_folder)) }
  }

  @Test fun aPdfWhichArrivesDuringTheLessonOpensBesideIt() = desk.run {
    openBoth(); tapPane(R.string.qlotto6_split_close)
    record()
    arrived(exercises)
    assertFalse("to open it would end the recording", says(app.getString(R.string.qlottoby_open)))
    rule.onNodeWithText(app.getString(R.string.qlottodk_beside)).assertIsDisplayed().performClick()
    settle()
    assertEquals(exercises.info.id, model.visibleReferenceDoc?.info?.id)
    assertEquals(MicPhase.RECORDING, NotebookCapture.state.value.phase)
    assertEquals(lesson.info.id, model.session!!.noteId)
    wait { model.addedPdf == null }
    // Where there is no room for two sheets it is only said, also when the window changes under it.
    tapPane(R.string.qlotto6_split_close)
    arrived(exercises)
    wait { says(app.getString(R.string.qlottodk_beside)) }
    resize(700)
    wait { !says(app.getString(R.string.qlottodk_beside)) }
    assertFalse(says(app.getString(R.string.qlottoby_open)))
    // The lesson ends, and it can be opened.
    NotebookCapture.finish(part)
    wait { NotebookCapture.state.value.phase == MicPhase.IDLE }
    settle()
    if (model.addedPdf == null) arrived(exercises)
    wait { says(app.getString(R.string.qlottoby_open)) }
  }

  @Test fun aPdfWhichArrivesWhileWritingOpensWithATouch() = desk.run {
    openBoth(); tapPane(R.string.qlotto6_split_close)
    // Two in a row: the last one is the one which opens.
    val other = model.store.save(NotebookDocument(info = NoteInfo(title = "Formule"), pages = listOf(NotePage(text = PageText("Formule")))))
    arrived(other)
    arrived(exercises)
    settle()
    rule.onNodeWithText(app.getString(R.string.qlottoby_open)).assertIsDisplayed().performClick()
    settle()
    assertEquals(exercises.info.id, model.session!!.noteId)
    // Back brings to the lesson.
    did { close() }
    assertEquals(lesson.info.id, model.session!!.noteId)
  }
}
