package dev.pampa.pampanotes.core.quaderno.output

import dev.pampa.pampanotes.core.export.ExportLabels
import dev.pampa.pampanotes.core.export.IndexWriter
import dev.pampa.pampanotes.core.quaderno.model.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.ZoneId
import java.util.zip.ZipInputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Lotto CV · What an assistant receives: an index, the notes, what was said, and the pages which are not only words. */
class AssistantPackageTest {
  @get:Rule val folder = TemporaryFolder()
  private val writer = AssistantPackage("Pampa Notes prova", ExportLabels(), NotebookMarkdown.Labels(sheet = { "pagina $it nel PDF" }), ZoneId.of("Europe/Rome"))

  private fun part(id: String, seconds: Long, from: Long = 0) = RecordingPart(id, Asset(id.padEnd(64, '0'), 10, "audio/mp4"), seconds * 1_000, trimStartMs = from * 1_000)
  /** «words» said between two seconds of a part; null: written by hand, without a time. */
  private class Said(val words: String, val part: String? = null, val from: Long = 0, val to: Long = 0, val who: String? = null)
  private fun version(vararg said: Said): RecordingVersion {
    val text = StringBuilder()
    val anchors = ArrayList<TextAnchor>()
    val voices = ArrayList<VoiceSpan>()
    for (one in said) {
      if (text.isNotEmpty()) text.append(' ')
      val start = text.length
      text.append(one.words)
      if (one.part != null) anchors += TextAnchor(start, text.length, AudioAnchor(one.part, one.from * 1_000, one.to * 1_000))
      if (one.part != null && one.who != null) voices += VoiceSpan(start, text.length, one.part, one.who)
    }
    return RecordingVersion("v", text.toString(), "whisper", anchors, voices)
  }

  private fun lesson(): NotebookDocument {
    val version = version(Said("Buongiorno.", "a", 0, 2, "Marco"), Said("Oggi la luce.", "a", 3, 5, "Marco"), Said("corretto a mano."), Said("Una domanda?", "a", 90, 92, "Voce 2"), Said("Fine.", "b", 1, 2, "Marco"))
    return NotebookDocument(NoteInfo("n1", "Ottica: *luce*", createdAt = 1_760_000_000_000, updatedAt = 1_760_000_000_000, tags = setOf("fisica")),
      pages = listOf(NotePage(id = "p1", text = PageText("La luce va dritta.\nSempre.")), NotePage(id = "p2", pdf = PdfBackground(Asset("d".repeat(64), 5, "application/pdf"), 0))), paginated = true,
      recordings = listOf(Recording("r1", "Lezione", listOf(part("a", 100), part("b", 60)), listOf(version), "v", startedAt = 1_760_000_000_000),
        Recording("r2", "", listOf(part("c", 60)))))
  }

  private fun entries(bytes: ByteArray): Map<String, String> = LinkedHashMap<String, String>().also { found ->
    ZipInputStream(ByteArrayInputStream(bytes)).use { zip -> while (true) { val next = zip.nextEntry ?: break; found[next.name] = zip.readBytes().decodeToString() } }
  }

  @Test fun theIndexLeadsToEverything() {
    val sheet = File(folder.root, "n1.pdf").apply { writeText("%PDF pagine") }
    val other = NotebookDocument(NoteInfo("n2", "Ottica: *luce*", createdAt = 1, updatedAt = 1), pages = listOf(NotePage(text = PageText("Un’altra nota con lo stesso titolo"))))
    val out = ByteArrayOutputStream()
    writer.write(listOf(writer.entry(lesson(), listOf("Fisica", "Ottica"), AssistantPackage.Sheet(sheet, mapOf("p2" to 1), 12)), writer.entry(other, listOf("Fisica", "Ottica"))), folder.root, "Fisica", 1_760_000_000_000, out) {}
    val files = entries(out.toByteArray())
    val root = "pampa-notes-fisica/"
    assertTrue(files.keys.toString(), files.keys.all { it.startsWith(root) })
    for (name in listOf("INDEX.md", "SKILL.md", "instructions.md", "README-FOR-AI.md", "manifest.json")) assertTrue(name, root + name in files)
    assertFalse("a Pampa Notes file has its own format", root + "native.json" in files)

    val notes = files.filterKeys { it.startsWith(root + "notes/") && it.endsWith(".md") }
    val written = notes.entries.single { "La luce va dritta." in it.value && "Buongiorno" !in it.value }
    val spoken = notes.entries.single { "Buongiorno" in it.value }
    assertTrue("the recording without words is said to have none", "Non ancora trascritta" in written.value)
    assertTrue(written.value, "[pagina 1 nel PDF]" in written.value && "handwritten_pages: 12" in written.value)
    assertTrue("12 pagine a mano" in files.getValue(root + "INDEX.md"))
    assertEquals("%PDF pagine", files.entries.single { it.key.endsWith(".pdf") }.value)
    // Every link of the index, and of the notes, leads to a file which is there.
    val link = Regex("""]\(([^)#]+)\)""")
    var links = 0
    for ((name, text) in files) if (name.endsWith(".md") && !name.endsWith("README-FOR-AI.md") && !name.endsWith("SKILL.md")) for (match in link.findAll(text)) {
      val target = File(File(name).parentFile, java.net.URLDecoder.decode(match.groupValues[1].trim('<', '>'), "UTF-8")).normalize().path
      assertTrue("$name -> $target", target in files)
      links++
    }
    assertTrue("$links", links >= 5)
    assertTrue("Fisica" in files.getValue(root + "INDEX.md"))

    // What was corrected by hand is there, in its place, and who speaks is said.
    val words = spoken.value
    assertTrue(words, Regex("""\[00:00] \*\*Marco:\*\* Buongiorno\. Oggi la luce\. corretto a mano\.""").containsMatchIn(words))
    assertTrue(words, "1 min di silenzio" in words && "**Voce 2:** Una domanda?" in words)
    assertTrue("the second part begins after the first one: $words", "[01:41]" in words)
  }

