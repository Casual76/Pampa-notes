package dev.pampa.pampanotes.core.di

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.antigravity.fluidengine.ai.keys.AiKeyStore
import dev.antigravity.fluidengine.ai.keys.AiSettingsStore
import dev.antigravity.fluidengine.ai.net.AiHttp
import dev.pampa.pampanotes.core.files.AppFiles
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.core.transcription.TranscriptionHttp
import javax.inject.Singleton
import kotlinx.serialization.json.Json

/** L'engine-ai e i servizi di base cablati in Hilt: tutto singleton, tutto pigro. */
@Module
@InstallIn(SingletonComponent::class)
object CoreModule {

  @Provides
  @Singleton
  fun json(): Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    prettyPrint = false
    isLenient = true
  }

  @Provides
  @Singleton
  fun appFiles(@ApplicationContext context: Context): AppFiles = AppFiles(context)

  @Provides
  @Singleton
  fun settingsStore(@ApplicationContext context: Context): PampaSettingsStore = PampaSettingsStore(context)

  @Provides
  @Singleton
  fun aiHttp(@ApplicationContext context: Context): AiHttp {
    val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
    // Il raffinamento di un capitolo lungo puo' tacere un pezzo prima del primo token.
    return AiHttp(userAgent = "PampaNotes/$version", readTimeoutMillis = 180_000, streamChunkTimeoutMillis = 60_000)
  }

  @Provides
  @Singleton
  fun transcriptionHttp(@ApplicationContext context: Context, cooldowns: dev.pampa.pampanotes.core.transcription.CloudCooldownStore,
    settings: PampaSettingsStore, credentials: dev.pampa.pampanotes.core.transcription.CloudCredentials): TranscriptionHttp {
    val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
    val gate = dev.pampa.pampanotes.core.transcription.CloudRequestGate(cooldowns.durable,
      account = { dev.pampa.pampanotes.core.transcription.CloudRetry.fingerprint(settings.current().syncAccount) },
      key = { provider -> credentials.key(provider)?.let(dev.pampa.pampanotes.core.transcription.CloudRetry::fingerprint) })
    return TranscriptionHttp(userAgent = "PampaNotes/$version", cloudGate = gate)
  }

  @Provides
  @Singleton
  fun syncApi(@ApplicationContext context: Context): dev.pampa.pampanotes.core.sync.SyncApi {
    val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
    return dev.pampa.pampanotes.core.sync.SyncApi(userAgent = "PampaNotes/$version")
  }

  @Provides
  @Singleton
  fun shareApi(@ApplicationContext context: Context): dev.pampa.pampanotes.core.share.ShareApi {
    val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
    return dev.pampa.pampanotes.core.share.ShareApi(userAgent = "PampaNotes/$version")
  }

  @Provides
  @Singleton
  fun archiveHttp(@ApplicationContext context: Context): dev.pampa.pampanotes.core.archive.ArchiveHttp {
    val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
    return dev.pampa.pampanotes.core.archive.ArchiveHttp(userAgent = "PampaNotes/$version")
  }

  @Provides
  @Singleton
  fun aiKeyStore(@ApplicationContext context: Context): AiKeyStore = AiKeyStore(context)

  @Provides
  @Singleton
  fun aiSettingsStore(@ApplicationContext context: Context): AiSettingsStore = AiSettingsStore(context)
}
