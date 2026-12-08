package dev.pampa.pampanotes.ui.nav

import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageMotionTest {

  @Test
  fun `le schede hanno un ordine, e il verso si legge da li'`() {
    assertEquals(1, peerDirection(Routes.HOME, Routes.FOLDERS))
    assertEquals(1, peerDirection(Routes.HOME, Routes.MORE))
    assertEquals(-1, peerDirection(Routes.MORE, Routes.RECORDINGS))
    assertEquals(-1, peerDirection(Routes.RECORDINGS, Routes.HOME))
  }

  @Test
  fun `una coppia che non e' di schede non e' un passo laterale`() {
    // la nota, le impostazioni, una cartella non sono schede: valgono le regole delle pagine
    assertEquals(0, peerDirection(Routes.HOME, Routes.NOTE))
    assertEquals(0, peerDirection(Routes.FOLDERS, Routes.FOLDER))
    assertEquals(0, peerDirection(Routes.SETTINGS, Routes.HOME))
    assertEquals(0, peerDirection(null, Routes.HOME))
    assertEquals(0, peerDirection(Routes.HOME, Routes.HOME))
  }

  @Test
  fun `hidesTabBar tiene visibile la pillola sulle schede e la nasconde sulle pagine di dettaglio`() {
    for (route in Routes.topLevel) {
      assertFalse("top-level $route deve mostrare la tab bar", entry(route).hidesTabBar())
    }
    for (route in listOf(Routes.NOTE, Routes.FOLDER, Routes.SESSION, Routes.EDITOR, Routes.SETTINGS, Routes.SEARCH, Routes.IMPORT)) {
      assertTrue("dettaglio $route deve nascondere la tab bar", entry(route).hidesTabBar())
    }
    assertFalse(null.hidesTabBar())
    assertFalse("non-entry".hidesTabBar())
    assertFalse(entry(null).hidesTabBar())
  }

  private fun entry(route: String?): NavBackStackEntry {
    val destination = mockk<NavDestination>()
    every { destination.route } returns route
    val backStackEntry = mockk<NavBackStackEntry>()
    every { backStackEntry.destination } returns destination
    return backStackEntry
  }
}
