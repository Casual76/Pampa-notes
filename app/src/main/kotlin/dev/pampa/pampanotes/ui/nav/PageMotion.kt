package dev.pampa.pampanotes.ui.nav

import androidx.navigation.NavBackStackEntry
import dev.antigravity.fluidengine.ui.page.FluidPeerMove

/**
 * Cio' che resta del movimento di rotta dell'app dopo `FluidNavHost`: l'ordine delle schede e il
 * posto della pillola. Il resto — crescita dal tocco, scorrimento, il back che segue il dito — e'
 * dell'host delle pagine (vedi `ADOZIONE.md`, «Migrare alla 3.0»).
 */

/**
 * In che verso viaggia un cambio di scheda, letto dall'ordine in cui le schede sono dichiarate.
 *
 * Dedotto invece che registrato apposta: un verso salvato su una voce dovrebbe essere giusto sia
 * per l'andata sia per il ritorno che la disfa, e non c'e' un momento in cui si possano scrivere
 * entrambi. L'ordine delle schede lo sa gia', e lo sa in tutte e due le direzioni. Zero quando la
 * coppia non e' fatta di due schede: allora valgono le regole delle pagine.
 */
fun peerDirection(fromRoute: String?, toRoute: String?): Int {
  val fromIndex = Routes.topLevel.indexOf(fromRoute)
  val toIndex = Routes.topLevel.indexOf(toRoute)
  if (fromIndex < 0 || toIndex < 0 || fromIndex == toIndex) return 0
  return if (toIndex > fromIndex) 1 else -1
}

/** Le schede sono pari: l'host le scambia con il passo laterale, senza pagina e senza gesto. */
val PampaPeerMove = FluidPeerMove<NavBackStackEntry> { from, to ->
  peerDirection(from.destination.route, to.destination.route)
}

/** Una rotta che non e' una scheda: la pillola non c'e'. */
internal fun routeHidesTabBar(route: String?): Boolean = route != null && route !in Routes.topLevelSet

/** Una voce dello stack che non e' una scheda: la pillola non c'e' (usata con `FluidPageHostState.fractionToward`). */
internal fun Any?.hidesTabBar(): Boolean = routeHidesTabBar((this as? NavBackStackEntry)?.destination?.route)
