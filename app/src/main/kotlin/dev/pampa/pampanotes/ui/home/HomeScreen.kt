package dev.pampa.pampanotes.ui.home

import dev.pampa.pampanotes.ui.common.jobBadgeLabel
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.foundation.audio.FluidAudioEnvelope
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidAudioWaveform
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidContextAction
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPortal
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPresentation
import dev.antigravity.fluidengine.ui.fluid.FluidHeroBand
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidPressFeedback
import dev.antigravity.fluidengine.ui.fluid.FluidProgressBar
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.fluidPressable
import dev.antigravity.fluidengine.ui.fluid.icons.Add
import dev.antigravity.fluidengine.ui.fluid.icons.AutoAwesome
import dev.antigravity.fluidengine.ui.fluid.icons.CheckCircle
import dev.antigravity.fluidengine.ui.fluid.icons.ChevronRight
import dev.antigravity.fluidengine.ui.fluid.icons.Delete
import dev.antigravity.fluidengine.ui.fluid.icons.DocumentScanner
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.IosShare
import dev.antigravity.fluidengine.ui.fluid.icons.Mic
import dev.antigravity.fluidengine.ui.fluid.icons.PlayArrow
import dev.antigravity.fluidengine.ui.fluid.icons.Search
import dev.antigravity.fluidengine.ui.fluid.icons.Sync
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidButtonRole
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidSelectionBarPlacement
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidToolbarPlacement
import dev.antigravity.fluidengine.ui.fluid.toolbar.selection
import dev.antigravity.fluidengine.ui.theme.FluidEmptyState
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidMetricTile
import dev.antigravity.fluidengine.ui.theme.FluidStatusBadge
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.export.ExportScope
import dev.pampa.pampanotes.core.model.Dates
import dev.pampa.pampanotes.core.stats.StatsFormat
import dev.pampa.pampanotes.core.stats.TranscriptionStats
import dev.pampa.pampanotes.core.stats.displayTitle
import dev.pampa.pampanotes.core.stats.lessonMs
import dev.pampa.pampanotes.ui.common.Formats
import dev.pampa.pampanotes.ui.common.NavPreviewCache
import dev.pampa.pampanotes.ui.common.PageActions
import dev.pampa.pampanotes.ui.common.SheetBody
import dev.pampa.pampanotes.ui.common.folderIconOf
import dev.pampa.pampanotes.ui.common.UpdateHomeCard
import dev.pampa.pampanotes.ui.common.UpdateViewModel
import dev.pampa.pampanotes.ui.common.folderVividColors
import dev.pampa.pampanotes.ui.common.toneFromName
import dev.pampa.pampanotes.ui.common.rememberComputerOnly
import dev.pampa.pampanotes.ui.common.rememberOnceOpened
import dev.pampa.pampanotes.ui.common.rememberPullToSync
import dev.pampa.pampanotes.ui.export.ExportSheet
import dev.pampa.pampanotes.ui.settings.AccountSignIn
import dev.pampa.pampanotes.ui.common.ConfirmDeleteNotes
import dev.pampa.pampanotes.ui.common.SelectionMark
import dev.pampa.pampanotes.ui.common.SelectionState
import dev.pampa.pampanotes.ui.common.rememberSelection
import dev.pampa.pampanotes.ui.common.rememberSelectionLabels
import dev.pampa.pampanotes.ui.common.selectedNotesLabel
import java.time.LocalDate

/**
 * La Home: calma, e ogni cosa che mostra si puo' fare.
 *
 * Wave B (4.0) · Prima la Home apriva con un pannello pieno di numeri e ripeteva le stesse tessere in fondo; sotto,
 * avvisi tecnici («correzione dei buchi», Tailscale) che riguardano il computer di casa e non chi apre l'app per
 * riprendere una lezione. Adesso l'ordine e' quello naturale:
 *
 * 1. una **fascia** sola ([FluidHeroBand], un fatto: quante note) che al tocco apre le **Statistiche** in un foglio;
 * 2. **Riprendi** — un mini-lettore per l'ultima lezione ascoltata, con l'onda se il `.fluidwave` e' gia' qui;
 * 3. lo **stato della sincronizzazione**, solo quando serve (la riga azionabile di Wave A, intatta);
 * 4. **Da fare** — solo cose che si possono fare;
 * 5. **Ultime note** — titolo e «Materia · ieri», un badge solo se c'e' un'azione vera.
 *
 * Le schede tecniche stanno in Lavori. «Registra» e' nella barra in alto, accanto a cerca e importa.
 */
