package dev.pampa.pampanotes.security

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.antigravity.fluidengine.account.PampaAccount
import dev.antigravity.fluidengine.account.PampaStoreLinks
import dev.antigravity.fluidengine.account.ui.PampaAccountRow
import dev.antigravity.fluidengine.account.ui.openPampaAccountAction
import dev.antigravity.fluidengine.security.FluidAppLock
import dev.antigravity.fluidengine.security.FluidAppLockDefaults
import dev.antigravity.fluidengine.security.FluidAppLockState
import dev.antigravity.fluidengine.security.FluidLockedContent
import dev.antigravity.fluidengine.security.LocalFluidAppLock
import dev.antigravity.fluidengine.security.rememberFluidSystemAuthenticator
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidBackHandler
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.share.FluidShareOutcome
import dev.antigravity.fluidengine.vault.VaultAuthResult
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.db.FolderDao
import dev.pampa.pampanotes.core.db.NoteDao
import dev.pampa.pampanotes.core.repo.PersonalScope
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Stato di sblocco della sezione «Registrazioni» propagato nella composizione. */
val LocalRecordingsLock: ProvidableCompositionLocal<RecordingsLockState?> = staticCompositionLocalOf { null }

/** Vero quando la schermata figlia corrente appartiene a Registrazioni ed e' oscurata dalla guardia. */
val LocalPersonalContentLocked: ProvidableCompositionLocal<Boolean> = compositionLocalOf { false }

/**
 * Stato di sblocco in memoria per la protezione dedicata alla sola sezione «Registrazioni».
 *
 * Quando `PampaSettings.lockRecordingsSection` e' attivo, la sezione resta chiusa finche' l'utente
 * non si autentica con il dialogo di sistema (`FluidSystemAuthenticator`). Si richiude
 * automaticamente quando:
 *  - l'app passa in sottofondo (senza rotazione e fuori da un'uscita consentita con [allowLeaving]);
 *  - il blocco globale dell'app (`FluidAppLock`) entra in stato `Locked` o `Loading`.
 */
