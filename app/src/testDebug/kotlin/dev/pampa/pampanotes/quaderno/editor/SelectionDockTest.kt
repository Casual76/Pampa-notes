package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.RectF
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.quaderno.tools.DockCapsule
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.ui.theme.PampaTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "it-w360dp-h800dp-mdpi")
class SelectionDockTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val stroke = PenStroke(points = InkPoints.Builder().apply {
    add(360f, 210f, 0)
    add(460f, 210f, 30)
  }.build(), width = 4f)
  private val page = NotePage(text = PageText("Ferma"), strokes = listOf(stroke))
  private val note = NotebookDocument(pages = listOf(page))
  private val results = mutableListOf<NotePage>()

  private fun show(mixed: Boolean = false) {
    val photo = PageImage(asset = Asset("a".repeat(64), 100, "image/png"), left = 365f, top = 208f, width = 8f, height = 4f)
    val sample = if (!mixed) page else page.copy(strokes = listOf(stroke, stroke.copy(id = "another")),
      images = listOf(photo, photo.copy(id = "locked", locked = true)))
    val selected = if (mixed) setOf(stroke.id, "another", "locked", photo.id) else setOf(stroke.id)
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val background = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host,
          LocalDensity provides Density(1f, 2f), LocalLayoutDirection provides LayoutDirection.Rtl) {
          Box(Modifier.fillMaxSize()) {
            DockCapsule(Modifier.align(Alignment.BottomCenter)) {
              selectionDock(if (mixed) note.copy(pages = listOf(sample)) else note, sample, selected, RectF(358f, 208f, 462f, 212f), { _, _ -> null },
                dark = true, onChange = { _, changed -> results.add(changed) }, onFailure = { fail("Unexpected selection failure") },
                dismiss = {})
            }
            FluidGlassModalHost(state = host, backdrop = background)
          }
        }
      }
    }
  }

  private fun action(id: Int) = rule.onNodeWithContentDescription(app.getString(id))

  @Test fun cancellingAQuarterTurnLeavesTheOriginalAlone() {
    show()
    action(R.string.qn_transform_selection).performClick()
    action(R.string.qn_rotate).performScrollTo().performClick()
    rule.onNodeWithText(app.getString(R.string.qn_cancel)).performScrollTo().performClick()
    rule.waitForIdle()
    assertTrue(results.isEmpty())
    action(R.string.qn_duplicate).performClick()
    rule.waitUntil(5_000) { results.isNotEmpty() }
    assertEquals(2, results.single().strokes.size)
    assertEquals(stroke, results.single().strokes.first())
  }

  @Test fun applyRotatesTheEntireSelectionInOneCommand() {
    show()
    action(R.string.qn_transform_selection).performClick()
    action(R.string.qn_rotate).performScrollTo().performClick()
    assertTrue(results.isEmpty())
    rule.onNodeWithText(app.getString(R.string.qn_apply)).performClick()
    rule.waitUntil(5_000) { results.isNotEmpty() }
    assertEquals(page.text, results.single().text)
    val next = results.single().strokes.single()
    assertEquals(stroke.id, next.id)
    assertEquals(410f, next.points.x(0), .001f)
    assertEquals(160f, next.points.y(0), .001f)
    assertEquals(260f, next.points.y(1), .001f)
  }

  @Test fun mixedSelectionAnnouncesOnlyTheEditableObjectsInBothPlaces() {
    show(mixed = true)
    val expected = app.getString(R.string.qn_selected_objects, 2, 1)
    rule.onNode(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.PaneTitle, expected),
      useUnmergedTree = true).assertExists()
    action(R.string.qn_transform_selection).performClick()
    rule.onNodeWithContentDescription(expected).assertExists()
    rule.onNodeWithText(app.getString(R.string.qn_cancel)).performScrollTo().performClick()
    assertTrue(results.isEmpty())
  }

  // L10 · La capsula «Incolla» resta dentro il bordo destro e usa coordinate fisiche anche in RTL.
  @Test fun pasteOfferCapsuleStaysWithinEdgesInRtl() {
    var pasted = 0
    rule.setContent {
      PampaTheme(EngineSettings()) {
        CompositionLocalProvider(LocalDensity provides Density(1f, 1f), LocalLayoutDirection provides LayoutDirection.Rtl) {
          Box(Modifier.fillMaxSize()) {
            PasteOfferCapsule(ScreenPoint(355.0, 200.0), onPaste = { pasted++ })
          }
        }
      }
    }
    val node = action(R.string.qn_paste_ink)
    val bounds = node.fetchSemanticsNode().boundsInRoot
    assertTrue("dentro il bordo sinistro: $bounds", bounds.left >= 0f)
    assertTrue("dentro il bordo destro (360): $bounds", bounds.right <= 360f)
    assertTrue("vicino al punto destro anche in RTL: $bounds", bounds.left > 200f)
    assertTrue("sopra il tocco (y=200): $bounds", bounds.bottom < 200f)
    node.performClick()
    assertEquals(1, pasted)
  }
}
