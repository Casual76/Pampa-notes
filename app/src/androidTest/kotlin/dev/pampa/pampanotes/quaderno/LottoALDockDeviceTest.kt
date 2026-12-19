package dev.pampa.pampanotes.quaderno

import android.graphics.RectF
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.editor.selectionDock
import dev.pampa.pampanotes.quaderno.tools.*
import dev.pampa.pampanotes.ui.theme.PampaTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LottoALDockDeviceTest : LongNoteDeviceBench() {
  @get:Rule val rule = createEmptyComposeRule()

  @Test fun al01LiftingOnTheOldButtonCannotDeleteInk() = probe("AL01", generate = false) {
    val ink = PenStroke(id = "s", points = InkPoints.Builder().apply { add(10f, 20f, 0); add(130f, 40f, 20) }.build())
    val page = NotePage(id = "a", strokes = listOf(ink))
    val note = NotebookDocument(pages = listOf(page))
    var choosing by mutableStateOf(true)
    var deleted = 0
    var undone = 0
    fun action(id: Int) = rule.onNodeWithContentDescription(context.getString(id))
    ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
      rule.waitUntil(60_000L) {
        var focused = false
        scenario.onActivity { focused = it.hasWindowFocus() }
        focused
      }
      scenario.onActivity { activity ->
        activity.setContent {
          PampaTheme(remember { EngineSettings() }) {
            val backdrop = rememberGlassBackdrop()
            val modal = rememberFluidGlassModalHostState()
            CompositionLocalProvider(LocalGlassBackdrop provides backdrop, LocalFluidGlassModalHostState provides modal) {
              Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().glassBackdropSource(backdrop))
                DockCapsule(Modifier.align(Alignment.BottomCenter)) {
                  if (choosing) selectionDock(note, page, setOf("s"), RectF(10f, 20f, 130f, 40f),
                    { _, _ -> null }, false, onChange = { _, next ->
                      assertTrue(next.strokes.isEmpty())
                      deleted++
                    }, onFailure = { fail("Unexpected rejection") }, dismiss = { choosing = false })
                  else toolDock(NotebookTools(EditorTool.PEN), {}, false, canUndo = true, canRedo = false,
                    onUndo = { undone++ }, onRedo = {}, onWheel = {})
                }
              }
              FluidGlassModalHost(state = modal, backdrop = backdrop)
            }
          }
        }
      }
      val delete = context.getString(R.string.qn_delete)
      rule.waitUntil(60_000L) { rule.onAllNodesWithContentDescription(delete).fetchSemanticsNodes().isNotEmpty() }
      action(R.string.qn_delete).performScrollTo().assertIsDisplayed()
      rule.mainClock.autoAdvance = false
      try {
        action(R.string.qn_delete).performTouchInput { down(center) }
        rule.runOnUiThread { choosing = false }
        rule.mainClock.advanceTimeBy(48)
        rule.onRoot().performTouchInput { up() }
      } finally { rule.mainClock.autoAdvance = true }
      rule.waitForIdle()
      rule.runOnIdle {
        assertEquals(0, deleted)
        assertEquals(0, undone)
      }
      action(R.string.qtools_undo).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
      rule.runOnIdle {
        assertEquals(1, undone)
        choosing = true
      }
      action(R.string.qn_delete).performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
      rule.runOnIdle { assertEquals(1, deleted) }
    }
    report("phase=verified delayed=0 undo=1 delete=1")
  }
}
