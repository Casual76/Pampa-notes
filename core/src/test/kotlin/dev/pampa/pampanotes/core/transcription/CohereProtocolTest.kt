package dev.pampa.pampanotes.core.transcription

import dev.pampa.pampanotes.core.testing.TinyHttpServer
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Il companion 1.2.0 con Cohere Transcribe 2, visto dall'app: cosa dichiara `/health`, cosa dicono
 * le impostazioni del computer, quando parte il campo `transcript_mode` e cosa torna nella risposta.
 */
class CohereProtocolTest {

  private lateinit var server: TinyHttpServer
  private lateinit var audio: File

  @Before
  fun start() {
    server = TinyHttpServer()
    audio = File.createTempFile("pampa", ".m4a").apply { writeBytes(ByteArray(2048)); deleteOnExit() }
  }

  @After
  fun stop() {
    server.close()
  }

  private fun json(text: String) = Json.parseToJsonElement(text)

  private val newHealth = """{"status":"ok","model":"cohere-transcribe-2",
    "features":["by_ref","job_options","transcript_mode","cohere"],
    "engines":{"cohere":true,"whisper":"large-v3","whisper_ready":false},
    "transcript_mode":"verbatim"}"""

  // --- /health -------------------------------------------------------------------------------

  @Test
  fun `health dichiara il modo del testo, Cohere e i motori`() {
    val health = json(newHealth)
    val features = OpenAiCompatProvider.parseFeatures(health)
    assertTrue(CompanionFeatures.TRANSCRIPT_MODE in features)
    assertTrue(CompanionFeatures.COHERE in features)

    assertEquals(CompanionEngines(cohere = true, whisper = "large-v3", whisperReady = false), CompanionSettingsJson.parseEngines(health))
    assertEquals(TranscriptMode.VERBATIM, CompanionSettingsJson.parseDefaultTranscriptMode(health))
    assertEquals("cohere-transcribe-2", CompanionSettingsJson.parseHealthModel(health))
  }

  @Test
  fun `un companion di prima non ha motori ne' modo, e Cohere non c'e'`() {
    val old = json("""{"status":"ok","model":"large-v3","features":["by_ref","job_options"]}""")
    assertNull(CompanionSettingsJson.parseEngines(old))
    assertNull(CompanionSettingsJson.parseDefaultTranscriptMode(old))
    assertFalse(CompanionFeatures.TRANSCRIPT_MODE in OpenAiCompatProvider.parseFeatures(old))
    // Un modo che l'app non conosce non e' un modo.
    assertNull(CompanionSettingsJson.parseDefaultTranscriptMode(json("""{"transcript_mode":"poetico"}""")))
    // Senza Whisper scaricato e senza Cohere: i motori ci sono, Cohere no.
    assertEquals(
      CompanionEngines(cohere = false, whisper = "medium", whisperReady = true),
      CompanionSettingsJson.parseEngines(json("""{"engines":{"cohere":false,"whisper":"medium","whisper_ready":true}}""")),
    )
  }

  @Test
  fun `Cohere e' il modello del computer solo se c'e' davvero`() {
    assertTrue(CompanionModels.isCohere("cohere-transcribe-2"))
    assertTrue(CompanionModels.isCohere(" Cohere-Transcribe-2 "))
    assertFalse(CompanionModels.isCohere("large-v3"))
    assertFalse(CompanionModels.isCohere(null))
  }

  @Test
  fun `il computer usa Cohere se lo ha e se e' il suo modello`() {
    fun ready(cohere: Boolean, settingsModel: String?, healthModel: String? = null, models: List<String> = emptyList()) =
      CompanionStatus.Ready(
        gpu = null, vram = null, settings = settingsModel?.let { CompanionSettings(it) }, canEdit = settingsModel != null,
        cohere = cohere, models = models, model = healthModel,
      )
    assertTrue(ready(cohere = true, settingsModel = "cohere-transcribe-2").usesCohere)
    assertFalse("il ripiego scelto a mano e' Whisper", ready(cohere = true, settingsModel = "large-v3").usesCohere)
    assertTrue("un ospite lo sa da /health", ready(cohere = true, settingsModel = null, healthModel = "cohere-transcribe-2").usesCohere)
    assertFalse("senza Cohere installato trascrive Whisper", ready(cohere = false, settingsModel = "cohere-transcribe-2").usesCohere)

    assertTrue(ready(cohere = true, settingsModel = "large-v3").offersCohere)
    assertTrue("elencato fra i modelli", ready(cohere = false, settingsModel = "large-v3", models = listOf("large-v3", "cohere-transcribe-2")).offersCohere)
    assertFalse(ready(cohere = false, settingsModel = "large-v3", models = listOf("large-v3")).offersCohere)
  }

  // --- /v1/admin/settings ---------------------------------------------------------------------

