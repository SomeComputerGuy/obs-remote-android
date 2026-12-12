package io.github.somecomputerguy.obsremote.obs

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.ByteString
import okio.ByteString.Companion.toByteString
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.ServerSocket
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private fun sceneArray(scenes: List<Pair<String, Int>>): JSONArray {
    val arr = JSONArray()
    for ((name, index) in scenes) {
        arr.put(JSONObject().put("sceneName", name).put("sceneIndex", index).put("sceneUuid", "uuid-$name"))
    }
    return arr
}

private class FakeObs(
    var authRequired: Boolean = true,
    var scenes: List<Pair<String, Int>> = listOf("Scene A" to 0, "Scene B" to 1, "Scene C" to 2),
    var programScene: String? = "Scene B",
    var closeAfterIdentify: Int? = null,
    var closeAfterIdentifyReason: String = "closing",
    var sceneListFailComment: String = "boom",
    var failSetCode: Int? = null,
    var holdSetResponse: Boolean = false,
    var holdSceneListResponse: Boolean = false,
    var screenshotBytes: ByteArray = byteArrayOf(10, 20, 30, 40, 50, -1, 0, 127),
    var expectedAuthentication: String? = null,
    var failSceneList: Boolean = false,
    var failNextSceneLists: Int = 0,
    var sendHello: Boolean = true,
    var screenshotData: String? = null,
    var screenshotFail: Boolean = false,
    var authenticationOverride: JSONObject? = null,
    var sendSecondHello: Boolean = false,
    var messagesAfterIdentify: List<String> = emptyList(),
    var omitSetRequestStatus: Boolean = false,
    var setFailComment: String? = null, var omitSceneListData: Boolean = false, var identifyBeforeHello: Boolean = false,
    var nullScenesResponse: Boolean = false, var authenticationRaw: String? = null,
    var holdAllSceneListResponses: Boolean = false,
    var heldSceneListFails: Boolean = false,
    var screenshotRaw: ((String) -> String)? = null,
    var failNextSceneListCode: Int = 600,
    var sendBinaryAfterIdentify: Boolean = false,
) : WebSocketListener() {
    @Volatile var socket: WebSocket? = null
    @Volatile var identify: JSONObject? = null
    @Volatile var identifyCount = 0
    @Volatile var lastSetScene: String? = null
    @Volatile var lastRequestId: String? = null
    @Volatile var lastScreenshot: JSONObject? = null
    val identifyReceived = CompletableDeferred<Unit>()
    val setSceneReceived = CompletableDeferred<Unit>()
    val closedReceived = CompletableDeferred<Unit>()
    val sceneListReceived = CompletableDeferred<Unit>()
    val secondSceneListReceived = CompletableDeferred<Unit>()
    @Volatile var sceneListRequests = 0; @Volatile var sceneListBeforeIdentify = false
    @Volatile var heldSceneListCount = 0
    private val heldSceneLists = mutableListOf<() -> Unit>()

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        webSocket.close(code, reason) // like a real server: answer the peer's close frame
    }

    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
        closedReceived.complete(Unit)
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        closedReceived.complete(Unit)
    }

    override fun onOpen(webSocket: WebSocket, response: Response) {
        socket = webSocket
        if (!sendHello) return
        if (identifyBeforeHello) webSocket.send(JSONObject().put("op", 2).put("d", JSONObject().put("negotiatedRpcVersion", 1)).toString())
        val d = JSONObject()
            .put("obsStudioVersion", "30.2.2")
            .put("obsWebSocketVersion", "5.5.2")
            .put("rpcVersion", 1)
        if (authRequired) {
            val authVal: Any = authenticationRaw ?: authenticationOverride ?: JSONObject().put("challenge", "mychallenge456=").put("salt", "mysalt123=")
            d.put("authentication", authVal)
        }
        val hello = JSONObject().put("op", 0).put("d", d).toString()
        webSocket.send(hello)
        if (sendSecondHello) webSocket.send(hello)
    }

    override fun onMessage(webSocket: WebSocket, text: String) {
        val msg = JSONObject(text)
        val d = msg.optJSONObject("d") ?: return
        when (msg.optInt("op", -1)) {
            1 -> {
                identify = d
                identifyCount++
                identifyReceived.complete(Unit)
                val expected = expectedAuthentication
                if (expected != null && d.optString("authentication") != expected) {
                    webSocket.close(4009, "Authentication failed")
                    return
                }
                val close = closeAfterIdentify
                if (close != null) {
                    webSocket.close(close, closeAfterIdentifyReason)
                    return
                }
                webSocket.send(
                    JSONObject().put("op", 2)
                        .put("d", JSONObject().put("negotiatedRpcVersion", 1)).toString(),
                )
                for (m in messagesAfterIdentify) webSocket.send(m)
                if (sendBinaryAfterIdentify) webSocket.send(byteArrayOf(1, 2, 3).toByteString())
            }
            6 -> onRequest(webSocket, d)
        }
    }

    private fun respond(
        ws: WebSocket, type: String, id: String, ok: Boolean = true, code: Int = 100,
        comment: String? = null, data: JSONObject? = null, includeStatus: Boolean = true,
    ) {
        val status = JSONObject().put("result", ok).put("code", code)
        if (comment != null) status.put("comment", comment)
        val d = JSONObject().put("requestType", type).put("requestId", id)
        if (includeStatus) d.put("requestStatus", status)
        if (data != null) d.put("responseData", data)
        ws.send(JSONObject().put("op", 7).put("d", d).toString())
    }

    private fun onRequest(ws: WebSocket, d: JSONObject) {
        val type = d.optString("requestType")
        val id = d.optString("requestId")
        lastRequestId = id
        val data = d.optJSONObject("requestData")
        when (type) {
            "GetSceneList" -> {
                sceneListRequests++; if (identifyCount == 0) sceneListBeforeIdentify = true
                if (sceneListRequests == 2) secondSceneListReceived.complete(Unit)
                if (omitSceneListData) {
                    respond(ws, type, id)
                } else if (failSceneList || failNextSceneLists > 0) {
                    if (failNextSceneLists > 0) failNextSceneLists--
                    respond(ws, type, id, ok = false, code = failNextSceneListCode, comment = sceneListFailComment)
                } else {
                    val resp = JSONObject()
                        .put("currentProgramSceneName", programScene ?: JSONObject.NULL)
                        .put("scenes", if (nullScenesResponse) JSONObject.NULL else sceneArray(scenes))
                    val sendResp = { if (heldSceneListFails) respond(ws, type, id, ok = false, code = 600, comment = "boom") else respond(ws, type, id, data = resp) }
                    if (holdAllSceneListResponses || (holdSceneListResponse && sceneListRequests == 1)) {
                        synchronized(heldSceneLists) { heldSceneLists += sendResp }
                        heldSceneListCount++
                        sceneListReceived.complete(Unit)
                    } else {
                        sendResp()
                    }
                }
            }
            "SetCurrentProgramScene" -> {
                lastSetScene = data?.optString("sceneName")
                setSceneReceived.complete(Unit)
                if (holdSetResponse) return
                val failCode = failSetCode
                if (omitSetRequestStatus) {
                    respond(ws, type, id, includeStatus = false)
                } else if (failCode != null) {
                    respond(ws, type, id, ok = false, code = failCode, comment = setFailComment ?: "Parameter: sceneName")
                } else {
                    respond(ws, type, id)
                }
            }
            "GetSourceScreenshot" -> {
                lastScreenshot = data
                val w = data?.optInt("imageWidth", -1) ?: -1
                val rawFn = screenshotRaw
                if (rawFn != null) ws.send(rawFn(id)) else if (screenshotFail || w < 8 || w > 4096) {
                    respond(ws, type, id, ok = false, code = 600, comment = "no screenshot")
                } else {
                    val resp = JSONObject().put(
                        "imageData",
                        screenshotData ?: "data:image/jpg;base64," +
                            Base64.getEncoder().encodeToString(screenshotBytes),
                    )
                    respond(ws, type, id, data = resp)
                }
            }
            else -> respond(ws, type, id)
        }
    }

    fun pendingHeldCount(): Int = synchronized(heldSceneLists) { heldSceneLists.size }

    fun releaseHeldSceneList() {
        val held = synchronized(heldSceneLists) { if (heldSceneLists.isEmpty()) null else heldSceneLists.removeAt(0) }
        held?.invoke()
    }

    fun sendEvent(type: String, eventData: JSONObject) {
        val ws = socket ?: return
        val d = JSONObject().put("eventType", type).put("eventIntent", 4).put("eventData", eventData)
        ws.send(JSONObject().put("op", 5).put("d", d).toString())
    }
}

private class GatedWs(val real: WebSocket, val gate: CountDownLatch?, val entered: CountDownLatch, val sendGate: CountDownLatch? = null, val sendEntered: CountDownLatch = CountDownLatch(0)) : WebSocket {
    @Volatile var cancelled = false; @Volatile var throwOnClose = false; @Volatile var throwErrorOnSendFor: String? = null; @Volatile var closeCalled = false
    private val gateUsed = AtomicBoolean(false); private val sendGateUsed = AtomicBoolean(false)
    override fun request() = real.request()
    override fun queueSize() = real.queueSize()
    override fun send(text: String): Boolean {
        if (throwErrorOnSendFor != null && text.contains(throwErrorOnSendFor!!)) throw AssertionError("send boom")
        if (sendGate != null && text.contains("SetCurrentProgramScene") && sendGateUsed.compareAndSet(false, true)) {
            sendEntered.countDown(); if (!sendGate.await(5, TimeUnit.SECONDS)) throw AssertionError("send gate not released")
        }
        return real.send(text)
    }
    override fun send(bytes: ByteString) = real.send(bytes)
    override fun close(code: Int, reason: String?) = if (throwOnClose) throw IllegalArgumentException("bad close code") else { closeCalled = true; real.close(code, reason) }
    override fun cancel() { cancelled = true; if (gate != null && gateUsed.compareAndSet(false, true)) { entered.countDown(); if (!gate.await(5, TimeUnit.SECONDS)) throw AssertionError("cancel gate not released") }; real.cancel() }
}

class ObsClientTest {
    private val servers = mutableListOf<MockWebServer>()
    private val scopes = mutableListOf<CoroutineScope>()
    private val clients = mutableListOf<ObsClient>()

    @After
    fun tearDown() {
        clients.forEach { runCatching { it.disconnect() } }
        scopes.forEach { it.cancel() }
        servers.forEach { runCatching { it.shutdown() } }
    }

    private fun startServer(fake: FakeObs): String {
        val server = MockWebServer()
        server.enqueue(MockResponse().withWebSocketUpgrade(fake))
        servers += server
        return server.url("/").toString().replaceFirst("http://", "ws://")
    }

    private fun newClient(
        requestTimeoutMs: Long = 10_000L,
        identifyTimeoutMs: Long = 10_000L,
        initialDeadlineMs: Long = 30_000L,
    ): ObsClient {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scopes += scope
        return ObsClient(scope, requestTimeoutMs = requestTimeoutMs, identifyTimeoutMs = identifyTimeoutMs, initialDeadlineMs = initialDeadlineMs)
            .also { clients += it }
    }

    private suspend fun awaitConnected(client: ObsClient) {
        withTimeout(5_000) { client.connection.first { it is ConnectionState.Connected } }
    }

    private suspend fun awaitFailed(client: ObsClient, timeoutMs: Long = 5_000): ConnectionState.Failed {
        return withTimeout(timeoutMs) { client.connection.first { it is ConnectionState.Failed } }
            as ConnectionState.Failed
    }

