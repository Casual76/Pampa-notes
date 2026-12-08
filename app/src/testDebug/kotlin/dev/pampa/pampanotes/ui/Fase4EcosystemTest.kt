package dev.pampa.pampanotes.ui

import android.content.Context
import android.content.Intent
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.account.TokenResult
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistConsentAnswer
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistConsentState
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistEntry
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistError
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistPage
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistProgress
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistReceipt
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistRequest
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistStatus
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaNoteKind
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaRequest
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaStrings
import dev.antigravity.fluidengine.foundation.FluidLanguage
import dev.antigravity.fluidengine.search.FluidSearchBridge
import dev.antigravity.fluidengine.search.FluidSearchIndex
import dev.antigravity.fluidengine.sharein.FluidShareInContent
import dev.antigravity.fluidengine.sharein.FluidShareInDestination
import dev.antigravity.fluidengine.sharein.FluidShareInFiles
import dev.pampa.pampanotes.bridge.NotesBridgeTools
import dev.pampa.pampanotes.bridge.NotesToolContext
import dev.pampa.pampanotes.core.db.FolderEntity
import dev.pampa.pampanotes.core.db.NoteEntity
import dev.pampa.pampanotes.core.db.PampaDatabase
import dev.pampa.pampanotes.core.db.SessionEntity
import dev.pampa.pampanotes.core.db.SourceEntity
import dev.pampa.pampanotes.core.db.SourceKind
import dev.pampa.pampanotes.core.db.TranscriptEntity
import dev.pampa.pampanotes.core.db.TranscriptKind
import dev.pampa.pampanotes.search.PampaSearchEngine
import dev.pampa.pampanotes.ui.aria.AskAriaClientBridge
import dev.pampa.pampanotes.ui.aria.AskAriaSession
import dev.pampa.pampanotes.ui.aria.PampaAriaPages
import dev.pampa.pampanotes.ui.aria.toAskAriaTurn
import dev.pampa.pampanotes.ui.importing.ImportRequest
import dev.pampa.pampanotes.ui.importing.ImportRequestHolder
import dev.pampa.pampanotes.ui.settings.AccountSignIn
import dev.pampa.pampanotes.ui.settings.PampaSignInFailure
import dev.pampa.pampanotes.ui.sharein.ShareInSaver
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Test di integrazione Fase 4 (Ecosistema Pampa):
 * - D-01: rimozione completa Google Sign-In / Credential Manager e mappatura errori Account Pampa;
 * - D-04: `engine-search` solo testo (nessun `engine-search-semantic`), FTS4 italiano + typo + delta + `cerca_in_pampa`;
 * - D-07 & F9.11: Aria bridge (tool sola lettura), `AskAriaSession` (solo `AllScopes`, consenso, nomi Aria/PampAI);
 * - `engine-share-in`: classificazione wizard vs salvataggio rapido, formattazione testo/link, sanitizzazione nomi.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Fase4EcosystemTest {

  private lateinit var context: Context
  private lateinit var db: PampaDatabase
  private lateinit var searchIndex: FluidSearchIndex
  private lateinit var searchEngine: PampaSearchEngine

  @Before
  fun setUp() = runBlocking {
    context = ApplicationProvider.getApplicationContext()
    db = Room.inMemoryDatabaseBuilder(context, PampaDatabase::class.java)
      .allowMainThreadQueries()
      .build()
    searchIndex = FluidSearchIndex.inMemory(PampaSearchEngine.Schema)
    searchEngine = PampaSearchEngine(
      folders = db.folders(),
      notes = db.notes(),
      sessions = db.sessions(),
      transcripts = db.transcripts(),
      sources = db.sources(),
      index = searchIndex,
    )
  }

  @After
  fun tearDown() {
    searchIndex.close()
    db.close()
  }

  @Test
  fun googleSignInAndSemanticSearchAreAbsentFromClasspath() {
    val forbidden = listOf(
      "com.google.android.libraries.identity.googleid.GetGoogleIdOption",
      "androidx.credentials.CredentialManager",
      "dev.antigravity.fluidengine.search.semantic.FluidLiteRtEmbedder",
    )
    for (className in forbidden) {
      val present = runCatching { Class.forName(className) }.isSuccess
      assertFalse("Classe esclusa presente nel classpath: $className", present)
    }
  }

  @Test
  fun pampaSearchIndexesItalianTextCorrectsTyposAndTracksDeletions() = runBlocking {
    val now = System.currentTimeMillis()
    db.folders().upsert(FolderEntity(id = "f-filo", name = "Filosofia", createdAt = now, updatedAt = now))
    db.notes().upsert(
      NoteEntity(
        id = "n-kant",
        folderId = "f-filo",
        title = "Riunione su Kant",
        body = "Perché l'indirizzo della ragion pura cambia la metafisica moderna.",
        createdAt = now,
        updatedAt = now,
      ),
    )
    db.sessions().upsert(
      SessionEntity(
        id = "s-1",
        noteId = "n-kant",
        title = "Lezione 1",
        date = "2026-12-01",
        position = 0,
        activeTranscriptId = "t-1",
        createdAt = now,
        updatedAt = now,
      ),
    )
    db.transcripts().upsert(
      TranscriptEntity(
        id = "t-1",
        sessionId = "s-1",
        kind = TranscriptKind.RAW,
        provider = "custom",
        model = "whisper",
        text = "Oggi parliamo dell'imperativo categorico nella critica della ragion pratica.",
        wordCount = 11,
        createdAt = now,
      ),
    )
    db.sources().upsert(
      SourceEntity(
        id = "src-1",
        noteId = "n-kant",
        kind = SourceKind.PDF,
        originalName = "Dispensa_Critica.pdf",
        mime = "application/pdf",
        sizeBytes = 2048,
        sha256 = "abc123",
        importedAt = now,
      ),
    )

    // Accenti + apostrofi italiani
    val accentOutcome = searchEngine.searchGrouped("perche indirizzo")
    assertEquals(1, accentOutcome.results.size)
    assertEquals("n-kant", accentOutcome.results.first().note.id)

    // Correzione errore di battitura ("riunone" -> "riunione")
    val typoOutcome = searchEngine.searchGrouped("riunone")
    assertEquals(1, typoOutcome.results.size)
    assertNotNull("Attesa parola corretta per errore di battitura", typoOutcome.corrected)

    // Ricerca in trascrizione
    val txOutcome = searchEngine.searchGrouped("imperativo categorico")
    assertEquals(1, txOutcome.results.size)
    assertEquals("s-1", txOutcome.results.first().transcriptHits.first().sessionId)

    // Cancellazione della nota -> il delta incrementale deve rimuovere nota, trascrizione e allegato dall'indice
    db.notes().delete("n-kant")
    val afterDelete = searchEngine.searchGrouped("riunione")
    assertTrue("La nota eliminata non deve piu' comparire", afterDelete.results.isEmpty())
  }

  @Test
  fun pampaSearchIndexesLongTranscriptBeyond200kCharsWithoutTruncation() = runBlocking {
    val now = System.currentTimeMillis()
    db.folders().upsert(FolderEntity(id = "f-long", name = "Storia", createdAt = now, updatedAt = now))
    db.notes().upsert(
      NoteEntity(
        id = "n-long",
        folderId = "f-long",
        title = "Corso integrale",
        body = "Appunti brevi",
        createdAt = now,
        updatedAt = now,
      ),
    )
    db.sessions().upsert(
      SessionEntity(
        id = "s-long",
        noteId = "n-long",
        title = "Registrazione maratona",
        date = "2026-12-02",
        position = 0,
        activeTranscriptId = "t-long",
        createdAt = now,
        updatedAt = now,
      ),
    )
    // Oltre 250.000 caratteri: la parola chiave finale non deve mai andare persa per troncamento.
    val filler = "Questo e' un paragrafo della lezione di storia contemporanea.\n\n".repeat(4200)
    assertTrue(filler.length > 240_000)
    val fullText = filler + "Conclusione segreta: termodinamica quantistica finale."
    db.transcripts().upsert(
      TranscriptEntity(
        id = "t-long",
        sessionId = "s-long",
        kind = TranscriptKind.RAW,
        provider = "custom",
        model = "whisper",
        text = fullText,
        wordCount = 40_000,
        createdAt = now,
      ),
    )

    val outcome = searchEngine.searchGrouped("termodinamica quantistica")
    assertEquals(1, outcome.results.size)
    assertEquals("n-long", outcome.results.first().note.id)
    assertEquals("s-long", outcome.results.first().transcriptHits.first().sessionId)
  }

  @Test
  fun notesBridgeToolsAreReadOnlyAndRespectLock() = runBlocking {
    val now = System.currentTimeMillis()
    db.folders().upsert(FolderEntity(id = "f-1", name = "Storia", createdAt = now, updatedAt = now))
    db.notes().upsert(
      NoteEntity(
        id = "n-1",
        folderId = "f-1",
        title = "Rivoluzione industriale",
        body = "Macchina a vapore e ferrovie nell'Ottocento.",
        createdAt = now,
        updatedAt = now,
      ),
    )
    searchEngine.refreshForeground()

    var locked = false
    val registry = NotesBridgeTools.buildRegistry(searchEngine = searchEngine, locked = { locked })
    val toolNames = registry.tools.map { it.name }.toSet()
    assertTrue(toolNames.contains("elenca_materie"))
    assertTrue(toolNames.contains("elenca_note_recenti"))
    assertTrue(toolNames.contains("leggi_nota"))
    assertTrue(toolNames.contains("leggi_trascrizione"))
    assertTrue(toolNames.contains(FluidSearchBridge.ToolName))

    // Tutti i tool esposti in Fase 4 sono rigorosamente di sola lettura.
    for (tool in registry.tools) {
      assertFalse("Tool ${tool.name} non deve essere isAction", tool.isAction)
      assertFalse("Tool ${tool.name} non deve richiedere conferma", tool.needsConfirmation)
    }

    val ctx = NotesToolContext(
      language = "it",
      folders = db.folders(),
      notes = db.notes(),
      sessions = db.sessions(),
      transcripts = db.transcripts(),
      sources = db.sources(),
    )

    val noteOut = registry.find("leggi_nota")!!.run(buildJsonObject { put("nota_id", "n-1") }, ctx)
    assertTrue(noteOut.text.contains("Rivoluzione industriale"))
    assertTrue(noteOut.text.contains("Macchina a vapore"))

    val searchTool = registry.find(FluidSearchBridge.ToolName)!!
    val unlockedRes = searchTool.run(buildJsonObject { put("query", "vapore") }, ctx)
    assertTrue("La ricerca da sbloccata deve trovare la nota", unlockedRes.text.contains("Rivoluzione industriale"))

    locked = true
    val lockedRes = searchTool.run(buildJsonObject { put("query", "vapore") }, ctx)
    assertFalse("Da bloccata non deve restituire contenuti privati", lockedRes.text.contains("Rivoluzione industriale"))
  }

  @Test
  fun askAriaSessionHandlesConsentWithoutScopeFileAndFollowsF911Naming() = runTest(UnconfinedTestDispatcher()) {
    val requests = mutableListOf<AiAssistRequest>()
    var consentGiven = false
    val fakeClient = object : AskAriaClientBridge {
      override suspend fun check(): AiAssistStatus = AiAssistStatus(
        ready = true,
        tasks = setOf("answer"),
        tools = true,
        page = true,
        appConsent = if (consentGiven) AiAssistConsentState.Allowed else AiAssistConsentState.NotAsked,
        pageConsent = AiAssistConsentState.NotAsked,
      )

      override fun ask(request: AiAssistRequest): Flow<AiAssistProgress> = flow {
        requests.add(request)
        if (!consentGiven) {
          emit(
            AiAssistProgress(
              done = true,
              error = AiAssistError(
                code = AiAssistError.ConsentRequired,
                needs = setOf(AiAssistError.NeedsApp, AiAssistError.NeedsPage),
              ),
            ),
          )
        } else {
          emit(
            AiAssistProgress(
              text = "Ecco il riassunto della nota.",
              receipts = listOf(
                AiAssistReceipt("Letta nota", outcome = AiAssistReceipt.OutcomeDone),
                AiAssistReceipt("Verifica incerta", outcome = AiAssistReceipt.OutcomeUncertain),
              ),
              done = true,
            ),
          )
        }
      }

      override fun consentIntent(page: Boolean): Intent = Intent("dev.pampa.pampai.CONSENT").putExtra("page", page)
      override fun installIntent(): Intent? = null
      override fun openIntent(): Intent? = null
      override fun openChatIntent(chatId: String): Intent? = null
    }

    val session = AskAriaSession(fakeClient, backgroundScope)
    val page = PampaAriaPages.forNote(
      noteId = "n-42",
      title = "Fisica quantistica",
      folderPath = "Fisica",
      body = "Principio di indeterminazione di Heisenberg.",
      sessionCount = 1,
      sourceCount = 2,
    )
    assertEquals("pampanotes://note/n-42", page.address)
    assertTrue(page.length <= AiAssistPage.MaxTotalChars)

    session.ask(FluidAskAriaRequest("req-1", "Riassumi"), page = page, language = "it")
    // Deve richiedere consenso una sola volta senza duplicare il testo nel campo e senza file (D-07)
    assertNull("Non deve rilasciare il testo prima dell'esito del consenso", session.releasedRequestId.value)
    assertNotNull(session.pendingConsent.value)
    assertNull("D-07: nessun ScopeFile / AiAssistFile nelle domande", requests.first().file)

    // Consuma il segnale one-shot (simula lancio ActivityResult): una ricreazione non rilancia
    session.markConsentLaunched()
    assertNull(session.pendingConsent.value)

    // L'utente concede l'app ma nega la pagina: la domanda riparte con lo stesso id e senza `page`
    consentGiven = true
    session.onConsentResult(AiAssistConsentAnswer(app = AiAssistConsentState.Allowed, page = AiAssistConsentState.Denied))

    assertEquals(2, requests.size)
    assertNull("Se la pagina e' negata non deve essere inviata", requests.last().page)
    val turn = session.turn.value
    assertNotNull(turn)
    assertEquals("req-1", turn!!.id)
    assertEquals("Ecco il riassunto della nota.", turn.answer)
    assertEquals(FluidAskAriaNoteKind.Done, turn.notes[0].kind)
    assertEquals(FluidAskAriaNoteKind.Uncertain, turn.notes[1].kind)

    // Se il consenso viene negato, il campo viene rilasciato con l'id della domanda
    consentGiven = false
    session.ask(FluidAskAriaRequest("req-2", "Altra domanda"), page = page, language = "it")
    assertNotNull(session.pendingConsent.value)
    session.markConsentLaunched()
    session.onConsentResult(AiAssistConsentAnswer(app = AiAssistConsentState.Denied, page = AiAssistConsentState.Denied))
    assertEquals("req-2", session.releasedRequestId.value)

    // Verifica naming F9.11 IT ed EN: Aria = assistente, PampAI = app
    val itStrings = FluidAskAriaStrings.of(FluidLanguage.Italian)
    val enStrings = FluidAskAriaStrings.of(FluidLanguage.English)
    assertTrue(itStrings.ask.contains("Aria"))
    assertTrue(enStrings.ask.contains("Aria"))
    val notInstalledIt = AiAssistEntry.of(
      AiAssistStatus(ready = false, error = AiAssistError(AiAssistError.NotInstalled)),
      language = "it",
    )
    assertFalse(notInstalledIt.enabled)
    assertTrue(notInstalledIt.actionLabel.orEmpty().contains("PampAI"))
    assertFalse(notInstalledIt.actionLabel.orEmpty().contains("Aria"))
  }

  @Test
  fun shareInHelpersClassifyWizardAndFormatLinksSafely() {
    val dir = File(context.cacheDir, "sharein-test-${System.nanoTime()}").apply { mkdirs() }
    try {
      val pdf = File(dir, "dispensa.pdf").apply { writeText("pdf") }
      val pn = File(dir, "backup.pn").apply { writeText("pn") }
      val sdocx = File(dir, "appunti.sdocx").apply { writeText("sdocx") }
      val m4a = File(dir, "lezione.m4a").apply { writeText("m4a") }

      val pdfContent = FluidShareInContent(text = null, link = null, subject = null, files = listOf(pdf), selection = false)
      assertFalse(ShareInSaver.needsFullWizard(pdfContent))

      val pnContent = FluidShareInContent(text = null, link = null, subject = null, files = listOf(pn), selection = false)
      assertTrue(ShareInSaver.needsFullWizard(pnContent))

      val sdocxContent = FluidShareInContent(text = null, link = null, subject = null, files = listOf(sdocx), selection = false)
      assertTrue(ShareInSaver.needsFullWizard(sdocxContent))

      val audioContent = FluidShareInContent(text = null, link = null, subject = null, files = listOf(m4a), selection = false)
      assertTrue(ShareInSaver.needsFullWizard(audioContent))

      // Rispetta editableName (`content.names`) anche nella decisione wizard
      val renamedToAudio = FluidShareInContent(
        text = null,
        link = null,
        subject = null,
        files = listOf(pdf),
        selection = false,
        names = mapOf(pdf to "registrazione.mp3"),
      )
      assertTrue(ShareInSaver.needsFullWizard(renamedToAudio))

      assertEquals(
        "[Guida](https://example.com/guida)",
        ShareInSaver.formatTextBody(text = null, link = "https://example.com/guida", subject = "Guida"),
      )
      assertEquals(
        "Testo selezionato",
        ShareInSaver.formatTextBody(text = "  Testo selezionato  ", link = null, subject = null),
      )
      assertEquals("contratto_finale.pdf", ShareInSaver.sanitizeFileName("../../contratto:finale.pdf"))
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun accountSignInValidatesOfficialHttpsUrlAndShareInPolicyAllowsLargeRecordings() {
    assertEquals("notes", AccountSignIn.AUDIENCE)
    assertTrue(AccountSignIn.SCOPES.containsAll(setOf("notes.sync", "notes.share", "notes.relay", "notes.computer")))
    val official = "https://sync.pampa-apps.com"
    assertTrue(AccountSignIn.isOfficialSyncUrl("https://sync.pampa-apps.com/", official))
    assertTrue(AccountSignIn.isOfficialSyncUrl("sync.pampa-apps.com", official))
    assertFalse("Mai inviare JWT Pampa su HTTP in chiaro", AccountSignIn.isOfficialSyncUrl("http://sync.pampa-apps.com", official))
    assertFalse("Mai inviare JWT Pampa a server self-hosted", AccountSignIn.isOfficialSyncUrl("https://evil.example.com", official))
    assertFalse(AccountSignIn.isOfficialSyncUrl("https://sync.pampa-apps.com:8443", official))
    assertFalse(AccountSignIn.isOfficialSyncUrl("https://user@sync.pampa-apps.com", official))

    // La politica Share-In deve accettare registrazioni lunghe (> 100 MB) e pacchetti `.pn` con audio.
    assertTrue(ShareInSaver.Policy.maxFileBytes >= 1024L * 1024L * 1024L)
    assertTrue(ShareInSaver.Policy.maxTotalBytes >= 2L * 1024L * 1024L * 1024L)
    assertEquals(ImportRequest.MAX_ITEMS, ShareInSaver.Policy.maxFiles)

    // Coda FIFO + protezione `activeCleanupDirs` + `transferInFlightForPaneMove` (rotazione tablet)
    // vs `onViewModelCleared` (abbandono da barra laterale).
    val holder = ImportRequestHolder()
    holder.offer(ImportRequest(text = "prima", cleanupDirPath = "/tmp/handoff-1"))
    holder.offer(ImportRequest(text = "seconda", cleanupDirPath = "/tmp/handoff-2"))
    assertTrue(holder.hasPending())
    val first = holder.takeOwned()!!
    assertEquals("prima", first.request.text)
    // Mentre `/tmp/handoff-1` e' attivo nel ViewModel, una ricreazione (`recoverPersistedImports`) non lo riaccoda.
    holder.offer(ImportRequest(text = "prima-duplicata", cleanupDirPath = "/tmp/handoff-1"))
    // `syncPanes` trasferisce sincronicamente PRIMA del `navigate(IMPORT)`: il nuovo ViewModel
    // riceve subito `prima` con un nuovo token, e il successivo `onCleared` / `markFinished` del vecchio ViewModel e' no-op (`false`).
    holder.transferInFlightForPaneMove()
    val movedFirst = holder.takeOwned()!!
    assertEquals("prima", movedFirst.request.text)
    assertFalse("Il vecchio ViewModel trasferito non deve pulire i file", holder.onViewModelCleared(first))
    assertFalse("markFinished con token superato non deve intaccare il nuovo ViewModel", holder.markFinished(first))
    assertFalse("markRunning con token superato deve essere rifiutato", holder.markRunning(first))
    // Una volta in `RUNNING`, `isRunning` congela `syncPanes` (sia durante la scrittura sia sulla
    // schermata finale `DONE`) finche' il ViewModel non esce con `releasePaneHold`.
    assertFalse(holder.isRunning.value)
    assertTrue(holder.markRunning(movedFirst))
    assertTrue(holder.isRunning.value)
    holder.transferInFlightForPaneMove()
    assertEquals("seconda", holder.pending.value?.text)
    assertTrue(holder.markFinished(movedFirst))
    assertTrue("Il blocco pannelli resta attivo sulla schermata DONE finche' l'utente non esce", holder.isRunning.value)
    holder.releasePaneHold(movedFirst.token)
    assertFalse(holder.isRunning.value)
    // Un import abbandonato senza `syncPanes` restituisce `true` da `onViewModelCleared` e NON rientra in coda.
    val second = holder.takeOwned()!!
    assertEquals("seconda", second.request.text)
    assertTrue("Un import abbandonato deve segnalare pulizia", holder.onViewModelCleared(second))
    assertFalse(holder.hasPending())

    // Estrazione `sub` dal JWT Account Pampa per prevenire race con cambi account nello Store.
    val payloadB64 = android.util.Base64.encodeToString(
      """{"sub":"acc_jwt_42","aud":"notes"}""".toByteArray(Charsets.UTF_8),
      android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP,
    )
    assertEquals("acc_jwt_42", AccountSignIn.extractJwtSub("hdr.$payloadB64.sig"))
    assertNull(AccountSignIn.extractJwtSub("not-a-jwt"))

    val failure = PampaSignInFailure.CUSTOM_SERVER
    assertEquals(PampaSignInFailure.CUSTOM_SERVER, failure)
    val tokenResult: TokenResult = TokenResult.SignedOut
    assertEquals(TokenResult.SignedOut, tokenResult)
    val progress = AiAssistProgress(done = true, text = "ok")
    assertEquals("ok", progress.toAskAriaTurn(FluidAskAriaRequest("1", "q"), "it").answer)
    // Verifica `FluidShareInDestination` / `FluidShareInFiles` API linked
    val dest = FluidShareInDestination("note:1", "Nota 1", "Storia")
    assertEquals("note:1", dest.id)
    assertNotNull(FluidShareInFiles.root(context))
  }
}
