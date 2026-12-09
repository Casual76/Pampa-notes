package dev.pampa.pampanotes.core.transcription

import android.content.Context
import dev.pampa.pampanotes.core.archive.ArchiveFetcher
import dev.pampa.pampanotes.core.audio.ChunkDecision
import dev.pampa.pampanotes.core.audio.ChunkSpec
import dev.pampa.pampanotes.core.db.AudioPartEntity
import dev.pampa.pampanotes.core.files.AppFiles
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Le decisioni del motore che non hanno bisogno di un decoder: quando dividere, e cosa fare dei silenzi. */
class TranscriptionRunnerTest {

  @get:Rule val temp = TemporaryFolder()

  private lateinit var files: AppFiles
  private lateinit var fetcher: ArchiveFetcher
  private lateinit var runner: TranscriptionRunner

  @Before
  fun setUp() {
    val context = mockk<Context>()
    every { context.filesDir } returns temp.newFolder("files")
    every { context.cacheDir } returns temp.newFolder("cache")
    files = AppFiles(context)
    fetcher = mockk(relaxed = true)
    runner = TranscriptionRunner(files, fetcher)
  }

  // --- quando si divide ---

  private val groq = TranscriptionCapabilities(
    maxUploadBytes = 25L * 1024 * 1024,
    supportsSegments = true,
    needsChunking = true,
    acceptedExtensions = GroqWhisperProvider.ACCEPTED_EXTENSIONS,
  )
  private val home = TranscriptionCapabilities(maxUploadBytes = null, supportsSegments = true, needsChunking = false)
  private fun homeWithCap(minutes: Int) = home.copy(needsChunking = true, maxChunkMinutes = minutes)

  private val minute = 60_000L

  private fun decide(caps: TranscriptionCapabilities, name: String, bytes: Long, durationMs: Long, groqMinutes: Int = 10) =
    TranscriptionRunner.chunkDecision(caps, name, bytes, durationMs, groqChunkMinutes = groqMinutes)

  @Test
  fun `un m4a piccolo e corto va a Groq intero`() {
    assertEquals(ChunkDecision.Whole, decide(groq, "p.m4a", 3_000_000, 8 * minute))
    // Due minuti oltre il tetto restano interi, se il peso ci sta.
    assertEquals(ChunkDecision.Whole, decide(groq, "p.m4a", 4_000_000, 12 * minute))
  }

  @Test
  fun `un formato che Groq non prende si ricodifica intero anche se ci starebbe`() {
    assertEquals(ChunkDecision.Split(1, 2 * minute), decide(groq, "p.amr", 300_000, 2 * minute))
    assertEquals(ChunkDecision.Split(1, 2 * minute), decide(groq, "p.3gp", 300_000, 2 * minute))
  }

  @Test
  fun `troppo lungo per Groq si divide in pezzi uguali coi minuti delle impostazioni`() {
    assertEquals(ChunkDecision.Split(12, 5 * minute), decide(groq, "p.m4a", 3_000_000, 60 * minute, groqMinutes = 5))
    // Tredici minuti con un tetto di dieci: due da sei e mezzo, non dieci piu' tre.
    assertEquals(ChunkDecision.Split(2, 390_000), decide(groq, "p.m4a", 5_000_000, 13 * minute))
  }

  @Test
  fun `troppo pesante per Groq si ricodifica anche se la durata ci starebbe`() {
    assertEquals(ChunkDecision.Split(1, 8 * minute), decide(groq, "p.m4a", 30L * 1024 * 1024, 8 * minute))
  }

  @Test
  fun `il computer di casa senza tetto prende tutto intero`() {
    assertEquals(ChunkDecision.Whole, decide(home, "p.amr", 900_000_000, 180 * minute))
  }

  @Test
  fun `il computer di casa con un tetto divide coi suoi minuti, non con quelli di Groq`() {
    assertEquals(ChunkDecision.Split(4, 30 * minute), decide(homeWithCap(30), "p.m4a", 90_000_000, 120 * minute))
    assertEquals(ChunkDecision.Whole, decide(homeWithCap(60), "p.m4a", 90_000_000, 45 * minute))
  }

  @Test
  fun `il computer di casa tiene intero fino a dieci minuti oltre il tetto`() {
    assertEquals(ChunkDecision.Whole, decide(homeWithCap(30), "p.m4a", 40_000_000, 40 * minute))
    assertEquals(ChunkDecision.Split(2, 1_230_000), decide(homeWithCap(30), "p.m4a", 41_000_000, 41 * minute))
  }