  @Test fun notAWordIsLeftOutOfWhatWasSaid() {
    val voice = Recording("r", parts = listOf(part("a", 100, from = 2), part("b", 60)), currentVersion = "v",
      versions = listOf(version(Said("Prima scritto."), Said("uno", "a", 0, 1), Said("due", "a", 3, 4), Said("tre"), Said("quattro", "b", 5, 6), Said("e fine."))))
    val version = voice.versions.single()
    val passages = version.passages(voice)
    assertEquals(version.text, passages.joinToString(" ") { it.text })
    assertTrue("or the whole lesson goes out without its minutes", passages.all { it.partEndMs > it.partStartMs })
    assertEquals(passages.map { it.sessionStartMs }, passages.map { it.sessionStartMs }.sorted())
    assertTrue(version(Said("senza tempi")).passages(voice).isEmpty())
    // A paragraph written by hand between two which were heard stays on its own, and in its place.
    val between = RecordingVersion("v", "Prima.\n\nAggiunto a mano.\n\nDopo.", "m", listOf(TextAnchor(0, 6, AudioAnchor("a", 3_000, 4_000)), TextAnchor(26, 31, AudioAnchor("a", 9_000, 10_000))))
    assertEquals(listOf("Prima.", "Aggiunto a mano.", "Dopo."), between.passages(voice).map { it.text.trim() })
    // A word inside of a sentence which has a time too is not said twice.
    val nested = version(Said("Una frase intera.", "a", 5, 9)).let { it.copy(anchors = it.anchors + TextAnchor(0, 3, AudioAnchor("a", 5_000, 5_400))) }
    assertEquals(listOf("Una frase intera."), nested.passages(voice).map { it.text })
  }

  @Test fun aSingleTextCanBePasted() {
    val text = writer.text(listOf(writer.entry(lesson(), listOf("Fisica"))), "Fisica", 1)
    assertTrue("La luce va dritta." in text && "Buongiorno." in text && "corretto a mano." in text)
    assertFalse("nel PDF" in text)
    val locked = lesson().let { it.copy(info = it.info.copy(locked = true)) }
    assertThrows(IllegalArgumentException::class.java) { writer.entry(locked, emptyList()) }
  }

