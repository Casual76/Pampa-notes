package dev.pampa.pampanotes.quaderno

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.PageList
import dev.pampa.pampanotes.quaderno.editor.PageThumbnails
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.ui.theme.PampaTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LottoANPageVisitDeviceTest : LongNoteDeviceBench() {
  @get:Rule val rule = createEmptyComposeRule()

  @Test fun an01AClosedConfirmationCannotTouchTheNextSelection() = probe("AN01", generate = false) {
    val store = NotebookStore(library.resolve("visits"))
    val doc = store.save(NotebookDocument(info = NoteInfo(id = "grid"), paginated = true, pages = List(3) {
      NotePage(id = "p$it", text = PageText("P$it"))
    }))
    val session = store.editSession(doc, { page, _ -> page }, {})
    val media = NotebookMedia(context, store)
    val thumbnails = PageThumbnails { _, _ -> Bitmap.createBitmap(64, 90, Bitmap.Config.ARGB_8888) }
    var shown by mutableStateOf(true)
    var reading by mutableStateOf(false)
    fun action(id: Int) = rule.onNodeWithContentDescription(context.getString(id))
    fun waitForSelect() = rule.waitUntil(60_000L) {
      rule.onAllNodesWithContentDescription(context.getString(R.string.qpage_select)).fetchSemanticsNodes().isNotEmpty()
    }
    suspend fun saved(count: Int) {
      assertTrue(session.flush())
      val disk = store.load(session.noteId)
      assertEquals(count, disk.pages.size)
      assertEquals(disk, session.state.value.document)
    }

    ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
      rule.waitUntil(60_000L) {
        var focused = false
        scenario.onActivity { focused = it.hasWindowFocus() }
        focused
      }
      scenario.onActivity { activity ->
        activity.setContent {
          PampaTheme(remember { EngineSettings() }) {
            val host = rememberFluidGlassModalHostState()
            val backdrop = rememberGlassBackdrop()
            val state by session.state.collectAsState()
            CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
              Box(Modifier.fillMaxSize()) {
                PageList(state, session, shown, media, reading, thumbnails = thumbnails,
                  isOpen = { shown }, isReadingOnly = { reading }) { shown = false }
                FluidGlassModalHost(state = host, backdrop = backdrop)
              }
            }
          }
        }
      }
      waitForSelect()
      action(R.string.qpage_select).performSemanticsAction(SemanticsActions.OnClick)
      action(R.string.qpage_delete).performSemanticsAction(SemanticsActions.OnClick)
      val confirm = hasText(context.getString(R.string.qpage_delete)) and hasClickAction()
      rule.waitUntil(60_000L) { rule.onAllNodes(confirm).fetchSemanticsNodes().isNotEmpty() }
      val delayed = checkNotNull(rule.onAllNodes(confirm).onLast().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
      rule.runOnIdle {
        reading = true
        delayed()
      }
      saved(3)
      rule.runOnIdle { reading = false }
      waitForSelect()
      rule.runOnIdle { delayed() }
      assertFalse(session.state.value.canUndo)
      action(R.string.qpage_select).performSemanticsAction(SemanticsActions.OnClick)
      action(R.string.qpage_duplicate).performSemanticsAction(SemanticsActions.OnClick)
      rule.waitUntil(60_000L) { !shown }
      val copy = session.state.value.page
      assertNotEquals("p0", copy.id)
      assertEquals("P0", copy.text.value)
      saved(4)
      rule.runOnIdle { session.undo() }
      assertEquals(doc.pages, session.state.value.document.pages)
      saved(3)
      rule.runOnIdle { session.redo() }
      assertEquals(copy, session.state.value.page)
      saved(4)
    }
    assertTrue(session.finishIfSaved(session.state.value.document.revision))
    report("phase=verified initial=3 after=4 stale=0 undo=1 redo=1 reopened=4")
  }
}