  @Test
  fun `i pezzi di un audio decodificato si contano sulla durata vera`() {
    assertEquals(4, TranscriptionRunner.piecesFor(homeWithCap(30), 95 * minute, groqChunkMinutes = 10))
    assertEquals(1, TranscriptionRunner.piecesFor(homeWithCap(30), 38 * minute, groqChunkMinutes = 10))
    assertEquals(6, TranscriptionRunner.piecesFor(groq, 60 * minute, groqChunkMinutes = 10))
  }

  @Test
  fun `il provider del computer di casa dichiara il tetto scelto`() {
    val http = TranscriptionHttp("test")
    assertEquals(false, OpenAiCompatProvider(http, "http://pc:8765").capabilities.needsChunking)
    val capped = OpenAiCompatProvider(http, "http://pc:8765", maxChunkMinutes = 60).capabilities
    assertEquals(true, capped.needsChunking)
    assertEquals(60, capped.maxChunkMinutes)
  }

  // --- silenzi, cancellazioni, limiti ---

  private fun part(id: String, position: Int): AudioPartEntity {
    val name = "$id.m4a"
    File(files.audio, name).writeBytes(ByteArray(16))
    return AudioPartEntity(
      id = id, sessionId = "s", position = position, fileName = name, originalName = name, mime = "audio/mp4",
      sizeBytes = 16, durationMs = 60_000, sha256 = id, createdAt = 0,
    )
  }

  private class FakeProvider(val answer: (File) -> TranscriptResult) : TranscriptionProvider {
    var calls = 0
    override val id = "custom"
    override val capabilities = TranscriptionCapabilities(maxUploadBytes = null, supportsSegments = true, needsChunking = false)
    override suspend fun listModels() = emptyList<String>()
    override suspend fun health() = EndpointHealth(reachable = true, latencyMs = 0)
    override suspend fun transcribe(
      file: File,
      mime: String,
      request: TranscribeRequest,
      onProgress: (UploadProgress) -> Unit,
      onRemote: (RemoteProgress) -> Unit,
    ): TranscriptResult {
      calls++
      return answer(file)
    }
  }

  private fun spoken(text: String) = TranscriptResult(text, listOf(RawSegment(0, 5_000, text)), "it", 60_000)

  @Test
  fun `OpenRouter whole text survives quota wait without retranscribing successful parts`() = runBlocking {
    var interruptSecond = true
    var firstCalls = 0
    val provider = object : TranscriptionProvider by FakeProvider({ error("unused") }) {
      override val id = OpenRouterTranscriptionProvider.ID
      override suspend fun transcribe(
        file: File, mime: String, request: TranscribeRequest,
        onProgress: (UploadProgress) -> Unit, onRemote: (RemoteProgress) -> Unit,
      ): TranscriptResult {
        if (file.name.startsWith("a")) firstCalls++
        if (file.name.startsWith("b") && interruptSecond) throw TranscriptionError.RateLimited(120.0, "quota wait")
        return TranscriptResult("Complete text for ${file.name}.", emptyList(), "en", null)
      }
    }
    val parts = listOf(part("a", 0), part("b", 1))
    assertTrue(runCatching {
      runner.transcribeSession("resume", parts, provider, TranscribeRequest("model"), 10)
    }.exceptionOrNull() is TranscriptionError.RateLimited)
    interruptSecond = false
    val result = runner.transcribeSession("resume", parts, provider, TranscribeRequest("model"), 10)
    assertEquals(1, firstCalls)
    assertTrue(result.text.contains("Complete text for a.m4a."))
    assertTrue(result.text.contains("Complete text for b.m4a."))
    assertTrue(result.segments.all { it.wordsEncoded == null && it.partStartMs == it.partEndMs })
    // An explicit new manual job can choose another model without deleting the paid old cache.
    assertTrue(runCatching { runner.transcribeSession("resume", parts, provider, TranscribeRequest("different-model"), 10) }.exceptionOrNull() is java.io.IOException)
    runner.transcribeSession("new-manual-job", parts, provider, TranscribeRequest("different-model"), 10)
    assertEquals(2, firstCalls)
  }

  @Test fun `unarchived missing audio can be fetched from temporary relay before cloud transcription`() = runBlocking {
    val remote = part("relay", 0).copy(archivedAt = 0)
    val local = files.audioFile(remote.fileName)
    assertTrue(local.delete())
    io.mockk.coEvery { fetcher.fetchPart(remote, any()) } coAnswers {
      local.apply { writeBytes(ByteArray(16)) }
    }
    val cloud = object : TranscriptionProvider by FakeProvider({ spoken("from relay") }) {
      override val id = OpenRouterTranscriptionProvider.ID
    }
    val archived = mutableListOf<String>()
    val result = runner.transcribeSession("relay-job", listOf(remote), cloud, TranscribeRequest("m"), 10,
      onArchived = { id, _ -> archived += id })
    assertEquals("from relay", result.text)
    coVerify(exactly = 1) { fetcher.fetchPart(remote, any()) }
    assertTrue(local.isFile)
    assertEquals(0L, remote.archivedAt)
    assertTrue(archived.isEmpty())
  }