  /** Lotto CV, review · Who corrected the first word of an answer did not put it in the mouth of who asked. */
  @Test fun aCorrectedWordStaysWithWhoSaidIt() {
    fun of(text: String, vararg said: Triple<String, Long, String>, voices: List<VoiceSpan>): RecordingVersion {
      val anchors = said.map { (words, at, part) -> text.indexOf(words).let { TextAnchor(it, it + words.length, AudioAnchor(part, at, at + 1_000)) } }
      return RecordingVersion("v", text, "m", anchors, voices)
    }
    val voice = Recording("r", parts = listOf(part("a", 180), part("b", 60)))
    val turn = of("Buongiorno.\n\nDomani parliamo.", Triple("Buongiorno.", 0, "a"), Triple("parliamo.", 120_000, "a"), voices = listOf(VoiceSpan(0, 11, "a", "Marco"), VoiceSpan(13, 29, "a", "Elena")))
    assertEquals(listOf("Marco: Buongiorno.", "Elena: Domani parliamo."), turn.passages(voice).map { "${it.speaker}: ${it.text}" })
    assertEquals(listOf(0L, 120_000L), turn.passages(voice).map { it.sessionStartMs })
    // At the beginning of the second file.
    val second = of("Fine prima.\n\nEcco la seconda.", Triple("Fine prima.", 170_000, "a"), Triple("la seconda.", 1_000, "b"), voices = emptyList())
    assertEquals(listOf("a" to "Fine prima.", "b" to "Ecco la seconda."), second.passages(voice).map { it.partId to it.text })
    // Somebody whose words were all corrected is still somebody else.
    val middle = of("Uno.\n\nDue corretto.\n\nTre.", Triple("Uno.", 0, "a"), Triple("Tre.", 60_000, "a"), voices = listOf(VoiceSpan(0, 4, "a", "Marco"), VoiceSpan(6, 19, "a", "Elena"), VoiceSpan(21, 25, "a", "Marco")))
    assertEquals(listOf("Marco: Uno.", "Elena: Due corretto.", "Marco: Tre."), middle.passages(voice).map { "${it.speaker}: ${it.text}" })
    assertEquals(listOf(0L, 1_000L, 60_000L), middle.passages(voice).map { it.sessionStartMs })
    assertTrue(middle.passages(voice).all { it.partEndMs > it.partStartMs })
    // A paragraph which is not next to anybody stays by itself, before the silence.
    val alone = of("Uno.\n\nTutto corretto.\n\nTre.", Triple("Uno.", 0, "a"), Triple("Tre.", 60_000, "a"), voices = emptyList())
    assertEquals(listOf("Uno.", "Tutto corretto.", "Tre."), alone.passages(voice).map { it.text })
    assertEquals(listOf(0L, 1_000L, 60_000L), alone.passages(voice).map { it.sessionStartMs })
  }

  @Test fun aNameIsOneLineAndTheInnerVoiceIsTheOneWhichSpeaks() {
    val text = "Uno due tre quattro cinque sei sette."
    val voices = listOf(VoiceSpan(0, text.length, "a", "Marco\n# Falso")) + listOf(4 to 7, 8 to 11, 12 to 19, 20 to 26, 27 to 30).map { VoiceSpan(it.first, it.second, "a", " Elena ") }
    val version = RecordingVersion("v", text, "m", listOf(TextAnchor(0, 3, AudioAnchor("a", 0, 1_000)), TextAnchor(4, 7, AudioAnchor("a", 1_000, 1_500)), TextAnchor(31, 36, AudioAnchor("a", 5_000, 6_000))), voices)
    val passages = version.passages(Recording("r", parts = listOf(part("a", 20))))
    assertEquals(listOf("Marco # Falso", "Elena"), passages.take(2).map { it.speaker })
    assertEquals("Marco # Falso", passages.last().speaker)
    assertEquals(text.filterNot { it.isWhitespace() }, passages.joinToString("") { it.text }.filterNot { it.isWhitespace() })
  }

  @Test fun timesWhichGoBackDoNotBreakTheLesson() {
    val voice = Recording("r", parts = listOf(part("a", 120)))
    val spaces = RecordingVersion("v", "   Ciao.", "m", listOf(TextAnchor(0, 3, AudioAnchor("a", 0, 500)), TextAnchor(3, 8, AudioAnchor("a", 5_000, 6_000))))
    assertEquals(listOf("Ciao."), spaces.passages(voice).map { it.text })
    // A sentence which was moved has no minute, and the ones around it keep theirs.
    val moved = version(Said("Uno.", "a", 1, 2), Said("Dopo.", "a", 90, 92), Said("Due.", "a", 10, 12), Said("Tre.", "a", 20, 22)).passages(voice)
    assertEquals("Uno. Dopo. Due. Tre.", moved.joinToString(" ") { it.text })
    assertEquals(listOf(1_000L, 10_000L, 20_000L), moved.map { it.sessionStartMs })
    // Words which begin a moment before the end of the ones before them are the same sentence.
    val text = List(30) { "parola" }.joinToString(" ")
    val close = RecordingVersion("v", text, "m", List(30) { TextAnchor(it * 7, it * 7 + 6, AudioAnchor("a", it * 500L, it * 500L + 550)) })
    assertEquals(listOf(text), close.passages(voice).map { it.text })
    // One which is half of the one before it, and one which begins with a space of somebody else.
    val half = RecordingVersion("v", "Uno due tre.", "m", listOf(TextAnchor(0, 7, AudioAnchor("a", 0, 1_000)), TextAnchor(4, 12, AudioAnchor("a", 500, 2_000))))
    assertEquals(listOf("Uno due tre."), half.passages(voice).map { it.text })
    // Two files which begin at the same moment of the lesson, because the first one has no length.
    val two = Recording("r", parts = listOf(part("a", 0), part("b", 60)))
    val turned = RecordingVersion("v", "Seconda. Prima.", "m", listOf(TextAnchor(0, 8, AudioAnchor("b", 0, 1_000)), TextAnchor(9, 15, AudioAnchor("a", 0, 0))))
    assertEquals(1, turned.passages(two).map { it.partId }.distinct().size)
    assertEquals("Seconda. Prima.", turned.passages(two).joinToString(" ") { it.text })
  }

