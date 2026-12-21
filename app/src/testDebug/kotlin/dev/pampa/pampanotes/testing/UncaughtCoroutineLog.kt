package dev.pampa.pampanotes.testing

import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineExceptionHandler

/**
 * Prove JVM · Coroutines call this for every exception which nobody caught, before the thread's handler. In a test the
 * diagnostics of the app then end the process, and by then the test output is already closed: without this file the
 * exception would be lost. Written only when `QUADERNO_UNCAUGHT_LOG` names a file.
 */
class UncaughtCoroutineLog : AbstractCoroutineContextElement(CoroutineExceptionHandler), CoroutineExceptionHandler {
  override fun handleException(context: CoroutineContext, exception: Throwable) {
    val path = System.getenv("QUADERNO_UNCAUGHT_LOG")?.takeIf { it.isNotBlank() } ?: return
    runCatching {
      val trace = StringWriter().also { exception.printStackTrace(PrintWriter(it)) }
      File(path).appendText("${System.currentTimeMillis()} ${Thread.currentThread().name} $context\n$trace\n")
    }
  }
}
