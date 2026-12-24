package dev.pampa.pampanotes.quaderno.library

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.LocalFluidLabels
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.Cover
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.Paper
import dev.pampa.pampanotes.core.quaderno.search.SearchFieldKind
import dev.pampa.pampanotes.core.quaderno.search.SearchHit
import dev.pampa.pampanotes.core.quaderno.search.SearchResponse
import dev.pampa.pampanotes.core.quaderno.search.SearchSnippet
import dev.pampa.pampanotes.core.quaderno.storage.NotebookCatalog
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.util.TimeZone
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w411dp-h860dp-xhdpi")
class NotebookLibraryTest {
  @get:Rule val rule = createComposeRule()
  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val edited = System.currentTimeMillis()
  private var catalog by mutableStateOf(NotebookCatalog(
    listOf(
      NoteInfo(id = "a", title = "Spettri", folderId = "lab", createdAt = edited),
      NoteInfo(id = "b", title = "Ottica", folderId = "lab", createdAt = edited),
      NoteInfo(id = "c", title = "Fuori", createdAt = edited),
    ),
    unreadable = 0,
  ))
  private val covers = mutableListOf<Pair<String, Cover?>>()
  private val actions = mutableListOf<Pair<List<String>, LibraryAction>>()
  private val transcriptions = mutableListOf<List<String>>()
  private var created: Pair<String, Paper>? = null
  private var paged: Pair<String, Paper>? = null
  private var exported: List<String>? = null
  private var opened: String? = null
  private var deletedFolder: String? = null
  private var restoredFolder: String? = null
  private val emptied = mutableListOf<List<String>>()
  private var settings = 0
  private lateinit var backLabel: String
  private fun extras(types: List<DocumentType> = DocumentTypes.available(), recordings: Set<String> = emptySet()) =
    LibraryExtras(
      recordings = recordings,
      types = types,
      onSettings = { settings++ },
      onDeleteFolder = { deletedFolder = it },
      onRestoreFolder = { restoredFolder = it },
      onEmptyTrash = { emptied.add(it) },
    )

