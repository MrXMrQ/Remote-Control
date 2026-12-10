package de.mrxmrq.remotecontrol.core.network.pairing

import de.mrxmrq.remotecontrol.core.crypto.Cpace
import de.mrxmrq.remotecontrol.core.crypto.CpaceInitiator
import de.mrxmrq.remotecontrol.core.crypto.DeviceIdentity
import de.mrxmrq.remotecontrol.core.crypto.PairingCode
import de.mrxmrq.remotecontrol.core.network.control.ControlConnection
import de.mrxmrq.remotecontrol.core.protocol.Message
import de.mrxmrq.remotecontrol.core.protocol.ProtocolError
import de.mrxmrq.remotecontrol.core.protocol.bytes
import de.mrxmrq.remotecontrol.core.protocol.jsonData
import de.mrxmrq.remotecontrol.core.protocol.string
import java.io.IOException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout

sealed interface PairingState {
    data object Starting : PairingState

    /**
     * The PC shows a code, the user types it in. [wrongCode] is true after a wrong code; the PC
     * then shows a new one. [checking] is true while the typed code is being checked.
     */
    data class EnterCode(val wrongCode: Boolean = false, val checking: Boolean = false) :
        PairingState

    data object Done : PairingState

    data class Failed(val error: PairingError) : PairingState
}

enum class PairingError {
    /** The user cancelled on the phone or on the PC. */
    Rejected,

    /** The PC did not accept the code. Someone in the middle may have tried a code. */
    WrongCode,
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
 * The PC shows a code; the user types it in and the app calls [submitCode]. A wrong code
 * starts a new attempt with a new code. After [PairingState.Done] the connection counts as
 * paired on the host.
 */
class PairingClient(
    private val connection: ControlConnection,
    private val identity: DeviceIdentity,
    private val deviceName: String
) {
    private val mutableState = MutableStateFlow<PairingState>(PairingState.Starting)
    val state: StateFlow<PairingState> = mutableState.asStateFlow()

    private val codes = Channel<String>(Channel.CONFLATED)

    /** Runs the exchange until it is done or failed and returns the final state. */
    suspend fun run(): PairingState {
        try {
            var wrongCode = false
            while (!attempt(wrongCode)) wrongCode = true
            mutableState.value = PairingState.Done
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

    /** The user typed the code shown on the PC. */
    fun submitCode(code: String) {
        val current = state.value
        if (current !is PairingState.EnterCode || current.checking || !PairingCode.isValid(code)) {
            return
        }
        mutableState.value = current.copy(checking = true)
        codes.trySend(code)
    }

    /** The user cancelled or left the screen. */
    suspend fun reject() {
        if (state.value is PairingState.Done || state.value is PairingState.Failed) return
        fail(PairingError.Rejected)
        notifyHost("rejected")
    }

    /** One attempt with a new code on the PC. Returns false if the user typed a wrong code. */
    private suspend fun attempt(wrongCode: Boolean): Boolean = withTimeout(TIMEOUT_MS) {
        val appNonce = PairingCode.nonce()
        val started = connection.request(
            "pair.start",
            jsonData(
                "name" to deviceName,
                "cert" to identity.certDer,
                "nonce" to appNonce
            )
        )
        if (started.type != "pair.started") {
            throw ProtocolError("invalid_message", "expected pair.started")
        }
        val hostNonce = started.data.bytes("nonce", PairingCode.NONCE_SIZE)
            ?: throw malformed("nonce")
        mutableState.value = PairingState.EnterCode(wrongCode)

        val cpace = CpaceInitiator(
            prs = awaitCode().encodeToByteArray(),
            ci = PairingCode.channelId(identity.fp, connection.hostFp),
            sid = appNonce + hostNonce
        )
        connection.send("pair.share", jsonData("share" to cpace.share))
        val reply = expect("pair.share").data
        val tag = cpace.finish(
            reply.bytes("share", Cpace.SHARE_SIZE) ?: throw malformed("share"),
            reply.bytes("confirm", Cpace.TAG_SIZE) ?: throw malformed("confirm")
        )
        if (tag == null) {
            notifyHost("wrong_code")
            return@withTimeout false
        }
        connection.send("pair.confirm", jsonData("confirm" to tag))
        expect("pair.done")
        true
    }

    /** Waits for [submitCode] while watching for `pair.cancel` from the host. */
    private suspend fun awaitCode(): String {
        while (true) {
            val code = select<String?> {
                codes.onReceive { it }
                connection.incoming.onReceive { message ->
                    stopOnCancel(message)
                    null
                }
            }
            if (code != null) return code
        }
    }

    /** Next `pair.*` message, which must be [type]. */
    private suspend fun expect(type: String): Message {
        while (true) {
            val message = connection.incoming.receive()
            if (message.type == type) return message
            stopOnCancel(message)
            if (message.namespace == "pair") {
                throw ProtocolError("invalid_message", "unexpected ${message.type}")
            }
        }
    }

    /** `pair.cancel` and `core.error` from the host end the pairing. */
    private fun stopOnCancel(message: Message) {
        when (message.type) {
            "pair.cancel" -> throw Cancelled(message.data.string("reason").toError())
            "core.error" -> throw ProtocolError(message.data.string("code") ?: "internal")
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
        "wrong_code" -> PairingError.WrongCode
        "timeout" -> PairingError.Timeout
        else -> PairingError.Failed
    }

    private fun malformed(field: String) =
        ProtocolError("invalid_message", "$field is missing or malformed")

    private class Cancelled(val error: PairingError) : Exception()

    private companion object {
        /** A bit longer than the host's 60 s, so the host's timeout usually comes first. */
        const val TIMEOUT_MS = 65_000L
    }
}
