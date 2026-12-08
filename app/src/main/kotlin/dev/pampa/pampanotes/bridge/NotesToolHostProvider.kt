package dev.pampa.pampanotes.bridge

import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import dev.antigravity.fluidengine.ai.bridge.AiToolHostProvider
import dev.antigravity.fluidengine.ai.bridge.ReadyState
import dev.antigravity.fluidengine.ai.bridge.RemoteCall
import dev.antigravity.fluidengine.ai.tools.ToolRegistry
import dev.antigravity.fluidengine.viewer.pdf.FluidPdfIsolation
import dev.pampa.pampanotes.core.db.FolderDao
import dev.pampa.pampanotes.core.db.NoteDao
import dev.pampa.pampanotes.core.db.SessionDao
import dev.pampa.pampanotes.core.db.SourceDao
import dev.pampa.pampanotes.core.db.TranscriptDao
import dev.pampa.pampanotes.search.PampaSearchEngine

/**
 * Ospite del ponte firmato (`engine-ai-bridge`) di Pampa Notes.
 *
 * Espone i tool di sola lettura delle note e `cerca_in_pampa` (da `engine-search`) a PampAI e alle
 * altre app Pampa firmate con la stessa chiave, senza richiedere permessi manifest (controllo firma
 * in `AiToolHostProvider.isCallerTrusted`).
 */
class NotesToolHostProvider : AiToolHostProvider<NotesToolContext>() {

  @EntryPoint
  @InstallIn(SingletonComponent::class)
  interface NotesBridgeEntryPoint {
    fun searchEngine(): PampaSearchEngine
    fun folderDao(): FolderDao
    fun noteDao(): NoteDao
    fun sessionDao(): SessionDao
    fun transcriptDao(): TranscriptDao
    fun sourceDao(): SourceDao
  }

  @Volatile
  private var cachedRegistry: ToolRegistry<NotesToolContext>? = null

  private fun entryPoint(): NotesBridgeEntryPoint {
    val appContext = requireNotNull(context?.applicationContext) { "Application context unavailable" }
    return EntryPointAccessors.fromApplication(appContext, NotesBridgeEntryPoint::class.java)
  }

  override fun domain(): String = "notes"

  override fun appLabel(): String = "Pampa Notes"

  override fun routerHint(): String =
    "materie, note di studio, appunti Markdown, trascrizioni di lezioni e allegati dell'utente"

  override fun partsAuthority(): String? = context?.let { "${it.packageName}.fileprovider" }

  override fun ready(): ReadyState {
    if (FluidPdfIsolation.isIsolatedProcess()) {
      return ReadyState(false, "Pampa Notes non è pronta in questo processo")
    }
    return ReadyState(context?.applicationContext != null, "Pampa Notes non è ancora avviata")
  }

  override fun registry(): ToolRegistry<NotesToolContext> {
    cachedRegistry?.let { return it }
    val ep = entryPoint()
    return NotesBridgeTools.buildRegistry(
      searchEngine = ep.searchEngine(),
      locked = { false },
    ).also { cachedRegistry = it }
  }

  override suspend fun context(call: RemoteCall): NotesToolContext {
    val ep = entryPoint()
    return NotesToolContext(
      language = call.language,
      folders = ep.folderDao(),
      notes = ep.noteDao(),
      sessions = ep.sessionDao(),
      transcripts = ep.transcriptDao(),
      sources = ep.sourceDao(),
    )
  }
}
