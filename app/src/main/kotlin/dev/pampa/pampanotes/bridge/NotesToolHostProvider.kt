package dev.pampa.pampanotes.bridge

import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import dev.antigravity.fluidengine.ai.bridge.AiToolHostProvider
import dev.antigravity.fluidengine.ai.bridge.ReadyState
import dev.antigravity.fluidengine.ai.bridge.RemoteCall
import dev.antigravity.fluidengine.ai.tools.ToolRegistry
import dev.antigravity.fluidengine.security.FluidAppLock
import dev.antigravity.fluidengine.security.FluidAppLockState
import dev.antigravity.fluidengine.viewer.pdf.FluidPdfIsolation
import dev.pampa.pampanotes.core.db.FolderDao
import dev.pampa.pampanotes.core.db.NoteDao
import dev.pampa.pampanotes.core.db.SegmentDao
import dev.pampa.pampanotes.core.db.SessionDao
import dev.pampa.pampanotes.core.db.SourceDao
import dev.pampa.pampanotes.core.db.TranscriptDao
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.search.PampaSearchEngine
import dev.pampa.pampanotes.security.RecordingsLockState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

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
    fun appLock(): FluidAppLock
    fun recordingsLock(): RecordingsLockState
    fun settingsStore(): PampaSettingsStore
    fun folderDao(): FolderDao
    fun noteDao(): NoteDao
    fun sessionDao(): SessionDao
    fun transcriptDao(): TranscriptDao
    fun sourceDao(): SourceDao
    fun segmentDao(): SegmentDao
  }

  @Volatile
  private var cachedRegistry: ToolRegistry<NotesToolContext>? = null

  private fun entryPoint(): NotesBridgeEntryPoint {
    val appContext = requireNotNull(context?.applicationContext) { "Application context unavailable" }
    return EntryPointAccessors.fromApplication(appContext, NotesBridgeEntryPoint::class.java)
  }

  override fun domain(): String = "notes"

  override fun appLabel(): String = "Pampa Notes"

  /** Wave C · L'aiuto del router e i motivi di «non pronta» nella lingua del telefono (`NotesToolWords`). */
  override fun routerHint(): String = NotesToolWords.catalog().routerHint

  override fun partsAuthority(): String? = context?.let { "${it.packageName}.fileprovider" }

  private fun isAppLocked(): Boolean =
    runCatching { entryPoint().recordingsLock().isAppEffectivelyLocked() }.getOrDefault(true)

  override fun ready(): ReadyState {
    val words = NotesToolWords.catalog()
    if (FluidPdfIsolation.isIsolatedProcess()) {
      return ReadyState(false, words.notReadyProcess)
    }
    if (context?.applicationContext == null) {
      return ReadyState(false, words.notStarted)
    }
    if (isAppLocked()) {
      return ReadyState(false, words.locked.removeSuffix("."))
    }
    return ReadyState(true, "")
  }

  private fun isRecordingsLocked(): Boolean = runCatching {
    val ep = entryPoint()
    val enabled = runBlocking(Dispatchers.IO) { ep.settingsStore().settings.first().lockRecordingsSection }
    enabled && !ep.recordingsLock().isEffectivelyUnlocked()
  }.getOrDefault(true)

  override fun registry(): ToolRegistry<NotesToolContext> {
    cachedRegistry?.let { return it }
    val ep = entryPoint()
    return NotesBridgeTools.buildRegistry(
      searchEngine = ep.searchEngine(),
      locked = ::isAppLocked,
      recordingsLocked = ::isRecordingsLocked,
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
      segments = ep.segmentDao(),
    )
  }
}