    private suspend fun awaitScenes(client: ObsClient, pred: (SceneState) -> Boolean): SceneState {
        return withTimeout(5_000) { client.scenes.first(pred) }
    }

    private suspend fun staleCycle(fake: FakeObs, client: ObsClient) {
        withTimeout(5_000) { while (fake.pendingHeldCount() == 0 && client.connection.value !is ConnectionState.Failed) kotlinx.coroutines.delay(10) }
        fake.sendEvent("CurrentProgramSceneChanged", JSONObject().put("sceneName", "Scene C")); fake.releaseHeldSceneList()
    }

    @Test
    fun authFlowConnectsAndLoadsScenesDescending() = runBlocking {
        val fake = FakeObs()
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
        awaitConnected(client)
        withTimeout(5_000) { fake.identifyReceived.await() }
        assertEquals("dcZqJ2YGSFz3S+FGqE35p+YQicfUQd4MxuGZgkBqz+w=", fake.identify?.optString("authentication"))
        assertEquals(1, fake.identify?.optInt("rpcVersion"))
        assertEquals(6, fake.identify?.optInt("eventSubscriptions"))
        val state = awaitScenes(client) { it.scenes.isNotEmpty() }
        assertEquals(listOf("Scene C", "Scene B", "Scene A"), state.scenes)
        assertEquals("Scene B", state.programScene)
    }

    @Test
    fun noAuthServerConnectsWithoutAuthenticationField() = runBlocking {
        val fake = FakeObs(authRequired = false)
        val client = newClient()
        client.connect(startServer(fake), "")
        awaitConnected(client)
        withTimeout(5_000) { fake.identifyReceived.await() }
        assertFalse(fake.identify?.has("authentication") ?: true)
    }

    @Test
    fun wrongPasswordFailsWithAuthFailed() = runBlocking {
        // FakeObs verifies the authentication string for "testpassword" and rejects others with 4009.
        val fake = FakeObs(expectedAuthentication = "dcZqJ2YGSFz3S+FGqE35p+YQicfUQd4MxuGZgkBqz+w=")
        val client = newClient()
        client.connect(startServer(fake), "wrongpassword")
        val failed = awaitFailed(client)
        assertTrue(failed.authFailed)
        assertEquals("Wrong password", failed.message)
    }

    @Test
    fun passwordRequiredButEmptyFailsWithoutIdentifyAuth() = runBlocking {
        val fake = FakeObs()
        val client = newClient()
        client.connect(startServer(fake), "")
        val failed = awaitFailed(client)
        assertTrue(failed.authFailed)
        assertEquals("Password required", failed.message)
        assertNull(fake.identify)
    }

    @Test
    fun passwordSetButServerAsksNoAuthFailsWithoutIdentify() = runBlocking {
        val fake = FakeObs(authRequired = false)
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
        val failed = awaitFailed(client)
        assertTrue(failed.authFailed)
        assertEquals("Server did not ask for a password", failed.message)
        assertNull(fake.identify)
        assertEquals(SceneState(), client.scenes.value)
        assertFalse(client.initialLoadComplete.value)
    }

    @Test
    fun eventsUpdateScenes() = runBlocking {
        val fake = FakeObs()
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
        awaitConnected(client)
        awaitScenes(client) { it.programScene == "Scene B" }
        fake.sendEvent("CurrentProgramSceneChanged", JSONObject().put("sceneName", "Scene C"))
        val afterSwitch = awaitScenes(client) { it.programScene == "Scene C" }
        assertEquals("Scene C", afterSwitch.programScene)
        fake.sendEvent(
            "SceneListChanged",
            JSONObject().put("scenes", sceneArray(listOf("Alpha" to 0, "Beta" to 1, "Nested (hidden)" to 2))),
        )
        val afterList = awaitScenes(client) { it.scenes == listOf("Beta", "Alpha") }
        assertEquals(listOf("Beta", "Alpha"), afterList.scenes)
        assertEquals("Scene C", afterList.programScene)
    }

    @Test
    fun setProgramSceneSendsAndFailureThrowsCode() = runBlocking {
        val fake = FakeObs()
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
        awaitConnected(client)
        client.setProgramScene("Scene A")
        withTimeout(5_000) { fake.setSceneReceived.await() }
        assertEquals("Scene A", fake.lastSetScene)

        val fake2 = FakeObs(failSetCode = 608)
        val client2 = newClient()
        client2.connect(startServer(fake2), "testpassword")
        awaitConnected(client2)
        try {
            client2.setProgramScene("Nope")
            fail("expected ObsRequestException")
        } catch (e: ObsRequestException) {
            assertEquals(608, e.code)
            assertEquals("Parameter: sceneName", e.message)
        }
    }

    @Test
    fun screenshotReturnsDecodedBytesAndNullWhenNotConnected() = runBlocking {
        val fake = FakeObs()
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
        awaitConnected(client)
        val bytes = client.screenshot("Scene B", 640)
        assertArrayEquals(fake.screenshotBytes, bytes)
        assertEquals("Scene B", fake.lastScreenshot?.optString("sourceName"))
        assertEquals("jpg", fake.lastScreenshot?.optString("imageFormat"))
        assertEquals(640, fake.lastScreenshot?.optInt("imageWidth"))
        assertEquals(70, fake.lastScreenshot?.optInt("imageCompressionQuality"))
        val offline = newClient()
        assertNull(offline.screenshot("Scene B", 640))
    }

    @Test
    fun pendingRequestFailsWhenServerClosesSocket() = runBlocking {
        val fake = FakeObs(holdSetResponse = true)
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
        awaitConnected(client)
        val result = async { runCatching { client.setProgramScene("Scene A") } }
        withTimeout(5_000) { fake.setSceneReceived.await() }
        assertTrue(fake.socket?.close(1000, "bye") ?: false)
        val r = withTimeout(2_000) { result.await() }
        assertTrue(r.isFailure)
        assertTrue(r.exceptionOrNull() is ObsRequestException)
        assertEquals("Connection closed", r.exceptionOrNull()?.message)
        withTimeout(5_000) { client.connection.first { it !is ConnectionState.Connected } }
        Unit
    }

    @Test
    fun unreachableServerFailsWithoutAuthFailed() = runBlocking {
        val probe = ServerSocket(0, 0)
        val port = probe.localPort
        val client = newClient()
        try {
            client.connect("ws://127.0.0.1:$port/", "")
        } finally {
            probe.close()
        }
        val failed = awaitFailed(client, timeoutMs = 20_000)
        assertFalse(failed.authFailed)
        assertTrue(failed.message.startsWith("Can't connect to 127.0.0.1:$port"))
    }

    @Test
    fun hostPortForUsesSchemeDefaultsAndBracketsIpv6() {
        assertEquals("h:4455", ObsClient.hostPortFor("ws://h"))
        assertEquals("h:443", ObsClient.hostPortFor("wss://h"))
        assertEquals("[fd00::1]:4455", ObsClient.hostPortFor("ws://[fd00::1]:4455"))
        assertEquals("h:8443", ObsClient.hostPortFor("wss://h:8443/"))
        assertEquals("h:4455", ObsClient.hostPortFor("ws://user:pass@h"))
        assertEquals("h:8443", ObsClient.hostPortFor("wss://user:pass@h:8443/"))
        assertEquals("[fd00::1]:4455", ObsClient.hostPortFor("ws://[fd00::1]"))
        assertEquals("[fd00::1]:443", ObsClient.hostPortFor("wss://user@[fd00::1]/"))
        assertEquals("my_host:4456", ObsClient.hostPortFor("ws://user:pass@my_host:4456/"))
    }

    @Test
    fun wssUnreachableMessageUsesExplicitPort() = runBlocking {
        val probe = ServerSocket(0, 0)
        val port = probe.localPort
        val client = newClient()
        try {
            client.connect("wss://127.0.0.1:$port/", "")
        } finally {
            probe.close()
        }
        val failed = awaitFailed(client, timeoutMs = 20_000)
        assertFalse(failed.authFailed)
        assertTrue(failed.message.startsWith("Can't connect to 127.0.0.1:$port"))
    }

    @Test
    fun invalidUrlFailsWithoutCrashing() = runBlocking {
        val client = newClient()
        client.connect("ws://[fe80::1%25wlan0]:4455/", "")
        val failed = awaitFailed(client)
        assertFalse(failed.authFailed)
        assertTrue(failed.message.startsWith("Invalid server address:"))
    }

    @Test
    fun failedFirstSceneListFailsConnection() = runBlocking {
        val fake = FakeObs(failSceneList = true)
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
        val failed = awaitFailed(client)
        assertFalse(failed.authFailed)
        assertTrue(failed.message.startsWith("Couldn't load the scene list:"))
        assertEquals(SceneState(), client.scenes.value)
        val fake2 = FakeObs(omitSceneListData = true); val client2 = newClient()
        client2.connect(startServer(fake2), "testpassword"); val failed2 = awaitFailed(client2)
        assertTrue(failed2.message.startsWith("Couldn't load the scene list: Missing scenes"))
    }

    @Test
    fun handshakeWatchdogFailsWhenHelloNeverArrives() = runBlocking {
        val fake = FakeObs(sendHello = false)
        val client = newClient(identifyTimeoutMs = 300)
        client.connect(startServer(fake), "testpassword")
        val failed = awaitFailed(client)
        assertFalse(failed.authFailed)
        assertTrue(failed.message.contains("Timed out connecting"))
    }

    @Test
    fun close4011And4010And4012AreTerminal() = runBlocking {
        for ((code, message) in listOf(
            4011 to "OBS ended this session (kicked). Tap Retry to connect again.",
            4010 to "This OBS version speaks an unsupported protocol version.",
            4012 to "Connection closed (4012): Unsupported feature",
        )) {
            val fake = FakeObs(closeAfterIdentify = code)
            val client = newClient()
            client.connect(startServer(fake), "testpassword")
            val failed = awaitFailed(client)
            assertTrue(failed.authFailed)
            assertEquals(message, failed.message)
            assertEquals(SceneState(), client.scenes.value)
        }
    }