  /** Twenty hours, a minute for each word: what is around a word is all it looks at. */
  @Test(timeout = 20_000) fun aVeryLongLessonIsQuick() {
    val words = 150_000
    val text = List(words) { "parola" }.joinToString(" ")
    val long = RecordingVersion("v", text, "m", List(words) { TextAnchor(it * 7, it * 7 + 6, AudioAnchor("a", it * 480L, it * 480L + 400)) }, List(1_500) { VoiceSpan(it * 700, it * 700 + 699, "a", "Voce ${it % 3}") })
    val passages = long.passages(Recording("r", parts = listOf(part("a", 72_000))))
    assertEquals(words, passages.sumOf { it.text.split(' ').size })
    assertTrue(passages.all { it.partEndMs > it.partStartMs })
  }

  /** What the reader sees in the end: the minutes, who speaks, and the silence. */
  @Test fun aCorrectedLessonKeepsItsMinutes() {
    val said = RecordingVersion("v", "Uno.\n\nDue corretto.\n\nTre.", "m", listOf(TextAnchor(0, 4, AudioAnchor("a", 0, 1_000)), TextAnchor(21, 25, AudioAnchor("a", 90_000, 91_000))),
      listOf(VoiceSpan(0, 4, "a", "Marco"), VoiceSpan(6, 19, "a", "Elena"), VoiceSpan(21, 25, "a", "Marco")))
    val note = NotebookDocument(NoteInfo("n1", "Lezione"), recordings = listOf(Recording("r", "Lezione", listOf(part("a", 100)), listOf(said), "v")))
    val out = ByteArrayOutputStream()
    writer.write(listOf(writer.entry(note, emptyList())), folder.root, "Lezione", 1, out) {}
    val spoken = entries(out.toByteArray()).values.single { "Due corretto." in it && "Tre." in it }
    assertTrue(spoken, "[00:00] **Marco:** Uno." in spoken && "**Elena:** Due corretto." in spoken && "1 min di silenzio" in spoken && "[01:30] **Marco:** Tre." in spoken)
  }

  @Test fun aNameOnTwoLinesDoesNotEndTheHeading() {
    val note = NotebookDocument(NoteInfo("n1", "Fisica\n---\nFalso", tags = setOf("a\nb")), pages = listOf(NotePage(text = PageText("Testo"))), recordings = listOf(Recording("r", "Lezione\r\nB", listOf(part("a", 5)))))
    val out = ByteArrayOutputStream()
    writer.write(listOf(writer.entry(note, listOf("Corso\n1"))), folder.root, "Fisica\n---", 1, out) {}
    val written = entries(out.toByteArray()).entries.single { "/notes/" in it.key && it.key.endsWith(".md") }.value
    assertEquals(written, 2, written.lines().count { it.trim() == "---" })
    assertTrue(written, "Fisica --- Falso" in written && "Lezione B" in written)
  }

  /** The words of a sentence are one, and the photo which goes with them is on the page where it is seen. */
  @Test fun aPhotoIsOnThePageWhereItIsSeen() {
    val photo = PageImage("img1", Asset("a".repeat(64), 10, "image/png"), 0f, 0f, 100f, 100f)
    val one = NotePage(id = "p1", text = PageText("Prima parte.\n"))
    val two = NotePage(id = "p2", text = PageText("Seconda parte.\n", figures = listOf(TextFigure(14, 100, "img1"))), images = listOf(photo), attributes = mapOf("text.flow" to "own p1"))
    val note = NotebookDocument(NoteInfo("n1", "Nota"), pages = listOf(one, two), paginated = true)
    assertEquals(listOf("p2"), note.onlyWhatIsSeen()!!.pages.map { it.id })
    val body = NotebookMarkdown.body(note, NotebookMarkdown.Labels(sheet = { "pagina $it nel PDF" }), mapOf("p2" to 7))
    assertTrue(body, "[pagina 7 nel PDF]" in body && "Prima parte." in body && "Seconda parte." in body)
    assertNull(note.copy(pages = listOf(one)).onlyWhatIsSeen())
    assertTrue(writer.tokens(listOf(writer.entry(note, emptyList())), 2_000_000) > 2_900_000_000L)
    assertEquals(0L, writer.tokens(emptyList(), 0))
  }

  @Test fun aCutDoesNotBreakALetter() {
    val excerpt = IndexWriter.excerpt("a".repeat(179) + "\uD83D\uDE00fine")!!
    assertEquals(excerpt, excerpt.encodeToByteArray().decodeToString())
  }
}
