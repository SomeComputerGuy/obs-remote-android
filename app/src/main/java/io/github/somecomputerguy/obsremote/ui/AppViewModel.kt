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

sealed interface UiScreen { data object Setup : UiScreen; data object Main : UiScreen; data object Settings : UiScreen; data object About : UiScreen }

internal fun isPasswordAuthError(message: String): Boolean =
    message == "Wrong password" || message == "Password required"

internal fun seedPassword(conn: ConnectionState, password: String): String =
    if ((conn as? ConnectionState.Failed)?.let { it.authFailed && isPasswordAuthError(it.message) } == true) "" else password

internal fun shouldApplyFailureToSetup(screen: UiScreen, edited: Boolean): Boolean =
    (screen != UiScreen.Setup && screen != UiScreen.Settings) || !edited

internal fun showsInitialScreen(savedExists: Boolean, draftExists: Boolean): Boolean = !savedExists && !draftExists

internal fun settingsDirty(address: String, password: String, baseUrl: String?, basePassword: String?): Boolean =
    address != (baseUrl ?: "") || password != (basePassword ?: "")

internal fun disconnectedAppliesToSetup(screen: UiScreen, setupEdited: Boolean, shouldBeConnected: Boolean, hasTarget: Boolean): Boolean =
    shouldBeConnected && hasTarget && shouldApplyFailureToSetup(screen, setupEdited)

internal fun previewRequestWidth(px: Int, fallback: Int): Int = if (px <= 0) fallback else px.coerceAtMost(960)

internal fun mayAutoEnsureOnStart(enteredForegroundOnce: Boolean, wasStopped: Boolean): Boolean =
    !enteredForegroundOnce || wasStopped

internal fun screenshotSampleSize(srcWidth: Int, srcHeight: Int, requestedWidth: Int): Int {
    if (requestedWidth <= 0 || srcWidth <= 0 || srcHeight <= 0) return 0
    if (srcWidth > 16_384 || srcHeight > 16_384 || srcWidth.toLong() * srcHeight.toLong() > 64_000_000L) return 0
    var sample = 1
    while (srcWidth / (sample * 2) >= requestedWidth || sampledPixels(srcWidth, srcHeight, sample) > 4_000_000L) sample *= 2
    return sample
}

private fun sampledPixels(srcWidth: Int, srcHeight: Int, sample: Int): Long =
    ((srcWidth + sample - 1) / sample).toLong() * ((srcHeight + sample - 1) / sample)

internal fun cleanServerText(text: String): String = text.replace(Regex("[\\s\\p{C}]+"), " ").trim().take(200)

internal fun intentStillCurrent(captured: Int, current: Int): Boolean = captured == current

internal fun shouldCancelDraftOnClose(savedExists: Boolean): Boolean = savedExists

internal fun shouldRestartPreviewLoop(jobActive: Boolean, previewActiveNow: Boolean): Boolean = jobActive && previewActiveNow

internal fun shouldRouteConnectedToMain(screen: UiScreen, pendingSave: Boolean, hasTarget: Boolean): Boolean =
    (pendingSave && screen == UiScreen.Settings) || (screen == UiScreen.Setup && hasTarget)

// A Settings save attempt keeps routing to Main across its background retries: only a
// Connected (attempt resolved here, wherever the user now is) or an auth failure (terminal,
// no retry) ends it; Disconnected/Connecting are transient while the manager retries.
internal fun nextPendingSaveRoute(route: Boolean, conn: ConnectionState): Boolean = when (conn) {
    is ConnectionState.Connected -> false
    is ConnectionState.Failed -> route && !conn.authFailed
    else -> route
}

// The Disconnected from a save attempt's own stale-auth clear must not clear that attempt's
// _pendingSave, whenever the collector happens to process it relative to the re-assert: only
// a clear recorded against the current save generation is exempt.
internal fun shouldClearPendingSaveOnDisconnected(pendingGen: Int, staleClearGen: Int): Boolean =
    !(staleClearGen != 0 && staleClearGen == pendingGen)

