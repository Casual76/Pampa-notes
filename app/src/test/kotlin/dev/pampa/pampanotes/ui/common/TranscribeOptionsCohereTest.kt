package dev.pampa.pampanotes.ui.common

import dev.pampa.pampanotes.core.transcription.CompanionModels
import dev.pampa.pampanotes.core.transcription.CompanionSettings
import dev.pampa.pampanotes.core.transcription.CompanionStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Imposta per questa volta…» con un computer che ha Cohere Transcribe 2: cosa si offre, e cosa no. */
class TranscribeOptionsCohereTest {

  private fun ready(cohere: Boolean = false, transcriptMode: Boolean = false, models: List<String> = emptyList()) =
    CompanionStatus.Ready(
      gpu = null, vram = null, settings = CompanionSettings("large-v3"), canEdit = true, jobOptions = true,
      cohere = cohere, transcriptMode = transcriptMode, models = models,
    )

  @Test
  fun `Cohere va per primo fra i modelli quando il computer lo ha`() {
    val withCohere = TranscribeOptionsUiState(onComputer = true, companion = ready(cohere = true))
    assertEquals(listOf(CompanionModels.COHERE, "large-v3", "medium", "small"), withCohere.computerModels)

    val listed = TranscribeOptionsUiState(onComputer = true, companion = ready(models = listOf("large-v3", CompanionModels.COHERE)))
    assertEquals(CompanionModels.COHERE, listed.computerModels.first())

    val old = TranscribeOptionsUiState(onComputer = true, companion = ready())
    assertEquals(listOf("large-v3", "medium", "small"), old.computerModels)
  }

  @Test
  fun `pulito o fedele si sceglie solo col computer che lo dichiara`() {
    assertTrue(TranscribeOptionsUiState(onComputer = true, companion = ready(cohere = true, transcriptMode = true)).offersTranscriptMode)
    assertFalse("senza Cohere non cambia niente", TranscribeOptionsUiState(onComputer = true, companion = ready(transcriptMode = true)).offersTranscriptMode)
    assertFalse(TranscribeOptionsUiState(onComputer = true, companion = ready()).offersTranscriptMode)
    assertFalse("con Groq non conta", TranscribeOptionsUiState(onComputer = false, companion = ready(transcriptMode = true)).offersTranscriptMode)
    assertFalse("mentre si chiede al computer", TranscribeOptionsUiState(onComputer = true, companion = null).offersTranscriptMode)
  }
}