  @Test
  fun `le impostazioni del computer portano modo, Whisper di ripiego e riallineamento`() {
    val answer = json(
      """{"settings":{"model":"cohere-transcribe-2","compute_type":"","vram_mode":"auto","vram_gb":null,
        "batch_size_max":16,"idle_minutes":10,"transcript_mode":"clean","whisper_model":"large-v3","cohere_realign":true},
        "models":["tiny","medium","large-v3","cohere-transcribe-2"]}""",
    )
    val settings = CompanionSettingsJson.parseSettings(answer)!!
    assertEquals("cohere-transcribe-2", settings.model)
    assertEquals("clean", settings.transcriptMode)
    assertEquals("large-v3", settings.whisperModel)
    assertEquals(true, settings.cohereRealign)
    assertEquals(listOf("tiny", "medium", "large-v3", "cohere-transcribe-2"), CompanionSettingsJson.parseModels(answer))

    // Si leggono e basta: il companion che le conosce fonde le chiavi, e rimandarle fisserebbe in
    // config.json i valori di serie di oggi. Il modello invece si', e' la scelta della pagina.
    val body = json(CompanionSettingsJson.encode(settings)).jsonObject
    assertEquals("cohere-transcribe-2", body["model"]!!.jsonPrimitive.content)
    assertFalse(body.containsKey("transcript_mode"))
    assertFalse(body.containsKey("whisper_model"))
    assertFalse(body.containsKey("cohere_realign"))
  }

  @Test
  fun `un companion di prima non dice le chiavi nuove`() {
    val old = CompanionSettingsJson.parseSettings(json("""{"settings":{"model":"large-v3","vram_mode":"auto"},"models":["large-v3"]}"""))!!
    assertNull(old.transcriptMode)
    assertNull(old.whisperModel)
    assertNull(old.cohereRealign)
    // Un companion di prima rifiuta le chiavi che non conosce (400 «chiavi sconosciute»).
    val body = json(CompanionSettingsJson.encode(old)).jsonObject
    assertFalse(body.containsKey("transcript_mode"))
    assertTrue(CompanionSettingsJson.parseModels(json("""{"settings":{"model":"x"}}""")).isEmpty())
  }

  // --- la richiesta ------------------------------------------------------------------------------

  private val answer =
    """{"text":"ciao","language":"it","duration":1.0,"segments":[{"start":0.0,"end":1.0,"text":"ciao"}]}"""

  private fun provider() =
    OpenAiCompatProvider(TranscriptionHttp("test"), server.url(""), CompanionAuth.fixed("segreto"), pollIntervalMs = 100)

  private fun TinyHttpServer.Request.text() = body.toString(Charsets.UTF_8)

  @Test
  fun `il modo del testo parte nel form solo quando la richiesta lo porta`() = runBlocking {
    server.respond { request ->
      if (request.method == "POST") TinyHttpServer.Response(200, answer) else TinyHttpServer.Response(404, "{}")
    }
    provider().transcribeByRef("abc", TranscribeRequest("m", transcriptMode = "verbatim"), maxMinutes = null) {}
    assertTrue(server.requests.last { it.method == "POST" }.text().contains("name=\"transcript_mode\"\r\n\r\nverbatim\r\n"))

    provider().transcribeUpload(audio, "audio/mp4", TranscribeRequest("m", transcriptMode = "clean"), CompanionUpload(null, null, false, null))
    assertTrue(server.requests.last { it.method == "POST" }.text().contains("name=\"transcript_mode\"\r\n\r\nclean\r\n"))

    provider().transcribe(audio, "audio/mp4", TranscribeRequest("m"))
    assertFalse(server.requests.last { it.method == "POST" }.text().contains("transcript_mode"))
  }

  // --- la risposta -----------------------------------------------------------------------------

  @Test
  fun `la risposta dice motore, ripiego, modo e modello`() {
    val cohere = VerboseJson.parse(
      json(
        """{"text":"ciao","segments":[{"start":0,"end":1,"text":"ciao"}],
          "model_used":"cohere-transcribe-2","engine_used":"cohere","fallback":null,"transcript_mode":"clean"}""",
      ),
    )
    assertEquals("cohere-transcribe-2", cohere.modelUsed)
    assertEquals("cohere", cohere.engineUsed)
    assertNull(cohere.fallback)
    assertEquals("clean", cohere.transcriptMode)

    val fallback = VerboseJson.parse(
      json(
        """{"text":"hallo","segments":[{"start":0,"end":1,"text":"hallo"}],
          "model_used":"large-v3","engine_used":"whisperx","fallback":"language","transcript_mode":null}""",
      ),
    )
    assertEquals("large-v3", fallback.modelUsed)
    assertEquals("whisperx", fallback.engineUsed)
    assertEquals("language", fallback.fallback)
    assertNull(fallback.transcriptMode)

    // Un companion di prima (e Groq) non dice niente di tutto questo.
    val old = VerboseJson.parse(json("""{"text":"ciao","segments":[{"start":0,"end":1,"text":"ciao"}]}"""))
    assertNull(old.modelUsed)
    assertNull(old.engineUsed)
    assertNull(old.fallback)
    assertNull(old.transcriptMode)
  }

  // --- lo stato del lavoro ---------------------------------------------------------------------

  @Test
  fun `lo scaricamento del modello e' uno stato che si riconosce`() {
    assertEquals(RemoteStage.DOWNLOADING_MODEL, RemoteStage.fromCode("downloading_model"))
    assertFalse(RemoteStage.DOWNLOADING_MODEL.finished)
  }
}