@Composable
fun HomeRoute(
  onOpenNote: (String) -> Unit,
  onImport: () -> Unit,
  onOpenJobs: () -> Unit,
  onResumeSession: (String) -> Unit,
  onSearch: () -> Unit = {},
  onScanDocument: () -> Unit = {},
  onOpenSync: () -> Unit = {},
  /** Wave B · «Registra» dalla Home: il registratore in-app, come la scorciatoia dell'icona. */
  onRecord: () -> Unit = {},
  viewModel: HomeViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val resumeWave by viewModel.resumeWave.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val storeAccount by remember(context) { PampaAccount.state(context) }.collectAsStateWithLifecycle()
  val syncAttention = state.sync.attention(
    storeSignedIn = storeAccount is AccountState.SignedIn,
    isOfficialUrl = { url -> AccountSignIn.isOfficialSyncUrl(url) },
  )
  val syncOffer by viewModel.syncOffer.collectAsStateWithLifecycle()
  val updates: UpdateViewModel = hiltViewModel()
  val update by updates.state.collectAsStateWithLifecycle()
  HomeScreen(
    state = state,
    resumeWave = resumeWave,
    syncAttention = syncAttention,
    syncOffer = syncOffer,
    updateCard = if (update.supported && update.offerOnHome) {
      { UpdateHomeCard(update, updates) }
    } else {
      null
    },
    onOpenNote = onOpenNote,
    onImport = onImport,
    onOpenJobs = onOpenJobs,
    onResumeSession = onResumeSession,
    onSearch = onSearch,
    onScanDocument = onScanDocument,
    onRecord = onRecord,
    onSyncClick = { attention -> if (attention == SyncAttention.OFFER_ENABLE) viewModel.enableSync(context) else onOpenSync() },
    onDismissSyncOffer = viewModel::dismissSyncOffer,
    onDismissResume = viewModel::dismissResume,
    onTogglePinned = viewModel::togglePinned,
    onDeleteNote = viewModel::deleteNote,
    onDeleteNotes = viewModel::deleteNotes,
    onTranscribeSelected = viewModel::transcribeSelected,
    onTranscribeAll = viewModel::transcribeAll,
  )
}

/** Wave B · I tag di prova della Home: i test cercano i pezzi per nome, non per posizione. */
object HomeTags {
  const val SUMMARY = "home-summary"
  const val RESUME = "home-resume"
  const val RESUME_WAVE = "home-resume-wave"
  const val RESUME_PROGRESS = "home-resume-progress"
  const val SYNC = "home-sync"
  const val TODO = "home-todo"
  const val RECENT = "home-recent"
  const val STATS_SHEET = "home-stats-sheet"
}

/**
 * La Home senza ViewModel: tutto quello che mostra arriva dai parametri, cosi' i test la compongono con uno stato
 * scritto a mano (vedi `WaveBVisualUpgradeTest`).
 */
