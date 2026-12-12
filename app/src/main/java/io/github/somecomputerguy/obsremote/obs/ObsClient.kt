package io.github.somecomputerguy.obsremote.obs

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient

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

    fun connect(url: String, password: String) {
        TODO("filled by obs client task")
    }

    fun disconnect() {
        TODO("filled by obs client task")
    }

    suspend fun setProgramScene(name: String) {
        TODO("filled by obs client task")
    }

    suspend fun screenshot(sourceName: String, width: Int): ByteArray? {
        TODO("filled by obs client task")
    }
}
