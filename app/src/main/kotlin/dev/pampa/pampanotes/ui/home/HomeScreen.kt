package dev.pampa.pampanotes.ui.home

import dev.pampa.pampanotes.ui.common.jobBadgeLabel
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.account.AccountState
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidContextAction
import dev.antigravity.fluidengine.ui.fluid.FluidHero
import dev.antigravity.fluidengine.ui.fluid.FluidHeroMetric
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.icons.Add
import dev.antigravity.fluidengine.ui.fluid.icons.AutoAwesome
import dev.antigravity.fluidengine.ui.fluid.icons.CheckCircle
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
import dev.pampa.pampanotes.core.db.JobEntity
import dev.pampa.pampanotes.core.db.NoteRow
import dev.pampa.pampanotes.core.export.ExportScope
import dev.pampa.pampanotes.core.model.Dates
import dev.pampa.pampanotes.core.stats.StatsFormat
import dev.pampa.pampanotes.core.stats.TranscriptionStats
import dev.pampa.pampanotes.core.stats.displayTitle
import dev.pampa.pampanotes.core.stats.lessonMs
import dev.pampa.pampanotes.ui.common.Formats
import dev.pampa.pampanotes.ui.common.HolesOfferCard
import dev.pampa.pampanotes.ui.common.HolesOfferViewModel
import dev.pampa.pampanotes.ui.common.NavPreviewCache
import dev.pampa.pampanotes.ui.common.TailscaleReminderCard
import dev.pampa.pampanotes.ui.common.TailscaleReminderViewModel
import dev.pampa.pampanotes.ui.common.folderIconOf
import dev.pampa.pampanotes.ui.common.jobStateLabel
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
 * La Home: prima quello che c'e' da fare, poi quello che hai scritto per ultimo.
 *
 * Non e' l'indice delle cartelle — quello e' la scheda accanto — ma il punto in cui si riprende in
 * mano il lavoro: la lezione che si stava ascoltando, le registrazioni ancora da trascrivere, e le
 * note in ordine di quando sono state scritte davvero (vedi `NoteDates`), non di quando sono
 * arrivate. Le righe sono quelle compatte di una lista raggruppata: venti note si scorrono con un
 * pollice, venti card con due righe d'anteprima no.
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
  viewModel: HomeViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val storeAccount by remember(context) { PampaAccount.state(context) }.collectAsStateWithLifecycle()
  val syncAttention = state.sync.attention(
    storeSignedIn = storeAccount is AccountState.SignedIn,
    isOfficialUrl = { url -> AccountSignIn.isOfficialSyncUrl(url) },
  )
  val syncOffer by viewModel.syncOffer.collectAsStateWithLifecycle()
  val updates: UpdateViewModel = hiltViewModel()
  val update by updates.state.collectAsStateWithLifecycle()
  val holes: HolesOfferViewModel = hiltViewModel()
  val holesOffer by holes.offer.collectAsStateWithLifecycle()
  val tailscale: TailscaleReminderViewModel = hiltViewModel()
  val tailscaleCard by tailscale.card.collectAsStateWithLifecycle()
  var pendingDelete by remember { mutableStateOf<RecentNote?>(null) }
  val computerOnly = rememberComputerOnly()
  var activeExportScope by remember { mutableStateOf<ExportScope?>(null) }
  var exitSelectionAfterExport by remember { mutableStateOf(false) }
  // Tirando giu' la home si sincronizza: quello che si e' fatto sull'altro dispositivo, adesso.
  val pull = rememberPullToSync()

  val pinLabel = stringResource(R.string.note_pin)
  val unpinLabel = stringResource(R.string.note_unpin)
  val deleteLabel = stringResource(R.string.action_delete)
  val exportLabel = stringResource(R.string.action_export)
  val importLabel = stringResource(R.string.action_import)
  val scanLabel = stringResource(R.string.note_scan_document)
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
        viewModel.togglePinned(recent.row.note.id, !recent.row.note.pinned)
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
                viewModel.transcribeSelected(selectedIds)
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
    if (!selecting) item {
      FluidHero(
        tone = FluidHeroTone.PrimaryToSecondary,
        eyebrow = stringResource(R.string.home_hero_eyebrow),
        value = state.noteCount.toString(),
        title = pluralStringResource(R.plurals.home_hero_notes, state.noteCount, state.noteCount),
        description = funDescription(state.stats, state.noteCount),
        icon = FluidIcons.AutoAwesome,
        metrics = buildList {
          add(
            FluidHeroMetric(
              // «1 Materia», non «1 Materie»: l'etichetta segue il numero.
              label = pluralStringResource(R.plurals.home_metric_folders, state.folderCount),
              value = state.folderCount.toString(),
            ),
          )
          if (state.stats.audioMs >= 60_000) {
            add(FluidHeroMetric(label = stringResource(R.string.home_metric_hours), value = Formats.durationShort(state.stats.audioMs)))
          }
          if (state.stats.words > 0) {
            add(FluidHeroMetric(label = stringResource(R.string.home_metric_words), value = Formats.compact(state.stats.words)))
          }
          if (state.activeJobs > 0) {
            add(
              FluidHeroMetric(
                label = stringResource(R.string.home_metric_jobs),
                value = state.activeJobs.toString(),
                onClick = onOpenJobs,
              ),
            )
          }
        },
      )
    }

    // Una versione nuova, sopra tutto il resto: e' l'unico modo in cui la trova chi non apre lo store.
    if (!selecting && update.supported && update.offerOnHome) {
      item(key = "update") { UpdateHomeCard(update, updates) }
    }

    // Lezioni ferme ad aspettare il computer, fuori casa con Tailscale spento: un tocco le fa partire.
    tailscaleCard?.takeUnless { selecting }?.let { card ->
      item(key = "tailscale") { TailscaleReminderCard(card, onTurnOn = tailscale::turnOn, onOpen = tailscale::open) }
    }

    // B4 · La sincronizzazione ferma (un altro account, l'accesso scaduto): una riga, e il tocco porta alla
    // pagina che la risolve. Mai accesa con lo Store collegato: il tocco la accende subito, qui.
    syncAttention?.takeUnless { selecting }?.let { attention ->
      item(key = "sync-attention") {
        SyncAttentionRow(
          attention = attention,
          offer = syncOffer,
          onClick = if (attention == SyncAttention.OFFER_ENABLE) ({ viewModel.enableSync(context) }) else onOpenSync,
          onDismiss = viewModel::dismissSyncOffer,
        )
      }
    }

    if (state.isEmpty) {
      item {
        FluidEmptyState(
          title = stringResource(R.string.home_empty_title),
          detail = stringResource(R.string.home_empty_detail),
          actionLabel = importLabel,
          onAction = onImport,
        )
      }
    } else {
      state.resume?.takeUnless { selecting }?.let { card ->
        item(key = "resume-header") { FluidSectionHeader(title = stringResource(R.string.home_resume_section)) }
        item(key = "resume") {
          ResumeRow(
            card = card,
            onClick = { onResumeSession(card.sessionId) },
            contextActions = { listOf(FluidContextAction(label = hideLabel) { viewModel.dismissResume() }) },
          )
        }
      }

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
          Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                onClick = viewModel::transcribeAll,
                style = FluidButtonStyle.Tinted,
                fillWidth = true,
                leading = { Icon(FluidIcons.Mic, contentDescription = null) },
              )
            }
          }
        }
      }

      // Le lezioni da rifare dopo la correzione dei buchi sono cose da fare anche loro: sotto «Da
      // fare», o al suo posto quando non c'e' altro.
      holesOffer?.takeUnless { selecting }?.let { found ->
        if (state.todo.isEmpty()) {
          item(key = "holes-header") { FluidSectionHeader(title = stringResource(R.string.home_section_todo)) }
        }
        item(key = "holes") {
          HolesOfferCard(offer = found, onRetranscribe = { holes.retranscribe(found) }, onDismiss = holes::dismiss)
        }
      }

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
          NoteGroup(notes = recent, onOpenNote = onOpenNote, contextActions = noteContextActions, selection = selection)
        }
      }

      if (!selecting) transcriptionStatsSection(state.stats.transcription)
    }
  }

  if (rememberOnceOpened(activeExportScope != null)) {
    ExportSheet(
      scope = activeExportScope,
      onDismiss = {
        val shouldExit = exitSelectionAfterExport
        activeExportScope = null
        exitSelectionAfterExport = false
        if (shouldExit) selection.exit()
      },
    )
  }

  pendingDeleteSelection?.let { ids ->
    ConfirmDeleteNotes(
      count = ids.size,
      onConfirm = {
        viewModel.deleteNotes(ids)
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
            viewModel.deleteNote(recent.row.note.id)
            pendingDelete = null
          },
        ),
        FluidAlertAction(label = stringResource(R.string.action_cancel), onClick = { pendingDelete = null }),
      ),
    )
  }
}