@Singleton
class RecordingsLockState internal constructor(
  private val appLock: FluidAppLock?,
  private val clock: () -> Long,
  private val scope: CoroutineScope,
) {

  @Inject
  constructor(
    @ApplicationContext context: Context,
    appLock: FluidAppLock,
  ) : this(
    appLock = appLock,
    clock = SystemClock::elapsedRealtime,
    scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
  ) {
    attachLifecycle(context)
  }

  private val _unlocked = MutableStateFlow(false)
  val unlocked: StateFlow<Boolean> = _unlocked.asStateFlow()

  private var startedActivities = 0
  private var changingConfig = false
  @Volatile private var hiddenAt: Long? = null
  @Volatile private var leaveUntil: Long = Long.MIN_VALUE
  @Volatile private var leftSinceAllowance = false

  init {
    appLock?.let { lock ->
      scope.launch {
        lock.state.collect { state ->
          if (state != FluidAppLockState.Unlocked) {
            _unlocked.value = false
          }
        }
      }
    }
  }

  fun unlock() {
    _unlocked.value = true
  }

  fun lock() {
    _unlocked.value = false
  }

  /**
   * Vero se l'app va considerata bloccata in questo momento anche quando nessuna Activity e' tornata
   * in primo piano (es. richieste in background del ponte firmato da PampAI o «Cerca in Pampa» dopo
   * la scadenza del timeout configurato su [FluidAppLock]).
   */
  fun isAppEffectivelyLocked(): Boolean {
    val lock = appLock ?: return false
    if (lock.state.value != FluidAppLockState.Unlocked) return true
    val settings = lock.settings.value
    if (!settings.enabled) return false
    val at = hiddenAt ?: return false
    val now = clock()
    val allowed = leftSinceAllowance && now <= leaveUntil
    if (allowed) return false
    val elapsed = (now - at).coerceAtLeast(0L)
    return elapsed >= settings.timeout.inWholeMilliseconds
  }

  /**
   * Vero solo se la sezione «Registrazioni» e' effettivamente sbloccata in questo istante.
   *
   * Anche quando l'app e' in sottofondo senza rientro (`onAppShown`), un'uscita consentita con
   * [allowLeaving] ormai scaduta o un blocco globale effettivamente attivo richiudono subito la
   * sezione (proteggendo ponte Aria, «Cerca in Pampa» e riproduzione in background).
   */
  fun isEffectivelyUnlocked(): Boolean {
    if (isAppEffectivelyLocked()) {
      _unlocked.value = false
      return false
    }
    if (!_unlocked.value) return false
    if (hiddenAt != null) {
      val now = clock()
      val allowed = leftSinceAllowance && now <= leaveUntil
      if (!allowed) {
        leaveUntil = Long.MIN_VALUE
        leftSinceAllowance = false
        _unlocked.value = false
        return false
      }
    }
    return true
  }

  /** Consente un'uscita temporanea (es. scelta file, condivisione, permesso) senza richiudere la sezione. */
  fun allowLeaving(within: Duration = FluidAppLockDefaults.LeaveAllowance) {
    leaveUntil = clock() + within.inWholeMilliseconds
    leftSinceAllowance = false
  }

  /** Revoca un permesso d'uscita concesso ma non piu' necessario. */
  fun cancelLeaving() {
    leaveUntil = Long.MIN_VALUE
    leftSinceAllowance = false
  }

  internal fun onAppHidden() {
    val now = clock()
    hiddenAt = now
    if (leaveUntil != Long.MIN_VALUE && now <= leaveUntil) {
      leftSinceAllowance = true
    } else {
      leaveUntil = Long.MIN_VALUE
      leftSinceAllowance = false
      _unlocked.value = false
    }
  }

  internal fun onAppShown() {
    hiddenAt = null
    val now = clock()
    val allowed = leftSinceAllowance && now <= leaveUntil
    if (leftSinceAllowance) leaveUntil = Long.MIN_VALUE
    leftSinceAllowance = false
    if (!allowed) {
      _unlocked.value = false
    }
  }

  internal fun onAppResumed() {
    if (leaveUntil != Long.MIN_VALUE && !leftSinceAllowance) {
      leaveUntil = Long.MIN_VALUE
    }
  }

  private fun attachLifecycle(context: Context) {
    val app = context.applicationContext as? Application ?: return
    app.registerActivityLifecycleCallbacks(
      object : Application.ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) {
          startedActivities++
          if (startedActivities == 1) {
            if (changingConfig) changingConfig = false else onAppShown()
          }
        }

        override fun onActivityStopped(activity: Activity) {
          startedActivities = (startedActivities - 1).coerceAtLeast(0)
          if (startedActivities == 0) {
            if (activity.isChangingConfigurations) changingConfig = true else onAppHidden()
          }
        }

        override fun onActivityResumed(activity: Activity) {
          onAppResumed()
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
      },
    )
  }
}

/** Autorizza un'uscita temporanea su entrambi i blocchi (app globale + sezione Registrazioni). */
fun allowLeavingApp(
  appLock: FluidAppLock?,
  recordingsLock: RecordingsLockState?,
  within: Duration = FluidAppLockDefaults.LeaveAllowance,
) {
  appLock?.allowLeaving(within)
  recordingsLock?.allowLeaving(within)
}

/** Revoca un'uscita temporanea inutilizzata su entrambi i blocchi. */
fun cancelLeavingApp(appLock: FluidAppLock?, recordingsLock: RecordingsLockState?) {
  appLock?.cancelLeaving()
  recordingsLock?.cancelLeaving()
}

/** Lancia un [Intent] esterno senza far scattare al ritorno ne' il blocco app ne' il blocco Registrazioni. */
fun startExternalSafe(
  context: Context,
  intent: Intent,
  appLock: FluidAppLock?,
  recordingsLock: RecordingsLockState? = null,
) {
  allowLeavingApp(appLock, recordingsLock)
  try {
    context.startActivity(intent)
  } catch (t: Throwable) {
    cancelLeavingApp(appLock, recordingsLock)
    throw t
  }
}

