package de.mrxmrq.remotecontrol.core.crypto

/** Inputs for the CPace run during pairing, see docs/PROTOCOL.md (Pairing). */
object PairingCode {
    const val LENGTH = 6
    const val NONCE_SIZE = 16

    fun nonce(): ByteArray = Cpace.random(NONCE_SIZE)

    fun isValid(code: String) = code.length == LENGTH && code.all { it in '0'..'9' }

    /** CPace CI: protocol label, then the initiator (app) and responder (host) fp. */
    fun channelId(appFp: ByteArray, hostFp: ByteArray): ByteArray =
        Cpace.lvCat("rc-pair-v2".encodeToByteArray(), appFp, hostFp)
}
