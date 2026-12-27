package dev.pampa.pampanotes.ui.common

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/** Da' un file a un'altra app, scelta dalla persona. */
fun shareWithSystem(context: Context, file: File, mime: String): Boolean {
  val uri = runCatching { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file) }
    .getOrNull() ?: return false
  val intent = Intent(Intent.ACTION_SEND).setType(mime)
    .putExtra(Intent.EXTRA_STREAM, uri)
    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
  return runCatching { context.startActivity(Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
}