@Composable
internal fun HomeScreen(
  state: HomeUiState,
  resumeWave: FluidAudioEnvelope?,
  syncAttention: SyncAttention?,
  syncOffer: SyncOfferState,
  updateCard: (@Composable () -> Unit)?,
  onOpenNote: (String) -> Unit,
  onImport: () -> Unit,
  onOpenJobs: () -> Unit,
  onResumeSession: (String) -> Unit,
  onSearch: () -> Unit,
  onScanDocument: () -> Unit,
  onRecord: () -> Unit,
  onSyncClick: (SyncAttention) -> Unit,
  onDismissSyncOffer: () -> Unit,
  onDismissResume: () -> Unit,
  onTogglePinned: (String, Boolean) -> Unit,
  onDeleteNote: (String) -> Unit,
  onDeleteNotes: (Collection<String>) -> Unit,
  onTranscribeSelected: (Collection<String>) -> Unit,
  onTranscribeAll: () -> Unit,
  exportSheet: @Composable (ExportScope?, () -> Unit) -> Unit = { scope, dismiss -> ExportSheet(scope = scope, onDismiss = dismiss) },
  computerOnlyOverride: dev.pampa.pampanotes.ui.common.ComputerOnlyControls? = null,
  pullOverride: dev.pampa.pampanotes.ui.common.PullToSync? = null,
) {
  var pendingDelete by remember { mutableStateOf<RecentNote?>(null) }
  val computerOnly = computerOnlyOverride ?: rememberComputerOnly()
  var activeExportScope by remember { mutableStateOf<ExportScope?>(null) }
  var exitSelectionAfterExport by remember { mutableStateOf(false) }
  var showingStats by rememberSaveable { mutableStateOf(false) }
  // Tirando giu' la home si sincronizza: quello che si e' fatto sull'altro dispositivo, adesso.
  val pull = pullOverride ?: rememberPullToSync()

  val pinLabel = stringResource(R.string.note_pin)
  val unpinLabel = stringResource(R.string.note_unpin)
  val deleteLabel = stringResource(R.string.action_delete)
  val exportLabel = stringResource(R.string.action_export)
  val importLabel = stringResource(R.string.action_import)
  val scanLabel = stringResource(R.string.note_scan_document)
  val recordLabel = stringResource(R.string.recorder_action_record)
  var todoExpanded by rememberSaveable { mutableStateOf(false) }
  val hideLabel = stringResource(R.string.home_resume_hide)
  val selectLabel = stringResource(R.string.action_select)
  val transcribeLabel = stringResource(R.string.selection_transcribe)

  // La selezione: note di materie diverse, per darle insieme a un assistente (o trascriverle, o
  // eliminarle) senza passare da una cartella per volta. Aperta, la home mostra solo «Da fare» e
  // «Ultime note», ogni riga col suo segno; indietro la chiude.
  val selection = rememberSelection()
  val selectionLabels = rememberSelectionLabels()
  val selecting = selection.active
  var pendingDeleteSelection by remember { mutableStateOf<Set<String>?>(null) }
  // Solo le righe effettivamente visibili a schermo: le note nascoste in «Da fare» chiuso non
  // devono entrare in «Seleziona tutto» ne' in azioni distruttive.
  val visibleNotes = remember(state.todo, state.todoRest, state.recent, todoExpanded) {
    val shownTodo = if (todoExpanded) state.todo + state.todoRest else state.todo
    (shownTodo + state.recent).associateBy { it.row.note.id }
  }
  val selectedIds = selection.idsIn(visibleNotes.keys)
  val selectedCount = selectedIds.size
  val selectionExportTitle = selectedNotesLabel(selectedCount)
  // Quelle da fare che nessuno sta gia' trascrivendo, qui o altrove: senza, il tasto non c'e'.
  val anyPending = selectedIds.any { id -> visibleNotes[id]?.let { it.toTranscribe > 0 && it.job == null } == true }
  val searchTitle = stringResource(R.string.search_title)

  // Il menu tenendo premuto una nota, uguale in «Da fare» e in «Ultime note».
  val noteContextActions: (RecentNote) -> List<FluidContextAction> = { recent ->
    listOf(
      FluidContextAction(label = if (recent.row.note.pinned) unpinLabel else pinLabel) {
        onTogglePinned(recent.row.note.id, !recent.row.note.pinned)
      },
      FluidContextAction(label = selectLabel) { selection.start(recent.row.note.id) },
      FluidContextAction(label = exportLabel) {
        exitSelectionAfterExport = false
        activeExportScope = ExportScope.Note(recent.row.note.id)
      },
      computerOnly.noteAction(recent.row.note.id, recent.row.note.folderId, recent.row.note.title),
      FluidContextAction(label = deleteLabel, destructive = true) { pendingDelete = recent },
    )
  }

  FluidScreen(
    title = stringResource(R.string.home_title),
    subtitle = null,
    // Il fondale: e' quello che il vetro delle card ha da rifrangere. Senza, il materiale non si
    // vede e la pagina torna quella grigia di prima.
    ambient = FluidAmbient(tone = FluidHeroTone.PrimaryToSecondary),
    isRefreshing = pull.isRefreshing,
    onRefresh = pull.onRefresh.takeUnless { selecting },
    toolbar = {
      if (selecting) {
        selection(
          state = selection.engineState,
          count = selectedCount,
          onSelectAll = if (visibleNotes.isNotEmpty()) ({ selection.selectAll(visibleNotes.keys) }) else null,
          onDone = selection::exit,
          placement = FluidSelectionBarPlacement.ReplacingTabBar,
          labels = selectionLabels,
        ) {
          if (anyPending) {
            button(
              id = "transcribe",
              icon = FluidIcons.Mic,
              label = transcribeLabel,
              caption = transcribeLabel,
              onClick = {
                onTranscribeSelected(selectedIds)
                selection.exit()
              },
            )
          }
          button(
            id = "export",
            icon = FluidIcons.IosShare,
            label = exportLabel,
            caption = exportLabel,
            enabled = selectedCount > 0,
            onClick = {
              exitSelectionAfterExport = true
              activeExportScope = ExportScope.Notes(selectedIds.toList(), selectionExportTitle)
            },
          )
          button(
            id = "delete",
            icon = FluidIcons.Delete,
            label = deleteLabel,
            caption = deleteLabel,
            role = FluidButtonRole.Destructive,
            placement = FluidToolbarPlacement.BottomBar,
            enabled = selectedCount > 0,
            onClick = { pendingDeleteSelection = selectedIds.toSet() },
          )
        }
      } else {
        // Sul telefono la ricerca stava solo in «Altro»: e' la cosa che si cerca dalla home.
        button(id = "search", icon = FluidIcons.Search, label = searchTitle, onClick = onSearch)
        // Wave B · «Registra» a un tocco, come la scorciatoia dell'icona dell'app.
        button(id = "record", icon = FluidIcons.Mic, label = recordLabel, onClick = onRecord)
        button(id = "import", icon = FluidIcons.Add, label = importLabel, onClick = onImport)
        overflow {
          button(id = "scan-doc", icon = FluidIcons.DocumentScanner, label = scanLabel, onClick = onScanDocument)
          if (!state.isEmpty) {
            button(id = "select", icon = FluidIcons.CheckCircle, label = selectLabel, onClick = { selection.start() })
          }
        }
      }
    },
  ) {
    // La fascia: un fatto solo, e il tocco apre le statistiche. Le tessere stanno nel foglio, non due volte qui.
    if (!selecting && !state.loading && !state.isEmpty) {
      item(key = "summary") { HomeSummaryBand(state = state, onOpenStats = { showingStats = true }) }
    }

    // Una versione nuova: e' l'unico modo in cui la trova chi non apre lo store.
    if (!selecting && updateCard != null) {
      item(key = "update") { updateCard() }
    }

    if (state.isEmpty) {
      // Anche a Home vuota la sincronizzazione ferma si dice: e' spesso il motivo per cui e' vuota.
      syncAttention?.takeUnless { selecting }?.let { attention ->
        item(key = "sync-attention") {
          SyncAttentionRow(attention = attention, offer = syncOffer, onClick = { onSyncClick(attention) }, onDismiss = onDismissSyncOffer)
        }
      }
      item {
        FluidEmptyState(
          title = stringResource(R.string.home_empty_title),
          detail = stringResource(R.string.home_empty_detail),
          actionLabel = importLabel,
          onAction = onImport,
        )
      }
    } else {
      // 1 · Riprendi.
      state.resume?.takeUnless { selecting }?.let { card ->
        item(key = "resume") {
          ResumeMiniPlayer(
            card = card,
            wave = resumeWave,
            onResume = { onResumeSession(card.sessionId) },
            contextActions = { listOf(FluidContextAction(label = hideLabel) { onDismissResume() }) },
          )
        }
      }

      // 2 · La sincronizzazione ferma (un altro account, l'accesso scaduto) o l'offerta a un tocco (B4, Wave A).
      syncAttention?.takeUnless { selecting }?.let { attention ->
        item(key = "sync-attention") {
          SyncAttentionRow(attention = attention, offer = syncOffer, onClick = { onSyncClick(attention) }, onDismiss = onDismissSyncOffer)
        }
      }

      // 3 · Da fare.
      if (state.todo.isNotEmpty()) {
        val shownTodo = if (todoExpanded) state.todo + state.todoRest else state.todo
        item(key = "todo-header") {
          FluidSectionHeader(
            title = stringResource(R.string.home_section_todo),
            detail = if (state.todoCount > shownTodo.size) {
              stringResource(R.string.home_todo_more, shownTodo.size, state.todoCount)
            } else {
              null
            },
          )
        }
        item(key = "todo") {
          Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.testTag(HomeTags.TODO)) {
            NoteGroup(notes = shownTodo, onOpenNote = onOpenNote, contextActions = noteContextActions, selection = selection)
            if (state.todoRest.isNotEmpty()) {
              FluidButton(
                text = if (todoExpanded) stringResource(R.string.home_todo_less) else stringResource(R.string.home_todo_all, state.todoCount),
                onClick = { todoExpanded = !todoExpanded },
                style = FluidButtonStyle.Plain,
                fillWidth = true,
              )
            }
            if (state.canTranscribeAll && !selecting) {
              FluidButton(
                text = stringResource(R.string.home_todo_transcribe_all),
                onClick = onTranscribeAll,
                style = FluidButtonStyle.Tinted,
                fillWidth = true,
                leading = { Icon(FluidIcons.Mic, contentDescription = null) },
              )
            }
          }
        }
      }

      // 4 · Ultime note.
      if (state.recent.isNotEmpty()) {
        item(key = "recent-header") { FluidSectionHeader(title = stringResource(R.string.home_section_recent)) }
        item(key = "recent") {
          // Aperte tutte le «Da fare», le stesse note non si ripetono sotto.
          val recent = if (todoExpanded) {
            val inTodo = state.todoRest.mapTo(HashSet()) { it.row.note.id }
            state.recent.filterNot { it.row.note.id in inTodo }
          } else {
            state.recent
          }
          Box(Modifier.testTag(HomeTags.RECENT)) {
            NoteGroup(notes = recent, onOpenNote = onOpenNote, contextActions = noteContextActions, selection = selection)
          }
        }
      }
    }
  }

  if (rememberOnceOpened(showingStats)) {
    HomeStatsSheet(
      visible = showingStats,
      state = state,
      onOpenJobs = {
        showingStats = false
        onOpenJobs()
      },
      onDismiss = { showingStats = false },
    )
  }

  if (rememberOnceOpened(activeExportScope != null)) {
    exportSheet(activeExportScope) {
      val shouldExit = exitSelectionAfterExport
      activeExportScope = null
      exitSelectionAfterExport = false
      if (shouldExit) selection.exit()
    }
  }

  pendingDeleteSelection?.let { ids ->
    ConfirmDeleteNotes(
      count = ids.size,
      onConfirm = {
        onDeleteNotes(ids)
        selection.exit()
      },
      onDismiss = { pendingDeleteSelection = null },
    )
  }

  pendingDelete?.let { recent ->
    FluidAlert(
      onDismissRequest = { pendingDelete = null },
      title = stringResource(R.string.note_delete_title, recent.row.note.title),
      message = stringResource(R.string.note_delete_message),
      actions = listOf(
        FluidAlertAction(
          label = deleteLabel,
          emphasis = FluidAlertAction.Emphasis.Destructive,
          onClick = {
            onDeleteNote(recent.row.note.id)
            pendingDelete = null
          },
        ),
        FluidAlertAction(label = stringResource(R.string.action_cancel), onClick = { pendingDelete = null }),
      ),
    )
  }
}

