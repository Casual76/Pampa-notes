package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.diagnostics.QuadernoMetrics
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.migration.LegacyInkImport
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1280dp-h800dp-land-mdpi")
class Lotto6DiagnosticsAndSplitAppTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val context: Context get() = app

  @Before fun clearMetricsBefore() {
    QuadernoMetrics.reset()
  }

  @After fun clearMetricsAfter() {
    QuadernoMetrics.reset()
  }

  private fun waitReady(model: QuadernoViewModel) {
    rule.waitUntil(20_000L) {
      ShadowLooper.idleMainLooper()
      !model.busy
    }
    rule.waitForIdle()
  }

  @Test fun diagnosticsSheetShowsSessionMetricsCopiesAnonymousReportAndResets() {
    lateinit var model: QuadernoViewModel
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.setContent { QuadernoApp(model) }
    waitReady(model)

    // Crea, apre, modifica e salva una nota reale così da popolare le metriche reali di apertura e salvataggio.
    val secretTitle = "DiarioPrivatoSegreto999"
    val note = model.store.save(
      NotebookDocument(
        info = NoteInfo(title = secretTitle, folderId = NoteInfo.ROOT),
        pages = listOf(NotePage(text = PageText("Testo segreto non esportabile"))),
      ),
    )
    rule.runOnUiThread { model.open(note.info.id) }
    waitReady(model)
    rule.runOnUiThread {
      val s = requireNotNull(model.session)
      val p = s.state.value.page
      s.editFrom(p, p.copy(text = PageText("Aggiornato")))
    }
    rule.runOnUiThread { model.close() }
    waitReady(model)

    // Registra anche campioni sintetici di wet ink e fotogrammi a 120 Hz.
    QuadernoMetrics.recordWetInk(8_000_000L)
    repeat(20) { QuadernoMetrics.recordFrame(6_000_000L, 120f) }

    // Verifica raccolta in memoria delle misure reali di apertura e salvataggio.
    val snapBefore = QuadernoMetrics.snapshot()
    assertTrue("L'apertura reale deve aver registrato almeno 1 campione", snapBefore.open.count >= 1L)
    assertTrue("Il salvataggio reale deve aver registrato almeno 1 campione", snapBefore.save.count >= 1L)
    assertEquals(1L, snapBefore.wetInk.count)
    assertEquals(20L, snapBefore.frames.totalFrames)

    // Apre Impostazioni -> Informazioni -> Diagnostica prestazioni.
    rule.runOnUiThread { model.openSettings() }
    rule.waitForIdle()
    rule.onNodeWithTag("qsettings:section:Info").performClick()
    rule.waitForIdle()
    rule.onNodeWithTag("qsettings:diagnostics").performClick()
    rule.waitForIdle()

    rule.onNodeWithTag("qdiag:open").assertIsDisplayed()
    rule.onNodeWithTag("qdiag:inkJournal").assertIsDisplayed()
    rule.onNodeWithTag("qdiag:save").assertIsDisplayed()
    rule.onNodeWithTag("qdiag:wet").assertIsDisplayed()
    rule.onNodeWithTag("qdiag:frames").assertIsDisplayed()
    rule.onNodeWithTag("qdiag:memory").assertIsDisplayed()
    rule.onNodeWithTag("qdiag:storage").performScrollTo().assertIsDisplayed()

    // Copia riepilogo anonimo negli appunti: zero titoli, zero ID nota.
    rule.onNodeWithTag("qdiag:copy").performClick()
    rule.waitForIdle()
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    val copied = clipboard?.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
    assertTrue("Il riepilogo deve iniziare con l'intestazione N7: $copied", copied.startsWith("Quaderno N7 ·"))
    assertTrue(copied.contains("Tratto → registro"))
    assertTrue("Il riepilogo deve includere le misure fotogrammi: $copied", copied.contains("100.0%"))
    assertFalse("Il riepilogo non deve mai contenere il titolo della nota", copied.contains(secretTitle))
    assertFalse("Il riepilogo non deve mai contenere l'ID della nota", copied.contains(note.info.id))

    // Azzera misure e verifica azzeramento effettivo.
    rule.onNodeWithTag("qdiag:reset").performClick()
    rule.waitForIdle()
    val snapAfter = QuadernoMetrics.snapshot()
    assertEquals(0L, snapAfter.open.count)
    assertEquals(0L, snapAfter.save.count)
    assertEquals(0L, snapAfter.wetInk.count)
    assertEquals(0L, snapAfter.frames.totalFrames)
  }

  @Test fun missingFrameBudgetOrInconsistentTimerCannotCertifyAFrame() {
    QuadernoMetrics.recordWindowFrame(11_000_000L, 7_000_000L, 0f, 0, 0)
    QuadernoMetrics.recordWindowFrame(11_000_000L, 7_000_000L, Float.NaN, 0, 0)
    QuadernoMetrics.recordWindowFrame(1L, 7_000_000L, 120f, 0, 2)
    val missing = QuadernoMetrics.snapshot().frames
    assertEquals(0L, missing.totalFrames)
    assertEquals(5L, missing.lostReports)
    QuadernoMetrics.recordWindowFrame(11_000_000L, 7_000_000L, 120f, 0, 0)
    val measured = QuadernoMetrics.snapshot().frames
    assertEquals(1L, measured.totalFrames)
    assertEquals(1L, measured.slowFrames)
  }

  @Test fun missingFrameReportsAreVisibleAndResetWithTheirSamples() {
    lateinit var model: QuadernoViewModel
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.setContent { QuadernoApp(model) }
    waitReady(model)
    repeat(18) { QuadernoMetrics.recordFrame(6_000_000L, 120f) }
    QuadernoMetrics.recordFrame(6_000_000L, 120f, lostReports = 2)
    rule.runOnUiThread { model.openSettings() }
    rule.waitForIdle()
    rule.onNodeWithTag("qsettings:section:Info").performClick()
    rule.onNodeWithTag("qsettings:diagnostics").performClick()
    rule.onNodeWithTag("qdiag:frames").performScrollTo()
    rule.onNodeWithText("Misure mancanti 2", substring = true, useUnmergedTree = true).assertExists()
    rule.onNodeWithTag("qdiag:copy").performClick()
    rule.waitForIdle()
    val copied = context.getSystemService(ClipboardManager::class.java)?.primaryClip?.getItemAt(0)?.text.toString()
    val line = copied.lineSequence().single { it.startsWith("Fotogrammi") }
    assertTrue(line.contains("[N/D]"))
    assertTrue(line.contains("19/19"))
    assertTrue(copied.contains("mancanti=2"))
    rule.onNodeWithTag("qdiag:reset").performClick()
    rule.waitForIdle()
    assertEquals(0L, QuadernoMetrics.snapshot().frames.lostReports)
    rule.onNodeWithText("Misure mancanti", substring = true, useUnmergedTree = true).assertDoesNotExist()
  }

  @Test fun sideBySideReferenceNoteOpensSwapsAndWipesLockedReferenceOnBackground() {
    var authCalls = 0
    val allowAuth = NoteAuthenticator { _, _ -> authCalls++; NoteAuthOutcome.SUCCESS }
    lateinit var model: QuadernoViewModel
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.setContent { QuadernoApp(model, authenticator = allowAuth) }
    waitReady(model)

    val noteA = model.store.save(
      NotebookDocument(
        info = NoteInfo(title = "Lezione Analisi", folderId = NoteInfo.ROOT),
        pages = listOf(NotePage(text = PageText("Appunti attivi"))),
      ),
    )
    val noteB = model.store.save(
      NotebookDocument(
        info = NoteInfo(title = "Formulario Integrali", folderId = NoteInfo.ROOT),
        pages = listOf(NotePage(text = PageText("Formula di riferimento"))),
      ),
    )
    val lockedC = model.store.save(
      NotebookDocument(
        info = NoteInfo(title = "Esame Riservato", folderId = NoteInfo.ROOT, locked = true),
        pages = listOf(NotePage(text = PageText("Contenuto protetto D54"))),
      ),
    )

    // Apre nota A come attiva, poi affianca nota B in sola lettura.
    rule.runOnUiThread { model.open(noteA.info.id, allowAuth) }
    waitReady(model)
    rule.runOnUiThread { model.openReference(noteB.info.id, allowAuth) }
    waitReady(model)

    assertEquals(noteA.info.id, model.session?.noteId)
    assertEquals(noteB.info.id, model.referenceDoc?.info?.id)
    assertFalse("Due note normali non devono richiedere FLAG_SECURE", model.secureScreen)
    rule.onNodeWithTag("qsplit:pane").assertIsDisplayed()
    rule.onNodeWithText("Formulario Integrali").assertIsDisplayed()

    // Scambia le due note con il pulsante «Passa a questa nota».
    rule.onNodeWithContentDescription(context.getString(R.string.qlotto6_split_swap)).performClick()
    waitReady(model)
    assertEquals(noteB.info.id, model.session?.noteId)
    assertEquals(noteA.info.id, model.referenceDoc?.info?.id)
    rule.onNodeWithText("Lezione Analisi").assertIsDisplayed()

    // Apre una nota bloccata (D54) come riferimento affiancato: autentica e attiva FLAG_SECURE.
    val callsBefore = authCalls
    rule.runOnUiThread { model.openReference(lockedC.info.id, allowAuth) }
    waitReady(model)
    assertEquals(callsBefore + 1, authCalls)
    assertEquals(lockedC.info.id, model.referenceDoc?.info?.id)
    assertTrue("Una nota affiancata bloccata deve attivare FLAG_SECURE", model.secureScreen)

    // Al passaggio in background, la nota affiancata bloccata viene rimossa immediatamente (D54).
    rule.runOnUiThread { model.onAppBackground() }
    rule.waitForIdle()
    assertNull("In background la nota affiancata bloccata deve sparire subito", model.referenceDoc)
    assertFalse(model.secureScreen)
    rule.onNodeWithTag("qsplit:pane").assertDoesNotExist()
  }

  @Test
  @Config(qualifiers = "it-w380dp-h460dp-mdpi")
  fun multiWindowNarrowSplitScreenHidesReferencePaneAndKeepsEditorUsable() {
    lateinit var model: QuadernoViewModel
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.setContent { QuadernoApp(model) }
    waitReady(model)

    val noteA = model.store.save(
      NotebookDocument(
        info = NoteInfo(title = "Nota stretta", folderId = NoteInfo.ROOT),
        pages = listOf(NotePage(text = PageText("Finestra multi-window"))),
      ),
    )
    val noteB = model.store.save(
      NotebookDocument(
        info = NoteInfo(title = "Riferimento nascosto", folderId = NoteInfo.ROOT),
        pages = listOf(NotePage(text = PageText("Solo su schermo largo"))),
      ),
    )

    rule.runOnUiThread { model.open(noteA.info.id) }
    waitReady(model)
    rule.runOnUiThread { model.openReference(noteB.info.id) }
    waitReady(model)

    // Sotto i 720 dp (multi-finestra stretto) il riferimento resta in memoria ma non schiaccia l'editor.
    assertEquals(noteB.info.id, model.referenceDoc?.info?.id)
    rule.onNodeWithTag("qsplit:pane").assertDoesNotExist()
    rule.onNodeWithContentDescription(context.getString(R.string.qn_options)).assertIsDisplayed()
    rule.onNodeWithContentDescription(context.getString(R.string.qtools_pen)).assertIsDisplayed()

    // Dal menu Opzioni l'utente può comunque chiudere la nota affiancata.
    rule.onNodeWithContentDescription(context.getString(R.string.qn_options)).performClick()
    rule.waitForIdle()
    rule.onNodeWithText(context.getString(R.string.qlotto6_split_close)).performScrollTo().performClick()
    rule.waitForIdle()
    assertNull(model.referenceDoc)
  }

  @Test fun cleanAbandonedSurfacesRemovesLeftoverDirsWithoutFollowingSymlinks() {
    val root = Files.createTempDirectory("lotto6-surface-test").toFile()
    val external = Files.createTempDirectory("lotto6-external-target").toFile()
    try {
      val externalSentinel = File(external, "keep.txt").apply { writeText("non toccare") }
      val abandoned = File(root, "surface-abandoned-123").apply { mkdirs() }
      File(abandoned, "nested").apply { mkdirs() }
      File(abandoned, "nested/blob.bin").writeText("leftover")
      // Collegamento simbolico dentro la cartella abbandonata verso esterno: non deve mai seguire il target!
      Files.createSymbolicLink(File(abandoned, "escape-link").toPath(), external.toPath())
      // Collegamento simbolico top-level chiamato surface-*: ignorato (non directory reale).
      val topLink = File(root, "surface-symlink")
      Files.createSymbolicLink(topLink.toPath(), external.toPath())
      // Altra cartella/file legittimi da non toccare.
      val keepDir = File(root, "other-cache").apply { mkdirs() }
      val keepFile = File(keepDir, "ok.txt").apply { writeText("ok") }

      LegacyInkImport.cleanAbandonedSurfaces(root)

      assertFalse("La cartella surface-* abbandonata deve essere eliminata", abandoned.exists())
      assertTrue("Le altre cartelle non devono essere toccate", keepFile.isFile)
      assertTrue("Il target esterno dietro symlink deve restare intatto", externalSentinel.isFile)
      assertEquals("non toccare", externalSentinel.readText())
      assertTrue("Un symlink top-level surface-* non va seguito", Files.isSymbolicLink(topLink.toPath()))
    } finally {
      root.deleteRecursively()
      external.deleteRecursively()
    }
  }

  @Test fun swappingOrSwitchingToAlreadyUnlockedLockedReferenceKeepsItUnlocked() {
    var authCalls = 0
    val allowAuth = NoteAuthenticator { _, _ -> authCalls++; NoteAuthOutcome.SUCCESS }
    lateinit var model: QuadernoViewModel
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.setContent { QuadernoApp(model, authenticator = allowAuth) }
    waitReady(model)

    val noteA = model.store.save(
      NotebookDocument(
        info = NoteInfo(title = "Aperta A", folderId = NoteInfo.ROOT),
        pages = listOf(NotePage(text = PageText("Corpo A"))),
      ),
    )
    val lockedC = model.store.save(
      NotebookDocument(
        info = NoteInfo(title = "Protetta C", folderId = NoteInfo.ROOT, locked = true),
        pages = listOf(NotePage(text = PageText("Corpo C"))),
      ),
    )

    // HIGH-1 · Apre A, affianca C (1 sola autenticazione), poi fa Swap -> C deve restare sbloccata senza nuovo prompt.
    rule.runOnUiThread { model.open(noteA.info.id, allowAuth) }
    waitReady(model)
    rule.runOnUiThread { model.openReference(lockedC.info.id, allowAuth) }
    waitReady(model)
    assertEquals(1, authCalls)
    assertEquals(lockedC.info.id, model.visibleReferenceDoc?.info?.id)

    rule.runOnUiThread { model.swapWithReference(allowAuth) }
    waitReady(model)
    assertEquals(lockedC.info.id, model.session?.noteId)
    assertFalse("HIGH-1: dopo Swap la nota bloccata già sbloccata non deve ribloccarsi", model.relocked)
    assertEquals(noteA.info.id, model.visibleReferenceDoc?.info?.id)
    assertEquals("HIGH-1: nessuno sblocco ridondante richiesto durante lo Swap", 1, authCalls)

    // Verifica anche switchTo (⇄) verso una nota bloccata già aperta nel pannello affiancato.
    val lockedD = model.store.save(
      NotebookDocument(
        info = NoteInfo(title = "Protetta D", folderId = NoteInfo.ROOT, locked = true),
        pages = listOf(NotePage(text = PageText("Corpo D"))),
      ),
    )
    rule.runOnUiThread { model.openReference(lockedD.info.id, allowAuth) }
    waitReady(model)
    assertEquals(2, authCalls)
    rule.runOnUiThread { model.switchTo(lockedD.info.id, allowAuth) }
    waitReady(model)
    assertEquals(lockedD.info.id, model.session?.noteId)
    assertFalse("HIGH-1: dopo switchTo la nota bloccata già sbloccata nel pannello affiancato deve restare sbloccata", model.relocked)
    assertNull(model.referenceDoc)
    assertEquals(2, authCalls)
  }

  @Test fun backgroundDuringBiometricAuthRelocksOtherLockedNoteAndWipesLockedReference() {
    var gate: CompletableDeferred<NoteAuthOutcome>? = null
    val controlledAuth = NoteAuthenticator { _, _ ->
      val deferred = gate
      if (deferred != null) deferred.await() else NoteAuthOutcome.SUCCESS
    }
    lateinit var model: QuadernoViewModel
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.setContent { QuadernoApp(model, authenticator = controlledAuth) }
    waitReady(model)

    val noteA = model.store.save(
      NotebookDocument(
        info = NoteInfo(title = "Nota normale A", folderId = NoteInfo.ROOT),
        pages = listOf(NotePage(text = PageText("Testo A"))),
      ),
    )
    val lockedC = model.store.save(
      NotebookDocument(
        info = NoteInfo(title = "Riferimento protetto C", folderId = NoteInfo.ROOT, locked = true),
        pages = listOf(NotePage(text = PageText("Segreto C"))),
      ),
    )
    val lockedD = model.store.save(
      NotebookDocument(
        info = NoteInfo(title = "Attiva protetta D", folderId = NoteInfo.ROOT, locked = true),
        pages = listOf(NotePage(text = PageText("Segreto D"))),
      ),
    )

    // Scenario 1 (BLOCKER-1): A attiva, C protetta affiancata -> parte prompt per bloccare A -> background -> auth OK su A.
    // C deve essere già stata rimossa e mai rimanere visibile in chiaro!
    rule.runOnUiThread { model.open(noteA.info.id, controlledAuth) }
    waitReady(model)
    rule.runOnUiThread { model.openReference(lockedC.info.id, controlledAuth) }
    waitReady(model)
    assertNotNull(model.visibleReferenceDoc)

    val lockAGate = CompletableDeferred<NoteAuthOutcome>()
    gate = lockAGate
    rule.runOnUiThread { model.toggleActiveNoteLock(controlledAuth) }
    rule.waitUntil(5_000L) {
      ShadowLooper.idleMainLooper()
      model.authenticating
    }
    rule.runOnUiThread { model.onAppBackground() }
    rule.waitForIdle()
    assertNull("BLOCKER-1: onAppBackground durante autenticazione deve azzerare subito la nota affiancata bloccata", model.referenceDoc)
    assertNull(model.visibleReferenceDoc)
    lockAGate.complete(NoteAuthOutcome.SUCCESS)
    gate = null
    waitReady(model)
    assertNull(model.referenceDoc)
    assertNull(model.visibleReferenceDoc)
    rule.runOnUiThread { model.close() }
    waitReady(model)

    // Scenario 2 (BLOCKER-1 speculare): D protetta attiva -> apre C protetta affiancata -> background durante prompt di C -> auth OK su C.
    // D deve essere ribloccata immediatamente (`relocked = true`) e C non deve aprirsi sopra una nota ribloccata!
    rule.runOnUiThread { model.open(lockedD.info.id, controlledAuth) }
    waitReady(model)
    assertFalse(model.relocked)
    val refCGate = CompletableDeferred<NoteAuthOutcome>()
    gate = refCGate
    rule.runOnUiThread { model.openReference(lockedC.info.id, controlledAuth) }
    rule.waitUntil(5_000L) {
      ShadowLooper.idleMainLooper()
      model.authenticating
    }
    rule.runOnUiThread { model.onAppBackground() }
    rule.waitForIdle()
    refCGate.complete(NoteAuthOutcome.SUCCESS)
    gate = null
    waitReady(model)
    assertTrue("BLOCKER-1: la nota attiva bloccata D deve ribloccarsi dopo background durante auth di C", model.relocked)
    assertNull("BLOCKER-1: nessuna nota affiancata bloccata deve aprirsi sopra un'attiva ribloccata", model.referenceDoc)
    assertNull(model.visibleReferenceDoc)
  }

  @Test fun referenceNotePaneSupportsRtl200PercentFontScalePaginationAndDisablesWetInk() {
    lateinit var model: QuadernoViewModel
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.setContent {
      CompositionLocalProvider(
        LocalDensity provides Density(1f, 2f),
        LocalLayoutDirection provides LayoutDirection.Rtl,
      ) {
        QuadernoApp(model)
      }
    }
    waitReady(model)

    val activeNote = model.store.save(
      NotebookDocument(
        info = NoteInfo(title = "Quaderno RTL", folderId = NoteInfo.ROOT),
        pages = listOf(NotePage(text = PageText("Foglio attivo"))),
      ),
    )
    val pagedRef = model.store.save(
      NotebookDocument(
        info = NoteInfo(title = "Dispensa Multipagina", folderId = NoteInfo.ROOT),
        pages = listOf(
          NotePage(width = 595f, height = 842f, text = PageText("Pagina uno")),
          NotePage(width = 595f, height = 842f, text = PageText("Pagina due")),
        ),
        paginated = true,
      ),
    )

    rule.runOnUiThread { model.open(activeNote.info.id) }
    waitReady(model)
    rule.runOnUiThread { model.openReference(pagedRef.info.id) }
    waitReady(model)

    rule.onNodeWithTag("qsplit:pane").assertIsDisplayed()
    rule.onNodeWithText(context.getString(R.string.qn_page, 1, 2)).assertIsDisplayed()
    rule.onNodeWithContentDescription(context.getString(R.string.qn_next)).performClick()
    rule.waitForIdle()
    rule.onNodeWithText(context.getString(R.string.qn_page, 2, 2)).assertIsDisplayed()
    rule.onNodeWithContentDescription(context.getString(R.string.qn_prev)).performClick()
    rule.waitForIdle()
    rule.onNodeWithText(context.getString(R.string.qn_page, 1, 2)).assertIsDisplayed()

    // HIGH-2 · Il NotebookSheet del pannello in sola lettura deve tenere disattivato lo strato bagnato (zero secondo FrontBufferSurface).
    rule.runOnIdle {
      val sheets = mutableListOf<NotebookSheet>()
      fun collect(view: View) {
        if (view is NotebookSheet) sheets += view
        if (view is ViewGroup) for (i in 0 until view.childCount) collect(view.getChildAt(i))
      }
      val decor = ActivityLifecycleMonitorRegistry.getInstance()
        .getActivitiesInStage(Stage.RESUMED).single().window.decorView
      collect(decor)
      val refSheet = sheets.firstOrNull { it.noteId == pagedRef.info.id }
      assertNotNull("Il foglio del pannello affiancato deve essere montato", refSheet)
      assertTrue(refSheet!!.readingOnly)
      assertFalse("HIGH-2: wet ink deve essere disabilitato sul foglio in sola lettura", refSheet.wet.enabled)
      assertFalse("HIGH-2: nessuno strato FrontBufferSurface allocato sul pannello affiancato", refSheet.wet.available)
    }
  }

  @Test fun directoryBytesSafeIgnoresSymlinksAndRespectsMaxDepth() {
    val root = Files.createTempDirectory("lotto6-storage-root").toFile()
    val outside = Files.createTempDirectory("lotto6-storage-outside").toFile()
    try {
      File(outside, "big.bin").writeBytes(ByteArray(4096) { 1 })
      File(root, "a.bin").writeBytes(ByteArray(123) { 2 })
      val nested = File(root, "sub").apply { mkdirs() }
      File(nested, "b.bin").writeBytes(ByteArray(77) { 3 })
      Files.createSymbolicLink(File(root, "link-outside").toPath(), outside.toPath())

      assertEquals(200L, QuadernoMetrics.directoryBytesSafe(root, maxDepth = 4))
      assertEquals(123L, QuadernoMetrics.directoryBytesSafe(root, maxDepth = 1))
    } finally {
      root.deleteRecursively()
      outside.deleteRecursively()
    }
  }

  @Test fun backgroundDuringOpenReferenceLoadPreventsLockedReferenceFromOpening() {
    lateinit var model: QuadernoViewModel
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.setContent { QuadernoApp(model) }
    waitReady(model)

    val normalA = model.store.save(
      NotebookDocument(
        info = NoteInfo(title = "Attiva libera A", folderId = NoteInfo.ROOT),
        pages = listOf(NotePage(text = PageText("Testo A"))),
      ),
    )
    val lockedC = model.store.save(
      NotebookDocument(
        info = NoteInfo(title = "Protetta C race", folderId = NoteInfo.ROOT, locked = true),
        pages = listOf(NotePage(text = PageText("Contenuto protetto C"))),
      ),
    )

    rule.runOnUiThread { model.open(normalA.info.id) }
    waitReady(model)
    assertFalse(model.activeLocked)
    assertFalse(model.relocked)

    // Hold the store while the IO dispatcher reads the reference. On a fast machine
    // withContext(IO) can finish before the posted Main callback gets a turn.
    val reading = CountDownLatch(1)
    val resume = CountDownLatch(1)
    var authCalls = 0
    var backgroundedDuringLoad = false
    var held: CompletableFuture<Void>? = null
    val raceAuth = NoteAuthenticator { _, _ ->
      if (++authCalls == 1) {
        held = CompletableFuture.runAsync {
          model.store.revisions(listOf(lockedC.info.id)) {
            reading.countDown()
            check(resume.await(10, TimeUnit.SECONDS))
            true
          }
        }
        check(reading.await(10, TimeUnit.SECONDS))
        Handler(Looper.getMainLooper()).post {
          try {
            backgroundedDuringLoad = model.busy && !model.authenticating
            model.onAppBackground()
          } finally {
            resume.countDown()
          }
        }
      }
      NoteAuthOutcome.SUCCESS
    }
    try {
      rule.runOnUiThread { model.openReference(lockedC.info.id, raceAuth) }
      waitReady(model)
    } finally {
      resume.countDown()
      held?.get(10, TimeUnit.SECONDS)
    }
    assertEquals("NEW-BLOCKER-1: non deve ri-invocare l'autenticatore dopo background durante loadVisible", 1, authCalls)
    assertTrue("NEW-BLOCKER-1: onAppBackground deve scattare mentre loadVisible è sospesa", backgroundedDuringLoad)
    assertNull("NEW-BLOCKER-1: onAppBackground durante loadVisible deve impedire l'apertura di referenceDoc bloccata", model.referenceDoc)
    assertNull("NEW-BLOCKER-1: visibleReferenceDoc deve restare null", model.visibleReferenceDoc)
    assertFalse("NEW-BLOCKER-1: secureScreen non deve restare attivo con nessuna nota bloccata aperta", model.secureScreen)
    rule.onNodeWithTag("qsplit:pane").assertDoesNotExist()
  }

  @Test fun sanitizeDisplayHzPreservesReal120HzAndRejectsInvalidValues() {
    assertEquals(120f, QuadernoMetrics.sanitizeDisplayHz(120f), 0f)
    assertEquals(90f, QuadernoMetrics.sanitizeDisplayHz(90f), 0f)
    assertEquals(60f, QuadernoMetrics.sanitizeDisplayHz(null), 0f)
    assertEquals(60f, QuadernoMetrics.sanitizeDisplayHz(Float.NaN), 0f)
    assertEquals(60f, QuadernoMetrics.sanitizeDisplayHz(0f), 0f)
    assertEquals(240f, QuadernoMetrics.sanitizeDisplayHz(480f), 0f)
    assertEquals(24f, QuadernoMetrics.sanitizeDisplayHz(10f), 0f)

    QuadernoMetrics.reset()
    QuadernoMetrics.recordFrame(7_000_000L, QuadernoMetrics.sanitizeDisplayHz(120f))
    val snap = QuadernoMetrics.snapshot()
    assertEquals(120f, snap.effectiveHz, 0f)
    assertEquals(1L, snap.frames.withinBudgetFrames)
    val report = snap.formatAnonymousReport("1.4.2-quaderno", "ACTIVE")
    assertTrue("Il report deve mostrare 120 Hz reali, non 30 Hz da DEADLINE: $report", report.contains("120 Hz"))
    assertTrue("Il budget a 120 Hz deve essere 8.3 ms: $report", report.contains("8.3 ms"))
  }

  @Test fun editorMountsExternalWetHostOutsideSheetAndDeliversEditingCleanly() {
    lateinit var model: QuadernoViewModel
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.setContent { QuadernoApp(model) }
    waitReady(model)

    val note = model.store.save(
      NotebookDocument(
        info = NoteInfo(title = "Foglio Wet Host", folderId = NoteInfo.ROOT),
        pages = listOf(NotePage(text = PageText("Verifica host esterno"))),
      ),
    )
    rule.runOnUiThread { model.open(note.info.id) }
    waitReady(model)

    rule.runOnIdle {
      val sheets = mutableListOf<NotebookSheet>()
      val surfaceViews = mutableListOf<android.view.SurfaceView>()
      fun collect(view: View) {
        if (view is NotebookSheet) sheets += view
        if (view is android.view.SurfaceView) surfaceViews += view
        if (view is ViewGroup) for (i in 0 until view.childCount) collect(view.getChildAt(i))
      }
      val decor = ActivityLifecycleMonitorRegistry.getInstance()
        .getActivitiesInStage(Stage.RESUMED).single().window.decorView
      collect(decor)
      val activeSheet = sheets.firstOrNull { it.noteId == note.info.id }
      assertNotNull("Il foglio attivo deve essere montato", activeSheet)
      // La SurfaceView bagnata non deve mai essere figlia diretta di NotebookSheet (resta nel wetHost esterno).
      for (sv in surfaceViews) {
        assertNotSame("La SurfaceView bagnata non deve stare dentro NotebookSheet/glassBackdropSource", activeSheet, sv.parent)
      }
      assertTrue("onHoverInvalidate esterno deve essere collegato su NotebookEditor", activeSheet!!.onHoverInvalidate != null)
    }
  }
}
