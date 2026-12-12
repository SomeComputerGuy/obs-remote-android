package io.github.somecomputerguy.obsremote
import android.content.Context
import android.content.Intent
import io.github.somecomputerguy.obsremote.data.ConnectionSettings
import io.github.somecomputerguy.obsremote.data.SettingsStore
import io.github.somecomputerguy.obsremote.data.mergeSceneOrder
import io.github.somecomputerguy.obsremote.obs.ConnectionState
import io.github.somecomputerguy.obsremote.obs.ObsClient
import io.github.somecomputerguy.obsremote.obs.SceneState
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.*
import java.net.URI

internal fun backoffDelayMs(attempt: Int): Long = when (attempt) {
    0 -> 5_000L; 1 -> 10_000L; 2 -> 30_000L; else -> 60_000L
}
internal fun retryStillValid(capturedGen: Int, generation: Int, captured: ConnectionSettings?, current: ConnectionSettings?): Boolean =
    capturedGen == generation && captured != null && captured == current
internal fun savedCredentialsFailed(conn: ConnectionState, draft: ConnectionSettings?, saved: ConnectionSettings?): Boolean =
    saved != null && (conn as? ConnectionState.Failed)?.authFailed == true && (draft == null || draft == saved)
internal fun draftValidated(conn: ConnectionState, initialLoadComplete: Boolean): Boolean =
    conn is ConnectionState.Connected && initialLoadComplete
internal fun draftValidatedForSocket(conn: ConnectionState, initialLoadComplete: Boolean, socketId: Int, expectedSocketId: Int): Boolean = draftValidated(conn, initialLoadComplete) && expectedSocketId >= 0 && socketId == expectedSocketId
internal fun serviceStartFailureShouldNotify(notifiedThisEpisode: Boolean): Boolean = !notifiedThisEpisode
internal fun authFailureApplies(reported: ConnectionState, current: ConnectionState): Boolean =
    reported is ConnectionState.Failed && reported.authFailed && current == reported
internal fun authFailureAppliesToAttempt(reported: ConnectionState, current: ConnectionState, pendingGen: Int, generation: Int): Boolean =
    authFailureApplies(reported, current) && pendingGen != generation
internal fun promotionFailureClaimIntact(saved: ConnectionSettings?, settings: ConnectionSettings, capturedGen: Int, generation: Int): Boolean =
    saved == settings && capturedGen == generation
internal fun promotionSaveStale(capturedGen: Int, generation: Int, saved: ConnectionSettings?, settings: ConnectionSettings): Boolean =
    capturedGen != generation || saved != settings
internal fun promotionRestoreDraft(saved: ConnectionSettings?, draft: ConnectionSettings?, settings: ConnectionSettings): Boolean =
    saved == settings && draft == null
