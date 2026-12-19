package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import dev.pampa.pampanotes.quaderno.editor.SideBySide
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import java.io.File
import kotlinx.coroutines.flow.first
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class LottoATSplitDeviceTest : LongNoteDeviceBench() {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

  @Test fun at01KeepBothPlacesAndTheInkInProgress() = besides("AT01") { width ->
    val strokes = wholeLesson(narrow = 600, wide = width)
    "swaps=8 resizes=4 restarts=1 interruptedStrokes=$strokes lost=0 palm=ignored"
  }

  @Test fun at02WriteInANoteWhichReturnsAtOnce() = besides("AT02") {
    val strokes = quickReturn()
    "quickSwaps=2 reopenings=1 restarts=1 writtenStrokes=$strokes reread=$strokes lost=0"
  }

  private fun besides(name: String, lesson: SideBySide.(Int) -> String) = probe(name, generate = false) {
    val real = context.baseContext
    // The folders are a single store for the whole process: bind it to the installed app, which this test only reads.
    real.applicationContext.libraryPreferences.data.first()
    val private = PrivateApplication(real, library, name.lowercase())
    try {
      rule.waitUntil(60_000L) { rule.runOnUiThread<Boolean> { rule.activity.hasWindowFocus() } }
      val screen = rule.runOnUiThread<Pair<Int, Int>> {
        val view = rule.activity.window.decorView
        val density = view.resources.displayMetrics.density
        (view.width / density).toInt() to (view.height / density).toInt()
      }
      assumeTrue("Two notes need 720 dp", screen.first >= 720)
      val result = SideBySide(rule, private, SystemClock::sleep, screen.first, screen.second, patience = 120_000L).lesson(screen.first)
      report("phase=verified widthDp=${screen.first} $result")
    } finally {
      private.forget()
    }
  }
}

/** The app as this test sees it: notes, caches and preferences of its own, removed at the end. */
private class PrivateApplication(real: Context, private val root: File, private val prefix: String) : Application() {
  private val names = linkedSetOf<String>()
  init { attachBaseContext(real) }
  private fun folder(name: String) = File(root, name).apply { mkdirs() }
  override fun getApplicationContext(): Context = this
  override fun getFilesDir() = folder("files")
  override fun getNoBackupFilesDir() = folder("no-backup")
  override fun getCacheDir() = folder("cache")
  override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
    val own = "$prefix.$name"
    names += own
    return super.getSharedPreferences(own, mode)
  }
  fun forget() = names.forEach(::deleteSharedPreferences)
}
