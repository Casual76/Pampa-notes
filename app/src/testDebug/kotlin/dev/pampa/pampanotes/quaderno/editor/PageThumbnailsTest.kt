package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.IntSize
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdf
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Recensione N2a · Le miniature vere: una sola copia verificata del PDF per griglia, e tutte le foto della pagina. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w411dp-h860dp-xhdpi")
class PageThumbnailsTest {
  @get:Rule val rule = createComposeRule()
  @get:Rule val folder = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val store by lazy { NotebookStore(folder.newFolder()) }
  private val opens = AtomicInteger()
  private val closes = AtomicInteger()
  private val drawn = ConcurrentHashMap.newKeySet<Int>()

  /** Un lettore PDF finto da dodici pagine: conta quante volte si apre una copia e quante si chiude. */
  private val media by lazy {
    NotebookMedia(app, store) { _, _ ->
      opens.incrementAndGet()
      object : NotebookPdf {
        override val count = 12
        override val locked = false
        override suspend fun size(index: Int) = IntSize(595, 842)
        override suspend fun render(index: Int, target: IntSize): ImageBitmap {
          drawn.add(index)
          return Bitmap.createBitmap(target.width, target.height, Bitmap.Config.ARGB_8888).asImageBitmap()
        }
        override fun close() { closes.incrementAndGet() }
      }
    }
  }

  private fun show(content: @Composable () -> Unit) {
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            content()
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
  }

  @Test fun twelvePdfThumbnailsShareOneVerifiedCopyThatClosesWithTheGrid() {
    val source = folder.newFile().apply { writeText("%PDF-1.6\n%%EOF") }
    val asset = Asset(NotebookArchive.sha256(source), source.length(), "application/pdf")
    val note = store.save(NotebookDocument(paginated = true,
      pages = List(12) { NotePage(width = 595f, height = 842f, pdf = PdfBackground(asset, it)) }),
      mapOf(asset.sha256 to source))
    val session = NotebookSession(note) { next, _ -> next.copy(revision = next.revision + 1) }
    var open by mutableStateOf(true)
    show {
      val state by session.state.collectAsState()
      PageList(state, session, open, media) { open = false }
    }
    for (index in 0 until 12) {
      rule.onNode(hasScrollToIndexAction()).performScrollToIndex(index)
      rule.waitUntil(10_000) { index in drawn }
    }
    assertEquals(12, drawn.size)
    assertEquals(1, opens.get())
    rule.runOnIdle { open = false }
    rule.waitForIdle()
    // Chiuso il foglio, la copia se ne va fuori dal thread principale senza riaprirsi mentre il foglio esce.
    rule.waitUntil(5_000) { closes.get() == 1 }
    assertEquals(1, opens.get())
  }

  /** La stessa regola senza Compose: dodici pagine, una copia, chiusa una volta. */
  @Test fun theSourcesOpenOneCopyPerPdfAndCloseIt() = runBlocking {
    val source = folder.newFile().apply { writeText("%PDF-1.6\n%%EOF") }
    val asset = Asset(NotebookArchive.sha256(source), source.length(), "application/pdf")
    val note = store.save(NotebookDocument(paginated = true,
      pages = List(12) { NotePage(width = 595f, height = 842f, pdf = PdfBackground(asset, it)) }),
      mapOf(asset.sha256 to source))
    val sources = ThumbnailSources(note.info.id, media)
    note.pages.forEach { renderPageThumbnail(app, it, emptySet(), sources, 64).recycle() }
    assertEquals(12, drawn.size)
    assertEquals(1, opens.get())
    sources.release()
    assertEquals(1, closes.get())
    renderPageThumbnail(app, note.pages[3], emptySet(), sources, 64).recycle()
    assertEquals(2, opens.get())
    sources.close()
    assertEquals(2, closes.get())
  }

  @Config(sdk = [34])
  @Test fun everyPhotoOfAPageIsDrawnInTheThumbnail() = runBlocking {
    val photos = List(12) { i ->
      val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.RED)
        setPixel(0, 0, Color.rgb(i, 0, 0))
      }
      val file = folder.newFile("photo$i.png").apply {
        outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
      }
      Asset(NotebookArchive.sha256(file), file.length(), "image/png") to file
    }
    val images = photos.mapIndexed { i, (asset, _) ->
      PageImage(asset = asset, left = (i % 4) * 260f + 20f, top = (i / 4) * 400f + 20f, width = 200f, height = 200f)
    }
    val note = store.save(NotebookDocument(pages = listOf(NotePage(images = images))),
      photos.associate { (asset, file) -> asset.sha256 to file })
    val page = note.pages.single()
    // Le foto si leggono davvero in questo ambiente: un grigio dopo viene dalla miniatura, non dal decodificatore.
    media.bitmap(note.info.id, photos[11].first, 64).recycle()
    val thumbnail = ThumbnailSources(note.info.id, media).use { renderPageThumbnail(app, page, emptySet(), it, 256) }
    val scale = 256f / page.width
    images.forEachIndexed { i, image ->
      val pixel = thumbnail.getPixel(((image.left + image.width / 2) * scale).roundToInt(),
        ((image.top + image.height / 2) * scale).roundToInt())
      assertTrue("photo $i: ${Integer.toHexString(pixel)}",
        Color.red(pixel) > 200 && Color.green(pixel) < 60 && Color.blue(pixel) < 60)
    }
  }
}
