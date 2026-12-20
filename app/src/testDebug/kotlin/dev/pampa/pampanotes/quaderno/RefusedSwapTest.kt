package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.editor.SideBySide
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * Lotto AV · ⇄ which cannot go through. The open note stays under the pen, with everything in its file, and the writer
 * knows why. A note which is gone leaves the pane. One which cannot be read for a moment stays where it was.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1280dp-h1280dp-mdpi")
class RefusedSwapTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
  private val desk by lazy {
    SideBySide(rule, ApplicationProvider.getApplicationContext(), { ShadowLooper.idleMainLooper(it, TimeUnit.MILLISECONDS) })
  }
  private val pen = MotionEvent.TOOL_TYPE_STYLUS
  private val disk = SlowDisk()
  private val unreadable = ArrayList<File>()
  @After fun readable() = unreadable.forEach { it.setReadable(true); it.setExecutable(true) }

  private fun SideBySide.notes() {
    start { disk.slow(this) }
    lesson = model.store.save(NotebookDocument(info = NoteInfo(title = "Lezione", folderId = NoteInfo.ROOT)))
    exercises = model.store.save(NotebookDocument(info = NoteInfo(title = "Esercizi", folderId = NoteInfo.ROOT)))
    open(lesson); beside(exercises)
  }
  private fun SideBySide.file(note: NotebookDocument) = app.filesDir.walk().single { it.name == "${note.info.id}.pn" }
  private fun SideBySide.hide(note: NotebookDocument) = file(note).let { unreadable += it; assertTrue(it.setReadable(false)) }
  private fun SideBySide.showAgain(note: NotebookDocument) = assertTrue(file(note).setReadable(true))

  /** The other note changes while this one is being written: the pen is down when ⇄ gives up. */
  private fun whileSaving(gone: Boolean, change: SideBySide.() -> Unit) = desk.run {
    notes()
    disk.held = lesson.info.id
    hurry {
      Contacts().run { val nib = down(at(editor(), .25f, .4f), pen); write(nib, 1..12); up(nib) }
      rule.runOnUiThread { model.swapWithReference(auth) }
      disk.letGo(400)
      val hand = Contacts(); val nib = hand.down(at(editor(), .25f, .6f), pen); hand.write(nib, 1..6)
      change(); disk.release(); until("⇄") { true }
      hand.write(nib, 7..12); hand.up(nib)
    }
    waitForTheFile()
    // With the pane gone the paper is wider: as at any other width, the stroke stays as far as the pen had arrived.
    val (whole, last) = strokes().map { it.points.size }
    if (gone) assertTrue("$last of $whole points", last in 7..whole) else assertEquals("the notice does not cut the stroke", whole, last)
    refused(gone, ink = 2)
  }

  private fun SideBySide.refused(gone: Boolean, ink: Int) {
    assertEquals("the lesson stays open", lesson.info.id, model.session?.noteId)
    assertFalse(model.session!!.closed)
    assertEquals(app.getString(if (gone) R.string.qn_beside_gone else R.string.qn_beside_unreadable), model.message)
    assertEquals("the pane", if (gone) null else exercises.info.id, rule.runOnIdle<String?> { model.visibleReferenceDoc?.info?.id })
    assertEquals(gone, pane() == null)
    assertEquals(ink, strokes().size)
    assertEquals("in the file", strokes(), saved(lesson))
    // The lesson still writes.
    rule.runOnUiThread { model.message = null }
    draw(at(editor(), .25f, .8f)); waitForTheFile()
    assertEquals(ink + 1, saved(lesson).size)
    assertNull(model.message)
  }

  private fun SideBySide.works() {
    showAgain(exercises)
    swap()
    assertEquals("the next ⇄ goes through", exercises.info.id, model.session?.noteId)
    assertEquals(lesson.info.id, rule.runOnIdle<String?> { model.visibleReferenceDoc?.info?.id })
    assertNull(model.message)
  }

  @Test fun theOtherNoteGoesToTheTrash() = whileSaving(gone = true) {
    model.store.save(model.store.load(exercises.info.id).let { it.copy(info = it.info.copy(trashedAt = System.currentTimeMillis())) })
  }
  @Test fun theOtherNoteIsDeleted() = whileSaving(gone = true) { assertTrue(file(exercises).delete()) }
  @Test fun theOtherNoteMovesToAnUnknownFolder() = whileSaving(gone = true) {
    model.store.save(model.store.load(exercises.info.id).let { it.copy(info = it.info.copy(folderId = java.util.UUID.randomUUID().toString())) })
  }
  /** Another device, with a newer version of the app, has just rewritten it. */
  @Test fun theOtherNoteNeedsANewerApp() = whileSaving(gone = true) {
    val file = file(exercises)
    val newer = File(app.cacheDir, "nuova.pn")
    ZipFile(file).use { old -> ZipOutputStream(newer.outputStream()).use { out ->
      for (entry in old.entries()) {
        val bytes = old.getInputStream(entry).use { it.readBytes() }
        out.putNextEntry(ZipEntry(entry.name))
        out.write(if (entry.name == "pampa-note.json") bytes.decodeToString().replace("\"version\":2", "\"version\":3").encodeToByteArray() else bytes)
        out.closeEntry()
      }
    } }
    newer.copyTo(file, overwrite = true)
    assertFalse("a file of a newer app", model.store.inspect(exercises.info.id).supported)
  }
  @Test fun theOtherNoteCannotBeReadForAMoment() {
    whileSaving(gone = false) { hide(exercises) }
    desk.works()
  }

  @Test fun theOtherNoteCannotBeReadFromTheBeginning() = desk.run {
    notes(); hide(exercises)
    swap()
    refused(gone = false, ink = 0)
    works()
  }
  @Test fun theOtherNoteWasDeletedBefore() = desk.run {
    notes(); assertTrue(file(exercises).delete())
    swap()
    refused(gone = true, ink = 0)
  }

  /** It is the open note which cannot be read again: swapping would leave an empty pane. */
  @Test fun theOpenNoteCannotBeReadAfterItsFileIsWritten() = desk.run {
    notes()
    draw(at(editor(), .25f, .4f)); waitForTheFile()
    disk.written = { hide(lesson) }
    rule.runOnUiThread { model.session!!.rename("Lezione di oggi"); model.swapWithReference(auth) }; settle()
    disk.written = {}; showAgain(lesson)
    refused(gone = false, ink = 1)
    works()
  }

  /** D54 · Its header says that it is protected now: even if the rest cannot be read, it does not stay uncovered. */
  @Test fun aNoteProtectedMeanwhileDoesNotStayUncovered() = desk.run {
    notes()
    model.store.save(model.store.load(exercises.info.id).let { it.copy(info = it.info.copy(locked = true)) })
    rule.runOnUiThread {
      model.swapWithReference { _, _ -> hide(exercises); NoteAuthOutcome.SUCCESS }
    }; settle()
    refused(gone = true, ink = 0)
    // The permission given for that ⇄ does not last: the note asks again.
    showAgain(exercises)
    var asked = 0
    rule.runOnUiThread { model.openReference(exercises.info.id) { _, _ -> asked++; NoteAuthOutcome.CANCELLED } }; settle()
    assertEquals(1, asked)
    assertNull(model.referenceDoc)
  }

  /** D54 · The app has read «protected», then something stops ⇄ while the lesson is being saved. */
  private fun protectedThen(stopped: SideBySide.() -> Unit) = desk.run {
    notes()
    model.store.save(model.store.load(exercises.info.id).let { it.copy(info = it.info.copy(locked = true)) })
    disk.held = lesson.info.id
    var asked = 0
    hurry {
      rule.runOnUiThread { model.session!!.rename("Lezione di oggi"); model.swapWithReference { _, _ -> asked++; NoteAuthOutcome.SUCCESS } }
      disk.letGo(800); stopped(); disk.release(); until("⇄") { true }
    }
    disk.written = {}
    assertEquals(1, asked)
    assertEquals(lesson.info.id, model.session?.noteId)
    assertNull("its words are covered", rule.runOnIdle<NotebookDocument?> { model.visibleReferenceDoc })
    assertNotNull(model.message)
  }
  @Test fun aProtectedNoteWhichCannotBeReadAnyMoreIsCovered() { protectedThen { hide(exercises) } }
  @Test fun aProtectedNoteIsCoveredWhenTheLessonCannotBeRead() { protectedThen { disk.written = { if (it == lesson.info.id) hide(lesson) } } }
  @Test fun aProtectedNoteIsCoveredWhenTheLessonCannotBeSaved() { protectedThen { disk.written = { throw IOException("disk") } } }

  /** The whole folder, not only the file, cannot be reached for a moment. */
  @Test fun theFolderCannotBeReadForAMoment() = desk.run {
    notes()
    val folder = file(exercises).parentFile!!.also { unreadable += it }
    assertTrue(folder.setExecutable(false))
    swap()
    assertTrue(folder.setExecutable(true))
    refused(gone = false, ink = 0)
    works()
  }

  /** Something half written next to the file stops every reading of it, even of its size. */
  @Test fun aHalfWrittenFileNextToItDoesNotSayThatItIsGone() = desk.run {
    notes()
    val half = File(file(exercises).path + ".pending").apply { writeBytes(ByteArray(64) { 7 }) }
    swap()
    assertTrue(half.delete())
    refused(gone = false, ink = 0)
    works()
  }
}