internal fun shouldReassertPendingSave(conn: ConnectionState): Boolean = conn is ConnectionState.Connecting

internal fun shouldRouteAuthFailureToSetup(screen: UiScreen, savedExists: Boolean): Boolean =
    screen == UiScreen.Main && !savedExists

internal fun previewJobBlocksStart(jobActive: Boolean, jobCancelled: Boolean): Boolean = jobActive && !jobCancelled

internal fun shouldClearPreviewOnProgramChange(previous: String?, next: String?): Boolean =
    next != null && previous != next

internal fun previewStaleThresholdMs(intervalMs: Int): Long = maxOf(3_000L, 2L * intervalMs + 1_000L)

internal const val PREVIEW_PREDECESSOR_WAIT_MS = 5_000L

internal fun previewPredecessorWaitTimedOut(startedNs: Long, nowNs: Long, timeoutMs: Long): Boolean =
    nowNs - startedNs >= timeoutMs * 1_000_000L

// A successor loop starting over a frame from its predecessor is showing a frozen frame
// until it publishes its own: stale from the start, cleared only on publish.
internal fun previewStaleAtLoopStart(hasFrame: Boolean): Boolean = hasFrame

internal fun previewWaitMs(published: Boolean, backoffMs: Long, intervalMs: Int): Long =
    if (published) intervalMs.toLong() else maxOf(backoffMs, intervalMs.toLong())

internal fun nextPreviewBackoffMs(backoffMs: Long): Long = (backoffMs * 2).coerceAtMost(2_000L)

// Bounded join: cancelling the join await returns even when the target job is parked in a
// blocking call that ignores cancellation, so the caller is never wedged by it. On timeout the
// job is cancelled so an abandoned switch cannot later apply or add a stale snackbar.
internal suspend fun awaitSwitchWithin(job: Job, timeoutMs: Long): Boolean {
    val completed = withTimeoutOrNull(timeoutMs) { job.join() } != null
    if (!completed) job.cancel()
    return completed
}

internal fun hasStaleAuthFailureState(shouldBeConnected: Boolean, conn: ConnectionState): Boolean =
    shouldBeConnected && (conn as? ConnectionState.Failed)?.authFailed == true