/**
 * Wave B · La fascia in cima: un fatto solo (quante note), sul colore pieno della pagina. Un tocco apre le
 * Statistiche: i numeri ci sono tutti, ma in un foglio, non in testa a ogni apertura della Home.
 */
@Composable
private fun HomeSummaryBand(state: HomeUiState, onOpenStats: () -> Unit) {
  val openLabel = stringResource(R.string.home_band_open_stats)
  val label = pluralStringResource(R.plurals.home_hero_notes, state.noteCount, state.noteCount)
  FluidHeroBand(
    tone = FluidHeroTone.PrimaryToSecondary,
    eyebrow = stringResource(R.string.home_band_eyebrow),
    value = state.noteCount.toString(),
    label = label,
    icon = FluidIcons.AutoAwesome,
    modifier = Modifier
      .testTag(HomeTags.SUMMARY)
      .fluidPressable(onClick = onOpenStats, feedback = FluidPressFeedback.Expand, role = Role.Button)
      .clearAndSetSemantics { contentDescription = "${state.noteCount} $label. $openLabel" },
    trailing = { Icon(FluidIcons.ChevronRight, contentDescription = null) },
  )
}

/**
 * Wave B · «Riprendi»: il mini-lettore dell'ultima lezione ascoltata. La nota, il giorno e il minuto, l'avanzamento —
 * l'onda vera se i `.fluidwave` sono gia' qui, altrimenti una barra pulita — quanto manca e il tasto per ripartire.
 * Niente scaricamenti: l'onda di una lezione che sta solo sul computer di casa non c'e', e basta la barra.
 */
