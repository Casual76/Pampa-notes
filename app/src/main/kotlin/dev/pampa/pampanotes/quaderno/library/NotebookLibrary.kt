package dev.pampa.pampanotes.quaderno.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.isSpecified
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.antigravity.fluidengine.ui.theme.FluidEmptyState
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.Cover
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.Paper
import dev.pampa.pampanotes.core.quaderno.model.newId
import dev.pampa.pampanotes.core.quaderno.storage.NotebookCatalog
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
) {
  val collection = remember(catalog.notes) { LibraryNotes(catalog.notes) }
  val storage = rememberLibraryStorage(collection.active)
  LibrarySurface(modifier) {
    if (storage != null) {
      LibraryBrowser(
        storage, catalog, collection, onNew, onOpen, onImport, onExport, onCover, preview,
        onNewPaged.takeUnless { it === noPagedCreation },
        onManage.takeUnless { it === noManagement },
        search, onAria, onTranscribe,
      )
    }
  }
}

@Composable
private fun LibrarySurface(modifier: Modifier, content: @Composable () -> Unit) {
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
private fun LibraryBrowser(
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
) {
  val library = remember(storage.library) { storage.library.forDisplay() }
  val available = remember(collection, library.folders) {
    collection.active.filter { it.folderId == NoteInfo.ROOT || it.folderId in library.folders }
  }
  val withheld = available.size != collection.active.size || library.folders.size != storage.library.folders.size
  val current = library.currentId
  val parent = library.folders[current]?.parentId
  val names = rememberFolderNames(library)
  val focus = LocalFocusManager.current
  val host = LocalFluidGlassModalHostState.current
  var savedView by rememberSaveable { mutableStateOf(LibraryView.Folder) }
  val view = if (onManage == null && savedView != LibraryView.Recent) LibraryView.Folder else savedView
  var query by rememberSaveable { mutableStateOf("") }
  var searching by rememberSaveable { mutableStateOf(false) }
  var sheet by rememberSaveable { mutableStateOf<LibrarySheet?>(null) }
  var coverId by rememberSaveable { mutableStateOf<String?>(null) }
  val results = rememberLibrarySearch(query, available, search)
  val filtered = query.isNotBlank()
  val inFolder = !filtered && view == LibraryView.Folder
  val inTrash = !filtered && view == LibraryView.Trash
  val children = remember(library.folders, names, current, inFolder) {
    if (!inFolder) emptyList() else library.folders.keys.filter { library.folders.getValue(it).parentId == current }
      .sortedBy { names.getValue(it).lowercase() }
  }
  val canMove = parent != null && (parent != NoteInfo.ROOT ||
    library.folders.any { (id, folder) -> id != current && folder.parentId == NoteInfo.ROOT })
  val counts = remember(collection, library.folders) { collection.counts(library) }
  val notes = remember(library, collection, view, query, results.matches) {
    collection.visible(library, view, query, results.matches)
  }
  val calendar = rememberLibraryCalendar()
  val sections = remember(notes, calendar.zone, filtered, inTrash) {
    if (filtered || inTrash) listOf(null to notes) else libraryMonths(notes, calendar.zone).toList()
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
  val chosen = if (selecting) notes.filter { it.id in choice } else emptyList()
  val currentSelection by rememberUpdatedState(chosen)
  // Il menu può restare aperto durante un aggiornamento. Il pannello verificherà l'audio, anche senza durata.
  val transcribe by rememberUpdatedState(onTranscribe.takeIf {
    !inTrash && !storage.readFailed && catalog.unreadable == 0 && !catalog.transcriptionUnavailable
  })
  val folderNotes by rememberUpdatedState(if (inFolder && !searching && !selecting) notes else emptyList())
  val currentCover by rememberUpdatedState(coverNote)
  LaunchedEffect(selecting, ids, results.pending, available) {
    if (chosen.isEmpty() && !results.pending && sheet == LibrarySheet.MoveNotes) sheet = null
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
  val recentLabel = stringResource(R.string.qlibrary_recent)
  val favoritesLabel = stringResource(R.string.qlibrary_favorites)
  val trashLabel = stringResource(R.string.qlibrary_trash)
  val folderLabel = stringResource(R.string.qlibrary_new_folder)
  val renameLabel = stringResource(R.string.qlibrary_rename)
  val moveLabel = stringResource(R.string.qlibrary_move)
  val importLabel = stringResource(R.string.qlibrary_import)
  val transcribeLabel = stringResource(R.string.qn_transcribe_all)
  val ariaLabel = stringResource(R.string.qn_aria_open)
  val moreLabel = stringResource(R.string.qlibrary_more)
  val paperLabel = stringResource(R.string.qlibrary_paper)
  val prompt = stringResource(R.string.qlibrary_search)
  val create = { onNew(current, library.paper(current)) }

  fun startSelection(id: String?) {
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
    savedView = next
  }

  fun visit(id: String) {
    browse(LibraryView.Folder)
    storage.update { it.visit(id) }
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
    withSelection(action == LibraryAction.Restore) { onManage(it, action) }
  }

  fun transcribeFolder() {
    val active = folderNotes.mapNotNull { if (it.folderId == current) it.id else null }
    if (active.isNotEmpty()) transcribe?.invoke(active)
  }

  val selectionToolbar = if (!selecting) null else librarySelectionToolbar(
    choice, ids, chosen, inTrash,
    canMove = !storage.readFailed && library.folders.isNotEmpty(),
    onMove = { sheet = LibrarySheet.MoveNotes },
    onCover = { coverId = it },
    onExport = { withSelection(false, onExport) },
    onTranscribe = if (transcribe == null || chosen.isEmpty()) null else ({
      transcribe?.let { withSelection(false, it) }
    }),
    onAria = onAria?.let { ask -> { withSelection(false, ask) } },
    onManage = if (onManage == null) null else ::manage,
  )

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

  val metrics = rememberFluidScreenMetrics()
  val folderState = key(current) { rememberLazyListState() }
  val collectionState = key(view) { rememberLazyListState() }
  val searchState = rememberLazyListState()
  BoxWithConstraints(Modifier.fillMaxSize()) {
    val width = if (metrics.contentWidth.isSpecified) metrics.contentWidth
    else (maxWidth - FluidScreenDefaults.HorizontalPadding * 2).coerceAtMost(FluidColumnsDefaults.WideContentMaxWidth)
    val columns = fluidGridColumns(width / LocalDensity.current.fontScale.coerceAtLeast(1f), spacing = FluidColumnsDefaults.GridSpacing)
    FluidScreen(
      title = when {
        filtered -> stringResource(R.string.qlibrary_results)
        inFolder -> names[current] ?: rootTitle
        inTrash -> trashLabel
        view == LibraryView.Recent -> recentLabel
        else -> favoritesLabel
      },
      listState = when {
        filtered -> searchState
        inFolder -> folderState
        else -> collectionState
      },
      modifier = Modifier.onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown || host?.isPresenting == true) return@onPreviewKeyEvent false
        val shortcut = (event.isCtrlPressed || event.isMetaPressed) && !event.isAltPressed
        when {
          event.key == Key.Escape && selecting -> choice.exit()
          event.key == Key.Escape && goBack != null -> goBack()
          shortcut && event.key == Key.F && !selecting && !inTrash -> searching = true
          shortcut && event.key == Key.A && !searching && ids.isNotEmpty() -> choice.selectAll(ids)
          else -> return@onPreviewKeyEvent false
        }
        true
      },
      onBack = goBack,
      ambient = FluidAmbient(tone = FluidHeroTone.PrimaryToSecondary),
      metrics = metrics,
      contentMaxWidth = FluidColumnsDefaults.WideContentMaxWidth,
      search = if (selecting || inTrash) null else FluidSearchSpec(
        query = query,
        onQueryChange = {
          query = it
          searchState.requestScrollToItem(0)
        },
        active = searching,
        onActiveChange = { searching = it },
        placement = FluidSearchPlacement.TopBar,
        behavior = FluidSearchBehavior.CollapseToButton,
        prompt = prompt,
        onCloseClick = { query = "" },
      ),
      toolbar = {
        if (selectionToolbar != null) {
          selectionToolbar()
        } else {
          if (!inTrash && onAria != null) {
            button("aria", FluidIcons.AutoAwesome, ariaLabel, onClick = {
              focus.clearFocus()
              onAria(emptyList())
            })
          }
          if (inFolder) {
            button("folder", FluidIcons.Folder, folderLabel, onClick = { sheet = LibrarySheet.Create }, enabled = !storage.readFailed)
            primary("new", FluidIcons.Edit, newLabel, onClick = create)
          }
          overflow(label = moreLabel) {
            if (notes.isNotEmpty()) {
              button("select", FluidIcons.CheckCircle, selectLabel, onClick = { startSelection(null) })
            }
            if (inFolder) {
              if (onNewPaged != null) {
                button("new-paged", FluidIcons.Description, pagedLabel, onClick = { onNewPaged(current, library.paper(current)) })
              }
              button("import", FluidIcons.Download, importLabel, onClick = { onImport(current) })
              if (transcribe != null && folderNotes.isNotEmpty()) {
                button("transcribe", FluidIcons.GraphicEq, transcribeLabel, onClick = ::transcribeFolder)
              }
              button("recent", FluidIcons.History, recentLabel, onClick = { browse(LibraryView.Recent) })
              if (onManage != null) {
                button("favorites", FluidIcons.Star, favoritesLabel, onClick = { browse(LibraryView.Favorites) })
                button("show-trash", FluidIcons.Delete, trashLabel, onClick = { browse(LibraryView.Trash) })
              }
              if (!storage.readFailed) {
                button("paper", FluidIcons.Description, paperLabel, onClick = { sheet = LibrarySheet.Paper })
                if (parent != null) {
                  button("rename", FluidIcons.Edit, renameLabel, onClick = { sheet = LibrarySheet.Edit })
                  if (canMove) {
                    button("move", FluidIcons.DriveFileMove, moveLabel, onClick = { sheet = LibrarySheet.Move })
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
      if (results.failed) {
        item("search-error") {
          FluidInlineMessage(message = stringResource(R.string.qlibrary_search_error), tone = FluidTone.Warning)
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
          )
        }
      }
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
        fluidGridItems(group, columns, key = { "note-${it.id}" }) { note ->
          key(note.id, calendar.zone) {
            LibraryNoteTile(
              note = note,
              durationMs = catalog.durations[note.id],
              location = if (inFolder) null else names[note.folderId] ?: rootTitle,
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
            )
          }
        }
      }
      if (children.isEmpty() && notes.isEmpty() && (!inFolder || parent != null || catalog.unreadable == 0)) {
        item("empty") {
          when {
            results.pending -> FluidSectionHeader(stringResource(R.string.qlibrary_searching))
            filtered -> FluidEmptyState(
              title = stringResource(R.string.qlibrary_no_results),
              detail = stringResource(R.string.qlibrary_try_another),
            )
            inTrash -> FluidEmptyState(
              title = stringResource(R.string.qlibrary_empty_trash),
              detail = stringResource(R.string.qlibrary_empty_trash_detail),
            )
            view == LibraryView.Favorites -> FluidEmptyState(
              title = stringResource(R.string.qlibrary_empty_favorites),
              detail = stringResource(R.string.qlibrary_empty_favorites_detail),
            )
            view == LibraryView.Recent -> FluidEmptyState(
              title = stringResource(R.string.qlibrary_empty),
              detail = stringResource(R.string.qlibrary_empty_recent_detail),
            )
            else -> FluidEmptyState(
              title = stringResource(R.string.qlibrary_empty),
              detail = stringResource(R.string.qlibrary_empty_detail),
              actionLabel = newLabel,
              onAction = create,
            )
          }
        }
      }
    }
  }

  LibraryFolderSheet(
    sheet = sheet.takeUnless { it == LibrarySheet.MoveNotes && (chosen.isEmpty() || inTrash) },
    library = library,
    names = names,
    onDismiss = { sheet = null },
    onPaper = { paper ->
      sheet = null
      storage.update { it.withPaper(current, paper) }
    },
    onFolder = { folder ->
      val id = when (sheet) {
        LibrarySheet.Create -> newId()
        LibrarySheet.Edit, LibrarySheet.Move -> current
        else -> return@LibraryFolderSheet
      }
      sheet = null
      storage.update { it.put(id, folder).visit(id) }
    },
    selectedFolders = chosen.mapTo(mutableSetOf()) { it.folderId },
    onMoveNotes = { destination ->
      if (sheet == LibrarySheet.MoveNotes) {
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
}
