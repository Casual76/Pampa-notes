package dev.pampa.pampanotes.ui.session

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidChip
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Info
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.db.TranscriptKind

/** Wave B · Una delle note tecniche che prima stavano, una per riga, sopra il testo della sessione. */
enum class TimingNote {
  /** Le parole che si accendono hanno tempi distribuiti nella frase, non misurati (Groq, o una trascrizione di prima). */
  WORDS_ESTIMATED,

  /** Una parte della grezza non ha tempi: si legge, ma non si salta al punto. */
  UNTIMED,

  /** Il testo del cloud si sta preparando per la lettura. */
  CLOUD_PREPARING,

  /** Il testo del cloud ha i tempi misurati dal modello. */
  CLOUD_MEASURED,

  /** Il testo del cloud e' solo testo, senza tempi. */
  CLOUD_TEXT_ONLY,
}

/**
 * Wave B · Cosa dire dei tempi di una trascrizione, **in un chip solo** («Tempi stimati ⓘ») invece di tre righe
 * tecniche sopra il testo. [estimated] decide l'etichetta: vero quando il lettore non puo' fidarsi dei tempi delle
 * parole (stimati, mancanti, o ancora in preparazione); falso quando sono misurati, e allora il chip dice solo
 * «Dettagli». [runSummary] e' la riga di com'e' andata la trascrizione (servizio, durata, velocita' del parlato).
 */
data class TranscriptTimingInfo(
  val notes: List<TimingNote>,
  val runSummary: String? = null,
) {
  val estimated: Boolean
    get() = notes.any { it == TimingNote.WORDS_ESTIMATED || it == TimingNote.UNTIMED || it == TimingNote.CLOUD_TEXT_ONLY || it == TimingNote.CLOUD_PREPARING }

  /** Il chip c'e' solo se ha qualcosa da dire. */
  val shown: Boolean get() = notes.isNotEmpty() || !runSummary.isNullOrBlank()

  companion object {
    /**
     * Le note per la trascrizione a schermo. Pura: la stessa regola di prima (vedi `transcriptBody`), solo raccolta.
     *
     * @param cloudReady il testo del cloud e' pronto ([CloudTranscript] preparato); [cloudMeasured] ha tempi misurati.
     * @param rawParagraphs la grezza si legge a paragrafi coi tempi (non una raffinata, non vuota).
     */
    fun of(
      kind: TranscriptKind?,
      cloudRaw: Boolean,
      cloudReady: Boolean,
      cloudMeasured: Boolean,
      rawParagraphs: Boolean,
      wordsEstimated: Boolean,
      untimedSegments: Boolean,
      runSummary: String?,
    ): TranscriptTimingInfo {
      if (kind == null) return TranscriptTimingInfo(emptyList())
      val note: TimingNote? = when {
        cloudRaw -> when {
          !cloudReady -> TimingNote.CLOUD_PREPARING
          cloudMeasured -> TimingNote.CLOUD_MEASURED
          else -> TimingNote.CLOUD_TEXT_ONLY
        }
        kind == TranscriptKind.RAW && rawParagraphs -> TimingNote.WORDS_ESTIMATED.takeIf { wordsEstimated }
        kind == TranscriptKind.RAW && untimedSegments -> TimingNote.UNTIMED
        else -> null
      }
      val notes = listOfNotNull(note)
      // La riga del giro vale per la grezza (anche del cloud), non per una raffinata: la raffinata non ha un giro suo.
      val summary = runSummary?.takeIf { kind == TranscriptKind.RAW && it.isNotBlank() }
      return TranscriptTimingInfo(notes, summary)
    }
  }
}

/** Il tag del chip, per i test. */
const val TIMING_CHIP_TAG = "session-timing-chip"

/**
 * Il chip discreto sopra il testo: «Tempi stimati ⓘ» (o «Dettagli ⓘ» con tempi misurati). Il tocco apre un avviso
 * breve con le note per esteso. Per TalkBack e' un tasto con un nome intero («Tempi stimati. Mostra i dettagli»).
 */
@Composable
internal fun TranscriptTimingChip(info: TranscriptTimingInfo, onOpen: () -> Unit) {
  val label = stringResource(if (info.estimated) R.string.session_timing_chip_estimated else R.string.session_timing_chip_details)
  val description = stringResource(R.string.session_timing_chip_a11y, label)
  Row(Modifier.fillMaxWidth()) {
    FluidChip(
      label = label,
      selected = false,
      onClick = onOpen,
      leading = { Icon(FluidIcons.Info, contentDescription = null) },
      modifier = Modifier
        .testTag(TIMING_CHIP_TAG)
        .clearAndSetSemantics {
          contentDescription = description
          role = Role.Button
          onClick(label = description) { onOpen(); true }
        },
    )
  }
}

/** L'avviso del chip: le note per esteso, una per paragrafo, e la riga del giro in fondo. */
@Composable
internal fun TranscriptTimingAlert(info: TranscriptTimingInfo, onDismiss: () -> Unit) {
  val lines = buildList {
    info.notes.forEach { note ->
      add(
        stringResource(
          when (note) {
            TimingNote.WORDS_ESTIMATED -> R.string.session_timing_words_estimated
            TimingNote.UNTIMED -> R.string.session_untimed
            TimingNote.CLOUD_PREPARING -> R.string.alignment_ui_preparing
            TimingNote.CLOUD_MEASURED -> R.string.alignment_ui_model_times
            TimingNote.CLOUD_TEXT_ONLY -> R.string.alignment_ui_text_only
          },
        ),
      )
    }
    info.runSummary?.let { add(it) }
  }
  FluidAlert(
    onDismissRequest = onDismiss,
    title = stringResource(if (info.estimated) R.string.session_timing_chip_estimated else R.string.session_timing_chip_details),
    message = lines.joinToString("\n\n"),
    actions = listOf(FluidAlertAction(label = stringResource(R.string.action_close), onClick = onDismiss)),
  )
}
