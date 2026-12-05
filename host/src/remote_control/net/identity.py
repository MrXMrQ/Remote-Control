"""The host's own certificate and private key.

Created once on first start and never rotated, so pairings survive updates. The private key
is stored as encrypted PEM; its random passphrase is protected with DPAPI.
"""

import datetime
import hashlib
import os
import socket
from dataclasses import dataclass
from pathlib import Path

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import NameOID

from remote_control.platform.win32 import dpapi

CERT_FILE = "host.crt"
KEY_FILE = "host.key"
PASS_FILE = "host.key.pass"
VALID_YEARS = 100


def fingerprint(cert_der: bytes) -> bytes:
    """`fp` from the protocol: SHA-256 of the certificate in DER encoding."""
    return hashlib.sha256(cert_der).digest()


@dataclass(frozen=True)
class Identity:
    cert_path: Path
    key_path: Path
    cert_der: bytes
    passphrase: bytes

    @property
    def fp(self) -> bytes:
        return fingerprint(self.cert_der)


def load_or_create(directory: Path) -> Identity:
    """Loads the host identity from `directory` or creates it on first start."""
    cert_path = directory / CERT_FILE
    if not cert_path.exists():
        _create(directory)
    cert = x509.load_pem_x509_certificate(cert_path.read_bytes())
    passphrase = dpapi.unprotect((directory / PASS_FILE).read_bytes())
    return Identity(
        cert_path=cert_path,
        key_path=directory / KEY_FILE,
        cert_der=cert.public_bytes(serialization.Encoding.DER),
        passphrase=passphrase,
    )


def _create(directory: Path) -> None:
    key = ec.generate_private_key(ec.SECP256R1())
    passphrase = os.urandom(32).hex().encode()
    common_name = f"Remote Control {socket.gethostname()}"
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, common_name)])
    now = datetime.datetime.now(datetime.UTC)
    cert = (
        x509.CertificateBuilder()
        .subject_name(name)
        .issuer_name(name)
        .public_key(key.public_key())
        .serial_number(x509.random_serial_number())
        .not_valid_before(now - datetime.timedelta(days=1))
        .not_valid_after(now + datetime.timedelta(days=365 * VALID_YEARS))
        .add_extension(x509.BasicConstraints(ca=False, path_length=None), critical=True)
        .add_extension(x509.SubjectKeyIdentifier.from_public_key(key.public_key()), critical=False)
        .sign(key, hashes.SHA256())
    )
    key_pem = key.private_bytes(
        serialization.Encoding.PEM,
        serialization.PrivateFormat.PKCS8,
        serialization.BestAvailableEncryption(passphrase),
    )
    # The certificate is written last: its presence marks a complete identity.
    _write(directory / PASS_FILE, dpapi.protect(passphrase))
    _write(directory / KEY_FILE, key_pem)
    _write(directory / CERT_FILE, cert.public_bytes(serialization.Encoding.PEM))


def _write(path: Path, data: bytes) -> None:
    tmp = path.with_suffix(path.suffix + ".tmp")
    tmp.write_bytes(data)
    tmp.replace(path)
