package dev.pampa.pampanotes.quaderno

import android.os.Build
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampanotes.core.audio.ChunkEncoder
import dev.pampa.pampanotes.core.audio.ChunkSpec
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.voice.TranscriptExportFormat
import dev.pampa.pampanotes.quaderno.diagnostics.QuadernoSelfCheck
import dev.pampa.pampanotes.quaderno.diagnostics.SelfCheckItem
import dev.pampa.pampanotes.quaderno.diagnostics.SelfCheckKind
import dev.pampa.pampanotes.quaderno.editor.MissingMediaSheet
import dev.pampa.pampanotes.quaderno.editor.WaitingMedia
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.output.NotebookShare
import dev.pampa.pampanotes.quaderno.voiceexport.AudioWaveform
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Lotto F · Prove su dispositivo/emulatore Android 8 e 11 per ritaglio audio non distruttivo + condivisione pulita,
 * waveform locale, auto-verifica N7+Q11 in sandbox isolata e foglio allegati mancanti.
 */
@RunWith(AndroidJUnit4::class)
class LottoFDeviceTest {
  @get:Rule val rule = createEmptyComposeRule()
  private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
  private val emulated: Boolean
    get() = Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish" || Build.FINGERPRINT.startsWith("generic")

  private fun writePcmWav(file: File, durationMs: Int, sampleRate: Int = 16_000) {
    val samples = (sampleRate * durationMs) / 1000
    val dataSize = samples * 2
    val out = ByteArrayOutputStream(44 + dataSize)
    fun intLE(v: Int) {
      out.write(v and 0xFF); out.write((v shr 8) and 0xFF); out.write((v shr 16) and 0xFF); out.write((v shr 24) and 0xFF)
    }
    fun shortLE(v: Int) { out.write(v and 0xFF); out.write((v shr 8) and 0xFF) }
    out.write("RIFF".toByteArray(Charsets.US_ASCII))
    intLE(36 + dataSize)
    out.write("WAVE".toByteArray(Charsets.US_ASCII))
    out.write("fmt ".toByteArray(Charsets.US_ASCII))
    intLE(16); shortLE(1); shortLE(1); intLE(sampleRate); intLE(sampleRate * 2); shortLE(2); shortLE(16)
    out.write("data".toByteArray(Charsets.US_ASCII))
    intLE(dataSize)
    for (i in 0 until samples) {
      val v = ((i * 113) % 14000) - 7000
      shortLE(v)
    }
    file.writeBytes(out.toByteArray())
  }

  @Test fun trimmedAudioWaveformAndShareWorkOnRealAndroidRuntime() = runBlocking {
    val dir = File(context.cacheDir, "lottof-dev-${System.nanoTime()}").apply { mkdirs() }
    try {
      val store = NotebookStore(dir)
      val wav = File(dir, "sample.wav").also { writePcmWav(it, durationMs = 3000) }
      val asset = Asset(NotebookArchive.sha256(wav), wav.length(), "audio/wav")
      val rec = Recording(
        id = "r-dev",
        title = "Voce Android",
        parts = listOf(RecordingPart("p-dev", asset, durationMs = 3000L)),
        versions = listOf(RecordingVersion("v1", text = "Contenuto vocale di prova.", model = "locale")),
        currentVersion = "v1",
      )
      val saved = store.save(
        NotebookDocument(info = NoteInfo(title = "Android Lotto F"), recordings = listOf(rec)),
        assets = mapOf(asset.sha256 to wav),
      )

      val session = NotebookSession(saved, store::save)
      try {
        assertTrue(session.trimRecordingPart("r-dev", "p-dev", 500L, 2000L))
        assertTrue(session.flush())
      } finally {
        session.flush()
        session.finishIfSaved(session.state.value.document.revision)
      }

      val reloaded = store.load(saved.info.id)
      val part = reloaded.recordings.single().parts.single()
      assertEquals(1500L, part.effectiveDurationMs)

      val wave = AudioWaveform.extract(dir, store, reloaded.info.id, part, barCount = 48)
      assertEquals(48, wave.size)
      assertTrue(wave.all { it.isFinite() && it in 0f..1f })

      val share = NotebookShare(context, NotebookMedia(context, store), store = store)
      val audioPrepared = share.prepareAudio(reloaded, "r-dev", "p-dev", "Android Lotto F")
      val transcriptPrepared = share.prepareTranscript(reloaded, "r-dev", "v1", TranscriptExportFormat.MARKDOWN, "Android Lotto F")
      try {
        assertEquals("audio/wav", audioPrepared.mime)
        assertTrue(audioPrepared.file.length() < wav.length())
        assertNotNull(NotebookShare.buildChooserIntent(context, audioPrepared, "Audio"))
        assertTrue(transcriptPrepared.file.readText().contains("Contenuto vocale di prova."))
        assertNotNull(NotebookShare.buildChooserIntent(context, transcriptPrepared, "Trascrizione"))
      } finally {
        audioPrepared.file.delete()
        transcriptPrepared.file.delete()
      }
    } finally {
      dir.deleteRecursively()
    }
  }

