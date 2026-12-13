package xyz.electuary.garner

import android.Manifest
import android.content.pm.PackageManager
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.material3.Text
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors

/** Reads one QR code with the camera. It all happens on the phone. */
@Composable
fun Scanner(onBack: () -> Unit, onFound: (String) -> Unit) = Page("Scan a code", onBack) {
    val context = LocalContext.current
    var allowed by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.CAMERA) }
    var broken by remember { mutableStateOf(false) }
    if (broken) {
        Text("The camera can’t be used right now. Go back and paste instead.", color = Palette.soft)
    } else if (allowed) {
        Camera(onFound) { broken = true }
        Text("Point the camera at a QR code.", color = Palette.soft)
    } else {
        Text("The app needs your permission to use the camera. You can also go back and paste instead.", color = Palette.soft)
        Action("Allow the camera", look = Look.LINE) { ask.launch(Manifest.permission.CAMERA) }
    }
}

@Composable
private fun Camera(onFound: (String) -> Unit, onBroken: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val found by rememberUpdatedState(onFound)
    val view = remember { PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    DisposableEffect(owner) {
        val main = ContextCompat.getMainExecutor(context)
        val worker = Executors.newSingleThreadExecutor()
        val future = ProcessCameraProvider.getInstance(context)
        var open = true
        future.addListener({
            if (!open) return@addListener
            val preview = Preview.Builder().build().apply { surfaceProvider = view.surfaceProvider }
            val sharp = ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(sharp).build())
                .build()
            val reader = MultiFormatReader().apply {
                setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)))
            }
            analysis.setAnalyzer(worker) { image ->
                image.use { read(reader, it) }?.let { text ->
                    main.execute {
                        if (open) {
                            open = false
                            found(text)
                        }
                    }
                }
            }
            try {
                future.get().bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            } catch (e: Exception) {
                onBroken()  // there's no camera on the back, or it won't start
            }
        }, main)
        onDispose {
            open = false
            if (future.isDone) try { future.get().unbindAll() } catch (_: Exception) {}
            worker.shutdown()
        }
    }
    AndroidView({ view }, Modifier.fillMaxWidth().aspectRatio(1f).clipToBounds().border(2.dp, Palette.ink))
}

private fun read(reader: MultiFormatReader, image: ImageProxy): String? {
    // The first plane is the brightness, which is all a QR code needs.
    val plane = image.planes[0]
    val bytes = ByteArray(plane.buffer.remaining()).also { plane.buffer.get(it) }
    val source = PlanarYUVLuminanceSource(bytes, plane.rowStride, bytes.size / plane.rowStride, 0, 0, minOf(image.width, plane.rowStride), bytes.size / plane.rowStride, false)
    // Dark screens show light codes on dark, so try both.
    for (attempt in listOf(source, source.invert())) {
        try {
            return reader.decodeWithState(BinaryBitmap(HybridBinarizer(attempt))).text
        } catch (e: ReaderException) {
            continue
        } finally {
            reader.reset()
        }
    }
    return null
}
