package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.graphics.RectF
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidRecentColors
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NoteDetailsSummary
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.*
import dev.pampa.pampanotes.quaderno.library.LibraryFolderSheet
import dev.pampa.pampanotes.quaderno.library.LibrarySheet
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.playback.NotebookPlayer
import dev.pampa.pampanotes.quaderno.tools.*
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.io.File
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Lotto BI · What a day of notes runs into: work which stays, back one step at a time, words which can be read. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w411dp-h860dp-mdpi")
class LottoBIEverydayTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
  @get:Rule val temp = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private fun text(id: Int, vararg values: Any) = app.getString(id, *values)

  private fun show(fontScale: Float = 1f, content: @Composable () -> Unit) = rule.setContent {
    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            content()
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
  }
  private fun back() { rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }; rule.waitForIdle() }

  // ---------- A table ----------

  private val small = TextTable(offset = 0, rows = listOf(listOf("a", "b"), listOf("c", "d")), headerRow = false)

  @Test fun aTableWhichIsNotWrittenStaysOpenWithItsCells() {
    val drafts = EditorDrafts()
    var refuse by mutableStateOf<Int?>(R.string.qn_table_too_tall)
    var closed = false
    show { TableEditSheet(small, { closed = true }, { _, _ -> refuse }, {}, drafts) }
    rule.onNode(hasSetTextAction() and hasText("a")).performTextReplacement("titolo")
    rule.onNodeWithText(text(R.string.qn_apply)).performClick()
    rule.waitForIdle()
    assertFalse("the sheet stays", closed)
    rule.onNodeWithText(text(R.string.qn_table_too_tall)).assertExists()
    rule.onNodeWithText("titolo").assertExists()
    assertEquals("titolo", drafts.tableRows!![0][0])

    refuse = null
    rule.onNodeWithText(text(R.string.qn_apply)).performClick()
    rule.waitForIdle()
    assertTrue(closed)
    assertNull(drafts.tableRows)
  }

  @Test fun theSessionSaysWhyATableWasNotWritten() {
    val page = NotePage(id = "p", width = 595f, height = 842f, text = PageText("\n", tables = listOf(small)))
    val note = NotebookDocument(paginated = true, pages = listOf(page))
    val session = NotebookSession(note) { value, _ -> value.copy(revision = value.revision + 1) }
    val ids = "p" to small.id
    fun table() = session.state.value.document.pages.single().text.tables.single()

    val tall = List(6) { List(2) { "riga\n".repeat(40) } }
    assertEquals(R.string.qn_table_too_tall, session.writeTable(app.resources, ids, tall, false))
    assertEquals(small, table())
    assertNull(session.writeTable(app.resources, ids, listOf(listOf("e", "f")), true))
    assertEquals(listOf(listOf("e", "f")), table().rows)
  }

  // ---------- The voice panel ----------

  @Test fun backLeavesOneStepOfTheVoicePanelAtATime() {
    val asset = Asset("a".repeat(64), 32, "audio/mp4")
    val voice = Recording(id = "rec", title = "Lezione", parts = listOf(RecordingPart("p1", asset, 15_000L)))
    val note = NotebookDocument(recordings = listOf(voice),
      pages = listOf(NotePage(text = PageText("Parole", anchors = listOf(TextAnchor(0, 6, AudioAnchor("p1", 1_000L)))))))
    val session = NotebookSession(note) { value, _ -> value.copy(revision = value.revision + 1) }
    val player = NotebookPlayer(app, NotebookStore(temp.newFolder()))
    val state = VoiceEditing().apply { visible = true; recordingId = voice.id }
    var dismissed = 0
    try {
      show {
        val current by session.state.collectAsState()
        VoicePanel(current.document, session, player, visible = true, onDismiss = { dismissed++ }, onRecord = {}, play = {},
          onTranscribe = null, correction = state, onMoveRecording = { _, _ -> fail("nothing moves") })
      }
      rule.waitForIdle()
      rule.onNode(hasSetTextAction() and hasText("Lezione")).performTextReplacement("Lezione di fisica")

      rule.onNodeWithTag("qvoice:move-recording").performScrollTo().performClick()
      rule.onNodeWithText(text(R.string.qlottoc_voice_move_title)).assertExists()
      back()
      rule.onNodeWithText(text(R.string.qlottoc_voice_move_title)).assertDoesNotExist()
      rule.onNodeWithTag("qvoice:move-recording").assertExists()

      rule.onNodeWithText(text(R.string.qn_voice_remove)).performScrollTo().performClick()
      rule.onNodeWithText(text(R.string.qn_voice_confirm)).assertExists()
      back()
      rule.onNodeWithText(text(R.string.qn_voice_confirm)).assertDoesNotExist()
      rule.onNodeWithText("Lezione di fisica").assertExists()

      back()
      rule.onNodeWithTag("qvoice:move-recording").assertDoesNotExist()
      assertEquals("the typed name waits", "Lezione di fisica", state.nameDrafts[voice.id])
      rule.onNodeWithText(text(R.string.qn_listen_points)).performScrollTo().performClick()
      rule.onNodeWithText(text(R.string.qn_listen_links)).assertExists()
      back()
      rule.onNodeWithText(text(R.string.qn_listen_links)).assertDoesNotExist()
      assertEquals("still in the panel", 0, dismissed)

      back()
      assertEquals("and only now it closes", 1, dismissed)
      assertEquals(1, session.state.value.document.recordings.size)
    } finally { player.close() }
  }

  // ---------- A photo ----------

  @Test fun aPhotoWhichDoesNotOpenCanStillBeUnlockedAndTurned() {
    val photo = PageImage(id = "i", asset = Asset("b".repeat(64), 10, "image/png"), left = 10f, top = 10f, width = 100f,
      height = 50f, locked = true)
    val media = NotebookMedia(app, NotebookStore(temp.newFolder()))
    var applied: PageImage? = null
    show { ImageEditorDialog(photo, "nota", media, following = false, waiting = false, onDismiss = {}, apply = { next, _ -> applied = next }) }
    rule.waitUntil(10_000) {
      rule.onAllNodesWithText(text(R.string.qlottobi_photo_unreadable)).fetchSemanticsNodes().isNotEmpty()
    }
    rule.onNodeWithText(text(R.string.qn_working)).assertDoesNotExist()
    rule.onNodeWithContentDescription(text(R.string.qlottoe_image_unlock)).performScrollTo().performClick()
    rule.onNodeWithContentDescription(text(R.string.qlottoe_image_rotate_right)).performScrollTo().performClick()
    rule.onNodeWithText(text(R.string.qn_apply)).assertIsEnabled().performClick()
    rule.runOnIdle {
      assertEquals(90f, applied!!.rotation, .01f)
      assertFalse(applied!!.locked)
    }
  }

  /** Lotto BP · Its file is on another device: it cannot be cut, but it must be possible to free it and take it away. */
  @Test fun aLockedPhotoWhichIsMissingCanBeFreedAndTakenAway() {
    val photo = PageImage(id = "i", asset = Asset("c".repeat(64), 10, "image/png"), left = 10f, top = 10f, width = 100f,
      height = 50f, locked = true)
    val session = NotebookSession(NotebookDocument(pages = listOf(NotePage(images = listOf(photo))), missingMedia = setOf(photo.asset.sha256))) { note, _ -> note }
    val page = session.state.value.page.id
    val media = NotebookMedia(app, NotebookStore(temp.newFolder()))
    var shown by mutableStateOf<PageImage?>(photo)
    show {
      shown?.let { image ->
        ImageEditorDialog(image, "nota", media, following = false, waiting = true, onDismiss = {}, apply = { next, pin ->
          assertTrue(session.reframePicture(page, image, next, pin)); shown = null
        })
      }
    }
    rule.onNodeWithText(text(R.string.qn_apply)).assertIsNotEnabled()
    rule.onNodeWithContentDescription(text(R.string.qlottoe_image_rotate_right)).assertDoesNotExist()
    rule.onNodeWithContentDescription(text(R.string.qlottoe_image_unlock)).performScrollTo().performClick()
    rule.onNodeWithText(text(R.string.qn_apply)).assertIsEnabled().performClick()
    rule.waitForIdle()
    val free = session.state.value.page.images.single()
    assertEquals(photo.copy(locked = false), free)
    rule.runOnIdle { shown = free }
    rule.onNodeWithContentDescription(text(R.string.qn_delete)).performScrollTo().assertIsEnabled().performClick()
    rule.runOnIdle { assertTrue(session.state.value.page.images.isEmpty()) }
  }

  // ---------- Tools ----------

  @Test fun aThicknessChosenWhileTypingChangesThePenAndLeavesTheText() {
    for (tool in listOf(EditorTool.TEXT, EditorTool.LASSO)) {
      val before = NotebookTools(selected = tool)
      val after = before.withTipSize(5f)
      assertEquals(tool, after.selected)
      assertEquals(before.copy(pen = before.pen.copy(width = 5f)), after)
    }
    assertEquals(5f, NotebookTools(selected = EditorTool.HIGHLIGHTER).withTipSize(5f).activePen.width, 0f)
  }

  @Test fun theAngleOfASelectionMovesFromTheKeyboard() {
    val stroke = PenStroke(id = "s", points = InkPoints.Builder().apply { add(0f, 0f, 0); add(50f, 20f, 10) }.build())
    var applied: Float? = null
    show {
      SelectionOptions(NotePage(strokes = listOf(stroke)), setOf("s"), RectF(0f, 0f, 50f, 20f), { _, _ -> null }, false, "Tratto",
        rememberFluidRecentColors(), {}, { _, angle, _, _, _ -> applied = angle })
    }
    val slider = rule.onNodeWithTag("qselection:angle").performScrollTo().requestFocus()
    for (key in listOf(Key.DirectionUp, Key.DirectionUp, Key.DirectionDown)) slider.performKeyInput { pressKey(key) }
    rule.onNodeWithText(text(R.string.qn_apply)).performClick()
    rule.runOnIdle { assertEquals(5f, applied!!, 0f) }
  }

  // ---------- Details, pages, folders ----------

  @Test fun aLongFolderAndLargeTextLeaveTheirNamesWhole() {
    val folder = "Scienze naturali, chimica e geografia"
    val summary = NoteDetailsSummary(NoteInfo(title = "Nota"), fileBytes = 4096L, paginated = true, pageCount = 12, wordCount = 3,
      strokeCount = 0, tapeCount = 0, imageCount = 0, recordingCount = 0, recordingDurationMs = 0L, hasPdf = false,
      missingMediaCount = 0, contentProtected = false)
    show(fontScale = 2f) { NoteDetailsSheet(summary, folder, onDismiss = {}) }
    for (label in listOf(text(R.string.qlottoe_details_folder), folder, text(R.string.qlottoe_details_created))) {
      val lines = mutableListOf<TextLayoutResult>()
      rule.onNodeWithText(label, useUnmergedTree = true)
        .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(lines) }
      assertFalse("$label is cut", lines.single().hasVisualOverflow)
      val words = label.split(' ')
      assertTrue("$label is broken inside its words", lines.single().lineCount <= words.size)
    }
  }

  @Test fun aBookmarkedPageSaysItAndAChosenOneToo() {
    val pages = listOf(NotePage(id = "a").withPageBookmark(true), NotePage(id = "b"))
    val thumbnails = PageThumbnails(maxBytes = 1 shl 20) { _, _ -> kotlinx.coroutines.awaitCancellation() }
    var selecting by mutableStateOf(false)
    show {
      PageGrid(pages, current = 0, thumbnails = thumbnails, selecting = selecting, chosen = listOf("a"), editable = true,
        onOpen = {}, onToggle = {}, onStartSelection = {}, onMove = { _, _ -> })
    }
    val mark = text(R.string.qlottoe_page_bookmark_badge)
    fun first() = rule.onNodeWithContentDescription(text(R.string.qn_page, 1, 2), substring = true)
    first().assert(SemanticsMatcher("says the bookmark") {
      mark in it.config[SemanticsProperties.StateDescription] && text(R.string.qpage_current) in it.config[SemanticsProperties.StateDescription]
    })
    rule.onNodeWithContentDescription(text(R.string.qn_page, 2, 2)).assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
    rule.runOnIdle { selecting = true }
    // A state here would hide whether the page is chosen.
    first().assertIsOn().assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
      .assertContentDescriptionContains(mark, substring = true)
  }

  @Test fun aFolderNameLosesTheSpacesAroundIt() {
    var saved: LibraryFolder? = null
    show {
      LibraryFolderSheet(sheet = LibrarySheet.Create, library = LibraryPreferences(), names = mapOf(NoteInfo.ROOT to "Note"),
        onDismiss = {}, onPaper = {}, onFolder = { saved = it }, selectedFolders = emptySet(), onMoveNotes = {})
    }
    rule.onNode(hasSetTextAction()).performTextInput("  Chimica ")
    rule.onNodeWithText(text(R.string.qlibrary_save)).performClick()
    rule.runOnIdle { assertEquals("Chimica", saved?.name) }
  }

  // ---------- The whole editor ----------

  @Test fun theDetailsCanBeReadWhileReading() {
    SideBySide(rule, app, { ShadowLooper.idleMainLooper(it, TimeUnit.MILLISECONDS) }).run {
      start()
      open(model.store.save(NotebookDocument(info = NoteInfo(title = "Da rileggere", folderId = NoteInfo.ROOT))))
      command(R.string.qn_reading)
      assertTrue(rule.runOnIdle { editor().readingOnly })
      command(R.string.qlottoe_details_action)
      rule.onNodeWithTag("qdetails:list").assertExists()
    }
  }

  // ---------- Words ----------

  /** The names of our own plans and lots are for the documents of the project, not for the person who writes notes. */
  @Test fun noTextShownCarriesACodeOfTheProject() {
    val root = listOf(File("src/main/res"), File("app/src/main/res")).first { File(it, "values/quaderno_lottobi.xml").isFile }
    val code = Regex("""\b(N\d{1,2}[a-z]?|Q\d{1,2}[a-z]?|D\d{2}|SAF|T\d{1,2})\b""")
    val found = mutableListOf<String>()
    for (folder in listOf("values", "values-en")) for (file in File(root, folder).listFiles().orEmpty()) {
      if (!file.name.startsWith("quaderno")) continue
      val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
      for (tag in listOf("string", "item")) {
        val nodes = document.getElementsByTagName(tag)
        for (i in 0 until nodes.length) if (code.containsMatchIn(nodes.item(i).textContent)) {
          found += "$folder/${file.name}: ${nodes.item(i).textContent}"
        }
      }
    }
    assertEquals(emptyList<String>(), found)
  }

  @Test fun oneNoteIsNotOneNotes() {
    val words = app.resources
    assertEquals("Backup cifrato creato e verificato (1 nota).", words.getQuantityString(R.plurals.qlottobi_backup_created, 1, 1))
    assertEquals("Ripristino completato (2 note). Nessuna trascrizione riavviata.",
      words.getQuantityString(R.plurals.qlottobi_backup_restored, 2, 2))
    assertEquals("Riepilogo delle prime 200 note: 1 è rimasta fuori.",
      words.getQuantityString(R.plurals.qlottobi_aria_summary_truncated, 1, 200, 1))
  }
}
