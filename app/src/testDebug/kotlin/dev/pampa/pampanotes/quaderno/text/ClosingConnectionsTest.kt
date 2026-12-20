package dev.pampa.pampanotes.quaderno.text

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import java.util.WeakHashMap
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Lotto BE · Found by a full run: a note which closed could fail on the way out. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ClosingConnectionsTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()

  /** The keyboard connection was counted, and the memory took it away before it was read: the note still closes. */
  @Test fun aConnectionCollectedMeanwhileDoesNotStopTheClosing() {
    val view = NotebookTextView(app)
    val clipboard = view.javaClass.getDeclaredField("clipboard").apply { isAccessible = true }.get(view)
    val vanishing = object : WeakHashMap<Any, Unit>() {
      override val keys: MutableSet<Any> get() = object : AbstractMutableSet<Any>() {
        override val size = 1
        override fun iterator() = mutableListOf<Any>().iterator()
        override fun add(element: Any) = false
      }
    }
    clipboard.javaClass.getDeclaredField("active").apply { isAccessible = true }.set(clipboard, vanishing)
    view.invalidatePageInput()
    assertTrue(vanishing.isEmpty())
  }
}
