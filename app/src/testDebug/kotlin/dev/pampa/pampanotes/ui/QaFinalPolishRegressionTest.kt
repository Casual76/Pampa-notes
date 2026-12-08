package dev.pampa.pampanotes.ui

import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.ui.fluid.FluidIdentityColors
import dev.antigravity.fluidengine.ui.navigation.FluidNavHost
import dev.antigravity.fluidengine.ui.navigation.composable
import dev.antigravity.fluidengine.ui.page.FluidPageTransition
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.ui.nav.PampaPeerMove
import dev.pampa.pampanotes.ui.nav.Routes
import dev.pampa.pampanotes.ui.nav.navigateTopLevelRoute
import dev.pampa.pampanotes.ui.settings.STORAGE_SLICE_AUDIO
import dev.pampa.pampanotes.ui.settings.STORAGE_SLICE_OTHER
import dev.pampa.pampanotes.ui.settings.STORAGE_SLICE_SOURCES
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Regressioni emerse nel giro reale finale sul Tab S9 (`run-final`):
 * - `PN-05`: `navigateTopLevelRoute` verso una scheda gia' presente sotto la sottopagina corrente (es. Materie ->
 *   Cartella -> Note -> PDF -> Back -> Back -> tap «Materie» nel rail) torna alla radice della scheda senza
 *   innescare `saveState` + `restoreState` immediato e la collisione UUID in `SaveableStateHolderImpl`;
 * - `StorageScreen` / `strings.xml`: genere corretto per «Registrazioni — Nessuna, per ora», niente duplicato
 *   «Non collegato», percorsi aggiornati al 2-livelli «Altro → Computer di casa».
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QaFinalPolishRegressionTest {

  @get:Rule
  val rule = createComposeRule()

  @Test
  fun `double back from pdf then tap Materie in rail returns to Folders without duplicate key crash`() {
    lateinit var nav: NavHostController
    rule.setContent {
      nav = rememberNavController()
      FluidNavHost(
        navController = nav,
        startDestination = Routes.HOME,
        modifier = Modifier.fillMaxSize(),
        peer = PampaPeerMove,
      ) {
        composable(Routes.HOME) {
          val marker = rememberSaveable { "home" }
          Text(marker)
        }
        composable(Routes.FOLDERS) {
          val marker = rememberSaveable { "folders" }
          Text(marker)
        }
        composable(Routes.MORE) {
          val marker = rememberSaveable { "more" }
          Text(marker)
        }
        composable(
          route = Routes.FOLDER,
          arguments = listOf(navArgument("folderId") { type = NavType.StringType }),
          transition = FluidPageTransition.Expand,
        ) { entry ->
          val marker = rememberSaveable { "folder:${entry.arguments?.getString("folderId")}" }
          Text(marker)
        }
        composable(
          route = Routes.NOTE,
          arguments = listOf(
            navArgument("noteId") { type = NavType.StringType },
            navArgument("tab") { nullable = true; defaultValue = null },
          ),
          transition = FluidPageTransition.Expand,
        ) { entry ->
          val marker = rememberSaveable { "note:${entry.arguments?.getString("noteId")}" }
          Text(marker)
        }
        composable(
          route = Routes.SOURCE_VIEWER,
          arguments = listOf(
            navArgument("noteId") { type = NavType.StringType },
            navArgument("sourceId") { type = NavType.StringType },
          ),
          transition = FluidPageTransition.Expand,
        ) { entry ->
          val marker = rememberSaveable { "pdf:${entry.arguments?.getString("sourceId")}" }
          Text(marker)
        }
      }
    }
    rule.waitForIdle()

    // Sequenza esatta del Tab S9 (`crash_fatal_1722.txt`): HOME -> Materie -> Storia -> Nota -> PDF -> Back -> Back -> tap Materie.
    rule.runOnIdle { nav.navigateTopLevelRoute(Routes.FOLDERS) }
    rule.waitForIdle()
    rule.runOnIdle { nav.navigate(Routes.folder("storia")) }
    rule.waitForIdle()
    rule.runOnIdle { nav.navigate(Routes.note("nota-1")) }
    rule.waitForIdle()
    rule.runOnIdle { nav.navigate(Routes.sourceViewer("nota-1", "pdf-1")) }
    rule.waitForIdle()

    // Due Back consecutivi + tap immediato su «Materie» nel rail (anche con transizione appena avviata).
    rule.runOnUiThread {
      nav.popBackStack()
      nav.popBackStack()
      nav.navigateTopLevelRoute(Routes.FOLDERS)
    }
    rule.waitForIdle()

    assertEquals(Routes.FOLDERS, nav.currentBackStackEntry?.destination?.route)
  }

  @Test
  fun `switch tab away then restore nested folder then tap same tab pops to tab root cleanly`() {
    lateinit var nav: NavHostController
    rule.setContent {
      nav = rememberNavController()
      FluidNavHost(
        navController = nav,
        startDestination = Routes.HOME,
        modifier = Modifier.fillMaxSize(),
        peer = PampaPeerMove,
      ) {
        composable(Routes.HOME) { Text(rememberSaveable { "home" }) }
        composable(Routes.FOLDERS) { Text(rememberSaveable { "folders" }) }
        composable(Routes.MORE) { Text(rememberSaveable { "more" }) }
        composable(
          route = Routes.FOLDER,
          arguments = listOf(navArgument("folderId") { type = NavType.StringType }),
          transition = FluidPageTransition.Expand,
        ) { entry ->
          Text(rememberSaveable { "folder:${entry.arguments?.getString("folderId")}" })
        }
      }
    }
    rule.waitForIdle()

    rule.runOnIdle { nav.navigateTopLevelRoute(Routes.FOLDERS) }
    rule.waitForIdle()
    rule.runOnIdle { nav.navigate(Routes.folder("storia")) }
    rule.waitForIdle()
    assertEquals(Routes.FOLDER, nav.currentBackStackEntry?.destination?.route)

    // Cambio scheda verso Altro (salva il ramo Materie -> Storia).
    rule.runOnIdle { nav.navigateTopLevelRoute(Routes.MORE) }
    rule.waitForIdle()
    assertEquals(Routes.MORE, nav.currentBackStackEntry?.destination?.route)

    // Ritorno su Materie: ripristina il ramo salvato (Storia).
    rule.runOnIdle { nav.navigateTopLevelRoute(Routes.FOLDERS) }
    rule.waitForIdle()
    assertEquals(Routes.FOLDER, nav.currentBackStackEntry?.destination?.route)

    // Nuovo tap su Materie mentre Storia e' aperta: torna pulito alla radice Materie senza crash.
    rule.runOnIdle { nav.navigateTopLevelRoute(Routes.FOLDERS) }
    rule.waitForIdle()
    assertEquals(Routes.FOLDERS, nav.currentBackStackEntry?.destination?.route)

    // Tap su Home e ri-tap su Home: idempotente.
    rule.runOnIdle { nav.navigateTopLevelRoute(Routes.HOME) }
    rule.waitForIdle()
    rule.runOnIdle { nav.navigateTopLevelRoute(Routes.HOME) }
    rule.waitForIdle()
    assertEquals(Routes.HOME, nav.currentBackStackEntry?.destination?.route)
  }

  @Test
  fun `storage strings match feminine recordings grammar and flat More paths in IT and EN`() {
    val base: Context = ApplicationProvider.getApplicationContext()
    val itContext = localized(base, Locale.ITALIAN)
    val enContext = localized(base, Locale.ENGLISH)

    assertEquals("Nessuna, per ora", itContext.getString(R.string.storage_kind_empty_recordings))
    assertEquals("Nessuno, per ora", itContext.getString(R.string.storage_kind_empty))
    assertEquals("None yet", enContext.getString(R.string.storage_kind_empty_recordings))

    // Le tre fette del grafico usano tre tinte distinte di `FluidIdentityColors` sia in chiaro sia in scuro.
    val lightSlices = listOf(STORAGE_SLICE_AUDIO, STORAGE_SLICE_SOURCES, STORAGE_SLICE_OTHER)
      .map { FluidIdentityColors.colorAt(it).light }
    val darkSlices = listOf(STORAGE_SLICE_AUDIO, STORAGE_SLICE_SOURCES, STORAGE_SLICE_OTHER)
      .map { FluidIdentityColors.colorAt(it).dark }
    assertEquals(3, lightSlices.toSet().size)
    assertEquals(3, darkSlices.toSet().size)

    val itUnconfigured = itContext.getString(R.string.storage_computer_unconfigured)
    assertFalse("Non deve duplicare il badge Non collegato", itUnconfigured.contains("Non collegato", ignoreCase = true))
    assertTrue(itUnconfigured.contains("Altro → Computer di casa"))
    assertFalse(itUnconfigured.contains("Impostazioni → Servizi"))

    val enUnconfigured = enContext.getString(R.string.storage_computer_unconfigured)
    assertFalse("Must not duplicate Not connected badge", enUnconfigured.contains("Not connected", ignoreCase = true))
    assertTrue(enUnconfigured.contains("More → Home computer"))
    assertFalse(enUnconfigured.contains("Settings → Services"))
  }

  private fun localized(base: Context, locale: Locale): Context {
    val cfg = Configuration(base.resources.configuration)
    cfg.setLocale(locale)
    return base.createConfigurationContext(cfg)
  }
}