  private fun show(
    largeRtl: Boolean = false,
    extras: LibraryExtras = extras(),
    tree: (LibraryPreferences) -> LibraryPreferences = { it },
    ready: String = "Spettri",
    search: suspend (String) -> Set<String> = { emptySet() },
  ) {
    runBlocking {
      context.libraryPreferences.updateData {
        tree(LibraryPreferences()
          .put("physics", LibraryFolder("Fisica"))
          .put("lab", LibraryFolder("Laboratorio", "physics"))
          .put("chemistry", LibraryFolder("Chimica"))
          .visit("lab"))
      }
      assertTrue(rememberNotebookPaper(context, "lab", Paper.DOTS, Paper.PLAIN))
    }
    rule.setContent {
      PampaTheme(settings = EngineSettings(themeMode = if (largeRtl) ThemeMode.DARK else ThemeMode.SYSTEM)) {
        if (largeRtl) {
          val input = LocalInputModeManager.current
          SideEffect { input.requestInputMode(InputMode.Keyboard) }
        }
        backLabel = LocalFluidLabels.current.back
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(
          LocalFluidGlassModalHostState provides host,
          LocalLayoutDirection provides if (largeRtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
          LocalDensity provides Density(LocalDensity.current.density, if (largeRtl) 2f else 1f),
        ) {
          Box(Modifier.fillMaxSize()) {
            NotebookLibrary(
              catalog = catalog,
              onNew = { folder, paper -> created = folder to paper },
              onOpen = { opened = it },
              onImport = {},
              onExport = { exported = it },
              onCover = { id, cover ->
                covers.add(id to cover)
                catalog = catalog.copy(notes = catalog.notes.map { if (it.id == id) it.copy(cover = cover) else it })
              },
              preview = {},
              onNewPaged = { folder, paper -> paged = folder to paper },
              onManage = { ids, action -> actions.add(ids to action) },
              search = search,
              onTranscribe = { transcriptions.add(it) },
              extras = extras,
            )
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    awaitText(ready)
  }

  private fun awaitText(text: String) {
    rule.waitUntil(5_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
  }

  private fun click(label: Int) {
    val text = context.getString(label)
    rule.onNode(hasContentDescription(text) or hasText(text)).performClick()
  }

  private fun more(label: Int) {
    click(R.string.qlibrary_more)
    click(label)
  }

  /** D55 · Le viste e le cartelle stanno nel cassetto ☰. */
  private fun place(label: Int) {
    click(R.string.qnav_open_drawer)
    row(context.getString(label)).performClick()
  }

  private fun row(text: String) =
    rule.onNode(hasText(text) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))

  private fun selectSpectra() {
    rule.onNodeWithText("Spettri").performSemanticsAction(SemanticsActions.OnLongClick)
  }

  private fun reveal(text: String) {
    rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text))
  }

  private fun trash(id: String) {
    rule.runOnIdle {
      catalog = catalog.copy(notes = catalog.notes.map { if (it.id == id) it.copy(trashedAt = 0L) else it })
    }
  }

  @Test fun restoredFolderAndBreadcrumbUseTheirOwnPaperAtDoubleFontScaleInRtl() {
    show(largeRtl = true)
    click(R.string.qlibrary_new_note)
    rule.runOnIdle { assertEquals("lab" to Paper.DOTS, created) }
    rule.onNodeWithText("Fisica").performClick()
    awaitText("Laboratorio")
    rule.waitUntil(5_000) { rule.onAllNodesWithText("Spettri").fetchSemanticsNodes().isEmpty() }
    click(R.string.qlibrary_new_note)
    rule.runOnIdle { assertEquals("physics" to Paper.PLAIN, created) }
  }

  @Test fun longPressThenMoreAndSaveAsExportsOnlyTheSelectedNotes() {
    show()
    selectSpectra()
    rule.onNodeWithText("Ottica").performClick()
    more(R.string.qlibrary_save_as)
    rule.runOnIdle {
      assertNull(opened)
      assertEquals(listOf("a", "b"), exported)
    }
  }

  @Test
  @Config(qualifiers = "en-w411dp-h860dp-xhdpi")
  fun transcribeFolderUsesOnlyDirectActiveNotesInCatalogOrderEvenWithoutDurations() {
    val first = NoteInfo(id = "f1", title = "Onde", folderId = "physics", updatedAt = 1L)
    val second = first.copy(id = "f2", title = "Calore", updatedAt = edited)
    catalog = catalog.copy(
      notes = catalog.notes + listOf(first, first.copy(id = "bin", title = "Acustica"), second),
      durations = mapOf("f1" to 0L),
    )
    show()
    rule.onNodeWithText("Fisica").performClick()
    awaitText("Calore")
    click(R.string.qlibrary_more)
    trash("bin")
    rule.runOnIdle { assertTrue(transcriptions.isEmpty()) }
    rule.onNodeWithText("Transcribe all").assertIsDisplayed().performClick()
    rule.runOnIdle {
      assertEquals(listOf("f1", "f2"), transcriptions.single())
      assertNull(opened)
      assertTrue(actions.isEmpty())
    }
  }

  @Test
  @Config(qualifiers = "it-w360dp-h720dp-mdpi")
  fun transcribeFromKeyboardUsesOnlyTheSelectedMonthAtDoubleScaleInRtl() {
    val old = NoteInfo(id = "old", title = "Lenti", folderId = "lab", createdAt = 1L)
    catalog = catalog.copy(notes = listOf(old) + catalog.notes)
    show(largeRtl = true)
    rule.onNodeWithText("Questo mese").requestFocus().performKeyInput { pressKey(Key.Enter) }
    click(R.string.qlibrary_more)
    rule.onNodeWithText("Trascrivi tutto").assertIsDisplayed().requestFocus().performKeyInput { pressKey(Key.Enter) }
    rule.runOnIdle {
      assertEquals(listOf("a", "b"), transcriptions.single())
      assertNull(exported)
    }
  }

  @Test fun transcribeSingleAndMultipleSelectionsExcludesHiddenAndNewlyTrashedNotes() {
    val hidden = NoteInfo(id = "hidden", title = "Privata", folderId = "missing", updatedAt = edited)
    catalog = catalog.copy(notes = catalog.notes + hidden)
    show()
    selectSpectra()
    more(R.string.qn_transcribe_all)
    place(R.string.qnav_all)
    awaitText("Fuori")
    rule.onNodeWithText("Privata").assertDoesNotExist()
    click(R.string.qlibrary_more)
    rule.onNodeWithText("Trascrivi tutto").assertDoesNotExist()
    click(R.string.action_select)
    rule.onNodeWithText("Fuori").performClick()
    rule.onNodeWithText("Ottica").performClick()
    rule.onNodeWithText("Spettri").performClick()
    click(R.string.qlibrary_more)
    trash("a")
    click(R.string.qn_transcribe_all)
    rule.runOnIdle { assertEquals(listOf(listOf("a"), listOf("b", "c")), transcriptions) }
  }

  @Test fun noTranscribeForEmptyFolderOrUncertainCatalog() {
    show()
    rule.onNodeWithText("Fisica").performClick()
    awaitText("Laboratorio")
    click(R.string.qlibrary_more)
    rule.onNodeWithText("Trascrivi tutto").assertDoesNotExist()
    // «Importa» chiude il menu senza fare niente: qui l'import non è collegato.
    click(R.string.qlibrary_import)
    rule.onNodeWithText("Laboratorio").performClick()
    awaitText("Spettri")
    rule.runOnIdle { catalog = catalog.copy(unreadable = 1) }
    click(R.string.qlibrary_more)
    rule.onNodeWithText("Trascrivi tutto").assertDoesNotExist()
    click(R.string.action_select)
    rule.onNodeWithText("Spettri").performClick()
    rule.runOnIdle { catalog = catalog.copy(unreadable = 0, transcriptionUnavailable = true) }
    click(R.string.qlibrary_more)
    rule.onNodeWithText("Trascrivi tutto").assertDoesNotExist()
    rule.runOnIdle { assertTrue(transcriptions.isEmpty()) }
  }

  @Test
  @Config(qualifiers = "it-w360dp-h720dp-mdpi")
  fun monthToggleCompletesAMixedChoiceAndClearsItByKeyboardAtDoubleScaleInRtl() {
    show(largeRtl = true)
    val month = rule.onNodeWithText("Questo mese")
    month.assertIsDisplayed().assertIsOff()
    month.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    assertEquals("Seleziona tutte le note del mese", month.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
    selectSpectra()
    month.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Indeterminate))
    month.requestFocus().performKeyInput { pressKey(Key.Enter) }
    month.assertIsOn()
    assertEquals("Deseleziona tutte le note del mese", month.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
    month.performKeyInput { pressKey(Key.Spacebar) }
    month.assertIsOff()
    rule.onNodeWithText("Spettri").assertIsOff()
    month.performClick()
    more(R.string.qlibrary_save_as)
    rule.runOnIdle {
      assertEquals(listOf("a", "b"), exported)
      assertNull(opened)
    }
  }

  @Test
  @Config(qualifiers = "en-w411dp-h860dp-xhdpi")
  fun changingZoneRegroupsTheSelectedNoteWithoutMovingItsSelectionToAnotherNote() {
    val original = TimeZone.getDefault()
    try {
      TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
      val edge = Instant.parse("2020-09-30T23:30:00Z").toEpochMilli()
      catalog = catalog.copy(notes = catalog.notes.map { it.copy(createdAt = if (it.id == "a") edge else edge - 86_400_000) })
      show()
      selectSpectra()
      rule.onNodeWithText("September 2020")
        .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Indeterminate))
      rule.runOnIdle {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Rome"))
        context.sendBroadcast(Intent(Intent.ACTION_TIMEZONE_CHANGED))
      }
      awaitText("October 2020")
      rule.onNodeWithText("October 2020").assertIsOn()
      reveal("September 2020")
      rule.onNodeWithText("September 2020").assertIsOff()
      more(R.string.qlibrary_save_as)
      rule.runOnIdle { assertEquals(listOf("a"), exported) }
    } finally {
      TimeZone.setDefault(original)
    }
  }

  @Test fun monthChangesKeepOnlyChosenIdsAndExportInCatalogOrder() {
    val past = YearMonth.of(2020, 9).atDay(10).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    val old = NoteInfo(id = "old", title = "Lenti", folderId = "lab", createdAt = past, pinned = true)
    catalog = catalog.copy(notes = listOf(old) + catalog.notes)
    show()
    val month = rule.onNodeWithText("Questo mese")
    month.performClick()
    rule.onNode(hasContentDescription("Seleziona tutto") or hasText("Seleziona tutto")).assertExists()
    reveal("Settembre 2020")
    val september = rule.onNodeWithText("Settembre 2020")
    september.assertIsOff().performClick()
    rule.onNode(hasContentDescription("Deseleziona tutto") or hasText("Deseleziona tutto")).assertExists()
    reveal("Questo mese")
    month.assertIsOn().performClick()
    reveal("Settembre 2020")
    september.assertIsOn()
    rule.runOnIdle {
      val changed = catalog.notes.map { if (it.id == "b") it.copy(createdAt = past) else it }
      catalog = catalog.copy(notes = changed + old.copy(id = "new", title = "Prismi"))
    }
    reveal("Settembre 2020")
    september.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Indeterminate))
    reveal("Questo mese")
    month.assertIsOff().performClick()
    more(R.string.qlibrary_save_as)
    rule.runOnIdle { assertEquals(listOf("old", "a"), exported) }
  }

  @Test fun allNotesIncludeActiveNotesAcrossFoldersAndBackPreservesThePath() {
    catalog = catalog.copy(notes = catalog.notes.map { if (it.id == "b") it.copy(trashedAt = 0L) else it })
    show()
    place(R.string.qnav_all)
    awaitText("Fuori")
    rule.onNodeWithText("Ottica").assertDoesNotExist()
    // Fra le cartelle non ci sono i mesi: è una fila sola, per ultima apertura.
    rule.onNodeWithText("Questo mese").assertDoesNotExist()
    more(R.string.action_select)
    rule.onNodeWithText("Fuori").performClick()
    rule.onNodeWithText("Spettri").performClick()
    more(R.string.qlibrary_save_as)
    rule.runOnIdle { assertEquals(listOf("a", "c"), exported) }
    rule.onNode(hasContentDescription(backLabel)).performClick()
    awaitText("Fisica")
    rule.onNodeWithText("Fuori").assertDoesNotExist()
    click(R.string.qlibrary_new_note)
    rule.runOnIdle { assertEquals("lab" to Paper.DOTS, created) }
  }

  @Test fun allNotesSearchAndSelectAllNeverRevealAnUnclassifiedFolder() {
    val hidden = NoteInfo(id = "protected", title = "Privata", folderId = "absent", updatedAt = edited)
    catalog = catalog.copy(notes = catalog.notes + hidden)
    show(search = { setOf(hidden.id) })
    place(R.string.qnav_all)
    awaitText("Fuori")
    rule.onNodeWithText("Privata").assertDoesNotExist()
    more(R.string.action_select)
    rule.onNode(hasContentDescription("Seleziona tutto") or hasText("Seleziona tutto")).performClick()
    more(R.string.qlibrary_save_as)
    rule.runOnIdle { assertEquals(listOf("a", "b", "c"), exported) }
    rule.onNodeWithText("Privata").assertDoesNotExist()
  }

  @Test fun toppingUpAMonthWithAnIndividualNoteOrLosingTheLastExcludedNoteOffersClearAll() {
    val past = Instant.parse("2020-09-11T09:00:00Z").toEpochMilli()
    catalog = catalog.copy(notes = catalog.notes.map { if (it.id == "b") it.copy(createdAt = past) else it })
    show()
    rule.onNodeWithText("Questo mese").performClick()
    reveal("Ottica")
    rule.onNodeWithText("Ottica").performClick()
    val clear = rule.onNode(hasContentDescription("Deseleziona tutto") or hasText("Deseleziona tutto"))
    clear.assertExists()
    rule.onNodeWithText("Ottica").performClick()
    rule.runOnIdle { catalog = catalog.copy(notes = catalog.notes.filterNot { it.id == "b" }) }
    clear.assertExists().performClick()
    rule.onNodeWithText("Spettri").assertIsOff()
  }

  /** D65 · «Carta per le nuove note» resta aperto: carta e passo delle righe si scelgono insieme, lo chiude l'utente. */
  @Test fun thePaperSheetStaysOpenSoPaperAndSpacingAreChosenTogether() {
    show()
    more(R.string.qlibrary_paper)
    rule.onNode(hasText(context.getString(R.string.qlibrary_ruled)) and hasClickAction()).performClick()
    rule.waitUntil(5_000) { runBlocking { context.libraryPreferences.data.first() }.paper("lab") == Paper.RULED }
    rule.onNode(hasText(context.getString(R.string.qpage_spacing_125)) and hasClickAction()).performClick()
    rule.waitUntil(5_000) { runBlocking { context.libraryPreferences.data.first() }.spacing("lab") == 125 }
    // Ancora aperto: si può cambiare idea sulla carta senza riaprirlo.
    rule.onNode(hasText(context.getString(R.string.qlibrary_grid)) and hasClickAction()).performClick()
    rule.waitUntil(5_000) { runBlocking { context.libraryPreferences.data.first() }.paper("lab") == Paper.GRID }
    val wide = hasText(context.getString(R.string.qpage_spacing_150)) and hasClickAction()
    rule.onNode(wide).assertExists()
    // Lo chiude chi sceglie.
    rule.onNode(hasText(context.getString(R.string.qpage_done)) and hasClickAction()).performClick()
    rule.waitUntil(5_000) { rule.onAllNodes(wide).fetchSemanticsNodes().isEmpty() }
  }

  @Test fun pagedCreationIsSeparateAndUsesTheCurrentFolderPaper() {
    catalog = catalog.copy(durations = mapOf("a" to 3_661_999L))
    show(largeRtl = true)
    rule.onNodeWithText("1:01:01").assertExists()
    more(R.string.qlibrary_new_paged)
    rule.runOnIdle {
      assertEquals("lab" to Paper.DOTS, paged)
      assertNull(created)
    }
  }

  @Test fun multiSelectionCanMoveToAnotherFolderOrDuplicate() {
    show()
    selectSpectra()
    more(R.string.qlibrary_duplicate)
    selectSpectra()
    rule.onNodeWithText("Ottica").performClick()
    click(R.string.qlibrary_move_notes)
    rule.onNodeWithText("Chimica").performClick()
    click(R.string.qlibrary_move_here)
    rule.runOnIdle {
      assertEquals(listOf("a") to LibraryAction.Duplicate, actions.first())
      assertEquals(listOf("a", "b") to LibraryAction.Move("chemistry"), actions.last())
      assertNull(opened)
    }
  }

  @Test fun favoritesAreGlobalAndBackReturnsToTheSameFolder() {
    catalog = catalog.copy(notes = catalog.notes.map {
      when (it.id) {
        "b" -> it.copy(pinned = true, trashedAt = 10L)
        "c" -> it.copy(pinned = true)
        else -> it
      }
    })
    show()
    place(R.string.qlibrary_favorites)
    awaitText("Fuori")
    rule.onNodeWithText("Ottica").assertDoesNotExist()
    rule.onNodeWithText("Spettri").assertDoesNotExist()
    rule.onNodeWithText("Fuori").performSemanticsAction(SemanticsActions.OnLongClick)
    more(R.string.qlibrary_unpin)
    rule.onNode(hasContentDescription(backLabel)).performClick()
    awaitText("Spettri")
    selectSpectra()
    more(R.string.qlibrary_pin)
    rule.runOnIdle {
      assertEquals(listOf("c") to LibraryAction.Pin(false), actions.first())
      assertEquals(listOf("a") to LibraryAction.Pin(true), actions.last())
    }
    rule.onNodeWithText("Fisica").performClick()
    awaitText(context.resources.getQuantityString(R.plurals.qlibrary_items, 1, 1))
  }

  @Test
  @Config(qualifiers = "en-w411dp-h860dp-xhdpi")
  fun trashRequiresConfirmationAndOnlyOffersRestoration() {
    show()
    selectSpectra()
    click(R.string.qlibrary_trash)
    rule.runOnIdle { assertTrue(actions.isEmpty()) }
    click(R.string.qlibrary_confirm_trash)
    rule.runOnIdle { assertEquals(listOf("a") to LibraryAction.Trash, actions.single()) }
    trash("a")
    rule.onNodeWithText("Spettri").assertDoesNotExist()
    place(R.string.qlibrary_trash)
    awaitText("Spettri")
    rule.onNodeWithText("This month").assertDoesNotExist()
    rule.onNodeWithText("Ottica").assertDoesNotExist()
    rule.onNode(hasContentDescription(context.getString(R.string.qlibrary_cover_for, "Spettri"))).assertDoesNotExist()
    rule.onNodeWithText("Spettri").performClick()
    rule.onNode(hasContentDescription(context.getString(R.string.qlibrary_more))).assertDoesNotExist()
    rule.onNodeWithText("Transcribe all").assertDoesNotExist()
    click(R.string.qlibrary_restore)
    rule.runOnIdle {
      assertEquals(listOf("a") to LibraryAction.Restore, actions.last())
      assertNull(opened)
    }
    rule.onNode(hasContentDescription(backLabel)).performClick()
    awaitText("Ottica")
  }

  @Test fun anExternalTrashClosesTheConfirmationAndClearsTheSelection() {
    show()
    selectSpectra()
    click(R.string.qlibrary_trash)
    awaitText(context.getString(R.string.qlibrary_confirm_trash))
    trash("a")
    rule.onNodeWithText(context.getString(R.string.qlibrary_confirm_trash)).assertDoesNotExist()
    rule.runOnIdle {
      catalog = catalog.copy(notes = catalog.notes.map { it.copy(trashedAt = null) })
    }
    awaitText("Spettri")
    rule.onNodeWithText("Spettri").performClick()
    rule.runOnIdle {
      assertTrue(actions.isEmpty())
      assertEquals("a", opened)
    }
  }

  @Test fun aCatalogChangeInvalidatesTheCoverAndRemovesTrashedIdsFromSelection() {
    show()
    rule.onNode(hasContentDescription(context.getString(R.string.qlibrary_cover_for, "Ottica"))).performClick()
    awaitText(context.getString(R.string.qlibrary_automatic))
    trash("b")
    rule.onNodeWithText(context.getString(R.string.qlibrary_automatic)).assertDoesNotExist()
    rule.runOnIdle {
      catalog = catalog.copy(notes = catalog.notes.map { it.copy(trashedAt = null) })
    }
    selectSpectra()
    rule.onNodeWithText("Ottica").performClick()
    trash("a")
    more(R.string.qlibrary_save_as)
    rule.runOnIdle {
      assertEquals(listOf("b"), exported)
      assertTrue(covers.isEmpty())
    }
  }

  @Test fun titleAndContentMatchesAreCombinedWithoutTrashOrLateResults() {
    val started = CompletableDeferred<Unit>()
    val late = CompletableDeferred<Set<String>>()
    catalog = catalog.copy(notes = catalog.notes + NoteInfo(id = "d", title = "Spettri nascosti", trashedAt = 0L))
    show { term ->
      if (term == "prima") {
        started.complete(Unit)
        withContext(NonCancellable) { late.await() }
      } else setOf("c", "d", "missing")
    }
    click(R.string.qlibrary_search)
    try {
      rule.onNode(hasSetTextAction()).performTextReplacement("prima")
      rule.waitUntil(5_000) { started.isCompleted }
      rule.onNode(hasSetTextAction()).performTextReplacement("spéttri")
      awaitText("Spettri")
      awaitText("Fuori")
    } finally {
      late.complete(setOf("b"))
    }
    rule.waitForIdle()
    rule.onNodeWithText("Ottica").assertDoesNotExist()
    rule.onNodeWithText("Spettri nascosti").assertDoesNotExist()
    rule.onNodeWithText("Questo mese").assertDoesNotExist()
    rule.onNodeWithText("Fuori").assertExists()
  }


  @Test fun partialIndexFiltersApplyBeforeTheTopResultsAndBeforeTheCoverageWarning() {
    catalog = catalog.copy(notes = catalog.notes.map { it.copy(pinned = it.id == "b") })
    val term = "prisma"
    val hit = SearchHit("b", "lab", SearchFieldKind.TEXT, SearchSnippet("Prisma", 0, 6), pageIndex = 0)
    val seen = mutableListOf<Set<String>>()
    show(extras = LibraryExtras(searchDetailedFiltered = { _, _, _, narrowed ->
      seen += narrowed
      SearchResponse(noteHits = if (narrowed == setOf("b")) listOf(hit) else emptyList(), incomplete = "a" in narrowed)
    }))
    click(R.string.qlibrary_search)
    rule.onNode(hasSetTextAction()).performTextReplacement(term)
    awaitText(context.getString(R.string.qlibrary_partial_search))
    click(R.string.qlottoe_filter_pinned)
    awaitText("Ottica")
    assertEquals(setOf("b"), seen.last())
    rule.onNodeWithText(context.getString(R.string.qlibrary_partial_search)).assertDoesNotExist()
  }

  @Test fun partialIndexRejectsPasteLongerThanTheSharedFindLimit() {
    val sent = mutableListOf<String>()
    show(extras = LibraryExtras(searchDetailed = { term, _ ->
      sent += term
      SearchResponse()
    }))
    click(R.string.qlibrary_search)
    rule.onNode(hasSetTextAction()).performTextReplacement("x".repeat(511) + "👩")
    rule.waitForIdle()
    assertTrue(sent.isEmpty())
    awaitText(context.getString(R.string.qlibrary_search_too_long))
    rule.onNode(hasSetTextAction()).performTextReplacement("quarzo")
    awaitText(context.getString(R.string.qlibrary_no_results))
    assertEquals(listOf("quarzo"), sent)
    rule.onNodeWithText(context.getString(R.string.qlibrary_search_too_long)).assertDoesNotExist()
  }

  @Test fun partialIndexShowsValidBodyResultsAndExplainsAnEmptyResult() {
    val hit = SearchHit("b", "lab", SearchFieldKind.TEXT, SearchSnippet("Prisma", 0, 6), pageIndex = 0)
    show(extras = LibraryExtras(searchDetailed = { term, _ ->
      SearchResponse(noteHits = if (term == "prisma") listOf(hit) else emptyList(), incomplete = term != "tutto")
    }))
    click(R.string.qlibrary_search)
    rule.onNode(hasSetTextAction()).performTextReplacement("prisma")
    awaitText(context.getString(R.string.qlibrary_partial_search))
    awaitText("Ottica")
    rule.onNodeWithText(context.getString(R.string.qlibrary_search_error)).assertDoesNotExist()
    rule.onNode(hasSetTextAction()).performTextReplacement("assente")
    awaitText(context.getString(R.string.qlibrary_no_indexed_results))
    rule.onNodeWithText(context.getString(R.string.qlibrary_no_results)).assertDoesNotExist()
    rule.onNode(hasSetTextAction()).performTextReplacement("tutto")
    awaitText(context.getString(R.string.qlibrary_no_results))
    rule.onNodeWithText(context.getString(R.string.qlibrary_partial_search)).assertDoesNotExist()
  }

  @Test fun existingCallersStillSearchTitlesWithoutUnwiredMenuActions() {
    // Keep the search across folders, with a known parent for the matching note.
    runBlocking { context.libraryPreferences.updateData { LibraryPreferences().put("lab", LibraryFolder("Lab")) } }
    rule.setContent {
      PampaTheme(settings = EngineSettings()) {
        NotebookLibrary(catalog, { _, _ -> }, {}, {}, {}, { _, _ -> }, {})
      }
    }
    awaitText("Fuori")
    click(R.string.qlibrary_search)
    rule.onNode(hasSetTextAction()).performTextReplacement("spéttri")
    awaitText("Spettri")
    selectSpectra()
    click(R.string.qlibrary_more)
    awaitText(context.getString(R.string.qlibrary_save_as))
    rule.onNodeWithText(context.getString(R.string.qlibrary_duplicate)).assertDoesNotExist()
    rule.onNodeWithText(context.getString(R.string.qn_transcribe_all)).assertDoesNotExist()
  }

  @Test
  @Config(qualifiers = "en-w411dp-h860dp-xhdpi")
  fun aCoverCanBeRemovedWithoutOpeningOrChangingAnotherNote() {
    show()
    val change = context.getString(R.string.qlibrary_cover_for, "Spettri")
    rule.onNode(hasContentDescription(change)).performClick()
    click(R.string.qlibrary_coast)
    rule.waitForIdle()
    rule.onNode(hasContentDescription(change)).performClick()
    click(R.string.qlibrary_automatic)
    rule.runOnIdle {
      assertEquals(listOf("a" to Cover.COAST, "a" to null), covers)
      assertNull(opened)
      assertNull(exported)
    }
  }

  @Test fun theDrawerHoldsTheViewsTheFolderTreeAndTheDiscreetSections() {
    show()
    click(R.string.qnav_open_drawer)
    for (label in listOf(R.string.qnav_all, R.string.qlibrary_favorites, R.string.qnav_recordings,
      R.string.qlibrary_trash, R.string.qnav_import, R.string.qnav_settings)) {
      row(context.getString(label)).assertExists()
    }
    row("Fisica").assertExists()
    row("Laboratorio").assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
    row("Chimica").performClick()
    rule.waitUntil(5_000) { rule.onAllNodes(hasText("Laboratorio")).fetchSemanticsNodes().isEmpty() }
    rule.onNodeWithText("Spettri").assertDoesNotExist()
    awaitText("Chimica")
    click(R.string.qnav_open_drawer)
    row("Chimica").assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
    row(context.getString(R.string.qnav_settings)).performClick()
    rule.runOnIdle { assertEquals(1, settings) }
  }

  @Test fun theDrawerWorksAtDoubleFontScaleInRtl() {
    show(largeRtl = true)
    click(R.string.qnav_open_drawer)
    val all = context.getString(R.string.qnav_all)
    row(all).performScrollTo().assertIsDisplayed().performClick()
    // Al 200% la griglia ha una colonna: si guarda il titolo, non le tessere fuori schermo.
    rule.waitUntil(5_000) {
      rule.onAllNodes(hasText(all) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
        .fetchSemanticsNodes().isEmpty() && rule.onAllNodesWithText(all).fetchSemanticsNodes().isNotEmpty()
    }
    rule.onNode(hasContentDescription(backLabel)).performClick()
    rule.waitUntil(5_000) { rule.onAllNodesWithText(all).fetchSemanticsNodes().isEmpty() }
    awaitText("Spettri")
  }

  @Test fun deletingAFolderSaysWhatGoesToTheTrashAndWaitsForConfirmation() {
    show()
    rule.onNodeWithText("Fisica").performClick()
    awaitText("Laboratorio")
    more(R.string.qnav_delete_folder)
    awaitText(context.getString(R.string.qnav_delete_folder_title, "Fisica"))
    rule.onNodeWithText("2 note vanno nel cestino. Con lei 1 sottocartella.", substring = true).assertExists()
    rule.runOnIdle { assertNull(deletedFolder) }
    rule.onNode(hasText(context.getString(R.string.qnav_delete_folder)) and hasClickAction()).performClick()
    rule.runOnIdle { assertEquals("physics", deletedFolder) }
  }

  @Test fun aFolderCanBeDeletedFromTheDrawerByHoldingIt() {
    show()
    click(R.string.qnav_open_drawer)
    row("Chimica").performSemanticsAction(SemanticsActions.OnLongClick)
    click(R.string.qnav_delete_folder)
    awaitText(context.getString(R.string.qnav_delete_folder_title, "Chimica"))
    rule.onNodeWithText("0 note vanno nel cestino.", substring = true).assertExists()
    rule.onNode(hasText(context.getString(R.string.qnav_delete_folder)) and hasClickAction()).performClick()
    rule.runOnIdle { assertEquals("chemistry", deletedFolder) }
  }

  @Test fun theTrashCountsDownRestoresDeletedFoldersAndEmptiesAfterConfirmation() {
    val moment = System.currentTimeMillis() - 3 * 86_400_000L
    catalog = catalog.copy(notes = catalog.notes.map { if (it.folderId == "lab") it.copy(trashedAt = moment) else it })
    show(tree = { it.trashFolder("lab", moment) }, ready = "Fisica")
    place(R.string.qlibrary_trash)
    awaitText("Spettri")
    rule.onAllNodesWithText("Laboratorio · Ancora 27 giorni").assertCountEquals(2)
    rule.onNodeWithText(context.getString(R.string.qnav_trash_rule)).assertExists()
    rule.onNode(hasText(context.getString(R.string.qnav_deleted_folders), ignoreCase = true)).assertExists()
    rule.onNodeWithText("Laboratorio").performClick()
    awaitText(context.getString(R.string.qnav_restore_folder_title, "Laboratorio"))
    rule.onNode(hasText(context.getString(R.string.qlibrary_restore)) and hasClickAction()).performClick()
    rule.runOnIdle { assertEquals("lab", restoredFolder) }
    click(R.string.qnav_empty_trash)
    awaitText(context.getString(R.string.qnav_empty_trash_title))
    rule.onNodeWithText("2 note si eliminano per sempre. Se ne va anche 1 cartella eliminata. Non si può annullare.")
      .assertExists()
    rule.runOnIdle { assertTrue(emptied.isEmpty()) }
    rule.onAllNodes(hasText(context.getString(R.string.qnav_empty_trash)) and hasClickAction()).onLast().performClick()
    // L2 · Si eliminano proprio le note che il cestino mostra.
    rule.runOnIdle { assertEquals(listOf(listOf("a", "b")), emptied) }
  }

  @Test fun deletingForeverFromTheTrashAsksFirst() {
    catalog = catalog.copy(notes = catalog.notes.map { if (it.id == "a") it.copy(trashedAt = edited) else it })
    show(ready = "Ottica")
    place(R.string.qlibrary_trash)
    awaitText("Spettri")
    rule.onNodeWithText("Spettri").performClick()
    rule.onAllNodes(hasContentDescription(context.getString(R.string.qnav_purge)) or
      hasText(context.getString(R.string.qnav_purge))).onFirst().performClick()
    awaitText(context.resources.getQuantityString(R.plurals.qnav_purge_detail, 1, 1))
    rule.runOnIdle { assertTrue(actions.isEmpty()) }
    rule.onAllNodes(hasText(context.getString(R.string.qnav_purge)) and hasClickAction()).onLast().performClick()
    rule.runOnIdle { assertEquals(listOf("a") to LibraryAction.Purge, actions.single()) }
  }

  @Test fun withOneDocumentTypeThereIsNoPill() {
    show()
    rule.onAllNodesWithText(context.getString(R.string.qnav_type_documents)).assertCountEquals(0)
    rule.onAllNodesWithText(context.getString(R.string.qnav_type_sheets)).assertCountEquals(0)
  }

  @Test fun thePreviewTypesShowThePillAndFilterTheLibrary() {
    show(extras = extras(types = DocumentTypes.available(preview = true)))
    rule.onAllNodesWithText(context.getString(R.string.qnav_type_sheets)).onFirst().performClick()
    awaitText(context.getString(R.string.qnav_type_soon))
    rule.onNodeWithText("Spettri").assertDoesNotExist()
    rule.onNode(hasContentDescription(context.getString(R.string.qlibrary_new_note))).assertDoesNotExist()
    rule.onAllNodesWithText(context.getString(R.string.qnav_type_documents)).onFirst().performClick()
    awaitText("Spettri")
  }

  @Test fun recordingsShowOnlyTheNotesWithoutWritingAndLeaveAllNotes() {
    show(extras = extras(recordings = setOf("c")))
    place(R.string.qnav_recordings)
    awaitText("Fuori")
    rule.onNodeWithText("Spettri").assertDoesNotExist()
    // D56 · Non in «Tutte le note», ma sì nella cartella in cui è stata importata.
    val all = context.getString(R.string.qnav_all)
    place(R.string.qnav_all)
    rule.waitUntil(5_000) {
      rule.onAllNodes(hasText(all) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
        .fetchSemanticsNodes().isEmpty() && rule.onAllNodesWithText(all).fetchSemanticsNodes().isNotEmpty()
    }
    awaitText("Spettri")
    rule.onNodeWithText("Fuori").assertDoesNotExist()
    click(R.string.qnav_open_drawer)
    row(context.getString(R.string.qlibrary_root)).performClick()
    awaitText("Fuori")
  }

  @Test
  @Config(qualifiers = "it-w1280dp-h800dp-mdpi")
  fun onAWideWindowTheDrawerIsAFixedSidebar() {
    show()
    rule.onNode(hasContentDescription(context.getString(R.string.qnav_open_drawer))).assertDoesNotExist()
    row(context.getString(R.string.qnav_all)).assertIsDisplayed()
    row("Laboratorio").assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
    row("Chimica").performClick()
    rule.waitUntil(5_000) { rule.onAllNodesWithText("Spettri").fetchSemanticsNodes().isEmpty() }
    row("Chimica").assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
    row(context.getString(R.string.qnav_all)).performClick()
    awaitText("Fuori")
    row(context.getString(R.string.qnav_all)).assertIsDisplayed()
  }

  /** L2 · Con le sole cartelle eliminate il conto lo dice, e con un tipo in anteprima non si tocca nessun documento. */
  @Test fun emptyingTheTrashSaysAndDeletesExactlyWhatItShows() {
    val moment = System.currentTimeMillis()
    catalog = catalog.copy(notes = catalog.notes.map { if (it.id == "c") it.copy(trashedAt = moment) else it })
    show(tree = { it.put("old", LibraryFolder("Vecchia")).trashFolder("old", moment) },
      extras = extras(types = DocumentTypes.available(preview = true)))
    place(R.string.qlibrary_trash)
    awaitText("Fuori")
    rule.onAllNodesWithText(context.getString(R.string.qnav_type_sheets)).onFirst().performClick()
    rule.waitUntil(5_000) { rule.onAllNodesWithText("Fuori").fetchSemanticsNodes().isEmpty() }
    click(R.string.qnav_empty_trash)
    rule.onNodeWithText("Se ne va anche 1 cartella eliminata. Non si può annullare.").assertExists()
    rule.onAllNodes(hasText(context.getString(R.string.qnav_empty_trash)) and hasClickAction()).onLast().performClick()
    rule.runOnIdle { assertEquals(listOf(emptyList<String>()), emptied) }
  }
}
