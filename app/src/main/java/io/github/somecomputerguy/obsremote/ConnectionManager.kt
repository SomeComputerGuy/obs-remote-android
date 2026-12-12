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
internal fun savedCredentialsFailed(conn: ConnectionState, draft: ConnectionSettings?, saved: ConnectionSettings?): Boolean =
    saved != null && (conn as? ConnectionState.Failed)?.authFailed == true && (draft == null || draft == saved)
internal const val UNKNOWN_HOST = "unknown host"
internal fun hostOfUrl(url: String): String {
    val uri = runCatching { URI(url) }.getOrNull() ?: return UNKNOWN_HOST
    val host = uri.host?.takeIf { it.isNotEmpty() } ?: return UNKNOWN_HOST
    val displayHost = if (':' in host && !host.startsWith("[")) "[$host]" else host
    val defaultPort = if (uri.scheme.equals("wss", ignoreCase = true)) 443 else if (uri.scheme.equals("ws", ignoreCase = true)) 4455 else -1
    return if (uri.port > 0 && uri.port != defaultPort) "$displayHost:${uri.port}" else displayHost
}
internal fun notificationSceneText(name: String): String {
    val flat = name.replace(Regex("[\\s\\p{C}]+"), " ").trim()
    return if (flat.length <= 60) flat else flat.take(59).trimEnd() + "…"
}
internal fun notificationLine(host: String, programScene: String?, connection: ConnectionState): String {
    val slot = when {
        programScene != null && connection is ConnectionState.Connected -> notificationSceneText(programScene)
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
    private val storeDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val client = ObsClient(scope)
    val connection: StateFlow<ConnectionState> = client.connection
    val scenes = client.scenes
    private val _saved = MutableStateFlow<ConnectionSettings?>(null)
    val savedSettings: StateFlow<ConnectionSettings?> = _saved.asStateFlow()
    private val _settingsLoaded = MutableStateFlow(false)
    val settingsLoaded: StateFlow<Boolean> = _settingsLoaded.asStateFlow()
    private val _draft = MutableStateFlow<ConnectionSettings?>(null)
    val draft: StateFlow<ConnectionSettings?> = _draft.asStateFlow()
    private val _scenesLoaded = MutableStateFlow(false)
    val scenesLoaded: StateFlow<Boolean> = _scenesLoaded.asStateFlow()
    private val _shouldBeConnected = MutableStateFlow(false)
    val shouldBeConnected: StateFlow<Boolean> = _shouldBeConnected.asStateFlow()
    private val _events = Channel<String>(Channel.BUFFERED)
    val events: Flow<String> = _events.receiveAsFlow()
    private val connectLock = Any()
    private var connectGeneration = 0
    private var draftGeneration = -1
    private var retryJob: Job? = null
    private var retryAttempt = 0
    private var serviceSent = false
    private var forgottenBeforeLoad = false
    init {
        scope.launch(storeDispatcher) {
            val loaded = try { store.load() } catch (e: Exception) { emitEvent("Couldn't read the saved connection settings. Enter the server again."); null }
            synchronized(connectLock) { if (!forgottenBeforeLoad && _saved.value == null) _saved.value = loaded; _settingsLoaded.value = true }
        }
        scope.launch {
            client.connection.collect { conn ->
                when (conn) {
                    is ConnectionState.Connected -> {
                        synchronized(connectLock) { retryAttempt = 0; retryJob?.cancel(); retryJob = null }
                        promoteDraftIfLoaded()
                    }
                    is ConnectionState.Failed -> {
                        _scenesLoaded.value = false
                        if (conn.authFailed) {
                            synchronized(connectLock) { _shouldBeConnected.value = false; retryJob?.cancel(); retryJob = null }
                            stopService()
                        } else scheduleRetry()
                    }
                    is ConnectionState.Disconnected -> { _scenesLoaded.value = false; scheduleRetry() }
                    is ConnectionState.Connecting -> Unit
                }
            }
        }
        scope.launch {
            client.initialLoadComplete.collect { loaded ->
                _scenesLoaded.value = loaded && client.connection.value is ConnectionState.Connected
                if (loaded) promoteDraftIfLoaded()
            }
        }
    }
    private fun emitEvent(resId: Int) { scope.launch { _events.send(appContext.getString(resId)) } }
    private fun emitEvent(message: String) { scope.launch { _events.send(message) } }
    private fun promoteDraftIfLoaded() {
        if (client.connection.value !is ConnectionState.Connected) return
        if (!client.initialLoadComplete.value) return
        val (settings, previous) = synchronized(connectLock) {
            if (draftGeneration != connectGeneration) return
            val d = _draft.value ?: return
            _draft.value = null; val prev = _saved.value; _saved.value = d
            d to prev
        }
        storeIo {
            if (synchronized(connectLock) { _draft.value != null || _saved.value != settings }) return@storeIo
            if (!store.save(settings)) {
                synchronized(connectLock) {
                    if (_saved.value == settings && _draft.value == null) {
                        _saved.value = previous; _draft.value = settings; draftGeneration = connectGeneration
                    }
                }
                emitEvent(R.string.settings_save_failed)
            }
        }
    }
    private fun connectClient(target: ConnectionSettings, gen: Int) {
        synchronized(connectLock) {
            if (gen != connectGeneration) return
            _scenesLoaded.value = false
            client.connect(target.url, target.password)
        }
    }
    fun currentTarget(): ConnectionSettings? = _draft.value ?: _saved.value
    fun currentHost(): String = currentTarget()?.url?.let(::hostOfUrl) ?: ""
    fun connectFromSetup(url: String, password: String) {
        _scenesLoaded.value = false
        synchronized(connectLock) { _draft.value = ConnectionSettings(url, password) }
        beginConnect(url, password)
    }
    fun ensureConnected() {
        val (target, gen) = synchronized(connectLock) {
            val t = currentTarget() ?: return
            if (t.passwordUnreadable) return
            if (client.connection.value.let { it is ConnectionState.Failed && it.authFailed }) return
            connectGeneration++
            if (_draft.value == t) draftGeneration = connectGeneration
            retryAttempt = 0; retryJob?.cancel(); retryJob = null
            _shouldBeConnected.value = true
            t to connectGeneration
        }
        if (!startService()) { emitEvent(SERVICE_START_FAILED); return }
        val conn = client.connection.value
        if (conn !is ConnectionState.Connected && conn !is ConnectionState.Connecting) connectClient(target, gen)
    }
    fun cancelDraft() {
        var reconnectTarget: ConnectionSettings? = null
        var reconnectGen = -1
        var disconnectClient = false
        var stopServiceAfter = false
        synchronized(connectLock) {
            val saved = _saved.value
            val differingDraft = _draft.value != null && _draft.value != saved
            val savedFailed = savedCredentialsFailed(client.connection.value, _draft.value, saved)
            _draft.value = null
            when {
                savedFailed -> {
                    connectGeneration++; retryAttempt = 0; retryJob?.cancel(); retryJob = null
                    _shouldBeConnected.value = false; stopServiceAfter = true
                }
                saved == null || saved.passwordUnreadable -> {
                    connectGeneration++; retryAttempt = 0; retryJob?.cancel(); retryJob = null
                    _shouldBeConnected.value = false; disconnectClient = true
                }
                differingDraft -> {
                    connectGeneration++; retryAttempt = 0; retryJob?.cancel(); retryJob = null
                    _shouldBeConnected.value = true; reconnectTarget = saved; reconnectGen = connectGeneration
                }
                else -> Unit
            }
        }
        if (disconnectClient) { client.disconnect(); stopService(); return }
        if (stopServiceAfter) { stopService(); return }
        val target = reconnectTarget ?: return
        if (!startService()) { emitEvent(SERVICE_START_FAILED); client.disconnect(); return }
        connectClient(target, reconnectGen)
    }
    fun manualRetry() {
        val target = currentTarget() ?: return
        if (target.passwordUnreadable) return
        beginConnect(target.url, target.password)
    }
    fun disconnectByUser() {
        _scenesLoaded.value = false
        synchronized(connectLock) { connectGeneration++; _shouldBeConnected.value = false; retryAttempt = 0; retryJob?.cancel(); retryJob = null }
        client.disconnect(); stopService()
    }
    fun forget() {
        _scenesLoaded.value = false
        val (prevSaved, prevDraft, gen) = synchronized(connectLock) {
            connectGeneration++; forgottenBeforeLoad = true
            val s = _saved.value; val d = _draft.value
            _draft.value = null; _saved.value = null; _shouldBeConnected.value = false
            retryAttempt = 0; retryJob?.cancel(); retryJob = null
            Triple(s, d, connectGeneration)
        }
        storeIo {
            if (!store.clear()) {
                synchronized(connectLock) {
                    if (connectGeneration == gen && _saved.value == null && _draft.value == null) {
                        _saved.value = prevSaved; _draft.value = prevDraft; forgottenBeforeLoad = false
                    }
                }
                emitEvent(R.string.settings_clear_failed)
            }
        }
        client.disconnect(); stopService()
    }
    suspend fun setProgramScene(name: String) = client.setProgramScene(name)
    suspend fun screenshot(sourceName: String, width: Int): ByteArray? = client.screenshot(sourceName, width)
    fun refresh() = client.refresh()
    private fun beginConnect(url: String, password: String) {
        val settings = ConnectionSettings(url, password)
        val gen = synchronized(connectLock) {
            connectGeneration++
            if (_draft.value == settings) draftGeneration = connectGeneration
            _shouldBeConnected.value = true; retryAttempt = 0; retryJob?.cancel(); retryJob = null
            connectGeneration
        }
        if (!startService()) { emitEvent(SERVICE_START_FAILED); return }
        connectClient(settings, gen)
    }
    private fun scheduleRetry() {
        synchronized(connectLock) {
            if (!_shouldBeConnected.value || retryJob?.isActive == true) return
            val delayMs = backoffDelayMs(retryAttempt); retryAttempt++
            val target = currentTarget() ?: return; if (target.passwordUnreadable) return
            val gen = connectGeneration
            lateinit var selfJob: Job
            selfJob = scope.launch(start = CoroutineStart.LAZY) {
                delay(delayMs)
                val go = synchronized(connectLock) {
                    if (retryJob === selfJob) retryJob = null
                    val conn = client.connection.value
                    retryStillValid(gen, connectGeneration, target, currentTarget()) &&
                        _shouldBeConnected.value &&
                        conn !is ConnectionState.Connected && conn !is ConnectionState.Connecting &&
                        !(conn is ConnectionState.Failed && conn.authFailed)
                }
                if (go) {
                    if (startService()) connectClient(target, gen) else emitEvent(SERVICE_START_FAILED)
                }
            }
            retryJob = selfJob; selfJob.start()
        }
    }
    private fun storeIo(block: () -> Unit) { scope.launch(storeDispatcher) { block() } }
    private fun startService(): Boolean = synchronized(connectLock) {
        if (serviceSent) return@synchronized true
        try {
            appContext.startForegroundService(Intent(appContext, ConnectionService::class.java))
            serviceSent = true; true
        } catch (e: Exception) { serviceSent = false; false }
    }
    private fun stopService() {
        synchronized(connectLock) {
            if (!serviceSent) return
            serviceSent = false
            appContext.stopService(Intent(appContext, ConnectionService::class.java))
        }
    }
    fun onServiceDestroyed() { synchronized(connectLock) { serviceSent = false } }
    companion object {
        private const val SERVICE_START_FAILED = "Couldn't start the background connection service. Retry when the app is open."
        @Volatile private var instance: ConnectionManager? = null
        fun get(context: Context): ConnectionManager = instance ?: synchronized(this) {
            instance ?: ConnectionManager(context).also { instance = it }
        }
    }
}
