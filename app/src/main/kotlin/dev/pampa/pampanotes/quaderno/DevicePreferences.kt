package dev.pampa.pampanotes.quaderno

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.pampa.pampanotes.core.quaderno.backup.BackupReminder
import dev.pampa.pampanotes.core.quaderno.library.NoteSort
import dev.pampa.pampanotes.core.quaderno.library.OpenedNotes
import dev.pampa.pampanotes.core.quaderno.library.TrashClock
import dev.pampa.pampanotes.core.quaderno.model.PageFormat
import dev.pampa.pampanotes.core.quaderno.model.PageOrientation
import dev.pampa.pampanotes.core.quaderno.model.Paper
import dev.pampa.pampanotes.core.quaderno.model.PaperSpacing
import dev.pampa.pampanotes.core.quaderno.storage.TranscriptionPreferences
import dev.pampa.pampanotes.core.quaderno.transcription.LocalMode
import dev.pampa.pampanotes.quaderno.editor.PRINTED_HIGHLIGHTS
import java.util.UUID

/** N4b · Scelta del tema su questo dispositivo (Sistema di serie, Chiaro o Scuro). */
internal enum class ThemeChoice {
  SYSTEM,
  LIGHT,
  DARK,
  ;

  fun toEngineMode(): ThemeMode = when (this) {
    SYSTEM -> ThemeMode.SYSTEM
    LIGHT -> ThemeMode.LIGHT
    DARK -> ThemeMode.DARK
  }

  companion object {
    fun decode(raw: String?): ThemeChoice = entries.firstOrNull { it.name == raw } ?: SYSTEM
  }
}

/** N3/N4b · Disposizione delle note nella biblioteca su questo dispositivo (griglia di serie o elenco). */
internal enum class LibraryLayout {
  GRID,
  LIST,
  ;

  companion object {
    fun decode(raw: String?): LibraryLayout = entries.firstOrNull { it.name == raw } ?: GRID
  }
}

/** D49 / N6b · Scorrimento delle note a pagine: verticale continuo (di serie) oppure orizzontale «a libro». */
internal enum class PageScrollMode {
  CONTINUOUS,
  HORIZONTAL,
  ;

  companion object {
    fun decode(raw: String?): PageScrollMode = entries.firstOrNull { it.name == raw } ?: CONTINUOUS
  }
}

/** Lotto E (`ESPERIENZA.md:65`) · Azione rapida configurabile esposta direttamente nella ruota della S Pen. */
internal enum class WheelQuickAction {
  RULER,
  EYEDROPPER,
  LASSO,
  TAPE,
  ERASER,
  KEYBOARD,
  INSERT_SPACE,
  NEW_PAGE,
  ;

  companion object {
    fun decode(raw: String?): WheelQuickAction = entries.firstOrNull { it.name == raw } ?: RULER
  }
}

/**
 * Quello che questo dispositivo ricorda della biblioteca e non entra nelle note: quando è stata aperta ogni nota
 * («Tutte le note» e le recenti, D55), la vista griglia/elenco, le cartelle ripiegate nel cassetto, il tema, il
 * disegno col dito di serie e le anteprime accese dalle Impostazioni. Tenuto dal thread principale.
 */
internal class DevicePreferences(private val preferences: SharedPreferences) {
  var opened by mutableStateOf(OpenedNotes.decode(preferences.getString(OPENED, null)))
    private set

  /** M1 · Il tempo del cestino su questo dispositivo: da qui si contano i trenta giorni, non dall'orologio della nota. */
  var trashClock by mutableStateOf(TrashClock.decode(preferences.getString(TRASH_CLOCK, null)))
    private set

  fun updateTrash(clock: TrashClock) {
    if (clock == trashClock) return
    trashClock = clock
    preferences.edit { putString(TRASH_CLOCK, clock.encode()) }
  }

  /** Mostra la pillola dei tipi con fogli e presentazioni vuoti (Impostazioni → Anteprima). */
  var previewTypes by mutableStateOf(preferences.getBoolean(PREVIEW_TYPES, false))
    private set

  /** N4b · Tema dell'app e del foglio su questo dispositivo (di serie segue il sistema). */
  var theme by mutableStateOf(ThemeChoice.decode(preferences.getString(THEME, null)))
    private set

  /** N4b · Disegno col dito all'apertura di una nota (D22: spento di serie sul tablet con stilo). */
  var defaultDrawWithFinger by mutableStateOf(preferences.getBoolean(FINGER_DEFAULT, false))
    private set

