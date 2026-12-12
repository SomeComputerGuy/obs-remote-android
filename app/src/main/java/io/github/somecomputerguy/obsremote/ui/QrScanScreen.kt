package io.github.somecomputerguy.obsremote.ui
import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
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
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import io.github.somecomputerguy.obsremote.R
import io.github.somecomputerguy.obsremote.data.*
import kotlinx.coroutines.*
import java.util.concurrent.*
import java.util.concurrent.atomic.*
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
    val stopped = remember { AtomicBoolean(false) }
    val geometryFailures = remember { AtomicInteger(0) }
    val scanSession = remember { AtomicInteger(0) }
    val bindGeneration = remember { AtomicInteger(0) }
    val decodeGeneration = remember { AtomicInteger(0) }
    val cameraObserver = remember { mutableStateOf<Observer<CameraState>?>(null) }
    val cameraState = remember { mutableStateOf<LiveData<CameraState>?>(null) }
    var providerFailed by remember { mutableStateOf(false) }
    var providerAttempt by remember { mutableIntStateOf(0) }
    var notObs by remember { mutableStateOf(false) }
    val previewView = remember(context) { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    val preview = remember(previewView) { Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) } }
    val analysis = remember(executor) {
        val reader = QRCodeReader()
        val hints = mapOf<DecodeHintType, Any>(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true)
        ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build()).build().also { useCase ->
                useCase.setAnalyzer(executor) { image ->
                    fun escalateDecodeFailure() {
                        if (shouldEscalateDecodeFailure(geometryFailures.incrementAndGet(), closed.get())) {
                            val s = scanSession.get(); val g = decodeGeneration.get()
                            main.execute {
                                if (shouldReportGeometryFailure(geometryFailures.get(), closed.get(), stopped.get(), scanSession.get() == s, decodeGeneration.get() == g) && handled.compareAndSet(false, true)) { closed.set(true); provider.value?.unbindAll(); onError(false) }
                            }
                        }
                    }
                    try {
                        val skipped = handled.get() || closed.get() || stopped.get()
                        val text = if (skipped) null else decodeQr(image, reader, hints)
                        if (!skipped) { decodeGeneration.incrementAndGet(); geometryFailures.set(0) }
                        val parsed = text?.let { ObsConnectUri.parse(it) }
                        if (text != null && parsed == null && !notObsShown.get()) main.execute {
                            if (!closed.get() && !stopped.get()) { notObsShown.set(true); notObs = true }
                        }
                        if (parsed != null && !closed.get() && handled.compareAndSet(false, true)) main.execute {
                            if (!closed.get() && !stopped.get()) { provider.value?.unbindAll(); onResult(parsed) } else if (!closed.get()) handled.set(false)
                        }
                    } catch (e: FrameGeometryException) {
                        escalateDecodeFailure()
                    } catch (e: Exception) { Log.w("QrScanScreen", "frame decode failed", e); escalateDecodeFailure()
                    } catch (e: OutOfMemoryError) { Log.w("QrScanScreen", "frame decode failed", e); escalateDecodeFailure() } finally { image.close() }
                }
            }
    }
    fun bindCamera() {
        if (closed.get() || handled.get() || executor.isShutdown) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) { if (handled.compareAndSet(false, true)) { closed.set(true); onError(true) }; return }
        val p = provider.value ?: return
        val gen = bindGeneration.incrementAndGet()
        cameraObserver.value?.let { cameraState.value?.removeObserver(it) }
        cameraObserver.value = null; cameraState.value = null
        try {
            p.unbindAll()
            val cam = p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            val observer = Observer<CameraState> { state ->
                if (state.error != null && bindGeneration.get() == gen && !closed.get() && !stopped.get() && handled.compareAndSet(false, true)) { closed.set(true); p.unbindAll(); onError(false) }
            }
            cameraObserver.value = observer; cameraState.value = cam.cameraInfo.cameraState
            cam.cameraInfo.cameraState.observe(owner, observer)
        }
        catch (e: Exception) {
            Log.w("QrScanScreen", "camera bind failed", e)
            if (bindGeneration.get() == gen) {
                cameraObserver.value?.let { cameraState.value?.removeObserver(it) }
                cameraObserver.value = null; cameraState.value = null
                try { p.unbindAll() } catch (unbindError: Exception) { Log.w("QrScanScreen", "camera unbind failed", unbindError) }
            }
            if (handled.compareAndSet(false, true)) { closed.set(true); onError(false) }
        }
    }
    DisposableEffect(executor) { onDispose { closed.set(true); cameraObserver.value?.let { cameraState.value?.removeObserver(it) }; provider.value?.unbindAll(); executor.shutdown() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { stopped.set(true); geometryFailures.set(0); provider.value?.unbindAll() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { stopped.set(false); geometryFailures.set(0); scanSession.incrementAndGet(); if (!closed.get() && !handled.get() && !executor.isShutdown && provider.value != null) bindCamera() else if (!closed.get() && providerFailed) providerAttempt++ }
    LaunchedEffect(providerAttempt) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) { if (!closed.get() && handled.compareAndSet(false, true)) { closed.set(true); onError(true) }; return@LaunchedEffect }
        val p = try {
            withTimeoutOrNull(5_000) {
                val future = ProcessCameraProvider.getInstance(context)
                suspendCancellableCoroutine<ProcessCameraProvider> { cont ->
                    future.addListener({ if (cont.isActive) try { cont.resume(future.get()) } catch (e: Exception) { if (cont.isActive) cont.resumeWithException(e) } }, main) }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { if (isActive) null else throw e
        } catch (e: Exception) { null }
        if (p == null) { if (!closed.get()) providerFailed = true; return@LaunchedEffect }
        providerFailed = false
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
            if (providerFailed) {
                Text(stringResource(R.string.camera_unavailable), color = Color.White, modifier = Modifier.padding(top = 12.dp).background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 8.dp))
                Button(onClick = { providerFailed = false; providerAttempt++ }, modifier = Modifier.padding(top = 12.dp).heightIn(min = 48.dp)) { Text(stringResource(R.string.retry)) }
            }
        }
        Button(onClick = { closed.set(true); provider.value?.unbindAll(); onClose() }, modifier = Modifier.align(Alignment.BottomCenter).systemBarsPadding().padding(24.dp).heightIn(min = 48.dp)) { Text(stringResource(R.string.cancel)) }
    }
}
internal class FrameGeometryException : Exception()
internal const val GEOMETRY_FAILURE_LIMIT = 30
internal fun shouldReportGeometryFailure(failures: Int, closed: Boolean, stopped: Boolean, sessionCurrent: Boolean, generationCurrent: Boolean): Boolean =
    failures >= GEOMETRY_FAILURE_LIMIT && !closed && !stopped && sessionCurrent && generationCurrent
