package io.github.somecomputerguy.obsremote.obs

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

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

class ObsClient(
    private val scope: CoroutineScope,
    private val http: OkHttpClient = OkHttpClient(),
) {
    private val _connection = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val connection: StateFlow<ConnectionState> = _connection.asStateFlow()

    private val _scenes = MutableStateFlow(SceneState())
    val scenes: StateFlow<SceneState> = _scenes.asStateFlow()

    @Volatile private var socket: WebSocket? = null
    @Volatile private var password: String = ""
    @Volatile private var url: String = ""
    @Volatile private var intentionalClose: Boolean = false
    @Volatile private var terminalFailed: Boolean = false
    private val pending = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()

    fun connect(url: String, password: String) {
        this.url = url
        this.password = password
        intentionalClose = false
        terminalFailed = false
        val old = socket
        socket = null
        old?.cancel()
        failPending("Connection closed")
        _scenes.value = SceneState()
        _connection.value = ConnectionState.Connecting
        val request = Request.Builder()
            .url(url)
            .header("Sec-WebSocket-Protocol", "obswebsocket.json")
            .build()
        socket = http.newWebSocket(request, Listener())
    }

    fun disconnect() {
        intentionalClose = true
        terminalFailed = false
        val ws = socket
        socket = null
        password = ""
        ws?.close(1000, "Client disconnecting")
        failPending("Disconnected")
        _connection.value = ConnectionState.Disconnected
    }

    suspend fun setProgramScene(name: String) {
        request("SetCurrentProgramScene", JSONObject().put("sceneName", name))
    }

    suspend fun screenshot(sourceName: String, width: Int): ByteArray? {
        return try {
            val data = request(
                "GetSourceScreenshot",
                JSONObject()
                    .put("sourceName", sourceName)
                    .put("imageFormat", "jpg")
                    .put("imageWidth", width)
                    .put("imageCompressionQuality", 70),
            )
            val raw = data.optString("imageData", "")
            if (raw.isEmpty()) null else {
                val b64 = if (raw.startsWith("data:")) raw.substringAfter(",") else raw
                try { Base64.getDecoder().decode(b64) }
                catch (e: IllegalArgumentException) { Base64.getMimeDecoder().decode(b64) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    private suspend fun request(type: String, data: JSONObject?): JSONObject {
        val ws = socket
        if (ws == null || _connection.value !is ConnectionState.Connected) {
            throw IllegalStateException("Not connected")
        }
        val id = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<JSONObject>()
        pending[id] = deferred
        val d = JSONObject().put("requestType", type).put("requestId", id)
        if (data != null) d.put("requestData", data)
        if (!ws.send(JSONObject().put("op", 6).put("d", d).toString())) {
            pending.remove(id)
            throw ObsRequestException(-1, "Send failed")
        }
        return try {
            withTimeout(10_000L) { deferred.await() }
        } catch (e: TimeoutCancellationException) {
            pending.remove(id)
            throw ObsRequestException(-1, "Timed out")
        }
    }

    private fun failPending(message: String) {
        val all = pending.values.toList()
        pending.clear()
        all.forEach { it.completeExceptionally(ObsRequestException(-1, message)) }
    }

    private suspend fun refreshScenes() {
        val data = request("GetSceneList", null)
        val program = if (data.isNull("currentProgramSceneName")) null
            else data.optString("currentProgramSceneName").ifEmpty { null }
        _scenes.value = SceneState(parseSceneNames(data.optJSONArray("scenes")), program)
    }

    private fun parseSceneNames(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val pairs = mutableListOf<Pair<String, Int>>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("sceneName")
            if (name.isNotEmpty()) pairs += name to o.optInt("sceneIndex", 0)
        }
        return pairs.sortedByDescending { it.second }.map { it.first }
    }

    private fun hostPort(): String {
        val authority = url.substringAfter("://", url).substringBefore("/").substringAfterLast("@")
        return if (authority.contains(':')) authority else "$authority:4455"
    }

    private fun closeMessage(code: Int, reason: String): String {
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
            else -> reason.takeIf { it.isNotBlank() } ?: "Connection closed"
        }
        return "Connection closed ($code): $meaning"
    }

    private inner class Listener : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            if (webSocket !== socket) return
            val msg = try {
                JSONObject(text)
            } catch (e: Exception) {
                return
            }
            val d = msg.optJSONObject("d") ?: return
            when (msg.optInt("op", -1)) {
                0 -> onHello(webSocket, d)
                2 -> {
                    _connection.value = ConnectionState.Connected
                    scope.launch { runCatching { refreshScenes() } }
                }
                5 -> onEvent(d)
                7 -> onResponse(d)
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            if (webSocket !== socket) return
            webSocket.close(code, reason)
            handleClose(code)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (webSocket !== socket) return
            handleClose(code, reason)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (webSocket !== socket) return
            failPending("Connection failed")
            if (terminalFailed) return
            if (intentionalClose) {
                _connection.value = ConnectionState.Disconnected
                return
            }
            val detail = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
            _connection.value = ConnectionState.Failed("Can't connect to ${hostPort()}: $detail", false)
        }

        private fun onHello(ws: WebSocket, d: JSONObject) {
            val auth = d.optJSONObject("authentication")
            val identify = JSONObject().put("rpcVersion", 1).put("eventSubscriptions", 4)
            if (auth != null) {
                if (password.isEmpty()) {
                    terminalFailed = true
                    _connection.value = ConnectionState.Failed("Password required", true)
                    failPending("Password required")
                    ws.close(1000, "Password required")
                    return
                }
                identify.put(
                    "authentication",
                    authResponse(password, auth.optString("salt"), auth.optString("challenge")),
                )
            }
            ws.send(JSONObject().put("op", 1).put("d", identify).toString())
        }

        private fun onEvent(d: JSONObject) {
            val data = d.optJSONObject("eventData")
            when (d.optString("eventType")) {
                "CurrentProgramSceneChanged" -> {
                    val name = data?.optString("sceneName") ?: ""
                    if (name.isNotEmpty()) _scenes.update { it.copy(programScene = name) }
                }
                "SceneListChanged" -> {
                    if (data != null) {
                        val names = parseSceneNames(data.optJSONArray("scenes"))
                        _scenes.update { it.copy(scenes = names) }
                    }
                }
                "SceneCreated", "SceneRemoved", "SceneNameChanged" -> {
                    scope.launch { runCatching { refreshScenes() } }
                }
            }
        }

        private fun onResponse(d: JSONObject) {
            val deferred = pending.remove(d.optString("requestId")) ?: return
            val status = d.optJSONObject("requestStatus")
            if (status == null || !status.optBoolean("result", false)) {
                val code = status?.optInt("code", -1) ?: -1
                val comment = status?.optString("comment", "")?.ifEmpty { null }
                deferred.completeExceptionally(ObsRequestException(code, comment ?: "Request failed ($code)"))
            } else {
                deferred.complete(d.optJSONObject("responseData") ?: JSONObject())
            }
        }

        private fun handleClose(code: Int, reason: String = "") {
            failPending("Connection closed")
            if (terminalFailed) return
            _connection.value = when {
                intentionalClose -> ConnectionState.Disconnected
                code == 4009 -> ConnectionState.Failed("Wrong password", true)
                code == 1000 -> ConnectionState.Disconnected
                else -> ConnectionState.Failed(closeMessage(code, reason), false)
            }
        }
    }
}
