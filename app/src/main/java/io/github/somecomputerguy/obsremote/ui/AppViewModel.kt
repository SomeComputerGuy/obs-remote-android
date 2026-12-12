package io.github.somecomputerguy.obsremote.ui

import android.app.Application
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.somecomputerguy.obsremote.ConnectionManager
import io.github.somecomputerguy.obsremote.savedCredentialsFailed
import io.github.somecomputerguy.obsremote.R
import io.github.somecomputerguy.obsremote.obs.ConnectionState
import io.github.somecomputerguy.obsremote.obs.ObsRequestException
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

sealed interface UiScreen { data object Setup : UiScreen; data object Main : UiScreen }

internal fun isPasswordAuthError(message: String): Boolean =
    message == "Wrong password" || message == "Password required"

internal fun seedPassword(conn: ConnectionState, password: String): String =
    if ((conn as? ConnectionState.Failed)?.let { it.authFailed && isPasswordAuthError(it.message) } == true) "" else password

internal fun shouldApplyFailureToSetup(screen: UiScreen, setupEdited: Boolean): Boolean =
    screen != UiScreen.Setup || !setupEdited

internal fun previewRequestWidth(px: Int, fallback: Int): Int = if (px <= 0) fallback else px.coerceAtMost(960)

internal fun mayAutoEnsureOnStart(enteredForegroundOnce: Boolean, wasStopped: Boolean): Boolean =
    !enteredForegroundOnce || wasStopped

internal fun screenshotSampleSize(srcWidth: Int, srcHeight: Int, requestedWidth: Int): Int {
    if (requestedWidth <= 0 || srcWidth <= 0 || srcHeight <= 0) return 0
    if (srcWidth > 16_384 || srcHeight > 16_384 || srcWidth.toLong() * srcHeight.toLong() > 64_000_000L) return 0
    var sample = 1
    while (srcWidth / (sample * 2) >= requestedWidth || sampledPixels(srcWidth, srcHeight, sample) > 4_000_000L) sample *= 2
    return sample
}

private fun sampledPixels(srcWidth: Int, srcHeight: Int, sample: Int): Long =
    ((srcWidth + sample - 1) / sample).toLong() * ((srcHeight + sample - 1) / sample)

internal fun cleanServerText(text: String): String = text.replace(Regex("[\\s\\p{C}]+"), " ").trim().take(200)