  @Test
  fun `una parte muta in mezzo alla lezione si salta`() = runBlocking {
    val provider = FakeProvider { file ->
      if (file.name.startsWith("a")) throw TranscriptionError.NoSpeech("niente") else spoken("La ragion pratica viene prima.")
    }

    val result = runner.transcribeSession("job", listOf(part("a", 0), part("b", 1)), provider, TranscribeRequest("m"), chunkMinutes = 10)

    assertEquals("La ragion pratica viene prima.", result.text)
    assertEquals(listOf("b"), result.segments.map { it.partId })
  }

  @Test
  fun `se tutte le parti sono mute la lezione non ha parole, e lo si dice`() {
    val provider = FakeProvider { throw TranscriptionError.NoSpeech("niente") }
    val error = runCatching {
      runBlocking { runner.transcribeSession("job", listOf(part("a", 0), part("b", 1)), provider, TranscribeRequest("m"), chunkMinutes = 10) }
    }.exceptionOrNull()
    assertTrue(error is TranscriptionError.NoSpeech)
  }

  @Test
  fun `una cancellazione esce come cancellazione, non come errore`() {
    val provider = FakeProvider { throw CancellationException("fermato") }
    val error = runCatching {
      runBlocking { runner.transcribeSession("job", listOf(part("a", 0)), provider, TranscribeRequest("m"), chunkMinutes = 10) }
    }.exceptionOrNull()
    assertTrue("era ${error?.javaClass}", error is CancellationException && error !is TranscriptionError)
    assertEquals(1, provider.calls)
  }

  @Test
  fun `un limite che chiede ore non si aspetta, esce subito e lo decide la coda`() {
    val provider = FakeProvider { throw TranscriptionError.RateLimited(retryAfterSec = 3 * 3600.0, message = "domani") }
    val error = runCatching {
      runBlocking { runner.transcribeSession("job", listOf(part("a", 0)), provider, TranscribeRequest("m"), chunkMinutes = 10) }
    }.exceptionOrNull()
    assertTrue(error is TranscriptionError.RateLimited)
    assertEquals(1, provider.calls)
  }

  @Test
  fun `il tetto dell'attesa si riconosce`() {
    assertTrue(TranscriptionRunner.exceedsWaitCap(TranscriptionError.RateLimited(3600.0, "")))
    assertEquals(false, TranscriptionRunner.exceedsWaitCap(TranscriptionError.RateLimited(30.0, "")))
    assertEquals(false, TranscriptionRunner.exceedsWaitCap(TranscriptionError.RateLimited(null, "")))
  }

  // --- il computer di casa che lavora da se' ---

  /** Un companion finto: dice cosa sa fare, e si ricorda come e' stato chiamato. */
  private class FakeCompanion(
    private val features: Set<String>,
    maxChunkMinutes: Int? = null,
    val byRef: (String) -> TranscriptResult = { spokenResult("dall'archivio") },
    val upload: (CompanionUpload) -> TranscriptResult = { spokenResult("caricata") },
    val plain: (File) -> TranscriptResult = { spokenResult("strada di sempre") },
  ) : TranscriptionProvider, CompanionTranscription {
    val byRefCalls = mutableListOf<Pair<String, Int?>>()
    val uploadCalls = mutableListOf<CompanionUpload>()
    val plainCalls = mutableListOf<File>()
    val requests = mutableListOf<TranscribeRequest>()
    var remoteToSend: List<RemoteProgress> = emptyList()
    var partialsToSend: List<RemotePartial> = emptyList()

    override val id = OpenAiCompatProvider.ID
    override val capabilities = TranscriptionCapabilities(
      maxUploadBytes = null, supportsSegments = true, needsChunking = maxChunkMinutes != null, maxChunkMinutes = maxChunkMinutes,
    )
    override suspend fun listModels() = emptyList<String>()
    override suspend fun health() = EndpointHealth(reachable = true, latencyMs = 0, features = features)
    override suspend fun features() = features

    override suspend fun transcribe(
      file: File,
      mime: String,
      request: TranscribeRequest,
      onProgress: (UploadProgress) -> Unit,
      onRemote: (RemoteProgress) -> Unit,
    ): TranscriptResult {
      plainCalls += file
      requests += request
      return plain(file)
    }

    override suspend fun transcribeByRef(
      sha256: String,
      request: TranscribeRequest,
      maxMinutes: Int?,
      onPartial: (RemotePartial) -> Unit,
      onRemote: (RemoteProgress) -> Unit,
    ): TranscriptResult {
      byRefCalls += sha256 to maxMinutes
      requests += request
      remoteToSend.forEach(onRemote)
      partialsToSend.forEach(onPartial)
      return byRef(sha256)
    }

    override suspend fun transcribeUpload(
      file: File,
      mime: String,
      request: TranscribeRequest,
      upload: CompanionUpload,
      onProgress: (UploadProgress) -> Unit,
      onPartial: (RemotePartial) -> Unit,
      onRemote: (RemoteProgress) -> Unit,
    ): TranscriptResult {
      uploadCalls += upload
      requests += request
      onProgress(UploadProgress(16, 16))
      remoteToSend.forEach(onRemote)
      partialsToSend.forEach(onPartial)
      return upload(upload)
    }

    companion object {
      fun spokenResult(text: String, archived: Boolean = false, chunks: Int? = null) =
        TranscriptResult(text, listOf(RawSegment(0, 5_000, text)), "it", 60_000, archived = archived, serverChunks = chunks)
    }
  }