// A message leaves the queue only when emit() returns, i.e. the collector finished showing it.
// Cancelling the collector mid-show (backgrounding) throws out of emit() and keeps the message
// for the next collector; fully shown messages are never replayed. Drops oldest when full.
internal class SnackbarQueue {
    private val lock = Any()
    private val pending = ArrayDeque<String>()
    private val signal = Channel<Unit>(Channel.CONFLATED)
    val events: Flow<String> = flow {
        while (true) {
            val message = synchronized(lock) { pending.firstOrNull() }
            if (message == null) { signal.receive(); continue }
            emit(message)
            synchronized(lock) { if (pending.firstOrNull() == message) pending.removeFirst() }
        }
    }
    fun enqueue(message: String) {
        synchronized(lock) { if (pending.size >= 64) pending.removeFirst(); pending.addLast(message) }
        signal.trySend(Unit)
    }
}

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val manager: ConnectionManager = ConnectionManager.get(application)
    // Placeholder only: MainActivity shows no screen until settingsLoaded, and the collector below decides on that first true.
    private val _screen = MutableStateFlow<UiScreen>(UiScreen.Setup)
    val screen: StateFlow<UiScreen> = _screen.asStateFlow()
    val savedSettings = manager.savedSettings
    val draft = manager.draft
    val connection = manager.connection
    val scenes = manager.scenes
    val displayScenes = manager.displayScenes
    val holdMode = manager.holdMode
    val holdDelayMs = manager.holdDelayMs
    val previewEnabled = manager.previewEnabled
    val previewIntervalMs = manager.previewIntervalMs
    val hasCustomOrder = manager.hasCustomOrder
    val scenesLoaded = manager.scenesLoaded
    val shouldBeConnected = manager.shouldBeConnected
    val settingsLoaded = manager.settingsLoaded
    private val _preview = MutableStateFlow<ImageBitmap?>(null)
    val preview: StateFlow<ImageBitmap?> = _preview.asStateFlow()
    private val _setupAddress = MutableStateFlow("")
    private val _setupPassword = MutableStateFlow("")
    val setupAddress: StateFlow<String> = _setupAddress.asStateFlow()
    val setupPassword: StateFlow<String> = _setupPassword.asStateFlow()
    private val _setupVisit = MutableStateFlow(0)
    val setupVisit: StateFlow<Int> = _setupVisit.asStateFlow()
    private val _settingsAddress = MutableStateFlow("")
    private val _settingsPassword = MutableStateFlow("")
    val settingsAddress: StateFlow<String> = _settingsAddress.asStateFlow()
    val settingsPassword: StateFlow<String> = _settingsPassword.asStateFlow()
    private val _settingsVisit = MutableStateFlow(0)
    val settingsVisit: StateFlow<Int> = _settingsVisit.asStateFlow()
    private val _previewStale = MutableStateFlow(false)
    val previewStale: StateFlow<Boolean> = _previewStale.asStateFlow()
    private val _authError = MutableStateFlow<String?>(null)
    val authError: StateFlow<String?> = _authError.asStateFlow()
    private val _formError = MutableStateFlow<String?>(null)
    val formError: StateFlow<String?> = _formError.asStateFlow()
    private val snackbarQueue = SnackbarQueue()
    val snackbarEvents: Flow<String> = snackbarQueue.events
    private val foreground = MutableStateFlow(false)
    @Volatile private var previewWidthPx = 640
    private var previewJob: Job? = null
    private var switchJob: Job? = null
    private val sceneSwitches = Channel<Pair<String, Int>>(Channel.CONFLATED)
    // Serializes connect/disconnect/retry/forget intent so a queued job rechecks intent at run
    // time and a later intent's manager call always lands after an earlier job's.
    private val managerDispatcher = Dispatchers.Default.limitedParallelism(1)
    // Capped at one: a switch parked in a blocking send holds only this slot, so abandoned
    // switches can never park more shared IO threads; later ones queue (and cancel) here.
    private val switchDispatcher = Dispatchers.IO.limitedParallelism(1)
    @Volatile private var intentSeq = 0
    @Volatile private var tapSeq = 0
    private var screenDecided = false
    private var enteredForegroundOnce = false
    private var wasStopped = false
    private var lastProgramScene: String? = null
    private var setupEdited = false
    private var settingsEdited = false
    private val _pendingSave = MutableStateFlow(false)
    val pendingSave: StateFlow<Boolean> = _pendingSave.asStateFlow()
    // Separate from _pendingSave: that one is consumed by the first failure (form error is
    // shown once, Save re-enables after an edit); this one routes the attempt's eventual
    // Connected from Settings to Main. Written from the manager dispatcher too (re-assert).
    @Volatile private var pendingSaveRoute = false
    // Generation of the current _pendingSave attempt, and the generation whose stale-auth
    // clear disconnect is exempt from clearing it (set just before that disconnect).
    @Volatile private var pendingSaveGen = 0
    @Volatile private var staleClearSaveGen = 0

    init {
        viewModelScope.launch {
            manager.settingsLoaded.collect { loaded ->
                if (!loaded || screenDecided) return@collect
                screenDecided = true
                seedSetupForm()
                val conn = manager.connection.value
                val failedAuth = (conn as? ConnectionState.Failed)?.takeIf { it.authFailed }?.message
                if (failedAuth != null && isPasswordAuthError(failedAuth)) _authError.value = failedAuth
                else if (manager.draft.value == null && manager.savedSettings.value?.passwordUnreadable == true) _authError.value = string(R.string.password_unreadable)
                if (failedAuth != null && !isPasswordAuthError(failedAuth)) _formError.value = cleanServerText(failedAuth)
                if (initialScreen() == UiScreen.Main) _screen.value = UiScreen.Main
                if (foreground.value) onStart()
            }
        }
        viewModelScope.launch {
            manager.connection.collect { conn ->
                val route = pendingSaveRoute
                pendingSaveRoute = nextPendingSaveRoute(route, conn)
                if (conn !is ConnectionState.Disconnected) staleClearSaveGen = 0
                when (conn) {
                    is ConnectionState.Connected -> {
                        _authError.value = null; _formError.value = null
                        if (shouldRouteConnectedToMain(_screen.value, route, (manager.draft.value ?: manager.savedSettings.value) != null)) {
                            _pendingSave.value = false
                            _screen.value = UiScreen.Main
                        }
                        startPreviewLoop()
                    }
                    is ConnectionState.Failed -> {
                        _preview.value = null
                        val edited = if (_screen.value == UiScreen.Settings) settingsEdited else setupEdited
                        // A failure of the user's own Save/connect attempt always reaches the form,
                        // even though typing marked it edited; consuming pendingSave here stops that
                        // one attempt's flag from applying later background-retry outcomes to edits.
                        // pendingSaveRoute survives a non-auth failure (updated above): the manager
                        // keeps retrying the draft and its Connected must still route out of Settings.
                        val applyToForm = _pendingSave.value || shouldApplyFailureToSetup(_screen.value, edited)
                        _pendingSave.value = false
                        if (conn.authFailed) {
                            if (applyToForm) setAuthFailure(conn.message)
                            // Only from Main (the screen the reconnect was for) does an auth failure
                            // with no saved server take the user back to the initial form; a form
                            // being viewed or edited (Setup/Settings) or About is never yanked away.
                            if (shouldRouteAuthFailureToSetup(_screen.value, manager.savedSettings.value != null)) _screen.value = UiScreen.Setup
                            previewJob?.cancel()
                        } else {
                            if (applyToForm) { _formError.value = cleanServerText(conn.message); _authError.value = null }
                            previewJob?.cancel()
                        }
                    }
                    is ConnectionState.Disconnected -> {
                        if (shouldClearPendingSaveOnDisconnected(pendingSaveGen, staleClearSaveGen)) _pendingSave.value = false
                        staleClearSaveGen = 0
                        _preview.value = null
                        previewJob?.cancel()
                        val edited = if (_screen.value == UiScreen.Settings) settingsEdited else setupEdited
                        if (disconnectedAppliesToSetup(_screen.value, edited, manager.shouldBeConnected.value, (manager.draft.value ?: manager.savedSettings.value) != null))
                            _formError.value = string(R.string.not_connected)
                    }
                    is ConnectionState.Connecting -> { _preview.value = null; previewJob?.cancel() }
                }
            }
        }
        viewModelScope.launch {
            manager.scenes.collect {
                if (it.programScene != lastProgramScene) {
                    if (shouldClearPreviewOnProgramChange(lastProgramScene, it.programScene)) {
                        _preview.value = null; _previewStale.value = false
                    }
                    lastProgramScene = it.programScene
                }
                if (it.programScene == null) {
                    _preview.value = null; _previewStale.value = false
                    previewJob?.cancel()
                } else startPreviewLoop()
            }
        }
        viewModelScope.launch {
            manager.events.collect { snackbarQueue.enqueue(it) }
        }
        // Conflated channel keeps only the latest queued tap. Each switch runs on the capped
        // switch dispatcher in its own job and is bounded-joined: a blocking send parked forever
        // cannot wedge this consumer or park more threads, while a normally completing switch
        // still finishes before the next is sent (tap order).
        viewModelScope.launch {
            while (true) {
                val (name, gen) = sceneSwitches.receive()
                if (!intentStillCurrent(gen, tapSeq)) continue
                // ObsClient.request() does a blocking socket send before suspending; keep it off Main.
                val job = viewModelScope.launch(switchDispatcher) {
                    try { manager.setProgramScene(name) }
                    catch (e: CancellationException) { throw e
                    } catch (e: ObsRequestException) { if (intentStillCurrent(gen, tapSeq)) snackbarQueue.enqueue(cleanServerText(e.message ?: string(R.string.obs_rejected)))
                    } catch (e: IllegalStateException) { if (intentStillCurrent(gen, tapSeq)) snackbarQueue.enqueue(cleanServerText(e.message ?: string(R.string.not_connected)))
                    } catch (e: Exception) { if (intentStillCurrent(gen, tapSeq)) snackbarQueue.enqueue(cleanServerText(e.message ?: string(R.string.scene_switch_failed))) }
                }
                switchJob = job
                try {
                    // 15s exceeds ObsClient's 10s request timeout, which starts after its blocking send.
                    // awaitSwitchWithin cancels the job on timeout; the generation recheck stops a
                    // superseded tap's failure snackbar (e.g. after disconnect/onStop bumped tapSeq).
                    if (!awaitSwitchWithin(job, 15_000L) && intentStillCurrent(gen, tapSeq)) snackbarQueue.enqueue(string(R.string.scene_switch_failed))
                } finally { if (switchJob === job) switchJob = null }
            }
        }
        viewModelScope.launch {
            var prev = _screen.value
            _screen.collect { scr ->
                if (scr == UiScreen.Setup && prev != UiScreen.Setup) seedSetupForm()
                if (scr == UiScreen.Settings && prev != UiScreen.Settings) seedSettingsForm()
                prev = scr
            }
        }
    }

    private fun initialScreen(): UiScreen =
        if (showsInitialScreen(manager.savedSettings.value != null, manager.draft.value != null)) UiScreen.Setup else UiScreen.Main

    private fun setAuthFailure(message: String) {
        if (isPasswordAuthError(message)) {
            _authError.value = message; _formError.value = null
            if (_screen.value == UiScreen.Settings) _settingsPassword.value = "" else _setupPassword.value = ""
        } else {
            _formError.value = message; _authError.value = null
        }
    }

    private fun seedSetupForm() {
        setupEdited = false
        _setupVisit.value += 1
        val s = manager.draft.value ?: manager.savedSettings.value
        _setupAddress.value = s?.url ?: ""
        _setupPassword.value = seedPassword(manager.connection.value, s?.password ?: "")
    }

    fun setSetupAddress(value: String) { setupEdited = true; _setupAddress.value = value; _formError.value = null }

    fun setSetupPassword(value: String) { setupEdited = true; _setupPassword.value = value; clearAuthError(); _formError.value = null }

    private fun seedSettingsForm() {
        settingsEdited = false
        _settingsVisit.value += 1
        val s = manager.draft.value ?: manager.savedSettings.value
        _settingsAddress.value = s?.url ?: ""
        _settingsPassword.value = seedPassword(manager.connection.value, s?.password ?: "")
    }

    fun setSettingsAddress(value: String) { settingsEdited = true; _settingsAddress.value = value; _formError.value = null }

    fun setSettingsPassword(value: String) { settingsEdited = true; _settingsPassword.value = value; clearAuthError(); _formError.value = null }

    private fun consumeAutoEnsure() { enteredForegroundOnce = true; wasStopped = false }

    fun onStart() {
        foreground.value = true
        if (!manager.settingsLoaded.value || !screenDecided) return
        val target = manager.draft.value ?: manager.savedSettings.value
        if (target == null) {
            consumeAutoEnsure()
            _screen.value = UiScreen.Setup
            return
        }
        if (_screen.value == UiScreen.Main) {
            if (!target.passwordUnreadable) {
                if (manager.connection.value is ConnectionState.Connected) {
                    if (mayAutoEnsureOnStart(enteredForegroundOnce, wasStopped)) { consumeAutoEnsure(); viewModelScope.launch(managerDispatcher) { manager.refresh() } }
                } else if (mayAutoEnsureOnStart(enteredForegroundOnce, wasStopped)) {
                    consumeAutoEnsure(); viewModelScope.launch(managerDispatcher) { manager.ensureConnected() }
                }
            }
        }
        startPreviewLoop()
    }

    fun onStop() {
        foreground.value = false
        wasStopped = true
        tapSeq++
        switchJob?.cancel()
        _preview.value = null
        previewJob?.cancel()
    }

    // A service-start failure leaves the previous auth failure current while shouldBeConnected
    // stays true; that failure belongs to old credentials and must not block the scheduled retry.
    private fun hasStaleAuthFailure(): Boolean =
        hasStaleAuthFailureState(manager.shouldBeConnected.value, manager.connection.value)

    fun connectFromSetup(url: String, password: String) {
        _authError.value = null; _formError.value = null
        _pendingSave.value = false; pendingSaveRoute = false
        _preview.value = null; previewJob?.cancel(); consumeAutoEnsure()
        val gen = ++intentSeq; tapSeq++; switchJob?.cancel()
        _screen.value = UiScreen.Main
        // Stale-auth clearing and the new attempt run in ONE job, clearing before connecting:
        // a second job re-reading the state after the async connect starts could misread a fast
        // auth failure of the new (wrong) password as the old stale failure and re-dial it.
        viewModelScope.launch(managerDispatcher) {
            if (!intentStillCurrent(gen, intentSeq)) return@launch
            if (hasStaleAuthFailure()) manager.disconnectByUser()
            if (!intentStillCurrent(gen, intentSeq)) return@launch
            manager.connectFromSetup(url, password)
        }
    }

    fun saveFromSettings(url: String, password: String) {
        _authError.value = null; _formError.value = null
        _preview.value = null; previewJob?.cancel(); consumeAutoEnsure()
        val gen = ++intentSeq; tapSeq++; switchJob?.cancel()
        _pendingSave.value = true; pendingSaveRoute = true
        val saveGen = ++pendingSaveGen
        viewModelScope.launch(managerDispatcher) {
            if (!intentStillCurrent(gen, intentSeq)) return@launch
            if (hasStaleAuthFailure()) { staleClearSaveGen = saveGen; manager.disconnectByUser() }
            if (!intentStillCurrent(gen, intentSeq)) return@launch
            manager.connectFromSetup(url, password)
            // Re-assert only while in flight (Connecting); if already resolved (service-start
            // failure -> Disconnected, or fast Failed/Connected consumed by the collector),
            // clear instead so Save re-enables and consumed flags are not resurrected.
            if (intentStillCurrent(gen, intentSeq) && saveGen == pendingSaveGen) {
                val conn = manager.connection.value
                if (shouldReassertPendingSave(conn)) { _pendingSave.value = true; pendingSaveRoute = true }
                else { _pendingSave.value = false; pendingSaveRoute = nextPendingSaveRoute(pendingSaveRoute, conn) }
            }
        }
    }

    fun openSettings() {
        _preview.value = null; _previewStale.value = false
        _screen.value = UiScreen.Settings
        previewJob?.cancel()
    }

    fun openAbout() {
        _preview.value = null; _previewStale.value = false
        _screen.value = UiScreen.About
        previewJob?.cancel()
    }

    fun closeAbout() {
        if (_screen.value != UiScreen.About) return
        _screen.value = UiScreen.Main
        startPreviewLoop()
    }

    fun disconnect() {
        intentSeq++; tapSeq++; switchJob?.cancel()
        _pendingSave.value = false; pendingSaveRoute = false
        _authError.value = null; _formError.value = null
        viewModelScope.launch(managerDispatcher) { manager.disconnectByUser() }
    }

    fun closeSettings() {
        // Settings is only entered from Main, so Back returns there whenever a target (saved or
        // draft) exists; Setup only when nothing was ever entered. With a saved server the draft
        // is discarded; with none it stays the retry target and Main shows its status.
        _pendingSave.value = false; pendingSaveRoute = false
        val gen = ++intentSeq
        viewModelScope.launch {
            if (shouldCancelDraftOnClose(manager.savedSettings.value != null)) withContext(managerDispatcher) { manager.cancelDraft() }
            // A Save/Disconnect/Forget tapped during the suspension bumps intentSeq and wins:
            // do not force the screen or queue ensureConnected over the newer intent.
            if (!intentStillCurrent(gen, intentSeq)) return@launch
            val target = manager.savedSettings.value ?: manager.draft.value
            if (target == null) {
                _authError.value = null; _formError.value = null
                _screen.value = UiScreen.Setup
                return@launch
            }
            _screen.value = UiScreen.Main
            if (target.passwordUnreadable) {
                _authError.value = string(R.string.password_unreadable); _formError.value = null
                return@launch
            }
            _authError.value = null; _formError.value = null
            if (mayAutoEnsureOnStart(enteredForegroundOnce, wasStopped)) when (manager.connection.value) {
                is ConnectionState.Connected -> { consumeAutoEnsure(); launch(managerDispatcher) { if (intentStillCurrent(gen, intentSeq)) manager.refresh() } }
                is ConnectionState.Connecting -> consumeAutoEnsure()
                else -> { consumeAutoEnsure(); launch(managerDispatcher) { if (intentStillCurrent(gen, intentSeq)) manager.ensureConnected() } }
            }
            startPreviewLoop()
        }
    }

    fun forget() {
        val gen = ++intentSeq; tapSeq++; switchJob?.cancel()
        _pendingSave.value = false; pendingSaveRoute = false
        _authError.value = null; _formError.value = null
        _preview.value = null
        previewJob?.cancel()
        viewModelScope.launch {
            val job = withContext(managerDispatcher) { manager.forget() }
            job.join()
            if (!intentStillCurrent(gen, intentSeq)) return@launch
            if (manager.savedSettings.value == null && manager.draft.value == null) {
                seedSetupForm()
                _screen.value = UiScreen.Setup
            } else {
                seedSettingsForm()
                _screen.value = UiScreen.Settings
                if (manager.savedSettings.value?.passwordUnreadable == true) {
                    _authError.value = string(R.string.password_unreadable); _formError.value = null
                }
            }
        }
    }

    fun retry() {
        _authError.value = null; _formError.value = null
        val gen = ++intentSeq
        viewModelScope.launch(managerDispatcher) {
            if (!intentStillCurrent(gen, intentSeq)) return@launch
            if (hasStaleAuthFailure()) manager.disconnectByUser()
            if (!intentStillCurrent(gen, intentSeq)) return@launch
            manager.manualRetry()
        }
    }

    fun clearAuthError() { _authError.value = null }

    fun reportNotificationDenied() { snackbarQueue.enqueue(string(R.string.notification_denied)) }

    fun reportPreviewWidth(px: Int) {
        previewWidthPx = previewRequestWidth(px, previewWidthPx)
    }

    fun setProgramScene(name: String) {
        sceneSwitches.trySend(name to tapSeq)
    }

    fun setHoldMode(enabled: Boolean) = manager.setHoldMode(enabled)
    fun setHoldDelayMs(ms: Int) = manager.setHoldDelayMs(ms)
    fun setPreviewEnabled(enabled: Boolean) {
        manager.setPreviewEnabled(enabled)
        if (!enabled) { _preview.value = null; _previewStale.value = false; previewJob?.cancel() }
        else startPreviewLoop()
    }
    fun setPreviewIntervalMs(ms: Int) = manager.setPreviewIntervalMs(ms)
    fun resetSceneOrder(url: String? = null) = manager.resetSceneOrder(url)
    fun onSceneOrderChanged(ordered: List<String>) = manager.onSceneOrderChanged(ordered)

    private fun string(resId: Int): String = getApplication<Application>().getString(resId)

    private fun previewActive(): Boolean =
        manager.previewEnabled.value && foreground.value && _screen.value == UiScreen.Main &&
            manager.connection.value is ConnectionState.Connected && manager.scenes.value.programScene != null

    private fun decodeBounded(bytes: ByteArray, requestedWidth: Int): ImageBitmap? {
        if (bytes.isEmpty() || bytes.size > 20_000_000) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds) }
        val sample = screenshotSampleSize(bounds.outWidth, bounds.outHeight, requestedWidth); if (sample == 0) return null
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
        } catch (e: OutOfMemoryError) { null
        } catch (e: Exception) { null }
    }

    private fun startPreviewLoop() {
        if (!previewActive()) return
        val old = previewJob
        if (old != null && previewJobBlocksStart(old.isActive, old.isCancelled)) return
        lateinit var loopJob: Job
        loopJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            // Fresh single-thread dispatcher per loop: a predecessor parked in screenshot()'s
            // blocking send holds its dispatcher forever, and successors must not queue behind it.
            val dispatcher = Dispatchers.IO.limitedParallelism(1)
            var backoffMs = manager.previewIntervalMs.value.toLong()
            var lastGoodAt = System.nanoTime()
            var unavailableAnnounced = false
            try {
                // Wait (suspending, holding no IO thread) until a cancelled predecessor parked in
                // screenshot()'s blocking send actually finishes, instead of proceeding after one
                // bounded join and stranding this loop's IO thread entering sendLock behind it.
                // The wait is bounded: past the deadline this loop proceeds anyway (its screenshot
                // then waits on sendLock) rather than waiting forever. Identity/active checks stop
                // the wait if this loop is itself superseded. _previewStale stays set over the
                // predecessor's frame until this loop publishes (see startPreviewLoop below).
                val prev = old
                val waitStartedNs = System.nanoTime()
                while (prev != null && prev.isActive && isActive && previewJob === loopJob && previewActive() &&
                    !previewPredecessorWaitTimedOut(waitStartedNs, System.nanoTime(), PREVIEW_PREDECESSOR_WAIT_MS)) {
                    if (withTimeoutOrNull(500L) { prev.join() } != null) break
                }
                while (isActive && previewJob === loopJob && previewActive()) {
                    val width = previewWidthPx
                    val frame = withContext(dispatcher) {
                        val scene = manager.scenes.value.programScene
                        val bytes = if (scene == null) null else try {
                            manager.screenshot(scene, width)
                        } catch (e: CancellationException) { throw e
                        } catch (e: Exception) { null }
                        scene to if (bytes == null) null else decodeBounded(bytes, width)
                    }
                    val scene = frame.first
                    val current = previewJob === loopJob
                    var published = false
                    val bmp = frame.second
                    if (bmp != null && current && previewActive() && manager.scenes.value.programScene == scene) {
                        _preview.value = bmp
                        published = true
                        backoffMs = manager.previewIntervalMs.value.toLong(); lastGoodAt = System.nanoTime(); _previewStale.value = false; unavailableAnnounced = false
                    } else if (scene != null && current && (System.nanoTime() - lastGoodAt) / 1_000_000 >= previewStaleThresholdMs(manager.previewIntervalMs.value)) {
                        _previewStale.value = true
                        if (_preview.value == null && !unavailableAnnounced) { snackbarQueue.enqueue(string(R.string.no_preview)); unavailableAnnounced = true }
                    }
                    val waitStart = System.nanoTime()
                    while (isActive && previewJob === loopJob && previewActive()) {
                        val target = previewWaitMs(published, backoffMs, manager.previewIntervalMs.value)
                        val elapsed = (System.nanoTime() - waitStart) / 1_000_000
                        if (elapsed >= target) break
                        delay(minOf(100L, target - elapsed))
                    }
                    if (!published && current) backoffMs = nextPreviewBackoffMs(backoffMs)
                }
            } finally { if (previewJob === loopJob) { previewJob = null; if (shouldRestartPreviewLoop(isActive, previewActive())) startPreviewLoop() } }
        }
        _previewStale.value = previewStaleAtLoopStart(_preview.value != null)
        previewJob = loopJob; loopJob.start()
    }
}