    @Test
    fun wrongPasswordTerminalStateIsLatched() = runBlocking {
        val fake = FakeObs(expectedAuthentication = "dcZqJ2YGSFz3S+FGqE35p+YQicfUQd4MxuGZgkBqz+w=")
        val server = MockWebServer()
        server.enqueue(MockResponse().withWebSocketUpgrade(fake))
        servers += server
        var clientListener: WebSocketListener? = null
        var clientSocket: WebSocket? = null
        val http = object : OkHttpClient() {
            override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
                clientListener = listener
                return super.newWebSocket(request, listener).also { clientSocket = it }
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scopes += scope
        val client = ObsClient(scope, http).also { clients += it }
        client.connect(server.url("/").toString().replaceFirst("http://", "ws://"), "wrongpassword")
        val failed = awaitFailed(client)
        assertEquals("Wrong password", failed.message)
        // A later failure on this socket would overwrite the terminal state if it were not latched.
        clientListener!!.onFailure(clientSocket!!, IOException("boom"), null)
        assertEquals(failed, client.connection.value)
        val fake2 = FakeObs(); server.enqueue(MockResponse().withWebSocketUpgrade(fake2))
        val client2 = ObsClient(scope, http).also { clients += it }
        client2.connect(server.url("/").toString().replaceFirst("http://", "ws://"), "testpassword"); awaitConnected(client2)
        awaitScenes(client2) { it.scenes.isNotEmpty() }
        val bad = GatedWs(clientSocket!!, null, CountDownLatch(0)).apply { throwOnClose = true }
        clientListener!!.onClosing(bad, 1000, "bye")
        withTimeout(5_000) { client2.connection.first { it == ConnectionState.Disconnected } }
        assertEquals(ConnectionState.Disconnected, client2.connection.value)
    }

    @Test
    fun secondConnectReplacesFirstAndStaleCloseIsIgnored() = runBlocking {
        val fake1 = FakeObs()
        val client = newClient()
        client.connect(startServer(fake1), "testpassword")
        awaitConnected(client)
        awaitScenes(client) { it.scenes.isNotEmpty() }
        val fake2 = FakeObs(
            scenes = listOf("Only" to 0),
            programScene = "Only",
        )
        client.connect(startServer(fake2), "testpassword")
        val state = awaitScenes(client) { it.scenes == listOf("Only") }
        assertEquals("Only", state.programScene)
        withTimeout(5_000) { fake1.closedReceived.await() }
        assertTrue(client.connection.value is ConnectionState.Connected)
        assertEquals(listOf("Only"), client.scenes.value.scenes)
    }

    @Test
    fun staleCollectionChangingFromReplacedSocketDoesNotPauseNewConnection() = runBlocking {
        val listeners = mutableListOf<WebSocketListener>()
        val sockets = mutableListOf<WebSocket>()
        val http = object : OkHttpClient() {
            override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
                listeners += listener
                return super.newWebSocket(request, listener).also { sockets += it }
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scopes += scope
        val client = ObsClient(scope, http).also { clients += it }
        client.connect(startServer(FakeObs()), "testpassword")
        awaitConnected(client)
        awaitScenes(client) { it.scenes.isNotEmpty() }
        val fake2 = FakeObs(scenes = listOf("Only" to 0), programScene = "Only")
        client.connect(startServer(fake2), "testpassword")
        assertEquals("Only", awaitScenes(client) { it.scenes == listOf("Only") }.programScene)
        // The replaced socket's reader resuming with a queued Changing frame must not poison the new generation.
        val stale = JSONObject().put("op", 5).put("d", JSONObject()
            .put("eventType", "CurrentSceneCollectionChanging").put("eventIntent", 4)
            .put("eventData", JSONObject().put("sceneCollectionName", "New"))).toString()
        listeners[0].onMessage(sockets[0], stale)
        assertEquals("Only", client.scenes.value.programScene)
        client.setProgramScene("Only")
        assertEquals("Only", fake2.lastSetScene)
        assertArrayEquals(fake2.screenshotBytes, client.screenshot("Only", 640))
        assertTrue(client.connection.value is ConnectionState.Connected)
    }

    @Test fun collectionChangingFailureIdentifiedByCause() {
        assertTrue(isCollectionChangingFailure(ObsRequestException(-1, "Scene collection changing")))
        assertTrue(!isCollectionChangingFailure(ObsRequestException(600, "Scene collection changing")))
        assertTrue(!isCollectionChangingFailure(ObsRequestException(-1, "Timed out")) &&
            !isCollectionChangingFailure(IllegalStateException("Scene collection changing")) &&
            !isCollectionChangingFailure(null))
        assertTrue(isNotReadyFailure(ObsRequestException(207, "OBS is not ready to perform the request.")))
        assertTrue(!isNotReadyFailure(ObsRequestException(600, "boom")) && !isNotReadyFailure(null))
    }

    @Test
    fun disconnectFailsPendingAndLandsInDisconnected() = runBlocking {
        val fake = FakeObs(holdSetResponse = true)
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
        awaitConnected(client)
        val result = async { runCatching { client.setProgramScene("Scene A") } }
        withTimeout(5_000) { fake.setSceneReceived.await() }
        client.disconnect()
        val r = withTimeout(2_000) { result.await() }
        assertTrue(r.isFailure)
        assertEquals("Disconnected", r.exceptionOrNull()?.message)
        assertEquals(ConnectionState.Disconnected, client.connection.value)
        assertEquals(SceneState(), client.scenes.value)
    }

    @Test fun disconnectWithThrowingCloseStillCancelsAndFailsPending() = runBlocking {
        val fake = FakeObs(holdSetResponse = true); var gated: GatedWs? = null
        val http = object : OkHttpClient() {
            override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
                lateinit var w: GatedWs
                val forward = object : WebSocketListener() {
                    override fun onOpen(ws: WebSocket, r: Response) = listener.onOpen(w, r)
                    override fun onMessage(ws: WebSocket, t: String) = listener.onMessage(w, t)
                    override fun onClosing(ws: WebSocket, c: Int, r: String) = listener.onClosing(w, c, r)
                    override fun onClosed(ws: WebSocket, c: Int, r: String) = listener.onClosed(w, c, r); override fun onFailure(ws: WebSocket, t: Throwable, r: Response?) = listener.onFailure(w, t, r)
                }
                w = GatedWs(super.newWebSocket(request, forward), null, CountDownLatch(0)).also { gated = it }; return w
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default); scopes += scope; val client = ObsClient(scope, http).also { clients += it }
        client.connect(startServer(fake), "testpassword"); awaitConnected(client)
        val result = async { runCatching { client.setProgramScene("Scene A") } }
        withTimeout(5_000) { fake.setSceneReceived.await() }
        gated!!.throwOnClose = true; client.disconnect()
        val r = withTimeout(2_000) { result.await() }
        assertTrue(gated!!.cancelled)
        assertTrue(r.isFailure); assertEquals("Disconnected", r.exceptionOrNull()?.message); assertEquals(ConnectionState.Disconnected, client.connection.value)
    }

    @Test
    fun requestTimesOutWithShortTimeoutParam() = runBlocking {
        val fake = FakeObs(holdSetResponse = true)
        val client = newClient(requestTimeoutMs = 300)
        client.connect(startServer(fake), "testpassword")
        awaitConnected(client)
        awaitScenes(client) { it.scenes.isNotEmpty() }
        val result = async { runCatching { client.setProgramScene("Scene A") } }
        withTimeout(5_000) { fake.setSceneReceived.await() }
        val r = withTimeout(2_000) { result.await() }
        assertTrue(r.isFailure)
        assertEquals("Timed out", r.exceptionOrNull()?.message)
    }

    @Test
    fun sceneCreatedEventTriggersRefresh() = runBlocking {
        val fake = FakeObs()
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
        awaitConnected(client)
        awaitScenes(client) { it.programScene == "Scene B" }
        fake.scenes = listOf("Scene A" to 0, "Scene B" to 1, "Scene C" to 2, "Scene D" to 3)
        fake.programScene = "Scene D"
        fake.sendEvent("SceneCreated", JSONObject().put("sceneName", "Scene D"))
        val state = awaitScenes(client) { it.scenes.contains("Scene D") }
        assertEquals(listOf("Scene D", "Scene C", "Scene B", "Scene A"), state.scenes)
        assertEquals("Scene D", state.programScene)
    }

    @Test
    fun sceneCollectionChangedTriggersRefresh() = runBlocking {
        val fake = FakeObs()
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
        awaitConnected(client)
        awaitScenes(client) { it.programScene == "Scene B" }
        assertEquals(6, fake.identify?.optInt("eventSubscriptions"))
        fake.scenes = listOf("New A" to 0, "New B" to 1)
        fake.programScene = "New A"
        fake.sendEvent("CurrentSceneCollectionChanged", JSONObject().put("sceneCollectionName", "New"))
        val state = awaitScenes(client) { it.scenes == listOf("New B", "New A") }
        assertEquals("New A", state.programScene)
    }

    @Test
    fun screenshotPayloadCases() = runBlocking {
        suspend fun shot(data: String?, failResponse: Boolean): ByteArray? {
            val fake = FakeObs(screenshotData = data, screenshotFail = failResponse)
            val client = newClient()
            client.connect(startServer(fake), "testpassword")
            awaitConnected(client)
            return client.screenshot("Scene B", 640)
        }
        val bytes = byteArrayOf(1, 2, 3, 4)
        assertArrayEquals(bytes, shot(Base64.getEncoder().encodeToString(bytes), false))
        assertNull(shot("", false))
        assertNull(shot("====", false))
        assertNull(shot(null, true))
    }

    @Test
    fun staleSceneListSnapshotDiscardedAndReRequested() = runBlocking {
        val fake = FakeObs(holdSceneListResponse = true)
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
        awaitConnected(client)
        withTimeout(5_000) { fake.sceneListReceived.await() }
        fake.programScene = "Scene C"
        fake.sendEvent("CurrentProgramSceneChanged", JSONObject().put("sceneName", "Scene C"))
        awaitScenes(client) { it.programScene == "Scene C" }
        fake.releaseHeldSceneList()
        withTimeout(5_000) { fake.secondSceneListReceived.await() }
        val state = awaitScenes(client) { it.programScene == "Scene C" && it.scenes.isNotEmpty() }
        assertTrue(fake.sceneListRequests >= 2)
        assertEquals(listOf("Scene C", "Scene B", "Scene A"), state.scenes)
        assertEquals("Scene C", state.programScene)
    }

    @Test
    fun watchdogSilentAfterSuccessfulIdentify() = runBlocking {
        val fake = FakeObs()
        val client = newClient(identifyTimeoutMs = 3_000)
        client.connect(startServer(fake), "testpassword")
        val pastDeadline = async { kotlinx.coroutines.delay(3_500) }
        awaitConnected(client)
        val loaded = awaitScenes(client) { it.scenes.isNotEmpty() }
        pastDeadline.await()
        client.setProgramScene(loaded.scenes.first())
        withTimeout(5_000) { fake.setSceneReceived.await() }
        assertEquals(loaded.scenes.first(), fake.lastSetScene)
        assertEquals(ConnectionState.Connected, client.connection.value)
        assertEquals(loaded, client.scenes.value)
        assertEquals(1, fake.identifyCount)
    }

    @Test
    fun scenesClearedAfterServerClose() = runBlocking {
        val fake = FakeObs()
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
        awaitConnected(client)
        awaitScenes(client) { it.scenes.isNotEmpty() }
        assertTrue(fake.socket?.close(1000, "bye") ?: false)
        withTimeout(5_000) { client.connection.first { it !is ConnectionState.Connected } }
        assertEquals(SceneState(), client.scenes.value)
    }

    @Test
    fun refreshFetchesNewSceneListWithoutEvent() = runBlocking {
        val fake = FakeObs()
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
        awaitConnected(client)
        awaitScenes(client) { it.programScene == "Scene B" }
        fake.scenes = listOf("Alpha" to 0, "Beta" to 1)
        fake.programScene = "Alpha"
        client.refresh()
        val state = awaitScenes(client) { it.scenes == listOf("Beta", "Alpha") }
        assertEquals("Alpha", state.programScene)
    }

    @Test
    fun refreshWhileDisconnectedIsNoOp() = runBlocking {
        val fake = FakeObs()
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
        awaitConnected(client)
        awaitScenes(client) { it.scenes.isNotEmpty() }
        client.disconnect()
        assertEquals(ConnectionState.Disconnected, client.connection.value)
        val requests = fake.sceneListRequests
        client.refresh()
        client.connect(startServer(fake), "testpassword")
        awaitConnected(client)
        awaitScenes(client) { it.scenes.isNotEmpty() }
        client.setProgramScene("Scene A")
        withTimeout(5_000) { fake.setSceneReceived.await() }
        assertEquals(requests + 1, fake.sceneListRequests)
        assertEquals(ConnectionState.Connected, client.connection.value)
    }

    @Test
    fun staleConnectTailCannotFailNewerConnection() = runBlocking {
        val fake1 = FakeObs()
        val fake2 = FakeObs(holdSceneListResponse = true)
        val gate = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val wrappers = mutableListOf<GatedWs>()
        val http = object : OkHttpClient() {
            override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
                lateinit var w: GatedWs
                val forward = object : WebSocketListener() {
                    override fun onOpen(ws: WebSocket, r: Response) = listener.onOpen(w, r)
                    override fun onMessage(ws: WebSocket, t: String) = listener.onMessage(w, t)
                    override fun onClosing(ws: WebSocket, c: Int, r: String) = listener.onClosing(w, c, r)
                    override fun onClosed(ws: WebSocket, c: Int, r: String) = listener.onClosed(w, c, r)
                    override fun onFailure(ws: WebSocket, t: Throwable, r: Response?) = listener.onFailure(w, t, r)
                }
                w = GatedWs(super.newWebSocket(request, forward), if (wrappers.isEmpty()) gate else null, entered)
                    .also { wrappers += it }
                return w
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scopes += scope
        val client = ObsClient(scope, http).also { clients += it }
        val url1 = startServer(fake1)
        val url2 = startServer(fake2)
        client.connect(url1, "testpassword")
        awaitConnected(client)
        awaitScenes(client) { it.scenes.isNotEmpty() }
        val stale = async(Dispatchers.Default) { client.connect(url2, "testpassword") }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        client.connect(url2, "testpassword")
        withTimeout(5_000) { fake2.sceneListReceived.await() }
        assertFalse(stale.isCompleted)
        gate.countDown()
        stale.await()
        fake2.releaseHeldSceneList()
        val state = awaitScenes(client) { it.scenes.isNotEmpty() }
        assertEquals(listOf("Scene C", "Scene B", "Scene A"), state.scenes)
        assertTrue(client.connection.value is ConnectionState.Connected)
        assertFalse(wrappers[1].cancelled)
    }

    @Test
    fun collectionChangingPausesRequestsAndChangedRefreshRetries() = runBlocking {
        val fake = FakeObs()
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
        awaitConnected(client)
        awaitScenes(client) { it.programScene == "Scene B" }
        fake.scenes = listOf("New A" to 0, "New B" to 1)
        fake.programScene = "New A"
        fake.sendEvent("CurrentSceneCollectionChanging", JSONObject().put("sceneCollectionName", "New"))
        assertEquals(SceneState(), awaitScenes(client) { it == SceneState() })
        val listRequests = fake.sceneListRequests
        assertNull(client.screenshot("Scene B", 640))
        assertNull(fake.lastScreenshot)
        try { client.setProgramScene("Scene A"); fail("expected ObsRequestException") }
        catch (e: ObsRequestException) { assertEquals("Scene collection changing", e.message) }
        assertEquals(listRequests, fake.sceneListRequests)
        fake.failNextSceneLists = 1
        fake.sendEvent("CurrentSceneCollectionChanged", JSONObject().put("sceneCollectionName", "New"))
        val state = awaitScenes(client) { it.scenes == listOf("New B", "New A") }
        assertEquals("New A", state.programScene)
        assertArrayEquals(fake.screenshotBytes, client.screenshot("New A", 640))
    }

    @Test
    fun malformedMessagesIgnoredAndMissingRequestStatusFailsRequest() = runBlocking {
        val fake = FakeObs(
            omitSetRequestStatus = true,
            messagesAfterIdentify = listOf("not json {{{", JSONObject().put("op", 5).toString(),
                JSONObject().put("op", 99).put("d", JSONObject()).toString()),
        )
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
        awaitConnected(client)
        awaitScenes(client) { it.scenes.isNotEmpty() }
        assertEquals(ConnectionState.Connected, client.connection.value)
        try {
            client.setProgramScene("Scene A")
            fail("expected ObsRequestException")
        } catch (e: ObsRequestException) {
            assertEquals(-1, e.code)
            assertEquals("Request failed (-1)", e.message)
        }
        client.refresh()
        withTimeout(5_000) { fake.secondSceneListReceived.await() }
    }

    @Test
    fun duplicateHelloSendsIdentifyOnlyOnce() = runBlocking {
        val fake = FakeObs(sendSecondHello = true)
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
        awaitConnected(client)
        awaitScenes(client) { it.scenes.isNotEmpty() }
        client.setProgramScene("Scene A")
        withTimeout(5_000) { fake.setSceneReceived.await() }
        assertEquals(1, fake.identifyCount)
    }

    @Test
    fun missingOrNonStringSaltOrChallengeIsProtocolErrorNotAuth() = runBlocking {
        val auths = listOf(JSONObject().put("challenge", "abc="),
            JSONObject().put("challenge", "abc=").put("salt", 123), JSONObject().put("salt", "abc="),
            JSONObject().put("challenge", "abc=").put("salt", "x".repeat(2000)), JSONObject().put("challenge", "x".repeat(2000)).put("salt", "abc="))
        for (auth in auths) {
            val fake = FakeObs(authenticationOverride = auth)
            val client = newClient()
            client.connect(startServer(fake), "testpassword")
            val failed = awaitFailed(client)
            assertFalse(failed.authFailed)
            assertEquals("Server sent invalid authentication data", failed.message)
            assertNull(fake.identify)
        }
    }

    @Test
    fun oversizeFrameFailsConnection() = runBlocking {
        val fake = FakeObs(messagesAfterIdentify = listOf("x".repeat(ObsClient.MAX_FRAME_CHARS + 1)))
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
        val failed = awaitFailed(client)
        assertFalse(failed.authFailed)
        assertEquals("Server sent a message that is too large", failed.message)
    }

    @Test
    fun oversizeScreenshotReturnsNullAndKeepsConnection() = runBlocking {
        val fake = FakeObs(screenshotData = "A".repeat(ObsClient.MAX_B64_CHARS + 1024))
        val client = newClient()
        client.connect(startServer(fake), "testpassword"); awaitConnected(client); awaitScenes(client) { it.scenes.isNotEmpty() }
        assertNull(client.screenshot("Scene B", 4096))
        assertEquals(ConnectionState.Connected, client.connection.value)
        fake.screenshotData = null
        assertArrayEquals(fake.screenshotBytes, client.screenshot("Scene B", 640))
    }

    @Test
    fun redirectResponseIsNotFollowed() = runBlocking {
        val fake = FakeObs()
        val server = MockWebServer().also { servers += it }
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/ws"))
        server.enqueue(MockResponse().withWebSocketUpgrade(fake))
        val client = newClient()
        client.connect(server.url("/").toString().replaceFirst("http://", "ws://"), "testpassword")
        val failed = awaitFailed(client)
        assertFalse(failed.authFailed)
        assertNull(fake.socket)
        assertNull(fake.identify)
    }

    @Test
    fun duplicateSceneNamesAreDeduplicated() = runBlocking {
        val fake = FakeObs(scenes = listOf("A" to 0, "B" to 1, "A" to 2, "Hidden (hidden)" to 3), programScene = "A")
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
        val state = awaitScenes(client) { it.scenes == listOf("A", "B") }
        assertEquals("A", state.programScene)
    }

    @Test
    fun manyScenesAndLongNameRoundTrip() = runBlocking {
        val longName = "L".repeat(300)
        val scenes = (0 until 299).map { "Scene $it" to it } + (longName to 299)
        val fake = FakeObs(scenes = scenes, programScene = longName)
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
        val state = awaitScenes(client) { it.scenes.size == 300 }
        val display = longName.take(256)
        assertEquals(display, state.scenes.first())
        assertEquals(display, state.programScene)
        client.setProgramScene(display)
        withTimeout(5_000) { fake.setSceneReceived.await() }
        assertEquals(longName, fake.lastSetScene)
    }

    @Test
    fun serverCommentIsSingleLineAndTruncated() = runBlocking {
        val fake = FakeObs(failSetCode = 600, setFailComment = "first line\nsecond\t" + "y".repeat(300))
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
        awaitConnected(client)
        try {
            client.setProgramScene("Scene A")
            fail("expected ObsRequestException")
        } catch (e: ObsRequestException) {
            assertTrue(e.message!!.length == 200 && !e.message!!.contains("\n") && e.message!!.startsWith("first line second y"))
        }
    }

    @Test
    fun sendParkedRequestDoesNotBlockDisconnect() = runBlocking {
        val fake = FakeObs(); val sendGate = CountDownLatch(1); val sendEntered = CountDownLatch(1)
        val http = object : OkHttpClient() {
            override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
                lateinit var w: GatedWs
                val forward = object : WebSocketListener() {
                    override fun onOpen(ws: WebSocket, r: Response) = listener.onOpen(w, r)
                    override fun onMessage(ws: WebSocket, t: String) = listener.onMessage(w, t)
                    override fun onClosing(ws: WebSocket, c: Int, r: String) = listener.onClosing(w, c, r)
                    override fun onClosed(ws: WebSocket, c: Int, r: String) = listener.onClosed(w, c, r); override fun onFailure(ws: WebSocket, t: Throwable, r: Response?) = listener.onFailure(w, t, r)
                }
                w = GatedWs(super.newWebSocket(request, forward), null, CountDownLatch(0), sendGate, sendEntered)
                return w
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default); scopes += scope; val client = ObsClient(scope, http).also { clients += it }
        client.connect(startServer(fake), "testpassword"); awaitConnected(client); awaitScenes(client) { it.scenes.isNotEmpty() }
        val pendingReq = async(Dispatchers.Default) { runCatching { client.setProgramScene("Scene A") } }
        assertTrue(sendEntered.await(5, TimeUnit.SECONDS))
        val disc = async(Dispatchers.Default) { client.disconnect() }
        withTimeout(2_000) { disc.await() } // completes while the send is still parked on the gate
        assertEquals(ConnectionState.Disconnected, client.connection.value)
        sendGate.countDown()
        val r = withTimeout(2_000) { pendingReq.await() }
        assertTrue(r.isFailure)
    }

    @Test
    fun collectionChangingWaitsForParkedSendThenApplies() = runBlocking {
        val fake = FakeObs(); val sendGate = CountDownLatch(1); val sendEntered = CountDownLatch(1)
        val http = object : OkHttpClient() {
            override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
                lateinit var w: GatedWs
                val forward = object : WebSocketListener() {
                    override fun onOpen(ws: WebSocket, r: Response) = listener.onOpen(w, r)
                    override fun onMessage(ws: WebSocket, t: String) = listener.onMessage(w, t)
                    override fun onClosing(ws: WebSocket, c: Int, r: String) = listener.onClosing(w, c, r)
                    override fun onClosed(ws: WebSocket, c: Int, r: String) = listener.onClosed(w, c, r); override fun onFailure(ws: WebSocket, t: Throwable, r: Response?) = listener.onFailure(w, t, r)
                }
                w = GatedWs(super.newWebSocket(request, forward), null, CountDownLatch(0), sendGate, sendEntered); return w
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default); scopes += scope; val client = ObsClient(scope, http).also { clients += it }
        try {
            client.connect(startServer(fake), "testpassword"); awaitConnected(client)
            awaitScenes(client) { it.scenes.isNotEmpty() }
            val pendingReq = async(Dispatchers.Default) { runCatching { client.setProgramScene("Scene A") } }
            assertTrue(sendEntered.await(5, TimeUnit.SECONDS))
            fake.sendEvent("CurrentSceneCollectionChanging", JSONObject().put("sceneCollectionName", "New"))
            // The flip waits behind the parked send: the request is enqueued before the flip is processed.
            kotlinx.coroutines.delay(300)
            assertTrue(client.scenes.value.scenes.isNotEmpty())
            sendGate.countDown()
            val r = withTimeout(2_000) { pendingReq.await() }
            assertTrue(!r.isFailure)
            assertEquals("Scene A", fake.lastSetScene)
            assertEquals(SceneState(), awaitScenes(client) { it == SceneState() })
            try { client.setProgramScene("Scene A"); fail("expected ObsRequestException") }
            catch (e: ObsRequestException) { assertEquals("Scene collection changing", e.message) }
        } finally { sendGate.countDown() }
    }

@Test fun expiredSendAfterGateWaitIsNotSent() = runBlocking {
        val fake = FakeObs(); val sendGate = CountDownLatch(1); val sendEntered = CountDownLatch(1)
        val http = object : OkHttpClient() {
            override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
                lateinit var w: GatedWs
                val forward = object : WebSocketListener() {
                    override fun onOpen(ws: WebSocket, r: Response) = listener.onOpen(w, r)
                    override fun onMessage(ws: WebSocket, t: String) = listener.onMessage(w, t)
                    override fun onClosing(ws: WebSocket, c: Int, r: String) = listener.onClosing(w, c, r)
                    override fun onClosed(ws: WebSocket, c: Int, r: String) = listener.onClosed(w, c, r); override fun onFailure(ws: WebSocket, t: Throwable, r: Response?) = listener.onFailure(w, t, r)
                }
                w = GatedWs(super.newWebSocket(request, forward), null, CountDownLatch(0), sendGate, sendEntered); return w
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default); scopes += scope; val client = ObsClient(scope, http, requestTimeoutMs = 1_000).also { clients += it }
        try {
            client.connect(startServer(fake), "testpassword"); awaitConnected(client); awaitScenes(client) { it.scenes.isNotEmpty() }
            val first = async(Dispatchers.Default) { runCatching { client.setProgramScene("Scene A") } }
            assertTrue(sendEntered.await(5, TimeUnit.SECONDS))
            val second = async(Dispatchers.Default) { runCatching { client.setProgramScene("Scene B") } }
            kotlinx.coroutines.delay(1_800) // second's 1s budget expires while it waits on sendGate
            sendGate.countDown()
            assertTrue(withTimeout(5_000) { first.await() }.isFailure)
            val r2 = withTimeout(5_000) { second.await() }
            assertTrue(r2.isFailure); assertEquals("Timed out", r2.exceptionOrNull()?.message)
            assertEquals("Scene A", fake.lastSetScene)
        } finally { sendGate.countDown() }
    }

    @Test
    fun slowOpenStillIdentifiesWithinBudgetAfterOpen() = runBlocking {
        val fake = FakeObs()
        val http = object : OkHttpClient() {
            override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
                lateinit var w: WebSocket
                val forward = object : WebSocketListener() {
                    override fun onOpen(ws: WebSocket, r: Response) { try { Thread.sleep(1_500) } catch (e: InterruptedException) { }; listener.onOpen(w, r) }
                    override fun onMessage(ws: WebSocket, t: String) = listener.onMessage(w, t)
                    override fun onClosing(ws: WebSocket, c: Int, r: String) = listener.onClosing(w, c, r)
                    override fun onClosed(ws: WebSocket, c: Int, r: String) = listener.onClosed(w, c, r); override fun onFailure(ws: WebSocket, t: Throwable, r: Response?) = listener.onFailure(w, t, r)
                }
                w = super.newWebSocket(request, forward); return w
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default); scopes += scope
        val client = ObsClient(scope, http, identifyTimeoutMs = 1_000).also { clients += it }
        client.connect(startServer(fake), "testpassword")
        awaitConnected(client)
        assertTrue(awaitScenes(client) { it.scenes.isNotEmpty() }.scenes.isNotEmpty())
    }

    @Test
    fun identifiedBeforeIdentifyIsIgnoredAndDeepJsonDoesNotCrash() = runBlocking {
        val fake = FakeObs(identifyBeforeHello = true); val client = newClient(requestTimeoutMs = 2_000)
        client.connect(startServer(fake), "testpassword"); awaitConnected(client)
        withTimeout(5_000) { fake.identifyReceived.await() }; awaitScenes(client) { it.scenes.isNotEmpty() }
        assertFalse(fake.sceneListBeforeIdentify)
        assertTrue(fake.socket?.send("[".repeat(500_000) + "]".repeat(500_000)) ?: false)
        try { client.setProgramScene("Scene A") } catch (e: Exception) { fail("deep frame broke the connection: $e") }
        withTimeout(5_000) { fake.setSceneReceived.await() }
        assertEquals(ConnectionState.Connected, client.connection.value)
    }

    @Test fun nullScenesFailsLoadAndNullEventLeavesList() = runBlocking {
        val fake = FakeObs(nullScenesResponse = true); val client = newClient()
        client.connect(startServer(fake), "testpassword"); val failed = awaitFailed(client)
        assertFalse(failed.authFailed); assertFalse(client.initialLoadComplete.value)
        assertTrue(failed.message.startsWith("Couldn't load the scene list: Missing scenes"))
        val fake2 = FakeObs(); val client2 = newClient()
        client2.connect(startServer(fake2), "testpassword"); awaitConnected(client2); awaitScenes(client2) { it.scenes.isNotEmpty() }
        fake2.sendEvent("SceneListChanged", JSONObject().put("scenes", JSONObject.NULL))
        fake2.sendEvent("CurrentProgramSceneChanged", JSONObject().put("sceneName", "Scene C"))
        assertEquals(listOf("Scene C", "Scene B", "Scene A"), awaitScenes(client2) { it.programScene == "Scene C" }.scenes)
    }

    @Test
    fun screenshotWidthClampedToProtocolRange() = runBlocking {
        val fake = FakeObs()
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
        awaitConnected(client)
        assertArrayEquals(fake.screenshotBytes, client.screenshot("Scene B", 1))
        assertEquals(8, fake.lastScreenshot?.optInt("imageWidth"))
        assertArrayEquals(fake.screenshotBytes, client.screenshot("Scene B", 100_000))
        assertEquals(4096, fake.lastScreenshot?.optInt("imageWidth"))
        assertArrayEquals(fake.screenshotBytes, client.screenshot("Scene B", 640))
        assertEquals(640, fake.lastScreenshot?.optInt("imageWidth"))
    }

    @Test
    fun refreshDuringFailureBackoffWakesImmediately() = runBlocking {
        val fake = FakeObs()
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
        awaitConnected(client)
        awaitScenes(client) { it.programScene == "Scene B" }
        val baseline = fake.sceneListRequests
        fake.failSceneList = true
        fake.sendEvent("SceneCreated", JSONObject().put("sceneName", "Scene D"))
        withTimeout(10_000) { while (fake.sceneListRequests < baseline + 3 || client.refreshBackoffWaits < 3) kotlinx.coroutines.delay(10) }
        // refreshBackoffWaits increments only after the fresh backoff wake is published, so the loop is in the 5s wait now.
        fake.failSceneList = false
        fake.scenes = listOf("Scene A" to 0, "Scene B" to 1, "Scene D" to 2)
        fake.programScene = "Scene D"
        fake.sendEvent("SceneCreated", JSONObject().put("sceneName", "Scene D"))
        val state = withTimeout(2_000) { client.scenes.first { it.scenes.contains("Scene D") } }
        assertEquals(listOf("Scene D", "Scene B", "Scene A"), state.scenes)
        assertEquals("Scene D", state.programScene)
    }

    @Test fun helloAuthenticationNotAnObjectIsProtocolError() = runBlocking {
        val fake = FakeObs(authenticationRaw = "required"); val client = newClient()
        client.connect(startServer(fake), "testpassword"); val failed = awaitFailed(client)
        assertFalse(failed.authFailed); assertEquals("Server sent invalid authentication data", failed.message); assertNull(fake.identify)
    }

    @Test fun initialLoadCompleteOnlyAfterSnapshotAndEmptyCompletes() = runBlocking {
        val fake = FakeObs(holdSceneListResponse = true); val client = newClient()
        client.connect(startServer(fake), "testpassword"); awaitConnected(client)
        withTimeout(5_000) { fake.sceneListReceived.await() }; assertFalse(client.initialLoadComplete.value)
        fake.sendEvent("CurrentProgramSceneChanged", JSONObject().put("sceneName", "Scene C"))
        awaitScenes(client) { it.programScene == "Scene C" }
        assertFalse(client.initialLoadComplete.value); assertTrue(client.scenes.value.scenes.isEmpty())
        fake.releaseHeldSceneList(); withTimeout(5_000) { client.initialLoadComplete.first { it } }
        client.disconnect(); assertFalse(client.initialLoadComplete.value)
        val fake2 = FakeObs(scenes = emptyList(), programScene = null); val client2 = newClient()
        client2.connect(startServer(fake2), "testpassword"); awaitConnected(client2)
        withTimeout(5_000) { client2.initialLoadComplete.first { it } }; assertEquals(SceneState(), client2.scenes.value)
    }

    @Test fun initialFailureAfterCollectionPauseStillFails() = runBlocking {
        val fake = FakeObs(holdSceneListResponse = true); val client = newClient()
        client.connect(startServer(fake), "testpassword"); awaitConnected(client)
        withTimeout(5_000) { fake.sceneListReceived.await() }
        fake.sendEvent("CurrentProgramSceneChanged", JSONObject().put("sceneName", "Scene C"))
        awaitScenes(client) { it.programScene == "Scene C" }
        fake.sendEvent("CurrentSceneCollectionChanging", JSONObject().put("sceneCollectionName", "New"))
        assertEquals(SceneState(), awaitScenes(client) { it == SceneState() })
        fake.failNextSceneLists = 1
        val requestsBefore = fake.sceneListRequests
        fake.releaseHeldSceneList()
        fake.sendEvent("CurrentSceneCollectionChanged", JSONObject().put("sceneCollectionName", "New"))
        withTimeout(5_000) { while (fake.sceneListRequests == requestsBefore) kotlinx.coroutines.delay(10) }
        val failed = awaitFailed(client)
        assertFalse(failed.authFailed)
        assertTrue(failed.message.startsWith("Couldn't load the scene list:"))
        assertFalse(client.initialLoadComplete.value)
    }

    @Test fun rapidSceneChangesBeyondStaleCapStillLoad() = runBlocking {
        val fake = FakeObs(holdAllSceneListResponses = true, programScene = "Scene C"); val client = newClient()
        client.connect(startServer(fake), "testpassword"); awaitConnected(client)
        repeat(22) { i ->
            withTimeout(5_000) { while (fake.heldSceneListCount < i + 1) kotlinx.coroutines.delay(10) }
            fake.sendEvent("CurrentProgramSceneChanged", JSONObject().put("sceneName", "Scene C"))
            fake.releaseHeldSceneList()
            withTimeout(5_000) { while (fake.sceneListRequests < i + 2) kotlinx.coroutines.delay(10) }
        }
        withTimeout(5_000) { while (fake.heldSceneListCount < 23) kotlinx.coroutines.delay(10) }
        fake.releaseHeldSceneList()
        withTimeout(5_000) { client.initialLoadComplete.first { it } }
        assertEquals(ConnectionState.Connected, client.connection.value)
        assertEquals(listOf("Scene C", "Scene B", "Scene A"), client.scenes.value.scenes)
        assertEquals("Scene C", client.scenes.value.programScene)
        assertTrue(fake.sceneListRequests > 20)
    }
    @Test fun initialLoadOverallDeadlineEndsEndlessStaleRetries() = runBlocking {
        val fake = FakeObs(holdAllSceneListResponses = true); val client = newClient(initialDeadlineMs = 800)
        client.connect(startServer(fake), "testpassword"); awaitConnected(client)
        withTimeout(6_000) { while (client.connection.value !is ConnectionState.Failed) staleCycle(fake, client) }
        val failed = client.connection.value as ConnectionState.Failed
        assertFalse(failed.authFailed); assertTrue(failed.message.startsWith("Couldn't load the scene list:")); assertFalse(client.initialLoadComplete.value)
    }
    @Test fun nonInitialRefreshIsNotBoundByInitialDeadline() = runBlocking {
        val fake = FakeObs(); val client = newClient(initialDeadlineMs = 900)
        client.connect(startServer(fake), "testpassword"); awaitConnected(client); awaitScenes(client) { it.scenes.isNotEmpty() }
        kotlinx.coroutines.delay(1_000) // the Identified-anchored initial deadline has passed
        fake.holdAllSceneListResponses = true; fake.scenes = listOf("Alpha" to 0, "Beta" to 1); fake.programScene = "Alpha"; client.refresh()
        repeat(3) { staleCycle(fake, client) }
        withTimeout(5_000) { while (fake.pendingHeldCount() == 0) kotlinx.coroutines.delay(10) }
        fake.releaseHeldSceneList()
        assertEquals(listOf("Beta", "Alpha"), awaitScenes(client) { it.scenes == listOf("Beta", "Alpha") }.scenes)
        assertEquals(ConnectionState.Connected, client.connection.value)
    }
    @Test fun nonInitialRefreshAcceptsSnapshotAfterBoundedStaleCycles() = runBlocking {
        val fake = FakeObs(); val client = newClient()
        client.connect(startServer(fake), "testpassword"); awaitConnected(client); awaitScenes(client) { it.scenes.isNotEmpty() }
        fake.holdAllSceneListResponses = true; fake.scenes = listOf("Alpha" to 0, "Beta" to 1); fake.programScene = "Alpha"; val heldBase = fake.heldSceneListCount; client.refresh()
        repeat(5) { staleCycle(fake, client) }
        assertEquals(listOf("Beta", "Alpha"), awaitScenes(client) { it.scenes == listOf("Beta", "Alpha") }.scenes)
        withTimeout(5_000) { while (fake.heldSceneListCount < heldBase + 6) kotlinx.coroutines.delay(10) } // stale-cap accept schedules one fresh pass
        fake.releaseHeldSceneList()
        val requests = fake.sceneListRequests; kotlinx.coroutines.delay(500); assertEquals(requests, fake.sceneListRequests)
        assertEquals(ConnectionState.Connected, client.connection.value)
    }
    @Test fun staleCapAcceptKeepsNewerEventProgram() = runBlocking {
        val fake = FakeObs(); val client = newClient()
        client.connect(startServer(fake), "testpassword"); awaitConnected(client); awaitScenes(client) { it.programScene == "Scene B" }
        fake.scenes = listOf("Scene A" to 0, "Scene B" to 1, "Scene C" to 2, "Scene D" to 3)
        fake.holdAllSceneListResponses = true; client.refresh() // held snapshots still report program Scene B
        repeat(5) { staleCycle(fake, client) } // each sends CurrentProgramSceneChanged to Scene C during a flight
        val state = awaitScenes(client) { it.scenes.contains("Scene D") }
        assertEquals(listOf("Scene D", "Scene C", "Scene B", "Scene A"), state.scenes)
        assertEquals("Scene C", state.programScene)
    }
    @Test fun controlOnlySceneNamesListedAsUniqueUnnamedAndMapped() = runBlocking {
        val raw1 = "‮​"; val raw2 = "‎\u0007"
        val fake = FakeObs(scenes = listOf(raw1 to 0, "Good" to 1, raw2 to 2), programScene = raw1); val client = newClient()
        client.connect(startServer(fake), "testpassword"); awaitConnected(client)
        val state = awaitScenes(client) { it.scenes.size == 3 }
        assertEquals(listOf("(unnamed scene)", "Good", "(unnamed scene) (2)"), state.scenes)
        assertEquals("(unnamed scene) (2)", state.programScene)
        client.setProgramScene("(unnamed scene)"); assertEquals(raw2, fake.lastSetScene)
        client.setProgramScene("(unnamed scene) (2)"); assertEquals(raw1, fake.lastSetScene)
        fake.sendEvent("CurrentProgramSceneChanged", JSONObject().put("sceneName", raw2))
        assertEquals("(unnamed scene)", awaitScenes(client) { it.programScene == "(unnamed scene)" }.programScene)
    }
    @Test fun thirdConsecutiveMalformedFrameFailsGoodFrameResets() = runBlocking {
        val fake = FakeObs(); val client = newClient()
        client.connect(startServer(fake), "testpassword"); awaitConnected(client); awaitScenes(client) { it.scenes.isNotEmpty() }
        fake.socket?.send("not json {{{"); fake.socket?.send("{\"op\":5}")
        fake.sendEvent("CurrentProgramSceneChanged", JSONObject().put("sceneName", "Scene C")); awaitScenes(client) { it.programScene == "Scene C" }
        fake.socket?.send("not json {{{"); fake.socket?.send("{\"op\":5}")
        fake.sendEvent("CurrentProgramSceneChanged", JSONObject().put("sceneName", "Scene B")); awaitScenes(client) { it.programScene == "Scene B" }
        assertEquals(ConnectionState.Connected, client.connection.value)
        repeat(3) { fake.socket?.send("not json {{{") }
        val failed = awaitFailed(client); assertFalse(failed.authFailed); assertEquals("Server sent invalid messages", failed.message)
    }
    @Test fun binaryFrameAfterIdentifyFailsConnection() = runBlocking {
        val fake = FakeObs(sendBinaryAfterIdentify = true); val client = newClient()
        client.connect(startServer(fake), "testpassword")
        val failed = awaitFailed(client); assertFalse(failed.authFailed); assertEquals("Server sent invalid messages", failed.message)
        assertEquals(SceneState(), client.scenes.value)
    }
    @Test fun unsupportedSubprotocolFailsConnection() = runBlocking {
        val fake = FakeObs(sendHello = false); var listener: WebSocketListener? = null; var sock: WebSocket? = null
        val http = object : OkHttpClient() { override fun newWebSocket(r: Request, l: WebSocketListener): WebSocket { listener = l; return super.newWebSocket(r, l).also { sock = it } } }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default); scopes += scope; val client = ObsClient(scope, http).also { clients += it }
        val url = startServer(fake)
        client.connect(url, "testpassword")
        val resp = Response.Builder().request(Request.Builder().url(url).build())
            .protocol(Protocol.HTTP_1_1).code(101).message("Switching Protocols")
            .addHeader("Sec-WebSocket-Protocol", "obswebsocket.msgpack").build()
        listener!!.onOpen(sock!!, resp)
        val failed = awaitFailed(client); assertFalse(failed.authFailed); assertEquals("Server sent invalid messages", failed.message)
    }
    @Test fun notReady207RetriesSceneListInsteadOfFailing() = runBlocking {
        val fake = FakeObs(failNextSceneLists = 2, failNextSceneListCode = 207); val client = newClient()
        client.connect(startServer(fake), "testpassword"); awaitConnected(client)
        val state = awaitScenes(client) { it.scenes.isNotEmpty() }
        assertEquals(listOf("Scene C", "Scene B", "Scene A"), state.scenes)
        assertEquals(ConnectionState.Connected, client.connection.value)
        fake.scenes = listOf("New A" to 0, "New B" to 1); fake.programScene = "New B"; fake.failNextSceneLists = 1
        client.refresh()
        val state2 = awaitScenes(client) { it.scenes == listOf("New B", "New A") }
        assertEquals("New B", state2.programScene)
        assertEquals(ConnectionState.Connected, client.connection.value)
    }
    @Test fun failureTextCleanedTruncatedAndUrlRedacted() = runBlocking {
        val fake = FakeObs(); var listener: WebSocketListener? = null; var sock: WebSocket? = null
        val http = object : OkHttpClient() { override fun newWebSocket(r: Request, l: WebSocketListener): WebSocket { listener = l; return super.newWebSocket(r, l).also { sock = it } } }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default); scopes += scope; val client = ObsClient(scope, http).also { clients += it }
        val url = startServer(fake)
        client.connect(url, "testpassword"); awaitConnected(client); awaitScenes(client) { it.scenes.isNotEmpty() }
        listener!!.onFailure(sock!!, IOException("failed ws://user:secret@127.0.0.1:4455/ " + "x".repeat(300) + "\nsecond"), null)
        val f = awaitFailed(client); val hp = ObsClient.hostPortFor(url)
        assertFalse(f.authFailed); assertFalse(f.message.contains("secret")); assertFalse(f.message.contains("user:"))
        assertFalse(f.message.contains("\n")); assertTrue(f.message.startsWith("Can't connect to $hp: ")); assertTrue(f.message.removePrefix("Can't connect to $hp: ").length <= 200)
        val c2 = newClient(); c2.connect("ws://user:topsecret@h:badport/", ""); val f2 = awaitFailed(c2)
        assertFalse(f2.message.contains("topsecret")); assertTrue(f2.message.contains("h:4455"))
    }
    @Test fun collectionPauseStillFailsAtInitialDeadline() = runBlocking {
        val fake = FakeObs(holdSceneListResponse = true); val client = newClient(initialDeadlineMs = 900)
        client.connect(startServer(fake), "testpassword"); awaitConnected(client)
        withTimeout(5_000) { fake.sceneListReceived.await() }
        fake.sendEvent("CurrentSceneCollectionChanging", JSONObject().put("sceneCollectionName", "New"))
        assertEquals(SceneState(), awaitScenes(client) { it == SceneState() })
        fake.releaseHeldSceneList() // Changed never arrives: the deadline must still fail the load
        val failed = awaitFailed(client); assertFalse(failed.authFailed)
        assertTrue(failed.message.startsWith("Couldn't load the scene list:")); assertFalse(client.initialLoadComplete.value)
    }
    @Test fun postInitialSceneListFailuresFailConnection() = runBlocking {
        val fake = FakeObs(); val client = newClient()
        client.connect(startServer(fake), "testpassword"); awaitConnected(client); awaitScenes(client) { it.scenes.isNotEmpty() }
        fake.failSceneList = true; var seen = fake.sceneListRequests; client.refresh()
        withTimeout(10_000) { while (client.connection.value !is ConnectionState.Failed) {
            if (fake.sceneListRequests > seen) { seen = fake.sceneListRequests; fake.sendEvent("SceneCreated", JSONObject().put("sceneName", "Scene D")) }
            kotlinx.coroutines.delay(10)
        } }
        val failed = client.connection.value as ConnectionState.Failed; assertFalse(failed.authFailed)
        assertTrue(failed.message.startsWith("Couldn't load the scene list:")); assertFalse(client.initialLoadComplete.value)
    }
    @Test fun sceneNamesSanitizedForDisplayButRawSentOnTap() = runBlocking {
        val raw = "Bad‮Name\u0007X"; val rawProgram = "Prog⁦ram\u0001"
        val fake = FakeObs(scenes = listOf(raw to 0, "Good" to 1), programScene = "Good"); val client = newClient()
        client.connect(startServer(fake), "testpassword"); awaitConnected(client)
        val state = awaitScenes(client) { it.scenes == listOf("Good", "BadNameX") }
        client.setProgramScene(state.scenes.first { it == "BadNameX" })
        withTimeout(5_000) { fake.setSceneReceived.await() }; assertEquals(raw, fake.lastSetScene)
        fake.sendEvent("CurrentProgramSceneChanged", JSONObject().put("sceneName", rawProgram))
        assertEquals("Program", awaitScenes(client) { it.programScene == "Program" }.programScene)
        client.screenshot("Program", 640); assertEquals(rawProgram, fake.lastScreenshot?.optString("sourceName"))
    }

    @Test fun collidingSanitizedNamesUniqueTappableAndProgramMapped() = runBlocking {
        val rawB = "Cam‮"
        val fake = FakeObs(scenes = listOf("Cam" to 0, rawB to 1, "Cam (2)" to 2), programScene = "Cam")
        val client = newClient()
        client.connect(startServer(fake), "testpassword"); awaitConnected(client)
        val state = awaitScenes(client) { it.scenes.size == 3 }
        assertEquals(listOf("Cam (2)", "Cam", "Cam (3)"), state.scenes)
        assertEquals("Cam (3)", state.programScene)
        client.setProgramScene("Cam (2)"); assertEquals("Cam (2)", fake.lastSetScene)
        client.setProgramScene("Cam"); assertEquals(rawB, fake.lastSetScene)
        client.setProgramScene("Cam (3)"); assertEquals("Cam", fake.lastSetScene)
        fake.sendEvent("CurrentProgramSceneChanged", JSONObject().put("sceneName", rawB))
        assertEquals("Cam", awaitScenes(client) { it.programScene == "Cam" }.programScene)
        client.setProgramScene("Cam (3)"); assertEquals("Cam", fake.lastSetScene)
    }

    @Test fun manyCollidingSceneNamesGetSequentialSuffixes() = runBlocking {
        val scenes = (0 until 300).map { ("Cam" + "‮".repeat(it)) to it }
        val fake = FakeObs(scenes = scenes, programScene = scenes.last().first)
        val client = newClient(); client.connect(startServer(fake), "testpassword"); awaitConnected(client)
        val state = awaitScenes(client) { it.scenes.size == 300 }
        assertEquals("Cam", state.scenes.first()); assertEquals("Cam (300)", state.scenes.last()); assertEquals("Cam", state.programScene)
    }

    @Test fun deletedAndRecreatedScenesDoNotLeaveStaleProgramDisplay() = runBlocking {
        val rlo = "Cam‮"
        val fake = FakeObs(scenes = listOf("Cam (2)" to 0), programScene = "Cam (2)")
        val client = newClient(); client.connect(startServer(fake), "testpassword"); awaitConnected(client)
        assertEquals(listOf("Cam (2)"), awaitScenes(client) { it.scenes == listOf("Cam (2)") }.scenes) // (a)
        fake.scenes = listOf("Cam" to 1, rlo to 0); fake.programScene = rlo // (b) plain Cam top, CamRLO below
        fake.sendEvent("SceneRemoved", JSONObject().put("sceneName", "Cam (2)"))
        val b = awaitScenes(client) { it.scenes == listOf("Cam", "Cam (2)") }
        assertEquals("Cam (2)", b.programScene)
        fake.scenes = listOf(rlo to 0); fake.programScene = rlo // (c) plain Cam deleted, CamRLO alone is "Cam"
        fake.sendEvent("SceneRemoved", JSONObject().put("sceneName", "Cam"))
        val c = awaitScenes(client) { it.scenes == listOf("Cam") && it.programScene == "Cam" }
        assertEquals("Cam", c.programScene)
        fake.sendEvent("SceneListChanged", JSONObject().put("scenes", sceneArray(listOf("Other" to 1, rlo to 0)))) // (d) add a scene
        awaitScenes(client) { it.scenes == listOf("Other", "Cam") }
        fake.sendEvent("CurrentProgramSceneChanged", JSONObject().put("sceneName", "Other"))
        awaitScenes(client) { it.programScene == "Other" }
        fake.sendEvent("CurrentProgramSceneChanged", JSONObject().put("sceneName", rlo)) // switch back to CamRLO
        val d = awaitScenes(client) { it.programScene == "Cam" }
        assertTrue(d.programScene in d.scenes)
        client.setProgramScene("Cam"); assertEquals(rlo, fake.lastSetScene)
    }

    @Test fun oversizeScreenshotFrameWithoutPendingFailsConnection() = runBlocking {
        val pad = "x".repeat(ObsClient.MAX_FRAME_CHARS + 1)
        val frame = "{\"op\":7,\"d\":{\"requestType\":\"GetSourceScreenshot\",\"requestId\":\"no-such-id\",\"requestStatus\":{\"result\":true,\"code\":100},\"responseData\":{\"imageData\":\"$pad\"}}}"
        val fake = FakeObs(messagesAfterIdentify = listOf(frame)); val client = newClient()
        client.connect(startServer(fake), "testpassword"); val failed = awaitFailed(client)
        assertFalse(failed.authFailed); assertEquals("Server sent a message that is too large", failed.message)
    }

    @Test fun oversizeSpacedScreenshotReturnsNullAndKeepsConnection() = runBlocking {
        val fake = FakeObs(); val client = newClient()
        client.connect(startServer(fake), "testpassword"); awaitConnected(client); awaitScenes(client) { it.scenes.isNotEmpty() }
        val pad = "A".repeat(ObsClient.MAX_B64_CHARS + 1024)
        fake.screenshotRaw = { id -> "{ \"op\" : 7, \"d\" : { \"requestType\" : \"GetSourceScreenshot\", \"requestId\" : \"$id\", \"requestStatus\" : {\"result\":true,\"code\":100}, \"responseData\" : {\"imageData\":\"data:image/jpg;base64,$pad\"} } }" }
        assertNull(client.screenshot("Scene B", 4096)); assertEquals(ConnectionState.Connected, client.connection.value)
        fake.screenshotRaw = null; assertArrayEquals(fake.screenshotBytes, client.screenshot("Scene B", 640))
    }

    @Test fun refreshWakeDuringAttemptRetriesPromptlyAfterFailedAttempt() = runBlocking {
        val fake = FakeObs(); val client = newClient()
        client.connect(startServer(fake), "testpassword"); awaitConnected(client); awaitScenes(client) { it.programScene == "Scene B" }
        fake.holdAllSceneListResponses = true; fake.heldSceneListFails = true; client.refresh()
        withTimeout(5_000) { while (fake.heldSceneListCount < 1) kotlinx.coroutines.delay(10) }
        val requests = fake.sceneListRequests
        fake.sendEvent("SceneCreated", JSONObject().put("sceneName", "Scene D")); fake.releaseHeldSceneList()
        withTimeout(5_000) { while (fake.sceneListRequests <= requests) kotlinx.coroutines.delay(10) }
        assertEquals(0, client.refreshBackoffWaits); assertEquals(ConnectionState.Connected, client.connection.value)
    }

    @Test fun staleCapAcceptThenFreshPassAppliesNewerSceneListChanged() = runBlocking {
        val fake = FakeObs(); val client = newClient()
        client.connect(startServer(fake), "testpassword"); awaitConnected(client); awaitScenes(client) { it.scenes.isNotEmpty() }
        fake.scenes = listOf("Scene A" to 0, "Scene B" to 1); fake.programScene = "Scene B"
        val heldBase = fake.heldSceneListCount; fake.holdAllSceneListResponses = true; client.refresh()
        repeat(4) { staleCycle(fake, client) }
        withTimeout(5_000) { while (fake.heldSceneListCount < heldBase + 5) kotlinx.coroutines.delay(10) }
        fake.scenes = listOf("Scene A" to 0, "Scene B" to 1, "Scene D" to 2); fake.programScene = "Scene D"
        fake.sendEvent("SceneListChanged", JSONObject().put("scenes", sceneArray(fake.scenes)))
        awaitScenes(client) { it.scenes == listOf("Scene D", "Scene B", "Scene A") }
        fake.releaseHeldSceneList() // fifth response still carries the pre-event list; the cap accept must schedule a fresh pass
        withTimeout(5_000) { while (fake.heldSceneListCount < heldBase + 6) kotlinx.coroutines.delay(10) }
        fake.releaseHeldSceneList()
        assertEquals(listOf("Scene D", "Scene B", "Scene A"), awaitScenes(client) { it.scenes == listOf("Scene D", "Scene B", "Scene A") }.scenes)
    }

    @Test fun oversizeExemptDeepJsonFailsConnectionTooLarge() = runBlocking {
        val frame = "{\"op\":7,\"d\":{\"requestType\":\"GetSourceScreenshot\",\"requestId\":\"x\",\"pad\":" + "[".repeat(ObsClient.MAX_FRAME_CHARS + 1) + "}}"
        val fake = FakeObs(messagesAfterIdentify = listOf(frame)); val client = newClient()
        client.connect(startServer(fake), "testpassword")
        assertEquals("Server sent a message that is too large", awaitFailed(client).message)
    }

    @Test fun controlFloodSceneNameCollapsesToUnnamed() = runBlocking {
        val fake = FakeObs(scenes = listOf("\u0001".repeat(100_000) + "Real" to 0, "Good" to 1), programScene = "Good"); val client = newClient()
        client.connect(startServer(fake), "testpassword"); awaitConnected(client)
        assertEquals(listOf("Good", "(unnamed scene)"), awaitScenes(client) { it.scenes.size == 2 }.scenes)
    }

    @Test fun previousOffListProgramNameNotRetainedAfterSwitch() = runBlocking {
        val fake = FakeObs(); val client = newClient()
        client.connect(startServer(fake), "testpassword"); awaitConnected(client); awaitScenes(client) { it.scenes.isNotEmpty() }
        fake.sendEvent("CurrentProgramSceneChanged", JSONObject().put("sceneName", "Prog\u0001One")); awaitScenes(client) { it.programScene == "ProgOne" }
        client.screenshot("ProgOne", 640); assertEquals("Prog\u0001One", fake.lastScreenshot?.optString("sourceName"))
        fake.sendEvent("CurrentProgramSceneChanged", JSONObject().put("sceneName", "Prog\u0001Two")); awaitScenes(client) { it.programScene == "ProgTwo" }
        client.screenshot("ProgOne", 640); assertEquals("ProgOne", fake.lastScreenshot?.optString("sourceName"))
    }

    @Test fun secondSendWaitsForParkedFirstSend() = runBlocking {
        val fake = FakeObs(); val sendGate = CountDownLatch(1); val sendEntered = CountDownLatch(1)
        val http = object : OkHttpClient() {
            override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
                lateinit var w: GatedWs
                val forward = object : WebSocketListener() {
                    override fun onOpen(ws: WebSocket, r: Response) = listener.onOpen(w, r)
                    override fun onMessage(ws: WebSocket, t: String) = listener.onMessage(w, t)
                    override fun onClosing(ws: WebSocket, c: Int, r: String) = listener.onClosing(w, c, r)
                    override fun onClosed(ws: WebSocket, c: Int, r: String) = listener.onClosed(w, c, r); override fun onFailure(ws: WebSocket, t: Throwable, r: Response?) = listener.onFailure(w, t, r)
                }
                w = GatedWs(super.newWebSocket(request, forward), null, CountDownLatch(0), sendGate, sendEntered); return w
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default); scopes += scope; val client = ObsClient(scope, http).also { clients += it }
        client.connect(startServer(fake), "testpassword"); awaitConnected(client); awaitScenes(client) { it.scenes.isNotEmpty() }
        val first = async(Dispatchers.Default) { runCatching { client.setProgramScene("Scene A") } }
        assertTrue(sendEntered.await(5, TimeUnit.SECONDS))
        val second = async(Dispatchers.Default) { runCatching { client.setProgramScene("Scene B") } }
        // The send gate is held across the parked send, so the second request waits for it.
        kotlinx.coroutines.delay(300)
        assertTrue(second.isActive)
        sendGate.countDown()
        assertTrue(withTimeout(2_000) { first.await() }.isSuccess)
        assertTrue(withTimeout(2_000) { second.await() }.isSuccess)
        withTimeout(5_000) { fake.setSceneReceived.await() }
        assertEquals("Scene B", fake.lastSetScene)
    }

    @Test fun sendErrorDuringInitialLoadFailsLoadInsteadOfEscaping() = runBlocking {
        val fake = FakeObs()
        val http = object : OkHttpClient() {
            override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
                lateinit var w: GatedWs
                val forward = object : WebSocketListener() {
                    override fun onOpen(ws: WebSocket, r: Response) = listener.onOpen(w, r)
                    override fun onMessage(ws: WebSocket, t: String) = listener.onMessage(w, t)
                    override fun onClosing(ws: WebSocket, c: Int, r: String) = listener.onClosing(w, c, r)
                    override fun onClosed(ws: WebSocket, c: Int, r: String) = listener.onClosed(w, c, r); override fun onFailure(ws: WebSocket, t: Throwable, r: Response?) = listener.onFailure(w, t, r)
                }
                w = GatedWs(super.newWebSocket(request, forward), null, CountDownLatch(0)).also { it.throwErrorOnSendFor = "GetSceneList" }; return w
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default); scopes += scope; val client = ObsClient(scope, http).also { clients += it }
        client.connect(startServer(fake), "testpassword")
        assertTrue(awaitFailed(client).message.startsWith("Couldn't load the scene list:"))
    }

    @Test fun credentialUrlIsRejectedWithoutLeakingCredentials() = runBlocking {
        val client = newClient()
        client.connect("ws://user:secret@127.0.0.1:4455/", "pw")
        val failed = awaitFailed(client)
        assertTrue(failed.message.startsWith("Invalid server address:"))
        assertFalse(failed.message.contains("secret")); assertFalse(failed.message.contains("user"))
    }

    @Test fun closeReasonUrlIsRedacted() = runBlocking {
        val fake = FakeObs(closeAfterIdentify = 4500, closeAfterIdentifyReason = "see ws://user:secret@host:4455/x boom")
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
        val failed = awaitFailed(client)
        assertTrue(failed.message.startsWith("Connection closed (4500):")); assertTrue(failed.message.contains("boom"))
        assertFalse(failed.message.contains("secret"))
    }

    @Test fun serverCommentUrlIsRedacted() = runBlocking {
        val fake = FakeObs(failSetCode = 600, setFailComment = "see ws://user:secret@host:4455/x boom")
        val client = newClient()
        client.connect(startServer(fake), "testpassword"); awaitConnected(client)
        try {
            client.setProgramScene("Scene A"); fail("expected ObsRequestException")
        } catch (e: ObsRequestException) {
            assertTrue(e.message!!.contains("boom")); assertFalse(e.message!!.contains("secret"))
        }
    }

    @Test fun sceneListFailureCommentUrlIsRedactedInLoadFailure() = runBlocking {
        val fake = FakeObs(failSceneList = true, sceneListFailComment = "see ws://user:secret@host:4455/x boom")
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
        val failed = awaitFailed(client)
        assertTrue(failed.message.startsWith("Couldn't load the scene list:")); assertTrue(failed.message.contains("boom"))
        assertFalse(failed.message.contains("secret"))
    }

    @Test fun identifySendErrorFailsConnection() = runBlocking {
        val fake = FakeObs()
        val http = object : OkHttpClient() {
            override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
                lateinit var w: GatedWs
                val forward = object : WebSocketListener() {
                    override fun onOpen(ws: WebSocket, r: Response) = listener.onOpen(w, r)
                    override fun onMessage(ws: WebSocket, t: String) = listener.onMessage(w, t)
                    override fun onClosing(ws: WebSocket, c: Int, r: String) = listener.onClosing(w, c, r)
                    override fun onClosed(ws: WebSocket, c: Int, r: String) = listener.onClosed(w, c, r); override fun onFailure(ws: WebSocket, t: Throwable, r: Response?) = listener.onFailure(w, t, r)
                }
                w = GatedWs(super.newWebSocket(request, forward), null, CountDownLatch(0)).also { it.throwErrorOnSendFor = "\"op\":1" }; return w
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default); scopes += scope; val client = ObsClient(scope, http).also { clients += it }
        client.connect(startServer(fake), "testpassword")
        assertTrue(awaitFailed(client).message.contains("send failed"))
    }

    @Test fun oversizeScreenshotAboveExemptCapFailsOnlyScreenshot() = runBlocking {
        val fake = FakeObs(screenshotRaw = { id ->
            // Real OBS (nlohmann::json std::map) emits keys alphabetically: requestId before requestType.
            "{\"d\":{\"requestId\":\"$id\",\"requestStatus\":{\"code\":100,\"result\":true},\"requestType\":\"GetSourceScreenshot\",\"responseData\":{\"imageData\":\"data:image/jpg;base64," + "A".repeat(ObsClient.MAX_EXEMPT_FRAME_CHARS + 1000) + "\"}},\"op\":7}"
        })
        val client = newClient()
        client.connect(startServer(fake), "testpassword"); awaitConnected(client); awaitScenes(client) { it.scenes.isNotEmpty() }
        assertNull(client.screenshot("Scene B", 4096)); assertEquals(ConnectionState.Connected, client.connection.value)
        fake.screenshotRaw = null; assertArrayEquals(fake.screenshotBytes, client.screenshot("Scene B", 640))
    }

    @Test fun readerBacklogFloodFailsConnection() = runBlocking {
        val fake = FakeObs(); var listener: WebSocketListener? = null; var sock: WebSocket? = null
        val http = object : OkHttpClient() { override fun newWebSocket(r: Request, l: WebSocketListener): WebSocket { listener = l; return super.newWebSocket(r, l).also { sock = it } } }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default); scopes += scope; val client = ObsClient(scope, http).also { clients += it }
        client.connect(startServer(fake), "testpassword"); awaitConnected(client); awaitScenes(client) { it.scenes.isNotEmpty() }
        val frame = "{\"op\":5,\"d\":{\"eventType\":\"CurrentProgramSceneChanged\",\"eventIntent\":4,\"eventData\":{\"sceneName\":\"" + "P".repeat(200_000) + "\"}}}"
        repeat(120) { listener!!.onMessage(sock!!, frame) }
        val failed = awaitFailed(client)
        assertFalse(failed.authFailed); assertEquals("Server sent invalid messages", failed.message)
    }

