package dev.pampa.pampanotes.quaderno

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModelProvider
import dev.pampa.pampanotes.core.quaderno.model.RecordingVersion
import dev.pampa.pampanotes.quaderno.editor.Draft
import dev.pampa.pampanotes.quaderno.editor.transcriptPassages
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QuadernoStartTest {
  @Test fun anActivityRecreationRetainsDraftTextAndSelectionInMemory() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    assumeTrue(context.packageName == "dev.pampa.pampanotes.quaderno")
    val spoken = RecordingVersion(text = "Luce verde", model = "Locale")
    val typed = TextFieldValue("Luce gialla", TextRange(1, 4))
    ActivityScenario.launch(QuadernoActivity::class.java).use { activity ->
      lateinit var initial: QuadernoViewModel
      activity.onActivity {
        initial = ViewModelProvider(it)[QuadernoViewModel::class.java]
        initial.voiceEdits.start(spoken)
        val passage = transcriptPassages(spoken.text).single()
        initial.voiceEdits.memory.editing = Draft(spoken.text, passage).also { draft -> draft.value = typed }
      }
      activity.recreate()
      activity.onActivity {
        val restored = ViewModelProvider(it)[QuadernoViewModel::class.java]
        assertSame(initial, restored)
        assertEquals(spoken, restored.voiceEdits.source)
        assertEquals(typed, restored.voiceEdits.memory.editing?.value)
        restored.voiceEdits.leave()
        assertNull(restored.voiceEdits.memory.editing)
      }
    }
  }

  @Test fun realManifestAllowsHomeAndTheOfflineReceiverOnOlderAndroid() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    assumeTrue(context.packageName == "dev.pampa.pampanotes.quaderno")
    assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.INTERNET))
    if (Build.VERSION.SDK_INT < 33) {
      val receiverPermission = context.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
      assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(receiverPermission))
    }
    ActivityScenario.launch(QuadernoActivity::class.java).use { activity ->
      InstrumentationRegistry.getInstrumentation().waitForIdleSync()
      activity.onActivity {
        assertFalse(it.isFinishing)
        assertFalse(it.isDestroyed)
        assertTrue(it.findViewById<android.view.ViewGroup>(android.R.id.content).childCount > 0)
      }
    }
  }
}
