package io.github.somecomputerguy.obsremote
import android.content.Context
import android.content.Intent
import io.github.somecomputerguy.obsremote.data.ConnectionSettings
import io.github.somecomputerguy.obsremote.data.SettingsStore
import io.github.somecomputerguy.obsremote.obs.ConnectionState
import io.github.somecomputerguy.obsremote.obs.ObsClient
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import java.net.URI

internal fun backoffDelayMs(attempt: Int): Long = when (attempt) {
    0 -> 5_000L; 1 -> 10_000L; 2 -> 30_000L; else -> 60_000L
}
internal fun retryStillValid(capturedGen: Int, generation: Int, captured: ConnectionSettings?, current: ConnectionSettings?): Boolean =
    capturedGen == generation && captured != null && captured == current
internal fun hostOfUrl(url: String): String {
    val uri = runCatching { URI(url) }.getOrNull()
    return uri?.host?.takeIf { it.isNotEmpty() } ?: uri?.authority?.takeIf { it.isNotEmpty() } ?: url
}
internal fun notificationLine(host: String, programScene: String?, connection: ConnectionState): String {
    val slot = when {
        programScene != null && connection is ConnectionState.Connected -> programScene
        connection is ConnectionState.Connecting -> "Connecting…"
        connection is ConnectionState.Connected -> "Connecting…"
        else -> "Reconnecting…"
    }
    return "OBS Remote: $host - $slot"
}
class ConnectionManager private constructor(context: Context) {
    private val appContext: Context = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = SettingsStore(appContext)
    private val client = ObsClient(scope)
    val connection: StateFlow<ConnectionState> = client.connection
    val scenes = client.scenes
    private val _saved = MutableStateFlow(store.load())
    val savedSettings: StateFlow<ConnectionSettings?> = _saved.asStateFlow()
    private val _draft = MutableStateFlow<ConnectionSettings?>(null)
    val draft: StateFlow<ConnectionSettings?> = _draft.asStateFlow()
    private val _scenesLoaded = MutableStateFlow(false)
    val scenesLoaded: StateFlow<Boolean> = _scenesLoaded.asStateFlow()
    private val _shouldBeConnected = MutableStateFlow(false)
    val shouldBeConnected: StateFlow<Boolean> = _shouldBeConnected.asStateFlow()
    private val _events = Channel<String>(Channel.BUFFERED)
    val events: Flow<String> = _events.receiveAsFlow()
    private var retryJob: Job? = null
    private var retryAttempt = 0
    private val connectLock = Any(); private var connectGeneration = 0
    private var storeJob: Job? = null
    private var serviceSent = false
    init {
        scope.launch {
            client.connection.collect { conn ->
                when (conn) {
                    is ConnectionState.Connected -> {
                        retryAttempt = 0; retryJob?.cancel(); retryJob = null
                        promoteDraftIfLoaded()
                    }
                    is ConnectionState.Failed -> {
                        _scenesLoaded.value = false
                        if (conn.authFailed) {
                            _shouldBeConnected.value = false; retryJob?.cancel(); retryJob = null; stopService()
                        } else scheduleRetry()
                    }
                    is ConnectionState.Disconnected -> { _scenesLoaded.value = false; scheduleRetry() }
                    is ConnectionState.Connecting -> Unit
                }
            }
        }
        scope.launch {
            client.scenes.collect { s ->
                if ((s.scenes.isNotEmpty() || s.programScene != null) &&
                    client.connection.value is ConnectionState.Connected) {
                    _scenesLoaded.value = true
                    promoteDraftIfLoaded()
                }
            }
        }
    }
    private fun promoteDraftIfLoaded() {
        val settings = _draft.value ?: return
        if (client.connection.value !is ConnectionState.Connected) return
        val s = client.scenes.value
        if (s.scenes.isEmpty() && s.programScene == null) return
        _draft.value = null; _saved.value = settings
        storeIo { if (!store.save(settings)) _events.trySend(appContext.getString(R.string.settings_save_failed)) }
    }
    private fun connectClient(target: ConnectionSettings) {
        _scenesLoaded.value = false
        client.connect(target.url, target.password)
    }
    fun currentTarget(): ConnectionSettings? = _draft.value ?: _saved.value
    fun currentHost(): String = currentTarget()?.url?.let(::hostOfUrl) ?: ""
    fun connectFromSetup(url: String, password: String) {
        _scenesLoaded.value = false
        _draft.value = ConnectionSettings(url, password)
        beginConnect(url, password)
    }
    fun ensureConnected() {
        val target = currentTarget() ?: return
        if (target.passwordUnreadable) return
        _shouldBeConnected.value = true; startService()
        val conn = client.connection.value
        if (conn !is ConnectionState.Connected && conn !is ConnectionState.Connecting &&
            !(conn is ConnectionState.Failed && conn.authFailed)) connectClient(target)
    }
    fun cancelDraft() {
        val forceSaved = _draft.value != null && _draft.value != _saved.value
        synchronized(connectLock) {
            connectGeneration++
            _draft.value = null
            retryAttempt = 0; retryJob?.cancel(); retryJob = null
            val target = _saved.value
            if (target == null || target.passwordUnreadable) {
                _shouldBeConnected.value = false
                client.disconnect(); stopService()
                return
            }
            _shouldBeConnected.value = true; startService()
            val conn = client.connection.value
            if (forceSaved || ((conn !is ConnectionState.Connected && conn !is ConnectionState.Connecting) &&
                !(conn is ConnectionState.Failed && conn.authFailed))) {
                connectClient(target)
            }
        }
    }
    fun manualRetry() {
        val target = currentTarget() ?: return
        if (target.passwordUnreadable) return
        beginConnect(target.url, target.password)
    }
    fun disconnectByUser() {
        _scenesLoaded.value = false
        _shouldBeConnected.value = false; retryJob?.cancel(); retryJob = null
        client.disconnect(); stopService()
    }
    fun forget() {
        _scenesLoaded.value = false
        _draft.value = null; _saved.value = null; _shouldBeConnected.value = false
        retryAttempt = 0; retryJob?.cancel(); retryJob = null
        storeIo { if (!store.clear()) _events.trySend(appContext.getString(R.string.settings_clear_failed)) }
        client.disconnect(); stopService()
    }
    suspend fun setProgramScene(name: String) = client.setProgramScene(name)
    suspend fun screenshot(sourceName: String, width: Int): ByteArray? = client.screenshot(sourceName, width)
    fun refresh() = client.refresh()
    private fun beginConnect(url: String, password: String) {
        synchronized(connectLock) {
            connectGeneration++
            _shouldBeConnected.value = true; retryAttempt = 0; retryJob?.cancel(); retryJob = null
            startService(); connectClient(ConnectionSettings(url, password))
        }
    }
    private fun scheduleRetry() {
        if (!_shouldBeConnected.value || retryJob?.isActive == true) return
        val delayMs = backoffDelayMs(retryAttempt); retryAttempt++
        val captured = synchronized(connectLock) { connectGeneration to currentTarget() }
        val target = captured.second ?: return
        if (target.passwordUnreadable) return; retryJob = scope.launch {
            delay(delayMs); retryJob = null
            synchronized(connectLock) {
                val conn = client.connection.value
                if (retryStillValid(captured.first, connectGeneration, target, currentTarget()) &&
                    _shouldBeConnected.value &&
                    conn !is ConnectionState.Connected && conn !is ConnectionState.Connecting &&
                    !(conn is ConnectionState.Failed && conn.authFailed)
                ) connectClient(target)
            }
        }
    }
    private fun storeIo(block: () -> Unit) {
        val prev = storeJob
        storeJob = scope.launch(Dispatchers.IO) { prev?.join(); block() }
    }
    private fun startService() {
        appContext.startForegroundService(Intent(appContext, ConnectionService::class.java)); serviceSent = true
    }
    private fun stopService() {
        if (!serviceSent) return
        serviceSent = false
        appContext.stopService(Intent(appContext, ConnectionService::class.java))
    }
    companion object {
        @Volatile private var instance: ConnectionManager? = null
        fun get(context: Context): ConnectionManager = instance ?: synchronized(this) {
            instance ?: ConnectionManager(context).also { instance = it }
        }
    }
}
