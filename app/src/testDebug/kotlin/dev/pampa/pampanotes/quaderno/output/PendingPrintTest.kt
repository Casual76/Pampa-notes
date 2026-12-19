package dev.pampa.pampanotes.quaderno.output

import android.app.Application
import android.os.Bundle
import android.os.Parcel
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.quaderno.NotebookFormat
import dev.pampa.pampanotes.quaderno.QuadernoViewModel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class PendingPrintTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val cuts = mapOf("a:first" to listOf(1527f, 2600.125f), "b:second" to listOf(847.75f))

  private fun restored(state: SavedStateHandle): SavedStateHandle {
    val parcel = Parcel.obtain()
    return try {
      val container = Bundle()
      for (key in state.keys()) {
        val value = state.get<Any?>(key)
        if (value is Bundle) container.putBundle(key, value)
      }
      parcel.writeBundle(container)
      assertTrue("Page settings must fit in Android's saved state", parcel.dataSize() < 64 * 1024)
      parcel.setDataPosition(0)
      val restored = requireNotNull(parcel.readBundle(javaClass.classLoader))
      SavedStateHandle(restored.keySet().associateWith { restored.getBundle(it) })
    } finally { parcel.recycle() }
  }

  @Test fun leavingForTheFilePickerRetainsManualCutsAndFitTogether() {
    val saved = SavedStateHandle()
    val model = QuadernoViewModel(app, saved)
    for ((key, values) in cuts) model.updateExportBreaks(key, values)
    model.selectExportOversizedPolicy(OversizedPolicy.FIT_PAGE)
    model.savingIds = listOf("a", "b")
    model.prepareExport(NotebookFormat.PDF, separate = false)
    val pending = PendingPrint(restored(saved))
    assertEquals(PendingPrint.Setup(cuts, OversizedPolicy.FIT_PAGE), pending.take())
    assertEquals(PendingPrint.Setup(), pending.take())
    model.savingIds = listOf("a", "b")
    model.prepareExport(NotebookFormat.PN, separate = false)
    assertEquals(PendingPrint.Setup(), PendingPrint(saved).take())
  }

  @Test fun restoringAnExceptionallyLargeJobDoesNotSilentlyPrintWithDifferentSettings() {
    val saved = SavedStateHandle()
    val pending = PendingPrint(saved)
    val batch = (0..100).associate { "n$it:page" to List(511) { i -> 1500f * (i + 1) } }
    pending.prepare(batch, OversizedPolicy.FIT_PAGE)
    val other = PendingPrint(restored(saved))
    assertNull(other.take())
    assertEquals(PendingPrint.Setup(batch, OversizedPolicy.FIT_PAGE), pending.take())
    assertTrue(saved.keys().isEmpty())
    pending.prepare(batch, OversizedPolicy.FIT_PAGE)
    pending.prepare(cuts, OversizedPolicy.SPLIT)
    assertEquals(PendingPrint.Setup(cuts), pending.take())
    assertTrue(saved.keys().isEmpty())
  }

  @Test fun thePendingCopyIsIndependentOfLaterEditsAndCancellation() {
    val saved = SavedStateHandle()
    val request = PendingPrint(saved)
    val editable = cuts.getValue("a:first").toMutableList()
    request.prepare(cuts + ("a:first" to editable), OversizedPolicy.SPLIT)
    editable.clear()
    assertEquals(PendingPrint.Setup(cuts), request.take())
    request.prepare(cuts, OversizedPolicy.FIT_PAGE)
    request.clear()
    assertTrue(saved.keys().isEmpty())
    assertEquals(PendingPrint.Setup(), request.take())
  }
}
