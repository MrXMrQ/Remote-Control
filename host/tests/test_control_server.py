import asyncio
import ssl
from collections.abc import AsyncIterator
from pathlib import Path
from typing import Any

import pytest

from remote_control.net.framing import MAX_CONTROL_FRAME, Message, read_message
from remote_control.net.identity import Identity, fingerprint
from remote_control.net.pins import PinStore
from remote_control.net.server import ControlServer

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
async def server(host_identity: Identity, tmp_path: Path) -> AsyncIterator[ControlServer]:
    server = ControlServer(
        host_identity, PinStore(tmp_path / "devices.json"), host="127.0.0.1", port=0
    )
    await server.start()
    yield server
    await server.stop()


async def test_unpaired_connection(server: ControlServer) -> None:
    client = await connect(server)
    welcome = await client.hello()
    assert welcome.type == "core.welcome"
    assert welcome.data["paired"] is False
    assert welcome.data["protocol"] == 1
    assert client.host_fp == server.identity.fp

    await client.send("pointer.button", {"button": "left"}, id_=1)
    error = await client.receive()
    assert (error.type, error.data["code"], error.re) == ("core.error", "not_paired", 1)

    await client.send("core.ping")
    assert (await client.receive()).type == "core.pong"


async def test_pinned_certificate_is_paired(
    host_identity: Identity, client_cert: tuple[Path, Path, bytes], tmp_path: Path
) -> None:
    cert_path, key_path, der = client_cert
    pins = PinStore(tmp_path / "devices.json")
    pins.add(der, "Test")
    server = ControlServer(host_identity, pins, host="127.0.0.1", port=0)
    await server.start()
    try:
        client = await connect(server, (cert_path, key_path))
        welcome = await client.hello()
        assert welcome.data["paired"] is True

        await client.send("pointer.unknown", id_=7)
        error = await client.receive()
        assert (error.data["code"], error.re) == ("unknown_type", 7)

        await server.revoke(fingerprint(der))
        bye = await client.receive()
        assert (bye.type, bye.data["reason"]) == ("core.bye", "revoked")
    finally:
        await server.stop()


async def test_pin_after_pairing_allows_certificate(
    server: ControlServer, client_cert: tuple[Path, Path, bytes]
) -> None:
    cert_path, key_path, der = client_cert
    first = await connect(server)
    await first.hello()
    conn = next(iter(server._connections))
    server.pin(conn, der, "Test")

    second = await connect(server, (cert_path, key_path))
    assert (await second.hello()).data["paired"] is True
    bye = await first.receive()
    assert (bye.type, bye.data["reason"]) == ("core.bye", "replaced")


async def test_unknown_certificate_fails_handshake(
    server: ControlServer, client_cert: tuple[Path, Path, bytes]
) -> None:
    cert_path, key_path, _ = client_cert
    with pytest.raises((ssl.SSLError, ConnectionError, asyncio.IncompleteReadError)):
        client = await connect(server, (cert_path, key_path))
        await client.hello()


async def test_wrong_protocol_version_closes(server: ControlServer) -> None:
    client = await connect(server)
    await client.send("core.hello", {"protocol": 2})
    error = await client.receive()
    assert error.data["code"] == "version_unsupported"
    with pytest.raises(asyncio.IncompleteReadError):
        await client.receive()
