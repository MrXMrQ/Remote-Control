import asyncio
import datetime
import ssl
from collections.abc import AsyncIterator
from pathlib import Path
from typing import Any

import pytest
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import NameOID

from remote_control.net import identity
from remote_control.net.framing import MAX_CONTROL_FRAME, Message, read_message
from remote_control.net.identity import fingerprint
from remote_control.net.pins import PinStore
from remote_control.net.server import ControlServer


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


HELLO = Message("core.hello", {"protocol": 1, "channel": "control", "device": {"name": "Test"}})


class Client:
    def __init__(self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
        self.reader, self.writer = reader, writer
        der = writer.get_extra_info("ssl_object").getpeercert(binary_form=True)
        self.host_fp = fingerprint(der)

    async def send(self, type_: str, data: dict[str, Any] | None = None, id_: int | None = None):
        self.writer.write(Message(type_, data or {}, id=id_).encode())
        await self.writer.drain()

    async def receive(self) -> Message:
        async with asyncio.timeout(2):
            return await read_message(self.reader, MAX_CONTROL_FRAME)

    async def hello(self) -> Message:
        self.writer.write(HELLO.encode())
        return await self.receive()


async def connect(server: ControlServer, cert: tuple[Path, Path] | None = None) -> Client:
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.check_hostname = False
    ctx.verify_mode = ssl.CERT_NONE  # the app pins the host fp instead
    if cert:
        ctx.load_cert_chain(*cert)
    reader, writer = await asyncio.open_connection("127.0.0.1", server.port, ssl=ctx)
    return Client(reader, writer)


@pytest.fixture
async def server(host_identity: identity.Identity, tmp_path: Path) -> AsyncIterator[ControlServer]:
    server = ControlServer(
        host_identity, PinStore(tmp_path / "devices.json"), host="127.0.0.1", port=0
    )
    await server.start()
    yield server
    await server.stop()
