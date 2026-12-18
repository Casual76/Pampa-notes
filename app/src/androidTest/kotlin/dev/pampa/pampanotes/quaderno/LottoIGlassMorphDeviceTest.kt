package dev.pampa.pampanotes.quaderno

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.MonitoringInstrumentation
import androidx.test.runner.intercepting.InterceptingActivityFactory
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.text.TextFormatting
import dev.pampa.pampanotes.quaderno.editor.*
import dev.pampa.pampanotes.quaderno.playback.NotebookPlayer
import dev.pampa.pampanotes.quaderno.playback.Playback
import dev.pampa.pampanotes.quaderno.tools.DockCapsule
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import dev.pampa.pampanotes.quaderno.tools.toolDock
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * I provini dei tasti che nascono da un vicino, col vetro vero del dispositivo: una striscia per cambio, dall'istante
 * del tocco a quando tutto è fermo. Solo con `-e quadernoFilmstrips true`. Le immagini restano in `cache/lotto-i`
 * finché chi lancia la prova non le ha lette e tolte; non contengono dati dell'utente. [QuadernoActivity] presta solo
 * la finestra: al suo posto si crea un'attività vuota, così la biblioteca non si apre.
 */
@RunWith(AndroidJUnit4::class)
class LottoIGlassMorphDeviceTest {
  @get:Rule val rule = createEmptyComposeRule()
  private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
  private val instants = listOf(0L, 48L, 96L, 160L, 240L, 320L, 420L, 560L, 800L, 1_100L)

