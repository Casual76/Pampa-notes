package dev.pampa.pampanotes.quaderno.library

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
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
import dev.pampa.pampanotes.core.quaderno.storage.NotebookCatalog
import dev.pampa.pampanotes.ui.theme.PampaTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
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
  private var catalog by mutableStateOf(NotebookCatalog(
    listOf(
      NoteInfo(id = "a", title = "Spettri", folderId = "lab"),
      NoteInfo(id = "b", title = "Ottica", folderId = "lab"),
      NoteInfo(id = "c", title = "Fuori"),
    ),
    unreadable = 0,
  ))
  private val covers = mutableListOf<Pair<String, Cover?>>()
  private val actions = mutableListOf<Pair<List<String>, LibraryAction>>()
  private var created: Pair<String, Paper>? = null
  private var paged: Pair<String, Paper>? = null
  private var exported: List<String>? = null
  private var opened: String? = null
  private lateinit var backLabel: String

  private fun show(largeRtl: Boolean = false, search: suspend (String) -> Set<String> = { emptySet() }) {
    runBlocking {
      context.libraryPreferences.updateData {
        LibraryPreferences()
          .put("physics", LibraryFolder("Fisica"))
          .put("lab", LibraryFolder("Laboratorio", "physics"))
          .put("chemistry", LibraryFolder("Chimica"))
          .visit("lab")
      }
      assertTrue(rememberNotebookPaper(context, "lab", Paper.DOTS))
    }
    rule.setContent {
      PampaTheme(settings = EngineSettings(themeMode = if (largeRtl) ThemeMode.DARK else ThemeMode.SYSTEM)) {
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
            )
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    awaitText("Spettri")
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

  private fun selectSpectra() {
    rule.onNodeWithText("Spettri").performSemanticsAction(SemanticsActions.OnLongClick)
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
    more(R.string.qlibrary_favorites)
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
    more(R.string.qlibrary_trash)
    awaitText("Spettri")
    rule.onNodeWithText("Ottica").assertDoesNotExist()
    rule.onNode(hasContentDescription(context.getString(R.string.qlibrary_cover_for, "Spettri"))).assertDoesNotExist()
    rule.onNodeWithText("Spettri").performClick()
    rule.onNode(hasContentDescription(context.getString(R.string.qlibrary_more))).assertDoesNotExist()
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
    rule.onNodeWithText("Fuori").assertExists()
  }

  @Test fun existingCallersStillSearchTitlesWithoutUnwiredMenuActions() {
    runBlocking { context.libraryPreferences.updateData { LibraryPreferences() } }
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
}
