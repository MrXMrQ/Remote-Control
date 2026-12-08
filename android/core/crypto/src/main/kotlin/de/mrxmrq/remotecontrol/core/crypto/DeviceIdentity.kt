package de.mrxmrq.remotecontrol.core.crypto

import java.security.PrivateKey
import java.security.cert.X509Certificate

/** The app's own certificate and private key. The key may live in hardware and not be exportable. */
class DeviceIdentity(val certificate: X509Certificate, val privateKey: PrivateKey) {
    val certDer: ByteArray get() = certificate.encoded
    val fp: ByteArray get() = fingerprint(certDer)
}