  private val allFeatures = setOf(CompanionFeatures.BY_REF, CompanionFeatures.ARCHIVE_UPLOAD, CompanionFeatures.SERVER_CHUNKS)

  /** Una parte che il computer ha gia'; [local] dice se il file e' anche qui. */
  private fun archivedPart(id: String, position: Int = 0, local: Boolean = false): AudioPartEntity {
    val base = part(id, position)
    if (!local) File(files.audio, base.fileName).delete()
    return base.copy(sha256 = "ABC$id", archivedAt = 1_000, originalName = "Voce $id.m4a")
  }

  @Test
  fun `una parte archiviata si trascrive per impronta, senza scaricarla e senza pezzi sul telefono`() = runBlocking {
    val companion = FakeCompanion(allFeatures, maxChunkMinutes = 30)
    companion.remoteToSend = listOf(
      RemoteProgress(RemoteStage.TRANSCRIBING, 0.5f, chunk = 2, chunks = 2),
      RemoteProgress(RemoteStage.DONE, 1f, chunk = 2, chunks = 2),
    )
    val events = mutableListOf<TranscriptionProgress>()

    val result = runner.transcribeSession("job", listOf(archivedPart("a")), companion, TranscribeRequest("m"), chunkMinutes = 10) {
      events += it
    }

    assertEquals("dall'archivio", result.text)
    assertEquals(listOf("abca" to 30), companion.byRefCalls)
    assertTrue(companion.uploadCalls.isEmpty() && companion.plainCalls.isEmpty())
    coVerify(exactly = 0) { fetcher.fetchPart(any(), any()) }
    // Niente da caricare: la prima cosa che si dice e' che il computer l'ha ricevuta, con la barra a zero.
    val first = events.first() as TranscriptionProgress.Remote
    assertEquals(RemoteStage.RECEIVED, first.remote.stage)
    assertEquals(0f, first.overall!!, 0.001f)
    assertTrue(events.none { it is TranscriptionProgress.Uploading || it is TranscriptionProgress.Preparing })
    // I pezzi li conta il computer, e arrivano nella fase: «pezzo 2 di 2».
    val working = events.filterIsInstance<TranscriptionProgress.Remote>().first { it.remote.stage == RemoteStage.TRANSCRIBING }
    assertEquals(2, working.chunkIndex)
    assertEquals(2, working.chunkCount)
    val phase = JobPhase.Remote(working.remote.stage, 1, 1, 50, chunk = working.chunkIndex, chunks = working.chunkCount)
    assertEquals(phase, JobPhase.parse(phase.encode()))
    // Il secondo pezzo a meta' sta a tre quarti della parte: meta' per il primo, un quarto dentro il secondo.
    val expected = ProgressScale.MAX * (1f + ProgressScale.TRANSCRIBE_SHARE * 0.5f) / 2f
    assertEquals(expected, working.overall!!, 0.001f)
  }

