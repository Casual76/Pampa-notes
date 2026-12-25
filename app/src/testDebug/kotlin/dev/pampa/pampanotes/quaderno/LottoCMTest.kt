package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import java.io.File
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Lotto CM · Small things of the sheet: what a command says is what it does. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [32], application = Application::class, qualifiers = "it-w1280dp-h800dp-land-mdpi")
class LottoCMTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val store by lazy { NotebookStore(File(app.filesDir, "quaderno")) }
  private lateinit var model: QuadernoViewModel

  @Before fun receivers() {
    val cache = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
    (cache.get(null) as MutableMap<*, *>).clear()
    org.robolectric.Shadows.shadowOf(app).grantPermissions("${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
  }
  private fun sheet(): NotebookSheet {
    fun find(view: View): NotebookSheet? {
      if (view is NotebookSheet) return view
      if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
      return null
    }
    return checkNotNull(find(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single().window.decorView))
  }
  private fun ready() {
    rule.waitUntil(60_000L) { ShadowLooper.idleMainLooper(); !model.busy }
    rule.waitForIdle()
  }
  private fun open(page: NotePage, paginated: Boolean) {
    store.save(NotebookDocument(info = NoteInfo(id = "n", title = "Lezione"), paginated = paginated, pages = listOf(page)))
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.setContent { QuadernoApp(model) }
    ready()
    rule.runOnIdle {
      model.device.chooseWheelQuickAction(WheelQuickAction.NEW_PAGE)
      model.open("n")
    }
    ready()
  }
  private val pages get() = requireNotNull(model.session).state.value.document.pages

  @Test fun onASheetWithoutPagesTheWheelAddsPaperAndGoesThere() {
    open(NotePage(height = 5_000f), paginated = false)
    assertTrue(rule.runOnIdle { sheet().visibleArea()!!.top } < 100f)
    rule.runOnIdle { sheet().showWheel() }
    rule.waitForIdle()
    rule.onNodeWithContentDescription(app.getString(R.string.qlottoe_wheel_action_new_page)).assertDoesNotExist()
    rule.onNodeWithContentDescription(app.getString(R.string.qlottocm_more_paper)).performClick()
    ready()
    assertEquals(5_480f, pages.single().height, .1f)
    rule.runOnIdle { assertEquals("the new space is in sight", 5_480f, sheet().visibleArea()!!.bottom, 2f) }
  }

  @Test fun inANoteWithPagesItIsAPage() {
    open(NotePage(), paginated = true)
    rule.runOnIdle { sheet().showWheel() }
    rule.waitForIdle()
    rule.onNodeWithContentDescription(app.getString(R.string.qlottoe_wheel_action_new_page)).performClick()
    ready()
    assertEquals(2, pages.size)
    assertEquals(1, rule.runOnIdle { sheet().activeIndex })
  }
}
