package dev.pampa.pampanotes.quaderno.media

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.antigravity.fluidengine.scan.FluidScanCamera
import dev.antigravity.fluidengine.scan.FluidScanCameraProblem
import dev.antigravity.fluidengine.ui.fluid.FluidBackHandler
import dev.antigravity.fluidengine.ui.fluid.FluidBarAction
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidMetrics
import dev.antigravity.fluidengine.ui.fluid.FluidSpinner
import dev.antigravity.fluidengine.ui.fluid.fluidPressable
import dev.antigravity.fluidengine.ui.fluid.icons.Close
import dev.antigravity.fluidengine.ui.fluid.icons.FlashlightOff
import dev.antigravity.fluidengine.ui.fluid.icons.FlashlightOn
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.pampa.pampanotes.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * A picture for the open note: frame, touch, and it is on the sheet. It stays inside the window on purpose. Another camera
 * app would put this one behind, and there a protected note closes (D54) and Android can end the process.
 */
@Composable
internal fun QuadernoCamera(
  camera: FluidScanCamera,
  busy: Boolean,
  onCancel: () -> Unit,
  /** Whoever receives the picture has it from there on, and recycles it. */
  onPhoto: (Bitmap) -> Unit,
) {
  val scope = rememberCoroutineScope()
  var taking by remember { mutableStateOf(false) }
  var failed by remember { mutableStateOf(false) }
  val title = stringResource(R.string.qlottobx_take_photo)
  val shutter = stringResource(R.string.qlottobx_shutter)
  val working = taking || busy
  FluidBackHandler(enabled = true) { if (!working) onCancel() }

  fun take() {
    // Read now: two touches can come before anything is drawn again.
    if (taking || busy || !camera.ready) return
    taking = true
    failed = false
    scope.launch {
      try {
        onPhoto(camera.capture())
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        failed = true
      } catch (_: OutOfMemoryError) {
        // Turning a large picture takes twice its room. The lesson goes on, and the next one can go.
        failed = true
      } finally { taking = false }
    }
  }

  // The camera learns the shape of its scene from its first frame.
  LaunchedEffect(camera) { camera.analyze {} }
  // Whatever is under it does not feel the fingers.
  Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {
    awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
  }.semantics { paneTitle = title }) {
    // All of the picture and nothing more: what is seen is what enters the note.
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
      camera.Preview(Modifier.aspectRatio(camera.aspect))
    }
    camera.problem?.let { CameraProblem(it, camera, Modifier.align(Alignment.Center)) }
    Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().safeDrawingPadding().padding(FluidMetrics.GlassSpacing),
      horizontalArrangement = Arrangement.SpaceBetween) {
      FluidBarAction(FluidIcons.Close, stringResource(R.string.qn_close), onCancel, enabled = !working, tint = Color.White)
      if (camera.hasTorch) FluidBarAction(if (camera.torch) FluidIcons.FlashlightOn else FluidIcons.FlashlightOff,
        stringResource(R.string.qlottobx_light), { camera.torch = !camera.torch }, Modifier.semantics { selected = camera.torch }, tint = Color.White)
    }
    if (camera.problem == null) Column(Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(24.dp),
      horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing)) {
      if (failed) Text(stringResource(R.string.qn_photo_failed), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = Color.White, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
      Box(Modifier.size(80.dp), contentAlignment = Alignment.Center) {
        if (working) FluidSpinner() else {
          val enabled = camera.ready
          Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .45f), CircleShape).padding(6.dp).clip(CircleShape)
            .background(Color.White.copy(alpha = if (enabled) 1f else .45f))
            .fluidPressable(onClick = ::take, enabled = enabled, role = Role.Button, focusShape = CircleShape)
            .semantics { contentDescription = shutter })
        }
      }
    }
  }
}

@Composable
private fun CameraProblem(problem: FluidScanCameraProblem, camera: FluidScanCamera, modifier: Modifier) {
  val context = LocalContext.current
  val activity = LocalActivity.current
  var refused by rememberSaveable { mutableStateOf(false) }
  val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    // Android no longer asks after the second no: only its settings can change it.
    refused = !granted && activity != null && !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA)
    camera.permissionChanged()
  }
  LifecycleResumeEffect(camera) {
    camera.permissionChanged()
    onPauseOrDispose {}
  }
  Column(modifier.verticalScroll(rememberScrollState()).padding(32.dp).widthIn(max = 360.dp), horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(16.dp)) {
    val permission = problem == FluidScanCameraProblem.Permission
    Text(stringResource(if (permission) R.string.qlottobx_why else R.string.qlottobx_none), color = Color.White,
      textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
    if (permission) FluidButton(stringResource(if (refused) R.string.qlottobx_settings else R.string.qlottobx_allow), {
      if (!refused) ask.launch(Manifest.permission.CAMERA)
      else try {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
      } catch (_: ActivityNotFoundException) {
        // Nowhere to go: the words above still say what is missing.
      }
    }, fillWidth = true)
  }
}