@Composable
private fun ResumeMiniPlayer(
  card: ResumeCard,
  wave: FluidAudioEnvelope?,
  onResume: () -> Unit,
  contextActions: () -> List<FluidContextAction>,
) {
  val day = Dates.parseOrNull(card.sessionDate)?.let { Formats.relativeDate(it) } ?: card.sessionDate
  val lesson = if (card.sessionTitle.isBlank()) day else "${card.sessionTitle} · $day"
  val remainingLabel = stringResource(R.string.home_resume_left, Formats.durationShort(card.remainingMs))
  val resumeLabel = stringResource(R.string.home_resume_play)
  val position = stringResource(R.string.home_resume_position, lesson, Formats.duration(card.positionMs))
  val progressDescription = stringResource(R.string.home_resume_progress, Formats.duration(card.positionMs), Formats.duration(card.durationMs))
  val currentActions by rememberUpdatedState(contextActions)
  Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag(HomeTags.RESUME)) {
    FluidSectionHeader(title = stringResource(R.string.home_resume_section))
    FluidListGroup {
      FluidListRow(
        title = card.noteTitle,
        subtitle = listOfNotNull(card.folder?.name, position).joinToString(" · "),
        tone = toneFromName(card.folder?.tone),
        leading = {
          Icon(
            imageVector = FluidIcons.Filled.PlayArrow,
            contentDescription = null,
            tint = folderVividColors(toneFromName(card.folder?.tone)).start,
          )
        },
        onClick = onResume,
        contextActions = { currentActions() },
      )
    }
    if (card.durationMs > 0) {
      // L'avanzamento e' detto a parole (TalkBack legge la frase, non le barre).
      Box(
        Modifier
          .fillMaxWidth()
          .semantics(mergeDescendants = true) { contentDescription = progressDescription },
      ) {
        if (wave != null) {
          Box(Modifier.fillMaxWidth().testTag(HomeTags.RESUME_WAVE).clearAndSetSemantics {}) {
            FluidAudioWaveform(
              envelope = wave,
              position = { card.positionMs },
              onSeek = {},
              durationMillis = card.durationMs,
              enabled = false,
            )
          }
        } else {
          Box(Modifier.fillMaxWidth().height(12.dp).testTag(HomeTags.RESUME_PROGRESS).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
            FluidProgressBar(progress = { card.progress }, modifier = Modifier.fillMaxWidth())
          }
        }
      }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(
        text = remainingLabel,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f),
      )
      FluidButton(
        text = resumeLabel,
        onClick = onResume,
        style = FluidButtonStyle.Tinted,
        leading = { Icon(FluidIcons.Filled.PlayArrow, contentDescription = null) },
      )
    }
  }
}

