"""TLS 1.3 server context with certificate pinning.

Python's `ssl` cannot accept unknown self signed client certificates, so the app connects
without a client certificate until it is paired. Pinned certificates are loaded as trust
anchors: a client that presents an unknown certificate fails the handshake. The connection
code still checks the fingerprint against the pin store, which also covers revoked devices.
"""

import ssl
from collections.abc import Iterable

from remote_control.net.identity import Identity


def server_context(identity: Identity, pinned: Iterable[bytes]) -> ssl.SSLContext:
    """Builds the context for the control and bulk servers. `pinned` are DER certificates."""
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_3
    ctx.load_cert_chain(identity.cert_path, identity.key_path, password=identity.passphrase)
    ctx.verify_mode = ssl.CERT_OPTIONAL
    # Pinned certificates are self signed leaves, not CAs.
    ctx.verify_flags = ssl.VERIFY_X509_PARTIAL_CHAIN
    for cert in pinned:
        trust(ctx, cert)
    return ctx


def trust(ctx: ssl.SSLContext, cert_der: bytes) -> None:
    """Accepts `cert_der` as client certificate from the next handshake on."""
    ctx.load_verify_locations(cadata=cert_der)
