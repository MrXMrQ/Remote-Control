import asyncio
import ssl
from pathlib import Path

import pytest
from conftest import connect

from remote_control.net.identity import Identity, fingerprint
from remote_control.net.pins import PinStore
from remote_control.net.server import ControlServer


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
