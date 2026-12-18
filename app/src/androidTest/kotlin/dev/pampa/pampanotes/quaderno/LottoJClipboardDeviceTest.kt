package dev.pampa.pampanotes.quaderno

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.MonitoringInstrumentation
import androidx.test.runner.intercepting.InterceptingActivityFactory
import dev.pampa.pampanotes.core.quaderno.ink.InkClip
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Solo sul banco privato. Sovrascrive gli appunti sintetici dell'emulatore senza aprire la biblioteca. */
@RunWith(AndroidJUnit4::class)
class LottoJClipboardDeviceTest {
  class Blank : ComponentActivity()

  @Test fun textAndPngOwnershipOnAndroid() {
    assumeTrue(InstrumentationRegistry.getArguments().getString("quadernoClipboard") == "synthetic")
    assumeTrue(Build.HARDWARE in setOf("ranchu", "goldfish"))
    val runner = InstrumentationRegistry.getInstrumentation() as MonitoringInstrumentation
    val context = runner.targetContext
    check(context.packageName == "dev.pampa.pampanotes.quaderno")
    runner.interceptActivityUsing(object : InterceptingActivityFactory {
      override fun shouldIntercept(loader: ClassLoader, name: String, intent: Intent) =
        name == QuadernoActivity::class.java.name
      override fun create(loader: ClassLoader, name: String, intent: Intent): Activity = Blank()
    })
    try {
      ActivityScenario.launch<Blank>(Intent(context, QuadernoActivity::class.java)).use { scenario ->
        await {
          var focused = false
          scenario.onActivity { focused = it.hasWindowFocus() }
          focused
        }
        val text = "Testo sintetico"
        val id = "prova"
        val content = InkClip.Content(emptyList(), emptyList(), 0f, 0f, 12f, 12f)
        lateinit var png: InkClipboard.Entry
        try {
          scenario.onActivity { activity ->
            val system = checkNotNull(activity.getSystemService(ClipboardManager::class.java))
            assertTrue(NoteTextClipboard.copy(activity, id, text, sensitive = true))
            assertTrue(system.primaryClipDescription?.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true)
            NoteTextClipboard.revoke(activity, id)
            assertTrue(system.primaryClip?.getItemAt(0)?.text.isNullOrEmpty())
            assertTrue(NoteTextClipboard.copy(activity, id, text, sensitive = true))
            system.setPrimaryClip(ClipData.newPlainText("seconda", text))
            NoteTextClipboard.revoke(activity, id)
            assertEquals("seconda", system.primaryClipDescription?.label?.toString())
            png = InkClipboard.copy(activity, id, content) {
              Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888)
            }
          }
          await { InkClipboard.idle }
          scenario.onActivity { activity ->
            val system = checkNotNull(activity.getSystemService(ClipboardManager::class.java))
            assertTrue(InkClipboard.preferred(activity))
            val clip = requireNotNull(system.primaryClip)
            assertTrue(clip.description.hasMimeType("image/png"))
            val uri = requireNotNull(clip.getItemAt(0).uri)
            activity.contentResolver.openInputStream(uri).use { input ->
              val image = checkNotNull(BitmapFactory.decodeStream(input))
              assertEquals(12, image.width)
              image.recycle()
            }
            InkClipboard.copy(activity, id, content, { error("PNG protetto") }, protectedNote = true)
            assertTrue(InkClipboard.preferred(activity))
            assertFalse(system.primaryClipDescription?.hasMimeType("image/png") == true)
          }
        } finally {
          scenario.onActivity { activity ->
            NoteTextClipboard.revoke(activity, id)
            InkClipboard.clearAsync(activity)
          }
        }
        await { InkClipboard.idle }
        assertFalse(png.png.exists())
      }
    } finally {
      runner.useDefaultInterceptingActivityFactory()
    }
  }

  private fun await(condition: () -> Boolean) {
    val end = SystemClock.elapsedRealtime() + 30_000
    while (!condition()) {
      check(SystemClock.elapsedRealtime() < end) { "Attesa degli appunti o del focus scaduta" }
      SystemClock.sleep(50)
    }
  }
}