internal fun shouldEscalateDecodeFailure(failures: Int, closed: Boolean): Boolean =
    failures >= GEOMETRY_FAILURE_LIMIT && !closed
private fun decodeQr(image: ImageProxy, reader: QRCodeReader, hints: Map<DecodeHintType, Any>): String? {
    val plane = image.planes.firstOrNull() ?: throw FrameGeometryException()
    val crop = image.cropRect ?: throw FrameGeometryException()
    if (plane.pixelStride != 1) throw FrameGeometryException()
    val buffer = plane.buffer.duplicate().also { it.rewind() }
    val data = ByteArray(buffer.remaining()).also { buffer.get(it) }
    val source = qrLuminanceSource(data, plane.rowStride, crop.left, crop.top, crop.width(), crop.height(), image.imageInfo.rotationDegrees)
    return decodeQrBitmap(BinaryBitmap(HybridBinarizer(source)), reader, hints)
}
internal fun decodeQrBitmap(bitmap: BinaryBitmap, reader: Reader, hints: Map<DecodeHintType, Any>): String? = try { reader.decode(bitmap, hints).text } catch (e: ReaderException) { null }
internal fun qrLuminanceSource(data: ByteArray, rowStride: Int, left: Int, top: Int, width: Int, height: Int, rotationDegrees: Int): PlanarYUVLuminanceSource {
    val right = left.toLong() + width.toLong()
    val bottom = top.toLong() + height.toLong()
    if (rowStride <= 0 || left < 0 || top < 0 || width <= 0 || height <= 0 || right > rowStride || width.toLong() * height.toLong() > Int.MAX_VALUE || (bottom - 1) * rowStride.toLong() + right > data.size.toLong()) throw FrameGeometryException()
    val dataHeight = maxOf(bottom.toInt(), data.size / rowStride)
    val tight = PlanarYUVLuminanceSource(data, rowStride, dataHeight, left, top, width, height, false).matrix
    var m = tight; var w = width; var h = height
    val turns = (((rotationDegrees % 360) + 360) % 360) / 90
    repeat(turns) { m = rotate90(m, w, h); val t = w; w = h; h = t }
    return PlanarYUVLuminanceSource(m, w, h, 0, 0, w, h, false)
}
internal fun rotate90(m: ByteArray, w: Int, h: Int): ByteArray {
    val out = ByteArray(m.size)
    for (y in 0 until h) for (x in 0 until w) out[x * h + (h - 1 - y)] = m[y * w + x]
    return out
}
