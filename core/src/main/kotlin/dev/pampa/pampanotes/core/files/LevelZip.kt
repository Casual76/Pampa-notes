package dev.pampa.pampanotes.core.files

import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipOutputStream

/**
 * Uno ZIP in cui si puo' cambiare compressione fra una voce e l'altra.
 *
 * Quello di serie la cambia al compressore che sta gia' lavorando, e su Android 11 da li' in poi escono dati che nessuno sa rileggere, senza un errore: un backup intero
 * scritto per niente (provato il 26/12, sedici file su sedici). Qui il compressore di prima se ne va e ne nasce uno nuovo, col suo livello dal primo byte.
 */
internal class LevelZip(out: OutputStream) : ZipOutputStream(out) {
  /** Fra una voce e l'altra, mai dentro. */
  override fun setLevel(level: Int) {
    val before = def
    def = Deflater(level, true)
    before.end()
  }
}
