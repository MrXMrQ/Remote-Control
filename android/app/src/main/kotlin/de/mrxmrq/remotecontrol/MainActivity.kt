package de.mrxmrq.remotecontrol

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import de.mrxmrq.remotecontrol.core.protocol.Protocol
import de.mrxmrq.remotecontrol.core.ui.RemoteControlTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            RemoteControlTheme {
                Scaffold { padding ->
                    Box(
                        modifier = Modifier.fillMaxSize().padding(padding),
                        contentAlignment = Alignment.Center
                    ) {
                        StartScreen()
                    }
                }
            }
        }
    }
}

@Composable
private fun StartScreen() {
    Text("Remote Control · protocol v${Protocol.VERSION}")
}

@Preview
@Composable
private fun StartScreenPreview() {
    RemoteControlTheme { StartScreen() }
}