internal const val UNKNOWN_HOST = "unknown host"
internal fun hostOfUrl(url: String): String {
    val uri = runCatching { URI(url) }.getOrNull() ?: return UNKNOWN_HOST
    val host = uri.host?.takeIf { it.isNotEmpty() } ?: return UNKNOWN_HOST
    val scheme = uri.scheme?.lowercase() ?: return UNKNOWN_HOST
    val displayHost = if (':' in host && !host.startsWith("[")) "[$host]" else host
    val defaultPort = when (scheme) { "wss" -> 443; "ws" -> 4455; else -> -1 }
    return if (uri.port > 0 && uri.port != defaultPort) "$displayHost:${uri.port}" else displayHost
}
private val SCENE_WHITESPACE = Regex("[\\s\\p{C}]+")
internal fun notificationSceneText(name: String): String {
    val flat = name.replace(SCENE_WHITESPACE, " ").trim()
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
    private val _storedOrder = MutableStateFlow<List<String>>(emptyList())
    private val _hasCustomOrder = MutableStateFlow(false)
    val hasCustomOrder: StateFlow<Boolean> = _hasCustomOrder.asStateFlow()
    private val _holdMode = MutableStateFlow(true)
    val holdMode: StateFlow<Boolean> = _holdMode.asStateFlow()
    val displayScenes: StateFlow<SceneState> =
        combine(client.scenes, _storedOrder, _holdMode) { s, ord, hm ->
            if (hm) s.copy(scenes = mergeSceneOrder(ord, s.scenes)) else s
        }.stateIn(scope, SharingStarted.Eagerly, client.scenes.value)
    private val _events = kotlinx.coroutines.channels.Channel<String>(64, BufferOverflow.DROP_OLDEST)
    val events: Flow<String> = _events.receiveAsFlow()
    private val connectLock = Any()
    private val storeWriteLock = Any()
    private var connectPendingGen = -1
    private var connectGeneration = 0
    private var draftSocketGen = -1; private var draftSocketId = -1; private var socketId = -1; private var socketTarget: ConnectionSettings? = null; private var serviceStartFailureNotified = false
    private var draftGeneration = -1
    private var retryJob: Job? = null
    private var retryAttempt = 0
    private var promoteSaveFailedNotified = false
    private var forgottenBeforeLoad = false
    // Accessed only under connectLock; bumped on optimistic order writes so a stale collector
    // read (or a stale write-failure resync) cannot overwrite a newer in-memory order.
    private var orderWriteSeq = 0
    // Same discipline for hold-mode writes: a stale write-failure resync must not flip back
    // a newer toggle the user made while this write was still queued.
    private var holdWriteSeq = 0
    init {
        scope.launch(storeDispatcher) {
            val loaded = try { store.load() } catch (e: Exception) { emitEvent("Couldn't read the saved connection settings. Enter the server again."); null }
            val hold = try { store.loadHoldMode() } catch (e: Exception) { true }
            val (initOrder, initHas) = if (loaded != null) {
                try { store.sceneOrder(loaded.url) to store.hasSceneOrder(loaded.url) } catch (e: Exception) { emptyList<String>() to false }
            } else emptyList<String>() to false
            synchronized(connectLock) {
                val applied = !forgottenBeforeLoad && _saved.value == null
                if (applied) _saved.value = loaded
                if (applied && loaded != null) { _storedOrder.value = initOrder; _hasCustomOrder.value = initHas }
                _settingsLoaded.value = true; _holdMode.value = hold
            }
        }
        // Reload the per-server scene order whenever the target (draft ?: saved) changes.
        // The collect is sequential and the read runs on storeDispatcher; before publishing we
        // re-check under connectLock that the captured url is still the current target's and
        // that no optimistic order write landed during the read (orderWriteSeq), so a
        // slow/stale load cannot overwrite a newer target's or a just-dragged order.
        scope.launch {
            var previousUrl: String? = null
            combine(_saved, _draft) { saved, draft -> (draft ?: saved)?.url }.distinctUntilChanged().collect { url ->
                if (url == null) {
                    synchronized(connectLock) {
                        if ((_draft.value ?: _saved.value) == null) { _storedOrder.value = emptyList(); _hasCustomOrder.value = false }
                    }
                    previousUrl = null
                    return@collect
                }
                if (previousUrl != null && previousUrl != url) {
                    synchronized(connectLock) {
                        if ((_draft.value ?: _saved.value)?.url == url) { _storedOrder.value = emptyList(); _hasCustomOrder.value = false }
                    }
                }
                previousUrl = url
                val capturedSeq = synchronized(connectLock) { orderWriteSeq }
                val (order, has) = withContext(storeDispatcher) {
                    try { store.sceneOrder(url) to store.hasSceneOrder(url) } catch (e: Exception) { emptyList<String>() to false }
                }
                synchronized(connectLock) {
                    if (orderWriteSeq == capturedSeq && (_draft.value ?: _saved.value)?.url == url) { _storedOrder.value = order; _hasCustomOrder.value = has }
                }
            }
        }
        scope.launch {
            client.connection.collect { conn ->
                when (conn) {
                    is ConnectionState.Connected -> {
                        synchronized(connectLock) { retryAttempt = 0; retryJob?.cancel(); retryJob = null }
                        promoteDraftIfLoaded()
                    }
                    is ConnectionState.Failed -> {
                        if (client.connection.value == conn) _scenesLoaded.value = false
                        if (conn.authFailed) {
                            synchronized(connectLock) {
                                if (authFailureAppliesToAttempt(conn, client.connection.value, connectPendingGen, connectGeneration)) {
                                    connectGeneration++; _shouldBeConnected.value = false; serviceStartFailureNotified = false; retryJob?.cancel(); retryJob = null
                                }
                            }
                        } else if (client.connection.value == conn) scheduleRetry()
                    }
                    is ConnectionState.Disconnected -> { if (client.connection.value == conn) _scenesLoaded.value = false; scheduleRetry() }
                    is ConnectionState.Connecting -> Unit
                }
            }
        }
        scope.launch {
            client.initialLoadComplete.collect { loaded ->
                if (client.initialLoadComplete.value == loaded) _scenesLoaded.value = loaded && client.connection.value is ConnectionState.Connected
                if (loaded) promoteDraftIfLoaded()
            }
        }
    }
    private fun emitEvent(resId: Int) { _events.trySend(appContext.getString(resId)) }
    private fun emitEvent(message: String) { _events.trySend(message) }
    private fun promoteDraftIfLoaded() {
        val (settings, previous, gen) = synchronized(connectLock) {
            if (draftGeneration != connectGeneration || draftSocketGen != connectGeneration) return
            if (!draftValidatedForSocket(client.connection.value, client.initialLoadComplete.value, client.connectionGeneration.value, draftSocketId)) return
            val d = _draft.value ?: return
            _draft.value = null; val prev = _saved.value; _saved.value = d
            Triple(d, prev, connectGeneration)
        }
        storeIo {
            synchronized(storeWriteLock) {
                val (stale, restored) = synchronized(connectLock) {
                    if (promotionSaveStale(gen, connectGeneration, _saved.value, settings)) {
                        rollbackClaimLocked(settings, previous, gen)
                        true to (_draft.value == settings)
                    } else false to false
                }
                if (stale) {
                    if (restored) promoteDraftIfLoaded()
                } else if (store.save(settings)) {
                    synchronized(connectLock) { if (connectGeneration == gen) promoteSaveFailedNotified = false }
                } else {
                    val notify = synchronized(connectLock) {
                        val n = promotionFailureClaimIntact(_saved.value, settings, gen, connectGeneration) && !promoteSaveFailedNotified
                        if (_saved.value == settings) rollbackClaimLocked(settings, previous, gen)
                        if (n) promoteSaveFailedNotified = true
                        n
                    }
                    if (notify) emitEvent(R.string.settings_save_failed)
                }
            }
        }
    }
    private fun rollbackClaimLocked(settings: ConnectionSettings, previous: ConnectionSettings?, gen: Int) {
        if (_saved.value != settings) return
        val restoreDraft = promotionRestoreDraft(_saved.value, _draft.value, settings) && gen == connectGeneration
        _saved.value = previous
        if (restoreDraft) {
            _draft.value = settings; draftGeneration = connectGeneration
            if (socketTarget == settings && client.connectionGeneration.value == socketId) { draftSocketGen = connectGeneration; draftSocketId = socketId } else { draftSocketGen = -1; draftSocketId = -1 }
        }
    }
    private fun connectClient(target: ConnectionSettings, gen: Int) {
        val go = synchronized(connectLock) {
            if (gen != connectGeneration) false else { _scenesLoaded.value = false; true }
        }
        if (!go) {
            synchronized(connectLock) { if (connectPendingGen == gen) connectPendingGen = -1 }
            return
        }
        try {
            if (!synchronized(connectLock) { gen == connectGeneration }) return
            try { client.connect(target.url, target.password) } catch (e: Exception) { runCatching { client.disconnect() } }
            val cid = client.connectionGeneration.value
            synchronized(connectLock) {
                if (gen == connectGeneration) {
                    socketTarget = target; socketId = cid
                    if (draftGeneration == gen && _draft.value == target) { draftSocketGen = gen; draftSocketId = cid }
                }
            }
        } finally {
            synchronized(connectLock) { if (connectPendingGen == gen) connectPendingGen = -1 }
        }
    }
    private fun disconnectClient(gen: Int) {
        val current = synchronized(connectLock) { gen == connectGeneration }
        if (current) runCatching { client.disconnect() }
    }
    fun currentTarget(): ConnectionSettings? = _draft.value ?: _saved.value
    fun currentHost(): String = currentTarget()?.url?.let(::hostOfUrl) ?: ""
    fun connectFromSetup(url: String, password: String) {
        _scenesLoaded.value = false
        synchronized(connectLock) { _draft.value = ConnectionSettings(url, password) }
        beginConnect(url, password)
    }
    fun ensureConnected() {
        val (target, gen, needsSocket) = synchronized(connectLock) {
            val t = currentTarget() ?: return
            if (t.passwordUnreadable) return
            if (client.connection.value.let { it is ConnectionState.Failed && it.authFailed }) return
            connectGeneration++
            if (_draft.value == t) { draftGeneration = connectGeneration; if (socketTarget == t && client.connectionGeneration.value == socketId && client.connection.value.let { it is ConnectionState.Connecting || it is ConnectionState.Connected }) { draftSocketGen = connectGeneration; draftSocketId = socketId } }
            val needs = _draft.value == t && draftSocketGen != connectGeneration
            retryAttempt = 0; retryJob?.cancel(); retryJob = null
            _shouldBeConnected.value = true
            Triple(t, connectGeneration, needs)
        }
        if (!startServiceOrRetry(gen)) return
        val conn = client.connection.value
        if ((conn !is ConnectionState.Connected && conn !is ConnectionState.Connecting) || needsSocket) connectClient(target, gen)
        else synchronized(connectLock) { if (connectPendingGen == gen) connectPendingGen = -1 }
    }
    fun cancelDraft() {
        var reconnectTarget: ConnectionSettings? = null
        var reconnectGen = -1
        var doDisconnect = false
        var doDisconnectGen = -1
        synchronized(connectLock) {
            val saved = _saved.value
            val differingDraft = _draft.value != null && _draft.value != saved
            val savedFailed = savedCredentialsFailed(client.connection.value, _draft.value, saved)
            _draft.value = null
            when {
                savedFailed -> {
                    connectGeneration++; serviceStartFailureNotified = false; retryAttempt = 0; retryJob?.cancel(); retryJob = null
                    _shouldBeConnected.value = false
                }
                saved == null || saved.passwordUnreadable -> {
                    connectGeneration++; serviceStartFailureNotified = false; retryAttempt = 0; retryJob?.cancel(); retryJob = null
                    _shouldBeConnected.value = false; doDisconnect = true; doDisconnectGen = connectGeneration
                }
                differingDraft -> {
                    connectGeneration++; retryAttempt = 0; retryJob?.cancel(); retryJob = null
                    _shouldBeConnected.value = true; reconnectTarget = saved; reconnectGen = connectGeneration
                }
                else -> Unit
            }
        }
        if (doDisconnect) { disconnectClient(doDisconnectGen); return }
        val target = reconnectTarget ?: return
        if (!startServiceOrRetry(reconnectGen)) { disconnectClient(reconnectGen); return }
        connectClient(target, reconnectGen)
    }
    fun manualRetry() {
        val target = currentTarget() ?: return
        if (target.passwordUnreadable) return
        beginConnect(target.url, target.password)
    }
    fun disconnectByUser() {
        _scenesLoaded.value = false
        val gen = synchronized(connectLock) { connectGeneration++; _shouldBeConnected.value = false; serviceStartFailureNotified = false; promoteSaveFailedNotified = false; retryAttempt = 0; retryJob?.cancel(); retryJob = null; connectGeneration }
        disconnectClient(gen)
    }
    fun forget(): Job {
        _scenesLoaded.value = false
        var prevShould = false
        var cleared = false
        val (prevSaved, prevDraft, gen) = synchronized(storeWriteLock) {
            val t = synchronized(connectLock) {
                connectGeneration++; forgottenBeforeLoad = true
                val s = _saved.value; val d = _draft.value; prevShould = _shouldBeConnected.value
                _draft.value = null; _saved.value = null; _shouldBeConnected.value = false; serviceStartFailureNotified = false; promoteSaveFailedNotified = false
                retryAttempt = 0; retryJob?.cancel(); retryJob = null
                Triple(s, d, connectGeneration)
            }
            disconnectClient(t.third)
            val draftUrl = t.second?.url
            if (draftUrl != null && draftUrl != t.first?.url) store.clearSceneOrder(draftUrl)
            cleared = store.clear()
            t
        }
        if (!cleared) {
            val restoreSaved = if (prevSaved == null) try { store.load() } catch (e: Exception) { null } else prevSaved
            var restored = false
            synchronized(connectLock) {
                if (connectGeneration == gen && _saved.value == null && _draft.value == null) {
                    _saved.value = restoreSaved; _draft.value = prevDraft; forgottenBeforeLoad = false; restored = true
                    _shouldBeConnected.value = prevShould
                    if (prevDraft != null) draftGeneration = connectGeneration
                }
            }
            if (restored && prevShould) scheduleRetry()
            emitEvent(R.string.settings_clear_failed)
        }
        return scope.launch { }
    }
    fun setHoldMode(enabled: Boolean) {
        val seq = synchronized(connectLock) { _holdMode.value = enabled; holdWriteSeq++; holdWriteSeq }
        storeIo {
            synchronized(storeWriteLock) {
                if (!store.saveHoldMode(enabled)) {
                    val restored = store.loadHoldMode()
                    synchronized(connectLock) { if (holdWriteSeq == seq) _holdMode.value = restored }
                }
            }
        }
    }
    fun onSceneOrderChanged(ordered: List<String>) {
        val (url, seq) = synchronized(connectLock) {
            val targetUrl = currentTarget()?.url ?: return
            if (socketTarget?.url != targetUrl) return
            _storedOrder.value = ordered; _hasCustomOrder.value = ordered.isNotEmpty()
            orderWriteSeq++
            targetUrl to orderWriteSeq
        }
        storeIo {
            synchronized(storeWriteLock) {
                // Recheck under the lock: forget() nulls the target synchronously, so a queued
                // save must not recreate a forgotten server's order after clear() has run.
                val stillTarget = synchronized(connectLock) { currentTarget()?.url == url }
                if (stillTarget && !store.saveSceneOrder(url, ordered)) {
                    val (order, has) = try { store.sceneOrder(url) to store.hasSceneOrder(url) } catch (e: Exception) { emptyList<String>() to false }
                    synchronized(connectLock) {
                        if (orderWriteSeq == seq && currentTarget()?.url == url) { _storedOrder.value = order; _hasCustomOrder.value = has }
                    }
                }
            }
        }
    }
    fun resetSceneOrder(url: String? = null) {
        val (targetUrl, seq) = synchronized(connectLock) {
            val effective = url ?: currentTarget()?.url ?: return
            if (effective == currentTarget()?.url) {
                _storedOrder.value = emptyList(); _hasCustomOrder.value = false
                orderWriteSeq++
            }
            effective to orderWriteSeq
        }
        storeIo {
            synchronized(storeWriteLock) {
                if (!store.clearSceneOrder(targetUrl)) {
                    val (order, has) = try { store.sceneOrder(targetUrl) to store.hasSceneOrder(targetUrl) } catch (e: Exception) { emptyList<String>() to false }
                    synchronized(connectLock) {
                        if (orderWriteSeq == seq && currentTarget()?.url == targetUrl) { _storedOrder.value = order; _hasCustomOrder.value = has }
                    }
                }
            }
        }
    }
    suspend fun setProgramScene(name: String) = client.setProgramScene(name)
    suspend fun screenshot(sourceName: String, width: Int): ByteArray? = client.screenshot(sourceName, width)
    fun refresh() { client.refresh(); promoteDraftIfLoaded() }
    private fun beginConnect(url: String, password: String) {
        val settings = ConnectionSettings(url, password)
        val gen = synchronized(connectLock) {
            if (currentTarget() != settings) return
            connectGeneration++
            if (_draft.value == settings) draftGeneration = connectGeneration
            _shouldBeConnected.value = true; retryAttempt = 0; retryJob?.cancel(); retryJob = null; promoteSaveFailedNotified = false
            connectGeneration
        }
        if (!startServiceOrRetry(gen)) return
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
                if (go && startServiceOrRetry(gen)) connectClient(target, gen)
            }
            retryJob = selfJob; selfJob.start()
        }
    }
    private fun storeIo(block: () -> Unit) { scope.launch(storeDispatcher) { block() } }
    private fun startServiceOrRetry(gen: Int): Boolean {
        synchronized(connectLock) { connectPendingGen = gen }
        try {
            appContext.startForegroundService(Intent(appContext, ConnectionService::class.java))
            synchronized(connectLock) { serviceStartFailureNotified = false }
            return true
        } catch (e: Exception) {
            val (notify, current) = synchronized(connectLock) {
                if (connectPendingGen == gen) connectPendingGen = -1
                val cur = gen == connectGeneration && _shouldBeConnected.value
                val n = cur && serviceStartFailureShouldNotify(serviceStartFailureNotified)
                if (n) serviceStartFailureNotified = true
                n to cur
            }
            if (notify) emitEvent(SERVICE_START_FAILED)
            if (current) scheduleRetry()
            return false
        }
    }
    companion object {
        private const val SERVICE_START_FAILED = "Couldn't start the background connection service. Retry when the app is open."
        @Volatile private var instance: ConnectionManager? = null
        fun get(context: Context): ConnectionManager = instance ?: synchronized(this) {
            instance ?: ConnectionManager(context).also { instance = it }
        }
    }
}
