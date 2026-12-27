package io.github.somecomputerguy.obsremote

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.somecomputerguy.obsremote.ui.AboutScreen
import io.github.somecomputerguy.obsremote.ui.AppViewModel
import io.github.somecomputerguy.obsremote.ui.MainScreen
import io.github.somecomputerguy.obsremote.ui.SettingsScreen
import io.github.somecomputerguy.obsremote.ui.SetupScreen
import io.github.somecomputerguy.obsremote.ui.UiScreen
import io.github.somecomputerguy.obsremote.ui.theme.ObsRemoteTheme

internal fun notificationDenialSnackbar(rationaleBefore: Boolean, rationaleAfter: Boolean, firstAsk: Boolean): Boolean = rationaleBefore || rationaleAfter || firstAsk

// New episode on first entry or after a genuine stop, not on rotation recreation.
internal fun notificationEpisodeIsNew(began: Boolean, stopped: Boolean): Boolean = !began || stopped

internal fun notificationLaunchAllowed(askedThisEpisode: Boolean, requestPending: Boolean): Boolean =
    !askedThisEpisode && !requestPending

// Android 17+ blocks LAN connections until the user allows local network access.
internal fun connectPermissions(sdk: Int): List<String> = buildList {
    if (sdk >= Build.VERSION_CODES.CINNAMON_BUN) add(Manifest.permission.ACCESS_LOCAL_NETWORK)
    if (sdk >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
}

internal class ForegroundEpisodeState : ViewModel() {
    var began = false
    var stopped = false
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ObsRemoteTheme {
                val viewModel: AppViewModel = viewModel()
                val episodeState: ForegroundEpisodeState = viewModel()
                val screen by viewModel.screen.collectAsStateWithLifecycle()
                val settingsLoaded by viewModel.settingsLoaded.collectAsStateWithLifecycle()
                val shouldBeConnected by viewModel.shouldBeConnected.collectAsStateWithLifecycle()
                val snackbarHostState = remember { SnackbarHostState() }
                val lifecycleOwner = LocalLifecycleOwner.current
                LaunchedEffect(lifecycleOwner) {
                    lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                        viewModel.snackbarEvents.collect { snackbarHostState.showSnackbar(it) }
                    }
                }
                val context = LocalContext.current
                val notificationPrefs = remember(context) { context.getSharedPreferences("main_activity", Context.MODE_PRIVATE) }
                var permissionsAskedThisEpisode by rememberSaveable { mutableStateOf(false) }
                var startedTick by rememberSaveable { mutableStateOf(0) }
                var notificationEverAsked by remember { mutableStateOf(notificationPrefs.getBoolean("notification_ever_asked", false)) }
                var rationaleBefore by rememberSaveable { mutableStateOf(false) }
                var firstAskPending by rememberSaveable { mutableStateOf(false) }
                var permissionRequestPending by rememberSaveable { mutableStateOf(false) }
                val permissionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestMultiplePermissions(),
                ) { results ->
                    permissionRequestPending = false
                    if (results[Manifest.permission.ACCESS_LOCAL_NETWORK] == true) viewModel.onLocalNetworkGranted()
                    if (results[Manifest.permission.POST_NOTIFICATIONS] == false && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        notificationDenialSnackbar(rationaleBefore, this@MainActivity.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS), firstAskPending)
                    ) viewModel.reportNotificationDenied()
                }
                LaunchedEffect(shouldBeConnected, startedTick) {
                    if (!shouldBeConnected) return@LaunchedEffect
                    lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                        if (!notificationLaunchAllowed(permissionsAskedThisEpisode, permissionRequestPending)) return@repeatOnLifecycle
                        val missing = connectPermissions(Build.VERSION.SDK_INT).filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
                        if (missing.isEmpty()) return@repeatOnLifecycle
                        val askNotifications = Manifest.permission.POST_NOTIFICATIONS in missing
                        if (askNotifications) {
                            rationaleBefore = this@MainActivity.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
                            firstAskPending = !notificationEverAsked
                        }
                        permissionsAskedThisEpisode = true
                        permissionRequestPending = true
                        if (runCatching { permissionLauncher.launch(missing.toTypedArray()) }.isSuccess) {
                            if (askNotifications) {
                                notificationEverAsked = true
                                notificationPrefs.edit().putBoolean("notification_ever_asked", true).apply()
                            }
                        }
                        else { permissionsAskedThisEpisode = false; permissionRequestPending = false; if (askNotifications) viewModel.reportNotificationDenied() }
                    }
                }
                LifecycleEventEffect(Lifecycle.Event.ON_START) {
                    if (notificationEpisodeIsNew(episodeState.began, episodeState.stopped)) { permissionsAskedThisEpisode = false; permissionRequestPending = false; startedTick++ }
                    episodeState.began = true; episodeState.stopped = false
                    viewModel.onStart()
                }
                LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
                    if (!isChangingConfigurations) { episodeState.stopped = true; viewModel.onStop() }
                }
                Scaffold(snackbarHost = {
                    SnackbarHost(snackbarHostState) { data ->
                        Snackbar { Text(data.visuals.message, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                    }
                }) {
                    Surface(Modifier.fillMaxSize()) {
                        if (settingsLoaded) {
                            when (screen) {
                                UiScreen.Setup -> SetupScreen(viewModel)
                                UiScreen.Main -> MainScreen(viewModel)
                                UiScreen.Settings -> SettingsScreen(viewModel)
                                UiScreen.About -> AboutScreen(onBack = { viewModel.closeAbout() })
                            }
                        }
                    }
                }
            }
        }
    }
}
