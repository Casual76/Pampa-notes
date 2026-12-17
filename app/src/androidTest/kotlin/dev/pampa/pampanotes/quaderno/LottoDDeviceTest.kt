package dev.pampa.pampanotes.quaderno

import android.graphics.Color
import android.graphics.Typeface
import android.text.TextPaint
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassNamespace
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampanotes.quaderno.tools.DockCapsule
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.AudioProjection
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.NoteHeader
import dev.pampa.pampanotes.quaderno.editor.PageFormatDialog
import dev.pampa.pampanotes.quaderno.editor.selectionDock
import dev.pampa.pampanotes.quaderno.editor.SelectionWork
import dev.pampa.pampanotes.quaderno.text.RunSpan
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Lotto D · Prove su dispositivo/emulatore Android 8 e 11 per i fix D46/T16/T14 e il contratto forense T24.
 */
@RunWith(AndroidJUnit4::class)
class LottoDDeviceTest {
  @get:Rule val rule = createEmptyComposeRule()
  private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

  @Test fun t14DarkHighlightContrastOnRealAndroidRuntime() {
    val span = RunSpan(TextStyle(highlight = Color.YELLOW), Typeface.DEFAULT_BOLD, dark = true)
    val paint = TextPaint().apply { color = Color.WHITE }
    span.updateDrawState(paint)
    val ratio = ColorUtils.calculateContrast(paint.color or 0xFF000000.toInt(), paint.bgColor or 0xFF000000.toInt())
    assertTrue("Contrasto in scuro su Android reale >= 4.5:1 (era $ratio)", ratio >= 4.5)
    assertEquals(Color.BLACK, paint.color)
  }

  @Test fun t16ScrollablePageFormatSheetSelectionDockCloseAndReadingHeaderHeading() {
    var picked: PageSize? = null
    var closed = false
    var showFormats by mutableStateOf(true)
    val stroke = PenStroke(
      id = "s-dev", brush = Brush.FOUNTAIN, color = Color.BLACK, width = 4f,
      points = InkPoints.Builder().apply { add(10f, 10f, 0); add(110f, 60f, 12) }.build(),
    )
    val page = NotePage(width = 1080f, height = 1528f, strokes = listOf(stroke))
    val doc = NotebookDocument(paginated = true, pages = listOf(page, NotePage(width = 1080f, height = 1528f)))

    ActivityScenario.launch(QuadernoActivity::class.java).use { scenario ->
      scenario.onActivity { activity ->
        activity.setContent {
          PampaTheme(EngineSettings(themeMode = ThemeMode.DARK)) {
            val host = rememberFluidGlassModalHostState()
            val backdrop = rememberGlassBackdrop()
            val ns = rememberFluidGlassNamespace()
            CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
              Box(Modifier.fillMaxSize()) {
                NoteHeader(
                  info = NoteInfo(title = "Appunti Android"),
                  namespace = ns,
                  wide = false,
                  reading = true,
                  back = {},
                  rename = {},
                  review = {},
                  aria = {},
                  voice = {},
                  toggleReading = {},
                  fullScreen = {},
                  menu = {},
                )
                DockCapsule(Modifier.align(Alignment.BottomCenter)) {
                  selectionDock(
                    note = doc,
                    page = page,
                    selected = setOf(stroke.id),
                    frame = android.graphics.RectF(10f, 10f, 110f, 60f),
                    bitmap = { _, _ -> null },
                    dark = true,
                    work = SelectionWork(),
                    onChange = { _, _ -> },
                    onFailure = {},
                    dismiss = { closed = true },
                    onCopy = {},
                    onShare = {},
                    onTransfer = { _, _, _ -> },
                  )
                }
                PageFormatDialog(
                  visible = showFormats,
                  current = page,
                  onPick = {
                    picked = it
                    showFormats = false
                  },
                  onDismiss = { showFormats = false },
                  notePages = doc.pages,
                )
              }
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }

      rule.waitForIdle()
      rule.onNodeWithText(context.getString(R.string.qpage_square)).performScrollTo().performClick()
      rule.waitForIdle()
      assertNotNull(picked)

      rule.onNodeWithText("Appunti Android")
        .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
      rule.onNodeWithContentDescription(context.getString(R.string.qn_clear_selection)).assertIsDisplayed().performClick()
      rule.waitForIdle()
      assertTrue(closed)
    }
  }

  @Test fun t24CleanPnExportContainsZeroSupersededOrOriginalCanariesOnDevice() {
    val root = File(context.cacheDir, "lotto-d-t24-${System.nanoTime()}").apply { mkdirs() }
    try {
      val store = NotebookStore(File(root, "store"))
      val origFile = File(root, "orig.sdocx").apply { writeBytes("CANARY_DEV_ORIG_991".encodeToByteArray()) }
      val origAsset = Asset(NotebookArchive.sha256(origFile), origFile.length(), "application/zip")
      val audioFile = File(root, "rec.m4a").apply { writeBytes("AUDIO_OK_PAYLOAD".encodeToByteArray()) }
      val audioAsset = Asset(NotebookArchive.sha256(audioFile), audioFile.length(), "audio/mp4")

      val vOld = RecordingVersion(id = "v1", model = "v1", text = "CANARY_DEV_OLD_TRANSCRIPT_992")
      val vCur = RecordingVersion(id = "v2", model = "v2", text = "Testo valido corrente")
      val saved = store.save(
        NotebookDocument(
          info = NoteInfo(title = "T24 Android"),
          pages = listOf(NotePage(text = PageText("CANARY_DEV_DELETED_TEXT_993"))),
          recordings = listOf(
            Recording(
              id = "r1",
              parts = listOf(RecordingPart("p1", audioAsset, 3_000L)),
              versions = listOf(vOld, vCur),
              currentVersion = vCur.id,
            ),
          ),
          originals = listOf(origAsset),
        ),
        assets = mapOf(origAsset.sha256 to origFile, audioAsset.sha256 to audioFile),
      )
      val edited = store.save(saved.copy(pages = listOf(saved.pages.single().copy(text = PageText("Versione pulita")))))
      val out = File(root, "clean.pn")
      store.export(
        listOf(edited.info.id),
        out,
        audio = AudioProjection { _, src, target ->
          src.copyTo(target, overwrite = true)
          "audio/mp4"
        },
      )

      val forbidden = listOf("CANARY_DEV_ORIG_991", "CANARY_DEV_OLD_TRANSCRIPT_992", "CANARY_DEV_DELETED_TEXT_993")
      ZipFile(out).use { zip ->
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
          val e = entries.nextElement()
          val content = String(zip.getInputStream(e).use { it.readBytes() }, StandardCharsets.ISO_8859_1)
          for (canary in forbidden) {
            assertFalse("T24 · Canary $canary trovato in ${e.name}", content.contains(canary))
          }
        }
      }
      val verifyStore = NotebookStore(File(root, "clean-import"))
      val re = verifyStore.load(verifyStore.importCurrent(out, NoteInfo.ROOT).single().info.id)
      assertEquals("Versione pulita", re.pages.single().text.value)
      assertTrue(re.originals.isEmpty())
      assertEquals(1, re.recordings.single().versions.size)
    } finally {
      root.deleteRecursively()
    }
  }
}
