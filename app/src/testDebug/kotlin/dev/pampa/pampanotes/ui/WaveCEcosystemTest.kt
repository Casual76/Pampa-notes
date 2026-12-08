package dev.pampa.pampanotes.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import androidx.compose.material3.Text
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.account.PeopleRowEntry
import dev.antigravity.fluidengine.account.PeopleRowKind
import dev.antigravity.fluidengine.account.ShareKind
import dev.antigravity.fluidengine.account.ShareResult
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistPage
import dev.antigravity.fluidengine.ai.tools.ToolOutcome
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaStrings
import dev.antigravity.fluidengine.foundation.FluidLanguage
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.bridge.NotesBridgeTools
import dev.pampa.pampanotes.bridge.NotesToolContext
import dev.pampa.pampanotes.bridge.TimedTranscript
import dev.pampa.pampanotes.bridge.ToolPaging
import dev.pampa.pampanotes.core.db.FolderEntity
import dev.pampa.pampanotes.core.db.NoteEntity
import dev.pampa.pampanotes.core.db.PampaDatabase
import dev.pampa.pampanotes.core.db.SegmentEntity
import dev.pampa.pampanotes.core.db.SessionEntity
import dev.pampa.pampanotes.core.db.SourceKind
import dev.pampa.pampanotes.core.db.TranscriptEntity
import dev.pampa.pampanotes.core.db.TranscriptKind
import dev.pampa.pampanotes.ui.aria.AriaCapturingClipboard
import dev.pampa.pampanotes.ui.aria.AriaSelectableRegion
import dev.pampa.pampanotes.ui.aria.AriaSelection
import dev.pampa.pampanotes.ui.aria.AriaSelectionCapture
import dev.pampa.pampanotes.ui.aria.AriaSourceText
import dev.pampa.pampanotes.ui.aria.AriaTime
import dev.pampa.pampanotes.ui.aria.AriaVisibleText
import dev.pampa.pampanotes.ui.aria.AriaWords
import dev.pampa.pampanotes.ui.aria.PampaAriaPages
import dev.pampa.pampanotes.ui.note.NoteMenuLabels
import dev.pampa.pampanotes.ui.note.noteShareMenu
import dev.pampa.pampanotes.ui.share.PampaDeviceHandoff
import dev.pampa.pampanotes.ui.share.PampaLinks
import dev.pampa.pampanotes.ui.share.PeopleSendOutcome
import dev.pampa.pampanotes.ui.share.PeopleSender
import dev.pampa.pampanotes.ui.share.PeopleShareTarget
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Element