/**
 * B4 · La riga della sincronizzazione. Per gli stati fermi il tocco apre la pagina Sincronizzazione; per
 * l'offerta accende la sincronizzazione con Account Pampa subito, da qui ([HomeViewModel.enableSync]): la
 * riga dice «Collegamento…» mentre lavora e, se non va, perche'. L'offerta si toglie tenendo premuto
 * («Nascondi»); gli stati fermi no, finche' non si risolvono.
 */
@Composable
internal fun SyncAttentionRow(
  attention: SyncAttention,
  offer: SyncOfferState,
  onClick: () -> Unit,
  onDismiss: () -> Unit,
) {
  val hide = stringResource(R.string.home_resume_hide)
  val offerError = if (attention == SyncAttention.OFFER_ENABLE) {
    dev.pampa.pampanotes.ui.settings.pampaAuthErrorText(offer.failure, offer.detail)
  } else {
    null
  }
  val (title, tone) = when (attention) {
    SyncAttention.FOREIGN_ACCOUNT -> stringResource(R.string.home_sync_foreign) to FluidTone.Warning
    SyncAttention.AUTH_FAILED -> stringResource(R.string.home_sync_auth) to FluidTone.Warning
    SyncAttention.OFFER_ENABLE -> stringResource(R.string.home_sync_offer) to if (offerError != null) FluidTone.Warning else FluidTone.Primary
  }
  val subtitle = when {
    attention != SyncAttention.OFFER_ENABLE -> ""
    offer.working -> stringResource(R.string.home_sync_offer_working)
    offerError != null -> offerError
    else -> ""
  }
  FluidListGroup(modifier = Modifier.testTag(HomeTags.SYNC)) {
    FluidListRow(
      title = title,
      subtitle = subtitle,
      tone = tone,
      leading = { Icon(imageVector = FluidIcons.Sync, contentDescription = null) },
      onClick = { if (!(attention == SyncAttention.OFFER_ENABLE && offer.working)) onClick() },
      contextActions = if (attention == SyncAttention.OFFER_ENABLE) {
        { listOf(FluidContextAction(label = hide) { onDismiss() }) }
      } else {
        null
      },
    )
  }
}

/**
 * Un gruppo di note, una riga ciascuna e calma: il titolo, e sotto «Materia · ieri». A sinistra l'icona nel colore
 * della materia; a destra un badge **solo** se c'e' qualcosa da fare (un lavoro in corso, «Da trascrivere», in
 * trascrizione altrove). Prima ogni riga impilava sei segnali (occhiello, conteggi, data, fissata, durata, badge).
 */