  @Test
  fun `i pezzi finiti arrivano prima, nel tempo della sessione, e alla fine il testo della parte`() = runBlocking {
    val companion = FakeCompanion(allFeatures + CompanionFeatures.PARTIAL, maxChunkMinutes = 30)
    companion.partialsToSend = listOf(
      RemotePartial(from = 0, piecesDone = 1, piecesTotal = 3, segments = listOf(RawSegment(1_000, 2_000, "uno"))),
      RemotePartial(from = 1, piecesDone = 2, piecesTotal = 3, segments = listOf(RawSegment(30_000, 31_000, "due"))),
    )
    val published = mutableListOf<SessionPartial>()

    val result = runner.transcribeSession(
      "job", listOf(archivedPart("a")), companion, TranscribeRequest("m"), chunkMinutes = 10, onPartial = { published += it },
    )

    assertEquals("dall'archivio", result.text)
    assertEquals(listOf(listOf("uno"), listOf("uno", "due"), listOf("dall'archivio")), published.map { p -> p.segments.map { it.text } })
    assertEquals(listOf(1 to 3, 2 to 3), published.take(2).map { it.piecesDone to it.piecesTotal })
    assertEquals(listOf(1_000L, 30_000L), published[1].segments.map { it.sessionStartMs })
    assertTrue(published.all { p -> p.segments.all { it.transcriptId == PartialCollector.TRANSCRIPT_ID && it.id < 0 } })
  }

  @Test
  fun `una parte sola senza pezzi non mostra niente prima del salvataggio`() = runBlocking {
    val companion = FakeCompanion(allFeatures + CompanionFeatures.PARTIAL)
    val published = mutableListOf<SessionPartial>()
    runner.transcribeSession("job", listOf(archivedPart("a")), companion, TranscribeRequest("m"), chunkMinutes = 10, onPartial = { published += it })
    assertTrue(published.isEmpty())
  }

  @Test
  fun `se il computer non ha piu' il file e il file e' qui, si carica e lo si fa tenere`() = runBlocking {
    val companion = FakeCompanion(
      allFeatures,
      maxChunkMinutes = 60,
      byRef = { throw TranscriptionError.BlobMissing("blob_missing") },
    )

    val result = runner.transcribeSession(
      "job", listOf(archivedPart("a", local = true)), companion, TranscribeRequest("m"), chunkMinutes = 10, archiveUploads = true,
    )

    assertEquals("caricata", result.text)
    assertEquals(1, companion.byRefCalls.size)
    assertEquals(listOf(CompanionUpload("abca", "Voce a.m4a", archive = true, maxMinutes = 60)), companion.uploadCalls)
    assertTrue(companion.plainCalls.isEmpty())
  }

  @Test
  fun `se il computer non ha il file e non e' neanche qui, non e' da nessuna parte`() {
    val companion = FakeCompanion(allFeatures, byRef = { throw TranscriptionError.BlobMissing("blob_missing") })
    val error = runCatching {
      runBlocking { runner.transcribeSession("job", listOf(archivedPart("a")), companion, TranscribeRequest("m"), chunkMinutes = 10) }
    }.exceptionOrNull()
    assertTrue("era $error", error is TranscriptionError.Decode)
    assertTrue(companion.uploadCalls.isEmpty())
    coVerify(exactly = 0) { fetcher.fetchPart(any(), any()) }
  }

  @Test
  fun `una parte che il computer tiene si segna archiviata`() = runBlocking {
    val companion = FakeCompanion(allFeatures, upload = { FakeCompanion.spokenResult("tenuta", archived = true) })
    val archived = mutableListOf<String>()

    runner.transcribeSession(
      "job", listOf(part("a", 0)), companion, TranscribeRequest("m"), chunkMinutes = 10,
      archiveUploads = true, onArchived = { id, _ -> archived += id },
    )

    assertEquals(listOf("a"), archived)
    val upload = companion.uploadCalls.single()
    assertEquals("a", upload.sha256)
    assertTrue(upload.archive)
    assertEquals(null, upload.maxMinutes)
    assertTrue(companion.byRefCalls.isEmpty())
  }

  @Test
  fun `con l'archivio spento il computer non tiene niente`() = runBlocking {
    val companion = FakeCompanion(allFeatures)
    runner.transcribeSession("job", listOf(part("a", 0)), companion, TranscribeRequest("m"), chunkMinutes = 10, archiveUploads = false)
    assertEquals(false, companion.uploadCalls.single().archive)
  }

