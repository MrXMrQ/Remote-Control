import datetime
from pathlib import Path

import pytest
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import NameOID

from remote_control.net import identity


@pytest.fixture
def host_identity(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> identity.Identity:
    """A host identity in a temp dir. DPAPI is replaced, so this also runs off Windows."""
    monkeypatch.setattr(identity.dpapi, "protect", lambda data: data)
    monkeypatch.setattr(identity.dpapi, "unprotect", lambda data: data)
    directory = tmp_path / "host"
    directory.mkdir()
    return identity.load_or_create(directory)


ClientCert = tuple[Path, Path, bytes]


@pytest.fixture
def client_cert(tmp_path: Path) -> ClientCert:
    """Self signed certificate like the app creates: cert path, key path, DER."""
    return make_client_cert(tmp_path)


def make_client_cert(directory: Path, name: str = "app") -> ClientCert:
    key = ec.generate_private_key(ec.SECP256R1())
    subject = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, name)])
    now = datetime.datetime.now(datetime.UTC)
    cert = (
        x509.CertificateBuilder()
        .subject_name(subject)
        .issuer_name(subject)
        .public_key(key.public_key())
        .serial_number(x509.random_serial_number())
        .not_valid_before(now - datetime.timedelta(days=1))
        .not_valid_after(now + datetime.timedelta(days=365))
        .sign(key, hashes.SHA256())
    )
    cert_path, key_path = directory / f"{name}.crt", directory / f"{name}.key"
    cert_path.write_bytes(cert.public_bytes(serialization.Encoding.PEM))
    key_path.write_bytes(
        key.private_bytes(
            serialization.Encoding.PEM,
            serialization.PrivateFormat.PKCS8,
            serialization.NoEncryption(),
        )
    )
    return cert_path, key_path, cert.public_bytes(serialization.Encoding.DER)
