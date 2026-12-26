package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.ink.SelectionEdits
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// ImageDecoder reads files on this SDK.
@Config(sdk = [34], application = Application::class, qualifiers = "it-w1280dp-h1280dp-mdpi")
class TurningWithObjectsTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val desk by lazy { SideBySide(rule, app, { ShadowLooper.idleMainLooper(it, TimeUnit.MILLISECONDS) }) }
  private val session get() = checkNotNull(desk.model.session)
  private val page get() = session.state.value.page
  private val ids = setOf("first", "second")
  private fun action(id: Int) = rule.onNodeWithContentDescription(app.getString(id))
  private fun button(id: Int) = rule.onNodeWithText(app.getString(id))

  private fun startNote() {
    desk.start()
    val file = File(app.cacheDir, "blackboard.png")
    val bitmap = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888)
    try {
      file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    } finally { bitmap.recycle() }
    val asset = Asset(NotebookArchive.sha256(file), file.length(), "image/png")
    val photo = PageImage("photo", asset, 140f, 230f, 200f, 100f)
    val lines = listOf("first", "second", "other").mapIndexed { i, id ->
      PenStroke(id = id, brush = Brush.MONOLINE, points = InkPoints.Builder().apply {
        add(140f, 180f + 150 * i, 0)
        add(480f, 180f + 150 * i, 100)
      }.build())
    }
    val note = NotebookDocument(info = NoteInfo(title = "Lezione"), paginated = true,
      pages = listOf(NotePage(strokes = lines, images = listOf(photo)), NotePage()))
    desk.open(desk.model.store.save(note, mapOf(asset.sha256 to file)))
    assertFalse(session.state.value.canUndo)
  }

  private fun turn() {
    val old = rule.runOnIdle { desk.editor() }
    desk.recreate()
    rule.waitForIdle()
    desk.settle()
    assertNotSame(old, rule.runOnIdle { desk.editor() })
  }

  private fun choose() {
    action(R.string.qtools_lasso).performScrollTo().performClick()
    rule.waitForIdle()
    rule.runOnIdle { desk.editor().selectWhenShown(ids) }
    rule.waitForIdle()
    action(R.string.qn_transform_selection).performScrollTo().performClick()
    action(R.string.qn_rotate).performScrollTo().performClick()
    action(R.string.qn_larger).performScrollTo().performClick()
    rule.waitForIdle()
  }

  private fun undoOnce(before: NotePage) {
    assertTrue(session.state.value.canUndo)
    rule.runOnIdle { session.undo() }
    rule.waitForIdle()
    assertEquals(before, page)
    assertFalse(session.state.value.canUndo)
  }

  @Test fun theLassoAloneSurvivesUntilTheWriterClearsIt() {
    startNote()
    rule.runOnIdle { desk.editor().selectWhenShown(ids) }
    rule.waitForIdle()
    turn()
    assertEquals(ids, rule.runOnIdle { desk.editor().selectedObjects()?.first })
    action(R.string.qn_clear_selection).performClick()
    rule.waitForIdle()
    turn()
    assertNull(rule.runOnIdle { desk.editor().selectedObjects() })
    assertFalse(session.state.value.canUndo)
  }

  /** Scrivere, o il salvataggio che finisce, cambia la pagina e non gli oggetti scelti: restano. Un tratto rifatto con lo stesso nome no. */
  @Test fun onlyTheChosenObjectsDecideWhetherTheGroupIsStillThere() {
    val lines = List(3) { PenStroke(id = "s$it", points = InkPoints.Builder().apply { add(1f, 1f, 0) }.build()) }
    val before = NotePage(strokes = lines)
    val group = LassoDraft(before, setOf("s0", "s1"))
    assertTrue(group.matches(before.copy(text = PageText("Una lettera"))))
    assertTrue(group.matches(before.copy(strokes = lines + lines[0].copy(id = "s3"))))
    assertFalse(group.matches(before.copy(strokes = lines.map { it.copy() })))
    assertFalse(group.matches(before.copy(strokes = lines.drop(1))))
    assertFalse(group.matches(NotePage(strokes = lines)))
  }

  @Test fun theLassoAndItsQuarterTurnReturnAndApplyTogether() {
    startNote()
    val before = page
    choose()
    turn()
    assertEquals(ids, rule.runOnIdle { desk.editor().selectedObjects()?.first })
    assertFalse(session.state.value.canUndo)
    button(R.string.qn_apply).assertIsEnabled().performClick()
    rule.waitForIdle()
    rule.waitUntil(10_000) { ShadowLooper.idleMainLooper(); session.state.value.canUndo }
    rule.waitForIdle()
    assertEquals(SelectionEdits.adjust(before, ids, 1.1f, 90f, null), page)
    undoOnce(before)
  }

  private fun waitForPhoto() {
    rule.waitForIdle()
    rule.waitUntil(10_000) {
      ShadowLooper.idleMainLooper()
      rule.onAllNodesWithContentDescription(app.getString(R.string.qn_crop)).fetchSemanticsNodes().isNotEmpty()
    }
    rule.waitForIdle()
  }

  private fun cropAndTurn() {
    rule.runOnIdle { desk.editor().onImage(page.images.single()) }
    waitForPhoto()
    // Si trascina oltre il limite: restano due delle venti colonne, indipendentemente dallo slop.
    action(R.string.qn_crop).performScrollTo().performTouchInput {
      down(Offset(width * .05f, height * .1f))
      repeat(6) { moveBy(Offset(width * .18f, 0f)) }
      up()
    }
    action(R.string.qlottoe_image_rotate_right).performScrollTo().performClick()
    action(R.string.qn_larger).performScrollTo().performClick()
    turn()
    button(R.string.qn_apply).assertExists()
    waitForPhoto()
    assertFalse(session.state.value.canUndo)
  }

  @Test fun thePhotoReturnsWithItsCropScaleAndAngleAndOnlyOneUndo() {
    startNote()
    val before = page
    cropAndTurn()
    button(R.string.qn_apply).assertIsEnabled().performClick()
    rule.waitForIdle()
    assertEquals(before.images.single().reframed(Crop(left = .9f), 1.15f, 90f), page.images.single())
    undoOnce(before)
  }

  @Test fun cancelAfterTurningLeavesThePhotoAloneAndThePanelClosed() {
    startNote()
    val before = page
    cropAndTurn()
    button(R.string.qn_cancel).performClick()
    rule.waitForIdle()
    turn()
    button(R.string.qn_apply).assertDoesNotExist()
    assertEquals(before, page)
    assertFalse(session.state.value.canUndo)
  }

  @Test fun reusingAnIdOrLeavingThePageDropsThePreview() {
    startNote()
    choose()
    turn()
    button(R.string.qn_apply).assertIsEnabled()
    rule.runOnIdle {
      val changed = page.strokes.map { if (it.id == "first") it.copy(width = it.width + 2f) else it }
      checkNotNull(session.editFrom(page, page.copy(strokes = changed)))
    }
    rule.waitForIdle()
    button(R.string.qn_apply).assertDoesNotExist()
    assertNull(rule.runOnIdle { desk.editor().selectedObjects() })
    rule.runOnIdle { desk.editor().onImage(page.images.single()) }
    waitForPhoto()
    rule.runOnIdle { session.showPage(1) }
    rule.waitForIdle()
    rule.runOnIdle { session.showPage(0) }
    rule.waitForIdle()
    turn()
    button(R.string.qn_apply).assertDoesNotExist()
  }

  @Test fun aPhotoWithTheSameIdCannotInheritTheCrop() {
    startNote()
    cropAndTurn()
    val other = page.images.single().copy(left = 240f)
    rule.runOnIdle { checkNotNull(session.editFrom(page, page.copy(images = listOf(other)))) }
    rule.waitForIdle()
    button(R.string.qn_apply).assertDoesNotExist()
    turn()
    button(R.string.qn_apply).assertDoesNotExist()
    assertEquals(other, page.images.single())
  }

  @Test fun protectingRelockingAndClosingForgetTheWorkOnTheGlass() {
    startNote()
    choose()
    turn()
    button(R.string.qn_apply).assertIsEnabled()
    rule.runOnIdle { desk.model.toggleActiveNoteLock(desk.auth) }
    rule.waitForIdle()
    desk.settle()
    assertTrue(session.state.value.document.info.locked)
    button(R.string.qn_apply).assertDoesNotExist()
    assertNull(rule.runOnIdle { desk.editor().selectedObjects() })
    rule.runOnIdle { desk.editor().onImage(page.images.single()) }
    waitForPhoto()
    rule.runOnIdle { desk.model.onAppBackground() }
    rule.waitForIdle()
    assertTrue(desk.model.relocked)
    rule.runOnIdle {
      desk.model.onAppResume()
      desk.model.unlockActiveNote(desk.auth)
    }
    rule.waitForIdle()
    desk.settle()
    assertFalse(desk.model.relocked)
    button(R.string.qn_apply).assertDoesNotExist()
    val note = session.state.value.document
    rule.runOnIdle { desk.editor().onImage(page.images.single()) }
    waitForPhoto()
    rule.runOnIdle { desk.model.close() }
    rule.waitForIdle()
    desk.settle()
    assertNull(desk.model.session)
    desk.open(note)
    button(R.string.qn_apply).assertDoesNotExist()
    assertNull(rule.runOnIdle { desk.editor().selectedObjects() })
  }
}
