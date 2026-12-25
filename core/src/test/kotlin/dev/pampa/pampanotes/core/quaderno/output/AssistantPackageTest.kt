package dev.pampa.pampanotes.core.quaderno.output

import dev.pampa.pampanotes.core.export.ExportLabels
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
    writer.write(listOf(writer.entry(lesson(), listOf("Fisica", "Ottica"), sheet), writer.entry(other, listOf("Fisica", "Ottica"))), folder.root, "Fisica", 1_760_000_000_000, out) {}
    val files = entries(out.toByteArray())
    val root = "pampa-notes-fisica/"
    assertTrue(files.keys.toString(), files.keys.all { it.startsWith(root) })
    for (name in listOf("INDEX.md", "SKILL.md", "instructions.md", "README-FOR-AI.md", "manifest.json")) assertTrue(name, root + name in files)
    assertFalse("a Pampa Notes file has its own format", root + "native.json" in files)

    val notes = files.filterKeys { it.startsWith(root + "notes/") && it.endsWith(".md") }
    val written = notes.entries.single { "La luce va dritta." in it.value && "Buongiorno" !in it.value }
    val spoken = notes.entries.single { "Buongiorno" in it.value }
    assertTrue("the recording without words is said to have none", "Non ancora trascritta" in written.value)
    assertTrue("[pagina 2 nel PDF]" in written.value && "[pagina 1 nel PDF]" !in written.value)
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
    assertTrue(passages.all { it.partEndMs > it.partStartMs })
    assertEquals(passages.map { it.sessionStartMs }, passages.map { it.sessionStartMs }.sorted())
    assertTrue(version(Said("senza tempi")).passages(voice).isEmpty())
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
}