  /** N3/N4b · Griglia (di serie) o elenco nella biblioteca. */
  var layout by mutableStateOf(LibraryLayout.decode(preferences.getString(LAYOUT, null)))
    private set

  /** The order of «Tutte le note», «Preferiti» and the tags. Null: the note opened last comes first (D55). */
  var viewSort by mutableStateOf(NoteSort.entries.firstOrNull { it.name == preferences.getString(VIEW_SORT, null) })
    private set
  var viewSortReversed by mutableStateOf(preferences.getBoolean(VIEW_SORT_REVERSED, false))
    private set

  fun chooseViewSort(sort: NoteSort?, reversed: Boolean) {
    viewSort = sort
    viewSortReversed = reversed
    preferences.edit { putString(VIEW_SORT, sort?.name); putBoolean(VIEW_SORT_REVERSED, reversed) }
  }

  /** The colour of the last words which were highlighted. */
  var textHighlight by mutableIntStateOf(preferences.getInt(TEXT_HIGHLIGHT, android.graphics.Color.YELLOW))
    private set

  fun chooseTextHighlight(color: Int) {
    if (textHighlight == color) return
    textHighlight = color
    preferences.edit { putInt(TEXT_HIGHLIGHT, color) }
  }

  /** The colour of the last words which were highlighted on a PDF. */
  var printedHighlight by mutableIntStateOf(preferences.getInt(PRINTED_HIGHLIGHT, PRINTED_HIGHLIGHTS.first().first))
    private set

  fun choosePrintedHighlight(color: Int) {
    if (printedHighlight == color) return
    printedHighlight = color
    preferences.edit { putInt(PRINTED_HIGHLIGHT, color) }
  }

  /** N4b · Cartelle con sottocartelle ripiegate nel cassetto/barra laterale. */
  var collapsedFolders by mutableStateOf(preferences.getStringSet(COLLAPSED_FOLDERS, null)?.toSet().orEmpty())
    private set

  /** N4b · Carta e passo di serie dalle Impostazioni (valgono in ogni cartella senza una scelta propria D24). */
  var defaultPaper by mutableStateOf(Paper.entries.firstOrNull { it.name == preferences.getString(DEFAULT_PAPER, null) } ?: Paper.PLAIN)
    private set

  var defaultSpacing by mutableIntStateOf(
    preferences.getInt(DEFAULT_SPACING, PaperSpacing.DEFAULT).takeIf { it in PaperSpacing.STEPS } ?: PaperSpacing.DEFAULT,
  )
    private set

  /** D49 / N6b · Scorrimento delle note a pagine: continuo verticale (di serie) o orizzontale a libro. */
  var pageScrollMode by mutableStateOf(PageScrollMode.decode(preferences.getString(PAGE_SCROLL_MODE, null)))
    private set

  /** N6b · Tocco rapido con 2 dita = Annulla, 3 dita = Ripeti (attivo di serie). */
  var fingerTapUndo by mutableStateOf(preferences.getBoolean(FINGER_TAP_UNDO, true))
    private set

  /** U02 / N6b · Modalità mancini: barra di scorrimento a sinistra, ruota e comandi rapidi per mano sinistra. */
  var leftHanded by mutableStateOf(preferences.getBoolean(LEFT_HANDED, false))
    private set

  /** T16 · Movimento ridotto: sostituisce molle e dissolvenze del foglio e della ruota con cambi istantanei. */
  var reducedMotion by mutableStateOf(preferences.getBoolean(REDUCED_MOTION, false))
    private set

  /** Q9c · Data/esito dell'ultimo backup locale cifrato verificato (mai la passphrase!). */
  var lastBackupVerified by mutableStateOf(preferences.getString(LAST_BACKUP_VERIFIED, null))
    private set

  /** Epoch ms of the most recent created/known backup version, null if never recorded on this device. */
  var lastBackupAt by mutableStateOf(preferences.getLong(LAST_BACKUP_AT, 0L).takeIf { it > 0L })
    private set

  /** Epoch ms until which the quiet backup reminder is snoozed. */
  var backupReminderSnoozedUntil by mutableStateOf(preferences.getLong(BACKUP_REMINDER_SNOOZED_UNTIL, 0L).coerceAtLeast(0L))
    private set

  /** Last page format picked in «Nuova nota a pagine» from the library. */
  var lastPagedFormat by mutableStateOf(decodePagedFormat(preferences.getString(LAST_PAGED_FORMAT, null)))
    private set

  /** Lotto E · Azione rapida configurabile nella ruota S Pen (`ESPERIENZA.md:65`). */
  var wheelQuickAction by mutableStateOf(WheelQuickAction.decode(preferences.getString(WHEEL_QUICK_ACTION, null)))
    private set