/** Lanciatore protetto per entrambi i blocchi (`FluidAppLock` e `RecordingsLockState`). */
class AppLockSafeLauncher<I> internal constructor(
  private val launcher: ManagedActivityResultLauncher<I, *>,
  private val appLock: () -> FluidAppLock?,
  private val recordingsLock: () -> RecordingsLockState?,
) {
  fun launch(input: I) {
    allowLeavingApp(appLock(), recordingsLock())
    try {
      launcher.launch(input)
    } catch (t: Throwable) {
      cancelLeavingApp(appLock(), recordingsLock())
      throw t
    }
  }
}

@Composable
fun <I, O> rememberAppLockSafeLauncher(
  contract: ActivityResultContract<I, O>,
  onResult: (O) -> Unit,
): AppLockSafeLauncher<I> {
  val appLock by rememberUpdatedState(LocalFluidAppLock.current)
  val recordingsLock by rememberUpdatedState(LocalRecordingsLock.current)
  val latestOnResult by rememberUpdatedState(onResult)
  val launcher = rememberLauncherForActivityResult(contract) { result ->
    cancelLeavingApp(appLock, recordingsLock)
    latestOnResult(result)
  }
  return remember(launcher) {
    AppLockSafeLauncher(launcher, appLock = { appLock }, recordingsLock = { recordingsLock })
  }
}

/** Finestra breve per il foglio di condivisione dell'engine (non rinnovata a `ON_RESUME`). */
private val SHARE_SHEET_LEAVE_WINDOW: Duration = 45.seconds

/**
 * Guardia per `FluidShareSheet`: concede una breve finestra d'uscita una sola volta all'apertura
 * del foglio (senza rinnovo automatico a `ON_RESUME`, cosi' premere Home ripetutamente non aggira
 * mai il blocco) e la revoca immediatamente se il foglio si chiude senza lanciare app esterne.
 */
class ShareSheetLockGuard internal constructor(
  private val appLock: () -> FluidAppLock?,
  private val recordingsLock: () -> RecordingsLockState?,
) {
  private var opened = false
  private var externalLaunched = false

  fun onOpened() {
    opened = true
    externalLaunched = false
    allowLeavingApp(appLock(), recordingsLock(), within = SHARE_SHEET_LEAVE_WINDOW)
  }

  fun onOutcome(outcome: FluidShareOutcome) {
    if (outcome is FluidShareOutcome.SentTo ||
      outcome is FluidShareOutcome.Chooser ||
      outcome is FluidShareOutcome.Printed
    ) {
      externalLaunched = true
    }
  }

  fun onDismissed() {
    if (opened && !externalLaunched) {
      cancelLeavingApp(appLock(), recordingsLock())
    }
    opened = false
    externalLaunched = false
  }
}

@Composable
fun rememberShareSheetLockGuard(active: Boolean): ShareSheetLockGuard {
  val appLock by rememberUpdatedState(LocalFluidAppLock.current)
  val recordingsLock by rememberUpdatedState(LocalRecordingsLock.current)
  val guard = remember {
    ShareSheetLockGuard(appLock = { appLock }, recordingsLock = { recordingsLock })
  }
  LaunchedEffect(active) {
    if (active) guard.onOpened() else guard.onDismissed()
  }
  DisposableEffect(guard) {
    onDispose { guard.onDismissed() }
  }
  return guard
}

/**
 * Riga «Account Pampa» protetta dai blocchi: aprire Pampa Store o la pagina di download non fa
 * scattare il blocco biometrico al ritorno nell'app.
 */