// Non-suspending enqueue: drops the oldest queued message when full so a producer never parks behind a stopped collector.
internal fun enqueueSnackbar(channel: Channel<String>, message: String) {
    if (channel.trySend(message).isSuccess) return
    channel.tryReceive()
    channel.trySend(message)
}

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val manager: ConnectionManager = ConnectionManager.get(application)
    // Placeholder only: MainActivity shows no screen until settingsLoaded, and the collector below decides on that first true.
    private val _screen = MutableStateFlow<UiScreen>(UiScreen.Setup)
    val screen: StateFlow<UiScreen> = _screen.asStateFlow()
    val savedSettings = manager.savedSettings
    val draft = manager.draft
    val connection = manager.connection
    val scenes = manager.scenes
    val scenesLoaded = manager.scenesLoaded
    val shouldBeConnected = manager.shouldBeConnected
    val settingsLoaded = manager.settingsLoaded
    private val _preview = MutableStateFlow<ImageBitmap?>(null)
    val preview: StateFlow<ImageBitmap?> = _preview.asStateFlow()
    private val _setupAddress = MutableStateFlow("")
    private val _setupPassword = MutableStateFlow("")
    val setupAddress: StateFlow<String> = _setupAddress.asStateFlow()
    val setupPassword: StateFlow<String> = _setupPassword.asStateFlow()
    private val _setupVisit = MutableStateFlow(0)
    val setupVisit: StateFlow<Int> = _setupVisit.asStateFlow()
    private val _previewStale = MutableStateFlow(false)
    val previewStale: StateFlow<Boolean> = _previewStale.asStateFlow()
    private val _authError = MutableStateFlow<String?>(null)
    val authError: StateFlow<String?> = _authError.asStateFlow()
    private val _formError = MutableStateFlow<String?>(null)
    val formError: StateFlow<String?> = _formError.asStateFlow()
    private val _snackbar = Channel<String>(Channel.BUFFERED)
    val snackbarEvents: Flow<String> = _snackbar.receiveAsFlow()
    private val foreground = MutableStateFlow(false)
    @Volatile private var previewWidthPx = 640
    private var previewJob: Job? = null
    private val sceneSwitches = Channel<String>(Channel.CONFLATED)
    private val previewDispatcher = Dispatchers.IO.limitedParallelism(1)
    private var screenDecided = false
    private var enteredForegroundOnce = false
    private var wasStopped = false
    private var lastProgramScene: String? = null
    private var setupEdited = false

    init {
        viewModelScope.launch {
            manager.settingsLoaded.collect { loaded ->
                if (!loaded || screenDecided) return@collect
                screenDecided = true
                seedSetupForm()
                val conn = manager.connection.value
                val failedAuth = (conn as? ConnectionState.Failed)?.takeIf { it.authFailed }?.message
                if (failedAuth != null && isPasswordAuthError(failedAuth)) _authError.value = failedAuth
                else if (manager.draft.value == null && manager.savedSettings.value?.passwordUnreadable == true) _authError.value = string(R.string.password_unreadable)
                if (failedAuth != null && !isPasswordAuthError(failedAuth)) _formError.value = cleanServerText(failedAuth)
                if (initialScreen() == UiScreen.Main) _screen.value = UiScreen.Main
                if (foreground.value) onStart()
            }
        }
        viewModelScope.launch {
            manager.connection.collect { conn ->
                when (conn) {
                    is ConnectionState.Connected -> {
                        _authError.value = null; _formError.value = null
                        startPreviewLoop()
                    }
                    is ConnectionState.Failed -> {
                        _preview.value = null
                        val applyToForm = shouldApplyFailureToSetup(_screen.value, setupEdited)
                        if (conn.authFailed) {
                            if (applyToForm) setAuthFailure(conn.message)
                            _screen.value = UiScreen.Setup
                            previewJob?.cancel()
                        } else {
                            if (applyToForm) _formError.value = cleanServerText(conn.message)
                            previewJob?.cancel()
                        }
                    }
                    is ConnectionState.Disconnected -> {
                        _preview.value = null
                        previewJob?.cancel()
                    }
                    is ConnectionState.Connecting -> { _preview.value = null; previewJob?.cancel() }
                }
            }
        }
        viewModelScope.launch {
            manager.scenes.collect {
                if (it.programScene != lastProgramScene) {
                    lastProgramScene = it.programScene
                }
                if (it.programScene != null) startPreviewLoop()
            }
        }
        viewModelScope.launch {
            manager.events.collect { enqueueSnackbar(_snackbar, it) }
        }
        // Single serial consumer: conflated channel keeps only the latest queued tap, and each
        // switch is awaited before the next is sent, so taps reach OBS in tap order.
        viewModelScope.launch {
            while (true) {
                val name = sceneSwitches.receive()
                try {
                    // ObsClient.request() does a blocking socket send before suspending; keep it off Main.
                    withContext(Dispatchers.IO) { manager.setProgramScene(name) }
                } catch (e: CancellationException) { throw e
                } catch (e: ObsRequestException) { enqueueSnackbar(_snackbar, cleanServerText(e.message ?: string(R.string.obs_rejected)))
                } catch (e: IllegalStateException) { enqueueSnackbar(_snackbar, cleanServerText(e.message ?: string(R.string.not_connected)))
                } catch (e: Exception) { enqueueSnackbar(_snackbar, cleanServerText(e.message ?: string(R.string.scene_switch_failed))) }
            }
        }
        viewModelScope.launch {
            var prev = _screen.value
            _screen.collect { scr ->
                if (scr == UiScreen.Setup && prev != UiScreen.Setup) seedSetupForm()
                prev = scr
            }
        }
    }

    private fun initialScreen(): UiScreen {
        val target = manager.draft.value ?: manager.savedSettings.value
        val conn = manager.connection.value
        return if (target == null || target.passwordUnreadable || (conn is ConnectionState.Failed && conn.authFailed)) UiScreen.Setup else UiScreen.Main
    }

    private fun setAuthFailure(message: String) {
        if (isPasswordAuthError(message)) {
            _authError.value = message; _formError.value = null; _setupPassword.value = ""
        } else {
            _formError.value = message; _authError.value = null
        }
    }

    private fun seedSetupForm() {
        setupEdited = false
        _setupVisit.value += 1
        val s = manager.draft.value ?: manager.savedSettings.value
        _setupAddress.value = s?.url ?: ""
        _setupPassword.value = seedPassword(manager.connection.value, s?.password ?: "")
    }

    fun setSetupAddress(value: String) { setupEdited = true; _setupAddress.value = value; _formError.value = null }

    fun setSetupPassword(value: String) { setupEdited = true; _setupPassword.value = value; clearAuthError(); _formError.value = null }

    private fun consumeAutoEnsure() { enteredForegroundOnce = true; wasStopped = false }

    fun onStart() {
        foreground.value = true
        if (!manager.settingsLoaded.value || !screenDecided) return
        val target = manager.draft.value ?: manager.savedSettings.value
        if (target == null) {
            consumeAutoEnsure()
            _screen.value = UiScreen.Setup
            return
        }
        if (_screen.value == UiScreen.Main) {
            if (target.passwordUnreadable) {
                _screen.value = UiScreen.Setup
                _authError.value = string(R.string.password_unreadable); _formError.value = null
            } else if (manager.connection.value is ConnectionState.Connected) {
                if (mayAutoEnsureOnStart(enteredForegroundOnce, wasStopped)) { consumeAutoEnsure(); manager.refresh() }
            } else if (mayAutoEnsureOnStart(enteredForegroundOnce, wasStopped)) {
                consumeAutoEnsure(); manager.ensureConnected()
            }
        }
        startPreviewLoop()
    }

    fun onStop() {
        foreground.value = false
        wasStopped = true
        _preview.value = null
        previewJob?.cancel()
    }

    // A service-start failure leaves the previous auth failure current while shouldBeConnected
    // stays true; that failure belongs to old credentials and must not block the scheduled retry.
    private fun hasStaleAuthFailure(): Boolean =
        manager.shouldBeConnected.value && (manager.connection.value as? ConnectionState.Failed)?.authFailed == true

    fun connectFromSetup(url: String, password: String) {
        _authError.value = null; _formError.value = null
        _preview.value = null; previewJob?.cancel(); consumeAutoEnsure()
        _screen.value = UiScreen.Main
        manager.connectFromSetup(url, password)
        if (hasStaleAuthFailure()) viewModelScope.launch(Dispatchers.Default) {
            if (hasStaleAuthFailure()) { manager.disconnectByUser(); manager.manualRetry() }
        }
        startPreviewLoop()
    }

    fun openSettings() {
        _preview.value = null; _previewStale.value = false; previewJob?.cancel()
        _screen.value = UiScreen.Setup
    }

    fun disconnect() {
        _formError.value = null
        viewModelScope.launch(Dispatchers.Default) { manager.disconnectByUser() }
    }

    fun cancelSetup() {
        // Snapshot before cancelDraft clears the draft, or a draft auth failure reads as a saved-server failure.
        val connBefore = manager.connection.value
        val savedFailed = savedCredentialsFailed(connBefore, manager.draft.value, manager.savedSettings.value)
        manager.cancelDraft()
        if (savedFailed) {
            (connBefore as? ConnectionState.Failed)?.message?.let { setAuthFailure(it) }
            _screen.value = UiScreen.Setup
            return
        }
        val target = manager.savedSettings.value
        if (target == null) {
            _authError.value = null; _formError.value = null
            _screen.value = UiScreen.Setup
            return
        }
        if (target.passwordUnreadable) {
            _screen.value = UiScreen.Setup
            _authError.value = string(R.string.password_unreadable); _formError.value = null
            return
        }
        _authError.value = null; _formError.value = null
        _screen.value = UiScreen.Main
        if (mayAutoEnsureOnStart(enteredForegroundOnce, wasStopped)) when (manager.connection.value) {
            is ConnectionState.Connected -> { consumeAutoEnsure(); manager.refresh() }
            is ConnectionState.Connecting -> consumeAutoEnsure()
            else -> { consumeAutoEnsure(); manager.ensureConnected() }
        }
        startPreviewLoop()
    }

    fun forget() {
        _authError.value = null; _formError.value = null
        _preview.value = null
        previewJob?.cancel()
        val job = manager.forget()
        seedSetupForm()
        _screen.value = UiScreen.Setup
        viewModelScope.launch {
            job.join()
            val target = manager.draft.value ?: manager.savedSettings.value
            if (target != null && _screen.value == UiScreen.Setup) {
                if (!setupEdited) seedSetupForm()
                if (target.passwordUnreadable && _setupPassword.value.isEmpty()) {
                    _authError.value = string(R.string.password_unreadable); _formError.value = null
                }
            }
        }
    }

    fun retry() {
        viewModelScope.launch(Dispatchers.Default) {
            if (hasStaleAuthFailure()) manager.disconnectByUser()
            manager.manualRetry()
        }
    }

    fun clearAuthError() { _authError.value = null }

    fun reportNotificationDenied() { enqueueSnackbar(_snackbar, string(R.string.notification_denied)) }

    fun reportPreviewWidth(px: Int) {
        previewWidthPx = previewRequestWidth(px, previewWidthPx)
    }

    fun setProgramScene(name: String) {
        sceneSwitches.trySend(name)
    }

    private fun string(resId: Int): String = getApplication<Application>().getString(resId)

    private fun previewActive(): Boolean =
        foreground.value && _screen.value == UiScreen.Main &&
            manager.connection.value is ConnectionState.Connected && manager.scenes.value.programScene != null

    private fun decodeBounded(bytes: ByteArray, requestedWidth: Int): ImageBitmap? {
        if (bytes.isEmpty() || bytes.size > 20_000_000) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds) }
        val sample = screenshotSampleSize(bounds.outWidth, bounds.outHeight, requestedWidth); if (sample == 0) return null
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
        } catch (e: OutOfMemoryError) { null
        } catch (e: Exception) { null }
    }

    private fun startPreviewLoop() {
        if (!previewActive()) return
        val old = previewJob
        if (old?.isActive == true) return
        lateinit var loopJob: Job
        loopJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            var backoffMs = 100L
            var lastGoodAt = System.nanoTime()
            var unavailableAnnounced = false
            try {
                // Bounded join: a predecessor parked in screenshot()'s blocking send cannot be
                // cancelled; waiting unbounded would strand this loop. Identity checks below
                // stop a stale predecessor publishing after this loop takes over.
                withTimeoutOrNull(500L) { old?.join() }
                while (isActive && previewJob === loopJob && previewActive()) {
                    val width = previewWidthPx
                    val frame = withContext(previewDispatcher) {
                        val scene = manager.scenes.value.programScene
                        val bytes = if (scene == null) null else try {
                            manager.screenshot(scene, width)
                        } catch (e: CancellationException) { throw e
                        } catch (e: Exception) { null }
                        scene to if (bytes == null) null else decodeBounded(bytes, width)
                    }
                    val scene = frame.first
                    val current = previewJob === loopJob
                    var published = false
                    val bmp = frame.second
                    if (bmp != null && current && previewActive() && manager.scenes.value.programScene == scene) {
                        _preview.value = bmp
                        published = true
                        backoffMs = 100L; lastGoodAt = System.nanoTime(); _previewStale.value = false; unavailableAnnounced = false
                    } else if (scene != null && current && (System.nanoTime() - lastGoodAt) / 1_000_000 >= 3_000L) {
                        _previewStale.value = true
                        if (_preview.value == null && !unavailableAnnounced) { enqueueSnackbar(_snackbar, string(R.string.no_preview)); unavailableAnnounced = true }
                    }
                    delay(backoffMs)
                    if (!published && current) backoffMs = (backoffMs * 2).coerceAtMost(2_000L)
                }
            } finally { if (previewJob === loopJob) { previewJob = null; if (previewActive()) startPreviewLoop() } }
        }
        _previewStale.value = false
        previewJob = loopJob; loopJob.start()
    }
}