  /** Lotto E · Proporzione del pannello principale nello schermo diviso con nota affiancata (`0.35f..0.65f`). */
  var splitRatio by mutableStateOf(
    preferences.getFloat(SPLIT_RATIO, 0.56f).takeIf { it.isFinite() }?.coerceIn(0.35f, 0.65f) ?: 0.56f,
  )
    private set

  /** Lotto F (Q7) · Preferenze locali di trascrizione (solo coda locale durevole; 0 rete). */
  var transcribeOnPc by mutableStateOf(preferences.getBoolean(TRANSCRIBE_ON_PC, true))
    private set

  var transcribeLocalMode by mutableStateOf(
    LocalMode.entries.firstOrNull { it.name == preferences.getString(TRANSCRIBE_LOCAL_MODE, null) } ?: LocalMode.OFF,
  )
    private set

  /** M6 · Snapshot atomico volatile letto dai thread IO di `NotebookStore` senza accoppiarsi allo stato Compose. */
  @Volatile
  private var transcriptionSnapshot = TranscriptionPreferences(
    paired = false,
    pc = transcribeOnPc,
    local = transcribeLocalMode,
  )

  /** Lotto F (Q9c) · URI SAF ed etichetta leggibile della cartella backup locale persistita. */
  var backupTreeUri by mutableStateOf(preferences.getString(BACKUP_TREE_URI, null))
    private set

  var backupTreeLabel by mutableStateOf(preferences.getString(BACKUP_TREE_LABEL, null))
    private set

  fun open(id: String, now: Long = System.currentTimeMillis()) {
    opened = opened.record(id, now)
    preferences.edit { putString(OPENED, opened.encode()) }
  }

  /** N4b · Dimentica l'ordine delle note recenti su questo dispositivo. */
  fun clearRecent() {
    opened = OpenedNotes()
    preferences.edit { remove(OPENED) }
  }

  /** Dimentica le note che non ci sono più (eliminate per sempre, arrivate e poi tolte). */
  fun keepOnly(ids: Set<String>) {
    val kept = opened.retain(ids)
    if (kept == opened) return
    opened = kept
    preferences.edit { putString(OPENED, opened.encode()) }
  }

  fun showPreviewTypes(enabled: Boolean) {
    previewTypes = enabled
    preferences.edit { putBoolean(PREVIEW_TYPES, enabled) }
  }

  fun chooseTheme(choice: ThemeChoice) {
    if (theme == choice) return
    theme = choice
    preferences.edit { putString(THEME, choice.name) }
  }

  fun chooseDrawWithFinger(enabled: Boolean) {
    fingerExplained()
    if (defaultDrawWithFinger == enabled) return
    defaultDrawWithFinger = enabled
    preferences.edit { putBoolean(FINGER_DEFAULT, enabled) }
  }

  private var fingerOffered = preferences.getBoolean(FINGER_OFFERED, false)

  /** Whoever has a pen in hand, or has already chosen, does not need to be told how a finger writes. */
  fun fingerExplained() {
    if (fingerOffered) return
    fingerOffered = true
    preferences.edit { putBoolean(FINGER_OFFERED, true) }
  }

  /** A finger went over the sheet and the sheet scrolled. True once, the first time that somebody could have wanted to write. */
  fun offerFingerDrawing(): Boolean {
    if (defaultDrawWithFinger || fingerOffered) return false
    fingerExplained()
    return true
  }

  fun chooseLayout(next: LibraryLayout) {
    if (layout == next) return
    layout = next
    preferences.edit { putString(LAYOUT, next.name) }
  }

  fun toggleFolderCollapsed(id: String) {
    val next = if (id in collapsedFolders) collapsedFolders - id else collapsedFolders + id
    collapsedFolders = next
    preferences.edit { putStringSet(COLLAPSED_FOLDERS, next) }
  }

  /** Assicura che gli antenati della cartella visitata siano espansi nel cassetto. */
  fun expandAncestors(ancestors: Iterable<String>) {
    val next = collapsedFolders - ancestors.toSet()
    if (next == collapsedFolders) return
    collapsedFolders = next
    preferences.edit { putStringSet(COLLAPSED_FOLDERS, next) }
  }

  /** L1 · Dimentica cartelle eliminate definitivamente dall'insieme ripiegato. */
  fun retainCollapsed(validFolderIds: Set<String>) {
    val next = collapsedFolders.intersect(validFolderIds)
    if (next == collapsedFolders) return
    collapsedFolders = next
    preferences.edit { putStringSet(COLLAPSED_FOLDERS, next) }
  }

