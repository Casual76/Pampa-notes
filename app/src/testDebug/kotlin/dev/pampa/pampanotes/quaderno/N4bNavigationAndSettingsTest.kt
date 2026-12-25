package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.graphics.createBitmap
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.library.NoteSort
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookCatalog
import dev.pampa.pampanotes.quaderno.editor.spacingLabel
import dev.pampa.pampanotes.quaderno.library.*
import dev.pampa.pampanotes.quaderno.media.NotebookPdf
import dev.pampa.pampanotes.quaderno.playback.ListeningLead
import dev.pampa.pampanotes.quaderno.tools.ToolPreferences
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1040dp-h800dp-xhdpi")
class N4bNavigationAndSettingsTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val context: Context get() = app

  @After fun tearDown() {
    runBlocking { context.libraryPreferences.updateData { LibraryPreferences() } }
    for (name in listOf("quaderno.device", "quaderno.reading", "quaderno.ink", "quaderno.listening")) {
      app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
    }
    File(app.cacheDir, "incoming-share").deleteRecursively()
  }

  private fun newModel(
    saved: SavedStateHandle = SavedStateHandle(),
    openPdf: (suspend (Context, File) -> NotebookPdf)? = null,
  ): QuadernoViewModel {
    lateinit var vm: QuadernoViewModel
    rule.runOnUiThread { vm = QuadernoViewModel(app, saved, openPdf = openPdf) }
    return vm
  }

  private fun awaitIdle(model: QuadernoViewModel) {
    rule.waitUntil(10_000L) {
      ShadowLooper.idleMainLooper()
      !model.busy && model.session?.state?.value?.save != dev.pampa.pampanotes.core.quaderno.editing.SaveState.SAVING
    }
    rule.waitForIdle()
  }

  private fun pngBytes(): ByteArray {
    val bmp = createBitmap(240, 160)
    return try {
      bmp.eraseColor(Color.BLUE)
      ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    } finally {
      bmp.recycle()
    }
  }

  private fun registerExternalContent(path: String, bytes: ByteArray): Uri {
    val uri = Uri.parse("content://com.external.gallery/$path")
    shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(bytes) }
    return uri
  }

  @Test fun collapsibleFolderTreeHidesChildrenAndTagsHandleTurkishAndNfcCanonicalKeys() {
    val raw = LibraryPreferences().copy(folders = mapOf(
      "sci" to LibraryFolder("Scienze"),
      "fis" to LibraryFolder("Fisica", parentId = "sci"),
      "ott" to LibraryFolder("Ottica", parentId = "fis"),
      "sto" to LibraryFolder("Storia"),
      "del" to LibraryFolder("Eliminata", trashedAt = 100L),
      "rec" to LibraryFolder("Orfana", reconstructed = true),
    ))
    val display = raw.forDisplay()
    val names = mapOf(
      NoteInfo.ROOT to "Note",
      "sci" to "Scienze",
      "fis" to "Fisica",
      "ott" to "Ottica",
      "sto" to "Storia",
    )
    val expanded = folderRows(display, names)
    assertEquals(listOf("sci", "fis", "ott", "sto"), expanded.map { it.id })
    assertTrue(expanded.first { it.id == "sci" }.hasChildren)
    assertFalse(expanded.first { it.id == "sto" }.hasChildren)

    val collapsedSci = folderRows(display, names, collapsed = setOf("sci"))
    assertEquals(listOf("sci", "sto"), collapsedSci.map { it.id })
    assertFalse(collapsedSci.first { it.id == "sci" }.expanded)

    val previousLocale = Locale.getDefault()
    try {
      // H4 · Anche sotto locale turco (`tr-TR`) e forme NFC/NFD miste non ci sono mai chiavi duplicate né conteggi incoerenti.
      Locale.setDefault(Locale.Builder().setLanguage("tr").setRegion("TR").build())
      val n1 = NoteInfo(id = "n1", folderId = "fis", title = "Lenti", tags = setOf("Caf\u00e9", "I"))
      val n2 = NoteInfo(id = "n2", folderId = "sto", title = "Roma", tags = setOf("cafe\u0301", "\u0131"))
      val trashed = NoteInfo(id = "n3", folderId = "del", title = "Vecchia", tags = setOf("segreto"), trashedAt = 100L)
      val hidden = NoteInfo(id = "n4", folderId = "rec", title = "Nascosta", tags = setOf("privato"))
      val collection = LibraryNotes(listOf(n1, n2, trashed, hidden))
      val tags = collection.tags(raw)
      assertEquals(listOf("Caf\u00e9" to 2, "I" to 1, "\u0131" to 1), tags)
      assertEquals(tags.size, tags.map { canonicalTagKey(it.first) }.distinct().size)
      assertEquals(listOf(n1, n2), collection.visible(raw, LibraryView.Tag, activeTag = "CAFE\u0301"))
      assertEquals(listOf(n1), collection.visible(raw, LibraryView.Tag, activeTag = "I"))
      assertEquals(listOf(n2), collection.visible(raw, LibraryView.Tag, activeTag = "\u0131"))
      assertEquals(emptyList<NoteInfo>(), collection.visible(raw, LibraryView.Tag, activeTag = "segreto"))
      assertEquals(emptyList<NoteInfo>(), collection.visible(raw, LibraryView.Tag, activeTag = "privato"))
    } finally {
      Locale.setDefault(previousLocale)
    }
  }

  @Test fun librarySidebarCollapseTagFilterListViewAndPerFolderSortWorkInUi() {
    runBlocking {
      context.libraryPreferences.updateData {
        LibraryPreferences()
          .put("sci", LibraryFolder("Scienze"))
          .put("fis", LibraryFolder("Fisica", parentId = "sci"))
          .visit("sci")
      }
    }
    val catalog = NotebookCatalog(
      listOf(
        NoteInfo(id = "a", folderId = "sci", title = "Zolfo", createdAt = 1000L, updatedAt = 5000L, tags = setOf("Chimica")),
        NoteInfo(id = "b", folderId = "sci", title = "Acqua", createdAt = 3000L, updatedAt = 2000L, tags = setOf("Chimica")),
        NoteInfo(id = "c", folderId = "fis", title = "Rifrazione", createdAt = 2000L, updatedAt = 4000L, tags = setOf("Onde")),
      ),
      unreadable = 0,
      durations = mapOf("c" to 65_000L),
    )
    var layout by mutableStateOf(LibraryLayout.GRID)
    var collapsed by mutableStateOf(emptySet<String>())
    rule.setContent {
      PampaTheme(EngineSettings()) {
        NotebookLibrary(
          catalog = catalog,
          onNew = { _, _ -> },
          onOpen = {},
          onImport = {},
          onExport = {},
          onCover = { _, _ -> },
          preview = {},
          extras = LibraryExtras(
            layout = layout,
            onLayout = { layout = it },
            collapsedFolders = collapsed,
            onToggleCollapse = { id -> collapsed = if (id in collapsed) collapsed - id else collapsed + id },
            onExpandAncestors = { anc -> collapsed = collapsed - anc.toSet() },
          ),
        )
      }
    }
    rule.waitForIdle()
    // Su tablet (w1040dp) "Fisica" appare sia nella barra laterale sia nella griglia delle sottocartelle di "Scienze".
    rule.onAllNodesWithText("Fisica").assertCountEquals(2)
    // "Chimica" compare nella sezione Tag della barra laterale e nelle due schede di "Scienze".
    rule.onAllNodesWithText("Chimica").assertCountEquals(3)
    val collapseDesc = context.getString(R.string.qnav_folder_collapse, "Scienze")
    rule.onNodeWithContentDescription(collapseDesc).performClick()
    rule.waitForIdle()
    assertTrue("sci" in collapsed)
    // Dopo aver ripiegato "Scienze", "Fisica" scompare dalla barra laterale ma resta nella griglia delle sottocartelle.
    rule.onAllNodesWithText("Fisica").assertCountEquals(1)
    rule.onNodeWithText("Onde").performClick()
    rule.waitForIdle()
    rule.onNodeWithText("Acqua").assertDoesNotExist()
    rule.onNodeWithText("Rifrazione").assertIsDisplayed()
    val sectionsTitle = librarySections(
      LibraryView.Folder, catalog.notes.take(2), emptyMap(), ZoneOffset.UTC, filtered = false,
      sort = NoteSort.TITLE, locale = Locale.ITALY,
    )
    assertEquals(listOf("b", "a"), sectionsTitle.single().second.map { it.id })
    val sectionsMod = librarySections(
      LibraryView.Folder, catalog.notes.take(2), emptyMap(), ZoneOffset.UTC, filtered = false,
      sort = NoteSort.MODIFIED, locale = Locale.ITALY,
    )
    assertEquals(listOf("a", "b"), sectionsMod.flatMap { it.second }.map { it.id })
    // Switch layout to LIST -> audio cue icon + note render cleanly.
    rule.runOnIdle { layout = LibraryLayout.LIST }
    rule.waitForIdle()
    rule.onNodeWithText("Rifrazione").assertIsDisplayed()
    rule.onNodeWithContentDescription(context.getString(R.string.qlibrary_audio)).assertIsDisplayed()
  }

  @Test fun settingsPagePersistsPenFingerSideButtonPaperD65ThemeLeadAndClearsRecents() {
    var theme by mutableStateOf(ThemeChoice.SYSTEM)
    var finger by mutableStateOf(false)
    var previewTypes by mutableStateOf(false)
    var defaultPaper by mutableStateOf(Paper.PLAIN)
    var defaultSpacing by mutableStateOf(PaperSpacing.DEFAULT)
    var cleared = 0
    rule.setContent {
      PampaTheme(EngineSettings(themeMode = theme.toEngineMode())) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(
          LocalFluidGlassModalHostState provides host,
          LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.5f),
          LocalLayoutDirection provides LayoutDirection.Rtl,
        ) {
          Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().glassBackdropSource(backdrop)) {
              QuadernoSettingsPage(
                previewTypes = previewTypes,
                onPreviewTypes = { previewTypes = it },
                onClose = {},
                theme = theme,
                onTheme = { theme = it },
                defaultDrawWithFinger = finger,
                onDefaultDrawWithFinger = { finger = it },
                defaultPaper = defaultPaper,
                onDefaultPaper = { defaultPaper = it },
                defaultSpacing = defaultSpacing,
                onDefaultSpacing = { defaultSpacing = it },
                onClearRecentsAndPositions = { cleared++ },
              )
            }
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.waitForIdle()
    // R38 E-121 · A 1040 dp due pannelli affiancati: Scrittura è subito aperta a destra.
    rule.onNodeWithTag(FluidSettingsPanesTags.ListPane).assertIsDisplayed()
    rule.onNodeWithTag(FluidSettingsPanesTags.DetailPane).assertIsDisplayed()
    rule.onNodeWithText(context.getString(R.string.qnav_settings_finger)).performClick()
    rule.waitForIdle()
    assertTrue(finger)
    rule.onNodeWithText(context.getString(R.string.qnav_settings_side_button)).performClick()
    rule.waitForIdle()
    assertFalse(ToolPreferences(context).load().wholeStroke)
    rule.onNodeWithText(context.getString(R.string.qnav_settings_pen)).performClick()
    rule.waitForIdle()
    rule.onNodeWithText(context.getString(R.string.qtools_pencil)).performClick()
    rule.waitForIdle()
    assertEquals(Brush.PENCIL, ToolPreferences(context).load().pen.brush)
    // D65 / L7 · Passa alla sezione «Carta e aspetto» dal pannello elenco.
    rule.onNodeWithTag("qsettings:section:PaperAppearance").performClick()
    rule.waitForIdle()
    val paperTitle = context.getString(R.string.qnav_settings_paper)
    rule.onNodeWithText(paperTitle).performClick()
    rule.waitForIdle()
    rule.onNodeWithText(context.getString(R.string.qlibrary_ruled)).performClick()
    rule.waitForIdle()
    assertEquals(Paper.RULED, defaultPaper)
    rule.onNodeWithText(context.getString(spacingLabel(125))).assertIsDisplayed().performClick()
    rule.waitForIdle()
    assertEquals(125, defaultSpacing)
    rule.onNodeWithText(context.getString(R.string.qpage_done)).performClick()
    rule.waitForIdle()
    // Theme picker -> Scuro.
    val themeTitle = context.getString(R.string.qnav_settings_theme)
    rule.onNodeWithText(themeTitle).performClick()
    rule.waitForIdle()
    rule.onNodeWithText(context.getString(R.string.qnav_theme_dark)).performClick()
    rule.waitForIdle()
    assertEquals(ThemeChoice.DARK, theme)
    // Passa alla sezione «Riascolto» -> 5 s.
    rule.onNodeWithTag("qsettings:section:Playback").performClick()
    rule.waitForIdle()
    val leadTitle = context.getString(R.string.qnav_settings_lead)
    rule.onNodeWithText(leadTitle).performClick()
    rule.waitForIdle()
    rule.onNodeWithText(context.resources.getQuantityString(R.plurals.qnav_settings_lead_seconds, 5, 5)).performClick()
    rule.waitForIdle()
    assertEquals(5, ListeningLead(context).seconds)
    // Passa alla sezione «Biblioteca» -> Azzera recenti con conferma.
    rule.onNodeWithTag("qsettings:section:Library").performClick()
    rule.waitForIdle()
    val clearTitle = context.getString(R.string.qnav_settings_clear_recents)
    rule.onNodeWithText(clearTitle).performClick()
    rule.waitForIdle()
    rule.onNodeWithText(context.getString(R.string.qnav_settings_clear_recents_title)).assertIsDisplayed()
    rule.onAllNodesWithText(clearTitle).onLast().performClick()
    rule.waitForIdle()
    assertEquals(1, cleared)
  }

  @Test fun recentNotesSheetShowsInThisFolderTabAndViewModelFolderNotesExcludesTrash() {
    val model = newModel()
    awaitIdle(model)
    runBlocking {
      context.libraryPreferences.updateData {
        LibraryPreferences().put("f1", LibraryFolder("Fisica")).put("f2", LibraryFolder("Storia"))
      }
      model.store.save(NotebookDocument(info = NoteInfo(id = "n1", folderId = "f1", title = "Meccanica", createdAt = 10L)))
      model.store.save(NotebookDocument(info = NoteInfo(id = "n2", folderId = "f1", title = "Ottica", createdAt = 20L)))
      model.store.save(NotebookDocument(info = NoteInfo(id = "n3", folderId = "f1", title = "Eliminata", createdAt = 30L, trashedAt = 99L)))
      model.store.save(NotebookDocument(info = NoteInfo(id = "n4", folderId = "f2", title = "Medioevo", createdAt = 40L)))
    }
    val fresh = newModel()
    awaitIdle(fresh)
    fresh.open("n1")
    awaitIdle(fresh)
    val inFolder = runBlocking { fresh.folderNotes() }
    assertEquals(listOf("n2"), inFolder.map { it.id })

    var picked: String? = null
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().glassBackdropSource(backdrop)) {
              RecentNotesSheet(
                visible = true,
                load = fresh::recentNotes,
                loadFolder = fresh::folderNotes,
                activeNoteId = "n1",
                onPick = { picked = it },
                onDismiss = {},
              )
            }
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.waitForIdle()
    rule.onNodeWithText(context.getString(R.string.qnav_switch_folder)).performClick()
    rule.waitForIdle()
    rule.onNodeWithText("Ottica").assertIsDisplayed().performClick()
    rule.waitForIdle()
    assertEquals("n2", picked)
  }

  /** Whoever closes the cover at the end of a lesson never goes back to the library. */
  @Test fun aNoteLeftWithTheWholeAppHasItsTitleAndGoingBackStillTakesAwayTheWords() {
    val model = newModel(SavedStateHandle())
    awaitIdle(model)
    model.createFromShortcut()
    awaitIdle(model)
    val session = requireNotNull(model.session)
    fun write(text: String) = session.edit(session.state.value.page.copy(text = PageText(text)))
    fun behind() {
      rule.runOnUiThread { model.onAppBackground(); model.onAppResume() }
      runBlocking { assertTrue(session.flush()) }
    }
    val stored = { model.store.load(session.noteId).info.title }
    write("Lezi")
    behind()
    assertEquals("a line which is being written is not a title", "", stored())
    Thread.sleep(700)
    write("Lezione 4\nIl primo principio")
    // Somebody is choosing a PDF for this note: it has to be the same note when they come back.
    val here = runBlocking { session.flush(); session.state.value.document.revision }
    assertTrue(runBlocking { model.expectPdf(here = false) })
    behind()
    assertEquals(here, session.state.value.document.revision)
    model.addPdf(null)
    awaitIdle(model)
    behind()
    assertEquals("Lezione 4", stored())
    session.undo()
    assertEquals("Lezi", session.state.value.page.text.value)
    assertEquals("", session.state.value.document.info.title)
    behind()
    assertTrue("what was taken back can still be put again", session.state.value.canRedo)
    session.redo()
    assertEquals("Lezione 4\nIl primo principio", session.state.value.page.text.value)
    assertEquals("Lezione 4", session.state.value.document.info.title)
    write("Lezione 4 bis\nIl primo principio")
    model.close()
    awaitIdle(model)
    assertEquals("Lezione 4 bis", stored())
  }

  @Test fun shortcutUsesSettingsDefaultPaperInSubfolderAndAutoTitleRespectsExplicitClearAndProcessDeath() {
    runBlocking {
      context.libraryPreferences.updateData {
        LibraryPreferences().put("lab", LibraryFolder("Laboratorio")).visit("lab")
      }
    }
    val saved = SavedStateHandle()
    val model = newModel(saved)
    awaitIdle(model)
    // M8 · Carta di serie delle Impostazioni vale anche nelle sottocartelle senza scelta propria.
    model.device.chooseDefaultPaper(Paper.GRID)
    model.device.chooseDefaultSpacing(125)
    model.createFromShortcut()
    awaitIdle(model)
    val session = requireNotNull(model.session)
    assertEquals("lab", session.state.value.document.info.folderId)
    assertEquals(Paper.GRID, session.state.value.page.paper)
    assertEquals(125, session.state.value.page.paperSpacing)

    // M5 · Anche dopo una morte del processo (ricreazione ViewModel dallo stesso SavedStateHandle), AutoTitle funziona.
    session.edit(session.state.value.page.copy(text = PageText("Esperimento 4\nDettagli")))
    runBlocking { assertTrue(session.flush()) }
    val afterProcessDeath = newModel(saved)
    awaitIdle(afterProcessDeath)
    assertNotNull(afterProcessDeath.session)
    afterProcessDeath.close()
    awaitIdle(afterProcessDeath)
    assertEquals("Esperimento 4", afterProcessDeath.store.load(session.noteId).info.title)

    // M5 · Un titolo scritto e poi cancellato esplicitamente NON viene sovrascritto da AutoTitle.
    afterProcessDeath.createFromShortcut()
    awaitIdle(afterProcessDeath)
    val clearedSession = requireNotNull(afterProcessDeath.session)
    clearedSession.edit(clearedSession.state.value.page.copy(text = PageText("Corpo senza titolo")))
    clearedSession.rename("Titolo provvisorio")
    rule.waitForIdle()
    Thread.sleep(50)
    clearedSession.rename("")
    afterProcessDeath.close()
    awaitIdle(afterProcessDeath)
    assertEquals("", afterProcessDeath.store.load(clearedSession.noteId).info.title)

    // Existing untitled note with text is NOT dirtied or renamed if opened and closed unchanged.
    val legacyUntitled = runBlocking {
      afterProcessDeath.store.save(NotebookDocument(
        info = NoteInfo(id = "unt", folderId = "lab", title = ""),
        pages = listOf(NotePage(text = PageText("Vecchio testo"))),
      ))
    }
    val reloaded = newModel()
    awaitIdle(reloaded)
    reloaded.open("unt")
    awaitIdle(reloaded)
    reloaded.close()
    awaitIdle(reloaded)
    val afterReopen = reloaded.store.load("unt")
    assertEquals("", afterReopen.info.title)
    assertEquals(legacyUntitled.revision, afterReopen.revision)
  }

  @Config(sdk = [34]) // The Robolectric ImageDecoder file binding is available in this SDK.
  @Test fun shareInRejectsFileAndOwnAuthorityHandlesContentPhotosAndPdfAndSurvivesBadParcelables() {
    val fakePdf = object : NotebookPdf {
      override val count = 2
      override val locked = false
      override suspend fun size(index: Int) = IntSize(595, 842)
      override suspend fun render(index: Int, target: IntSize) = createBitmap(4, 4).asImageBitmap()
      override fun close() {}
    }
    val model = newModel { _, _ -> fakePdf }
    awaitIdle(model)

    // H1 · URI `file://`, authority interna (anche con prefisso multi-utente `0@`) e authority vuote (`0@`) sono rifiutati.
    val localFile = File(app.cacheDir, "private.png").apply { writeBytes(pngBytes()) }
    val ownAuthority = Uri.parse("content://${app.packageName}.fileprovider/cache/private.png")
    val multiUserOwn = Uri.parse("content://0@${app.packageName}.fileprovider/cache/private.png")
    val blankUserAuthority = Uri.parse("content://0@/secret")
    assertFalse(isAllowedShareUri(Uri.fromFile(localFile), app.packageName))
    assertFalse(isAllowedShareUri(ownAuthority, app.packageName))
    assertFalse(isAllowedShareUri(multiUserOwn, app.packageName))
    assertFalse(isAllowedShareUri(blankUserAuthority, app.packageName))
    assertTrue(isAllowedShareUri(Uri.parse("content://com.external.gallery/1"), app.packageName))
    model.receiveShare(listOf(Uri.fromFile(localFile), ownAuthority, multiUserOwn, blankUserAuthority))
    awaitIdle(model)
    assertNull(model.incomingShare)
    assertEquals(context.getString(R.string.qnav_share_unsupported), model.message)
    model.dismissMessage()

    // 1. Share an external content:// PNG photo -> stages cleanly, applies to New Note, cleans temp dir.
    val photoUri1 = registerExternalContent("photo1.png", pngBytes())
    model.receiveShare(listOf(photoUri1))
    awaitIdle(model)
    assertNull("Unexpected share message: ${model.message}", model.message)
    val share = requireNotNull(model.incomingShare)
    assertEquals(1, share.files.size)
    assertTrue(share.batchDir.exists())
    val batchDir = share.batchDir
    model.applyIncomingShareToNewNote()
    awaitIdle(model)
    assertNull(model.incomingShare)
    assertFalse("La cartella temporanea va sempre eliminata dopo il flush", batchDir.exists())
    val createdSession = requireNotNull(model.session)
    assertEquals(1, createdSession.state.value.page.images.size)

    // 2. Share a second external content:// photo while note is open -> openNote appears & applies to it.
    val photoUri2 = registerExternalContent("photo2.png", pngBytes())
    model.receiveShare(listOf(photoUri2))
    awaitIdle(model)
    val secondShare = requireNotNull(model.incomingShare)
    assertEquals(createdSession.noteId, secondShare.openNote?.id)
    val secondDir = secondShare.batchDir
    model.applyIncomingShareToNote(createdSession.noteId)
    awaitIdle(model)
    assertFalse(secondDir.exists())
    assertEquals(2, createdSession.state.value.page.images.size)

    // 3. Share an external content:// PDF -> creates paginated note (D33) and opens it.
    val pdfUri = registerExternalContent("dispensa.pdf", "%PDF-1.4\n1 0 obj\n<<>>\nendobj\n%%EOF\n".toByteArray())
    model.receiveShare(listOf(pdfUri))
    awaitIdle(model)
    val pdfSession = requireNotNull(model.session)
    assertTrue(pdfSession.state.value.document.paginated)
    assertEquals(2, pdfSession.state.value.document.pages.size)

    // 4. Share unsupported external content:// text -> shows unsupported message, no temp files left.
    val badUri = registerExternalContent("random.txt", "ciao".toByteArray())
    model.dismissMessage()
    model.receiveShare(listOf(badUri))
    awaitIdle(model)
    assertNull(model.incomingShare)
    assertEquals(context.getString(R.string.qnav_share_unsupported), model.message)

    // 5. extractSharedUris handles SEND, SEND_MULTIPLE, ClipData, filters file:// & own authority, and never crashes on wrong parcelables.
    val u1 = Uri.parse("content://com.external.gallery/1")
    val u2 = Uri.parse("content://com.external.gallery/2")
    val sendIntent = Intent(Intent.ACTION_SEND).apply { putExtra(Intent.EXTRA_STREAM, u1) }
    assertEquals(listOf(u1), extractSharedUris(sendIntent, app.packageName))
    val multiIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
      putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(u1, Uri.fromFile(localFile), ownAuthority, u2))
    }
    assertEquals(listOf(u1, u2), extractSharedUris(multiIntent, app.packageName))
    val clipOnly = Intent(Intent.ACTION_SEND).apply { clipData = ClipData.newRawUri("img", u2) }
    assertEquals(listOf(u2), extractSharedUris(clipOnly, app.packageName))
    val malformed = Intent(Intent.ACTION_SEND).apply { putExtra(Intent.EXTRA_STREAM, Bundle()) }
    assertEquals(emptyList<Uri>(), extractSharedUris(malformed, app.packageName))
  }

  @Test fun clearRecentsAndPositionsWipesOpenedOrderAndReadingPositions() {
    val model = newModel()
    awaitIdle(model)
    model.device.open("a", 100L)
    model.reading.save("a", "p1")
    assertEquals(listOf("a"), model.device.opened.recent())
    model.clearRecentsAndPositions()
    assertEquals(emptyList<String>(), model.device.opened.recent())
    assertNull(model.reading.lastPage(NotebookDocument(info = NoteInfo(id = "a"), pages = listOf(NotePage(id = "p1")))))
  }
}
