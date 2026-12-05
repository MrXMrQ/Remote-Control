import asyncio
import base64
import os

import pytest
from conftest import Client, ClientCert, connect

from remote_control.net import pairing
from remote_control.net.identity import fingerprint
from remote_control.net.pairing import Pairing, commitment, pairing_code
from remote_control.net.server import ControlServer
from remote_control.net.session import Sessions


def test_vectors_from_protocol_spec() -> None:
    fp_h, fp_a, nh, na = (bytes([b]) * 32 for b in (0x11, 0x22, 0x33, 0x44))
    assert commitment(fp_h, fp_a, nh).hex() == (
        "1da5f7d7d5aae7bc771a13efbfc20418e732cffb83924df4dd3212a52409bbbd"
    )
    assert pairing_code(fp_h, fp_a, nh, na) == "761778"


class FakeEngine:
    port = 47820

    def __init__(self) -> None:
        self.session: tuple[int, bytes] | None = None

    def set_session(self, session_id: int, key: bytes) -> None:
        self.session = (session_id, key)

    def end_session(self) -> None:
        self.session = None


class User:
    """Stands in for the confirmation window on the PC."""

    def __init__(self, accept: bool = True) -> None:
        self.accept = accept
        self.codes: list[str] = []

    async def __call__(self, name: str, code: str) -> bool:
        self.codes.append(code)
        return self.accept


def b64(data: bytes) -> str:
    return base64.b64encode(data).decode()


async def start_pairing(client: Client, cert: bytes) -> str:
    """Runs the app side up to the reveal and returns the code the app shows."""
    await client.hello()
    await client.send("pair.start", {"name": "Pixel", "cert": b64(cert)}, id_=1)
    commit = await client.receive()
    assert commit.type == "pair.commit"
    na = os.urandom(32)
    await client.send("pair.nonce", {"nonce": b64(na)})
    reveal = await client.receive()
    assert reveal.type == "pair.reveal"
    nh = base64.b64decode(reveal.data["nonce"])
    fp_a = fingerprint(cert)
    assert base64.b64decode(commit.data["commit"]) == commitment(client.host_fp, fp_a, nh)
    return pairing_code(client.host_fp, fp_a, nh, na)


async def test_pairing_pins_device_and_allows_session(
    server: ControlServer, client_cert: ClientCert
) -> None:
    cert_path, key_path, der = client_cert
    user, engine = User(), FakeEngine()
    Pairing(server, user)
    Sessions(server, engine)

    client = await connect(server)
    code = await start_pairing(client, der)
    await client.send("pair.confirm")
    assert (await client.receive()).type == "pair.done"
    assert user.codes == [code]
    assert server.pins.get(fingerprint(der)) is not None

    await client.send("session.start", id_=2)
    started = await client.receive()
    assert started.type == "session.started"
    assert engine.session == (started.data["session_id"], base64.b64decode(started.data["key"]))

    client.writer.close()
    await asyncio.sleep(0.05)
    assert engine.session is None

    again = await connect(server, (cert_path, key_path))
    assert (await again.hello()).data["paired"] is True


async def test_rejection_on_pc_cancels(server: ControlServer, client_cert: ClientCert) -> None:
    Pairing(server, User(accept=False))
    client = await connect(server)
    await start_pairing(client, client_cert[2])
    cancel = await client.receive()
    assert (cancel.type, cancel.data["reason"]) == ("pair.cancel", "rejected")
    assert server.pins.all() == []


async def test_timeout(
    server: ControlServer, client_cert: ClientCert, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(pairing, "TIMEOUT", 0.1)
    Pairing(server, User())
    client = await connect(server)
    await start_pairing(client, client_cert[2])
    cancel = await client.receive()
    assert (cancel.type, cancel.data["reason"]) == ("pair.cancel", "timeout")


async def test_busy_and_rate_limit(server: ControlServer, client_cert: ClientCert) -> None:
    Pairing(server, User(accept=False))
    start = {"name": "Pixel", "cert": b64(client_cert[2])}

    first, second = await connect(server), await connect(server)
    await first.hello()
    await second.hello()
    await first.send("pair.start", start, id_=1)
    await first.receive()
    await second.send("pair.start", start, id_=1)
    assert (await second.receive()).data["code"] == "pairing_busy"
    first.writer.close()  # counts as the first failed attempt
    await asyncio.sleep(0.05)

    for _ in range(2):
        client = await connect(server)
        await start_pairing(client, client_cert[2])
        await client.receive()  # pair.cancel rejected
    client = await connect(server)
    await client.hello()
    await client.send("pair.start", start, id_=1)
    assert (await client.receive()).data["code"] == "pairing_rate_limited"


async def test_session_needs_pairing(server: ControlServer) -> None:
    Sessions(server, FakeEngine())
    client = await connect(server)
    await client.hello()
    await client.send("session.start", id_=1)
    assert (await client.receive()).data["code"] == "not_paired"