/**
 * Wave C (Integrazione Ecosistema Pampa):
 * 1. Aria contestuale: la pagina passa cio' che e' in vista nelle righe e la selezione **solo** se vera (nota, sessione
 *    col momento in ascolto e `?at=`, materia, fonte), con la privacy di Registrazioni;
 * 2. il ponte: `leggi_nota` a pagine con i metadati, `leggi_trascrizione` con `[mm:ss]`, link `?at=` e capitoli, IT/EN;
 * 3. le icone `ICON_SET` (quattro alias, uno acceso, tutti su MainActivity) e le scorciatoie;
 * 4. `PampaPeople`: indirizzi F8.12, tutti gli esiti di `ShareResult`, dispositivi contro persone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WaveCEcosystemTest {

  @get:Rule
  val rule = createComposeRule()

  private lateinit var context: Context
  private lateinit var db: PampaDatabase

  @Before
  fun setUp() {
    context = ApplicationProvider.getApplicationContext()
    db = Room.inMemoryDatabaseBuilder(context, PampaDatabase::class.java)
      .allowMainThreadQueries()
      .build()
  }

  @After
  fun tearDown() {
    db.close()
  }

  // -----------------------------------------------------------------------------------------------
  // 1. Aria contestuale
  // -----------------------------------------------------------------------------------------------

  private val longBody = buildString {
    append("# Introduzione\n\n")
    append("Le premesse del corso di filosofia moderna e il metodo.\n\n")
    append("# Kant\n\n")
    append("La critica della ragion pura distingue fenomeno e noumeno.\n\n")
    append("Le categorie dell'intelletto ordinano l'esperienza.\n\n")
    append("# Hegel\n\n")
    append("La dialettica di tesi, antitesi e sintesi.\n\n")
    repeat(60) { append("Riga di riempimento numero $it per allungare la nota oltre il tetto della pagina.\n\n") }
  }

  @Test
  fun notePage_putsVisibleSectionInLines_andSelectionOnlyWhenReallySelected() {
    val blocks = AriaVisibleText.blocks(longBody)
    val kantParagraph = blocks.indexOfFirst { longBody.substring(it.start, it.end).startsWith("La critica") }
    assertTrue(kantParagraph > 0)

    val page = PampaAriaPages.forNote(
      noteId = "n-1",
      title = "Filosofia moderna",
      folderPath = "Filosofia",
      body = longBody,
      sessionCount = 2,
      sourceCount = 1,
      visibleParagraph = kantParagraph,
      language = "it",
    )
    assertNull("Nessuna selezione: niente testo della nota come se fosse stato scelto", page.selection)
    assertEquals("pampanotes://note/n-1", page.address)
    assertTrue(page.lines.contains("Filosofia"))
    assertTrue(page.lines.contains("2 audio · 1 allegati"))
    assertTrue("La sezione in vista e' quella del paragrafo", page.lines.contains("Sezione visibile: Kant"))
    val joined = page.lines.joinToString(" ")
    assertTrue(joined.contains("In vista: La critica della ragion pura"))
    assertFalse("L'inizio della nota non e' in vista", joined.contains("Le premesse del corso"))
    assertTrue(page.lines.size <= AiAssistPage.MaxLines)
    assertTrue(page.lines.all { it.length <= AiAssistPage.MaxLineChars })
    assertTrue(page.length <= AiAssistPage.MaxTotalChars)
    assertFalse("Mai il corpo intero alla cieca", page.preview().contains("Riga di riempimento numero 59"))

    val selected = PampaAriaPages.forNote(
      noteId = "n-1",
      title = "Filosofia moderna",
      folderPath = "Filosofia",
      body = longBody,
      sessionCount = 0,
      sourceCount = 0,
      selectedText = "  fenomeno e noumeno  ",
      language = "it",
    )
    assertEquals("fenomeno e noumeno", selected.selection)
    assertTrue("Senza scorrere, in vista c'e' l'inizio", selected.lines.joinToString(" ").contains("Le premesse del corso"))

    // Le schede Audio e Fonti: le righe in vista prendono il posto dell'estratto.
    val audio = PampaAriaPages.forNote("n-1", "Filosofia moderna", "", longBody, 1, 0, visibleItems = listOf("Lezione 1 · 120 parole"), language = "en")
    assertTrue(audio.lines.contains("Lezione 1 · 120 parole"))
    assertEquals("note", audio.kind)
    assertTrue(audio.lines.contains("1 audio"))

    // Blank selection is no selection.
    assertNull(AriaSelection.clean("   \n "))
    assertEquals(AiAssistPage.MaxSelectionChars, AriaSelection.clean("x".repeat(5_000))!!.length)
  }

  @Test
  fun visibleText_mapsScrollToParagraphs() {
    assertEquals(0f, AriaVisibleText.fractionOf(itemOffset = 120, itemSize = 1000, readTop = 100), 0f)
    assertEquals(0.5f, AriaVisibleText.fractionOf(itemOffset = -400, itemSize = 1000, readTop = 100), 0.0001f)
    assertEquals(1f, AriaVisibleText.fractionOf(itemOffset = -5000, itemSize = 1000, readTop = 100), 0f)
    val body = "Uno\n\nDue\n\nTre"
    val blocks = AriaVisibleText.blocks(body)
    assertEquals(3, blocks.size)
    assertEquals("Due", body.substring(blocks[1].start, blocks[1].end))
    assertEquals(0, AriaVisibleText.paragraphAt(blocks, body.length, 0f))
    assertEquals(2, AriaVisibleText.paragraphAt(blocks, body.length, 1f))
    assertEquals(-1, AriaVisibleText.paragraphAt(emptyList(), 0, 0.5f))
    val chunks = AriaVisibleText.chunks("parola ".repeat(80), width = 40, maxLines = 3)
    assertEquals(3, chunks.size)
    assertTrue(chunks.all { it.length <= 40 })
    assertEquals("Titolo grassetto voce", AriaVisibleText.plain("## Titolo\n\n**grassetto**\n- voce"))
    assertEquals("12:34", AriaTime.stamp(754_000L))
    assertEquals("[1:02:03]", AriaTime.bracket(3_723_000L))
  }

  @Test
  fun sessionPage_carriesListeningMoment_atAddress_andRealSelection() {
    val playing = PampaAriaPages.forSession(
      sessionId = "s-1",
      title = "Lezione 3 · 2026-12-01",
      noteTitle = "Kant",
      folderPath = "Filosofia",
      transcriptText = "Testo intero della lezione che non deve finire nella selezione.",
      wordCount = 4200,
      positionMs = 754_000L,
      momentText = "Qui il professore spiega l'imperativo categorico.",
      momentStartMs = 750_000L,
      chapterLine = PampaAriaPages.chapterLine(3, 12, 720_000L, "it"),
      language = "it",
    )
    assertEquals("pampanotes://session/s-1?at=754000", playing.address)
    assertNull(playing.selection)
    assertTrue(playing.lines.contains("In ascolto al minuto 12:34"))
    assertTrue(playing.lines.contains("Capitolo 3 di 12 · [12:00]"))
    assertTrue(playing.lines.joinToString(" ").contains("Intorno a questo momento [12:30]: Qui il professore spiega"))
    assertFalse(playing.preview().contains("Testo intero della lezione"))
    assertEquals("trascrizione", playing.kind)

    val stopped = PampaAriaPages.forSession(
      sessionId = "s-1",
      title = "",
      noteTitle = "Kant",
      folderPath = null,
      transcriptText = null,
      wordCount = null,
      positionMs = 0L,
      momentText = "Il paragrafo in vista.",
      selectedText = "imperativo categorico",
      language = "en",
    )
    assertEquals("pampanotes://session/s-1", stopped.address)
    assertEquals("imperativo categorico", stopped.selection)
    assertEquals("Kant", stopped.title)
    assertTrue(stopped.lines.joinToString(" ").contains("On screen: Il paragrafo in vista."))
    assertEquals("Chapter 1 of 3 · [00:05]", PampaAriaPages.chapterLine(1, 3, 5_000L, "en"))
  }

  @Test
  fun selectionCapture_takesOnlyTheArmedCopy_andLeavesSystemClipboardAlone() = runBlocking {
    var now = 1_000L
    val capture = AriaSelectionCapture(clock = { now })
    assertFalse("Una copia normale non e' per Aria", capture.offerText("copiato a mano"))
    assertNull(capture.text)

    capture.arm()
    assertTrue(capture.offerText("  fenomeno  "))
    assertEquals("fenomeno", capture.text)
    assertFalse("Una volta sola", capture.offerText("altro"))

    capture.arm()
    now += AriaSelectionCapture.ARM_WINDOW_MS + 1
    assertFalse("Fuori dalla finestra torna una copia normale", capture.offerText("tardi"))
    assertEquals("fenomeno", capture.text)
    capture.clear()
    assertNull(capture.text)

    // Gli appunti dell'area: la copia normale arriva a quelli veri, la selezione per Aria no.
    val written = mutableListOf<String?>()
    val system = object : Clipboard {
      override suspend fun getClipEntry(): ClipEntry? = null
      override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        written += clipEntry?.clipData?.getItemAt(0)?.text?.toString()
      }
      override val nativeClipboard: ClipboardManager
        get() = context.getSystemService(ClipboardManager::class.java)
    }
    val area = AriaCapturingClipboard(system, capture)
    area.setClipEntry(ClipEntry(ClipData.newPlainText("x", "copia normale")))
    assertEquals(listOf<String?>("copia normale"), written)
    capture.arm()
    area.setClipEntry(ClipEntry(ClipData.newPlainText("x", "solo per Aria")))
    assertEquals("La selezione per Aria non tocca gli appunti di sistema", listOf<String?>("copia normale"), written)
    assertEquals("solo per Aria", capture.text)
  }

  @Test
  fun selectableRegion_providesCapturingClipboardToTheText() {
    val capture = AriaSelectionCapture()
    var inside: Clipboard? = null
    rule.setContent {
      AriaSelectableRegion(
        capture = capture,
        label = FluidAskAriaStrings.of(FluidLanguage.Italian).ask,
        onAsk = {},
      ) {
        inside = LocalClipboard.current
        Text("Testo selezionabile")
      }
    }
    rule.waitForIdle()
    assertTrue("Il testo dentro l'area scrive negli appunti di Aria", inside is AriaCapturingClipboard)
    assertEquals("Chiedi ad Aria", FluidAskAriaStrings.of(FluidLanguage.Italian).ask)
  }

  @Test
  fun folderAndSourcePages_respectRecordingsLock() {
    val notes = listOf(
      PampaAriaPages.FolderNote("Vecchia", sessions = 0, updatedAt = 1L),
      PampaAriaPages.FolderNote("Recente", sessions = 2, updatedAt = 3L),
      PampaAriaPages.FolderNote("Media", sessions = 1, updatedAt = 2L),
    )
    val school = PampaAriaPages.forFolder("Storia", "Liceo", 3, 1, notes, personal = false, recordingsLocked = true, language = "it")
    assertNotNull(school)
    assertEquals("Storia", school!!.title)
    assertEquals("materia", school.kind)
    assertNull("Le cartelle non hanno un indirizzo F8.12", school.address)
    assertEquals(listOf("Liceo", "3 note · 1 sottocartelle", "Recente: Recente · 2 audio", "Recente: Media · 1 audio", "Recente: Vecchia"), school.lines)
    assertNull(
      "Una cartella di Registrazioni bloccata non passa niente",
      PampaAriaPages.forFolder("Diario", null, 1, 0, listOf(PampaAriaPages.FolderNote("Segreto")), personal = true, recordingsLocked = true),
    )
    assertNotNull(PampaAriaPages.forFolder("Diario", null, 1, 0, emptyList(), personal = true, recordingsLocked = false))

    val source = PampaAriaPages.forSource(
      noteId = "n-7",
      fileName = "appunti.md",
      kindLabel = "MARKDOWN",
      mime = "text/markdown",
      noteTitle = "Rivoluzione francese",
      excerpt = "# Cause\n\nLa crisi finanziaria del regno.",
      personal = false,
      recordingsLocked = false,
      language = "it",
    )!!
    assertEquals("appunti.md", source.title)
    assertEquals("pampanotes://note/n-7", source.address)
    assertNull("Nessun file, nessuna selezione: R35 resta solo testo (D-07)", source.selection)
    assertTrue(source.lines.contains("Tipo: MARKDOWN · text/markdown"))
    assertTrue(source.lines.contains("Nella nota: Rivoluzione francese"))
    assertTrue(source.lines.joinToString(" ").contains("Estratto: Cause La crisi finanziaria del regno."))
    assertNull(PampaAriaPages.forSource("n-7", "diario.txt", "TEXT", "text/plain", "Diario", "segreto", personal = true, recordingsLocked = true))

    assertTrue(AriaSourceText.isTextual(SourceKind.MARKDOWN, null, "x"))
    assertTrue(AriaSourceText.isTextual(SourceKind.OTHER, "text/plain", "x"))
    assertTrue(AriaSourceText.isTextual(SourceKind.OTHER, null, "nota.MD"))
    assertFalse(AriaSourceText.isTextual(SourceKind.PDF, "application/pdf", "a.pdf"))
    // Un carattere di piu' byte tagliato in fondo si toglie, non diventa «�».
    val bytes = "caffè".toByteArray(Charsets.UTF_8)
    assertEquals("caff", AriaSourceText.decode(bytes, bytes.size - 1))
    assertEquals("caffè", AriaSourceText.decode(bytes, bytes.size))
    val file = File(context.cacheDir, "wave-c-${System.nanoTime()}.md").apply { writeText("Ciao ".repeat(5_000)) }
    try {
      val read = AriaSourceText.read(file, maxBytes = 100)
      assertEquals(100, read!!.length)
    } finally {
      file.delete()
    }
  }

  @Test
  fun ariaWords_followF911_andBothLanguages() {
    assertEquals(AriaWords.Italian, AriaWords.of("it-IT"))
    assertEquals(AriaWords.English, AriaWords.of("fr"))
    assertFalse(AriaWords.Italian.toString().contains("PampAI"))
    assertFalse(AriaWords.English.toString().contains("PampAI"))
    assertNotEquals(AriaWords.Italian.onScreen, AriaWords.English.onScreen)
  }

  // -----------------------------------------------------------------------------------------------
  // 2. Il ponte: leggi_nota a pagine, leggi_trascrizione coi tempi
  // -----------------------------------------------------------------------------------------------

  private fun ctx(language: String = "it") = NotesToolContext(
    language = language,
    folders = db.folders(),
    notes = db.notes(),
    sessions = db.sessions(),
    transcripts = db.transcripts(),
    sources = db.sources(),
    segments = db.segments(),
  )

  @Test
  fun readNote_paginatesLongNotesWithoutLosingText() = runBlocking {
    val now = System.currentTimeMillis()
    db.folders().upsert(FolderEntity(id = "f-1", name = "Filosofia", createdAt = now, updatedAt = now))
    val body = (1..400).joinToString("\n") { "Riga $it degli appunti di filosofia moderna, con parole a sufficienza." }
    assertTrue(body.length > NotesBridgeTools.NOTE_PAGE_CHARS * 3)
    db.notes().upsert(NoteEntity(id = "n-long", folderId = "f-1", title = "Appunti lunghi", body = body, createdAt = now, updatedAt = now))

    val tool = NotesBridgeTools.readTools().first { it.name == "leggi_nota" }
    val first = tool.run(buildJsonObject { put("nota_id", "n-long") }, ctx())
    assertTrue(first.text.contains("Appunti lunghi"))
    assertTrue(first.text.contains("Indirizzo: pampanotes://note/n-long"))
    assertTrue(first.text.contains("da_carattere=0"))
    assertTrue(first.text.contains("caratteri_totali=${body.length}"))
    assertTrue(first.text.contains("troncato=true"))
    val data = first.result!!.data!!
    assertEquals(0, data["da_carattere"]!!.jsonPrimitive.int)
    assertEquals(body.length, data["caratteri_totali"]!!.jsonPrimitive.int)
    assertTrue(data["troncato"]!!.jsonPrimitive.boolean)
    assertEquals(ToolOutcome.COMPLETED, first.result!!.outcome)
    assertEquals(true, first.result!!.pagination!!.hasMore)

    // Le pagine, rimesse insieme, sono gli appunti esatti.
    val rebuilt = StringBuilder()
    var from = 0
    var guard = 0
    while (true) {
      val out = tool.run(buildJsonObject { put("nota_id", "n-long"); put("da_carattere", from) }, ctx())
      val page = ToolPaging.page(body, from, NotesBridgeTools.NOTE_PAGE_CHARS)
      rebuilt.append(body, page.from, page.to)
      assertTrue(out.text.contains(body.substring(page.from, page.to)))
      val next = out.result!!.data!!["prossimo_da_carattere"]
      if (next == null || next !is JsonPrimitive || next.content == "null") break
      assertTrue(out.text.contains("Per continuare chiama leggi_nota con nota_id=n-long e da_carattere=${next.content}."))
      from = next.int
      assertTrue(++guard < 50)
    }
    assertEquals(body, rebuilt.toString())
    assertTrue(guard >= 2)

    // Oltre la fine e con un offset negativo: niente eccezioni, limiti sicuri.
    val past = tool.run(buildJsonObject { put("nota_id", "n-long"); put("da_carattere", body.length + 99) }, ctx())
    assertTrue(past.text.contains("Fine degli appunti raggiunta"))
    assertFalse(past.result!!.data!!["troncato"]!!.jsonPrimitive.boolean)
    val negative = tool.run(buildJsonObject { put("nota_id", "n-long"); put("da_carattere", -5) }, ctx())
    assertEquals(0, negative.result!!.data!!["da_carattere"]!!.jsonPrimitive.int)

    // Inglese: stesse chiavi, parole tradotte.
    val en = tool.run(buildJsonObject { put("nota_id", "n-long") }, ctx("en"))
    assertTrue(en.text.contains("Address: pampanotes://note/n-long"))
    assertTrue(en.text.contains("To continue, call leggi_nota"))
    val missing = tool.run(buildJsonObject { }, ctx("en"))
    assertEquals(ToolOutcome.ERROR, missing.result?.outcome)
    assertTrue(missing.text.contains("Provide nota_id or titolo."))
  }

  private fun clusterSegments(transcriptId: String): List<SegmentEntity> {
    val out = ArrayList<SegmentEntity>()
    var index = 0
    for (cluster in 0 until 3) {
      val base = cluster * 600_000L
      for (i in 0 until 12) {
        val start = base + i * 10_000L
        out += SegmentEntity(
          transcriptId = transcriptId,
          partId = "p-1",
          indexInPart = index++,
          partStartMs = start,
          partEndMs = start + 9_000L,
          sessionStartMs = start,
          sessionEndMs = start + 9_000L,
          text = "Frase $i del capitolo ${cluster + 1}.",
        )
      }
    }
    return out
  }

  @Test
  fun readTranscript_addsTimesLinksAndChapters_andKeepsPrivacy() = runBlocking {
    val now = System.currentTimeMillis()
    db.folders().upsert(FolderEntity(id = "f-school", name = "Storia", kind = FolderEntity.KIND_SCHOOL, createdAt = now, updatedAt = now))
    db.folders().upsert(FolderEntity(id = "f-personal", name = "Registrazioni", kind = FolderEntity.KIND_PERSONAL, createdAt = now, updatedAt = now))
    db.notes().upsert(NoteEntity(id = "n-school", folderId = "f-school", title = "Impero", body = "Appunti", createdAt = now, updatedAt = now))
    db.notes().upsert(NoteEntity(id = "n-personal", folderId = "f-personal", title = "Diario", body = "Segreto xyzzy", createdAt = now, updatedAt = now))
    for ((sessionId, noteId) in listOf("s-tx" to "n-school", "s-personal" to "n-personal")) {
      db.sessions().upsert(
        SessionEntity(id = sessionId, noteId = noteId, title = "Lezione", date = "2026-12-01", position = 0, activeTranscriptId = "t-$sessionId", createdAt = now, updatedAt = now),
      )
      val segments = clusterSegments("t-$sessionId")
      db.transcripts().upsert(
        TranscriptEntity(
          id = "t-$sessionId",
          sessionId = sessionId,
          kind = TranscriptKind.RAW,
          provider = "custom",
          model = "whisper",
          text = segments.joinToString(" ") { it.text } + if (noteId == "n-personal") " xyzzy" else "",
          wordCount = segments.size * 5,
          createdAt = now,
        ),
      )
      db.segments().insertAll(segments)
    }

    var recLocked = false
    val tool = NotesBridgeTools.readTools(recordingsLocked = { recLocked }).first { it.name == "leggi_trascrizione" }
    val out = tool.run(buildJsonObject { put("sessione_id", "s-tx") }, ctx())
    assertNotEquals(ToolOutcome.ERROR, out.result?.outcome)
    assertTrue(out.text.contains("Capitoli:"))
    assertTrue(out.text.contains("- Capitolo 1 · [00:00]"))
    assertTrue(out.text.contains("- Capitolo 2 · [10:00]"))
    assertTrue(out.text.contains("pampanotes://session/s-tx?at=600000"))
    assertTrue("Ogni paragrafo ha il suo minuto", out.text.contains("[00:00] Frase 0 del capitolo 1."))
    assertTrue("…e il link per riascoltarlo", out.text.contains("Frase 7 del capitolo 1. — pampanotes://session/s-tx\n"))
    assertTrue(out.text.contains("[01:20] Frase 8 del capitolo 1."))
    assertTrue(out.text.contains("— pampanotes://session/s-tx?at=80000"))
    assertTrue(out.text.contains("[20:00] Frase 0 del capitolo 3."))
    assertTrue("I silenzi lunghi sono una riga a se'", out.text.contains("min silenzio —]"))
    val data = out.result!!.data!!
    assertEquals(3, data["capitoli"]!!.jsonPrimitive.int)
    assertTrue(data["con_tempi"]!!.jsonPrimitive.boolean)
    assertFalse(data["troncato"]!!.jsonPrimitive.boolean)

    val en = tool.run(buildJsonObject { put("sessione_id", "s-tx") }, ctx("en"))
    assertTrue(en.text.contains("Chapters:"))
    assertTrue(en.text.contains("- Chapter 3 · [20:00]"))
    assertTrue(en.text.contains("min silence —]"))

    // Registrazioni bloccata: la sessione personale non esiste, ne' come trascrizione ne' come nota.
    recLocked = true
    val locked = tool.run(buildJsonObject { put("sessione_id", "s-personal") }, ctx())
    assertEquals(ToolOutcome.ERROR, locked.result?.outcome)
    assertFalse(locked.text.contains("xyzzy"))
    val note = NotesBridgeTools.readTools(recordingsLocked = { recLocked }).first { it.name == "leggi_nota" }
      .run(buildJsonObject { put("nota_id", "n-personal") }, ctx())
    assertEquals(ToolOutcome.ERROR, note.result?.outcome)
    assertFalse(note.text.contains("xyzzy"))
    recLocked = false
    assertTrue(tool.run(buildJsonObject { put("sessione_id", "s-personal") }, ctx()).text.contains("Frase 0 del capitolo 1."))

    // App bloccata: niente, in tutte e due le lingue.
    val appLocked = NotesBridgeTools.readTools(locked = { true }).first { it.name == "leggi_trascrizione" }
    assertTrue(appLocked.run(buildJsonObject { put("sessione_id", "s-tx") }, ctx("en")).text.contains("Pampa Notes is locked."))
    assertTrue(appLocked.run(buildJsonObject { put("sessione_id", "s-tx") }, ctx("it")).text.contains("Pampa Notes è bloccata."))
  }

  @Test
  fun timedTranscript_andPaging_arePure() {
    val segments = clusterSegments("t")
    assertTrue(TimedTranscript.timed(segments))
    assertFalse(TimedTranscript.timed(listOf(segments.first().copy(partEndMs = 0L, partStartMs = 0L))))
    val text = "a".repeat(10)
    val page = ToolPaging.page(text, 4, 3)
    assertEquals(4, page.from)
    assertEquals(7, page.to)
    assertEquals(7, page.next)
    assertTrue(page.truncated)
    val last = ToolPaging.page(text, 8, 5)
    assertEquals(10, last.to)
    assertNull(last.next)
    // Non spezza una coppia di surrogati.
    val emoji = "ab😀cd"
    assertEquals(2, ToolPaging.end(emoji, 0, 3))
    assertTrue(ToolPaging.line(page).contains("prossimo_da_carattere=7"))
  }

  // -----------------------------------------------------------------------------------------------
  // 3. Icone ICON_SET e scorciatoie
  // -----------------------------------------------------------------------------------------------

  private fun sourceFile(path: String): File =
    listOf(File(path), File("app/$path")).firstOrNull { it.exists() } ?: error("Non trovo $path da ${File(".").absolutePath}")

  private fun parse(file: File) = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
    .newDocumentBuilder().parse(file).documentElement

  private fun Element.androidAttr(name: String): String? =
    getAttributeNS("http://schemas.android.com/apk/res/android", name).takeIf { it.isNotEmpty() }

  private fun Element.children(tag: String): List<Element> {
    val nodes = getElementsByTagName(tag)
    return (0 until nodes.length).map { nodes.item(it) as Element }
  }

  private fun Element.hasLauncher(): Boolean = children("intent-filter").any { filter ->
    filter.children("action").any { it.androidAttr("name") == "android.intent.action.MAIN" } &&
      filter.children("category").any { it.androidAttr("name") == "android.intent.category.LAUNCHER" }
  }

  @Test
  fun manifest_declaresFourIconAliases_andMainActivityKeepsDeepLinks() {
    val manifest = parse(sourceFile("src/main/AndroidManifest.xml"))
    val application = manifest.children("application").single()
    val aliases = application.children("activity-alias")
    assertEquals(4, aliases.size)

    val bySet = aliases.associateBy { alias ->
      alias.children("meta-data").single { it.androidAttr("name") == "dev.pampa.account.ICON_SET" }.androidAttr("value")
    }
    assertEquals(setOf("default", "tinted", "dark", "clear"), bySet.keys)
    for ((set, alias) in bySet) {
      assertEquals(".MainActivity", alias.androidAttr("targetActivity"))
      assertEquals("true", alias.androidAttr("exported"))
      assertTrue("L'alias $set e' un'icona del launcher", alias.hasLauncher())
      assertTrue(alias.children("meta-data").any { it.androidAttr("name") == "android.app.shortcuts" && it.androidAttr("resource") == "@xml/shortcuts" })
      val icon = if (set == "default") "@mipmap/ic_launcher" else "@mipmap/ic_launcher_$set"
      assertEquals(icon, alias.androidAttr("icon"))
      assertEquals("${icon}_round", alias.androidAttr("roundIcon"))
    }
    assertEquals("Solo l'icona di serie e' accesa", listOf("default"), bySet.filterValues { it.androidAttr("enabled") == "true" }.keys.toList())
    assertTrue(bySet.filterKeys { it != "default" }.values.all { it.androidAttr("enabled") == "false" })

    val main = application.children("activity").single { it.androidAttr("name") == ".MainActivity" }
    assertEquals("true", main.androidAttr("exported"))
    assertFalse("Il LAUNCHER sta solo negli alias", main.hasLauncher())
    assertTrue(main.children("meta-data").none { it.androidAttr("name") == "android.app.shortcuts" })
    val hosts = main.children("data").filter { it.androidAttr("scheme") == "pampanotes" }.mapNotNull { it.androidAttr("host") }
    assertTrue(hosts.containsAll(listOf("endpoint", "sync", "note", "session")))

    // Le risorse delle quattro famiglie esistono (e il monocromatico per Android 13+).
    listOf(
      R.mipmap.ic_launcher, R.mipmap.ic_launcher_round,
      R.mipmap.ic_launcher_tinted, R.mipmap.ic_launcher_tinted_round,
      R.mipmap.ic_launcher_dark, R.mipmap.ic_launcher_dark_round,
      R.mipmap.ic_launcher_clear, R.mipmap.ic_launcher_clear_round,
      R.drawable.ic_launcher_monochrome,
    ).forEach { assertNotEquals(0, it) }
    for (name in listOf("ic_launcher_tinted", "ic_launcher_dark", "ic_launcher_clear")) {
      val icon = parse(sourceFile("src/main/res/mipmap-anydpi-v26/$name.xml"))
      assertEquals("adaptive-icon", icon.tagName)
      assertEquals(1, icon.children("monochrome").size)
      assertEquals("@drawable/ic_launcher_monochrome", icon.children("monochrome").single().androidAttr("drawable"))
    }
  }

  @Test
  fun shortcuts_alwaysTargetMainActivity() {
    for (path in listOf("src/main/res/xml/shortcuts.xml", "src/debug/res/xml/shortcuts.xml")) {
      val intents = parse(sourceFile(path)).children("intent")
      assertEquals(3, intents.size)
      assertTrue(path, intents.all { it.androidAttr("targetClass") == "dev.pampa.pampanotes.MainActivity" })
    }
  }

  // -----------------------------------------------------------------------------------------------
  // 4. PampaPeople e «Continua su un altro dispositivo»
  // -----------------------------------------------------------------------------------------------

  private class RecordingSender(private val answer: ShareResult? = ShareResult.Queued("id-1")) : PeopleSender {
    val devices = mutableListOf<Pair<String, String>>()
    val people = mutableListOf<List<Any>>()
    override suspend fun toMyDevices(context: Context, address: String, title: String): ShareResult {
      devices += address to title
      return answer ?: error("provider morto")
    }
    override suspend fun toPerson(context: Context, to: String, kind: ShareKind, title: String, payload: String): ShareResult {
      people += listOf(to, kind, title, payload)
      return answer ?: error("provider morto")
    }
  }

  @Test
  fun handoff_buildsF812Addresses_mapsEveryShareResult_andRoutesPeople() = runBlocking {
    assertEquals("pampanotes://note/n-1", PampaLinks.note("n-1"))
    assertEquals("pampanotes://session/s-1?at=754000", PampaLinks.session("s-1", 754_000L))
    assertEquals("pampanotes://session/s-1", PampaLinks.session("s-1", 0L))
    assertEquals("pampanotes://session/s-1", PampaLinks.session("s-1"))
    assertEquals("pampanotes://note/a%20b%2Fc", PampaLinks.note("a b/c"))
    val uuid = java.util.UUID.randomUUID().toString()
    assertEquals("pampanotes://note/$uuid", PampaLinks.note(uuid))

    assertEquals(PeopleSendOutcome.QUEUED, PeopleSendOutcome.of(ShareResult.Queued("x")))
    assertEquals(PeopleSendOutcome.NOT_ALLOWED, PeopleSendOutcome.of(ShareResult.NotAllowed))
    assertEquals(PeopleSendOutcome.NO_PEOPLE, PeopleSendOutcome.of(ShareResult.NoPeople))
    assertEquals(PeopleSendOutcome.SIGNED_OUT, PeopleSendOutcome.of(ShareResult.SignedOut))
    assertEquals(PeopleSendOutcome.UNKNOWN_PERSON, PeopleSendOutcome.of(ShareResult.UnknownPerson))
    assertEquals(PeopleSendOutcome.FAILED, PeopleSendOutcome.of(null))
    assertEquals(FluidNotificationTone.Success, PeopleSendOutcome.QUEUED.tone)
    assertTrue(PeopleSendOutcome.entries.filter { it != PeopleSendOutcome.QUEUED }.none { it.delivered })

    val devices = PeopleRowEntry("dev", PeopleRowKind.DEVICES, "", "", null, false)
    val marta = PeopleRowEntry("p-2", PeopleRowKind.PERSON, "Marta", "M", "BBBB", false)
    val classe = PeopleRowEntry("g-1", PeopleRowKind.GROUP, "4F", "4F", "CCCC", false)
    val url = "https://notes.example/s/abc"
    assertEquals(PeopleShareTarget.MyDevices("pampanotes://note/n-9", "Kant"), PampaDeviceHandoff.targetFor(devices, "n-9", url, "Kant"))
    assertEquals(PeopleShareTarget.MyDevices(url, "Kant"), PampaDeviceHandoff.targetFor(devices, null, url, "Kant"))
    assertEquals(PeopleShareTarget.Person("p-2", "Marta", "Kant", url), PampaDeviceHandoff.targetFor(marta, "n-9", url, "Kant"))
    assertEquals(PeopleShareTarget.Person("g-1", "4F", "Kant", url), PampaDeviceHandoff.targetFor(classe, "n-9", url, "Kant"))

    val sender = RecordingSender()
    assertEquals(PeopleSendOutcome.QUEUED, PampaDeviceHandoff.send(context, PampaDeviceHandoff.targetFor(devices, "n-9", url, "Kant"), sender))
    assertEquals(listOf("pampanotes://note/n-9" to "Kant"), sender.devices)
    assertEquals(PeopleSendOutcome.QUEUED, PampaDeviceHandoff.send(context, PampaDeviceHandoff.targetFor(marta, "n-9", url, "Kant"), sender))
    assertEquals(listOf(listOf<Any>("p-2", ShareKind.LINK, "Kant", url)), sender.people)
    assertEquals(PeopleSendOutcome.SIGNED_OUT, PampaDeviceHandoff.send(context, PeopleShareTarget.MyDevices("x", "y"), RecordingSender(ShareResult.SignedOut)))
    assertEquals(PeopleSendOutcome.FAILED, PampaDeviceHandoff.send(context, PeopleShareTarget.MyDevices("x", "y"), RecordingSender(null)))

    assertTrue(PampaDeviceHandoff.hasDevices(listOf(marta, devices)))
    assertFalse(PampaDeviceHandoff.hasDevices(listOf(marta, classe)))
    assertFalse("Registrazioni bloccata: niente handoff", PampaDeviceHandoff.allowed(personal = true, recordingsLocked = true))
    assertTrue(PampaDeviceHandoff.allowed(personal = true, recordingsLocked = false))
    assertTrue(PampaDeviceHandoff.allowed(personal = false, recordingsLocked = true))
    assertTrue(PampaDeviceHandoff.needsPersonalConfirm(PeopleShareTarget.Person("p", "M", "t", url), personal = true))
    assertFalse(PampaDeviceHandoff.needsPersonalConfirm(PeopleShareTarget.MyDevices("a", "t"), personal = true))
    assertFalse(PampaDeviceHandoff.needsPersonalConfirm(PeopleShareTarget.Person("p", "M", "t", url), personal = false))

    // Le frasi, in italiano e in inglese.
    val italian = localized(Locale.ITALIAN)
    val english = localized(Locale.ENGLISH)
    assertEquals("Inviato ai tuoi dispositivi", PampaDeviceHandoff.message(italian, PeopleShareTarget.MyDevices("a", "t"), PeopleSendOutcome.QUEUED))
    assertEquals("Sent to Marta", PampaDeviceHandoff.message(english, PeopleShareTarget.Person("p", "Marta", "t", url), PeopleSendOutcome.QUEUED))
    for (outcome in PeopleSendOutcome.entries) {
      assertTrue(italian.getString(outcome.devicesMessage).isNotBlank())
      assertNotEquals(italian.getString(outcome.devicesMessage), english.getString(outcome.devicesMessage))
    }
    assertEquals("Continua su un altro dispositivo", italian.getString(R.string.handoff_continue_on_device))
    assertEquals("Continue on another device", english.getString(R.string.handoff_continue_on_device))
  }

  @Test
  fun noteShareMenu_addsContinueOnDevice_onlyWithStoreDevices() {
    val labels = NoteMenuLabels(
      add = "Aggiungi", record = "Registra", sketch = "Nuovo schizzo", scan = "Scansiona", importFile = "Importa",
      pin = "Fissa", unpin = "Togli", stats = "Statistiche", tools = "Strumenti", repair = "Ripara",
      rederive = "Ricava pagine", retranscribeAll = "Ritrascrivi tutte", chooseSessions = "Scegli sessioni",
      delete = "Elimina", shareLink = "Condividi con un link", sendToDevices = "Invia ai dispositivi",
    )
    assertEquals(listOf("Condividi con un link", "Invia ai dispositivi"), noteShareMenu(labels, {}, {}).map { it.label })
    var continued = 0
    val withStore = noteShareMenu(labels.copy(continueOnDevice = "Continua su un altro dispositivo"), {}, {}, onContinueOnDevice = { continued++ })
    assertEquals(listOf("Condividi con un link", "Invia ai dispositivi", "Continua su un altro dispositivo"), withStore.map { it.label })
    withStore.last().onClick()
    assertEquals(1, continued)
    assertEquals(2, noteShareMenu(labels.copy(continueOnDevice = "Continua"), {}, {}, onContinueOnDevice = null).size)
  }

  @Test
  fun reviewHardening_disarmAndNulBinaryAndDynamicNoteBudgetAndEnglishFolderKind(): Unit = runBlocking {
    // M4 · `resetMenuBuild` azzera `copyAction` stantio e `disarm` chiude la finestra subito.
    val capture = AriaSelectionCapture(clock = { 100L })
    capture.copyAction = { _ -> }
    capture.resetMenuBuild()
    assertNull(capture.copyAction)
    capture.arm()
    capture.disarm()
    assertFalse("Dopo disarm una copia normale non viene intercettata", capture.offerText("copia normale"))

    // Minor #3 · File binario con byte NUL mascherato da .txt viene scartato.
    val binFile = File(context.cacheDir, "fake-binary.txt")
    binFile.writeBytes(byteArrayOf(0x50, 0x4B, 0x00, 0x04, 0x41))
    assertNull(AriaSourceText.read(binFile))
    binFile.delete()

    // M5 · `leggi_nota` con 20 sessioni + 15 allegati lunghi non tronca mai il corpo ne' il footer di paginazione.
    val now = 1_700_000_000_000L
    db.folders().upsert(FolderEntity(id = "f-big", name = "Fisica", createdAt = now, updatedAt = now))
    val body = "A".repeat(4_500) + "FINE_CORPO_MARKER"
    db.notes().upsert(NoteEntity(id = "n-big", folderId = "f-big", title = "Nota con tanti allegati", body = body, createdAt = now, updatedAt = now))
    for (i in 0 until 20) {
      db.sessions().upsert(
        SessionEntity(
          id = "s-big-$i",
          noteId = "n-big",
          title = "Lezione molto lunga numero $i sulla meccanica quantistica applicata",
          date = "2026-10-${(i % 28) + 1}",
          position = i,
          createdAt = now,
          updatedAt = now,
        ),
      )
    }
    for (i in 0 until 15) {
      db.sources().upsert(
        dev.pampa.pampanotes.core.db.SourceEntity(
          id = "src-big-$i",
          noteId = "n-big",
          kind = dev.pampa.pampanotes.core.db.SourceKind.PDF,
          originalName = "dispensa_universitaria_capitolo_${i}_edizione_estesa_2026.pdf",
          storedFileName = "src-$i.pdf",
          mime = "application/pdf",
          sizeBytes = 1024L,
          sha256 = "sha-$i",
          importedAt = now,
        ),
      )
    }
    val readNote = NotesBridgeTools.readTools().first { it.name == "leggi_nota" }
    val page1 = readNote.run(buildJsonObject { put("nota_id", "n-big") }, ctx())
    val nextOffset = page1.result!!.data!!["prossimo_da_carattere"]!!.jsonPrimitive.int
    assertTrue("Il footer di paginazione resta sempre intero anche con header lungo", page1.text.contains("prossimo_da_carattere=$nextOffset"))
    val page2 = readNote.run(buildJsonObject { put("nota_id", "n-big"); put("da_carattere", nextOffset) }, ctx())
    assertTrue("Nessun carattere perso tra pagina 1 e pagina 2", page2.text.contains("FINE_CORPO_MARKER"))

    // Minor #1 · `elenca_materie` localizza `type=` in inglese.
    val listFolders = NotesBridgeTools.readTools().first { it.name == "elenca_materie" }
    val enFolders = listFolders.run(buildJsonObject {}, ctx("en"))
    assertTrue(enFolders.text.contains("type=subject"))
    assertFalse(enFolders.text.contains("tipo="))
  }

  private fun localized(locale: Locale): Context =
    context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(locale) })
}
