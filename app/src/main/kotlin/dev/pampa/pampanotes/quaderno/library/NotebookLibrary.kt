package dev.pampa.pampanotes.quaderno.library

import androidx.compose.ui.platform.testTag
import dev.pampa.pampanotes.quaderno.editor.elapsedLabel
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.isSpecified
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidButtonRole
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidToolbarPlacement
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidToolbarPriority
import dev.antigravity.fluidengine.ui.theme.FluidEmptyState
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.quaderno.editor.WritingSheet
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.library.NoteSort
import dev.pampa.pampanotes.core.quaderno.library.TrashPolicy
import dev.pampa.pampanotes.core.quaderno.model.Cover
import dev.pampa.pampanotes.core.quaderno.model.DocumentKind
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.Paper
import dev.pampa.pampanotes.core.quaderno.search.SearchFieldKind
import dev.pampa.pampanotes.core.quaderno.model.newId
import dev.pampa.pampanotes.core.quaderno.search.SearchResponse
import dev.pampa.pampanotes.core.quaderno.search.SearchText
import dev.pampa.pampanotes.core.quaderno.storage.NotebookCatalog
import dev.pampa.pampanotes.quaderno.LibraryLayout
import dev.pampa.pampanotes.quaderno.SearchJump
import dev.pampa.pampanotes.quaderno.editor.folderPaths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import dev.pampa.pampanotes.ui.common.rememberSelection
import dev.pampa.pampanotes.ui.common.rememberSelectionLabels

private val noPagedCreation: (String, Paper) -> Unit = { _, _ -> }
private val noManagement: (List<String>, LibraryAction) -> Unit = { _, _ -> }

@Composable
internal fun NotebookLibrary(
  catalog: NotebookCatalog,
  onNew: (folderId: String, paper: Paper) -> Unit,
  onOpen: (noteId: String) -> Unit,
  onImport: (folderId: String) -> Unit,
  onExport: (ids: List<String>) -> Unit,
  onCover: (noteId: String, cover: Cover?) -> Unit,
  preview: @Composable (noteId: String) -> Unit,
  modifier: Modifier = Modifier,
  onNewPaged: (folderId: String, paper: Paper) -> Unit = noPagedCreation,
  onManage: (ids: List<String>, action: LibraryAction) -> Unit = noManagement,
  search: suspend (String) -> Set<String> = { emptySet() },
  onAria: ((List<String>) -> Unit)? = null,
  onTranscribe: ((List<String>) -> Unit)? = null,
  extras: LibraryExtras = LibraryExtras(),
) {
  val collection = remember(catalog.notes) { LibraryNotes(catalog.notes) }
  val storage = rememberLibraryStorage(collection.active)
  LibrarySurface(modifier) {
    // Until the notes have been read nobody can say that there are none.
    if (storage != null && extras.read) {
      LibraryBrowser(
        storage, catalog, collection, onNew, onOpen, onImport, onExport, onCover, preview,
        onNewPaged.takeUnless { it === noPagedCreation },
        onManage.takeUnless { it === noManagement },
        search, onAria, onTranscribe, extras,
      )
    }
  }
}

/**
 * D55 · Quello che la biblioteca riceve dalla shell oltre al catalogo: le aperture di questo dispositivo, le
 * registrazioni senza appunti, i tipi di documento, e le azioni sulle cartelle e sul cestino (N3). Di serie niente:
 * chi non le passa ha la biblioteca di prima, col cassetto.
 */
internal class ResumeListening(val title: String, val heardMs: Long, val go: () -> Unit)

internal class BackupReminderAction(
  val title: String,
  val subtitle: String,
  val open: () -> Unit,
  val snooze: () -> Unit,
)

internal class LibraryExtras(
  /** The notes have been looked for on the disk at least once. */
  val read: Boolean = true,
  val opened: Map<String, Long> = emptyMap(),
  val recordings: Set<String> = emptySet(),
  /** Lotto CW · The voice which was left in the middle, among the notes which are shown: its note, the minute, and how to go on. */
  val resume: ((Map<String, NoteInfo>) -> ResumeListening?)? = null,
  /** Quiet reminder shown in «Tutte le note» and the root library folder when a backup is overdue or missing. */
  val backupReminder: ((List<NoteInfo>) -> BackupReminderAction?)? = null,
  /** Notes with recovered ink strokes waiting to be saved into a separate note. */
  val waitingInk: Set<String> = emptySet(),
  /** The library of the app which came before, for whoever begins here. */
  val onOldLibrary: (() -> Unit)? = null,
  val types: List<DocumentType> = DocumentTypes.available(),
  val onSettings: (() -> Unit)? = null,
  val onDeleteFolder: ((String) -> Unit)? = null,
  val onRestoreFolder: ((String) -> Unit)? = null,
  /** «Svuota cestino» elimina esattamente le note che il cestino mostra (L2), con le cartelle eliminate rimaste vuote. */
  val onEmptyTrash: ((List<String>) -> Unit)? = null,
  /** I giorni che restano a ogni nota nel cestino, contati su questo dispositivo (M1). Senza, dal momento nella nota. */
  val trashDaysLeft: Map<String, Int> = emptyMap(),
  val now: () -> Long = System::currentTimeMillis,
  /** N3/N4b · Vista griglia o elenco ricordata sul dispositivo. */
  val layout: LibraryLayout = LibraryLayout.GRID,
  val onLayout: ((LibraryLayout) -> Unit)? = null,
  /** N4b · Cartelle con sottocartelle ripiegate nel cassetto/barra laterale. */
  val collapsedFolders: Set<String> = emptySet(),
  val onToggleCollapse: ((String) -> Unit)? = null,
  val onExpandAncestors: ((List<String>) -> Unit)? = null,
  /** M8 · Carta e passo di serie dalle Impostazioni per le cartelle che non hanno una scelta propria (D24). */
  val defaultPaper: Paper = Paper.PLAIN,
  val defaultSpacing: Int = dev.pampa.pampanotes.core.quaderno.model.PaperSpacing.DEFAULT,
  /** N5 · Ricerca locale veloce con estratti evidenziati, filtro cartella e trascrizioni separate. */
  val searchDetailed: (suspend (query: String, folderScope: Set<String>?) -> SearchResponse)? = null,
  val searchRevision: Int = 0,
  val onOpenSearchHit: ((SearchJump) -> Unit)? = null,
  /** N5 · Richiesta «Cerca in tutte le note» arrivata dall'editor. */
  val initialSearchQuery: String? = null,
  val initialSearchReading: Boolean = false,
  val onConsumeInitialSearch: (() -> Unit)? = null,
  /** N6 · Scansione documenti dalla cartella aperta e condivisione rapida PDF della nota selezionata. */
  val onScan: ((String) -> Unit)? = null,
  /** Lotto CL · A whole folder of the device, with the ones inside of it. */
  val onImportFolder: ((String) -> Unit)? = null,
  val onShare: ((String) -> Unit)? = null,
  val onShareMany: ((List<String>) -> Unit)? = null,
  val onJoin: ((List<String>) -> Unit)? = null,
  /** Lotto 5 · Apertura della galleria «Modelli di nota» per la cartella corrente. */
  val onNewTemplate: ((String) -> Unit)? = null,
  /** Q7 · Avvio registrazione vocale rapida dalla sezione Registrazioni o dal menu cartella. */
  val onRecord: ((String) -> Unit)? = null,
  /** NUCLEO §5.1 · ID dei documenti di tipo o versione futuri (sola visualizzazione in biblioteca). */
  val unsupported: Set<String> = emptySet(),
  /** Lotto E · Ricerca locale con filtro opzionale sui campi indicizzati. */
  val searchDetailedFiltered: (suspend (
    query: String, folderScope: Set<String>?, fields: Set<SearchFieldKind>?, matchingIds: Set<String>,
  ) -> SearchResponse)? = null,
  /** Lotto E · Scheda «Dettagli nota» (`ESPERIENZA.md:26`). */
  val onDetails: ((String) -> Unit)? = null,
  /** Lotto E · Aggiunta/rimozione tag in lotto su più note selezionate (D54-safe). */
  val onBatchUpdateTags: ((ids: List<String>, add: List<String>, remove: List<String>) -> Unit)? = null,
  /** Lotto E · Rinomina globale di un tag da sidebar (D54-safe), con esito count per aggiornare `activeTag`. */
  val onRenameTag: ((from: String, to: String, onCompleted: (Int) -> Unit) -> Unit)? = null,
  /** Lotto E · Eliminazione globale di un tag da sidebar (D54-safe), con esito count per uscire dalla vista tag. */
  val onDeleteTag: ((tag: String, onCompleted: (Int) -> Unit) -> Unit)? = null,
  /** A new note from «Tutte le note», «Preferiti» or a tag: it is born where that view will show it. */
  val onNewWith: ((pinned: Boolean, tag: String?) -> Unit)? = null,
  /** The order of those views, null for the note which was opened last. */
  val viewSort: NoteSort? = null,
  val viewSortReversed: Boolean = false,
  val onViewSort: ((sort: NoteSort?, reversed: Boolean) -> Unit)? = null,
  val onRename: ((id: String, title: String) -> Unit)? = null,
  val navigation: LibraryNavigation? = null,
  val toolbar: LibraryToolbarTouches? = null,
)

/** The screen and its optional tabs share a controller. During a selection R38
 * reuses the bottom surface for the actions, then gives it back to the tabs. */
