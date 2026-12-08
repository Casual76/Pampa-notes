package dev.pampa.pampanotes.core.importing

import dev.pampa.pampanotes.core.db.JobDao
import dev.pampa.pampanotes.core.db.JobEntity
import dev.pampa.pampanotes.core.db.JobState
import dev.pampa.pampanotes.core.db.JobType
import dev.pampa.pampanotes.core.importing.ImportFileKinds.Kind
import dev.pampa.pampanotes.core.refinement.RefinementGate
import dev.pampa.pampanotes.core.repo.TranscriptionRepository
import dev.pampa.pampanotes.core.transcription.CompanionSettingsJson
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave A · il classificatore unico fra foglio di condivisione e wizard (B1), la capacita' «ospiti» del companion
 * e `Flags.Refinement` nella coda (B5).
 */
class WaveAImportFlagsTest {

  // --- B1 · un classificatore solo --------------------------------------------------------------

  @Test
  fun everyImporterAudioExtension_goesToTheWizard() {
    for (name in listOf("a.m4a", "b.mp3", "c.wav", "d.ogg", "e.oga", "f.opus", "g.flac", "h.aac", "i.webm", "j.mp4", "k.3gp", "l.amr", "m.wma", "N.OGA")) {
      assertEquals(name, Kind.AUDIO, ImportFileKinds.of(name))
      assertTrue(name, ImportFileKinds.needsWizard(name))
    }
    assertEquals(Kind.SAMSUNG_NOTE, ImportFileKinds.of("Lezione.sdocx"))
    assertEquals(Kind.SAMSUNG_NOTE, ImportFileKinds.of("Lezione.sdoc"))
    assertEquals(Kind.PAMPA_BUNDLE, ImportFileKinds.of("pacchetto.pn"))
    assertEquals("Il MIME dice audio anche senza estensione", Kind.AUDIO, ImportFileKinds.of("registrazione", "audio/ogg"))
    for (name in listOf("appunti.pdf", "tesi.docx", "foto.jpg", "note.md", "testo.txt", "archivio.zip")) {
      assertEquals(name, Kind.DOCUMENT, ImportFileKinds.of(name))
      assertFalse(name, ImportFileKinds.needsWizard(name))
    }
  }

  @Test
  fun mixedBatch_isSplitIntoBundlesAndSamsungNotesAlone_restTogetherInPlace() {
    val names = listOf("voce1.m4a", "Kant.sdocx", "pacchetto.pn", "voce2.m4a", "appunti.pdf", "Fichte.sdocx")
    val groups = ImportFileKinds.splitForWizard(names) { ImportFileKinds.of(it) }
    assertEquals(
      listOf(listOf("voce1.m4a", "voce2.m4a", "appunti.pdf"), listOf("Kant.sdocx"), listOf("pacchetto.pn"), listOf("Fichte.sdocx")),
      groups,
    )
    assertEquals(listOf(listOf("a.m4a", "b.pdf")), ImportFileKinds.splitForWizard(listOf("a.m4a", "b.pdf")) { ImportFileKinds.of(it) })
    assertEquals(listOf(listOf("solo.sdocx")), ImportFileKinds.splitForWizard(listOf("solo.sdocx")) { ImportFileKinds.of(it) })
    assertTrue(ImportFileKinds.splitForWizard(emptyList<String>()) { ImportFileKinds.of(it) }.isEmpty())
    // Il primo gruppo e' quello del primo file: un `.pn` in testa resta il primo.
    assertEquals(listOf("pacchetto.pn"), ImportFileKinds.splitForWizard(listOf("pacchetto.pn", "a.m4a")) { ImportFileKinds.of(it) }.first())
  }

  // --- B5 · ospiti ---------------------------------------------------------------------------------

  @Test
  fun guestsCapability_isReadFromHealth() {
    assertEquals(true, CompanionSettingsJson.guestsCapability(Json.parseToJsonElement("""{"guests": true}""")))
    assertEquals(false, CompanionSettingsJson.guestsCapability(Json.parseToJsonElement("""{"guests": false}""")))
    assertNull("Un companion di prima non lo dice", CompanionSettingsJson.guestsCapability(Json.parseToJsonElement("""{"status":"ok"}""")))
    assertNull(CompanionSettingsJson.guestsCapability(Json.parseToJsonElement("""{"guests": "true"}""")))
    assertNull(CompanionSettingsJson.guestsCapability(null))
  }

  // --- B5 · Flags.Refinement nella coda -----------------------------------------------------------

  private fun repository(jobs: JobDao, gate: RefinementGate) = TranscriptionRepository(
    jobs, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
    mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
    mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
    mockk(relaxed = true), mockk(relaxed = true),
    refinementGate = gate,
  )

  @Test
  fun refinementOff_neitherEnqueuesNorRetries() = runBlocking {
    val jobs = mockk<JobDao>(relaxed = true)
    val failed = JobEntity(
      id = "j1", sessionId = "s1", type = JobType.REFINE, provider = "groq", state = JobState.FAILED,
      createdAt = 1L, updatedAt = 1L,
    )
    coEvery { jobs.get("j1") } returns failed
    val off = repository(jobs, RefinementGate { false })
    assertNull(off.enqueueRefinement("s1", "{}"))
    assertNull(off.retry("j1"))
    coVerify(exactly = 0) { jobs.upsert(any()) }
    coVerify(exactly = 0) { jobs.activeForSession(any()) }
    coVerify(exactly = 0) { jobs.retry(any(), any(), any(), any()) }
  }
}