@Composable
private fun NoteGroup(
  notes: List<RecentNote>,
  onOpenNote: (String) -> Unit,
  contextActions: (RecentNote) -> List<FluidContextAction>,
  /** Aperta, il tocco sceglie invece di aprire e il segno prende il posto dell'icona della materia. */
  selection: SelectionState,
) {
  val pinned = stringResource(R.string.note_pinned)
  FluidListGroup {
    notes.forEachIndexed { index, recent ->
      if (index > 0) FluidListDivider()
      val note = recent.row.note
      val checked = note.id in selection
      FluidListRow(
        title = note.title,
        subtitle = calmSubtitle(recent.folder?.name, Formats.relativeDate(note.updatedAt), pinned.takeIf { note.pinned }),
        tone = if (checked) FluidTone.Primary else toneFromName(recent.folder?.tone),
        badge = actionBadge(recent),
        // L'icona nel colore della materia, come la sua tessera: la riga e' compatta, ma Storia si
        // riconosce ancora a colpo d'occhio.
        leading = {
          if (selection.active) {
            SelectionMark(checked)
          } else {
            Icon(
              imageVector = folderIconOf(recent.folder?.icon),
              contentDescription = null,
              tint = folderVividColors(toneFromName(recent.folder?.tone)).start,
            )
          }
        },
        onClick = {
          if (selection.active) selection.toggle(note.id)
          else {
            NavPreviewCache.putNote(note, recent.folder, personal = false)
            onOpenNote(note.id)
          }
        },
        contextActions = if (selection.active) null else ({ contextActions(recent) }),
      )
    }
  }
}

/** «Fissata · Storia · ieri», «Storia · ieri», o solo «ieri» per una nota senza materia. Pura. */
internal fun calmSubtitle(folder: String?, date: String, pinned: String?): String =
  listOfNotNull(pinned, folder?.takeIf { it.isNotBlank() }, date.takeIf { it.isNotBlank() }).joinToString(" · ")

/**
 * Il badge di una nota, solo quando c'e' un'azione vera: un lavoro in corso (lo si puo' seguire), lezioni da
 * trascrivere, o un altro dispositivo che le sta trascrivendo (per non rifarle). La durata non e' un'azione.
 */
@Composable
private fun actionBadge(recent: RecentNote): (@Composable () -> Unit)? {
  val job = recent.job
  val (label, tone) = when {
    job != null -> jobBadgeLabel(job) to FluidTone.Primary
    recent.toTranscribe > 0 -> stringResource(R.string.note_to_transcribe) to FluidTone.Warning
    // Tutto quello che mancava lo sta trascrivendo un altro dispositivo: e' in corso, non da fare.
    recent.elsewhere != null && recent.elsewhere.untranscribed > 0 ->
      stringResource(R.string.transcribing_elsewhere, recent.elsewhere.device) to FluidTone.Primary
    else -> return null
  }
  return { FluidStatusBadge(label = label, tone = tone) }
}

/**
 * Wave B · Le **Statistiche**, dalla fascia della Home: i contatori dell'archivio (note, materie, registrazioni, ore,
 * parole, lavori in corso) e «Le tue trascrizioni». Gli stessi numeri veri di prima, contati su tutto l'archivio
 * della scuola (vedi [HomeStats]); solo non piu' in testa alla pagina.
 */
@Composable
private fun HomeStatsSheet(
  visible: Boolean,
  state: HomeUiState,
  onOpenJobs: () -> Unit,
  onDismiss: () -> Unit,
) {
  val openState = rememberUpdatedState(visible)
  FluidGlassModalPortal(
    visible = visible,
    onDismissRequest = { if (openState.value) onDismiss() },
    presentation = FluidGlassModalPresentation.FullScreen,
    paneTitle = stringResource(R.string.home_stats_title),
    footer = {
      PageActions {
        FluidButton(
          text = stringResource(R.string.action_close),
          onClick = { if (openState.value) onDismiss() },
          style = FluidButtonStyle.Plain,
          fillWidth = true,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    },
  ) {
    // Il portale a tutto schermo scorre gia' da solo: un corpo scorrevole dentro crasha.
    SheetBody(scrollable = false, modifier = Modifier.testTag(HomeTags.STATS_SHEET)) {
      FluidSectionHeader(title = stringResource(R.string.home_stats_title))
      val tiles = homeCounterTiles(state)
      TileGrid(tiles)
      if (state.activeJobs > 0) {
        FluidListGroup {
          FluidListRow(
            title = stringResource(R.string.home_metric_jobs),
            subtitle = "",
            meta = state.activeJobs.toString(),
            onClick = onOpenJobs,
          )
        }
      }
      if (!state.stats.transcription.isEmpty) {
        FluidSectionHeader(title = stringResource(R.string.home_stats_section))
        TileGrid(transcriptionTiles(state.stats.transcription))
      }
    }
  }
}

@Composable
private fun TileGrid(tiles: List<StatTile>) {
  Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    tiles.chunked(2).forEach { row ->
      Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        row.forEach { tile ->
          FluidMetricTile(
            label = tile.label,
            value = tile.value,
            detail = tile.detail,
            tone = tile.tone,
            modifier = Modifier.weight(1f),
          )
        }
        if (row.size == 1) Box(Modifier.weight(1f))
      }
    }
  }
}

