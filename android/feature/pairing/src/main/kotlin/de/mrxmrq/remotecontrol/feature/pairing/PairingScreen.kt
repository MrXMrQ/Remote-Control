package de.mrxmrq.remotecontrol.feature.pairing

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import de.mrxmrq.remotecontrol.core.network.pairing.PairingError
import de.mrxmrq.remotecontrol.core.network.pairing.PairingState
import de.mrxmrq.remotecontrol.core.ui.RemoteControlTheme

/**
 * Pairing with a PC: both screens show a 6 digit code, the user confirms on both.
 * Back or Cancel rejects the pairing.
 */
@Composable
fun PairingScreen(
    hostName: String,
    step: PairingState,
    onConfirm: () -> Unit,
    onReject: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = if (step is PairingState.Failed) onBack else onReject)
    Column(
        modifier = modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = stringResource(R.string.pairing_title, hostName),
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center
        )
        when (step) {
            PairingState.Starting, PairingState.Done -> Progress(
                stringResource(R.string.pairing_connecting)
            )

            is PairingState.CompareCode -> CompareCode(step, onConfirm, onReject)

            is PairingState.Failed -> {
                Text(text = stringResource(step.error.message()), textAlign = TextAlign.Center)
                Button(onClick = onBack) { Text(stringResource(R.string.pairing_back)) }
            }
        }
    }
}

@Composable
private fun CompareCode(
    step: PairingState.CompareCode,
    onConfirm: () -> Unit,
    onReject: () -> Unit
) {
    Text(
        text = "${step.code.take(3)} ${step.code.drop(3)}",
        style = MaterialTheme.typography.displayMedium,
        fontFamily = FontFamily.Monospace
    )
    if (step.confirmed) {
        Progress(stringResource(R.string.pairing_waiting_for_pc))
        OutlinedButton(onClick = onReject) { Text(stringResource(R.string.pairing_reject)) }
    } else {
        Text(text = stringResource(R.string.pairing_compare), textAlign = TextAlign.Center)
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            OutlinedButton(onClick = onReject) { Text(stringResource(R.string.pairing_reject)) }
            Button(onClick = onConfirm) { Text(stringResource(R.string.pairing_confirm)) }
        }
    }
}

@Composable
internal fun Progress(text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
        Text(text)
    }
}

private fun PairingError.message() = when (this) {
    PairingError.Rejected -> R.string.pairing_failed_rejected
    PairingError.Mismatch -> R.string.pairing_failed_mismatch
    PairingError.Timeout -> R.string.pairing_failed_timeout
    PairingError.Busy -> R.string.pairing_failed_busy
    PairingError.RateLimited -> R.string.pairing_failed_rate_limited
    PairingError.ConnectionLost -> R.string.pairing_failed_connection
    PairingError.Failed -> R.string.pairing_failed_other
}

@Preview(showBackground = true)
@Composable
private fun PairingScreenPreview() {
    RemoteControlTheme {
        PairingScreen("PC-MARVIN", PairingState.CompareCode("761778"), {}, {}, {})
    }
}