  /**
   * Se la decodifica fallisce si misurano i pacchetti AAC: `MediaExtractor.getSampleSize` esiste solo
   * dall'API 28, e su Android 8 la misura deve venire da `readSampleData`. Senza, l'errore finiva nel
   * ripiego (0,35 su ogni barra) e la registrazione sembrava piatta.
   *
   * Non si confronta il silenzio col tono: l'encoder AAC di Android scrive a bitrate costante, i
   * pacchetti hanno tutti la stessa misura e le barre escono uguali (provato su API 30: 0,9987 ovunque).
   * È un limite del profilo per pacchetti, non di questa lettura.
   */
  @Test fun m4aWaveformReadsPacketsOnEveryApiLevel() {
    val dir = File(context.cacheDir, "lottof-m4a-${System.nanoTime()}").apply { mkdirs() }
    try {
      val rate = 48_000
      val pcm = File(dir, "signal.pcm")
      // Quattro secondi: due di silenzio digitale, poi due di tono pieno.
      val signal = ByteBuffer.allocate(rate * 2 * 4).order(ByteOrder.LITTLE_ENDIAN)
      repeat(rate * 4) { sample ->
        val loud = sample >= rate * 2
        signal.putShort(if (loud) (20_000 * sin(sample * .1)).toInt().toShort() else 0)
      }
      pcm.writeBytes(signal.array())
      val aac = ChunkEncoder.encode(pcm, rate, ChunkSpec(0, 0, 4000), File(dir, "out"))
      assertEquals("audio/mp4", aac.mime)

      var now = 0L
      val wave = RandomAccessFile(aac.file, "r").use { raf ->
        AudioWaveform.extractFromRaf(raf, durationMs = 4000, bars = 32,
          nanoTime = { now },
          onPeaks = { fail("Il ripiego sui pacchetti non va in cache") },
          decode = { _, checkpoint, _ ->
            // Il primo checkpoint fa partire l'attesa (dopo l'apertura del codec), il secondo la fa scadere.
            checkpoint()
            now += 15_000_000_000L
            checkpoint()
            fail("Il codec fermo doveva scadere")
          })
      }
      assertEquals(32, wave.size)
      assertTrue(wave.all { it.isFinite() && it in 0f..1f })
      assertFalse("forma d'onda di ripiego: $wave", wave.all { it == 0.35f })
      // Dopo una lettura riuscita la barra più alta è normalizzata a 1: tutte a 0,10 vorrebbe dire nessun pacchetto letto.
      assertTrue("nessun pacchetto letto: $wave", wave.max() >= 0.99f)
      // I pacchetti si distribuiscono lungo i quattro secondi: con un solo pacchetto letto, o tutti
      // finiti nella prima barra, la metà col tono resterebbe al minimo. La metà muta no: un encoder
      // a bitrate variabile ci scrive pacchetti minimi, che finiscono legittimamente a 0,10.
      assertTrue("pacchetti non distribuiti nel tempo: $wave", wave.subList(16, 32).count { it > 0.10f } >= 14)
    } finally {
      dir.deleteRecursively()
    }
  }