/** Una tessera delle Statistiche, gia' scritta. */
private data class StatTile(val label: String, val value: String, val detail: String, val tone: FluidTone = FluidTone.Neutral)

@Composable
private fun homeCounterTiles(state: HomeUiState): List<StatTile> = buildList {
  add(StatTile(label = stringResource(R.string.home_stats_notes), value = state.noteCount.toString(), detail = ""))
  add(
    StatTile(
      // «1 Materia», non «1 Materie»: l'etichetta segue il numero.
      label = pluralStringResource(R.plurals.home_metric_folders, state.folderCount),
      value = state.folderCount.toString(),
      detail = "",
    ),
  )
  add(StatTile(label = stringResource(R.string.home_stats_recordings), value = state.recordingCount.toString(), detail = ""))
  if (state.stats.audioMs >= 60_000) {
    add(StatTile(label = stringResource(R.string.home_metric_hours), value = Formats.durationShort(state.stats.audioMs), detail = ""))
  }
  if (state.stats.words > 0) {
    add(StatTile(label = stringResource(R.string.home_metric_words), value = Formats.compact(state.stats.words), detail = ""))
  }
  if (state.stats.lessonDays > 0) {
    add(StatTile(label = stringResource(R.string.home_stats_days), value = state.stats.lessonDays.toString(), detail = ""))
  }
}

@Composable
private fun transcriptionTiles(stats: TranscriptionStats): List<StatTile> = buildList {
  // Sempre, quando c'e' almeno una lezione: e' la tessera che fa esistere la sezione (vedi
  // [TranscriptionStats.isEmpty]), e un titolo senza tessere sotto sarebbe una promessa vuota.
  if (stats.lessons > 0) {
    add(
      StatTile(
        label = stringResource(R.string.home_stats_transcribed_label),
        value = Formats.durationShort(stats.transcribedMs),
        detail = pluralStringResource(
          R.plurals.home_stats_transcribed_detail,
          stats.lessons,
          StatsFormat.count(stats.words),
          stats.lessons,
        ),
      ),
    )
  }
  stats.speed?.let { speed ->
    add(
      StatTile(
        label = stringResource(R.string.home_stats_speed_label),
        value = StatsFormat.factor(speed.average),
        // Le corse arrivano da tutti i dispositivi: il record fatto altrove dice dove.
        detail = speed.bestElsewhere.let { elsewhere ->
          when {
            speed.runs > 1 && elsewhere != null ->
              stringResource(R.string.home_stats_speed_detail_elsewhere, StatsFormat.factor(speed.best), elsewhere)
            speed.runs > 1 -> stringResource(R.string.home_stats_speed_detail, StatsFormat.factor(speed.best))
            elsewhere != null -> stringResource(R.string.home_stats_speed_detail_single_elsewhere, elsewhere)
            else -> stringResource(R.string.home_stats_speed_detail_single)
          }
        },
        tone = FluidTone.Primary,
      ),
    )
  }
  stats.fastestPace?.let { pace ->
    add(
      StatTile(
        label = stringResource(R.string.home_stats_pace_label),
        value = stringResource(R.string.home_stats_pace_value, pace.wordsPerMinute),
        detail = stringResource(R.string.home_stats_pace_detail, pace.session.displayTitle),
      ),
    )
  }
  stats.longest?.let { lesson ->
    val date = runCatching { LocalDate.parse(lesson.sessionDate) }.getOrNull()
    add(
      StatTile(
        label = stringResource(R.string.home_stats_longest_label),
        value = Formats.durationShort(lesson.lessonMs),
        detail = date?.let { stringResource(R.string.home_stats_longest_detail, lesson.displayTitle, Formats.relativeDate(it)) }
          ?: lesson.displayTitle,
      ),
    )
  }
}
