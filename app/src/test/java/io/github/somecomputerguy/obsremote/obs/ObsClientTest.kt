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
import java.net.ServerSocket
import java.util.Base64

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
    var failSetCode: Int? = null,
    var holdSetResponse: Boolean = false,
    var screenshotBytes: ByteArray = byteArrayOf(10, 20, 30, 40, 50, -1, 0, 127),
) : WebSocketListener() {
    @Volatile var socket: WebSocket? = null
    @Volatile var identify: JSONObject? = null
    @Volatile var lastSetScene: String? = null
    val identifyReceived = CompletableDeferred<Unit>()
    val setSceneReceived = CompletableDeferred<Unit>()

    override fun onOpen(webSocket: WebSocket, response: Response) {
        socket = webSocket
        val d = JSONObject()
            .put("obsStudioVersion", "30.2.2")
            .put("obsWebSocketVersion", "5.5.2")
            .put("rpcVersion", 1)
        if (authRequired) {
            d.put(
                "authentication",
                JSONObject().put("challenge", "mychallenge456=").put("salt", "mysalt123="),
            )
        }
        webSocket.send(JSONObject().put("op", 0).put("d", d).toString())
    }

    override fun onMessage(webSocket: WebSocket, text: String) {
        val msg = JSONObject(text)
        val d = msg.optJSONObject("d") ?: return
        when (msg.optInt("op", -1)) {
            1 -> {
                identify = d
                identifyReceived.complete(Unit)
                val close = closeAfterIdentify
                if (close != null) {
                    webSocket.close(close, "closing")
                    return
                }
                webSocket.send(
                    JSONObject().put("op", 2)
                        .put("d", JSONObject().put("negotiatedRpcVersion", 1)).toString(),
                )
            }
            6 -> onRequest(webSocket, d)
        }
    }

    private fun respond(
        ws: WebSocket, type: String, id: String, ok: Boolean = true, code: Int = 100,
        comment: String? = null, data: JSONObject? = null,
    ) {
        val status = JSONObject().put("result", ok).put("code", code)
        if (comment != null) status.put("comment", comment)
        val d = JSONObject()
            .put("requestType", type).put("requestId", id).put("requestStatus", status)
        if (data != null) d.put("responseData", data)
        ws.send(JSONObject().put("op", 7).put("d", d).toString())
    }

    private fun onRequest(ws: WebSocket, d: JSONObject) {
        val type = d.optString("requestType")
        val id = d.optString("requestId")
        val data = d.optJSONObject("requestData")
        when (type) {
            "GetSceneList" -> {
                val resp = JSONObject()
                    .put("currentProgramSceneName", programScene ?: JSONObject.NULL)
                    .put("scenes", sceneArray(scenes))
                respond(ws, type, id, data = resp)
            }
            "SetCurrentProgramScene" -> {
                lastSetScene = data?.optString("sceneName")
                setSceneReceived.complete(Unit)
                if (holdSetResponse) return
                val failCode = failSetCode
                if (failCode != null) {
                    respond(ws, type, id, ok = false, code = failCode, comment = "Parameter: sceneName")
                } else {
                    respond(ws, type, id)
                }
            }
            "GetSourceScreenshot" -> {
                val resp = JSONObject().put(
                    "imageData",
                    "data:image/jpg;base64," + Base64.getEncoder().encodeToString(screenshotBytes),
                )
                respond(ws, type, id, data = resp)
            }
            else -> respond(ws, type, id)
        }
    }

    fun sendEvent(type: String, eventData: JSONObject) {
        val ws = socket ?: return
        val d = JSONObject().put("eventType", type).put("eventIntent", 4).put("eventData", eventData)
        ws.send(JSONObject().put("op", 5).put("d", d).toString())
    }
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

    private fun newClient(): ObsClient {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scopes += scope
        return ObsClient(scope).also { clients += it }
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

    @Test
    fun authFlowConnectsAndLoadsScenesDescending() = runBlocking {
        val fake = FakeObs()
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
        awaitConnected(client)
        withTimeout(5_000) { fake.identifyReceived.await() }
        assertEquals("dcZqJ2YGSFz3S+FGqE35p+YQicfUQd4MxuGZgkBqz+w=", fake.identify?.optString("authentication"))
        assertEquals(1, fake.identify?.optInt("rpcVersion"))
        assertEquals(4, fake.identify?.optInt("eventSubscriptions"))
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
        val fake = FakeObs(closeAfterIdentify = 4009)
        val client = newClient()
        client.connect(startServer(fake), "testpassword")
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
            JSONObject().put("scenes", sceneArray(listOf("Alpha" to 0, "Beta" to 1))),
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
        val r = result.await()
        assertTrue(r.isFailure)
        assertTrue(r.exceptionOrNull() is ObsRequestException)
        withTimeout(5_000) { client.connection.first { it !is ConnectionState.Connected } }
        Unit
    }

    @Test
    fun unreachableServerFailsWithoutAuthFailed() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        val client = newClient()
        client.connect("ws://127.0.0.1:$port/", "")
        val failed = awaitFailed(client, timeoutMs = 20_000)
        assertFalse(failed.authFailed)
        assertTrue(failed.message.startsWith("Can't connect to 127.0.0.1:$port"))
    }
}
