package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.importing.PampaNoteContainer
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive.Plan
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive.Profile
import java.io.File
import java.nio.charset.CharacterCodingException
import java.security.MessageDigest
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LargeMetadataTest {
  @get:Rule val folder = TemporaryFolder()

  private fun note(value: String) = NotebookDocument(
    info = NoteInfo(id = "n", createdAt = 123), pages = listOf(NotePage(id = "p", text = PageText(value))),
  )

  private fun voice(value: String) = Recording(id = "r", parts = emptyList(), currentVersion = "v",
    versions = listOf(RecordingVersion(id = "v", text = value, model = "漢")))

  private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()

  @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
  @Test fun externalContextualSerializersCannotChangePagesOrTranscripts() {
    val other = object : KSerializer<String> by String.serializer() {
      override fun serialize(encoder: Encoder, value: String) = error("Unexpected external encoder")
      override fun deserialize(decoder: Decoder) = error("Unexpected external decoder")
    }
    val json = Json { serializersModule = SerializersModule { contextual(String::class, other) } }
    val page = PageText("Prova")
    val version = voice("Voce").versions.single()
    assertEquals(PrimitiveKind.STRING, PageText.serializer().descriptor.getElementDescriptor(0).kind)
    assertEquals(PrimitiveKind.STRING, RecordingVersion.serializer().descriptor.getElementDescriptor(1).kind)
    assertEquals(page, json.decodeFromString(PageText.serializer(), json.encodeToString(page)))
    assertEquals(version, json.decodeFromString(RecordingVersion.serializer(), json.encodeToString(version)))
  }

  @Test fun bytesMatchTheOriginalJsonForExportReplicaAndPrivateBackup() {
    val json = Json { encodeDefaults = true }
    val controls = (0..31).map(Int::toChar).joinToString("")
    val value = "x".repeat(8191) + "🌍\"\\/$controls\u007f\u0080é漢\u2028\u2029" + "\\\n".repeat(5000)
    val text = PageText(value, spans = listOf(TextSpan(1, 4, TextStyle(bold = true, fontSize = 12.5f))),
      paragraphs = listOf(ParagraphSpan(0, ParagraphStyle(quote = true))))
    val page = NotePage(id = "p", text = text, paper = Paper.GRID, attributes = linkedMapOf("\"" to "\\", "二" to ""))
    val doc = note("").copy(pages = listOf(page), recordings = listOf(voice(value)))
    val record = NotebookArchive.PageRecord(page.id, page.width, page.height, page.paper, text,
      emptyList(), emptyList(), null, page.attributes)
    val voices = json.encodeToString(doc.recordings)
    val voiceBytes = PampaNoteContainer.utf8(voices)
    val voiceKey = digest(voiceBytes)
    val prefix = """{"paginated":false,"pages":[${json.encodeToString(record)}],"recordings":"""
    val inline = PampaNoteContainer.utf8(prefix + voices + ""","originals":[]}""")
    val separate = PampaNoteContainer.utf8(prefix + """[],"originals":[],"voiceBlock":"$voiceKey"}""")
    fun index(revision: Long, bytes: ByteArray) = PampaNoteContainer.utf8(
      json.encodeToString(NotebookArchive.Index(doc.info, revision, digest(bytes))) + "\n")

    val file = folder.newFile()
    ZipOutputStream(file.outputStream()).use { zip ->
      Plan(listOf(doc), Profile.CURRENT).write(zip, emptySet()) { error("No media") }
    }
    ZipFile(file).use { zip ->
      fun entry(name: String) = zip.getInputStream(zip.getEntry(name)).use { it.readBytes() }
      assertArrayEquals(inline, entry(NotebookArchive.blob(digest(inline))))
      assertArrayEquals(index(0, inline), entry(PampaNoteContainer.chunk(0)))
    }
    val saved = doc.copy(revision = 1)
    val replica = Plan(listOf(saved), Profile.PRIVATE, replica = true)
    val rows = ArrayDeque<ByteArray>()
    replica.writeReplica(null) { bytes, _ -> rows.addLast(bytes) }
    assertArrayEquals(index(1, inline), rows.first())
    assertArrayEquals(inline, rows.last())
    assertEquals(saved, NotebookArchive.readReplica(null) { _, _ -> rows.removeFirst() })

    val backup = linkedMapOf<String, ByteArray>()
    Plan(listOf(saved), Profile.PRIVATE).backupPayloads { name, bytes -> backup[name] = bytes }
    assertArrayEquals(voiceBytes, backup.getValue(NotebookArchive.blob(voiceKey)))
    assertArrayEquals(separate, backup.getValue(NotebookArchive.blob(digest(separate))))
    assertArrayEquals(index(1, separate), backup.getValue(PampaNoteContainer.chunk(0)))
    assertEquals(saved, NotebookArchive.readBackup(backup.mapValues { it.value.size.toLong() }, backup::getValue))
  }

  @Test fun replicaLimitCountsEscapesUtf8AndTheFinalNewline() {
    fun plan(value: String, limit: Int) = Plan(listOf(note(value)), Profile.PRIVATE, replica = true, maxMetadata = limit)
    val exact = plan("", NotebookArchive.MAX_METADATA).replicaMetadataBytes + 6 + 3 + 4
    val value = "\u0000漢🌍"
    assertEquals(exact, plan(value, exact).replicaMetadataBytes)
    assertThrows(NotebookArchive.ReplicaCapacity::class.java) { plan(value, exact - 1) }
    assertThrows(NotebookArchive.ReplicaCapacity::class.java) { plan(value, 1) }
  }

  @Test fun sizeLimitStopsCountingEvenWhenLaterDataIsInvalid() {
    val value = "x".repeat(20_000) + "\uD800"
    assertThrows(NotebookArchive.ReplicaCapacity::class.java) {
      Plan(listOf(note(value)), Profile.PRIVATE, replica = true, maxMetadata = 10_000)
    }
  }

  @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
  @Test fun streamingTextDecodesEscapesOnBothSidesOfTheLexerBuffer() {
    val json = Json { encodeDefaults = true }
    val suffix = "漢\n\\/\"\r🌍\t\u001fñ"
    for (count in 16_360..16_388) {
      val value = "a".repeat(count) + suffix.repeat(2000)
      val text = PageText(value)
      val bytes = json.encodeToString(text).encodeToByteArray()
      assertEquals(text, json.decodeFromStream(PageText.serializer(), bytes.inputStream()))
      assertArrayEquals(bytes, MetadataJson(json, bytes.size) { error("overflow") }.bytes(PageText.serializer(), text))
    }
    assertEquals("", json.decodeFromString(PageText.serializer(), """{"value":""}""").value)
  }

  @Test fun unpairedSurrogatesCannotReplaceThePrivateNote() {
    val dir = folder.newFolder()
    val store = NotebookStore(dir)
    val saved = store.save(note("original"))
    val file = File(dir, "n.pn")
    val before = file.readBytes()
    for (broken in listOf("\uD800", "\uDC00", "x".repeat(8191) + "\uD800a", "\uD800\uD800\uDC00")) {
      assertThrows(CharacterCodingException::class.java) { store.save(saved.copy(pages = note(broken).pages)) }
      assertThrows(CharacterCodingException::class.java) { store.save(saved.copy(recordings = listOf(voice(broken)))) }
      assertArrayEquals(before, file.readBytes())
    }
    assertEquals(saved, store.load("n"))
  }

  // Run with PAMPA_QUADERNO_STRESS=1 and -Xmx96m. Drop each input before the next full read.
  @Test fun pinAfterReopeningAVeryLongNote() {
    assumeTrue(System.getenv("PAMPA_QUADERNO_STRESS") == "1")
    for (suffix in listOf("", "漢", "漢\"\\\u001b\t🌍")) {
      val dir = folder.newFolder()
      writeLong(dir, suffix)
      pin(dir)
      val restored = NotebookStore(dir).load("n")
      assertTrue(restored.info.pinned)
      assertEquals(2L, restored.revision)
      val value = restored.pages.single().text.value
      assertEquals(15_200_000 + suffix.length, value.length)
      assertTrue(value.endsWith(suffix))
      assertTrue((0 until 15_200_000).all { value[it] == 'a' })
    }
  }

  @Test fun escapedLongTextWithAnEarlyWideCharacterOpensAndRemainsSearchable() {
    assumeTrue(System.getenv("PAMPA_QUADERNO_STRESS") == "1")
    for (sample in 0..3) roundTripEscaped(sample)
  }

  private fun writeEscaped(dir: File, sample: Int): Int {
    val value = when (sample) {
      0 -> "a".repeat(14_500) + "\n漢" + "a".repeat(15_185_498)
      1 -> "漢" + "a".repeat(98) + "\n" + ("a".repeat(99) + "\n").repeat(151_999)
      2 -> buildString(15_200_000) {
        append("a".repeat(14_500))
        append("\n漢")
        append("a".repeat(113))
        append("\n")
        // A final escape on each 16 KiB lexer boundary used to prevent partial delivery.
        val line = "a".repeat(126) + "\n"
        while (length + line.length <= 15_200_000) append(line)
        append("a".repeat(15_200_000 - length))
      }
      else -> "a".repeat(15_199_998) + "漢\n"
    }
    assertEquals(15_200_000, value.length)
    NotebookStore(dir).save(note(value))
    return value.hashCode()
  }

  private fun roundTripEscaped(sample: Int) {
    val dir = folder.newFolder()
    val expected = writeEscaped(dir, sample)
    pin(dir)
    val store = NotebookStore(dir)
    assertTrue(store.inspect("n").info.pinned)
    fun original(text: String) = text.length == 15_200_000 && text.hashCode() == expected
    ZipFile(dir.resolve("n.pn")).use { zip ->
      assertTrue(NotebookArchive.matches(zip, "n", match = ::original))
      assertTrue(NotebookArchive.matches(zip, "n", writtenOnly = true, match = ::original))
      assertTrue(original(checkNotNull(NotebookArchive.searchableDocument(zip, "n")).pages.single().text.value))
      assertTrue(original(NotebookArchive.preview(zip, store.inspect("n").info) {}.text.value))
    }
  }

  @Test fun anOrderSummarySkipsVeryLargePreviousAndCurrentVersions() {
    assumeTrue(System.getenv("PAMPA_QUADERNO_STRESS") == "1")
    val dir = folder.newFolder()
    writeVoice(dir)
    ZipFile(dir.resolve("n.pn")).use { zip ->
      repeat(2) {
        val summary = NotebookArchive.orderSummary(zip, "n") { true }
        val versions = summary.recordings.single().versions
        assertEquals(listOf("w", "v"), versions.map { it.id })
        assertTrue(versions.all { it.text.isEmpty() })
      }
    }
    val version = NotebookStore(dir).load("n").recordings.single().versions.last()
    assertEquals(15_200_000, version.text.length)
    assertEquals('漢', version.text.first())
  }

  private fun writeVoice(dir: File) {
    val versions = listOf(RecordingVersion(id = "w", text = "b".repeat(4_000), model = "m"),
      RecordingVersion(id = "v", text = "漢" + "a".repeat(15_199_999), model = "m"))
    val rec = Recording(id = "r", parts = emptyList(), versions = versions, currentVersion = "v")
    NotebookStore(dir).save(note("").copy(recordings = listOf(rec)))
  }

  @Test fun longValuesStayIndependentAcrossCutsEscapesAndLiteralReferenceLookalikes() {
    val json = Json { encodeDefaults = true }
    val prefix = " ".repeat(32_769)
    val values = listOf(
      "a".repeat(32_768), "b".repeat(32_769), "c".repeat(8191) + "🌍".repeat(10_000),
      "ñ".repeat(4095) + "👨🏽‍🚒".repeat(5_000), "\\\"\b\n\u0003".repeat(8_192),
      prefix + "0", prefix + "1", " ".repeat(32_766) + "12", "\u0000".repeat(7_000),
    )
    val pages = values.mapIndexed { i, value -> PageText(value, spans = listOf(TextSpan(1, 3,
      TextStyle(bold = i % 2 == 0)))) }
    val codec = kotlinx.serialization.builtins.ListSerializer(PageText.serializer())
    val encoded = json.encodeToString(codec, pages)
    assertEquals(pages, MetadataText.read(json, codec, encoded.encodeToByteArray()))
    val escapedKey = encoded.replace("\"value\":", "\"v\\u0061lue\" \n : \t")
    assertEquals(pages, MetadataText.read(json, codec, escapedKey.encodeToByteArray()))
    val bad = """{"value":"${"a".repeat(40_000)}\u001Z"}"""
    assertThrows(IllegalArgumentException::class.java) {
      MetadataText.read(json, PageText.serializer(), bad.encodeToByteArray())
    }
  }

  @Test fun truncatedStringAfterEscapeIsAnOrdinaryFormatError() {
    val raw = ("""{"paginated":false,"pages":[{"text":{"value":"""" +
      "x".repeat(1_048_576) + "\\n").encodeToByteArray()
    val index = NotebookArchive.Index(NoteInfo(id = "n", createdAt = 123), 1, digest(raw))
    val json = Json { encodeDefaults = true }
    val rows = ArrayDeque(listOf((json.encodeToString(index) + "\n").encodeToByteArray(), raw))
    assertThrows(IllegalArgumentException::class.java) {
      NotebookArchive.readReplica(null) { _, _ -> rows.removeFirst() }
    }
  }

  @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
  @Test fun theSharedModelKeepsNormalStringDecodingOutsideTheArchive() {
    val json = Json { isLenient = true }
    val ordinary = """{"value":"abc"}"""
    assertEquals("abc", json.decodeFromStream(PageText.serializer(), ordinary.byteInputStream()).value)
    assertThrows(IllegalArgumentException::class.java) {
      json.decodeFromString(PageText.serializer(), """{"value":null}""")
    }
  }

  private fun writeLong(dir: File, suffix: String) {
    NotebookStore(dir).save(note("a".repeat(15_200_000) + suffix))
  }

  private fun pin(dir: File) {
    val store = NotebookStore(dir)
    val loaded = store.load("n")
    store.save(loaded.copy(info = loaded.info.copy(pinned = true)))
  }

  @Test fun validHashesCannotHideMalformedUtf8InALargeBody() {
    assumeTrue(System.getenv("PAMPA_QUADERNO_STRESS") == "1")
    val doc = note("x".repeat(PampaNoteContainer.CHUNK_BYTES)).copy(revision = 1)
    val raw = Plan(listOf(doc), Profile.PRIVATE, replica = true).replicaContent()
    raw[raw.lastIndexOf('x'.code.toByte())] = 0x80.toByte()
    val index = NotebookArchive.Index(doc.info, doc.revision, digest(raw))
    val json = Json { encodeDefaults = true }
    val rows = ArrayDeque(listOf(PampaNoteContainer.utf8(json.encodeToString(index) + "\n"), raw))
    assertThrows(CharacterCodingException::class.java) {
      NotebookArchive.readReplica(null) { _, _ -> rows.removeFirst() }
    }
  }

  @Test fun theFullMetadataLimitIncludesTheIndexAndEveryExportedDocument() {
    assumeTrue(System.getenv("PAMPA_QUADERNO_STRESS") == "1")
    val empty = note("")
    val overhead = Plan(listOf(empty), Profile.PRIVATE, replica = true).replicaMetadataBytes
    val exact = note("x".repeat(NotebookArchive.MAX_METADATA - overhead))
    Plan(listOf(exact), Profile.PRIVATE)
    val oneMoreByte = exact.copy(info = exact.info.copy(title = "x"))
    assertThrows(NotebookArchive.MetadataCapacity::class.java) { Plan(listOf(oneMoreByte), Profile.PRIVATE) }
    assertThrows(NotebookArchive.ReplicaCapacity::class.java) {
      Plan(listOf(exact), Profile.PRIVATE, received = "0".repeat(64))
    }
    val second = empty.copy(info = empty.info.copy(id = "m"))
    assertThrows(NotebookArchive.MetadataCapacity::class.java) { Plan(listOf(exact, second), Profile.CURRENT) }
  }

  @Test fun overflowAfterEscapingLeavesTheOriginalPnIntact() {
    assumeTrue(System.getenv("PAMPA_QUADERNO_STRESS") == "1")
    val dir = folder.newFolder()
    val store = NotebookStore(dir)
    val saved = store.save(note("original"))
    val file = File(dir, "n.pn")
    val before = file.readBytes()
    val oversized = note("\u0000".repeat(15_200_000)).copy(revision = saved.revision)
    assertThrows(NotebookArchive.MetadataCapacity::class.java) { store.save(oversized) }
    assertThrows(NotebookArchive.ReplicaCapacity::class.java) {
      Plan(listOf(oversized), Profile.PRIVATE, received = "0".repeat(64))
    }
    val history = saved.copy(recordings = listOf(voice(oversized.pages.single().text.value)))
    val failure = assertThrows(IllegalArgumentException::class.java) { store.save(history) }
    assertFalse(failure is NotebookArchive.MetadataCapacity)
    assertThrows(NotebookArchive.ReplicaCapacity::class.java) {
      Plan(listOf(history), Profile.PRIVATE, received = "0".repeat(64))
    }
    assertArrayEquals(before, file.readBytes())
    assertEquals(saved, store.load("n"))
  }
}
