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

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val manager: ConnectionManager = ConnectionManager.get(application)
    private val initialSettings = manager.initialSettings
    private val unreadableInitial = initialSettings?.passwordUnreadable == true
    private val _screen = MutableStateFlow(
        if (initialSettings == null || unreadableInitial) UiScreen.Setup else UiScreen.Main,
    )
    val screen: StateFlow<UiScreen> = _screen.asStateFlow()
    val savedSettings = manager.savedSettings
    val draft = manager.draft
    val connection = manager.connection
    val scenes = manager.scenes
    val shouldBeConnected = manager.shouldBeConnected
    private val _preview = MutableStateFlow<ImageBitmap?>(null)
    val preview: StateFlow<ImageBitmap?> = _preview.asStateFlow()
    private val _setupAddress = MutableStateFlow(initialSettings?.url ?: "")
    private val _setupPassword = MutableStateFlow(initialSettings?.password ?: "")
    val setupAddress: StateFlow<String> = _setupAddress.asStateFlow()
    val setupPassword: StateFlow<String> = _setupPassword.asStateFlow()
    private val _previewStale = MutableStateFlow(false)
    val previewStale: StateFlow<Boolean> = _previewStale.asStateFlow()
    private val _authError = MutableStateFlow<String?>(
        if (unreadableInitial) string(R.string.password_unreadable) else null,
    )
    val authError: StateFlow<String?> = _authError.asStateFlow()
    private val _snackbar = Channel<String>(Channel.BUFFERED)
    val snackbarEvents: Flow<String> = _snackbar.receiveAsFlow()
    private val foreground = MutableStateFlow(false)
    private var previewWidthPx = 640
    private var previewJob: Job? = null
    private var lastProgramScene: String? = null

    init {
        viewModelScope.launch {
            manager.connection.collect { conn ->
                when (conn) {
                    is ConnectionState.Connected -> startPreviewLoop()
                    is ConnectionState.Failed -> {
                        _preview.value = null
                        if (conn.authFailed) {
                            _authError.value = conn.message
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

    private fun seedSetupForm() {
        val s = manager.draft.value ?: manager.savedSettings.value
        _setupAddress.value = s?.url ?: ""
        _setupPassword.value = s?.password ?: ""
    }

    fun setSetupAddress(value: String) { _setupAddress.value = value }

    fun setSetupPassword(value: String) { _setupPassword.value = value }

    fun onStart() {
        foreground.value = true
        val target = manager.draft.value ?: manager.savedSettings.value
        if (target == null) {
            _screen.value = UiScreen.Setup
            return
        }
        if (_screen.value == UiScreen.Main) {
            if (target.passwordUnreadable) {
                _screen.value = UiScreen.Setup
                _authError.value = string(R.string.password_unreadable)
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
        _authError.value = null
        _preview.value = null
        _screen.value = UiScreen.Main
        manager.connectFromSetup(url, password)
        startPreviewLoop()
    }

    fun openSettings() { _screen.value = UiScreen.Setup }

    fun cancelSetup() {
        _authError.value = null
        manager.cancelDraft()
        val target = manager.savedSettings.value
        if (target == null) {
            _screen.value = UiScreen.Setup
            return
        }
        if (target.passwordUnreadable) {
            _screen.value = UiScreen.Setup
            _authError.value = string(R.string.password_unreadable)
            return
        }
        _screen.value = UiScreen.Main
        startPreviewLoop()
    }

    fun forget() {
        _authError.value = null
        _preview.value = null
        previewJob?.cancel()
        manager.forget()
        seedSetupForm()
        _screen.value = UiScreen.Setup
    }

    fun retry() {
        manager.manualRetry()
    }

    fun clearAuthError() { _authError.value = null }

    fun reportPreviewWidth(px: Int) {
        val width = px.coerceIn(1, 960)
        if (width != previewWidthPx) previewWidthPx = width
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

    private fun startPreviewLoop() {
        if (previewJob?.isActive == true || !previewActive()) return
        val job = viewModelScope.launch {
            var backoffMs = 100L
            var lastGoodAt = System.nanoTime()
            try {
                while (isActive && previewActive()) {
                    val scene = manager.scenes.value.programScene ?: break
                    val bytes = try {
                        manager.screenshot(scene, previewWidthPx)
                    } catch (e: CancellationException) { throw e
                    } catch (e: Exception) { null }
                    val bitmap = if (bytes == null) null else withContext(Dispatchers.Default) {
                        try { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                        } catch (e: Exception) { null }
                    }
                    if (bitmap != null) {
                        if (previewActive() && manager.scenes.value.programScene == scene) _preview.value = bitmap
                        backoffMs = 100L
                        lastGoodAt = System.nanoTime()
                        _previewStale.value = false
                    } else if ((System.nanoTime() - lastGoodAt) / 1_000_000 >= 3_000L) {
                        _previewStale.value = true
                    }
                    delay(backoffMs)
                    if (bitmap == null) backoffMs = (backoffMs * 2).coerceAtMost(2_000L)
                }
            } finally { if (previewJob == currentCoroutineContext()[Job] ) previewJob = null }
        }
        previewJob = job
    }
}
