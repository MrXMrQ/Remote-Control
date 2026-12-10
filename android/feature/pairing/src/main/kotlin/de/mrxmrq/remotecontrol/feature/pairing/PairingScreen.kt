package de.mrxmrq.remotecontrol.feature.pairing

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.mrxmrq.remotecontrol.core.network.pairing.PairingError
import de.mrxmrq.remotecontrol.core.network.pairing.PairingState
import de.mrxmrq.remotecontrol.core.ui.RemoteControlTheme

/**
 * Pairing with a PC: the PC shows a 6 digit code, the user types it in here.
 * Back or Cancel cancels the pairing.
 */
@Composable
fun PairingScreen(
    hostName: String,
    step: PairingState,
    onSubmitCode: (String) -> Unit,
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

            is PairingState.EnterCode -> EnterCode(step, onSubmitCode, onReject)

            is PairingState.Failed -> {
                Text(text = stringResource(step.error.message()), textAlign = TextAlign.Center)
                Button(onClick = onBack) { Text(stringResource(R.string.pairing_back)) }
            }
        }
    }
}

@Composable
private fun EnterCode(
    step: PairingState.EnterCode,
    onSubmitCode: (String) -> Unit,
    onReject: () -> Unit
) {
    var code by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(step) {
        if (!step.checking) {
            code = ""
            focus.requestFocus()
        }
    }
    Text(
        text = stringResource(
            if (step.wrongCode) R.string.pairing_wrong_code else R.string.pairing_enter_code
        ),
        textAlign = TextAlign.Center,
        color = if (step.wrongCode) MaterialTheme.colorScheme.error else Color.Unspecified
    )
    OutlinedTextField(
        value = code,
        onValueChange = { input ->
            code = input.filter(Char::isDigit).take(CODE_LENGTH)
            if (code.length == CODE_LENGTH) onSubmitCode(code)
        },
        enabled = !step.checking,
        singleLine = true,
        textStyle = MaterialTheme.typography.displaySmall.copy(
            fontFamily = FontFamily.Monospace,
            textAlign = TextAlign.Center,
            letterSpacing = 8.sp
        ),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        modifier = Modifier.width(240.dp).focusRequester(focus)
    )
    if (step.checking) Progress(stringResource(R.string.pairing_checking))
    OutlinedButton(onClick = onReject) { Text(stringResource(R.string.pairing_reject)) }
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
    PairingError.WrongCode -> R.string.pairing_failed_wrong_code
    PairingError.Timeout -> R.string.pairing_failed_timeout
    PairingError.Busy -> R.string.pairing_failed_busy
    PairingError.RateLimited -> R.string.pairing_failed_rate_limited
    PairingError.ConnectionLost -> R.string.pairing_failed_connection
    PairingError.Failed -> R.string.pairing_failed_other
}

private const val CODE_LENGTH = 6

@Preview(showBackground = true)
@Composable
private fun PairingScreenPreview() {
    RemoteControlTheme {
        PairingScreen("PC-MARVIN", PairingState.EnterCode(), {}, {}, {})
    }
}
