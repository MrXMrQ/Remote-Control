package de.mrxmrq.remotecontrol.core.network.pairing

import de.mrxmrq.remotecontrol.core.crypto.DeviceIdentity
import de.mrxmrq.remotecontrol.core.crypto.PairingCode
import de.mrxmrq.remotecontrol.core.network.control.ControlConnection
import de.mrxmrq.remotecontrol.core.protocol.Message
import de.mrxmrq.remotecontrol.core.protocol.ProtocolError
import de.mrxmrq.remotecontrol.core.protocol.bytes
import de.mrxmrq.remotecontrol.core.protocol.jsonData
import de.mrxmrq.remotecontrol.core.protocol.string
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeout

sealed interface PairingState {
    data object Starting : PairingState

    /** Both screens show [code]. [confirmed] is true once the user confirmed on the phone. */
    data class CompareCode(val code: String, val confirmed: Boolean = false) : PairingState

    data object Done : PairingState

    data class Failed(val error: PairingError) : PairingState
}

enum class PairingError {
    /** The user rejected the code on the phone or on the PC. */
    Rejected,

    /** The host broke the commitment: someone may be in the middle. */
    Mismatch,
    Timeout,

    /** Another phone is pairing right now. */
    Busy,

    /** Too many failed attempts, the PC refuses pairing for a few minutes. */
    RateLimited,
    ConnectionLost,
    Failed
}

/**
 * Pairing on a control connection with `paired: false`, see docs/PROTOCOL.md (Pairing).
 * The user compares the code in [state] with the PC and calls [confirm] or [reject].
 * After [PairingState.Done] the connection counts as paired on the host.
 */
class PairingClient(
    private val connection: ControlConnection,
    private val identity: DeviceIdentity,
    private val deviceName: String
) {
    private val mutableState = MutableStateFlow<PairingState>(PairingState.Starting)
    val state: StateFlow<PairingState> = mutableState.asStateFlow()

    /** Runs the exchange until it is done or failed and returns the final state. */
    suspend fun run(): PairingState {
        try {
            withTimeout(TIMEOUT_MS) { exchange() }
        } catch (e: TimeoutCancellationException) {
            notifyHost("timeout")
            fail(PairingError.Timeout)
        } catch (e: Cancelled) {
            fail(e.error)
        } catch (e: ProtocolError) {
            fail(
                when (e.code) {
                    "pairing_busy" -> PairingError.Busy
                    "pairing_rate_limited" -> PairingError.RateLimited
                    else -> PairingError.Failed
                }
            )
        } catch (e: IOException) {
            fail(PairingError.ConnectionLost)
        }
        return state.value
    }

    /** The user confirmed that both codes match. */
    suspend fun confirm() {
        val current = state.value
        if (current !is PairingState.CompareCode || current.confirmed) return
        mutableState.value = current.copy(confirmed = true)
        connection.send("pair.confirm")
    }

    /** The user rejected the code or left the screen. */
    suspend fun reject() {
        if (state.value is PairingState.Done || state.value is PairingState.Failed) return
        fail(PairingError.Rejected)
        notifyHost("rejected")
    }

    private suspend fun exchange() {
        val hostFp = connection.hostFp
        val appFp = identity.fp
        val start = connection.request(
            "pair.start",
            jsonData(
                "name" to deviceName,
                "cert" to identity.certDer
            )
        )
        if (start.type !=
            "pair.commit"
        ) {
            throw ProtocolError("invalid_message", "expected pair.commit")
        }
        val commitment = start.data.bytes("commit", HASH_SIZE) ?: throw malformed("commit")

        val appNonce = PairingCode.nonce()
        connection.send("pair.nonce", jsonData("nonce" to appNonce))
        val hostNonce = expect("pair.reveal").data.bytes("nonce", PairingCode.NONCE_SIZE)
            ?: throw malformed("nonce")
        if (!MessageDigest.isEqual(PairingCode.commitment(hostFp, appFp, hostNonce), commitment)) {
            notifyHost("mismatch")
            throw Cancelled(PairingError.Mismatch)
        }

        mutableState.value =
            PairingState.CompareCode(PairingCode.code(hostFp, appFp, hostNonce, appNonce))
        expect("pair.done")
        if ((state.value as? PairingState.CompareCode)?.confirmed != true) {
            throw ProtocolError("invalid_message", "pair.done before the user confirmed")
        }
        mutableState.value = PairingState.Done
    }

    /** Next `pair.*` message, which must be [type]. `pair.cancel` from the host ends the pairing. */
    private suspend fun expect(type: String): Message {
        while (true) {
            val message = connection.incoming.receive()
            when {
                message.type == "pair.cancel" -> throw Cancelled(
                    message.data.string("reason").toError()
                )

                message.type == "core.error" -> throw ProtocolError(
                    message.data.string("code") ?: "internal"
                )

                message.type == type -> return message

                message.namespace == "pair" -> throw ProtocolError(
                    "invalid_message",
                    "unexpected ${message.type}"
                )
            }
        }
    }

    private suspend fun notifyHost(reason: String) {
        runCatching { connection.send("pair.cancel", jsonData("reason" to reason)) }
    }

    /** Keeps the first failure, e.g. a rejection by the user before the connection closes. */
    private fun fail(error: PairingError) {
        mutableState.update { if (it is PairingState.Failed) it else PairingState.Failed(error) }
    }

    private fun String?.toError() = when (this) {
        "rejected" -> PairingError.Rejected
        "mismatch" -> PairingError.Mismatch
        "timeout" -> PairingError.Timeout
        else -> PairingError.Failed
    }

    private fun malformed(field: String) =
        ProtocolError("invalid_message", "$field is missing or malformed")

    private class Cancelled(val error: PairingError) : Exception()

    private companion object {
        /** A bit longer than the host's 60 s, so the host's timeout usually comes first. */
        const val TIMEOUT_MS = 65_000L
        const val HASH_SIZE = 32
    }
}