  @Test
  fun `le voci si chiedono solo a chi sa separarle, e arrivano sui segmenti`() = runBlocking {
    val voiced = FakeCompanion(
      allFeatures + CompanionFeatures.DIARIZE,
      byRef = { TranscriptResult("a", listOf(RawSegment(0, 5_000, "a", speaker = "SPEAKER_00")), "it", 60_000) },
    )
    val result = runner.transcribeSession("job-v", listOf(archivedPart("a")), voiced, TranscribeRequest("m", diarize = true), chunkMinutes = 10)
    assertEquals(listOf(true), voiced.requests.map { it.diarize })
    assertEquals("SPEAKER_00", result.segments.single().speaker)

    val mute = FakeCompanion(allFeatures)
    runner.transcribeSession("job-m", listOf(archivedPart("b")), mute, TranscribeRequest("m", diarize = true), chunkMinutes = 10)
    assertEquals("un computer senza token non riceve il campo", listOf(false), mute.requests.map { it.diarize })

    val old = FakeCompanion(features = emptySet())
    runner.transcribeSession("job-o", listOf(archivedPart("c", local = true)), old, TranscribeRequest("m", diarize = true), chunkMinutes = 10)
    assertEquals("la strada di sempre non lo manda mai", listOf(false), old.requests.map { it.diarize })
  }

  @Test
  fun `modello, memoria e lotto di un lavoro si mandano solo a chi li dichiara`() = runBlocking {
    val tuned = ComputerOverrides(model = "medium", vramGb = 6.0, batchMax = 4)
    val request = TranscribeRequest("m", computer = tuned)

    val knows = FakeCompanion(allFeatures + CompanionFeatures.JOB_OPTIONS, byRef = { TranscriptResult("a", listOf(RawSegment(0, 5_000, "a")), "it", 60_000) })
    runner.transcribeSession("job-j", listOf(archivedPart("a")), knows, request, chunkMinutes = 10)
    assertEquals(listOf(tuned), knows.requests.map { it.computer })

    val unaware = FakeCompanion(allFeatures)
    runner.transcribeSession("job-u", listOf(archivedPart("b")), unaware, request, chunkMinutes = 10)
    assertEquals("un computer che non conosce il campo non lo riceve", listOf(null), unaware.requests.map { it.computer })

    val old = FakeCompanion(features = emptySet())
    runner.transcribeSession("job-o", listOf(archivedPart("c", local = true)), old, request, chunkMinutes = 10)
    assertEquals("la strada di sempre non lo manda mai", listOf(null), old.requests.map { it.computer })

    val empty = FakeCompanion(allFeatures + CompanionFeatures.JOB_OPTIONS)
    runner.transcribeSession("job-e", listOf(archivedPart("d")), empty, TranscribeRequest("m", computer = ComputerOverrides()), chunkMinutes = 10)
    assertEquals("scelte vuote non diventano campi", listOf(null), empty.requests.map { it.computer })
  }

  @Test
  fun `il testo pulito o fedele si chiede solo a chi lo dichiara, anche a un ospite`() = runBlocking {
    val request = TranscribeRequest("m", transcriptMode = "verbatim")

    val knows = FakeCompanion(allFeatures + CompanionFeatures.TRANSCRIPT_MODE)
    runner.transcribeSession("job-t", listOf(archivedPart("a")), knows, request, chunkMinutes = 10)
    assertEquals(listOf<String?>("verbatim"), knows.requests.map { it.transcriptMode })

    val unaware = FakeCompanion(allFeatures)
    runner.transcribeSession("job-u", listOf(archivedPart("b")), unaware, request, chunkMinutes = 10)
    assertEquals("un computer di prima non riceve il campo", listOf<String?>(null), unaware.requests.map { it.transcriptMode })

    val old = FakeCompanion(features = emptySet())
    runner.transcribeSession("job-o", listOf(archivedPart("c", local = true)), old, request, chunkMinutes = 10)
    assertEquals(listOf<String?>(null), old.requests.map { it.transcriptMode })

    // Il campo non e' del proprietario: un ospite, sulla strada di sempre, lo manda lo stesso.
    val guest = FakeCompanion(allFeatures + CompanionFeatures.TRANSCRIPT_MODE, upload = { throw TranscriptionError.OwnerOnly("owner_only") })
    runner.transcribeSession("job-g", listOf(part("d", 0)), guest, request, chunkMinutes = 10)
    assertEquals(listOf<String?>("verbatim", "verbatim"), guest.requests.map { it.transcriptMode })

    // Groq non lo riceve mai, anche se il delegato direbbe di conoscerlo.
    val delegate = FakeCompanion(allFeatures + CompanionFeatures.TRANSCRIPT_MODE)
    val groqLike = object : TranscriptionProvider by delegate {
      override val id = GroqWhisperProvider.ID
    }
    runner.transcribeSession("job-q", listOf(part("e", 0)), groqLike, request, chunkMinutes = 10)
    assertEquals(listOf<String?>(null), delegate.requests.map { it.transcriptMode })
  }

