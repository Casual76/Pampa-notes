package dev.pampa.pampanotes.quaderno

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QuadernoStartTest {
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
