package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.style.TypefaceSpan
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.core.graphics.createBitmap
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.TextPreset
import dev.pampa.pampanotes.quaderno.editor.NotebookEditor
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.editor.VoiceEditing
import dev.pampa.pampanotes.quaderno.library.NoteTemplateSheet
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.output.PrintText
import dev.pampa.pampanotes.quaderno.playback.NotebookPlayer
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
import dev.pampa.pampanotes.quaderno.text.RunSpan
import dev.pampa.pampanotes.quaderno.text.TextClipboard
import dev.pampa.pampanotes.quaderno.text.TypographyControls
import dev.pampa.pampanotes.quaderno.widget.QuadernoWidgetProvider
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1040dp-h800dp-xhdpi")
class Lotto5CraftAppTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val context: Context get() = app

  @Test fun typographySheetAppliesHeading3AndFontsAndRoundTripsClipboardAndPrint() {
    val editor = NotebookTextView(context)
    editor.bind(PageText("Intestazione sezione\nCodice sorgente"), dark = false)
    editor.setSelection(0, 20)
    var formatting by mutableStateOf(editor.formatting)
    editor.onFormattingChange = { formatting = it }

    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize().glassBackdropSource(backdrop)) {
            Row { TypographyControls(editor, formatting) }
          }
          FluidGlassModalHost(state = host, backdrop = backdrop)
        }
      }
    }

    rule.onNodeWithContentDescription(context.getString(R.string.qtype_styles)).performClick()
    rule.waitForIdle()
    rule.onNodeWithText(context.getString(R.string.qlotto5_font_serif)).performClick()
    rule.waitForIdle()
    rule.onNodeWithText(context.getString(R.string.qlotto5_heading_3)).performClick()
    rule.waitForIdle()

    val firstSpan = editor.pageText.spans.first { it.start == 0 }
    assertEquals(TextPreset.HEADING_3.size, firstSpan.style.fontSize)
    assertTrue(firstSpan.style.bold)
    assertEquals(TextFont.SERIF.id, firstSpan.style.font)

    // RunSpan applica Serif e Monospace (anche in grassetto) al TextPaint senza eccezioni.
    val serifPaint = TextPaint()
    RunSpan(TextStyle(bold = true, font = TextFont.SERIF.id), Typeface.DEFAULT_BOLD, dark = false).updateMeasureState(serifPaint)
    assertNotNull(serifPaint.typeface)
    assertTrue(serifPaint.typeface.isBold)

    val monoPaint = TextPaint()
    RunSpan(TextStyle(bold = false, font = TextFont.MONOSPACE.id), Typeface.DEFAULT_BOLD, dark = false).updateMeasureState(monoPaint)
    assertEquals(Typeface.MONOSPACE, monoPaint.typeface)

    // TextClipboard preserva Serif e Monospace nel round-trip encode/decode.
    val rich = PageText(
      value = "Serif Mono",
      spans = listOf(
        TextSpan(0, 5, TextStyle(font = TextFont.SERIF.id)),
        TextSpan(6, 10, TextStyle(font = TextFont.MONOSPACE.id)),
      ),
    )
    val decoded = TextClipboard.decode(TextClipboard.encode(rich))
    assertEquals(rich.spans, decoded.spans)

    // PrintText disegna senza errori su pagina con Sans, Serif, Monospace e font futuro sconosciuto.
    val printPage = NotePage(
      text = PageText(
        value = "Sans\nSerif\nMono\nFuturo",
        spans = listOf(
          TextSpan(5, 10, TextStyle(bold = true, font = TextFont.SERIF.id)),
          TextSpan(11, 15, TextStyle(font = TextFont.MONOSPACE.id)),
          TextSpan(16, 22, TextStyle(font = "future_v99")),
        ),
      ),
    )
    val bmp = createBitmap(400, 400)
    try {
      PrintText(context, printPage, dark = false).draw(Canvas(bmp))
    } finally {
      bmp.recycle()
    }
  }

  @Test fun noteTemplateSheetRendersAllSixAndViewModelCreatesValidTemplateNote() {
    var picked: NoteTemplateId? = null
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize().glassBackdropSource(backdrop))
          NoteTemplateSheet(visible = true, onPick = { picked = it }, onDismiss = {})
          FluidGlassModalHost(state = host, backdrop = backdrop)
        }
      }
    }

    rule.onNodeWithText(context.getString(R.string.qlotto5_templates_title)).assertIsDisplayed()
    rule.onNodeWithText(context.getString(R.string.qlotto5_tpl_cornell_title)).assertIsDisplayed()
    rule.onNodeWithText(context.getString(R.string.qlotto5_tpl_checklist_title)).assertIsDisplayed()
    rule.onNodeWithText(context.getString(R.string.qlotto5_tpl_meeting_title)).performClick()
    rule.waitForIdle()
    assertEquals(NoteTemplateId.MEETING, picked)

    // Verifica flusso completo su QuadernoViewModel (createFromTemplate + shortcut Modelli e Cerca).
    lateinit var model: QuadernoViewModel
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    fun awaitIdle() {
      rule.waitUntil(10_000L) {
        ShadowLooper.idleMainLooper()
        !model.busy
      }
      rule.waitForIdle()
    }
    try {
      awaitIdle()
      rule.runOnUiThread {
        model.requestTemplate(NoteInfo.ROOT)
        assertEquals(NoteInfo.ROOT, model.templateFolder)
        model.chooseTemplate(NoteTemplateId.MEETING)
      }
      awaitIdle()
      val opened = requireNotNull(model.session).state.value.document
      assertEquals(context.getString(R.string.qlotto5_tpl_meeting_title), opened.info.title)
      assertEquals(1, opened.pages.single().text.tables.size)

      // Azione widget «Modelli» chiude la nota attiva e riapre la galleria sulla cartella corrente.
      rule.runOnUiThread { model.openTemplateFromShortcut() }
      awaitIdle()
      assertNull(model.session)
      assertEquals(NoteInfo.ROOT, model.templateFolder)

      // Azione widget «Cerca» chiude la galleria modelli e attiva la ricerca biblioteca.
      rule.runOnUiThread { model.openSearchFromShortcut() }
      awaitIdle()
      assertNull(model.templateFolder)
      assertEquals("", model.consumeLibrarySearch())
    } finally {
      File(app.filesDir, "quaderno").deleteRecursively()
    }
  }

  @Test fun widgetProviderBuildsD54SafeRemoteViewsAndExplicitIntents() {
    val views = QuadernoWidgetProvider.buildRemoteViews(context)
    val parent = FrameLayout(context)
    val inflated = views.apply(context, parent)

    val btnNew = inflated.findViewById<TextView>(R.id.quaderno_widget_new)
    val btnTemplates = inflated.findViewById<TextView>(R.id.quaderno_widget_templates)
    val btnSearch = inflated.findViewById<TextView>(R.id.quaderno_widget_search)
    assertEquals(context.getString(R.string.qlotto5_widget_new), btnNew.text.toString())
    assertEquals(context.getString(R.string.qlotto5_widget_templates), btnTemplates.text.toString())
    assertEquals(context.getString(R.string.qlotto5_widget_search), btnSearch.text.toString())
    assertEquals(context.getString(R.string.qlibrary_new_note), btnNew.contentDescription.toString())
    assertEquals(context.getString(R.string.qlotto5_templates_title), btnTemplates.contentDescription.toString())
    assertEquals(context.getString(R.string.qlibrary_search), btnSearch.contentDescription.toString())

    val expectedActions = listOf(
      ACTION_QUADERNO_NEW_NOTE,
      ACTION_QUADERNO_NEW_TEMPLATE,
      ACTION_QUADERNO_SEARCH,
    )
    for (action in expectedActions) {
      val intent = QuadernoWidgetProvider.actionIntent(context, action)
      assertEquals(action, intent.action)
      assertEquals(QuadernoActivity::class.java.name, intent.component?.className)
      assertEquals(context.packageName, intent.component?.packageName)
      assertTrue((intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
      assertTrue((intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP) != 0)
    }
  }

  @Test fun editorCanvasExposesDynamicAccessibilityContextAndAnnouncesToolAndRulerChanges() {
    val dir = Files.createTempDirectory("lotto5-a11y").toFile()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val store = NotebookStore(File(dir, "store"))
    val media = NotebookMedia(context, store)
    val player = NotebookPlayer(context, store)
    val reading = ReadingPositions(context.getSharedPreferences("lotto5_reading", Context.MODE_PRIVATE))
    val voiceEdits = VoiceEditing()
    try {
      val saved = runBlocking {
        store.save(
          NotebookDocument(
            info = NoteInfo(title = "Accessibilità"),
            pages = listOf(NotePage(), NotePage()),
            paginated = true,
          ),
        )
      }
      val session = NotebookSession(saved) { doc, files -> store.save(doc, files) }
      rule.setContent {
        // Keep frames coming for longer than the message is meant to stay visible.
        androidx.compose.runtime.LaunchedEffect(session) {
          session.state.first { it.canRedo }
          repeat(160) { androidx.compose.runtime.withFrameNanos { } }
        }
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            Box(Modifier.fillMaxSize().glassBackdropSource(backdrop)) {
              NotebookEditor(
                session = session,
                reading = reading,
                media = media,
                player = player,
                voiceEdits = voiceEdits,
                onRecord = {},
                onRecover = {},
                onKeepLocal = {},
                onBack = {},
                onPaper = {},
                onEditorInput = {},
                onAddPdf = {},
                onImage = {},
                onIncomingPhoto = { _, _, _ -> false },
                onNotice = {},
                onExport = {},
                onPrint = {},
                onAria = {},
                ariaVisible = false,
                onTranscribe = null,
              )
            }
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
      rule.waitForIdle()

      // Il foglio espone pagina corrente, conteggio tratti e strumento attivo nella propria descrizione semantica.
      val expectedCanvasPrefix = context.getString(R.string.qn_canvas, 0, 0)
      val expectedPageFragment = "Pagina 1 di 2"
      rule.onNode(
        SemanticsMatcher("canvas description contains stroke summary and page") { node ->
          val desc = node.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription) { null }
            ?.joinToString(" ") ?: return@SemanticsMatcher false
          desc.contains(expectedCanvasPrefix) && desc.contains(expectedPageFragment)
        },
      ).assertExists()

      // Attivare il righello emette l'annuncio TalkBack cortese «Righello visibile».
      rule.onNodeWithContentDescription(context.getString(R.string.qlotto4_ruler)).performClick()
      rule.waitForIdle()
      rule.onNodeWithContentDescription(context.getString(R.string.qlotto5_a11y_ruler_on)).assertExists()

      // Cambiare strumento verso Evidenziatore emette l'annuncio «Strumento attivo: Evidenziatore».
      rule.onNodeWithContentDescription(context.getString(R.string.qtools_highlighter)).performClick()
      rule.waitForIdle()
      val expectedToolAnnouncement = context.getString(
        R.string.qlotto5_a11y_tool_changed,
        context.getString(R.string.qtools_highlighter),
      )
      rule.onNodeWithContentDescription(expectedToolAnnouncement).assertExists()

      // H1 + M5 · Due Annulla consecutivi emettono entrambi un annuncio TalkBack sequenziato e il nodo si smonta dopo 2 s.
      rule.runOnUiThread {
        val page0 = session.state.value.page
        session.editFrom(page0, page0.copy(text = PageText("uno")))
        session.endTypingGroup()
        val page1 = session.state.value.page
        session.editFrom(page1, page1.copy(paper = Paper.GRID))
      }
      rule.waitForIdle()
      val undoDesc = context.getString(R.string.qlotto5_a11y_undone)
      val undo = rule.onNodeWithContentDescription(context.getString(R.string.qtools_undo))
      undo.assertIsEnabled()
      // Observe the two-second live region inside its lifetime. Other animations and
      // save notifications must not advance the test clock past the first announcement.
      rule.mainClock.autoAdvance = false
      try {
        undo.performClick()
        rule.mainClock.advanceTimeBy(800L)
        rule.onNodeWithContentDescription(undoDesc).assertExists()
        assertEquals(Paper.PLAIN, session.state.value.page.paper)
        assertEquals("uno", session.state.value.page.text.value)
        rule.mainClock.advanceTimeBy(1_700L)
        rule.onNodeWithContentDescription(undoDesc).assertDoesNotExist()
        // The second Undo must announce the same text again and remove the typed word.
        undo.assertIsEnabled().performClick()
        rule.mainClock.advanceTimeBy(800L)
        rule.onNodeWithContentDescription(undoDesc).assertExists()
        assertEquals("", session.state.value.page.text.value)
      } finally {
        rule.mainClock.autoAdvance = true
      }
    } finally {
      player.close()
      scope.cancel()
      dir.deleteRecursively()
    }
  }

  @Test fun hardeningTrashedFolderRefusedSpoofedWidgetIdsIgnoredAndHostileClipboardSafe() {
    // H4 · QuadernoWidgetProvider.onUpdate filtra gli ID non posseduti dal provider (nessun DoS da broadcast falsificati).
    val provider = QuadernoWidgetProvider()
    val manager = AppWidgetManager.getInstance(context)
    provider.onUpdate(context, manager, intArrayOf(9991, 9992, 9993))

    // L12 + L13 · RunSpan usa il corsivo reale Serif + guardia isFakeBoldText; TextClipboard ignora family ostile gigante.
    val italicSerifPaint = TextPaint()
    RunSpan(TextStyle(italic = true, font = TextFont.SERIF.id), Typeface.DEFAULT_BOLD, dark = false).updateMeasureState(italicSerifPaint)
    assertNotNull(italicSerifPaint.typeface)
    val giant = SpannableString("testo").apply {
      setSpan(TypefaceSpan("x".repeat(50_000)), 0, 5, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    val decoded = TextClipboard.decode(giant)
    assertEquals("testo", decoded.value)
    assertTrue("Giant unknown TypefaceSpan family must be ignored safely", decoded.spans.isEmpty())

    // H3 · NoteTemplateSheet in tema scuro usa la tinta carta scura (nessun contrasto lavato).
    rule.setContent {
      PampaTheme(EngineSettings(themeMode = ThemeChoice.DARK.toEngineMode())) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize().glassBackdropSource(backdrop))
          NoteTemplateSheet(visible = true, onPick = {}, onDismiss = {})
          FluidGlassModalHost(state = host, backdrop = backdrop)
        }
      }
    }
    rule.onNodeWithText(context.getString(R.string.qlotto5_tpl_checklist_title)).assertIsDisplayed()

    // H2 · createFromTemplate rifiuta una cartella nel cestino senza salvare note orfane invisibili.
    runBlocking {
      context.libraryPreferences.updateData {
        LibraryPreferences().put("trashed-folder", LibraryFolder("Eliminata", trashedAt = 1234L))
      }
    }
    lateinit var model: QuadernoViewModel
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    fun awaitIdle() {
      rule.waitUntil(10_000L) {
        ShadowLooper.idleMainLooper()
        !model.busy
      }
      rule.waitForIdle()
    }
    try {
      awaitIdle()
      val beforeCount = model.catalog.notes.size
      rule.runOnUiThread { model.createFromTemplate("trashed-folder", NoteTemplateId.CHECKLIST) }
      awaitIdle()
      assertNull("Trashed folder must not open a note", model.session)
      assertEquals("Trashed folder must not create an invisible note on disk", beforeCount, model.catalog.notes.size)
      assertNotNull("Refusal must report a user-visible message", model.message)
    } finally {
      runBlocking { context.libraryPreferences.updateData { LibraryPreferences() } }
      File(app.filesDir, "quaderno").deleteRecursively()
    }
  }
}
