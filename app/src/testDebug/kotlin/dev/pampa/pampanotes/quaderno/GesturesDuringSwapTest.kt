package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.graphics.Bitmap
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.ink.InkClip
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.quaderno.editor.SideBySide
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

/** Lotto AV · Study tape and a paste which are not finished when ⇄ closes the note. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1280dp-h1280dp-mdpi")
class GesturesDuringSwapTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
  private val desk by lazy {
    SideBySide(rule, ApplicationProvider.getApplicationContext(), { ShadowLooper.idleMainLooper(it, TimeUnit.MILLISECONDS) })
  }
  private val pen = MotionEvent.TOOL_TYPE_STYLUS
  private val finger = MotionEvent.TOOL_TYPE_FINGER
  private val disk = SlowDisk()
  @After fun clear() = InkClipboard.clear(desk.app)

  private fun line(y: Float, brush: Brush = Brush.MONOLINE) = PenStroke(brush = brush, width = if (brush == Brush.TAPE) 40f else 3f,
    points = InkPoints.Builder().apply { for (i in 0..40) add(200f + i * 10f, y, i * 8, .5f) }.build())

  private fun SideBySide.notes(tool: Int, vararg ink: PenStroke) {
    start { disk.slow(this); device.chooseDrawWithFinger(tool == finger) }
    lesson = model.store.save(NotebookDocument(info = NoteInfo(title = "Lezione", folderId = NoteInfo.ROOT), pages = listOf(NotePage(strokes = ink.asList()))))
    exercises = model.store.save(NotebookDocument(info = NoteInfo(title = "Esercizi", folderId = NoteInfo.ROOT)))
    open(lesson); beside(exercises)
  }

  // ---------- Tape ----------

  /** A strip under the pen when the note leaves: it covers as far as the pen had arrived, as a whole strip does. */
  private fun tape(tool: Int, overAnother: Boolean) = desk.run {
    notes(tool, line(600f, if (overAnother) Brush.TAPE else Brush.MONOLINE))
    tap(R.string.qtools_tape)
    val start = rule.runOnIdle {
      val at = editor().pageToScreen(dev.pampa.pampanotes.core.quaderno.input.SheetPoint(300.0, 600.0))
      val origin = IntArray(2).also(editor()::getLocationInWindow)
      Offset(origin[0] + at.x.toFloat(), origin[1] + at.y.toFloat())
    }
    hurry {
      val hand = Contacts(); val nib = hand.down(start, tool)
      hand.write(nib, 1..8)
      rule.runOnUiThread { model.swapWithReference(auth) }
      opened(exercises); moving(32)
      hand.write(nib, 9..14); hand.up(nib)
    }
    val ink = saved(lesson)
    assertEquals(2, ink.size)
    assertEquals(Brush.TAPE, ink.last().brush)
    val strip = ink.last().points
    assertTrue("the whole strip, ${strip.size} points", strip.x(strip.size - 1) - strip.x(0) > 60f)
    assertTrue(saved(exercises).isEmpty())
    assertNull(model.message)
    // The same strip, without ⇄, is one Undo away when the lesson comes back.
    swap(); assertEquals(ink, strokes())
  }
  @Test fun aStripUnderThePen() = tape(pen, overAnother = false)
  @Test fun aStripUnderTheFinger() = tape(finger, overAnother = false)
  @Test fun aStripWhichBeginsOnAnother() = tape(pen, overAnother = true)

  /** Not yet a strip nor a tap: nothing to keep, and the answer stays covered. */
  @Test fun aStillContactOnAStrip() = desk.run {
    notes(pen, line(600f, Brush.TAPE)); tap(R.string.qtools_tape)
    val start = rule.runOnIdle {
      val at = editor().pageToScreen(dev.pampa.pampanotes.core.quaderno.input.SheetPoint(300.0, 600.0))
      val origin = IntArray(2).also(editor()::getLocationInWindow)
      Offset(origin[0] + at.x.toFloat(), origin[1] + at.y.toFloat())
    }
    hurry {
      val hand = Contacts(); val nib = hand.down(start, pen)
      rule.runOnUiThread { model.swapWithReference(auth) }
      opened(exercises); moving(32); hand.up(nib)
    }
    assertEquals(1, saved(lesson).size); assertTrue(saved(exercises).isEmpty())
    assertNull(model.message)
  }

  // ---------- Paste ----------

  private fun SideBySide.copied(photos: Int): InkClipboard.Entry {
    val files = (1..photos).associate { i ->
      val file = File(app.cacheDir, "appunti-$i.png")
      Bitmap.createBitmap(60 + i, 40, Bitmap.Config.ARGB_8888).run { file.outputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it) } }
      NotebookArchive.sha256(file) to file
    }
    val images = files.entries.mapIndexed { i, (sha, file) -> PageImage("foto$i", Asset(sha, file.length(), "image/png"), 120f, 140f, 90f, 60f) }
    val ink = line(300f)
    val page = NotePage(strokes = listOf(ink), images = images)
    val entry = InkClipboard.copy(app, "origine", checkNotNull(InkClip.capture(page, images.mapTo(hashSetOf(ink.id)) { it.id })), null)
    InkClipboard.fill(app, entry) { asset, target -> files.getValue(asset.sha256).copyTo(target) }
    rule.waitUntil(20_000L) { entry.settled }
    return entry
  }

  private fun SideBySide.assertNowhereElse() {
    val other = model.store.load(exercises.info.id)
    assertTrue(other.pages.all { it.strokes.isEmpty() && it.images.isEmpty() })
  }

  /** Pressed while the file is being written: the note closes with what was pasted. */
  private fun pasteWhileSaving(photos: Int) = desk.run {
    notes(pen); copied(photos)
    disk.held = lesson.info.id
    hurry {
      rule.runOnUiThread { model.session!!.rename("Lezione di oggi"); model.swapWithReference(auth) }
      disk.letGo(300)
      rule.runOnUiThread { assertTrue(editor().onPasteInk()) }
      disk.letGo(300); disk.release(); opened(exercises)
    }
    val page = model.store.load(lesson.info.id).also { assertTrue(it.missingMedia.isEmpty()) }.pages.single()
    assertEquals(1, page.strokes.size); assertEquals(photos, page.images.size)
    assertNowhereElse(); assertNull(model.message)
  }
  @Test fun inkPastedWhileTheFileIsWritten() = pasteWhileSaving(photos = 0)
  @Test fun aPhotoPastedWhileTheFileIsWritten() = pasteWhileSaving(photos = 1)

  /** Pressed at the very end: either it is in the lesson, or the writer reads that it is not. */
  @Test fun aPhotoPastedAsTheNoteCloses() = desk.run {
    notes(pen)
    var entered = 0; var told = 0
    for (round in 0 until 12) {
      copied(photos = 24)
      val before = model.store.load(lesson.info.id).pages.single().images.size
      var pressed = false
      hurry {
        val session = model.session!!
        rule.runOnUiThread { session.rename("Lezione $round"); model.swapWithReference(auth) }
        // The file is written and the library read again: only the last look at the two notes is missing.
        val read = model.catalog
        val end = System.nanoTime() + 20_000_000_000L
        while (model.catalog === read) { assertTrue("⇄ never read the library again", System.nanoTime() < end); ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); Thread.sleep(0, 200_000) }
        repeat(round % 4) { ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS) }
        rule.runOnUiThread { pressed = model.session === session; if (pressed) editor().onPasteInk() }
        opened(exercises)
      }
      val now = model.store.load(lesson.info.id)
      assertTrue(now.missingMedia.isEmpty())
      when (val more = now.pages.single().images.size - before) {
        24 -> { assertTrue(pressed); assertNull(model.message); entered++ }
        0 -> { assertEquals("round $round", pressed, model.message != null); if (pressed) told++ }
        else -> fail("half a paste: $more")
      }
      assertNowhereElse()
      rule.runOnUiThread { model.message = null; model.swapWithReference(auth) }; settle()
      assertEquals(lesson.info.id, model.session?.noteId)
    }
    assertTrue("neither way was seen", entered + told > 0)
  }
}
