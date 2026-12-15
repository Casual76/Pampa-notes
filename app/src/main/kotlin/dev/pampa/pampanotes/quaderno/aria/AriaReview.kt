package dev.pampa.pampanotes.quaderno.aria

import dev.pampa.pampanotes.core.quaderno.aria.AriaStructuredSummary
import dev.pampa.pampanotes.core.quaderno.aria.GrammarProposal
import dev.pampa.pampanotes.core.quaderno.aria.LightRegion
import dev.pampa.pampanotes.core.quaderno.aria.TranscriptCandidate

internal enum class AriaAction { SEARCH, SUMMARY, GRAMMAR, CHAT }
internal enum class AriaIssue { UNAVAILABLE, UNREADABLE, CHANGED, EMPTY, DRAFT, INCOMPLETE_SEARCH, LIMIT }

internal data class AriaSearchResult(val id: String, val title: String)

internal data class AriaPageImage(
  val area: LightRegion,
  val title: String,
  val pageNumber: Int,
  val included: Boolean = true,
)

/** Lotto F (Q10) · Proposta grammaticale raggruppata per nota nella revisione multi-nota in sola lettura. */
internal data class AriaGrammarNote(
  val noteId: String,
  val noteTitle: String,
  val pageNumber: Int,
  val proposal: GrammarProposal,
)

internal data class AriaReview(
  val action: AriaAction = AriaAction.SEARCH,
  val notes: Int = 0,
  val selectedText: Boolean = false,
  val selectedObjects: Boolean = false,
  val visibleArea: Boolean = false,
  val query: String = "",
  val results: List<AriaSearchResult> = emptyList(),
  val busy: Boolean = false,
  val issue: AriaIssue? = null,
  val characters: Int = 0,
  val excerpt: String = "",
  val truncated: Boolean = false,
  val images: List<AriaPageImage> = emptyList(),
  val omittedImages: Int = 0,
  val unavailableImages: Int = 0,
  // Q10 · Stato conversazione multi-turno (T22), trascrizione on-demand e Grammar Diff controllato.
  val turnCount: Int = 0,
  val newZoneCount: Int = 0,
  val reusedZoneCount: Int = 0,
  val transcriptCalls: Int = 0,
  val hasStaleTurns: Boolean = false,
  val transcriptCandidates: List<TranscriptCandidate> = emptyList(),
  val transcriptNoteTitles: Map<String, String> = emptyMap(),
  val transcriptExcerpt: String = "",
  val transcriptRequested: Boolean = false,
  val grammarProposal: GrammarProposal? = null,
  val grammarNotes: List<AriaGrammarNote> = emptyList(),
  val dismissedGrammarIds: Set<String> = emptySet(),
  val grammarAppliedCount: Int = 0,
  val canApplyGrammar: Boolean = false,
  // Lotto F (Q10) · Riepilogo strutturato 100% locale e deterministico (statistiche + struttura titoli).
  val structuredSummary: AriaStructuredSummary? = null,
)
