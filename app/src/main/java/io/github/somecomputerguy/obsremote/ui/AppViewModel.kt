package io.github.somecomputerguy.obsremote.ui

import android.app.Application
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.somecomputerguy.obsremote.R
import io.github.somecomputerguy.obsremote.data.ConnectionSettings
import io.github.somecomputerguy.obsremote.data.SettingsStore
import io.github.somecomputerguy.obsremote.obs.ConnectionState
import io.github.somecomputerguy.obsremote.obs.ObsClient
import io.github.somecomputerguy.obsremote.obs.ObsRequestException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

sealed interface UiScreen { data object Setup : UiScreen; data object Main : UiScreen }

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val store = SettingsStore(application)
    private val client = ObsClient(viewModelScope)
    private val initial = store.load()
    private val _screen = MutableStateFlow(if (initial != null) UiScreen.Main else UiScreen.Setup)
    val screen: StateFlow<UiScreen> = _screen.asStateFlow()
    private val _saved = MutableStateFlow(initial)
    val savedSettings: StateFlow<ConnectionSettings?> = _saved.asStateFlow()
    val connection: StateFlow<ConnectionState> = client.connection
    val scenes = client.scenes
    private val _preview = MutableStateFlow<ImageBitmap?>(null)
    val preview: StateFlow<ImageBitmap?> = _preview.asStateFlow()
    private val _authError = MutableStateFlow<String?>(null)
    val authError: StateFlow<String?> = _authError.asStateFlow()
    private val _shouldBeConnected = MutableStateFlow(false)
    val shouldBeConnected: StateFlow<Boolean> = _shouldBeConnected.asStateFlow()
    private val _snackbar = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbarEvents: SharedFlow<String> = _snackbar
    private val foreground = MutableStateFlow(false)
    private var previewWidthPx = 640
    private var previewJob: Job? = null
    private var retryJob: Job? = null
    private val _draft = MutableStateFlow<ConnectionSettings?>(null)
    val draft: StateFlow<ConnectionSettings?> = _draft.asStateFlow()
    private var storeJob: Job? = null

    init {
        viewModelScope.launch {
            client.connection.collect { conn ->
                when {
                    conn is ConnectionState.Connected -> {
                        retryJob?.cancel()
                        _draft.value?.let { settings ->
                            _draft.value = null; _saved.value = settings
                            storeIo { store.save(settings) }
                        }
                        startPreviewLoop()
                    }
                    conn is ConnectionState.Failed && conn.authFailed -> {
                        _preview.value = null; _shouldBeConnected.value = false
                        _authError.value = conn.message; _screen.value = UiScreen.Setup
                        previewJob?.cancel(); retryJob?.cancel()
                    }
                    conn is ConnectionState.Failed -> {
                        _preview.value = null; previewJob?.cancel(); startRetryLoop()
                    }
                    conn is ConnectionState.Disconnected -> {
                        _preview.value = null; previewJob?.cancel()
                        if (_shouldBeConnected.value) startRetryLoop()
                    }
                    else -> _preview.value = null
                }
            }
        }
        viewModelScope.launch { client.scenes.collect { if (it.programScene != null) startPreviewLoop() } }
    }

    fun onStart() {
        if (foreground.value) { startPreviewLoop(); startRetryLoop(); return }
        foreground.value = true
        val target = _draft.value ?: _saved.value
        if (target == null) { _screen.value = UiScreen.Setup; _shouldBeConnected.value = false; return }
        if (_screen.value == UiScreen.Main) { _shouldBeConnected.value = true; connectIfNeeded(target) }
        startPreviewLoop(); startRetryLoop()
    }

    fun onStop() {
        foreground.value = false; _shouldBeConnected.value = false; _preview.value = null
        previewJob?.cancel(); previewJob = null
        retryJob?.cancel(); retryJob = null
        client.disconnect()
    }

    fun connectFromSetup(url: String, password: String) {
        _draft.value = ConnectionSettings(url, password)
        _authError.value = null; _preview.value = null
        _shouldBeConnected.value = true; _screen.value = UiScreen.Main
        client.connect(url, password)
        startPreviewLoop()
    }

    fun openSettings() { _screen.value = UiScreen.Setup }

    fun cancelSetup() {
        _authError.value = null; _draft.value = null
        val target = _saved.value
        if (target == null) { _screen.value = UiScreen.Setup; return }
        _screen.value = UiScreen.Main; _shouldBeConnected.value = true
        val conn = client.connection.value
        if (conn !is ConnectionState.Connected && conn !is ConnectionState.Connecting) {
            client.connect(target.url, target.password)
        }
        startPreviewLoop()
    }

    fun forget() {
        _draft.value = null; _saved.value = null; _authError.value = null; _shouldBeConnected.value = false
        _preview.value = null
        previewJob?.cancel(); retryJob?.cancel()
        storeIo { store.clear() }
        client.disconnect(); _screen.value = UiScreen.Setup
    }

    fun retry() {
        val s = _draft.value ?: _saved.value ?: return
        _shouldBeConnected.value = true; client.connect(s.url, s.password)
    }

    fun clearAuthError() { _authError.value = null }

    fun reportPreviewWidth(px: Int) {
        val width = px.coerceIn(1, 960)
        if (width != previewWidthPx) previewWidthPx = width
    }

    fun setProgramScene(name: String) {
        viewModelScope.launch {
            try {
                client.setProgramScene(name)
            } catch (e: CancellationException) { throw e
            } catch (e: ObsRequestException) { _snackbar.tryEmit(e.message ?: string(R.string.obs_rejected))
            } catch (e: IllegalStateException) { _snackbar.tryEmit(e.message ?: string(R.string.not_connected))
            } catch (e: Exception) { _snackbar.tryEmit(e.message ?: string(R.string.scene_switch_failed)) }
        }
    }

    private fun string(resId: Int): String = getApplication<Application>().getString(resId)

    private fun connectIfNeeded(saved: ConnectionSettings) {
        val conn = client.connection.value
        val authFailed = conn is ConnectionState.Failed && conn.authFailed
        if (conn !is ConnectionState.Connected && conn !is ConnectionState.Connecting && !authFailed) {
            client.connect(saved.url, saved.password)
        }
    }

    private fun previewActive(): Boolean =
        foreground.value && _screen.value == UiScreen.Main &&
            client.connection.value is ConnectionState.Connected && client.scenes.value.programScene != null

    private fun storeIo(block: () -> Unit) {
        val prev = storeJob
        storeJob = viewModelScope.launch(Dispatchers.IO) { prev?.join(); block() }
    }

    private fun retryActive(): Boolean {
        if (!foreground.value || !_shouldBeConnected.value || _screen.value != UiScreen.Main) return false
        val conn = client.connection.value
        return conn is ConnectionState.Disconnected || (conn is ConnectionState.Failed && !conn.authFailed)
    }

    private fun startPreviewLoop() {
        if (previewJob?.isActive == true || !previewActive()) return
        val job = viewModelScope.launch {
            try {
                while (isActive && previewActive()) {
                    val scene = client.scenes.value.programScene ?: break
                    val bytes = try {
                        client.screenshot(scene, previewWidthPx)
                    } catch (e: CancellationException) { throw e
                    } catch (e: Exception) { null }
                    if (bytes != null) {
                        val bitmap = withContext(Dispatchers.Default) {
                            try { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                            } catch (e: Exception) { null }
                        }
                        if (bitmap != null && previewActive()) _preview.value = bitmap
                    }
                    delay(100)
                }
            } finally { if (previewJob == currentCoroutineContext()[Job]) previewJob = null }
        }
        previewJob = job
    }

    private fun startRetryLoop() {
        if (retryJob?.isActive == true || !retryActive()) return
        val job = viewModelScope.launch {
            try {
                while (isActive && retryActive()) {
                    delay(5_000)
                    if (isActive && retryActive()) {
                        val target = _draft.value ?: _saved.value
                        if (target != null) client.connect(target.url, target.password)
                    }
                }
            } finally { if (retryJob == currentCoroutineContext()[Job]) retryJob = null }
        }
        retryJob = job
    }
}