/**
 * B4 · La riga della sincronizzazione. Per gli stati fermi il tocco apre la pagina Sincronizzazione; per
 * l'offerta accende la sincronizzazione con Account Pampa subito, da qui ([HomeViewModel.enableSync]): la
 * riga dice «Collegamento…» mentre lavora e, se non va, perche'. L'offerta si toglie tenendo premuto
 * («Nascondi»); gli stati fermi no, finche' non si risolvono.
 */
@Composable
private fun SyncAttentionRow(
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
  FluidListGroup {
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
 * Un gruppo di note, una riga ciascuna: la materia nel suo colore sopra il titolo, una riga di
 * contenuto, la data vera, e a destra quello che conta adesso — il lavoro in corso, «Da
 * trascrivere», o quanto dura.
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
      val date = Formats.relativeDate(note.updatedAt)
      val checked = note.id in selection
      FluidListRow(
        title = note.title,
        subtitle = noteSubtitle(recent.row),
        eyebrow = recent.folder?.name,
        meta = if (note.pinned) "$pinned · $date" else date,
        tone = if (checked) FluidTone.Primary else toneFromName(recent.folder?.tone),
        badge = noteBadge(recent),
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

/**
 * La riga di contenuto: quante lezioni e quante fonti, o le prime parole per una nota di solo testo.
 * Una riga sola — l'anteprima di due righe era quello che rendeva la home lunga il doppio.
 */
@Composable
private fun noteSubtitle(row: NoteRow): String {
  val parts = buildList {
    if (row.sessionCount > 0) add(pluralStringResource(R.plurals.home_session_count, row.sessionCount, row.sessionCount))
    if (row.sourceCount > 0) add(pluralStringResource(R.plurals.note_source_count, row.sourceCount, row.sourceCount))
  }
  if (parts.isNotEmpty()) return parts.joinToString(" · ")
  return firstWords(row.note.body) ?: stringResource(R.string.note_text_only)
}

/** Le prime parole del corpo, senza i titoli Markdown, tagliate a una parola intera. */
private fun firstWords(body: String, maxChars: Int = 60): String? {
  val line = body.lineSequence().firstOrNull { it.isNotBlank() && !it.trimStart().startsWith("#") }?.trim() ?: return null
  if (line.length <= maxChars) return line
  val cut = line.take(maxChars).substringBeforeLast(' ').ifBlank { line.take(maxChars) }
  return "$cut…"
}

@Composable
private fun noteBadge(recent: RecentNote): (@Composable () -> Unit)? {
  val job = recent.job
  val row = recent.row
  val (label, tone) = when {
    job != null -> jobBadgeLabel(job) to FluidTone.Primary
    recent.toTranscribe > 0 -> stringResource(R.string.note_to_transcribe) to FluidTone.Warning
    // Tutto quello che mancava lo sta trascrivendo un altro dispositivo: e' in corso, non da fare.
    recent.elsewhere != null && recent.elsewhere.untranscribed > 0 ->
      stringResource(R.string.transcribing_elsewhere, recent.elsewhere.device) to FluidTone.Primary
    row.audioCount > 0 -> Formats.durationShort(row.audioDurationMs) to FluidTone.Neutral
    else -> return null
  }
  return { FluidStatusBadge(label = label, tone = tone) }
}


/**
 * «Riprendi ad ascoltare»: la nota, il giorno della lezione e il minuto, e quanto ne manca. Un
 * tocco apre la sessione e riparte da li'; tenendo premuto la si toglie.
 */
@Composable
private fun ResumeRow(
  card: ResumeCard,
  onClick: () -> Unit,
  contextActions: () -> List<FluidContextAction>,
) {
  val day = Dates.parseOrNull(card.sessionDate)?.let { Formats.relativeDate(it) } ?: card.sessionDate
  val lesson = if (card.sessionTitle.isBlank()) day else "${card.sessionTitle} · $day"
  val remaining = (card.durationMs - card.positionMs).coerceAtLeast(0)
  val remainingLabel = stringResource(R.string.home_resume_left, Formats.durationShort(remaining))
  val resumeLabel = stringResource(R.string.home_resume_play)
  FluidListGroup {
    FluidListRow(
      title = card.noteTitle,
      subtitle = stringResource(R.string.home_resume_position, lesson, Formats.duration(card.positionMs)),
      eyebrow = card.folder?.name,
      meta = stringResource(R.string.home_resume_listened, Formats.relativeDate(card.at)),
      tone = toneFromName(card.folder?.tone),
      badge = if (card.durationMs > 0) {
        { FluidStatusBadge(label = remainingLabel, tone = FluidTone.Info) }
      } else {
        null
      },
      leading = { Icon(imageVector = FluidIcons.Filled.PlayArrow, contentDescription = resumeLabel) },
      onClick = onClick,
      contextActions = contextActions,
    )
  }
}


/**
 * La frase sotto il numero grande: due cose vere e un po' divertenti sull'archivio.
 *
 * Le parole trascritte confrontate con qualcosa che si sa quanto e' — un romanzo sono novantamila
 * parole, una pagina trecento — e la materia piu' ascoltata. Al massimo due frasi: la terza e' un
 * bollettino. Quando non c'e' ancora niente da dire, resta la frase di sempre.
 */
@Composable
private fun funDescription(stats: HomeStats, noteCount: Int): String {
  val sentences = buildList {
    if (stats.words >= 3_000) {
      val comparison = if (stats.words >= 90_000) {
        val novels = (stats.words / 90_000).toInt()
        pluralStringResource(R.plurals.home_fun_novels, novels, novels)
      } else {
        val pages = (stats.words / 300).toInt()
        pluralStringResource(R.plurals.home_fun_pages, pages, pages)
      }
      add(stringResource(R.string.home_fun_words, Formats.spoken(stats.words), comparison))
    }
    stats.topSubject?.takeIf { it.durationMs >= 60_000 }?.let { top ->
      add(stringResource(R.string.home_fun_subject, top.name, Formats.durationShort(top.durationMs)))
    }
    if (size < 2 && stats.lessonDays >= 2) add(stringResource(R.string.home_fun_days, stats.lessonDays))
  }
  return sentences.take(2).joinToString(" ").ifEmpty {
    pluralStringResource(R.plurals.home_hero_description, noteCount)
  }
}

/** Una tessera della sezione «Le tue trascrizioni», gia' scritta. */
private data class StatTile(val label: String, val value: String, val detail: String, val tone: FluidTone = FluidTone.Neutral)

/**
 * «Le tue trascrizioni»: quante ore, quanto svelto, chi parla piu' veloce, la lezione piu' lunga.
 *
 * Quattro tessere al massimo, due per riga, e ognuna c'e' solo se ha qualcosa di vero da dire: la
 * velocita' finche' questo dispositivo non ha misurato niente non c'e', i record con una lezione
 * sola nemmeno. Una sezione senza tessere non ha neanche il titolo.
 */
private fun LazyListScope.transcriptionStatsSection(stats: TranscriptionStats) {
  if (stats.isEmpty) return
  item(key = "stats-header") { FluidSectionHeader(title = stringResource(R.string.home_stats_section)) }
  item(key = "stats-tiles") {
    val tiles = transcriptionTiles(stats)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
      tiles.chunked(2).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
          row.forEach { tile ->
            FluidMetricTile(
              label = tile.label,
              value = tile.value,
              detail = tile.detail,
              tone = tile.tone,
              glass = true,
              modifier = Modifier.weight(1f),
            )
          }
        }
      }
    }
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
        // La tessera della velocita' prende l'accento: e' il numero che la home non aveva.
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