  fun chooseDefaultPaper(paper: Paper) {
    if (defaultPaper == paper) return
    defaultPaper = paper
    preferences.edit { putString(DEFAULT_PAPER, paper.name) }
  }

  fun chooseDefaultSpacing(spacing: Int) {
    require(spacing in PaperSpacing.STEPS)
    if (defaultSpacing == spacing) return
    defaultSpacing = spacing
    preferences.edit { putInt(DEFAULT_SPACING, spacing) }
  }

  fun choosePageScrollMode(mode: PageScrollMode) {
    if (pageScrollMode == mode) return
    pageScrollMode = mode
    preferences.edit { putString(PAGE_SCROLL_MODE, mode.name) }
  }

  fun chooseFingerTapUndo(enabled: Boolean) {
    if (fingerTapUndo == enabled) return
    fingerTapUndo = enabled
    preferences.edit { putBoolean(FINGER_TAP_UNDO, enabled) }
  }

  fun chooseLeftHanded(enabled: Boolean) {
    if (leftHanded == enabled) return
    leftHanded = enabled
    preferences.edit { putBoolean(LEFT_HANDED, enabled) }
  }

  fun chooseReducedMotion(enabled: Boolean) {
    if (reducedMotion == enabled) return
    reducedMotion = enabled
    preferences.edit { putBoolean(REDUCED_MOTION, enabled) }
  }

  fun recordBackupVerified(label: String) {
    lastBackupVerified = label
    preferences.edit { putString(LAST_BACKUP_VERIFIED, label) }
  }

  /** Called after CREATE: always records the backup version timestamp and clears any active snooze. */
  fun recordBackupCreated(label: String, createdAt: Long) {
    lastBackupVerified = label
    val validAt = createdAt.takeIf { it > 0L }
    if (validAt != null) lastBackupAt = validAt
    backupReminderSnoozedUntil = 0L
    preferences.edit {
      putString(LAST_BACKUP_VERIFIED, label)
      if (validAt != null) putLong(LAST_BACKUP_AT, validAt)
      remove(BACKUP_REMINDER_SNOOZED_UNTIL)
    }
  }

  /** Called after VERIFY or RESTORE: updates the stored timestamp only when the version is newer (or previously unknown). */
  fun recordBackupSeen(label: String, createdAt: Long) {
    lastBackupVerified = label
    val previous = lastBackupAt
    val updatedAt = createdAt.takeIf { it > 0L && (previous == null || it > previous) }
    if (updatedAt != null) lastBackupAt = updatedAt
    preferences.edit {
      putString(LAST_BACKUP_VERIFIED, label)
      if (updatedAt != null) putLong(LAST_BACKUP_AT, updatedAt)
    }
  }

  fun snoozeBackupReminder(now: Long = System.currentTimeMillis()) {
    val until = now + BackupReminder.SNOOZE_DAYS * BackupReminder.DAY_MS
    backupReminderSnoozedUntil = until
    preferences.edit { putLong(BACKUP_REMINDER_SNOOZED_UNTIL, until) }
  }

  fun rememberPagedFormat(format: PageFormat, orientation: PageOrientation) {
    val normalized = if (format == PageFormat.SQUARE) PageOrientation.PORTRAIT else orientation
    val choice = format to normalized
    if (lastPagedFormat == choice) return
    lastPagedFormat = choice
    preferences.edit { putString(LAST_PAGED_FORMAT, "${format.name}:${normalized.name}") }
  }

  fun chooseWheelQuickAction(action: WheelQuickAction) {
    if (wheelQuickAction == action) return
    wheelQuickAction = action
    preferences.edit { putString(WHEEL_QUICK_ACTION, action.name) }
  }

  fun chooseSplitRatio(ratio: Float) {
    val clamped = ratio.takeIf { it.isFinite() }?.coerceIn(0.35f, 0.65f) ?: 0.56f
    if (kotlin.math.abs(splitRatio - clamped) < 1e-4f) return
    splitRatio = clamped
    preferences.edit { putFloat(SPLIT_RATIO, clamped) }
  }

  fun chooseTranscribeOnPc(enabled: Boolean) {
    if (transcribeOnPc == enabled) return
    transcribeOnPc = enabled
    transcriptionSnapshot = TranscriptionPreferences(paired = false, pc = enabled, local = transcribeLocalMode)
    preferences.edit { putBoolean(TRANSCRIBE_ON_PC, enabled) }
  }

