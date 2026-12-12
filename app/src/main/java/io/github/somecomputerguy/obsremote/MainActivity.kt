package io.github.somecomputerguy.obsremote

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.somecomputerguy.obsremote.ui.AppViewModel
import io.github.somecomputerguy.obsremote.ui.MainScreen
import io.github.somecomputerguy.obsremote.ui.SetupScreen
import io.github.somecomputerguy.obsremote.ui.UiScreen
import io.github.somecomputerguy.obsremote.ui.theme.ObsRemoteTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ObsRemoteTheme {
                val viewModel: AppViewModel = viewModel()
                val screen by viewModel.screen.collectAsStateWithLifecycle()
                LifecycleEventEffect(Lifecycle.Event.ON_START) { viewModel.onStart() }
                LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (!isChangingConfigurations) viewModel.onStop() }
                Surface(Modifier.fillMaxSize()) {
                    when (screen) {
                        UiScreen.Setup -> SetupScreen(viewModel)
                        UiScreen.Main -> MainScreen(viewModel)
                    }
                }
            }
        }
    }
}
