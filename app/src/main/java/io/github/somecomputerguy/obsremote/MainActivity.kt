package io.github.somecomputerguy.obsremote

import android.Manifest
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
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.somecomputerguy.obsremote.ui.AppViewModel
import io.github.somecomputerguy.obsremote.ui.MainScreen
import io.github.somecomputerguy.obsremote.ui.SetupScreen
import io.github.somecomputerguy.obsremote.ui.UiScreen
import io.github.somecomputerguy.obsremote.ui.theme.ObsRemoteTheme
import kotlinx.coroutines.CancellationException

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ObsRemoteTheme {
                val viewModel: AppViewModel = viewModel()
                val screen by viewModel.screen.collectAsStateWithLifecycle()
                val settingsLoaded by viewModel.settingsLoaded.collectAsStateWithLifecycle()
                val shouldBeConnected by viewModel.shouldBeConnected.collectAsStateWithLifecycle()
                val snackbarHostState = remember { SnackbarHostState() }
                val lifecycleOwner = LocalLifecycleOwner.current
                LaunchedEffect(lifecycleOwner) {
                    lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                        viewModel.snackbarEvents.collect { message ->
                            try { snackbarHostState.showSnackbar(message) }
                            catch (e: CancellationException) { if (snackbarHostState.currentSnackbarData?.visuals?.message != message) viewModel.requeueSnackbar(message); throw e }
                        }
                    }
                }
                val context = LocalContext.current
                val notificationLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission(),
                ) { granted -> if (!granted) viewModel.reportNotificationDenied() }
                var notificationAsked by rememberSaveable { mutableStateOf(false) }
                LaunchedEffect(shouldBeConnected) {
                    if (!shouldBeConnected) {
                        notificationAsked = false
                    } else if (!notificationAsked) {
                        notificationAsked = true
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                            PackageManager.PERMISSION_GRANTED
                        ) {
                            runCatching { notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }.onFailure { notificationAsked = false }
                        }
                    }
                }
                LifecycleEventEffect(Lifecycle.Event.ON_START) { viewModel.onStart() }
                LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (!isChangingConfigurations) viewModel.onStop() }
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
                            }
                        }
                    }
                }
            }
        }
    }
}
