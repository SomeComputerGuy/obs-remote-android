package io.github.somecomputerguy.obsremote

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import io.github.somecomputerguy.obsremote.ui.theme.ObsRemoteTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ObsRemoteTheme {
                Surface {
                    Text("OBS Remote")
                }
            }
        }
    }
}
