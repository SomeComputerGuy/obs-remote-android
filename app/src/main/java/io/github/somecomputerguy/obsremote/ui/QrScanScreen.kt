package io.github.somecomputerguy.obsremote.ui
import android.Manifest
import android.content.pm.PackageManager
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import io.github.somecomputerguy.obsremote.R
import io.github.somecomputerguy.obsremote.data.*
import kotlinx.coroutines.*
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.*
@Composable
fun QrScanScreen(onResult: (ConnectionSettings) -> Unit, onClose: () -> Unit, onError: (Boolean) -> Unit = { onClose() }) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val main = remember(context) { ContextCompat.getMainExecutor(context) }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val provider = remember { mutableStateOf<ProcessCameraProvider?>(null) }
    val handled = remember { AtomicBoolean(false) }
    val closed = remember { AtomicBoolean(false) }
    val notObsShown = remember { AtomicBoolean(false) }
    var notObs by remember { mutableStateOf(false) }
    val previewView = remember(context) { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    val preview = remember(previewView) { Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) } }
    val analysis = remember(executor) {
        val reader = QRCodeReader()
        val hints = mapOf<DecodeHintType, Any>(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE))
        ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build()).build().also { useCase ->
                useCase.setAnalyzer(executor) { image ->
                    try {
                        val text = if (handled.get()) null else decodeQr(image, reader, hints)
                        val parsed = text?.let { ObsConnectUri.parse(it) }
                        if (text != null && parsed == null && !notObsShown.get()) main.execute {
                            if (!closed.get()) { notObsShown.set(true); notObs = true }
                        }
                        if (parsed != null && !closed.get() && handled.compareAndSet(false, true)) main.execute {
                            if (!closed.get()) { provider.value?.unbindAll(); onResult(parsed) }
                        }
                    } finally { image.close() }
                }
            }
    }
    fun bindCamera() {
        val p = provider.value ?: return
        try { p.unbindAll(); p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis) }
        catch (e: Exception) { onError(false) }
    }
    DisposableEffect(executor) { onDispose { closed.set(true); provider.value?.unbindAll(); executor.shutdown() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { provider.value?.unbindAll() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { if (provider.value != null) bindCamera() }
    LaunchedEffect(Unit) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) { onError(true); return@LaunchedEffect }
        val p = try {
            val future = ProcessCameraProvider.getInstance(context)
            suspendCancellableCoroutine<ProcessCameraProvider> { cont ->
                future.addListener({ try { cont.resume(future.get()) } catch (e: Exception) { if (cont.isActive) cont.resumeWithException(e) } }, main) }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Exception) { null }
        if (p == null) { onError(false); return@LaunchedEffect }
        provider.value = p
        if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) bindCamera()
    }
    LaunchedEffect(notObs) { if (notObs) { delay(2000); notObsShown.set(false); notObs = false } }
    BackHandler { closed.set(true); provider.value?.unbindAll(); onClose() }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
        Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().systemBarsPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.scan_qr_hint), color = Color.White, modifier = Modifier.background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 8.dp))
            if (notObs) Text(stringResource(R.string.not_obs_code), color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.padding(top = 12.dp).background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.9f), RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 8.dp))
        }
        Button(onClick = { closed.set(true); provider.value?.unbindAll(); onClose() }, modifier = Modifier.align(Alignment.BottomCenter).systemBarsPadding().padding(24.dp)) { Text(stringResource(R.string.cancel)) }
    }
}
private fun decodeQr(image: ImageProxy, reader: QRCodeReader, hints: Map<DecodeHintType, Any>): String? {
    return try {
        val plane = image.planes[0]
        val data = ByteArray(plane.buffer.remaining()).also { plane.buffer.get(it) }
        val source = PlanarYUVLuminanceSource(data, plane.rowStride, image.height, 0, 0, image.width, image.height, false)
        reader.decode(BinaryBitmap(HybridBinarizer(source)), hints).text
    } catch (e: Exception) { null }
}
