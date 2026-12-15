package dev.pampa.pampanotes.quaderno

import android.graphics.Color
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.OutlineSheet
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Lotto E · Prove su dispositivo/emulatore Android 8 e 11 per spazio verticale, segnalibri pagina,
 * tag in lotto D54-safe, dettagli nota fail-closed e navigatore unificato.
 */
@RunWith(AndroidJUnit4::class)
class LottoEDeviceTest {
  @get:Rule val rule = createEmptyComposeRule()
  private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

  @Test fun verticalSpacePageBookmarkAndBatchTagsPersistOnRealAndroidStore() {
    val dir = File(context.cacheDir, "lottoe-dev-${System.nanoTime()}").apply { mkdirs() }
    try {
      val store = NotebookStore(dir)
      val stroke = PenStroke(
        id = "s-low", brush = Brush.FOUNTAIN, color = Color.BLACK, width = 4f,
        points = InkPoints.Builder().apply { add(40f, 400f, 0); add(200f, 440f, 15) }.build(),
      )
      val saved = store.save(
        NotebookDocument(
          info = NoteInfo(title = "Android Lotto E"),
          paginated = true,
          pages = listOf(NotePage(width = 1080f, height = 1528f, strokes = listOf(stroke))),
        ),
      )
      val locked = store.save(
        NotebookDocument(
          info = NoteInfo(title = "Bloccata", locked = true, tags = setOf("Segreto")),
          pages = listOf(NotePage(text = PageText("Riservato"))),
        ),
      )

      val session = NotebookSession(saved, store::save)
      try {
        assertTrue(session.insertVerticalSpace(0, 200f, 320f))
        assertTrue(session.rotatePage(0))
        assertTrue(session.setPageBookmark(0, true, "Formula chiave"))
        runBlocking { assertTrue(session.flush()) }
      } finally {
        runBlocking { session.flush() }
        session.finishIfSaved(session.state.value.document.revision)
      }

      val reloaded = store.load(saved.info.id)
      assertEquals(720f, reloaded.pages.single().strokes.single().points.y(0), 0.01f)
      assertEquals(1528f, reloaded.pages.single().width, 0.01f)
      assertEquals("Formula chiave", reloaded.pages.single().pageBookmarkLabel)

      assertEquals(1, store.batchUpdateTags(listOf(saved.info.id, locked.info.id), add = listOf("Esame")))
      assertTrue("Esame" in store.load(saved.info.id).info.tags)
      assertFalse("Esame" in store.load(locked.info.id).info.tags)

      val lockedSummary = store.inspectDetails(locked.info.id, includeProtectedContent = false)!!
      assertTrue(lockedSummary.contentProtected)
      assertEquals(0, lockedSummary.wordCount)
      assertTrue(lockedSummary.info.tags.isEmpty())
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test fun unifiedNavigatorRendersAndJumpsOnRealAndroidRuntime() {
    val tape = PenStroke(
      id = "t-dev", brush = Brush.TAPE, color = Color.YELLOW, width = 20f,
      points = InkPoints.Builder().apply { add(20f, 20f, 0); add(120f, 20f, 10) }.build(),
    )
    val doc = NotebookDocument(
      info = NoteInfo(title = "Nav Android"),
      paginated = true,
      pages = listOf(NotePage(strokes = listOf(tape)).withPageBookmark(true, "Pagina Star")),
    )
    var jumpedPage = -1
    ActivityScenario.launch(QuadernoActivity::class.java).use { scenario ->
      scenario.onActivity { activity ->
        activity.setContent {
          PampaTheme(EngineSettings(themeMode = ThemeMode.DARK)) {
            val host = rememberFluidGlassModalHostState()
            val backdrop = rememberGlassBackdrop()
            CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
              OutlineSheet(
                visible = true,
                note = doc,
                onJump = {},
                onJumpPage = { jumpedPage = it },
                onDismiss = {},
              )
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }
      rule.waitForIdle()
      rule.onNodeWithTag("qnav:page-bm:0").performScrollTo().performClick()
      rule.waitForIdle()
      assertEquals(0, jumpedPage)
    }
  }
}
