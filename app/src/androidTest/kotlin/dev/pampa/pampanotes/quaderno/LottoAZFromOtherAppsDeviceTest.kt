package dev.pampa.pampanotes.quaderno

import android.content.ComponentName
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.IdlingPolicies
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Lotto AZ · Text and a file reach the installed app from outside. Only on an emulator: it writes in the real library,
 * and removes at the end the notes it has made. The file is lent by the Downloads of Android, a provider of another app:
 * they do it from Android 10. Before it, only the text is tried.
 */
class LottoAZFromOtherAppsDeviceTest : LongNoteDeviceBench() {
  @get:Rule val rule = createEmptyComposeRule()

  /** Android 11 without acceleration needs seconds for a frame of the whole app: a minute is not a sign of a loop. */
  @Before fun patience() {
    IdlingPolicies.setMasterPolicyTimeout(5, TimeUnit.MINUTES)
    IdlingPolicies.setIdlingResourceTimeout(5, TimeUnit.MINUTES)
  }

  @Test fun az01ReceiveTextAndOpenAFile() = probe("AZ01", generate = false) {
    assumeTrue(emulated)
    val real = context.baseContext
    val link = "https://example.org/fotosintesi"
    val made = mutableSetOf<String>()
    var lent: Uri? = null

    // The installed manifest offers Quaderno for both.
    fun offered(intent: Intent) = real.packageManager.queryIntentActivities(intent, 0)
      .any { it.activityInfo.packageName == real.packageName }
    assertTrue(offered(Intent(Intent.ACTION_SEND).setType("text/plain")))
    assertTrue(offered(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("content://media/1"), "application/octet-stream")))
    assertFalse(offered(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE)))

    fun receive(intent: Intent, test: (ActivityScenario<QuadernoActivity>) -> Unit) {
      // Quaderno empties the Intent as soon as it has read it. ActivityScenario knows its activity by that Intent, and would
      // wait in vain if it launched it: the app starts from its icon, and what is shared arrives while it is open.
      val quaderno = ComponentName(real, QuadernoActivity::class.java)
      ActivityScenario.launch<QuadernoActivity>(Intent(Intent.ACTION_MAIN).setComponent(quaderno)).use { scenario ->
        scenario.onActivity { it.startActivity(intent.setComponent(quaderno)) }
        test(scenario)
        scenario.withModel { it.close() }
        rule.waitUntil(120_000L) { scenario.withModel { !it.busy && it.session == null } }
      }
    }
    fun ActivityScenario<QuadernoActivity>.opened(): NotebookDocument {
      rule.waitUntil(120_000L) { withModel { !it.busy && it.session?.state?.value?.save == SaveState.SAVED } }
      return withModel { checkNotNull(it.session).state.value.document }.also { made += it.info.id }
    }

    try {
      val words = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Da leggere\n$link")
        .putExtra(Intent.EXTRA_SUBJECT, "Lotto AZ")
      receive(words) { scenario ->
        val fresh = real.getString(R.string.qnav_share_new_note_detail)
        rule.waitUntil(120_000L) { rule.onAllNodes(hasText(fresh)).fetchSemanticsNodes().size == 1 }
        rule.onNodeWithText(fresh).performClick()
        val note = scenario.opened()
        assertEquals("Lotto AZ", note.info.title)
        assertEquals("Da leggere\n$link", note.pages.single().text.value)
        scenario.recreate()
        rule.waitForIdle()
        assertNull("a rotation does not repeat it", scenario.withModel { it.incomingShare })
      }

      if (Build.VERSION.SDK_INT < 29) {
        report("phase=verified notes=${made.size} text=1 file=0 repeated=0")
        return@probe
      }
      val source = NotebookStore(library)
      val original = source.save(NotebookDocument(info = NoteInfo(title = "Lotto AZ · file"),
        pages = listOf(NotePage(text = PageText("Da un gestore file")))))
      val portable = File(library.parentFile!!, "prestato.zip").also { source.export(listOf(original.info.id), it) }
      val file = checkNotNull(real.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "lotto-az-${original.info.id}.pn")
        put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
      }))
      lent = file
      checkNotNull(real.contentResolver.openOutputStream(file)).use { output -> portable.inputStream().use { it.copyTo(output) } }
      val open = Intent(Intent.ACTION_VIEW).setDataAndType(file, "application/octet-stream")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      receive(open) { scenario ->
        val note = scenario.opened()
        assertEquals("Lotto AZ · file", note.info.title)
        assertEquals("Da un gestore file", note.pages.single().text.value)
      }
      report("phase=verified notes=${made.size} text=1 file=1 repeated=0")
    } finally {
      lent?.let { real.contentResolver.delete(it, null, null) }
      for (id in made) File(real.filesDir, "quaderno/$id.pn").delete()
    }
  }

  private fun <T> ActivityScenario<QuadernoActivity>.withModel(read: (QuadernoViewModel) -> T): T {
    var value: Result<T>? = null
    onActivity { value = runCatching { read(ViewModelProvider(it)[QuadernoViewModel::class.java]) } }
    return checkNotNull(value).getOrThrow()
  }
}
