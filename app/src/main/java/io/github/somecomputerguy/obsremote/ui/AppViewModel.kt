package io.github.somecomputerguy.obsremote.ui

import android.app.Application
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.somecomputerguy.obsremote.ConnectionManager
import io.github.somecomputerguy.obsremote.R
import io.github.somecomputerguy.obsremote.obs.ConnectionState
import io.github.somecomputerguy.obsremote.obs.ObsRequestException
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

sealed interface UiScreen { data object Setup : UiScreen; data object Main : UiScreen }

internal fun isPasswordAuthError(message: String): Boolean =
    message == "Wrong password" || message == "Password required"

internal fun previewRequestWidth(px: Int, fallback: Int): Int = if (px <= 0) fallback else px.coerceAtMost(960)

internal fun screenshotSampleSize(srcWidth: Int, srcHeight: Int, requestedWidth: Int): Int {
    if (requestedWidth <= 0 || srcWidth <= 0 || srcHeight <= 0) return 0
    if (srcWidth > 16_384 || srcHeight > 16_384 || srcWidth.toLong() * srcHeight.toLong() > 64_000_000L) return 0
    var sample = 1
    while (srcWidth / (sample * 2) >= requestedWidth) sample *= 2
    return sample
}

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val manager: ConnectionManager = ConnectionManager.get(application)
    private val saved0 = manager.savedSettings.value
    private val draft0 = manager.draft.value
    private val conn0 = manager.connection.value
    private val target0 = draft0 ?: saved0
    private val failedAuthMessage = (conn0 as? ConnectionState.Failed)?.takeIf { it.authFailed }?.message
    private val _screen = MutableStateFlow(
        if (target0 == null || target0.passwordUnreadable || failedAuthMessage != null) UiScreen.Setup else UiScreen.Main,
    )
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
    private val _setupAddress = MutableStateFlow(target0?.url ?: "")
    private val _setupPassword = MutableStateFlow(target0?.password ?: "")
    val setupAddress: StateFlow<String> = _setupAddress.asStateFlow()
    val setupPassword: StateFlow<String> = _setupPassword.asStateFlow()
    private val _previewStale = MutableStateFlow(false)
    val previewStale: StateFlow<Boolean> = _previewStale.asStateFlow()
    private val _authError = MutableStateFlow<String?>(
        when {
            failedAuthMessage != null && isPasswordAuthError(failedAuthMessage) -> failedAuthMessage
            draft0 == null && saved0?.passwordUnreadable == true -> string(R.string.password_unreadable)
            else -> null
        },
    )
    val authError: StateFlow<String?> = _authError.asStateFlow()
    private val _formError = MutableStateFlow<String?>(
        if (failedAuthMessage != null && !isPasswordAuthError(failedAuthMessage)) failedAuthMessage else null,
    )
    val formError: StateFlow<String?> = _formError.asStateFlow()
    private val _snackbar = Channel<String>(Channel.BUFFERED)
    val snackbarEvents: Flow<String> = _snackbar.receiveAsFlow()
    private val foreground = MutableStateFlow(false)
    private var previewWidthPx = 640
    private var previewJob: Job? = null
    private var screenDecided = manager.settingsLoaded.value
    private var lastProgramScene: String? = null

    init {
        viewModelScope.launch {
            manager.settingsLoaded.collect { loaded ->
                if (!loaded || screenDecided) return@collect
                screenDecided = true
                seedSetupForm()
                if (initialScreen() == UiScreen.Main) _screen.value = UiScreen.Main
                if (manager.draft.value == null && manager.savedSettings.value?.passwordUnreadable == true) _authError.value = string(R.string.password_unreadable)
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
                        if (conn.authFailed) {
                            setAuthFailure(conn.message)
                            _screen.value = UiScreen.Setup
                            previewJob?.cancel()
                        } else {
                            previewJob?.cancel()
                        }
                    }
                    is ConnectionState.Disconnected -> {
                        _preview.value = null
                        previewJob?.cancel()
                    }
                    is ConnectionState.Connecting -> _preview.value = null
                }
            }
        }
        viewModelScope.launch {
            manager.scenes.collect {
                if (it.programScene != lastProgramScene) {
                    lastProgramScene = it.programScene
                    _preview.value = null
                }
                if (it.programScene != null) startPreviewLoop()
            }
        }
        viewModelScope.launch {
            manager.events.collect { _snackbar.send(it) }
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
            _authError.value = message; _formError.value = null
        } else {
            _formError.value = message; _authError.value = null
        }
    }

    private fun seedSetupForm() {
        val s = manager.draft.value ?: manager.savedSettings.value
        _setupAddress.value = s?.url ?: ""
        _setupPassword.value = s?.password ?: ""
    }

    fun setSetupAddress(value: String) { _setupAddress.value = value; clearAuthError() }

    fun setSetupPassword(value: String) { _setupPassword.value = value; clearAuthError() }

    fun onStart() {
        foreground.value = true
        if (!manager.settingsLoaded.value) return
        val target = manager.draft.value ?: manager.savedSettings.value
        if (target == null) {
            _screen.value = UiScreen.Setup
            return
        }
        if (_screen.value == UiScreen.Main) {
            if (target.passwordUnreadable) {
                _screen.value = UiScreen.Setup
                _authError.value = string(R.string.password_unreadable); _formError.value = null
            } else if (manager.connection.value is ConnectionState.Connected) {
                manager.refresh()
            } else {
                manager.ensureConnected()
            }
        }
        startPreviewLoop()
    }

    fun onStop() {
        foreground.value = false
        _preview.value = null
        previewJob?.cancel(); previewJob = null
    }

    fun connectFromSetup(url: String, password: String) {
        _authError.value = null; _formError.value = null
        _preview.value = null
        _screen.value = UiScreen.Main
        manager.connectFromSetup(url, password)
        startPreviewLoop()
    }

    fun openSettings() {
        _preview.value = null; _previewStale.value = false
        _screen.value = UiScreen.Setup
    }

    fun disconnect() {
        manager.disconnectByUser()
    }

    fun cancelSetup() {
        manager.cancelDraft()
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
        val conn = manager.connection.value
        if (conn is ConnectionState.Failed && conn.authFailed) {
            setAuthFailure(conn.message)
            _screen.value = UiScreen.Setup
            return
        }
        _authError.value = null; _formError.value = null
        _screen.value = UiScreen.Main
        startPreviewLoop()
    }

    fun forget() {
        _authError.value = null; _formError.value = null
        _preview.value = null
        previewJob?.cancel()
        manager.forget()
        seedSetupForm()
        _screen.value = UiScreen.Setup
    }

    fun retry() {
        manager.manualRetry()
    }

    fun clearAuthError() { _authError.value = null; _formError.value = null }

    fun reportPreviewWidth(px: Int) {
        previewWidthPx = previewRequestWidth(px, previewWidthPx)
    }

    fun setProgramScene(name: String) {
        viewModelScope.launch {
            try {
                manager.setProgramScene(name)
            } catch (e: CancellationException) { throw e
            } catch (e: ObsRequestException) { _snackbar.trySend(e.message ?: string(R.string.obs_rejected))
            } catch (e: IllegalStateException) { _snackbar.trySend(e.message ?: string(R.string.not_connected))
            } catch (e: Exception) { _snackbar.trySend(e.message ?: string(R.string.scene_switch_failed)) }
        }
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
        if (previewJob?.isActive == true || !previewActive()) return
        lateinit var loopJob: Job
        loopJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            var backoffMs = 100L
            var lastGoodAt = System.nanoTime()
            try {
                while (isActive && previewJob === loopJob && previewActive()) {
                    val scene = manager.scenes.value.programScene ?: break
                    val bytes = try {
                        manager.screenshot(scene, previewWidthPx)
                    } catch (e: CancellationException) { throw e
                    } catch (e: Exception) { null }
                    val bitmap = if (bytes == null) null else withContext(Dispatchers.Default) {
                        decodeBounded(bytes, previewWidthPx)
                    }
                    val current = previewJob === loopJob
                    if (bitmap != null) {
                        if (current && previewActive() && manager.scenes.value.programScene == scene) _preview.value = bitmap
                        if (current) { backoffMs = 100L; lastGoodAt = System.nanoTime(); _previewStale.value = false }
                    } else if (current && (System.nanoTime() - lastGoodAt) / 1_000_000 >= 3_000L) {
                        _previewStale.value = true
                    }
                    delay(backoffMs)
                    if (bitmap == null && current) backoffMs = (backoffMs * 2).coerceAtMost(2_000L)
                }
            } finally { if (previewJob === loopJob) previewJob = null }
        }
        previewJob = loopJob; loopJob.start()
    }
}