    @Test fun queuedSuccessBeforeCloseCompletesRequest() = runBlocking {
        val fake = FakeObs(holdSetResponse = true); var listener: WebSocketListener? = null; var sock: WebSocket? = null
        val http = object : OkHttpClient() { override fun newWebSocket(r: Request, l: WebSocketListener): WebSocket { listener = l; return super.newWebSocket(r, l).also { sock = it } } }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default); scopes += scope; val client = ObsClient(scope, http).also { clients += it }
        client.connect(startServer(fake), "testpassword"); awaitConnected(client); awaitScenes(client) { it.scenes.isNotEmpty() }
        val result = async { runCatching { client.setProgramScene("Scene A") } }
        withTimeout(5_000) { fake.setSceneReceived.await() }
        val padFrame = "{\"op\":5,\"d\":{\"eventType\":\"CurrentProgramSceneChanged\",\"eventIntent\":4,\"eventData\":{\"sceneName\":\"" + "P".repeat(1_000_000) + "\"}}}"
        listener!!.onMessage(sock!!, padFrame)
        val ok = JSONObject().put("op", 7).put("d", JSONObject().put("requestType", "SetCurrentProgramScene").put("requestId", fake.lastRequestId)
            .put("requestStatus", JSONObject().put("result", true).put("code", 100))).toString()
        listener!!.onMessage(sock!!, ok)
        listener!!.onClosing(sock!!, 4011, "kicked")
        assertTrue(withTimeout(5_000) { result.await() }.isSuccess)
        val failed = awaitFailed(client); assertTrue(failed.authFailed); assertTrue(failed.message.startsWith("OBS ended this session"))
    }

    @Test fun connectNewWebSocketErrorPublishesFailed() = runBlocking {
        val http = object : OkHttpClient() { override fun newWebSocket(r: Request, l: WebSocketListener): WebSocket { throw AssertionError("boom") } }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default); scopes += scope; val client = ObsClient(scope, http).also { clients += it }
        client.connect("ws://127.0.0.1:4455/", "pw")
        val failed = awaitFailed(client)
        assertTrue(failed.message.startsWith("Can't connect to 127.0.0.1:4455:")); assertTrue(failed.message.contains("boom")); assertFalse(failed.authFailed)
    }

    @Test fun longServerCommentWithoutSeparatorDoesNotWedgeReader() = runBlocking {
        val fake = FakeObs(failSetCode = 600, setFailComment = "a".repeat(1_000_000))
        val client = newClient()
        client.connect(startServer(fake), "testpassword"); awaitConnected(client)
        try { withTimeout(15_000) { client.setProgramScene("Scene A") }; fail("expected ObsRequestException") }
        catch (e: ObsRequestException) { assertEquals(200, e.message!!.length) }
        fake.setFailComment = " ".repeat(100_000) + "ws://user:secret@host:4455/x boom"
        try { client.setProgramScene("Scene A"); fail("expected ObsRequestException") }
        catch (e: ObsRequestException) { assertTrue(e.message!!.contains("boom")); assertFalse(e.message!!.contains("secret")) }
        assertEquals(ConnectionState.Connected, client.connection.value)
    }

    @Test fun readerErrorFailsConnectionInsteadOfDroppingFrame() = runBlocking {
        val fake = FakeObs(); var listener: WebSocketListener? = null; var sock: WebSocket? = null
        val http = object : OkHttpClient() { override fun newWebSocket(r: Request, l: WebSocketListener): WebSocket { listener = l; return super.newWebSocket(r, l).also { sock = it } } }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default); scopes += scope; val client = ObsClient(scope, http).also { clients += it }
        client.connect(startServer(fake), "testpassword"); awaitConnected(client); awaitScenes(client) { it.scenes.isNotEmpty() }
        val evil = object : Throwable() { override val message: String? get() = throw AssertionError("evil") }
        listener!!.onFailure(sock!!, evil, null)
        val failed = awaitFailed(client)
        assertFalse(failed.authFailed); assertEquals("Connection failed", failed.message)
    }

    @Test fun disconnectClosesGracefullyWithoutImmediateCancel() = runBlocking {
        val fake = FakeObs(); var gated: GatedWs? = null
        val http = object : OkHttpClient() {
            override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
                lateinit var w: GatedWs
                val forward = object : WebSocketListener() {
                    override fun onOpen(ws: WebSocket, r: Response) = listener.onOpen(w, r)
                    override fun onMessage(ws: WebSocket, t: String) = listener.onMessage(w, t)
                    override fun onClosing(ws: WebSocket, c: Int, r: String) = listener.onClosing(w, c, r)
                    override fun onClosed(ws: WebSocket, c: Int, r: String) = listener.onClosed(w, c, r); override fun onFailure(ws: WebSocket, t: Throwable, r: Response?) = listener.onFailure(w, t, r)
                }
                w = GatedWs(super.newWebSocket(request, forward), null, CountDownLatch(0)).also { gated = it }; return w
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default); scopes += scope; val client = ObsClient(scope, http).also { clients += it }
        client.connect(startServer(fake), "testpassword"); awaitConnected(client); awaitScenes(client) { it.scenes.isNotEmpty() }
        client.disconnect()
        assertTrue(gated!!.closeCalled); assertFalse(gated!!.cancelled)
        assertEquals(ConnectionState.Disconnected, client.connection.value)
        withTimeout(5_000) { fake.closedReceived.await() }
    }
}