  class Blank : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
      super.onCreate(savedInstanceState)
      window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
      if (Build.VERSION.SDK_INT >= 27) {
        setShowWhenLocked(true)
        setTurnScreenOn(true)
      }
    }
  }

  private val runner get() = InstrumentationRegistry.getInstrumentation() as MonitoringInstrumentation

  @After fun restore() = runner.useDefaultInterceptingActivityFactory()

  private fun film(height: Dp, content: @Composable BoxScope.() -> Unit, changes: List<Pair<String, () -> Unit>>) {
    assumeTrue(InstrumentationRegistry.getArguments().getString("quadernoFilmstrips") == "true")
    val directory = File(context.cacheDir, "lotto-i").apply { mkdirs() }
    runner.interceptActivityUsing(object : InterceptingActivityFactory {
      override fun shouldIntercept(loader: ClassLoader, name: String, intent: Intent) =
        name == QuadernoActivity::class.java.name
      override fun create(loader: ClassLoader, name: String, intent: Intent): Activity = Blank()
    })
    ActivityScenario.launch<Blank>(Intent(context, QuadernoActivity::class.java)).use { scenario ->
      scenario.onActivity { activity ->
        activity.setContent {
          PampaTheme(remember { EngineSettings() }) {
            val backdrop = rememberGlassBackdrop()
            val host = rememberFluidGlassModalHostState()
            CompositionLocalProvider(LocalGlassBackdrop provides backdrop, LocalFluidGlassModalHostState provides host) {
              Box(Modifier.fillMaxSize().background(Color.White).safeDrawingPadding()) {
                Box(Modifier.fillMaxWidth().height(height).testTag("film")) {
                  // Righe e colori dietro: il vetro si vede da come li piega.
                  Column(Modifier.fillMaxSize().background(Color(0xFFFDF7E8)).glassBackdropSource(backdrop)) {
                    repeat(40) { i ->
                      Text("Equazioni di Maxwell nel vuoto e flusso del campo elettrico ".repeat(3), maxLines = 1,
                        color = if (i % 3 == 0) Color(0xFF1B4F9C) else Color(0xFF333333))
                    }
                  }
                  Box(Modifier.fillMaxSize(), content = content)
                }
              }
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }
      fun focused(): Boolean {
        var focused = false
        scenario.onActivity { focused = it.hasWindowFocus() }
        return focused
      }
      rule.waitUntil(10_000) { focused() }
      rule.mainClock.autoAdvance = false
      for ((name, change) in changes) {
        val frames = ArrayList<Bitmap>()
        rule.runOnUiThread {
          change()
          Snapshot.sendApplyNotifications()
        }
        var now = 0L
        for (instant in instants) {
          while (now < instant) {
            rule.mainClock.advanceTimeBy(16)
            now += 16
          }
          // Solo la nostra finestra, e solo se è davanti: con una notifica o un'altra app sopra la striscia si butta.
          assertTrue("$name a $instant ms: la finestra ha perso il fuoco", focused())
          frames += rule.onNodeWithTag("film").captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, false)
        }
        write(File(directory, "$name.png"), frames)
        repeat(30) { rule.mainClock.advanceTimeBy(16) }
      }
      rule.mainClock.autoAdvance = true
    }
  }

  /** I fotogrammi uno sotto l'altro, a metà grandezza, coi millisecondi dal cambio. */
  private fun write(file: File, frames: List<Bitmap>) {
    val label = 120
    val width = frames.first().width / 2
    val height = frames.first().height / 2
    val sheet = Bitmap.createBitmap(width + label, (height + 8) * frames.size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(sheet)
    canvas.drawColor(android.graphics.Color.BLACK)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
      color = android.graphics.Color.WHITE
      textSize = 28f
    }
    for ((i, frame) in frames.withIndex()) {
      val top = i * (height + 8f)
      canvas.drawText("${instants[i]}", 8f, top + 40, paint)
      canvas.drawBitmap(frame, null, RectF(label.toFloat(), top, (label + width).toFloat(), top + height), paint)
      frame.recycle()
    }
    file.outputStream().use { assertTrue(sheet.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    sheet.recycle()
    assertTrue(file.length() > 0)
  }

  @Test fun header() {
    var reading by mutableStateOf(false)
    var voice by mutableStateOf(false)
    film(72.dp, {
      NoteHeader(
        info = NoteInfo(title = "Kant, Critica della ragion pura"), namespace = rememberFluidGlassNamespace(), wide = true,
        reading = reading, back = {}, rename = {}, review = {}, aria = {}, voice = if (voice) ({}) else null,
        toggleReading = {}, fullScreen = {}, menu = {}, switch = {},
      )
    }, listOf(
      "testata-1-lettura" to { reading = true }, "testata-2-scrittura" to { reading = false },
      "testata-3-voce" to { voice = true }, "testata-4-senza-voce" to { voice = false },
    ))
  }

  @Test fun phoneHeader() {
    var reading by mutableStateOf(false)
    film(72.dp, {
      Box(Modifier.align(Alignment.Center).padding(horizontal = 200.dp)) {
        NoteHeader(
          info = NoteInfo(title = "Kant"), namespace = rememberFluidGlassNamespace(), wide = false, reading = reading,
          back = {}, rename = {}, review = {}, aria = {}, voice = {}, toggleReading = {}, fullScreen = {}, menu = {},
        )
      }
    }, listOf("telefono-1-lettura" to { reading = true }, "telefono-2-scrittura" to { reading = false }))
  }

  @Test fun dock() {
    val stroke = PenStroke(id = "s", points = InkPoints.Builder().apply { add(20f, 20f, 0); add(120f, 40f, 12) }.build())
    val page = NotePage(strokes = listOf(stroke))
    var selected by mutableStateOf(emptySet<String>())
    var eyedropper by mutableStateOf(false)
    var reading by mutableStateOf(false)
    var typing by mutableStateOf(false)
    film(160.dp, {
      DockCapsule(Modifier.align(Alignment.BottomCenter), below = {
        if (typing) formattingDock(null, TextFormatting(TextStyle()), dark = false, pen = {}, undo = {}, redo = {},
          canUndo = false, canRedo = false, stacked = true) else null
      }, face = {
        when {
          reading -> null
          selected.isNotEmpty() -> selectionDock(NotebookDocument(pages = listOf(page)), page, selected,
            RectF(20f, 20f, 120f, 40f), { _, _ -> null }, false, onChange = { _, _ -> }, onFailure = {}, dismiss = {}, onCopy = {})
          else -> {
            val tools = toolDock(NotebookTools(EditorTool.PEN), {}, dark = false, canUndo = true, canRedo = true,
              onUndo = {}, onRedo = {}, onWheel = {}, onToggleRuler = {})
            if (eyedropper) eyedropperDock {} else tools
          }
        }
      })
    }, listOf(
      "dock-1-selezione" to { selected = setOf("s") }, "dock-2-strumenti" to { selected = emptySet() },
      "dock-3-contagocce" to { eyedropper = true }, "dock-4-strumenti" to { eyedropper = false },
      "dock-5-lettura" to { reading = true }, "dock-6-scrittura" to { reading = false },
      "dock-7-formato" to { typing = true }, "dock-8-strumenti" to { typing = false },
    ))
  }

  @Test fun playback() {
    val root = File(context.cacheDir, "lotto-i-player-${System.nanoTime()}").apply { mkdirs() }
    lateinit var player: NotebookPlayer
    InstrumentationRegistry.getInstrumentation().runOnMainSync { player = NotebookPlayer(context, NotebookStore(root)) }
    var bookmarks by mutableStateOf(emptyList<Bookmark>())
    try {
      film(180.dp, {
        PlaybackBar(player, Playback("p", 12_000, 60_000), follow = false, onFollow = {}, onAddBookmark = { _, _ -> },
          bookmarks = bookmarks, onJumpBookmark = {})
      }, listOf(
        "riascolto-1-primo-segno" to { bookmarks = listOf(Bookmark("b", "", AudioAnchor("p", 5_000))) },
        "riascolto-2-nessun-segno" to { bookmarks = emptyList() },
      ))
    } finally {
      InstrumentationRegistry.getInstrumentation().runOnMainSync { player.close() }
      assertTrue(root.deleteRecursively())
    }
  }

  @Test fun offers() {
    var at by mutableStateOf<ScreenPoint?>(null)
    var revert by mutableStateOf(false)
    var focus by mutableStateOf(false)
    film(200.dp, {
      PasteOfferCapsule(at, onPaste = {}, modifier = Modifier.fillMaxSize())
      RevertShapeCapsule(revert, onRevert = {}, modifier = Modifier.fillMaxSize())
      FocusActions(focus, voice = {}, leave = {}, atStart = false)
    }, listOf(
      "offerte-1-incolla" to { at = ScreenPoint(300.0, 200.0) }, "offerte-2-altrove" to { at = ScreenPoint(700.0, 260.0) },
      "offerte-3-via" to { at = null }, "offerte-4-forma" to { revert = true }, "offerte-5-via" to { revert = false },
      "offerte-6-schermo-intero" to { focus = true }, "offerte-7-fuori" to { focus = false },
    ))
  }

  /** Dopo aver copiato le immagini: non resta niente nella cache dell'app. */
  @Test fun clean() {
    assumeTrue(InstrumentationRegistry.getArguments().getString("quadernoFilmstrips") == "clean")
    val directory = File(context.cacheDir, "lotto-i")
    if (directory.exists()) assertTrue(directory.deleteRecursively())
    assertEquals(false, directory.exists())
  }
}