  fun chooseTranscribeLocalMode(mode: LocalMode) {
    if (transcribeLocalMode == mode) return
    transcribeLocalMode = mode
    transcriptionSnapshot = TranscriptionPreferences(paired = false, pc = transcribeOnPc, local = mode)
    preferences.edit { putString(TRANSCRIBE_LOCAL_MODE, mode.name) }
  }

  fun transcriptionPreferences(paired: Boolean = false): TranscriptionPreferences =
    transcriptionSnapshot.copy(paired = paired)

  fun rememberBackupTree(uri: String, label: String?) {
    val cleanLabel = label?.trim()?.takeIf { it.isNotEmpty() }
    backupTreeUri = uri
    backupTreeLabel = cleanLabel
    preferences.edit {
      putString(BACKUP_TREE_URI, uri)
      if (cleanLabel != null) putString(BACKUP_TREE_LABEL, cleanLabel) else remove(BACKUP_TREE_LABEL)
    }
  }

  /** Written at once: whoever writes to a stick can be stopped by its cable. */
  val unfinishedBackups = object : UnfinishedBackups {
    private fun all() = preferences.getStringSet(UNFINISHED_BACKUPS, null).orEmpty()
    private fun entry(tree: String, id: UUID) = "$id $tree"
    override fun of(tree: String) = all().mapNotNullTo(linkedSetOf()) { line ->
      line.takeIf { it.substringAfter(' ') == tree }?.let { runCatching { UUID.fromString(it.substringBefore(' ')) }.getOrNull() }
    }
    override fun begun(tree: String, id: UUID) = preferences.edit(commit = true) { putStringSet(UNFINISHED_BACKUPS, all() + entry(tree, id)) }
    override fun settled(tree: String, id: UUID) = preferences.edit(commit = true) { putStringSet(UNFINISHED_BACKUPS, all() - entry(tree, id)) }
  }

  fun clearBackupTree() {
    if (backupTreeUri == null && backupTreeLabel == null) return
    backupTreeUri = null
    backupTreeLabel = null
    preferences.edit {
      remove(BACKUP_TREE_URI)
      remove(BACKUP_TREE_LABEL)
    }
  }

  private companion object {
    const val OPENED = "opened"
    const val PREVIEW_TYPES = "preview_types"
    const val TRASH_CLOCK = "trash_clock"
    const val THEME = "theme"
    const val FINGER_DEFAULT = "finger_default"
    const val FINGER_OFFERED = "finger_offered"
    const val VIEW_SORT = "view_sort"
    const val VIEW_SORT_REVERSED = "view_sort_reversed"
    const val TEXT_HIGHLIGHT = "text_highlight"
    const val PRINTED_HIGHLIGHT = "printed_highlight"
    const val LAYOUT = "layout"
    const val COLLAPSED_FOLDERS = "collapsed_folders"
    const val DEFAULT_PAPER = "default_paper"
    const val DEFAULT_SPACING = "default_spacing"
    const val PAGE_SCROLL_MODE = "page_scroll_mode"
    const val FINGER_TAP_UNDO = "finger_tap_undo"
    const val LEFT_HANDED = "left_handed"
    const val REDUCED_MOTION = "reduced_motion"
    const val LAST_BACKUP_VERIFIED = "last_backup_verified"
    const val LAST_BACKUP_AT = "last_backup_at"
    const val BACKUP_REMINDER_SNOOZED_UNTIL = "backup_reminder_snoozed_until"
    const val LAST_PAGED_FORMAT = "last_paged_format"
    const val WHEEL_QUICK_ACTION = "wheel_quick_action"
    const val SPLIT_RATIO = "split_ratio"
    const val TRANSCRIBE_ON_PC = "transcribe_on_pc"
    const val TRANSCRIBE_LOCAL_MODE = "transcribe_local_mode"
    const val BACKUP_TREE_URI = "backup_tree_uri"
    const val BACKUP_TREE_LABEL = "backup_tree_label"
    const val UNFINISHED_BACKUPS = "unfinished_backups"

    private fun decodePagedFormat(raw: String?): Pair<PageFormat, PageOrientation>? {
      if (raw.isNullOrBlank()) return null
      val parts = raw.split(':')
      if (parts.size != 2) return null
      val format = PageFormat.entries.firstOrNull { it.name == parts[0] } ?: return null
      val orientation = PageOrientation.entries.firstOrNull { it.name == parts[1] } ?: return null
      return format to if (format == PageFormat.SQUARE) PageOrientation.PORTRAIT else orientation
    }
  }
}
