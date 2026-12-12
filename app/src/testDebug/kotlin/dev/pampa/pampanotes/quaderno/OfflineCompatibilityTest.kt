package dev.pampa.pampanotes.quaderno

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.audio.AudioProbe
import dev.pampa.pampanotes.core.importing.AudioImporter
import dev.pampa.pampanotes.work.Tailscale
import io.mockk.mockk
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaMetadataRetriever

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class OfflineCompatibilityTest {
  @get:Rule val folder = TemporaryFolder()

  @Test fun previousAudioMetadataWorksBeforeTheRetrieverImplementsAutoCloseable() {
    val audio = folder.newFile()
    ShadowMediaMetadataRetriever.addMetadata(audio.absolutePath, MediaMetadataRetriever.METADATA_KEY_DURATION, "1840")
    ShadowMediaMetadataRetriever.addMetadata(audio.absolutePath, MediaMetadataRetriever.METADATA_KEY_DATE, "20261001T120000")
    val info = AudioProbe.probe(audio)
    assertEquals(1840L, info.durationMs)
    assertNull(info.sampleRate)
    val result = AudioImporter(mockk(), mockk(), mockk(), mockk()).probe(audio)
    assertEquals(1840L, result.durationMs)
    assertEquals("20261001T120000", result.metadataDate)
  }

  @Test fun offlineVariantDoesNotTryToEnumerateOrObserveNetworks() = runBlocking {
    var networkReads = 0
    val app = ApplicationProvider.getApplicationContext<Application>()
    val denied = object : ContextWrapper(app) {
      override fun checkSelfPermission(permission: String): Int =
        if (permission == Manifest.permission.ACCESS_NETWORK_STATE) PackageManager.PERMISSION_DENIED
        else super.checkSelfPermission(permission)
      override fun getSystemService(name: String): Any? {
        if (name == Context.CONNECTIVITY_SERVICE) networkReads++
        return super.getSystemService(name)
      }
    }
    assertFalse(Tailscale.isUp(denied))
    val collector = launch(start = CoroutineStart.UNDISPATCHED) { Tailscale.changes(denied).collect() }
    yield()
    collector.cancelAndJoin()
    assertEquals(0, networkReads)
  }
}