@Composable
fun LockSafePampaAccountRow(modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val appLock = LocalFluidAppLock.current
  val recordingsLock = LocalRecordingsLock.current
  val state by PampaAccount.state(context).collectAsState()
  LaunchedEffect(Unit) { PampaAccount.refresh(context) }
  PampaAccountRow(
    state = state,
    modifier = modifier,
    onAction = { action ->
      allowLeavingApp(appLock, recordingsLock)
      val opened = openPampaAccountAction(context, action, downloadPage = PampaStoreLinks.DOWNLOAD_PAGE)
      if (!opened) cancelLeavingApp(appLock, recordingsLock)
    },
  )
}

/**
 * Schermata di protezione per una nota o sessione della sezione «Registrazioni» quando il blocco
 * dedicato e' attivo e non ancora sbloccato (es. rientro dallo sfondo con dettaglio gia' aperto o
 * apertura da deep link).
 */
@Composable
fun RecordingsLockedScreen(
  recordingsLock: RecordingsLockState,
  onBack: (() -> Unit)? = null,
) {
  val title = stringResource(R.string.recordings_title)
  val authFailedLabel = stringResource(R.string.security_auth_failed)
  val authUnavailableLabel = stringResource(R.string.security_recordings_unavailable)
  val authenticator = rememberFluidSystemAuthenticator()
  val scope = rememberCoroutineScope()
  var authError by remember { mutableStateOf<String?>(null) }
  FluidScreen(
    title = title,
    onBack = onBack,
    ambient = FluidAmbient(tone = FluidHeroTone.Secondary),
  ) {
    item(key = "recordings-detail-locked") {
      FluidLockedContent(
        unlocked = false,
        title = title,
        message = authError,
        onView = {
          val auth = authenticator
          if (auth == null) {
            authError = authUnavailableLabel
            return@FluidLockedContent
          }
          scope.launch {
            authError = null
            recordingsLock.allowLeaving()
            when (val res = auth.authenticateUser(title = title, subtitle = null, fallback = null)) {
              VaultAuthResult.Success -> {
                recordingsLock.cancelLeaving()
                recordingsLock.unlock()
              }
              VaultAuthResult.Cancelled, VaultAuthResult.Fallback -> {
                recordingsLock.cancelLeaving()
              }
              is VaultAuthResult.Failed -> {
                recordingsLock.cancelLeaving()
                authError = res.message.ifBlank { authFailedLabel }
              }
              is VaultAuthResult.Unavailable -> {
                recordingsLock.cancelLeaving()
                authError = authUnavailableLabel
              }
            }
          }
        },
      ) {}
    }
  }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface RecordingsGuardEntryPoint {
  fun noteDao(): NoteDao
  fun folderDao(): FolderDao
  fun settingsStore(): PampaSettingsStore
  fun recordingsLock(): RecordingsLockState
}

/**
 * Guardia unificata per tutte le rotte figlie e gli overlay (`Editor`, `SourceViewer`, `Ink`, `Scan`):
 * - se la nota o cartella e' gia' bloccata all'ingresso, non compone i figli finche' non viene
 *   sbloccata (fail-closed);
 * - se era gia' stata aperta e montata (es. tratti non salvati in Ink o pagine acquisite in Scan)
 *   e Registrazioni si richiude in background, segue esattamente lo schema di `FluidAppLockHost`:
 *   mantiene composto il contenuto (niente perdita di lavoro in corso) ma invisibile (`alpha = 0f`),
 *   senza semantica/TalkBack, senza fuoco/tastiera e senza input tattile, con [RecordingsLockedScreen]
 *   sopra.
 */
@Composable
fun PersonalNoteLockGuard(
  noteId: String?,
  folderId: String? = null,
  onBack: () -> Unit,
  preserveWhenLocked: Boolean = true,
  content: @Composable () -> Unit,
) {
  val hasTarget = !noteId.isNullOrBlank() || !folderId.isNullOrBlank()
  if (!hasTarget) {
    content()
    return
  }
  val appContext = LocalContext.current.applicationContext
  val entry = remember(appContext) {
    runCatching {
      EntryPointAccessors.fromApplication(appContext, RecordingsGuardEntryPoint::class.java)
    }.getOrNull()
  }
  if (entry == null) {
    content()
    return
  }
  val recordingsLock = entry.recordingsLock()
  val unlocked by recordingsLock.unlocked.collectAsState()
  val lockEnabled by remember(entry) {
    entry.settingsStore().settings.map { it.lockRecordingsSection }.distinctUntilChanged()
  }.collectAsState(initial = true)

  val isPersonal by produceState<Boolean?>(initialValue = null, key1 = noteId, key2 = folderId, key3 = entry) {
    val resolvedFolderFlow = if (!noteId.isNullOrBlank()) {
      entry.noteDao().observe(noteId).map { it?.folderId ?: folderId }
    } else {
      flowOf(folderId)
    }
    combine(resolvedFolderFlow, entry.folderDao().observeAll()) { resolvedFolderId, allFolders ->
      if (resolvedFolderId.isNullOrBlank()) false
      else PersonalScope.isPersonal(resolvedFolderId, allFolders)
    }.collect { value = it }
  }

  val sectionLocked = lockEnabled && !unlocked
  val resolving = sectionLocked && isPersonal == null
  val lockedPersonal = sectionLocked && isPersonal == true
  var everAllowed by remember(noteId, folderId) { mutableStateOf(false) }
  if (!resolving && !lockedPersonal) {
    everAllowed = true
  }

  PersonalNoteLockOverlay(
    locked = lockedPersonal,
    resolving = resolving,
    preserveContent = preserveWhenLocked && everAllowed,
    recordingsLock = recordingsLock,
    onBack = onBack,
    content = content,
  )
}

@Composable
internal fun PersonalNoteLockOverlay(
  locked: Boolean,
  resolving: Boolean,
  preserveContent: Boolean,
  recordingsLock: RecordingsLockState,
  onBack: () -> Unit,
  content: @Composable () -> Unit,
) {
  val focus = LocalFocusManager.current
  val keyboard = LocalSoftwareKeyboardController.current
  LaunchedEffect(locked) {
    if (locked) {
      runCatching { focus.clearFocus(force = true) }
      keyboard?.hide()
    }
  }

  val shouldComposeContent = preserveContent || (!resolving && !locked)
  val scopedModalHost = rememberFluidGlassModalHostState()
  val obscured = locked || resolving
  Box(modifier = Modifier.fillMaxSize()) {
    if (shouldComposeContent) {
      CompositionLocalProvider(
        LocalFluidGlassModalHostState provides scopedModalHost,
        LocalPersonalContentLocked provides obscured,
      ) {
        Box(
          modifier = Modifier
            .fillMaxSize()
            .then(
              if (obscured) {
                Modifier
                  .clearAndSetSemantics {}
                  .focusProperties { onEnter = { cancelFocusChange() } }
                  .onPreviewKeyEvent { true }
                  .pointerInput(Unit) {
                    awaitPointerEventScope {
                      while (true) {
                        awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                      }
                    }
                  }
              } else {
                Modifier
              },
            )
            .focusGroup()
            .graphicsLayer { alpha = if (obscured) 0f else 1f },
        ) {
          content()
          // Ospita le modali interne (confronto revisioni, foglio condivisione, dialoghi Ink/Scan)
          // dentro lo stesso riquadro oscurato, cosi' al blocco nessuna modale sfugge sopra la guardia.
          FluidGlassModalHost(state = scopedModalHost, backdrop = null)
        }
      }
    }
    if (locked) {
      // Intercetta il tasto Indietro di sistema (LIFO dopo `content()`): non raggiunge mai
      // `FluidInkEditor` o `FluidDocumentScanner` sotto la guardia e non puo' scartare tratti/pagine.
      FluidBackHandler(enabled = true) { onBack() }
      RecordingsLockedScreen(recordingsLock = recordingsLock, onBack = onBack)
    }
  }
}
