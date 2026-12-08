package dev.pampa.pampanotes.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pampa.pampanotes.core.repo.SearchRepository
import dev.pampa.pampanotes.core.repo.SearchResult
import dev.pampa.pampanotes.core.transcription.TranscriptSearch
import dev.pampa.pampanotes.search.PampaSearchEngine
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Ambito di ricerca: dentro Pampa Notes (FTS4 italiano + salto al minuto) o «Cerca in Pampa» (ponte firmato, solo testo). */
enum class SearchScope { LOCAL, PAMPA }

data class SearchUiState(
  val query: String = "",
  val scope: SearchScope = SearchScope.LOCAL,
  val results: List<SearchResult> = emptyList(),
  /** La parola corretta da `engine-search` per errori di battitura (es. «riunone» → «riunione»). */
  val corrected: String? = null,
  /** La ricerca a cui rispondono [results]: e' quella da cercare dentro le registrazioni. */
  val resultsFor: String = "",
  /** Versione monotona dei risultati a schermo: rilancia il lookup dei minuti anche quando la query non cambia (es. dopo `heavyJob`). */
  val resultsVersion: Long = 0L,
  val searching: Boolean = false,
)

/** Il momento di un risultato dentro una registrazione, quando lo si e' cercato. */
data class MomentLookup(
  /** Null se la grezza non lo contiene: il tocco apre la sessione con la ricerca scritta, e basta. */
  val moment: TranscriptSearch.Moment?,
)

@OptIn(FlowPreview::class)
@HiltViewModel
class SearchViewModel @Inject constructor(
  private val search: SearchRepository,
  private val engine: PampaSearchEngine,
) : ViewModel() {

  private val _uiState = MutableStateFlow(SearchUiState())
  val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

  /**
   * «La ricerca che salta al minuto»: per ogni risultato in una trascrizione, il momento in cui si
   * dice quello che si e' cercato. Chiave: ricerca e sessione ([momentKey]); assente = non ancora
   * cercato. Si riempie solo per le righe che la lista compone, cioe' quelle a schermo o quasi
   * ([lookUp]): leggere i segmenti di ogni registrazione di ogni risultato, a ogni lettera, sarebbe
   * il costo della ricerca.
   */
  private val _moments = MutableStateFlow<Map<String, MomentLookup>>(emptyMap())
  val moments: StateFlow<Map<String, MomentLookup>> = _moments.asStateFlow()

  /** Le ricerche del momento gia' partite, per non rifarle a ogni ricomposizione della riga. */
  private val lookups = HashMap<String, Deferred<TranscriptSearch.Moment?>>()

  /** Due alla volta: una lista che scorre veloce non deve mettere in fila venti letture del database. */
  @OptIn(ExperimentalCoroutinesApi::class)
  private val lookupDispatcher = Dispatchers.IO.limitedParallelism(2)

  private var opening: Job? = null

  init {
    viewModelScope.launch {
      runCatching { engine.refreshForeground() }
    }
    viewModelScope.launch {
      val debouncedQuery = _uiState
        .map { it.query }
        .distinctUntilChanged()
        // Abbastanza da non interrogare l'indice a ogni lettera, abbastanza poco da non
        // sembrare in ritardo su chi scrive.
        .debounce(90)
      // Se il lavoro pesante termina mentre la ricerca e' aperta, `engine.indexVersion` avanza e
      // i risultati a schermo si aggiornano automaticamente senza dover riscrivere la domanda.
      combine(debouncedQuery, engine.indexVersion) { query, _ -> query }
        .collect { query ->
          if (query.isBlank()) {
            forgetMoments()
            _uiState.update { it.copy(results = emptyList(), corrected = null, resultsFor = "", searching = false) }
            return@collect
          }
          _uiState.update { it.copy(searching = true) }
          val outcome = try {
            engine.searchGrouped(query)
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: Exception) {
            // Ripiego sicuro sull'indice Room classico se l'indice `engine-search` non e' disponibile.
            dev.pampa.pampanotes.search.PampaSearchOutcome(results = search.search(query))
          }
          val resultsForQuery = outcome.corrected?.takeIf { it.isNotBlank() } ?: query
          // Solo se nel frattempo la domanda non e' cambiata: una risposta vecchia che arriva
          // dopo una nuova e' un elenco che non corrisponde a quello che c'e' scritto.
          if (_uiState.value.query == query) forgetMoments()
          _uiState.update {
            if (it.query == query) {
              it.copy(
                results = outcome.results,
                corrected = outcome.corrected,
                resultsFor = resultsForQuery,
                resultsVersion = it.resultsVersion + 1,
                searching = false,
              )
            } else {
              it
            }
          }
        }
    }
  }

  fun setQuery(value: String) = _uiState.update { it.copy(query = value) }

  fun setScope(scope: SearchScope) = _uiState.update { it.copy(scope = scope) }

  fun momentKey(sessionId: String, query: String): String = "$query\u0000$sessionId"

  /** Cerca (una volta) il momento di [sessionId] per la ricerca dei risultati a schermo. */
  fun lookUp(sessionId: String): Deferred<TranscriptSearch.Moment?> {
    val query = _uiState.value.resultsFor
    val key = momentKey(sessionId, query)
    return lookups.getOrPut(key) {
      viewModelScope.async(lookupDispatcher) {
        val moment = try {
          search.momentOf(sessionId, query)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          // Un errore del database non toglie la riga: il tocco apre la sessione con la ricerca scritta.
          null
        }
        _moments.update { it + (key to MomentLookup(moment)) }
        moment
      }
    }
  }

  /**
   * Il tocco su un risultato in una trascrizione: se il momento non e' ancora arrivato lo si aspetta
   * (di solito e' gia' qui: la riga lo ha chiesto comparendo), poi si apre. Un secondo tocco mentre
   * si aspetta non apre due volte la stessa sessione.
   */
  fun openMoment(sessionId: String, open: (sessionId: String, atMs: Long?, query: String) -> Unit) {
    openMomentForQuery(sessionId, _uiState.value.resultsFor, open)
  }

  /** Risolve il minuto audio per [query] (usato sia dai risultati locali sia da «Cerca in Pampa»). */
  fun openMomentForQuery(sessionId: String, query: String, open: (sessionId: String, atMs: Long?, query: String) -> Unit) {
    if (opening?.isActive == true) return
    val effectiveQuery = query.trim().ifBlank { _uiState.value.query.trim() }
    opening = viewModelScope.launch {
      val moment = when {
        effectiveQuery.isBlank() -> null
        effectiveQuery == _uiState.value.resultsFor -> try {
          lookUp(sessionId).await()
        } catch (cancelled: CancellationException) {
          // Se un refresh automatico a query invariata ha cancellato il `Deferred` condiviso in
          // `lookups` (`forgetMoments`) ma questa coroutine di apertura e' ancora attiva, leggiamo
          // direttamente il momento cosi' il tocco dell'utente non si perde.
          if (!currentCoroutineContext().isActive) throw cancelled
          runCatching { search.momentOf(sessionId, effectiveQuery) }.onFailure {
            if (it is CancellationException) throw it
          }.getOrNull()
        }
        else -> runCatching { search.momentOf(sessionId, effectiveQuery) }.onFailure {
          if (it is CancellationException) throw it
        }.getOrNull()
      }
      open(sessionId, moment?.timeMs, moment?.query ?: effectiveQuery)
    }
  }

  private fun forgetMoments() {
    lookups.values.forEach { it.cancel() }
    lookups.clear()
    _moments.value = emptyMap()
  }
}