  @Test
  fun `la trascrizione ricorda il modello che il computer ha usato davvero`() = runBlocking {
    fun answer(model: String?) = TranscriptResult("a", listOf(RawSegment(0, 5_000, "a")), "it", 60_000, modelUsed = model)

    val cohere = FakeCompanion(allFeatures, byRef = { answer("cohere-transcribe-2") })
    val one = runner.transcribeSession("job-c", listOf(archivedPart("a")), cohere, TranscribeRequest("large-v3"), chunkMinutes = 10)
    assertEquals("cohere-transcribe-2", one.model)

    // Una parte con Cohere e una col ripiego su Whisper: si dicono tutti e due, nell'ordine.
    val mixed = FakeCompanion(allFeatures, byRef = { sha -> answer(if (sha.endsWith("b")) "large-v3" else "cohere-transcribe-2") })
    val two = runner.transcribeSession("job-m", listOf(archivedPart("a"), archivedPart("b", 1)), mixed, TranscribeRequest("m"), chunkMinutes = 10)
    assertEquals("cohere-transcribe-2, large-v3", two.model)

    // Un companion che non lo dice lascia il modello della richiesta.
    val silent = FakeCompanion(allFeatures, byRef = { answer(null) })
    assertEquals("m", runner.transcribeSession("job-s", listOf(archivedPart("c")), silent, TranscribeRequest("m"), chunkMinutes = 10).model)
  }

  @Test
  fun `anche sulla strada di sempre e in una ripresa il modello e' quello usato`() = runBlocking {
    fun answer(model: String?) = TranscriptResult("a", listOf(RawSegment(0, 5_000, "a")), "it", 60_000, modelUsed = model)

    // Un ospite (o un companion che non lavora da se'): la strada di sempre, ma la risposta lo dice.
    val guest = FakeCompanion(features = emptySet(), plain = { answer("cohere-transcribe-2") })
    val plain = runner.transcribeSession("job-g", listOf(archivedPart("a", local = true)), guest, TranscribeRequest("large-v3"), chunkMinutes = 10)
    assertEquals("cohere-transcribe-2", plain.model)

    // La parte gia' fatta dal computer, riletta da computer.json: il modello resta quello di allora.
    var calls = 0
    val first = FakeCompanion(allFeatures, byRef = { calls++; answer("cohere-transcribe-2") })
    runner.transcribeSession("job-r", listOf(archivedPart("a")), first, TranscribeRequest("large-v3"), chunkMinutes = 10)
    val again = FakeCompanion(allFeatures, byRef = { calls++; answer("large-v3") })
    val resumed = runner.transcribeSession("job-r", listOf(archivedPart("a")), again, TranscribeRequest("large-v3"), chunkMinutes = 10)
    assertEquals(1, calls)
    assertEquals("cohere-transcribe-2", resumed.model)
  }

  @Test
  fun `un companion vecchio segue la strada di sempre`() = runBlocking {
    val companion = FakeCompanion(features = emptySet())

    val result = runner.transcribeSession("job", listOf(archivedPart("a", local = true)), companion, TranscribeRequest("m"), chunkMinutes = 10)

    assertEquals("strada di sempre", result.text)
    assertEquals(1, companion.plainCalls.size)
    assertTrue(companion.byRefCalls.isEmpty() && companion.uploadCalls.isEmpty())
  }

  @Test
  fun `un companion vecchio scarica dal computer una parte che qui non c'e'`() = runBlocking {
    val companion = FakeCompanion(features = emptySet())
    runner.transcribeSession("job", listOf(archivedPart("a")), companion, TranscribeRequest("m"), chunkMinutes = 10)
    coVerify(exactly = 1) { fetcher.fetchPart(any(), any()) }
    assertEquals(1, companion.plainCalls.size)
  }

  @Test
  fun `un ospite torna alla strada di sempre, e non ci riprova a ogni parte`() = runBlocking {
    val companion = FakeCompanion(allFeatures, upload = { throw TranscriptionError.OwnerOnly("owner_only") })

    val result = runner.transcribeSession("job", listOf(part("a", 0), part("b", 1)), companion, TranscribeRequest("m"), chunkMinutes = 10)

    assertEquals(1, companion.uploadCalls.size)
    assertEquals(2, companion.plainCalls.size)
    assertEquals(listOf("a", "b"), result.segments.map { it.partId }.distinct())
  }

  @Test
  fun `un ospite con una parte archiviata passa dallo scaricamento di sempre`() = runBlocking {
    val companion = FakeCompanion(allFeatures, byRef = { throw TranscriptionError.OwnerOnly("owner_only") })
    runner.transcribeSession("job", listOf(archivedPart("a")), companion, TranscribeRequest("m"), chunkMinutes = 10)
    coVerify(exactly = 1) { fetcher.fetchPart(any(), any()) }
    assertEquals(1, companion.plainCalls.size)
  }