  /**
   * L'auto-verifica lavora solo nella sua cartella della cache. I conteggi valgono ovunque; le soglie
   * di tempo N7 (250 ms per l'indice, 500 ms per un salvataggio) si pretendono solo su hardware vero:
   * sotto l'emulazione software della VM un salvataggio da 105 tratti arriva a 670 ms.
   */
  @Test fun quadernoSelfCheckCountsHoldEverywhereAndTimingOnHardware() {
    val report = runBlocking { QuadernoSelfCheck.run(context) }
    val byKind = report.items.associateBy { it.kind }
    assertEquals(SelfCheckKind.entries.toSet(), byKind.keys)
    fun counts(item: SelfCheckItem): Pair<Int, Int> {
      val match = Regex("""^(\d+)/(\d+)""").find(item.detail) ?: throw AssertionError("Conteggi assenti: $item")
      return match.groupValues[1].toInt() to match.groupValues[2].toInt()
    }
    val (drawn, strokes) = counts(byKind.getValue(SelfCheckKind.SPATIAL_INDEX))
    assertEquals(500, strokes)
    assertTrue("Tratti nel riquadro: $drawn", drawn in 35..50)
    assertEquals(105 to 105, counts(byKind.getValue(SelfCheckKind.INCREMENTAL_SAVE)))
    assertEquals(2 to 2, counts(byKind.getValue(SelfCheckKind.Q11_MIGRATION)))
    assertTrue("Q11: ${byKind[SelfCheckKind.Q11_MIGRATION]}", byKind.getValue(SelfCheckKind.Q11_MIGRATION).passed)
    // Seconda query calda, pagina unica e integrità valgono anche sotto emulazione: solo i tempi no.
    assertTrue("Controlli funzionali N7/Q11: ${report.items}", report.items.all { it.functional })
    if (!emulated) assertTrue("Soglie N7 su hardware vero: ${report.items}", report.passed)
    val leftovers = context.cacheDir.listFiles()?.filter { it.name.startsWith("quaderno-selfcheck-") }.orEmpty()
    assertTrue("Nessuna cartella sandbox residua: $leftovers", leftovers.isEmpty())
  }

  @Test fun missingMediaSheetRendersOnRealAndroidRuntime() {
    val missingSha = "b".repeat(64)
    val missingAsset = Asset(missingSha, 65_536L, "application/pdf")
    val page = NotePage(pdf = PdfBackground(missingAsset, 0))
    val doc = NotebookDocument(pages = listOf(page), missingMedia = setOf(missingSha))
    var openSheet by mutableStateOf(false)

    ActivityScenario.launch(QuadernoActivity::class.java).use { scenario ->
      scenario.onActivity { activity ->
        activity.setContent {
          PampaTheme(EngineSettings(themeMode = ThemeMode.DARK)) {
            val host = rememberFluidGlassModalHostState()
            val backdrop = rememberGlassBackdrop()
            CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
              Box(Modifier.fillMaxSize()) {
                WaitingMedia(page = page, missingMedia = doc.missingMedia, noteMissingCount = 1, onClick = { openSheet = true })
                MissingMediaSheet(note = doc, visible = openSheet, onDismiss = { openSheet = false })
                FluidGlassModalHost(state = host, backdrop = backdrop)
              }
            }
          }
        }
      }
      rule.waitForIdle()
      rule.onNodeWithTag("qmissing:banner").performClick()
      rule.waitForIdle()
      rule.onNodeWithTag("qmissing:item:bbbbbbbb").performScrollTo().assertIsDisplayed()
    }
  }
}
