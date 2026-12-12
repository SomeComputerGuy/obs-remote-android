package io.github.somecomputerguy.obsremote.obs

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.*
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

sealed interface ConnectionState {
    data object Disconnected : ConnectionState
    data object Connecting : ConnectionState
    data object Connected : ConnectionState
    data class Failed(val message: String, val authFailed: Boolean) : ConnectionState
}

data class SceneState(
    val scenes: List<String> = emptyList(),
    val programScene: String? = null,
)

class ObsRequestException(val code: Int, message: String) : Exception(message)

internal fun isCollectionChangingFailure(e: Throwable?): Boolean =
    e is ObsRequestException && e.code == -1 && e.message == "Scene collection changing"

internal fun isNotReadyFailure(e: Throwable?): Boolean =
    e is ObsRequestException && e.code == 207

class ObsClient(
    private val scope: CoroutineScope,
    private val http: OkHttpClient = defaultClient(),
    internal val requestTimeoutMs: Long = 10_000L,
    internal val identifyTimeoutMs: Long = 10_000L,
    internal val initialLoadTimeoutMs: Long = 10_000L,
    internal val initialDeadlineMs: Long = 30_000L,
) {
    private val _connection = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val connection: StateFlow<ConnectionState> = _connection.asStateFlow()

    private val _scenes = MutableStateFlow(SceneState())
    val scenes: StateFlow<SceneState> = _scenes.asStateFlow()

    private val _initialLoadComplete = MutableStateFlow(false)
    val initialLoadComplete: StateFlow<Boolean> = _initialLoadComplete.asStateFlow()
    private val _connectionGeneration = MutableStateFlow(0); val connectionGeneration: StateFlow<Int> = _connectionGeneration.asStateFlow()

    private val lock = Any()
    @Volatile private var socket: WebSocket? = null
    private var generation = 0
    private var terminalLatch = false
    private var identified = false
    private var eventVersion = 0L
    private var refreshJob: Job? = null
    private var identifyJob: Job? = null
    private var identifySent = false
    private var refreshDirty = false
    private var refreshWake: CompletableDeferred<Unit>? = null
    @Volatile internal var refreshBackoffWaits = 0
    private var refreshInitial = false
    private var collectionChanging = false
    private var initialDeadlineNs = 0L
    private var malformedStreak = 0
    @Volatile private var currentUrl: String = ""
    private val readerDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val readerBacklogFrames = AtomicInteger(0)
    private val readerBacklogChars = AtomicLong(0)
    private val sendGate = Any()
    private val pending = ConcurrentHashMap<String, Triple<Int, CompletableDeferred<JSONObject>, String>>()
    private var rawSceneNames: Map<String, String> = emptyMap()
    private var programRawName: String? = null
    private var programEventVersion = 0L

    fun connect(url: String, password: String) {
        val gen: Int
        val old: WebSocket?
        val toFail: List<CompletableDeferred<JSONObject>>
        synchronized(lock) {
            generation++; _connectionGeneration.value = generation
            gen = generation
            currentUrl = url
            terminalLatch = false
            identified = false
            collectionChanging = false
            eventVersion = 0L
            initialDeadlineNs = 0L; malformedStreak = 0
            refreshJob?.cancel()
            refreshJob = null
            identifyJob?.cancel()
            identifyJob = null
            identifySent = false
            old = socket
            socket = null
            toFail = pending.values.map { it.second }
            pending.clear()
            clearScenesLocked()
            _connection.value = ConnectionState.Connecting
        }
        try { old?.cancel() } catch (t: Throwable) { } finally {
            toFail.forEach { it.completeExceptionally(ObsRequestException(-1, "Connection closed")) }
        }
        if (hasUserInfo(url)) {
            val failText = "Invalid server address: ${clean(hostPortFor(url))}"
            synchronized(lock) {
                if (gen == generation && !terminalLatch) {
                    terminalLatch = true
                    clearScenesLocked()
                    _connection.value = ConnectionState.Failed(failText, false)
                }
            }
            return
        }
        val request = try {
            Request.Builder()
                .url(url)
                .header("Sec-WebSocket-Protocol", "obswebsocket.json")
                .build()
        } catch (e: IllegalArgumentException) {
            val failText = "Invalid server address: ${clean(hostPortFor(url))}"
            synchronized(lock) {
                if (gen == generation && !terminalLatch) {
                    terminalLatch = true
                    clearScenesLocked()
                    _connection.value = ConnectionState.Failed(failText, false)
                }
            }
            return
        }
        val ws = try {
            http.newWebSocket(request, Listener(gen, url, password))
        } catch (t: Throwable) {
            val detail = redacted(t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName, url)
            val failText = "Can't connect to ${hostPortFor(url)}: $detail"
            synchronized(lock) {
                if (gen == generation && !terminalLatch) {
                    terminalLatch = true
                    clearScenesLocked()
                    _connection.value = ConnectionState.Failed(failText, false)
                }
            }
            return
        }
        val assigned = synchronized(lock) {
            if (gen == generation && !terminalLatch) { socket = ws; true } else false
        }
        if (!assigned) { try { ws.cancel() } catch (t: Throwable) { }; return }
    }

    private fun launchIdentifyWatchdog(gen: Int, url: String) {
        val watchdog = scope.launch {
            delay(identifyTimeoutMs)
            var toCancel: WebSocket? = null
            synchronized(lock) {
                if (gen == generation && !terminalLatch && !identified &&
                    _connection.value == ConnectionState.Connecting
                ) {
                    terminalLatch = true
                    clearScenesLocked()
                    _connection.value = ConnectionState.Failed("Timed out connecting to ${hostPortFor(url)}", false)
                    toCancel = socket
                    socket = null
                }
            }
            if (toCancel != null) {
                failPending("Connection timed out", gen)
                toCancel?.cancel()
            }
        }
        synchronized(lock) { if (gen == generation) identifyJob = watchdog else watchdog.cancel() }
    }

    fun disconnect() {
        val ws: WebSocket?
        val toFail: List<CompletableDeferred<JSONObject>>
        synchronized(lock) {
            generation++; _connectionGeneration.value = generation
            terminalLatch = false
            identified = false
            refreshJob?.cancel()
            refreshJob = null
            identifyJob?.cancel()
            identifyJob = null
            identifySent = false
            ws = socket
            socket = null
            toFail = pending.values.map { it.second }
            pending.clear()
            clearScenesLocked()
            _connection.value = ConnectionState.Disconnected
        }
        // Graceful close only (OkHttp cancels after its close timeout if unanswered); cancel just when the close could not be enqueued.
        val closed = try { ws?.close(1000, "Client disconnecting") == true } catch (t: Throwable) { false }
        if (ws != null && !closed) { try { ws.cancel() } catch (t: Throwable) { } }
        toFail.forEach { it.completeExceptionally(ObsRequestException(-1, "Disconnected")) }
    }

    fun refresh() {
        synchronized(lock) {
            if (_connection.value is ConnectionState.Connected) launchRefresh(generation, initial = false)
        }
    }

    suspend fun setProgramScene(name: String) {
        request("SetCurrentProgramScene", JSONObject(), sceneKey = "sceneName", sceneDisplay = name)
    }

    suspend fun screenshot(sourceName: String, width: Int): ByteArray? {
        return try {
            val data = request(
                "GetSourceScreenshot",
                JSONObject()
                    .put("imageFormat", "jpg")
                    // obs-websocket GetSourceScreenshot restricts imageWidth to 8..4096 (docs/generated/protocol.md).
                    .put("imageWidth", width.coerceIn(8, 4096))
                    .put("imageCompressionQuality", 70),
                sceneKey = "sourceName", sceneDisplay = sourceName,
            )
            val raw = data.optString("imageData", "")
            if (raw.isEmpty()) null else withContext<ByteArray?>(Dispatchers.Default) {
                val b64 = if (raw.startsWith("data:")) raw.substringAfter(",") else raw
                if (b64.length > MAX_B64_CHARS) null else try {
                    try { Base64.getDecoder().decode(b64) }
                    catch (e: IllegalArgumentException) { Base64.getMimeDecoder().decode(b64) }
                } catch (e: OutOfMemoryError) { null }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    private suspend fun request(type: String, data: JSONObject?, timeoutMs: Long = requestTimeoutMs, sceneKey: String? = null, sceneDisplay: String? = null): JSONObject {
        val callerJob = currentCoroutineContext()[Job]
        val id = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<JSONObject>()
        var payload = ""
        var gen = -1
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        val sock = synchronized(lock) {
            if (callerJob?.isActive == false) throw CancellationException("Cancelled")
            val s = socket
            if (s == null || _connection.value !is ConnectionState.Connected) throw IllegalStateException("Not connected")
            if (collectionChanging) throw ObsRequestException(-1, "Scene collection changing")
            gen = generation
            try {
                if (sceneKey != null && sceneDisplay != null) {
                    val programRaw = programRawName
                    val raw = rawSceneNames[sceneDisplay] ?: programRaw?.takeIf { uniqueDisplayName(it, rawSceneNames) == sceneDisplay } ?: sceneDisplay
                    data?.put(sceneKey, raw)
                }
                val d = JSONObject().put("requestType", type).put("requestId", id)
                if (data != null) d.put("requestData", data)
                payload = JSONObject().put("op", 6).put("d", d).toString()
            } catch (e: Error) { throw ObsRequestException(-1, "Send failed") }
            pending[id] = Triple(gen, deferred, type)
            s
        }
        // Revalidate and send under sendGate (the gate the collection-changing flip takes first), so a
        // request is either enqueued before that flip is processed or refused after it, never sent into a
        // collection change OBS must not receive requests during. Disconnect/connect cancel the socket and
        // never take this gate, so a parked send cannot block them.
        val sent = synchronized(sendGate) {
            synchronized(lock) {
                if (callerJob?.isActive == false) { pending.remove(id); throw CancellationException("Cancelled") }
                val bad = when {
                    socket !== sock || generation != gen || _connection.value !is ConnectionState.Connected -> "Connection closed"
                    collectionChanging -> "Scene collection changing"
                    System.nanoTime() >= deadlineNs -> "Timed out"
                    else -> null
                }
                if (bad != null) { pending.remove(id); throw ObsRequestException(-1, bad) }
            }
            try { sock.send(payload) } catch (e: Exception) { false } catch (e: Error) { pending.remove(id); throw ObsRequestException(-1, "Send failed") }
        }
        if (!sent) {
            pending.remove(id)
            throw ObsRequestException(-1, "Send failed")
        }
        val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime())
        if (remainingMs <= 0) { pending.remove(id); throw ObsRequestException(-1, "Timed out") }
        return try {
            withTimeout(remainingMs) { deferred.await() }
        } catch (e: TimeoutCancellationException) {
            if (callerJob?.isActive == false) throw e
            throw ObsRequestException(-1, "Timed out")
        } finally {
            pending.remove(id)
        }
    }

    private fun enqueueReader(gen: Int, chars: Long, task: () -> Unit) {
        val frames = readerBacklogFrames.incrementAndGet()
        val total = readerBacklogChars.addAndGet(chars)
        if (frames > MAX_QUEUED_FRAMES || total > MAX_QUEUED_CHARS) {
            readerBacklogFrames.decrementAndGet()
            readerBacklogChars.addAndGet(-chars)
            malformedFrame(gen, failNow = true)?.also { failPending("Invalid message", gen); it.cancel() }
            return
        }
        scope.launch(readerDispatcher) {
            try { task() } catch (e: CancellationException) { throw e } catch (t: Throwable) { failReader(gen) } finally {
                readerBacklogFrames.decrementAndGet()
                readerBacklogChars.addAndGet(-chars)
            }
        }
    }

    private fun failReader(gen: Int) {
        var toCancel: WebSocket? = null
        synchronized(lock) {
            if (gen != generation || terminalLatch) return
            terminalLatch = true; identified = false
            toCancel = socket; socket = null
            clearScenesLocked()
            _connection.value = ConnectionState.Failed("Connection failed", false)
        }
        failPending("Connection failed", gen)
        try { toCancel?.cancel() } catch (t: Throwable) { }
    }

    private fun failPending(message: String, onlyGen: Int? = null) {
        val doomed = synchronized(lock) {
            val entries = pending.entries.filter { onlyGen == null || it.value.first == onlyGen }
            entries.forEach { pending.remove(it.key) }
            entries.map { it.value.second }
        }
        doomed.forEach { it.completeExceptionally(ObsRequestException(-1, message)) }
    }

    private fun launchRefresh(gen: Int, initial: Boolean) {
        synchronized(lock) {
            if (gen != generation || terminalLatch) return
            if (initial && initialDeadlineNs == 0L) initialDeadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(initialDeadlineMs)
            if (refreshJob?.isActive == true) {
                refreshDirty = true
                if (initial) refreshInitial = true
                refreshWake?.complete(Unit)
                return
            }
            refreshDirty = false
            refreshInitial = initial
            refreshJob = scope.launch { refreshLoop(gen) }
        }
    }

    private fun freshWake(myJob: Job?): CompletableDeferred<Unit>? {
        return synchronized(lock) {
            if (refreshJob !== myJob || refreshDirty) null else {
                val wake = CompletableDeferred<Unit>()
                refreshDirty = true; refreshWake = wake
                wake
            }
        }
    }

    private suspend fun refreshLoop(gen: Int) {
        var failures = 0
        while (true) {
            val wake = CompletableDeferred<Unit>()
            val topJob = currentCoroutineContext()[Job]
            synchronized(lock) { if (refreshJob === topJob) { refreshWake = wake; refreshDirty = false } }
            val initial = synchronized(lock) { refreshInitial }
            var success = false
            try {
                refreshScenes(gen, if (initial) initialLoadTimeoutMs else requestTimeoutMs,
                    synchronized(lock) { if (initial) initialDeadlineNs else 0L })
                failures = 0
                success = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val (stale, paused) = synchronized(lock) {
                    (gen != generation || terminalLatch || _connection.value !is ConnectionState.Connected) to
                        (collectionChanging || isCollectionChangingFailure(e) || isNotReadyFailure(e))
                }
                if (initial && !stale && !paused) {
                    failInitialLoad(gen, e)
                } else if (!stale && paused) {
                    val deadlineNs = synchronized(lock) { initialDeadlineNs }
                    if (initial && deadlineNs != 0L && System.nanoTime() >= deadlineNs) {
                        failInitialLoad(gen, ObsRequestException(-1, "Timed out loading scene list"))
                    } else {
                        val myJob = currentCoroutineContext()[Job]
                        val waitWake = freshWake(myJob)
                        if (waitWake != null) {
                            val remainingMs = if (initial && deadlineNs != 0L)
                                (TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime())).coerceAtLeast(1L) else 1_000L
                            try { withTimeout(minOf(1_000L, remainingMs)) { waitWake.await() } } catch (e: TimeoutCancellationException) { }
                        }
                    }
                } else if (!stale) {
                    failures++
                    if (failures >= 5) {
                        failInitialLoad(gen, e)
                    } else {
                        val myJob = currentCoroutineContext()[Job]
                        val waitWake = freshWake(myJob)
                        if (waitWake != null) {
                            refreshBackoffWaits++
                            val backoff = when (failures) { 1 -> 1_000L; 2 -> 2_000L; 3 -> 5_000L; else -> 10_000L }
                            try { withTimeout(backoff) { waitWake.await() } } catch (e: TimeoutCancellationException) { }
                        }
                    }
                }
            } catch (e: Error) {
                failInitialLoad(gen, ObsRequestException(-1, e.message?.takeIf { it.isNotBlank() } ?: "Error loading scene list"))
            }
            val myJob = currentCoroutineContext()[Job]
            val again = synchronized(lock) {
                if (refreshJob !== myJob || gen != generation) {
                    false
                } else if (terminalLatch) {
                    refreshJob = null
                    refreshDirty = false
                    refreshInitial = false
                    false
                } else {
                    if (success) refreshInitial = false
                    if (!refreshDirty && !refreshInitial) {
                        refreshJob = null
                        false
                    } else {
                        refreshDirty = false
                        true
                    }
                }
            }
            if (!again) return
        }
    }

    private fun failInitialLoad(gen: Int, e: Exception) {
        val reason = redacted(e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName, currentUrl)
        val ws: WebSocket?
        synchronized(lock) {
            if (gen != generation || terminalLatch) return
            terminalLatch = true
            ws = socket
            socket = null
            clearScenesLocked()
            _connection.value = ConnectionState.Failed("Couldn't load the scene list: $reason", false)
        }
        failPending("Couldn't load the scene list", gen)
        try { ws?.cancel() } catch (t: Throwable) { }
    }

    private suspend fun refreshScenes(gen: Int, timeoutMs: Long, deadlineNs: Long = 0L) {
        var stale = 0
        while (true) {
            val remainingMs = if (deadlineNs == 0L) timeoutMs else TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime())
            if (deadlineNs != 0L && remainingMs <= 0) throw ObsRequestException(-1, "Timed out loading scene list")
            val versionAtRequest = synchronized(lock) {
                if (gen != generation || terminalLatch) throw CancellationException("Stale connection")
                eventVersion
            }
            val data = request("GetSceneList", null, minOf(timeoutMs, remainingMs))
            val scenesArr = data.optJSONArray("scenes") ?: throw ObsRequestException(-1, "Missing scenes in scene list response")
            val programRaw = if (data.isNull("currentProgramSceneName")) null
                else data.optString("currentProgramSceneName").ifEmpty { null }
            val (sceneNames, rawMap) = parseSceneNames(scenesArr)
            val program = programRaw?.let { uniqueDisplayName(it, rawMap) }
            val snapshot = SceneState(sceneNames, program)
            val rawWithProgram = if (program != null && programRaw != null) rawMap + (program to programRaw) else rawMap
            val done = synchronized(lock) {
                when {
                    gen != generation || terminalLatch -> true
                    eventVersion == versionAtRequest || (deadlineNs == 0L && ++stale >= 5) -> {
                        if (eventVersion != versionAtRequest) refreshDirty = true
                        val keepRaw = programRawName?.takeIf { programEventVersion > versionAtRequest && it in rawMap.values }
                        val keepDisplay = keepRaw?.let { uniqueDisplayName(it, rawMap) }
                        _scenes.value = if (keepDisplay != null) snapshot.copy(programScene = keepDisplay) else snapshot
                        rawSceneNames = if (keepRaw != null && keepDisplay != null) rawMap + (keepDisplay to keepRaw) else rawWithProgram
                        programRawName = keepRaw ?: programRaw
                        _initialLoadComplete.value = true
                        true
                    }
                    else -> false
                }
            }
            if (done) return
            // Stale reply (event arrived mid-request) is not a failure: retry while the initial deadline lasts; a later refresh accepts after 5 stale replies.
            delay(150)
        }
    }

    private fun clearScenesLocked() {
        _scenes.value = SceneState()
        rawSceneNames = emptyMap()
        programRawName = null
        programEventVersion = 0L
        _initialLoadComplete.value = false
    }

    private fun clean(text: String): String = text.replace(WS_RUN, " ").replace(CTRL_FMT, "").trim().take(200)

    private fun redacted(text: String, url: String): String {
        val hp = hostPortFor(url)
        val replaced = if (url.isEmpty()) text else text.replace(url, hp)
        // Replace each whitespace-delimited token containing :// by scanning for the
        // separator (linear); a \S+://\S+ regex backtracks quadratically on a long
        // token with no separator, which a hostile server comment can supply.
        val sb = StringBuilder(replaced.length)
        var pos = 0
        while (true) {
            val sep = replaced.indexOf("://", pos)
            if (sep < 0) { sb.append(replaced, pos, replaced.length); break }
            var start = sep
            while (start > pos && !replaced[start - 1].isWhitespace()) start--
            var end = sep + 3
            while (end < replaced.length && !replaced[end].isWhitespace()) end++
            if (start == sep || end == sep + 3) { sb.append(replaced, pos, sep + 3); pos = sep + 3; continue }
            sb.append(replaced, pos, start); sb.append(hp); pos = end
        }
        return clean(sb.toString())
    }

    private fun malformedFrame(gen: Int, failNow: Boolean = false): WebSocket? {
        var toCancel: WebSocket? = null
        synchronized(lock) {
            if (gen != generation || terminalLatch || (!identified && !failNow)) return null
            if (failNow || ++malformedStreak >= 3) {
                terminalLatch = true; identified = false; malformedStreak = 0
                toCancel = socket; socket = null; clearScenesLocked()
                _connection.value = ConnectionState.Failed("Server sent invalid messages", false)
            }
        }
        return toCancel
    }

    private fun sanitizeSceneName(raw: String): String {
        val sb = StringBuilder(256)
        var i = 0; var scanned = 0
        while (i < raw.length && sb.length < 256 && scanned < 4096) {
            scanned++; val cp = Character.codePointAt(raw, i); i += Character.charCount(cp)
            val t = Character.getType(cp)
            if (t != Character.CONTROL.toInt() && t != Character.FORMAT.toInt()) sb.appendCodePoint(cp)
        }
        if (sb.length <= 256) return sb.toString()
        val cut = sb.substring(0, 256) // only reachable at 257, a supplementary char straddling the cut
        return if (cut.last().isHighSurrogate()) cut.dropLast(1) else cut
    }

    private fun uniqueDisplayName(raw: String, taken: Map<String, String>, takenNames: Set<String> = taken.keys, byRaw: MutableMap<String, String>? = null, nextSuffix: MutableMap<String, Int>? = null): String? {
        byRaw?.get(raw)?.let { return it }
        if (byRaw == null) taken.entries.firstOrNull { it.value == raw }?.let { return it.key }
        val base = sanitizeSceneName(raw).ifEmpty { "(unnamed scene)" }
        var display = base
        if (display in takenNames) {
            var n = nextSuffix?.getOrDefault(base, 2) ?: 2
            display = "$base (${n++})"
            while (display in takenNames) display = "$base (${n++})"
            nextSuffix?.put(base, n)
        }
        return display
    }

    private fun parseSceneNames(arr: JSONArray?): Pair<List<String>, Map<String, String>> {
        if (arr == null) return emptyList<String>() to emptyMap()
        val pairs = mutableListOf<Pair<String, Int>>()
        for (i in 0 until minOf(arr.length(), 10_000)) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("sceneName")
            if (name.isNotEmpty() && !name.contains("(hidden)")) pairs += name to o.optInt("sceneIndex", 0)
        }
        val rawByDisplay = linkedMapOf<String, String>()
        val takenNames = HashSet<String>(); val displayByRaw = mutableMapOf<String, String>(); val nextSuffix = mutableMapOf<String, Int>()
        for ((raw, _) in pairs.sortedByDescending { it.second }) {
            val display = uniqueDisplayName(raw, rawByDisplay, takenNames, displayByRaw, nextSuffix) ?: continue
            if (displayByRaw.putIfAbsent(raw, display) == null) { takenNames.add(display); rawByDisplay[display] = raw }
        }
        return rawByDisplay.keys.toList() to rawByDisplay
    }

    private fun closeMessage(code: Int, reason: String, url: String): String {
        val meaning = when (code) {
            4000 -> "Unknown reason"
            4002 -> "Message decode error"
            4003 -> "Missing data field"
            4004 -> "Invalid data field type"
            4005 -> "Invalid data field value"
            4006 -> "Unknown op code"
            4007 -> "Not identified"
            4008 -> "Already identified"
            4010 -> "Unsupported RPC version"
            4011 -> "Session invalidated"
            4012 -> "Unsupported feature"
            else -> redacted(reason, url).takeIf { it.isNotBlank() } ?: "Connection closed"
        }
        return "Connection closed ($code): $meaning"
    }

    private data class HelloAction(val sendPayload: String? = null, val closeReason: String? = null, val failPendingMessage: String? = null)

    private inner class Listener(private val gen: Int, private val capturedUrl: String, private val capturedPassword: String) : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            val negotiated = response.header("Sec-WebSocket-Protocol")?.trim()
            if (!negotiated.isNullOrEmpty() && negotiated != "obswebsocket.json") {
                malformedFrame(gen, failNow = true)?.also { failPending("Invalid message", gen); it.cancel() }
                return
            }
            val ok = synchronized(lock) { if (gen == generation && !terminalLatch) { socket = webSocket; true } else false }
            // Start the identify budget only after the handshake: OkHttp's connectTimeout bounds the
            // handshake itself, so the two deadlines no longer race to the same expiry.
            if (ok) launchIdentifyWatchdog(gen, capturedUrl)
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (synchronized(lock) { gen != generation || terminalLatch }) return
            enqueueReader(gen, bytes.size.toLong()) {
                malformedFrame(gen, failNow = true)?.also { failPending("Invalid message", gen); it.cancel() }
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            // Drop stale/terminal generations and bound the backlog synchronously, before queueing,
            // so retained server input cannot grow past the parse speed. Parsing stays off this thread.
            if (synchronized(lock) { gen != generation || terminalLatch }) return
            enqueueReader(gen, text.length.toLong()) { handleTextMessage(webSocket, text) }
        }

        private fun handleTextMessage(webSocket: WebSocket, text: String) {
            // Stale generations queued before a reconnect are dropped here, before any parsing.
            synchronized(lock) { if (gen != generation || terminalLatch) return }
            if (text.length > MAX_FRAME_CHARS) {
                var deferred: CompletableDeferred<JSONObject>? = null
                if (text.length <= MAX_EXEMPT_FRAME_CHARS) {
                    val d = try {
                        val msg = JSONObject(text)
                        if (msg.optInt("op", -1) == 7) msg.optJSONObject("d") else null
                    } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null } catch (e: StackOverflowError) { null }
                    if (d?.optString("requestType") == "GetSourceScreenshot") {
                        val rid = d.optString("requestId")
                        if (rid.isNotEmpty()) deferred = synchronized(lock) {
                            val p = pending[rid]; if (p != null && p.first == gen) { pending.remove(rid); p.second } else null
                        }
                    }
                } else {
                    // Above the exempt cap: scan every "requestId" in the frame (key order is not
                    // guaranteed; real OBS emits requestId before requestType) for a pending screenshot.
                    var searchFrom = 0
                    while (deferred == null) {
                        val ridKey = text.indexOf("\"requestId\"", searchFrom)
                        if (ridKey < 0) break
                        var i = ridKey + "\"requestId\"".length
                        while (i < text.length && (text[i] == ' ' || text[i] == ':' || text[i] == '\t')) i++
                        if (i < text.length && text[i] == '"') {
                            val end = text.indexOf('"', i + 1)
                            if (end > i + 1) {
                                val rid = text.substring(i + 1, end)
                                deferred = synchronized(lock) {
                                    val p = pending[rid]
                                    if (p != null && p.first == gen && p.third == "GetSourceScreenshot") { pending.remove(rid); p.second } else null
                                }
                            }
                        }
                        searchFrom = ridKey + 1
                    }
                }
                if (deferred != null) {
                    synchronized(lock) { if (gen == generation && !terminalLatch) malformedStreak = 0 }
                    deferred?.completeExceptionally(ObsRequestException(-1, "Message too large"))
                    return
                }
                var toCancel: WebSocket? = null
                synchronized(lock) {
                    if (gen == generation && !terminalLatch) {
                        terminalLatch = true; identified = false
                        toCancel = socket; socket = null
                        clearScenesLocked()
                        _connection.value = ConnectionState.Failed("Server sent a message that is too large", false)
                    }
                }
                if (toCancel != null) {
                    failPending("Message too large", gen)
                    toCancel?.cancel()
                }
                return
            }
            val msg: JSONObject? = try { JSONObject(text) } catch (e: OutOfMemoryError) {
                malformedFrame(gen, failNow = true)?.also { failPending("Invalid message", gen); it.cancel() }
                return
            } catch (e: Exception) { null } catch (e: StackOverflowError) { null }
            val d = msg?.optJSONObject("d")
            if (msg == null || d == null) {
                malformedFrame(gen)?.also { failPending("Invalid message", gen); it.cancel() }
                return
            }
            var parsedScenes: Pair<List<String>, Map<String, String>>? = null
            var preAuth: String? = null
            if (msg.optInt("op", -1) == 5 && d.optString("eventType") == "SceneListChanged") {
                val canParse = synchronized(lock) { gen == generation && !terminalLatch && identified }
                if (canParse) parsedScenes = d.optJSONObject("eventData")?.optJSONArray("scenes")?.let { parseSceneNames(it) }
            } else if (msg.optInt("op", -1) == 0) {
                val a = d.optJSONObject("authentication"); val s = a?.opt("salt") as? String; val c = a?.opt("challenge") as? String
                val canAuth = synchronized(lock) { gen == generation && !terminalLatch && !identifySent }
                if (canAuth && capturedPassword.isNotEmpty() && !s.isNullOrEmpty() && s.length <= MAX_AUTH_CHARS && !c.isNullOrEmpty() && c.length <= MAX_AUTH_CHARS) preAuth = authResponse(capturedPassword, s, c)
            }
            if (msg.optInt("op", -1) == 5 && d.optString("eventType") == "CurrentSceneCollectionChanging") {
                // Flip under sendGate then lock (the order sends take), so no send can slip in after it.
                synchronized(sendGate) {
                    synchronized(lock) {
                        if (gen != generation || terminalLatch) return
                        malformedStreak = 0
                        if (!identified) return
                        collectionChanging = true
                        eventVersion++
                        clearScenesLocked()
                    }
                }
                return
            }
            val snap = synchronized(lock) { rawSceneNames to programRawName }; var progSnap: String? = null; var listSnap: String? = null
            if (msg.optInt("op", -1) == 5) when (d.optString("eventType")) {
                "CurrentProgramSceneChanged" -> d.optJSONObject("eventData")?.optString("sceneName")?.takeIf { it.isNotEmpty() }?.let { progSnap = uniqueDisplayName(it, snap.first) }
                "SceneListChanged" -> if (parsedScenes != null) listSnap = snap.second?.let { uniqueDisplayName(it, parsedScenes!!.second) }
            }
            val respComment = if (msg.optInt("op", -1) == 7) d.optJSONObject("requestStatus")?.optString("comment", "")?.takeIf { it.isNotBlank() }?.let { redacted(it, capturedUrl) } else null
            var helloAction: HelloAction? = null
            var completion: (() -> Unit)? = null
            synchronized(lock) {
                if (gen != generation || terminalLatch) return
                malformedStreak = 0
                when (msg.optInt("op", -1)) {
                    0 -> helloAction = onHello(d, preAuth)
                    2 -> if (identifySent && !identified) {
                        identified = true
                        identifyJob?.cancel(); identifyJob = null
                        _connection.value = ConnectionState.Connected
                        launchRefresh(gen, initial = true)
                    }
                    5 -> if (identified) onEvent(d, parsedScenes, snap, progSnap, listSnap)
                    7 -> completion = onResponse(d, respComment)
                }
            }
            completion?.invoke()
            helloAction?.let { action ->
                if (action.sendPayload != null) {
                    val sent = try { webSocket.send(action.sendPayload) } catch (e: Exception) { false } catch (e: Error) { false }
                    if (!sent) {
                        var toCancel = false
                        synchronized(lock) { if (gen == generation && !terminalLatch) { terminalLatch = true; clearScenesLocked(); _connection.value = ConnectionState.Failed("Can't connect to ${hostPortFor(capturedUrl)}: send failed", false); toCancel = true } }
                        if (toCancel) { failPending("Connection failed", gen); webSocket.cancel() }
                    }
                } else {
                    try { action.closeReason?.let { webSocket.close(1000, it) } } catch (e: Exception) { } catch (e: Error) { } finally {
                        action.failPendingMessage?.let { failPending(it, gen) }
                    }
                }
            }
        }

        // Lifecycle callbacks go through the same serial queue as text frames, so a close/failure
        // is handled only after every frame received before it has been processed (wire order).
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            enqueueReader(gen, 0) {
                val handled = synchronized(lock) {
                    if (gen != generation || terminalLatch) false else {
                        handleClose(code, reason)
                        true
                    }
                }
                if (handled) {
                    failPending("Connection closed", gen)
                    try { webSocket.close(code, reason) } catch (e: Exception) { }
                }
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            enqueueReader(gen, 0) {
                val handled = synchronized(lock) {
                    if (gen != generation || terminalLatch) false else {
                        handleClose(code, reason)
                        true
                    }
                }
                if (handled) failPending("Connection closed", gen)
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            enqueueReader(gen, 0) {
                val detail = redacted(t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName, capturedUrl)
                val live = synchronized(lock) {
                    if (gen != generation || terminalLatch) false else {
                        terminalLatch = true
                        identified = false
                        socket = null
                        clearScenesLocked()
                        _connection.value = ConnectionState.Failed("Can't connect to ${hostPortFor(capturedUrl)}: $detail", false)
                        true
                    }
                }
                if (live) failPending("Connection failed", gen)
            }
        }

        private fun onHello(d: JSONObject, preAuth: String?): HelloAction? {
            if (identifySent) return null
            identifySent = true
            val auth = d.optJSONObject("authentication")
            if (auth == null && d.has("authentication") && !d.isNull("authentication")) {
                terminalLatch = true; clearScenesLocked()
                _connection.value = ConnectionState.Failed("Server sent invalid authentication data", false)
                return HelloAction(closeReason = "Invalid authentication data", failPendingMessage = "Invalid authentication data")
            }
            if (auth == null && capturedPassword.isNotEmpty()) {
                terminalLatch = true
                clearScenesLocked()
                _connection.value = ConnectionState.Failed("Server did not ask for a password", true)
                return HelloAction(closeReason = "Password not requested", failPendingMessage = "Password not requested")
            }
            val identify = JSONObject().put("rpcVersion", 1).put("eventSubscriptions", 6)
            if (auth != null) {
                if (capturedPassword.isEmpty()) {
                    terminalLatch = true
                    clearScenesLocked()
                    _connection.value = ConnectionState.Failed("Password required", true)
                    return HelloAction(closeReason = "Password required", failPendingMessage = "Password required")
                }
                val salt = auth.opt("salt") as? String
                val challenge = auth.opt("challenge") as? String
                if (salt.isNullOrEmpty() || salt.length > MAX_AUTH_CHARS || challenge.isNullOrEmpty() || challenge.length > MAX_AUTH_CHARS) {
                    terminalLatch = true; clearScenesLocked()
                    _connection.value = ConnectionState.Failed("Server sent invalid authentication data", false)
                    return HelloAction(closeReason = "Invalid authentication data", failPendingMessage = "Invalid authentication data")
                }
                identify.put("authentication", preAuth ?: authResponse(capturedPassword, salt, challenge))
            }
            return HelloAction(sendPayload = JSONObject().put("op", 1).put("d", identify).toString())
        }

        private fun onEvent(d: JSONObject, parsedScenes: Pair<List<String>, Map<String, String>>?, snap: Pair<Map<String, String>, String?>, progSnap: String?, listSnap: String?) {
            val data = d.optJSONObject("eventData")
            when (d.optString("eventType")) {
                "CurrentProgramSceneChanged" -> {
                    val raw = data?.optString("sceneName") ?: ""
                    val display = if (raw.isEmpty()) null else if (rawSceneNames === snap.first) progSnap else uniqueDisplayName(raw, rawSceneNames)
                    if (display != null) {
                        eventVersion++
                        programEventVersion = eventVersion
                        _scenes.update { it.copy(programScene = display) }
                        programRawName = raw
                    }
                }
                "SceneListChanged" -> {
                    if (parsedScenes != null) {
                        eventVersion++
                        val progRaw = programRawName
                        val progDisplay = if (progRaw == snap.second) listSnap else progRaw?.let { uniqueDisplayName(it, parsedScenes.second) }
                        rawSceneNames = if (progRaw != null && progDisplay != null) parsedScenes.second + (progDisplay to progRaw) else parsedScenes.second
                        _scenes.update { it.copy(scenes = parsedScenes.first, programScene = progDisplay ?: it.programScene) }
                    }
                }
                "CurrentSceneCollectionChanged" -> {
                    collectionChanging = false
                    eventVersion++
                    launchRefresh(gen, initial = false)
                }
                "SceneCreated", "SceneRemoved", "SceneNameChanged" -> {
                    eventVersion++
                    launchRefresh(gen, initial = false)
                }
            }
        }

        private fun onResponse(d: JSONObject, preCleanedComment: String?): (() -> Unit)? {
            val deferred = pending.remove(d.optString("requestId"))?.second ?: return null
            val status = d.optJSONObject("requestStatus")
            if (status == null || !status.optBoolean("result", false)) {
                val code = status?.optInt("code", -1) ?: -1
                return { deferred.completeExceptionally(ObsRequestException(code, preCleanedComment ?: "Request failed ($code)")) }
            }
            val data = d.optJSONObject("responseData") ?: JSONObject()
            return { deferred.complete(data) }
        }

        private fun handleClose(code: Int, reason: String = "") {
            terminalLatch = true
            identified = false
            socket = null
            clearScenesLocked()
            _connection.value = when (code) {
                4009 -> ConnectionState.Failed("Wrong password", true)
                4010 -> ConnectionState.Failed("This OBS version speaks an unsupported protocol version.", true)
                4011 -> ConnectionState.Failed("OBS ended this session (kicked). Tap Retry to connect again.", true)
                4012 -> ConnectionState.Failed(closeMessage(code, reason, capturedUrl), true)
                1000 -> ConnectionState.Disconnected
                else -> ConnectionState.Failed(closeMessage(code, reason, capturedUrl), false)
            }
        }
    }

    companion object {
        internal const val MAX_FRAME_CHARS = 8_000_000
        internal const val MAX_EXEMPT_FRAME_CHARS = 8_065_536
        internal const val MAX_B64_CHARS = 8_000_000
        internal const val MAX_AUTH_CHARS = 1024
        internal const val MAX_QUEUED_FRAMES = 32
        internal const val MAX_QUEUED_CHARS = 16_000_000L
        private val WS_RUN = Regex("\\s+"); private val CTRL_FMT = Regex("[\\p{Cc}\\p{Cf}]")

        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .pingInterval(10, TimeUnit.SECONDS)
            .connectTimeout(10, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        internal fun hasUserInfo(url: String): Boolean {
            val uri = try { URI(url) } catch (e: Exception) { null }
            if (uri?.userInfo != null) return true
            val authority = uri?.authority
                ?: url.substringAfter("://", url).substringBefore("/").substringBefore("\\").substringBefore("?").substringBefore("#")
            return authority.contains('@')
        }

        internal fun hostPortFor(url: String): String {
            val uri = try { URI(url) } catch (e: Exception) { null }
            val authority = (uri?.authority ?: url.substringAfter("://", url).substringBefore("/").substringBefore("\\").substringBefore("?").substringBefore("#")).substringAfterLast("@")
            val authorityPort = authority?.let { auth ->
                (if (auth.startsWith("[")) auth.substringAfter("]:", "") else auth.substringAfterLast(":", "")).toIntOrNull()
            }
            val port = uri?.port?.takeIf { it > 0 } ?: authorityPort
                ?: if (uri?.scheme.equals("wss", ignoreCase = true)) 443 else 4455
            val host = uri?.host ?: authority?.let { auth ->
                if (auth.startsWith("[")) auth.substringBefore("]").plus("]")
                else auth.substringBefore(":")
            } ?: url
            val display = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
            return "$display:$port"
        }
    }
}