  @Test
  fun `Groq non passa mai dal computer`() = runBlocking {
    val groqLike = object : TranscriptionProvider by FakeCompanion(allFeatures) {
      override val id = GroqWhisperProvider.ID
    }
    // Il delegato risponde ai metodi, ma l'id e' quello di Groq: la strada e' quella di sempre.
    val result = runner.transcribeSession("job", listOf(part("a", 0)), groqLike, TranscribeRequest("m"), chunkMinutes = 10)
    assertEquals("strada di sempre", result.text)
  }

  // --- i pezzi messi da parte, e le parti tornate vuote ---

  @Test
  fun `una parte tornata muta fra parti che parlano si dice, e non si mette da parte`() = runBlocking {
    val companion = FakeCompanion(
      allFeatures,
      byRef = { sha -> if (sha == "abca") throw TranscriptionError.NoSpeech("niente") else FakeCompanion.spokenResult("La seconda parla.") },
    )

    val result = runner.transcribeSession("job", listOf(archivedPart("a", 0), archivedPart("b", 1)), companion, TranscribeRequest("m"), chunkMinutes = 10)

    assertEquals(listOf("a"), result.emptyPartIds)
    // Un vuoto messo da parte sarebbe riletto al giro dopo senza chiedere piu' niente a nessuno.
    assertEquals(false, File(files.jobDir("job"), "part-a/computer.json").exists())
    assertEquals(true, File(files.jobDir("job"), "part-b/computer.json").exists())
  }

  @Test
  fun `una registrazione corta tornata muta non vale un avviso`() {
    val short = PartTranscript(part("a", 0).copy(durationMs = 4_000), "", emptyList(), null)
    val spoken = PartTranscript(part("b", 1), "Si parla.", emptyList(), "it")
    assertEquals(emptyList<String>(), TranscriptionRunner.emptyParts(listOf(short, spoken)))
    val long = short.copy(part = short.part.copy(durationMs = 20 * 60_000L))
    assertEquals(listOf("a"), TranscriptionRunner.emptyParts(listOf(long, spoken)))
  }

  @Test
  fun `una parte gia' fatta dallo stesso piano si rilegge senza chiedere`() = runBlocking {
    val companion = FakeCompanion(allFeatures)
    runner.transcribeSession("job", listOf(archivedPart("a")), companion, TranscribeRequest("m"), chunkMinutes = 10)
    runner.transcribeSession("job", listOf(archivedPart("a")), companion, TranscribeRequest("m"), chunkMinutes = 10)
    assertEquals(1, companion.byRefCalls.size)
  }

  @Test
  fun `i pezzi di un altro servizio nella stessa cartella non si rileggono`() = runBlocking {
    // Lo stesso lavoro, prima con Groq (spostato poi sul computer, o riprovato): la cartella ha il
    // piano di Groq e un risultato che al computer non appartiene.
    val workDir = files.jobDir("job")
    val groqPlan = StoredChunks.signature(GroqWhisperProvider.ID, groq, groqChunkMinutes = 10)
    File(workDir, StoredChunks.WORK_FILE).writeText(groqPlan)
    File(workDir, "part-a").mkdirs()
    File(workDir, "part-a/computer.json").writeText(
      StoredChunks.encode(ChunkTranscript(ChunkSpec(0, 0, 60_000), listOf(RawSegment(0, 1_000, "Vecchio."))), groqPlan),
    )
    val companion = FakeCompanion(allFeatures)

    val result = runner.transcribeSession("job", listOf(archivedPart("a")), companion, TranscribeRequest("m"), chunkMinutes = 10)

    assertEquals("dall'archivio", result.text)
    assertEquals(1, companion.byRefCalls.size)
  }

  @Test
  fun `dal computer le eco del vocabolario restano`() = runBlocking {
    val companion = FakeCompanion(
      allFeatures,
      byRef = {
        TranscriptResult(
          "Chi? Fichte. Fichte.",
          listOf(RawSegment(0, 2_000, "Chi l'ha scritta?"), RawSegment(2_500, 3_000, "Fichte."), RawSegment(3_200, 3_700, "Fichte.")),
          "it",
          60_000,
        )
      },
    )

    val result = runner.transcribeSession("job", listOf(archivedPart("a")), companion, TranscribeRequest("m", prompt = "Fichte"), chunkMinutes = 10)

    // Il computer le ha tenute sentendo l'audio: la regola sul solo testo non le toglie piu'.
    assertEquals(listOf("Chi l'ha scritta?", "Fichte.", "Fichte."), result.segments.map { it.text })
  }
}