@Composable
private fun LibraryPane(modifier: Modifier, content: @Composable BoxScope.() -> Unit) {
  val chrome = rememberFluidChromeController()
  val scrollToTop = remember { FluidScrollToTopBus() }
  ProvideFluidChrome(chrome, bottomInset = LocalFluidBottomInset.current, scrollToTop = scrollToTop) {
    Box(modifier, content = content)
  }
}

@Composable
internal fun LibrarySurface(modifier: Modifier, content: @Composable () -> Unit) {
  Box(modifier.fillMaxSize()) {
    if (LocalFluidGlassModalHostState.current != null) {
      content()
    } else {
      val host = rememberFluidGlassModalHostState()
      val backdrop = rememberGlassBackdrop()
      CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
        Box(Modifier.fillMaxSize().glassBackdropSource(backdrop)) { content() }
        FluidGlassModalHost(state = host, backdrop = backdrop)
      }
    }
  }
}

@Composable
internal fun LibraryBrowser(
  storage: LibraryStorage,
  catalog: NotebookCatalog,
  collection: LibraryNotes,
  onNew: (String, Paper) -> Unit,
  onOpen: (String) -> Unit,
  onImport: (String) -> Unit,
  onExport: (List<String>) -> Unit,
  onCover: (String, Cover?) -> Unit,
  preview: @Composable (String) -> Unit,
  onNewPaged: ((String, Paper) -> Unit)?,
  onManage: ((List<String>, LibraryAction) -> Unit)?,
  search: suspend (String) -> Set<String>,
  onAria: ((List<String>) -> Unit)?,
  onTranscribe: ((List<String>) -> Unit)?,
  extras: LibraryExtras,
) {
  // L'albero intero serve al cestino (le cartelle eliminate); quello mostrato non ha né il cestino né i rami rotti.
  val raw = storage.library
  val library = remember(raw) { raw.forDisplay() }
  val available = remember(collection, library.folders) {
    collection.active.filter { it.folderId == NoteInfo.ROOT || it.folderId in library.folders }
  }
  val withheld = available.size != collection.active.size ||
    library.folders.size != raw.withoutTrash().folders.size
  val current = library.currentId
  val parent = library.folders[current]?.parentId
  val names = rememberFolderNames(library)
  val allNames = rememberFolderNames(raw)
  val focus = LocalFocusManager.current
  val host = LocalFluidGlassModalHostState.current
  var savedView by rememberSaveable { mutableStateOf(LibraryView.Folder) }
  // L5 · I nomi dei tag non finiscono in savedInstanceState (come NotebookTags.kt:94).
  val navigation = extras.navigation ?: remember { LibraryNavigation() }
  var activeTag by navigation.activeTag
  // Preferiti e cestino cambiano le note: chi non passa le azioni ha solo le viste di lettura.
  val view = when {
    onManage == null && (savedView == LibraryView.Favorites || savedView == LibraryView.Trash) -> LibraryView.Folder
    savedView == LibraryView.Tag && activeTag == null -> LibraryView.Folder
    else -> savedView
  }
  var typeKey by rememberSaveable { mutableStateOf<String?>(null) }
  val classifiedForTypes = remember(available, collection, raw) { available + collection.trashedClassified(raw) }
  val effectiveTypes = remember(extras.types, classifiedForTypes) {
    DocumentTypes.withPresent(extras.types, classifiedForTypes)
  }
  val type = DocumentTypes.pick(effectiveTypes, typeKey)
  var localLayout by rememberSaveable { mutableStateOf(extras.layout) }
  val effectiveLayout = if (extras.onLayout != null) extras.layout else localLayout
  var localCollapsed by remember { mutableStateOf(extras.collapsedFolders) }
  val effectiveCollapsed = if (extras.onToggleCollapse != null) extras.collapsedFolders else localCollapsed
  var query by rememberSaveable { mutableStateOf("") }
  var tooLong by remember { mutableStateOf(false) }
  fun changeQuery(text: String) {
    tooLong = text.length > SearchText.MAX_QUERY_LENGTH
    if (!tooLong) query = text
  }
  var searching by rememberSaveable { mutableStateOf(false) }
  var searchFromReading by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(searching, query.isBlank()) {
    if (!searching && query.isBlank()) searchFromReading = false
  }
  LaunchedEffect(searching) { if (!searching) tooLong = false }
  var searchScope by rememberSaveable { mutableStateOf(LibrarySearchScope.ALL) }
  var searchFilters by rememberSaveable(stateSaver = navigation.filters) { mutableStateOf(LibrarySearchFilters()) }
  LaunchedEffect(query.isBlank(), view) {
    if (query.isBlank() || view != LibraryView.Folder) searchScope = LibrarySearchScope.ALL
    if (query.isBlank()) searchFilters = LibrarySearchFilters()
  }
  var sheet by rememberSaveable { mutableStateOf<LibrarySheet?>(null) }
  var sorting by rememberSaveable { mutableStateOf(false) }
  var coverId by rememberSaveable { mutableStateOf<String?>(null) }
  var deleting by rememberSaveable { mutableStateOf<String?>(null) }
  var restoring by rememberSaveable { mutableStateOf<String?>(null) }
  var emptying by rememberSaveable { mutableStateOf(false) }
  var folderTarget by rememberSaveable { mutableStateOf<String?>(null) }
  var folderMenuId by rememberSaveable { mutableStateOf<String?>(null) }
  var batchTagIds by remember { mutableStateOf<List<String>>(emptyList()) }
  var renamingTag by remember { mutableStateOf<String?>(null) }
  var deletingTag by remember { mutableStateOf<String?>(null) }
  val detailedEnabled = extras.searchDetailedFiltered != null || extras.searchDetailed != null
  // H12 · Usa `library` (albero mostrato senza cestino/orfani) e include `current` così anche ROOT trova le sue note.
  val folderScopeIds = remember(searchScope, library, current, view) {
    if (view == LibraryView.Folder && searchScope == LibrarySearchScope.CURRENT_FOLDER) {
      library.subtree(current) + current
    } else null
  }
  // H13 · Conserva i risultati precedenti durante la digitazione e applica un breve debounce evitando sfarfallii e scansioni per tasto.
  var answer by remember(detailedEnabled) { mutableStateOf(LibraryAnswer()) }
  val activeSearchFields = searchFilters.searchFields()
  val searchNow = if (searchFilters.date == SearchDateFilter.ANY) 0L else (extras.now() / 60_000L) * 60_000L
  // Restrict candidates before ranking and the 200-result limit in each section.
  val matchingIds = remember(available, type, searchFilters, catalog.durations, searchNow, query.isNotBlank(),
    folderScopeIds, extras.unsupported) {
    if (query.isBlank()) emptySet() else available.asSequence().filter { note ->
      !note.locked && type.accepts(note) && note.id !in extras.unsupported && DocumentKind.isSupported(note.kind) &&
        (folderScopeIds == null || note.folderId in folderScopeIds) &&
        searchFilters.matchesNote(note, catalog.durations[note.id] != null, searchNow)
    }.mapTo(hashSetOf()) { it.id }
  }
  // Invalidate batch actions immediately, even before the next coroutine starts.
  val request = remember(query.trim(), folderScopeIds, activeSearchFields, extras.searchRevision, available,
    matchingIds, detailedEnabled) { Any() }
  LaunchedEffect(request) {
    val runnerFiltered = extras.searchDetailedFiltered
    val runner = extras.searchDetailed
    if (runnerFiltered == null && runner == null) return@LaunchedEffect
    val term = query.trim()
    if (term.isEmpty()) {
      answer = LibraryAnswer()
      return@LaunchedEffect
    }
    if (answer.term.isNotEmpty() && answer.term != term) kotlinx.coroutines.delay(90L)
    val outcome = try {
      val response = if (runnerFiltered != null) runnerFiltered(term, folderScopeIds, activeSearchFields, matchingIds)
      else runner!!(term, folderScopeIds)
      LibraryAnswer(request, term, response)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      LibraryAnswer(request, term, SearchResponse(incomplete = true), failed = true)
    }
    kotlinx.coroutines.currentCoroutineContext().ensureActive()
    answer = outcome
  }
  val results = if (detailedEnabled) {
    LibrarySearch(pending = query.isNotBlank() && answer.request !== request, failed = answer.failed)
  } else {
    rememberLibrarySearch(query, available, search)
  }
  val noteById = remember(available) { available.associateBy { it.id } }
  val filtered = query.isNotBlank()
  val detailedResponse = answer.response
  val partialSearch = filtered && detailedEnabled && !results.pending && !results.failed && detailedResponse.incomplete
  val detailedNoteHits = remember(detailedResponse.noteHits, matchingIds, activeSearchFields) {
    detailedResponse.noteHits.filter { it.noteId in matchingIds && (activeSearchFields == null || it.field in activeSearchFields) }
  }
  val detailedTranscriptHits = remember(detailedResponse.transcriptHits, matchingIds, activeSearchFields) {
    detailedResponse.transcriptHits.filter { it.noteId in matchingIds && (activeSearchFields == null || it.field in activeSearchFields) }
  }
  val displayedTerm = answer.term
  val inFolder = !filtered && view == LibraryView.Folder
  val inTrash = !filtered && view == LibraryView.Trash
  val folderSort = library.sort(current)
  val folderSortReversed = library.isSortReversed(current)
  val pinnedFirst = library.pinnedFirst
  val locale = fluidFormatLocale()
  val children = remember(library.folders, names, current, inFolder) {
    if (!inFolder) emptyList() else library.folders.keys.filter { library.folders.getValue(it).parentId == current }
      .sortedBy { names.getValue(it).lowercase() }
  }
  val canMove = parent != null && (parent != NoteInfo.ROOT ||
    library.folders.any { (id, folder) -> id != current && folder.parentId == NoteInfo.ROOT })
  val counts = remember(collection, library.folders) { collection.counts(library) }
  val drawerTags = remember(raw, collection, type) { collection.tags(raw, type) }
  val shownTag = activeTag?.let { tag ->
    drawerTags.firstOrNull { canonicalTagKey(it.first) == canonicalTagKey(tag) }?.first
  }
  // Selection uses exactly the two lists on screen. The simple title fallback belongs only to the plain grid.
  val hitIds = remember(detailedNoteHits, detailedTranscriptHits) {
    detailedNoteHits.mapTo(hashSetOf()) { it.noteId }.apply {
      detailedTranscriptHits.mapTo(this) { it.noteId }
    }
  }
  val notes = if (filtered && detailedEnabled) {
    remember(available, hitIds, folderScopeIds, extras.unsupported, results.pending) {
      if (results.pending) emptyList() else selectedSearchScope(available, hitIds, folderScopeIds, extras.unsupported)
    }
  } else remember(raw, collection, view, query, results.matches, folderScopeIds, extras.recordings, type, activeTag, extras.unsupported) {
    val base = collection.visible(raw, view, query, results.matches, extras.recordings, type, activeTag, extras.unsupported)
    if (query.isNotBlank() && folderScopeIds != null) base.filter { it.folderId in folderScopeIds } else base
  }
  val trashedFolders = remember(raw, collection, inTrash) {
    if (inTrash && onManage != null) collection.trashedFolders(raw) else emptyList()
  }
  val totals = remember(raw, collection, extras.recordings, type) {
    listOf(LibraryView.All, LibraryView.Favorites, LibraryView.Recordings, LibraryView.Trash).associateWith {
      collection.visible(raw, it, recordings = extras.recordings, type = type).size
    }
  }
  val calendar = rememberLibraryCalendar()
  // D55 / N3 / Lotto E · Nella cartella mesi di creazione (o modifica/titolo), con direzione invertibile e Preferiti in cima.
  val sections = remember(notes, view, extras.opened, calendar.zone, filtered, folderSort, folderSortReversed, pinnedFirst, locale,
    extras.viewSort, extras.viewSortReversed) {
    librarySections(view, notes, extras.opened, calendar.zone, filtered, folderSort, locale, folderSortReversed, pinnedFirst,
      extras.viewSort, extras.viewSortReversed)
  }
  val coverNote = remember(coverId, notes) {
    coverId?.let { id -> notes.firstOrNull { it.id == id && it.trashedAt == null } }
  }
  LaunchedEffect(coverNote, coverId, results.pending, available) {
    val id = coverId ?: return@LaunchedEffect
    if (coverNote == null && (!results.pending || available.none { it.id == id })) coverId = null
  }
  val ids = remember(notes) { notes.map { it.id } }
  val choice = rememberSelection()
  val selecting = choice.active
  val richSearch = filtered && detailedEnabled && !selecting
  val chosen = if (selecting) notes.filter { it.id in choice } else emptyList()
  // Open menus can outlive a catalogue refresh. Reject the whole command, including
  // when the incompatible note has already disappeared from the new search results.
  val unsupported = remember(catalog.notes, catalog.unsupported, extras.unsupported) {
    buildSet {
      addAll(catalog.unsupported)
      addAll(extras.unsupported)
      catalog.notes.forEach { if (!DocumentKind.isSupported(it.kind)) add(it.id) }
    }
  }
  val atSelectionStart = remember(selecting) { unsupported }
  val incompatible = selecting && unsupported.any { it in choice }
  val changedFormat = incompatible && unsupported.any { it in choice && it !in atSelectionStart }
  val currentSelection by rememberUpdatedState(if (incompatible) emptyList() else chosen)
  // Il menu può restare aperto durante un aggiornamento. Il pannello verificherà l'audio, anche senza durata.
  val transcribe by rememberUpdatedState(onTranscribe.takeIf {
    !inTrash && !storage.readFailed && catalog.unreadable == 0 && !catalog.transcriptionUnavailable
  })
  val folderNotes by rememberUpdatedState(if (inFolder && !searching && !selecting) notes else emptyList())
  val currentCover by rememberUpdatedState(coverNote)
  LaunchedEffect(selecting, ids, results.pending, available, incompatible, changedFormat) {
    if ((incompatible || chosen.isEmpty() && !results.pending) && sheet == LibrarySheet.MoveNotes) sheet = null
    if (incompatible) {
      batchTagIds = emptyList()
      coverId = null
      if (changedFormat) choice.exit()
      return@LaunchedEffect
    }
    if (!selecting) return@LaunchedEffect
    val valid = if (results.pending) available.map { it.id } else ids
    val retained = choice.idsIn(valid)
    if (valid.isEmpty() || (retained.isEmpty() && choice.hasSelection)) choice.exit()
    else if (choice.hasSelection && (choice.countIn(valid.size) != retained.size ||
      retained.size == valid.size)) choice.selectAll(retained)
  }
  val selectLabel = rememberSelectionLabels().select
  val rootTitle = stringResource(R.string.qlibrary_root)
  val newLabel = stringResource(R.string.qlibrary_new_note)
  val pagedLabel = stringResource(R.string.qlibrary_new_paged)
  val templateLabel = stringResource(R.string.qlotto5_new_from_template)
  val recordQuickLabel = stringResource(R.string.qlottoc_record_quick)
  val recordVoiceActionLabel = stringResource(R.string.qlottoc_record_voice_action)
  val allLabel = stringResource(R.string.qnav_all)
  val favoritesLabel = stringResource(R.string.qlibrary_favorites)
  val recordingsLabel = stringResource(R.string.qnav_recordings)
  val trashLabel = stringResource(R.string.qlibrary_trash)
  val importFolderLabel = stringResource(R.string.qlottocl_import_folder)
  val folderLabel = stringResource(R.string.qlibrary_new_folder)
  val renameLabel = stringResource(R.string.qlibrary_rename)
  val moveLabel = stringResource(R.string.qlibrary_move)
  val deleteFolderLabel = stringResource(R.string.qnav_delete_folder)
  val importLabel = stringResource(R.string.qlibrary_import)
  val scanLabel = stringResource(R.string.qn6_scan_document)
  val transcribeLabel = stringResource(R.string.qn_transcribe_all)
  val ariaLabel = stringResource(R.string.qn_aria_open)
  val moreLabel = stringResource(R.string.qlibrary_more)
  val paperLabel = stringResource(R.string.qlibrary_paper)
  val sortLabel = stringResource(R.string.qnav_sort)
  val viewToggleLabel = stringResource(
    if (effectiveLayout == LibraryLayout.GRID) R.string.qnav_view_list else R.string.qnav_view_grid,
  )
  val drawerLabel = stringResource(R.string.qnav_open_drawer)
  val emptyTrashLabel = stringResource(R.string.qnav_empty_trash)
  val prompt = stringResource(R.string.qlibrary_search)
  val writes = type.creates
  val folderPaper = library.paper(current, extras.defaultPaper)
  val shownEverywhere = !filtered && (view == LibraryView.All || view == LibraryView.Favorites || view == LibraryView.Tag)
  val newWith = extras.onNewWith?.takeIf { writes && shownEverywhere && (view != LibraryView.Tag || shownTag != null) }
  val create = {
    if (newWith != null) newWith(view == LibraryView.Favorites, shownTag.takeIf { view == LibraryView.Tag }) else onNew(current, folderPaper)
  }
  val sortable = if (inFolder) !storage.readFailed else shownEverywhere && extras.onViewSort != null
  var renamingNote by remember { mutableStateOf<String?>(null) }

  // L1 · Anche all'avvio a freddo su una cartella annidata, gli antenati nel cassetto si espandono.
  LaunchedEffect(current, library.folders) {
    val ancestors = runCatching { library.pathTo(current).dropLast(1) }.getOrDefault(emptyList())
    if (ancestors.isNotEmpty()) {
      if (extras.onExpandAncestors != null) extras.onExpandAncestors.invoke(ancestors)
      else localCollapsed = localCollapsed - ancestors.toSet()
    }
  }

  val input = LocalInputModeManager.current
  var focusSelection by remember { mutableStateOf(false) }

  fun startSelection(id: String?) {
    focusSelection = id == null && input.inputMode == InputMode.Keyboard
    focus.clearFocus()
    searching = false
    choice.start(id)
  }

  fun selectMonth(group: List<NoteInfo>, checked: Boolean) {
    if (searching) {
      focus.clearFocus()
      searching = false
    }
    val selected = choice.idsIn(ids)
    val monthIds = group.mapTo(hashSetOf()) { it.id }
    choice.selectAll(if (checked) selected + monthIds else selected - monthIds)
  }

  fun toggleNote(id: String) {
    // Rebuild one frozen set rather than materialising an entire month one key at a time.
    if (choice.engineState.isAllExcept || choice.countIn(ids.size) + 1 >= ids.size) {
      val actual = choice.idsIn(ids)
      choice.selectAll(if (id in actual) actual - id else actual + id)
    } else choice.toggle(id)
  }

  fun browse(next: LibraryView) {
    choice.exit()
    query = ""
    searching = false
    focus.clearFocus()
    if (next != LibraryView.Tag) activeTag = null
    savedView = next
  }

  fun browseTag(tag: String) {
    activeTag = tag
    browse(LibraryView.Tag)
  }

  fun toggleCollapse(id: String) {
    if (extras.onToggleCollapse != null) extras.onToggleCollapse.invoke(id)
    else localCollapsed = if (id in localCollapsed) localCollapsed - id else localCollapsed + id
  }

  fun setLayout(next: LibraryLayout) {
    if (extras.onLayout != null) extras.onLayout.invoke(next) else localLayout = next
  }

  fun visit(id: String) {
    browse(LibraryView.Folder)
    val ancestors = runCatching { library.pathTo(id).dropLast(1) }.getOrDefault(emptyList())
    if (ancestors.isNotEmpty()) {
      if (extras.onExpandAncestors != null) extras.onExpandAncestors.invoke(ancestors)
      else localCollapsed = localCollapsed - ancestors.toSet()
    }
    storage.update { it.visit(id) }
  }

  fun changePaper(id: String) {
    if (id != NoteInfo.ROOT && id !in library.folders) return
    folderTarget = id
    sheet = LibrarySheet.Paper
  }

  fun command(id: String, command: FolderCommand) {
    if (id !in library.folders) return
    when (command) {
      FolderCommand.Rename, FolderCommand.Move -> {
        folderTarget = id
        sheet = if (command == FolderCommand.Move) LibrarySheet.Move else LibrarySheet.Edit
      }
      FolderCommand.Delete -> deleting = id
    }
  }

  fun withSelection(trashed: Boolean, perform: (List<String>) -> Unit) {
    val selected = currentSelection.filter {
      it.id in choice && (it.trashedAt != null) == trashed
    }.map { it.id }
    if (selected.isEmpty()) return
    choice.exit()
    perform(selected)
  }

  fun manage(action: LibraryAction) {
    if (onManage == null) return
    withSelection(action == LibraryAction.Restore || action == LibraryAction.Purge) { onManage(it, action) }
  }

  fun transcribeFolder() {
    // L3 · Esclude le note bloccate D54 così una sola nota protetta non blocca la trascrizione della cartella intera.
    val active = folderNotes.mapNotNull {
      if (it.folderId == current && !it.locked && it.id !in extras.unsupported && DocumentKind.isSupported(it.kind)) it.id else null
    }
    if (active.isNotEmpty()) transcribe?.invoke(active)
  }

  val rootName = stringResource(R.string.qlibrary_root)
  // «Trimestre 1» is in more than one subject.
  val folderNames = remember(library) { library.folderPaths() }
  val selectionToolbar = if (!selecting) null else librarySelectionToolbar(
    choice, ids, chosen, inTrash,
    folderName = { id -> folderNames[id]?.takeIf { it.isNotBlank() } ?: rootName },
    canMove = !storage.readFailed && library.folders.isNotEmpty(),
    onMove = { sheet = LibrarySheet.MoveNotes },
    onCover = { id -> if (currentSelection.singleOrNull()?.id == id) coverId = id },
    onExport = { withSelection(false, onExport) },
    onTranscribe = if (transcribe == null || chosen.isEmpty()) null else ({
      transcribe?.let { withSelection(false, it) }
    }),
    onAria = onAria?.let { ask -> { withSelection(false, ask) } },
    onManage = if (onManage == null) null else ::manage,
    onShareMany = extras.onShareMany?.let { share -> { picked -> choice.exit(); share(picked) } },
    onJoin = extras.onJoin?.takeIf { writes }?.let { join -> { picked -> choice.exit(); join(picked) } },
    onShare = extras.onShare?.let { share ->
      { id ->
        val selected = currentSelection.singleOrNull()
        if (selected?.id == id && !selected.locked) {
          choice.exit()
          share(id)
        }
      }
    },
    unsupportedIds = unsupported,
    onBatchTags = if (extras.onBatchUpdateTags != null && chosen.any { !it.locked }) ({
      batchTagIds = currentSelection.filter { !it.locked }.map { it.id }
    }) else null,
    onDetails = extras.onDetails?.let { openDetails ->
      { id ->
        if (currentSelection.singleOrNull()?.id == id) {
          choice.exit()
          openDetails(id)
        }
      }
    },
    onRename = if (extras.onRename != null) ({ renamingNote = it }) else null,
  )

  // Indietro (ESPERIENZA §1, D55): il cassetto si chiude da sé; poi ricerca, vista, cartella sopra; dalla radice esce.
  val goBack: (() -> Unit)? = when {
    selecting -> null
    filtered || searching -> ({
      query = ""
      searching = false
      focus.clearFocus()
    })
    !inFolder -> ({ browse(LibraryView.Folder) })
    parent != null -> ({ visit(parent) })
    else -> null
  }
  FluidBackHandler(enabled = goBack != null && sheet == null && coverId == null) { goBack?.invoke() }

  val drawer = rememberFluidDrawerState()
  LaunchedEffect(extras.initialSearchQuery) {
    val incoming = extras.initialSearchQuery ?: return@LaunchedEffect
    folderMenuId = null
    folderTarget = null
    batchTagIds = emptyList()
    renamingTag = null
    deletingTag = null
    drawer.snapTo(false)
    if (savedView == LibraryView.Trash) savedView = LibraryView.Folder
    choice.exit()
    sheet = null
    sorting = false
    coverId = null
    deleting = null
    restoring = null
    emptying = false
    searchFromReading = extras.initialSearchReading
    changeQuery(incoming)
    searching = true
    searchScope = LibrarySearchScope.ALL
    searchFilters = LibrarySearchFilters()
    // From the widget one looks among the notes, not in a kind of document which has none yet.
    if (!type.creates) typeKey = null
    extras.onConsumeInitialSearch?.invoke()
  }
  val pageBackdrop = rememberGlassBackdrop()
  val sideBackdrop = rememberGlassBackdrop()
  val pillScroll = rememberFluidFloatingTabBarScrollConnection()
  val pill = effectiveTypes.size > 1
  val metrics = rememberFluidScreenMetrics()
  val folderState = key(current) { rememberLazyListState() }
  val collectionState = key(view) { rememberLazyListState() }
  val searchState = rememberLazyListState()
  val places = LibraryPlaces(
    view = view, current = current, filtered = filtered, library = library, names = names, counts = counts,
    all = totals.getValue(LibraryView.All),
    favorites = if (onManage == null) null else totals.getValue(LibraryView.Favorites),
    recordings = totals.getValue(LibraryView.Recordings),
    trash = if (onManage == null) null else totals.getValue(LibraryView.Trash),
    canEditFolders = !storage.readFailed,
    tags = drawerTags,
    activeTag = shownTag,
    collapsed = effectiveCollapsed,
  )
  BoxWithConstraints(Modifier.fillMaxSize()) {
    // Sul tablet in orizzontale il cassetto è una barra laterale fissa (D55); la nota aperta la copre comunque (D50).
    val sizes = FluidPaneSizes()
    val wide = fluidPaneLayout(maxWidth, sizes, hasSide = true).showSide
    LaunchedEffect(wide) { if (wide) drawer.snapTo(false) }
    val paneWidth = if (wide) maxWidth - sizes.side else maxWidth
    val width = if (metrics.contentWidth.isSpecified) metrics.contentWidth
    else (paneWidth - FluidScreenDefaults.HorizontalPadding * 2).coerceAtMost(FluidColumnsDefaults.WideContentMaxWidth)
    val columns = fluidGridColumns(width / LocalDensity.current.fontScale.coerceAtLeast(1f), spacing = FluidColumnsDefaults.GridSpacing)
    val go: (() -> Unit) -> Unit = { action ->
      if (!wide) drawer.close()
      action()
    }
    val placesContent: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
      libraryPlaces(
        places = places,
        go = go,
        onView = ::browse,
        onFolder = ::visit,
        onCommand = ::command,
        onNewFolder = if (storage.readFailed) null else ({ sheet = LibrarySheet.Create }),
        onImport = if (writes) ({ onImport(current) }) else null,
        onTag = ::browseTag,
        onToggleCollapse = ::toggleCollapse,
        onTagCommand = if (extras.onRenameTag != null || extras.onDeleteTag != null) ({ tag, cmd ->
          when (cmd) {
            TagCommand.Rename -> if (extras.onRenameTag != null) renamingTag = tag
            TagCommand.Delete -> if (extras.onDeleteTag != null) deletingTag = tag
          }
        }) else null,
      )
    }
    val settingsFooter: (@Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit)? =
      extras.onSettings?.let { open -> { LibrarySettingsRow(go, open) } }
    Box(Modifier.matchParentSize().background(MaterialTheme.colorScheme.background).glassBackdropSource(sideBackdrop))
    Row(Modifier.fillMaxSize()) {
      if (wide) {
        FluidSidebar(
          backdrop = sideBackdrop,
          modifier = Modifier.width(sizes.side),
          header = { LibraryDrawerTitle() },
          footer = settingsFooter,
          content = placesContent,
        )
      }
      LibraryPane(
        Modifier.weight(1f).fillMaxHeight().fluidDrawerObscured(drawer)
          .then(if (pill) Modifier.nestedScroll(pillScroll) else Modifier),
      ) {
        Box(Modifier.fillMaxSize().glassBackdropSource(pageBackdrop)) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val reduced = LocalFluidMotionPolicy.current.reducedMotion
    LaunchedEffect(selecting, focusSelection) {
      if (selecting && focusSelection) {
        // With the page host the new toolbar joins focus traversal only on arrival.
        // On wide RTL layouts the sidebar would otherwise be the last focus group.
        if (reduced) withFrameNanos { } else awaitLibraryBar()
        if (input.inputMode == InputMode.Keyboard && host?.isPresenting != true) {
          focus.moveFocus(if (rtl && wide) FocusDirection.Left else FocusDirection.Previous)
        }
      }
      focusSelection = false
    }
    val row = when {
      selecting -> LibraryBar.Selection
      inTrash -> LibraryBar.Trash
      searching -> LibraryBar.Typing
      filtered -> LibraryBar.Results
      inFolder && writes || newWith != null -> LibraryBar.Create
      view == LibraryView.Recordings && writes -> LibraryBar.Recordings
      else -> LibraryBar.Browse
    }
    val keyAction: (KeyEvent) -> Boolean = keyboard@{ event ->
      if (event.type != KeyEventType.KeyDown || host?.isPresenting == true) return@keyboard false
      if (focusSelection) focusSelection = false
      val shortcut = (event.isCtrlPressed || event.isMetaPressed) && !event.isAltPressed
      when {
        event.key == Key.Escape && selecting -> choice.exit()
        event.key == Key.Escape && goBack != null -> goBack()
        shortcut && event.key == Key.F && !selecting && !inTrash -> searching = true
        shortcut && event.key == Key.A && !searching && ids.isNotEmpty() -> choice.selectAll(ids)
        else -> return@keyboard false
      }
      true
    }
    val selectionKey = keyAction.takeIf {
      selecting && sheet == null && coverId == null && folderMenuId == null && batchTagIds.isEmpty()
    }
    val resumeScope = remember(notes, noteById, inFolder) { if (inFolder) notes.associateBy { it.id } else noteById }
    val backupReminder = extras.backupReminder?.takeIf {
      writes && !selecting && !filtered && !searching && (view == LibraryView.All || (inFolder && parent == null))
    }?.invoke(available)
    val resume = extras.resume?.takeIf { writes && !selecting && !filtered && (inFolder || view == LibraryView.Recordings || view == LibraryView.All) }?.invoke(resumeScope)
    FluidScreen(
      title = when {
        filtered -> stringResource(R.string.qlibrary_results)
        inFolder -> names[current] ?: rootTitle
        inTrash -> trashLabel
        view == LibraryView.All -> allLabel
        view == LibraryView.Recordings -> recordingsLabel
        view == LibraryView.Tag -> shownTag.orEmpty().ifBlank { stringResource(R.string.qnav_tags) }
        else -> favoritesLabel
      },
      listState = when {
        filtered -> searchState
        inFolder -> folderState
        else -> collectionState
      },
      modifier = Modifier.libraryToolbarTouches(row, goBack != null, extras.toolbar, selectionKey).onPreviewKeyEvent(keyAction),
      onBack = goBack,
      ambient = FluidAmbient(tone = FluidHeroTone.PrimaryToSecondary),
      metrics = metrics,
      contentMaxWidth = FluidColumnsDefaults.WideContentMaxWidth,
      extraBottomPadding = if (pill) FluidFloatingTabBarDefaults.ContentInset else 0.dp,
      // Keep navigation and selection in the same R38 toolbar while the lens travels.
      search = FluidSearchSpec(
        query = query,
        showsAtRest = !selecting && !inTrash,
        onQueryChange = {
          changeQuery(it)
          searchState.requestScrollToItem(0)
        },
        active = searching,
        onActiveChange = { searching = it },
        placement = FluidSearchPlacement.TopBar,
        behavior = FluidSearchBehavior.CollapseToButton,
        prompt = prompt,
        onCloseClick = { changeQuery("") },
      ),
      toolbar = {
        if (selectionToolbar != null) {
          selectionToolbar()
        } else {
          if (!wide) {
            // Il ☰ è l'unica strada per le viste e le cartelle sul telefono: non finisce mai in «Altro».
            button("drawer", FluidIcons.Menu, drawerLabel, placement = FluidToolbarPlacement.Leading,
              priority = FluidToolbarPriority.High, onClick = {
              focus.clearFocus()
              searching = false
              drawer.open()
            })
          }
          if (!inTrash && onAria != null) {
            // La barra ha al massimo tre gruppi di vetro: col ☰ Aria gli sta accanto, nello stesso vetro, e resta a un
            // tocco (D16). Con la barra laterale torna a destra.
            button("aria", FluidIcons.AutoAwesome, ariaLabel,
              placement = if (wide) FluidToolbarPlacement.Automatic else FluidToolbarPlacement.Leading,
              onClick = {
                focus.clearFocus()
                onAria(emptyList())
              })
          }
          if (inTrash && extras.onEmptyTrash != null) {
            button("empty-trash", FluidIcons.DeleteForever, emptyTrashLabel, role = FluidButtonRole.Destructive,
              enabled = notes.isNotEmpty() || trashedFolders.isNotEmpty(), onClick = { emptying = true })
          }
          if (inFolder && writes || newWith != null) primary("new", FluidIcons.Edit, newLabel, onClick = create)
          if (!filtered && view == LibraryView.Recordings && writes && extras.onRecord != null) {
            primary("record-quick", FluidIcons.Mic, recordQuickLabel, onClick = { extras.onRecord.invoke(NoteInfo.ROOT) })
          }
          overflow(label = moreLabel) {
            if (notes.isNotEmpty()) {
              button("select", FluidIcons.CheckCircle, selectLabel, onClick = { startSelection(null) })
            }
            if (sortable) {
              button("sort", FluidIcons.FilterList, sortLabel, onClick = { sorting = true })
            }
            button(
              "layout",
              if (effectiveLayout == LibraryLayout.GRID) FluidIcons.FormatListBulleted else FluidIcons.GridView,
              viewToggleLabel,
              onClick = {
                setLayout(if (effectiveLayout == LibraryLayout.GRID) LibraryLayout.LIST else LibraryLayout.GRID)
              },
            )
            if (inFolder) {
              // Con il ☰ in testa la nuova cartella sta qui e nel cassetto: Aria resta a un tocco (D16).
              if (!storage.readFailed) {
                button("folder", FluidIcons.Folder, folderLabel, onClick = { sheet = LibrarySheet.Create })
              }
              if (onNewPaged != null && writes) {
                button("new-paged", FluidIcons.Description, pagedLabel, onClick = { onNewPaged(current, folderPaper) })
              }
              if (extras.onNewTemplate != null && writes) {
                button("new-template", FluidIcons.GridView, templateLabel, onClick = { extras.onNewTemplate.invoke(current) })
              }
              if (extras.onRecord != null && writes) {
                button("record-voice", FluidIcons.Mic, recordVoiceActionLabel, onClick = { extras.onRecord.invoke(current) })
              }
              if (extras.onScan != null && writes) {
                button("scan", FluidIcons.DocumentScanner, scanLabel, onClick = { extras.onScan.invoke(current) })
              }
              if (writes) button("import", FluidIcons.Download, importLabel, onClick = { onImport(current) })
              if (extras.onImportFolder != null && writes && !storage.readFailed) {
                button("import-folder", FluidIcons.Folder, importFolderLabel, onClick = { extras.onImportFolder.invoke(current) })
              }
              if (transcribe != null && folderNotes.any {
                  it.folderId == current && !it.locked && it.id !in extras.unsupported && DocumentKind.isSupported(it.kind)
                }) {
                button("transcribe", FluidIcons.GraphicEq, transcribeLabel, onClick = ::transcribeFolder)
              }
              if (!storage.readFailed) {
                button("paper", FluidIcons.Description, paperLabel, onClick = { changePaper(current) })
                if (parent != null) {
                  button("rename", FluidIcons.Edit, renameLabel, onClick = { command(current, FolderCommand.Rename) })
                  if (canMove) {
                    button("move", FluidIcons.DriveFileMove, moveLabel, onClick = { command(current, FolderCommand.Move) })
                  }
                  if (extras.onDeleteFolder != null) {
                    button("delete-folder", FluidIcons.Delete, deleteFolderLabel, role = FluidButtonRole.Destructive,
                      onClick = { deleting = current })
                  }
                }
              }
            }
          }
        }
      },
    ) {
      if (inFolder && parent != null) {
        item("path") { LibraryBreadcrumb(library.lastPath, names, !selecting, ::visit) }
      }
      if (storage.readFailed || storage.writeFailed) {
        item("storage-error") {
          FluidInlineMessage(
            message = stringResource(if (storage.readFailed) R.string.qlibrary_read_error else R.string.qlibrary_write_error),
            tone = FluidTone.Warning,
            action = stringResource(R.string.qlibrary_retry),
            onClick = storage.retry,
          )
        }
      }
      if (withheld) item("folder-pending") {
        FluidInlineMessage(message = stringResource(R.string.qlibrary_unclassified), tone = FluidTone.Warning)
      }
      if (catalog.unreadable > 0) {
        item("catalog-error") {
          FluidInlineMessage(
            message = pluralStringResource(R.plurals.qlibrary_unreadable, catalog.unreadable, catalog.unreadable),
            tone = FluidTone.Warning,
          )
        }
      }
      if (searching && tooLong) {
        item("query-too-long") {
          FluidInlineMessage(message = stringResource(R.string.qlibrary_search_too_long), tone = FluidTone.Warning)
        }
      }
      if (results.failed || partialSearch) {
        item("search-error") {
          val message = if (partialSearch) stringResource(R.string.qlibrary_partial_search)
            else stringResource(R.string.qlibrary_search_error)
          FluidInlineMessage(message = message, tone = FluidTone.Warning)
        }
      }
      if (inTrash) {
        item("trash-rule") { FluidInlineMessage(message = stringResource(R.string.qnav_trash_rule)) }
      }
      if (resume != null) item("resume") {
        FluidListGroup {
          FluidListRow(
            title = stringResource(R.string.qlottocw_resume_listening, elapsedLabel(resume.heardMs)), subtitle = resume.title, subtitleMaxLines = 1,
            leading = { Icon(FluidIcons.PlayArrow, null) }, onClick = resume.go, modifier = Modifier.testTag("qlib:resume"),
          )
        }
      }
      if (backupReminder != null) item("backup-reminder") {
        val notNow = stringResource(R.string.qlottodq_backup_not_now)
        FluidListGroup {
          FluidListRow(
            title = backupReminder.title,
            subtitle = backupReminder.subtitle,
            leading = { Icon(FluidIcons.Archive, null) },
            onClick = backupReminder.open,
            modifier = Modifier.testTag("qlib:backup-reminder"),
          )
          FluidListDivider()
          // On a row of its own: with large text a button at the side leaves no room for the words.
          FluidListRow(title = notNow, subtitle = stringResource(R.string.qlottodq_backup_later), disclosure = false, onClick = backupReminder.snooze, modifier = Modifier.testTag("qlib:backup-snooze"))
        }
      }
      if (children.isNotEmpty()) {
        item("folders") { FluidSectionHeader(stringResource(R.string.qlibrary_folders)) }
        fluidGridItems(children, columns, key = { "folder-$it" }) { id ->
          LibraryFolderTile(
            name = names.getValue(id),
            folder = library.folders.getValue(id),
            count = counts[id] ?: 0,
            enabled = !selecting,
            onClick = { visit(id) },
            onLongClick = if (storage.readFailed) null else ({ folderMenuId = id }),
          )
        }
      }
      if (trashedFolders.isNotEmpty()) {
        item("trashed-folders") { FluidSectionHeader(stringResource(R.string.qnav_deleted_folders)) }
        fluidGridItems(trashedFolders, columns, key = { "trashed-${it.first}" }) { (id, count) ->
          LibraryFolderTile(
            name = allNames.getValue(id),
            folder = raw.folders.getValue(id),
            count = count,
            enabled = !selecting,
            onClick = { restoring = id },
          )
        }
      }
      if (richSearch) {
        item("search-scope") {
          val canScopeFolder = view == LibraryView.Folder && library.folders.isNotEmpty()
          LibrarySearchScopeBar(
            scope = if (canScopeFolder) searchScope else LibrarySearchScope.ALL,
            onScope = { next ->
              if (canScopeFolder) searchScope = next
            },
            showFolderScope = canScopeFolder,
            filters = searchFilters,
            availableTags = drawerTags.map { it.first },
            onFilters = { searchFilters = it },
          )
        }
        if (detailedNoteHits.isNotEmpty()) {
          if (detailedTranscriptHits.isNotEmpty()) {
            item("search-notes-header") {
              FluidSectionHeader(stringResource(R.string.qsearch_section_notes))
            }
          }
          items(detailedNoteHits.size, key = { "hit-note-${detailedNoteHits[it].noteId}-${detailedNoteHits[it].pageId ?: it}" }) { index ->
            val hit = detailedNoteHits[index]
            val note = noteById[hit.noteId] ?: return@items
            LibrarySearchHitRow(
              hit = hit,
              note = note,
              location = names[note.folderId] ?: rootTitle,
              durationMs = catalog.durations[note.id],
              onClick = {
                val jump = SearchJump.fromHit(hit, displayedTerm, searchFromReading)
                if (extras.onOpenSearchHit != null) extras.onOpenSearchHit.invoke(jump) else onOpen(note.id)
              },
            )
          }
        }
        if (detailedTranscriptHits.isNotEmpty()) {
          item("search-transcripts-header") {
            FluidSectionHeader(stringResource(R.string.qsearch_section_transcripts))
          }
          items(detailedTranscriptHits.size, key = { "hit-voice-${detailedTranscriptHits[it].noteId}-${detailedTranscriptHits[it].recordingId ?: it}" }) { index ->
            val hit = detailedTranscriptHits[index]
            val note = noteById[hit.noteId] ?: return@items
            LibrarySearchHitRow(
              hit = hit,
              note = note,
              location = names[note.folderId] ?: rootTitle,
              durationMs = catalog.durations[note.id],
              onClick = {
                val jump = SearchJump.fromHit(hit, displayedTerm, searchFromReading)
                if (extras.onOpenSearchHit != null) extras.onOpenSearchHit.invoke(jump) else onOpen(note.id)
              },
            )
          }
        }
      } else {
      sections.forEach { (month, group) ->
        if (month != null) {
          item("month-$month") {
            LibraryMonthHeader(
              month = month,
              current = calendar.month,
              selected = if (selecting) group.count { it.id in choice } else 0,
              total = group.size,
              onCheckedChange = { selectMonth(group, it) },
            )
          }
        }
        val noteDate: (NoteInfo) -> Long = { note ->
          when {
            inFolder && folderSort == NoteSort.MODIFIED -> note.updatedAt
            inFolder || shownEverywhere && extras.viewSort == NoteSort.CREATED -> note.createdAt
            else -> note.updatedAt
          }
        }
        if (effectiveLayout == LibraryLayout.LIST) {
          items(group.size, key = { "note-${group[it].id}" }) { index ->
            val note = group[index]
            key(note.id, calendar.zone) {
              LibraryNoteListRow(
                note = note,
                durationMs = catalog.durations[note.id],
                location = when {
                  inTrash -> trashLocation(allNames[note.folderId] ?: rootTitle,
                    extras.trashDaysLeft[note.id] ?: note.trashedAt?.let { TrashPolicy.daysLeft(it, extras.now()) })
                  inFolder -> null
                  else -> names[note.folderId] ?: rootTitle
                },
                selected = if (selecting) note.id in choice else null,
                onClick = {
                  when {
                    selecting -> toggleNote(note.id)
                    inTrash -> startSelection(note.id)
                    else -> onOpen(note.id)
                  }
                },
                onSelect = { if (selecting) toggleNote(note.id) else startSelection(note.id) },
                onCover = if (inTrash) null else ({ coverId = note.id }),
                preview = preview,
                dateMillis = noteDate(note),
                unsupported = note.id in extras.unsupported || !DocumentKind.isSupported(note.kind),
                waitingInk = note.id in extras.waitingInk,
              )
            }
          }
        } else {
          fluidGridItems(group, columns, key = { "note-${it.id}" }) { note ->
            key(note.id, calendar.zone) {
              LibraryNoteTile(
                note = note,
                durationMs = catalog.durations[note.id],
                location = when {
                  inTrash -> trashLocation(allNames[note.folderId] ?: rootTitle,
                    extras.trashDaysLeft[note.id] ?: note.trashedAt?.let { TrashPolicy.daysLeft(it, extras.now()) })
                  inFolder -> null
                  else -> names[note.folderId] ?: rootTitle
                },
                selected = if (selecting) note.id in choice else null,
                onClick = {
                  when {
                    selecting -> toggleNote(note.id)
                    inTrash -> startSelection(note.id)
                    else -> onOpen(note.id)
                  }
                },
                onSelect = { if (selecting) toggleNote(note.id) else startSelection(note.id) },
                onCover = if (inTrash) null else ({ coverId = note.id }),
                preview = preview,
                dateMillis = noteDate(note),
                unsupported = note.id in extras.unsupported || !DocumentKind.isSupported(note.kind),
                waitingInk = note.id in extras.waitingInk,
              )
            }
          }
        }
      }
      }
      val noDisplayedResults = if (richSearch) {
        detailedNoteHits.isEmpty() && detailedTranscriptHits.isEmpty()
      } else {
        notes.isEmpty()
      }
      if (children.isEmpty() && noDisplayedResults && trashedFolders.isEmpty() &&
        (!inFolder || parent != null || catalog.unreadable == 0)) {
        item("empty") {
          when {
            results.pending -> FluidSectionHeader(stringResource(R.string.qlibrary_searching))
            filtered -> FluidEmptyState(
              title = if (partialSearch) stringResource(R.string.qlibrary_no_indexed_results)
                else stringResource(R.string.qlibrary_no_results),
              detail = stringResource(R.string.qlibrary_try_another),
            )
            !writes && !inTrash -> FluidEmptyState(
              title = stringResource(R.string.qnav_type_soon),
              detail = stringResource(R.string.qnav_type_soon_detail),
            )
            inTrash -> FluidEmptyState(
              title = stringResource(R.string.qlibrary_empty_trash),
              detail = stringResource(R.string.qlibrary_empty_trash_detail),
            )
            view == LibraryView.Favorites -> FluidEmptyState(
              title = stringResource(R.string.qlibrary_empty_favorites),
              detail = stringResource(R.string.qlibrary_empty_favorites_detail),
            )
            view == LibraryView.Recordings -> if (writes && extras.onRecord != null) {
              FluidEmptyState(
                title = stringResource(R.string.qnav_recordings_empty),
                detail = stringResource(R.string.qnav_recordings_empty_detail),
                actionLabel = recordQuickLabel,
                onAction = { extras.onRecord.invoke(NoteInfo.ROOT) },
              )
            } else {
              FluidEmptyState(
                title = stringResource(R.string.qnav_recordings_empty),
                detail = stringResource(R.string.qnav_recordings_empty_detail),
              )
            }
            view == LibraryView.Tag -> FluidEmptyState(
              title = stringResource(R.string.qnav_tag_empty),
              detail = stringResource(R.string.qlibrary_try_another),
            )
            view == LibraryView.All -> FluidEmptyState(
              title = stringResource(R.string.qlibrary_empty),
              detail = stringResource(R.string.qnav_all_empty_detail),
            )
            else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
              FluidEmptyState(
                title = stringResource(R.string.qlibrary_empty),
                detail = stringResource(R.string.qlibrary_empty_detail),
                actionLabel = newLabel,
                onAction = create,
              )
              // Whoever has nothing here yet has perhaps years of lessons in the other one.
              if (catalog.notes.isEmpty() && writes) extras.onOldLibrary?.let {
                FluidButton(stringResource(R.string.qlottocu_open), it, Modifier.testTag("qlib:old-library"), style = FluidButtonStyle.Plain)
              }
            }
          }
        }
      }
    }
        }
        if (pill) {
          LibraryTypePill(
            types = effectiveTypes,
            selected = type,
            onSelect = { next ->
              // R38 can deliver one last touch to the tabs as the actions take over.
              if (!choice.active) typeKey = next.key
            },
            scroll = pillScroll,
            backdrop = pageBackdrop,
            modifier = Modifier.align(Alignment.BottomCenter),
          )
        }
      }
    }
    if (!wide) {
      FluidDrawer(
        state = drawer,
        backdrop = pageBackdrop,
        paneTitle = stringResource(R.string.qnav_drawer),
        header = { LibraryDrawerTitle() },
        footer = settingsFooter,
        content = placesContent,
      )
    }
  }

  val editingFolder = sheet == LibrarySheet.Edit || sheet == LibrarySheet.Move || sheet == LibrarySheet.Paper
  val target = folderTarget?.takeIf { editingFolder && (it in library.folders || it == NoteInfo.ROOT && sheet == LibrarySheet.Paper) }
  fun paperChange(change: (LibraryPreferences, String) -> LibraryPreferences) {
    val id = target ?: return
    if (sheet != LibrarySheet.Paper) return
    storage.update { tree -> if (tree.classified(id) && !tree.inTrash(id)) change(tree, id) else tree }
  }
  LaunchedEffect(editingFolder, target) {
    if (editingFolder && target == null) sheet = null
  }
  LibraryFolderSheet(
    // A refresh disables confirmation without closing the picker or losing its destination.
    sheet = sheet.takeUnless {
      editingFolder && target == null || it == LibrarySheet.MoveNotes && (inTrash || incompatible || chosen.isEmpty() && !results.pending)
    },
    library = library,
    names = names,
    folderId = target,
    onDismiss = { sheet = null },
    // D65 · Il foglio della carta resta aperto: carta e passo delle righe si scelgono insieme, e lo chiude chi sceglie.
    onPaper = { paper -> paperChange { tree, id -> tree.withPaper(id, paper, extras.defaultPaper) } },
    onFolder = { folder ->
      val id = when (sheet) {
        LibrarySheet.Create -> newId()
        LibrarySheet.Edit, LibrarySheet.Move -> target ?: return@LibraryFolderSheet
        else -> return@LibraryFolderSheet
      }
      sheet = null
      if (editingFolder) {
        // Updating an ancestor rebuilds the path to the open child. Editing a sibling never visits it.
        val expected = library.folders[id]
        storage.update { tree ->
          if (tree.folders[id] != expected || !tree.classified(folder.parentId) || tree.inTrash(folder.parentId) ||
            id in tree.pathTo(folder.parentId)) tree else tree.put(id, folder)
        }
        return@LibraryFolderSheet
      }
      // Una cartella nuova si apre anche se la si è creata dal cassetto, fuori da una cartella.
      browse(LibraryView.Folder)
      val ancestors = runCatching { library.pathTo(folder.parentId) }.getOrDefault(emptyList())
      if (ancestors.isNotEmpty()) {
        if (extras.onExpandAncestors != null) extras.onExpandAncestors.invoke(ancestors)
        else localCollapsed = localCollapsed - ancestors.toSet()
      }
      storage.update { it.put(id, folder).visit(id) }
    },
    selectedFolders = chosen.mapTo(mutableSetOf()) { it.folderId },
    onSpacing = { spacing -> paperChange { tree, id -> tree.withSpacing(id, spacing, extras.defaultSpacing) } },
    defaultPaper = extras.defaultPaper,
    defaultSpacing = extras.defaultSpacing,
    onTint = { tint -> paperChange { tree, id -> tree.withTint(id, tint) } },
    onTemplate = { tpl -> paperChange { tree, id -> tree.withTemplate(id, tpl) } },
    onMoveNotes = { destination ->
      if (sheet == LibrarySheet.MoveNotes && currentSelection.isNotEmpty()) {
        sheet = null
        manage(LibraryAction.Move(destination))
      }
    },
  )
  LibraryCoverSheet(
    note = coverNote,
    preview = preview,
    onDismiss = { coverId = null },
    onPick = { note, cover ->
      if (note.id != currentCover?.id) return@LibraryCoverSheet
      coverId = null
      choice.exit()
      if (currentCover?.cover != cover) onCover(note.id, cover)
    },
  )
  LibraryHousekeepingDialogs(
    raw = raw,
    collection = collection,
    names = allNames,
    deleting = deleting?.takeIf { it in library.folders && extras.onDeleteFolder != null },
    onDismissDelete = { deleting = null },
    onDelete = { id ->
      deleting = null
      extras.onDeleteFolder?.invoke(id)
    },
    restoring = restoring?.takeIf { raw.folders[it]?.trashedAt != null && extras.onRestoreFolder != null },
    onDismissRestore = { restoring = null },
    onRestore = { id ->
      restoring = null
      extras.onRestoreFolder?.invoke(id)
    },
    emptying = if (emptying && extras.onEmptyTrash != null) notes.size to trashedFolders.size else null,
    onDismissEmpty = { emptying = false },
    onEmpty = {
      emptying = false
      extras.onEmptyTrash?.invoke(notes.map { it.id })
    },
  )
  FluidGlassSheet(
    visible = sorting && sortable,
    onDismissRequest = { sorting = false },
    paneTitle = sortLabel,
  ) {
    FluidSheetScaffold(title = sortLabel) {
      FluidListGroup {
        // Outside of the folders the notes come as they were opened, unless another order is chosen.
        (if (inFolder) NoteSort.entries else listOf(null) + NoteSort.entries).forEachIndexed { index, mode ->
          if (index > 0) FluidListDivider()
          val chosen = (if (inFolder) folderSort else extras.viewSort) == mode
          val labelRes = when (mode) {
            null -> R.string.qlottobw_sort_opened
            NoteSort.CREATED -> R.string.qnav_sort_created
            NoteSort.MODIFIED -> R.string.qnav_sort_modified
            NoteSort.TITLE -> R.string.qnav_sort_title
          }
          FluidListRow(
            title = stringResource(labelRes),
            subtitle = "",
            selected = chosen,
            disclosure = false,
            badge = if (chosen) ({ Icon(FluidIcons.Check, contentDescription = null) }) else null,
            onClick = {
              if (inFolder) storage.update { it.withSort(current, checkNotNull(mode)) }
              else extras.onViewSort?.invoke(mode, extras.viewSortReversed)
            },
          )
        }
      }
      FluidListGroup {
        FluidToggleRow(
          title = stringResource(R.string.qlottoe_sort_direction_title),
          subtitle = stringResource(R.string.qlottoe_sort_direction_subtitle),
          checked = if (inFolder) folderSortReversed else extras.viewSortReversed,
          onCheckedChange = { rev ->
            if (inFolder) storage.update { it.withSortReversed(current, rev) } else extras.onViewSort?.invoke(extras.viewSort, rev)
          },
        )
        if (inFolder) FluidListDivider()
        if (inFolder) FluidToggleRow(
          title = stringResource(R.string.qlottoe_sort_pinned_first_title),
          subtitle = stringResource(R.string.qlottoe_sort_pinned_first_subtitle),
          checked = pinnedFirst,
          onCheckedChange = { pinTop -> storage.update { it.withPinnedFirst(pinTop) } },
        )
      }
    }
  }
  val activeFolderMenu = folderMenuId?.takeIf { it in library.folders }
  FluidGlassSheet(
    visible = activeFolderMenu != null,
    onDismissRequest = { folderMenuId = null },
    paneTitle = stringResource(R.string.qlottoe_folder_actions_title),
  ) {
    val fid = activeFolderMenu ?: return@FluidGlassSheet
    val fname = names[fid] ?: ""
    FluidSheetScaffold(
      title = fname.ifBlank { stringResource(R.string.qlottoe_folder_actions_title) },
      actions = {
        FluidButton(stringResource(R.string.qn_cancel), { folderMenuId = null }, style = FluidButtonStyle.Plain, fillWidth = true)
      },
    ) {
      FluidListGroup {
        FluidListRow(
          title = stringResource(R.string.qlibrary_rename),
          subtitle = "",
          leading = { Icon(FluidIcons.Edit, contentDescription = null) },
          disclosure = false,
          onClick = {
            folderMenuId = null
            command(fid, FolderCommand.Rename)
          },
        )
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.qlottoe_folder_paper_action),
          subtitle = "",
          leading = { Icon(FluidIcons.GridView, contentDescription = null) },
          disclosure = false,
          onClick = {
            folderMenuId = null
            changePaper(fid)
          },
        )
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.qlibrary_move),
          subtitle = "",
          leading = { Icon(FluidIcons.DriveFileMove, contentDescription = null) },
          disclosure = false,
          onClick = {
            folderMenuId = null
            command(fid, FolderCommand.Move)
          },
        )
        if (extras.onDeleteFolder != null) {
          FluidListDivider()
          FluidListRow(
            title = stringResource(R.string.qlibrary_trash),
            subtitle = "",
            leading = { Icon(FluidIcons.Delete, contentDescription = null) },
            disclosure = false,
            onClick = {
              folderMenuId = null
              command(fid, FolderCommand.Delete)
            },
          )
        }
      }
    }
  }
  // A sheet may outlive a catalogue update. Recheck the selection before changing any tags.
  val validTagIds by rememberUpdatedState(currentSelection.filter { !it.locked }.mapTo(hashSetOf()) { it.id })
  val sameBatch = batchTagIds.isNotEmpty() && batchTagIds.toSet() == validTagIds
  LaunchedEffect(sameBatch, batchTagIds, results.pending) {
    if (!sameBatch && batchTagIds.isNotEmpty() && !results.pending) batchTagIds = emptyList()
  }
  FluidGlassSheet(
    visible = (sameBatch || batchTagIds.isNotEmpty() && results.pending) && extras.onBatchUpdateTags != null,
    onDismissRequest = { batchTagIds = emptyList() },
    paneTitle = stringResource(R.string.qlottoe_batch_tags_title),
  ) {
    CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
      var input by remember(batchTagIds) { mutableStateOf("") }
      val trimmed = input.trim()
      val validTag = isValidLibraryTagInput(input)
      WritingSheet(
        title = stringResource(R.string.qlottoe_batch_tags_title),
        message = stringResource(R.string.qlottoe_batch_tags_subtitle),
        actions = {
          FluidButton(
            text = stringResource(R.string.qlottoe_batch_tags_add_button),
            onClick = {
              val targetIds = batchTagIds
              if (targetIds.isEmpty() || targetIds.toSet() != validTagIds) return@FluidButton
              batchTagIds = emptyList()
              choice.exit()
              extras.onBatchUpdateTags?.invoke(targetIds, listOf(trimmed), emptyList())
            },
            enabled = sameBatch && validTag,
            fillWidth = true,
          )
          FluidButton(
            text = stringResource(R.string.qlottoe_batch_tags_remove_button),
            onClick = {
              val targetIds = batchTagIds
              if (targetIds.isEmpty() || targetIds.toSet() != validTagIds) return@FluidButton
              batchTagIds = emptyList()
              choice.exit()
              extras.onBatchUpdateTags?.invoke(targetIds, emptyList(), listOf(trimmed))
            },
            enabled = sameBatch && trimmed.isNotEmpty(),
            style = FluidButtonStyle.Tinted,
            fillWidth = true,
          )
          FluidButton(stringResource(R.string.qn_cancel), { batchTagIds = emptyList() }, style = FluidButtonStyle.Plain, fillWidth = true)
        },
      ) {
        FluidTextField(
          value = input,
          onValueChange = { input = it },
          label = stringResource(R.string.qn_tags_new),
          keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(autoCorrectEnabled = false),
          modifier = Modifier.fillMaxWidth(),
        )
        if (drawerTags.isNotEmpty()) {
          Text(
            text = stringResource(R.string.qlottoe_tags_suggestions),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          @OptIn(ExperimentalLayoutApi::class)
          FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
            verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing / 2),
          ) {
            for ((existingTag, _) in drawerTags.take(16)) {
              FluidChip(
                label = existingTag,
                selected = trimmed.equals(existingTag, ignoreCase = true),
                onClick = { input = existingTag },
              )
            }
          }
        }
      }
    }
  }
  val renamed = renamingNote?.let { id -> chosen.singleOrNull { it.id == id && !it.locked } }
  FluidGlassSheet(
    visible = renamed != null && extras.onRename != null,
    onDismissRequest = { renamingNote = null },
    paneTitle = stringResource(R.string.qlottobw_rename_note),
  ) {
    val note = renamed ?: return@FluidGlassSheet
    CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
      var name by remember(note.id) { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(note.title, androidx.compose.ui.text.TextRange(0, note.title.length))) }
      val clean = name.text.trim()
      val focus = remember { FocusRequester() }
      LaunchedEffect(note.id) { focus.requestFocus() }
      val apply = {
        if (clean.isNotEmpty() && clean.length <= MAX_NOTE_TITLE) {
          renamingNote = null
          choice.exit()
          if (clean != note.title) extras.onRename?.invoke(note.id, clean)
        }
      }
      WritingSheet(
        title = stringResource(R.string.qlottobw_rename_note),
        actions = {
          FluidButton(stringResource(R.string.qlibrary_save), apply, enabled = clean.isNotEmpty(), fillWidth = true)
          FluidButton(stringResource(R.string.qn_cancel), { renamingNote = null }, style = FluidButtonStyle.Plain, fillWidth = true)
        },
      ) {
        FluidTextField(
          value = name,
          onValueChange = { next -> if (next.text.length <= MAX_NOTE_TITLE) name = next.copy(text = next.text.replace('\n', ' ')) },
          label = stringResource(R.string.qn_title),
          keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Done,
            capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences),
          keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { apply() }),
          modifier = Modifier.fillMaxWidth().focusRequester(focus),
        )
      }
    }
  }
  FluidGlassSheet(
    visible = renamingTag != null && extras.onRenameTag != null,
    onDismissRequest = { renamingTag = null },
    paneTitle = stringResource(R.string.qlottoe_tag_rename_title),
  ) {
    val sourceTag = renamingTag ?: return@FluidGlassSheet
    CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
      var nextName by remember(sourceTag) { mutableStateOf(sourceTag) }
      val cleaned = nextName.trim()
      val validTarget = isValidLibraryTagInput(nextName) && cleaned != sourceTag
      WritingSheet(
        title = stringResource(R.string.qlottoe_tag_rename_title),
        actions = {
          FluidButton(
            text = stringResource(R.string.qlottoe_tag_rename_confirm),
            onClick = {
              renamingTag = null
              extras.onRenameTag?.invoke(sourceTag, cleaned) { count ->
                if (count > 0 && activeTag != null && canonicalTagKey(activeTag!!) == canonicalTagKey(sourceTag)) {
                  activeTag = cleaned
                }
              }
            },
            enabled = validTarget,
            fillWidth = true,
          )
          FluidButton(stringResource(R.string.qn_cancel), { renamingTag = null }, style = FluidButtonStyle.Plain, fillWidth = true)
        },
      ) {
        FluidTextField(
          value = nextName,
          onValueChange = { nextName = it },
          label = stringResource(R.string.qlottoe_tag_rename_hint),
          keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(autoCorrectEnabled = false),
          modifier = Modifier.fillMaxWidth(),
        )
      }
    }
  }
  deletingTag?.let { targetTag ->
    FluidAlert(
      onDismissRequest = { deletingTag = null },
      title = stringResource(R.string.qlottoe_tag_delete_title),
      message = stringResource(R.string.qlottoe_tag_delete_message, targetTag),
      actions = listOf(
        FluidAlertAction(stringResource(R.string.qn_cancel), { deletingTag = null }),
        FluidAlertAction(
          stringResource(R.string.qlottoe_tag_delete_confirm),
          {
            deletingTag = null
            extras.onDeleteTag?.invoke(targetTag) { count ->
              if (count > 0 && activeTag != null && canonicalTagKey(activeTag!!) == canonicalTagKey(targetTag)) {
                browse(LibraryView.All)
              }
            }
          },
          FluidAlertAction.Emphasis.Destructive,
        ),
      ),
    )
  }
}

private fun isValidLibraryTagInput(raw: String): Boolean {
  if (raw.any { it in "\r\n\u000B\u000C\u0085\u2028\u2029" }) return false
  val trimmed = raw.trim()
  if (trimmed.isEmpty() || trimmed.length > 256) return false
  var i = 0
  while (i < trimmed.length) {
    val ch = trimmed[i]
    if (ch.isLowSurrogate()) return false
    if (ch.isHighSurrogate()) {
      if (i + 1 >= trimmed.length || !trimmed[i + 1].isLowSurrogate()) return false
      i += 2
    } else {
      i++
    }
  }
  val normalized = java.text.Normalizer.normalize(trimmed, java.text.Normalizer.Form.NFC)
  return normalized.isNotEmpty() && normalized.length <= 256
}

/** Nel cestino la riga sotto il titolo dice da dove viene la nota e quanto resta (D52). */
@Composable
private fun trashLocation(folder: String, daysLeft: Int?): String {
  val left = daysLeft ?: return folder
  val time = if (left == 0) stringResource(R.string.qnav_trash_left_today)
  else pluralStringResource(R.plurals.qnav_trash_left, left, left)
  return "$folder · $time"
}

private const val MAX_NOTE_TITLE = 2_048
