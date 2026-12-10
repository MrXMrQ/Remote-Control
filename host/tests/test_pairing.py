import asyncio
import base64
import os

import pytest
from conftest import Client, ClientCert, connect

from remote_control.net import cpace, pairing
from remote_control.net.framing import Message
from remote_control.net.identity import fingerprint
from remote_control.net.pairing import Pairing, channel_id
from remote_control.net.server import ControlServer
from remote_control.net.session import Sessions


def test_codes_have_six_digits() -> None:
    codes = {pairing.new_code() for _ in range(2000)}
    assert all(len(code) == 6 and code.isdigit() for code in codes)
    assert len(codes) > 1900


class FakeEngine:
    port = 47820

    def __init__(self) -> None:
        self.session: tuple[int, bytes] | None = None

    def set_session(self, session_id: int, key: bytes) -> None:
        self.session = (session_id, key)

    def end_session(self) -> None:
        self.session = None

    def stats(self) -> dict[str, int]:
        return {}


class Display:
    """Stands in for the pairing window on the PC."""

    def __init__(self) -> None:
        self.codes: list[str] = []
        self.visible = False

    def show(self, name: str, code: str) -> None:
        self.codes.append(code)
        self.visible = True

    def hide(self) -> None:
        self.visible = False


def b64(data: bytes) -> str:
    return base64.b64encode(data).decode()


async def open_(server: ControlServer) -> Client:
    client = await connect(server)
    await client.hello()
    return client


async def start(client: Client, cert: bytes) -> Message:
    na = os.urandom(pairing.NONCE_SIZE)
    await client.send("pair.start", {"name": "Pixel", "cert": b64(cert), "nonce": b64(na)}, 1)
    reply = await client.receive()
    if reply.type == "pair.started":
        reply.data["sid"] = na + base64.b64decode(reply.data["nonce"])
    return reply


async def enter_code(client: Client, cert: bytes, code: str, sid: bytes) -> bytes | None:
    """Runs the app side of CPace. Returns the tag Ta, or None if the host's tag did not match."""
    app = cpace.Initiator(code.encode(), channel_id(fingerprint(cert), client.host_fp), sid)
    await client.send("pair.share", {"share": b64(app.share)})
    reply = await client.receive()
    assert reply.type == "pair.share"
    decode = base64.b64decode
    return app.finish(decode(reply.data["share"]), decode(reply.data["confirm"]))


async def pair(client: Client, cert: bytes, display: Display) -> Message:
    started = await start(client, cert)
    assert started.type == "pair.started"
    tag = await enter_code(client, cert, display.codes[-1], started.data["sid"])
    assert tag is not None
    await client.send("pair.confirm", {"confirm": b64(tag)})
    return await client.receive()


async def test_pairing_pins_device_and_allows_session(
    server: ControlServer, client_cert: ClientCert
) -> None:
    cert_path, key_path, der = client_cert
    display, engine = Display(), FakeEngine()
    Pairing(server, display)
    Sessions(server, engine)

    client = await open_(server)
    assert (await pair(client, der, display)).type == "pair.done"
    assert not display.visible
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


async def test_wrong_code(server: ControlServer, client_cert: ClientCert) -> None:
    display = Display()
    Pairing(server, display)
    client = await open_(server)
    started = await start(client, client_cert[2])
    wrong = f"{(int(display.codes[-1]) + 1) % 1_000_000:06d}"
    assert await enter_code(client, client_cert[2], wrong, started.data["sid"]) is None
    await client.send("pair.cancel", {"reason": "wrong_code"})
    assert server.pins.all() == []

    # A new attempt right after it on the same connection gets a new code
    assert (await pair(client, client_cert[2], display)).type == "pair.done"
    assert len(display.codes) == 2
    assert not display.visible


async def test_bad_tag_from_app(server: ControlServer, client_cert: ClientCert) -> None:
    display = Display()
    Pairing(server, display)
    client = await open_(server)
    started = await start(client, client_cert[2])
    await enter_code(client, client_cert[2], display.codes[-1], started.data["sid"])
    await client.send("pair.confirm", {"confirm": b64(bytes(pairing.TAG_SIZE))})
    cancel = await client.receive()
    assert (cancel.type, cancel.data["reason"]) == ("pair.cancel", "wrong_code")
    assert server.pins.all() == []


async def test_low_order_share(server: ControlServer, client_cert: ClientCert) -> None:
    Pairing(server, Display())
    client = await open_(server)
    await start(client, client_cert[2])
    await client.send("pair.share", {"share": b64(bytes(32))})
    cancel = await client.receive()
    assert (cancel.type, cancel.data["reason"]) == ("pair.cancel", "wrong_code")


async def test_timeout(
    server: ControlServer, client_cert: ClientCert, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr(pairing, "TIMEOUT", 0.1)
    display = Display()
    Pairing(server, display)
    client = await open_(server)
    await start(client, client_cert[2])
    cancel = await client.receive()
    assert (cancel.type, cancel.data["reason"]) == ("pair.cancel", "timeout")
    assert not display.visible


async def test_busy_and_rate_limit(server: ControlServer, client_cert: ClientCert) -> None:
    Pairing(server, Display())
    first, second = await open_(server), await open_(server)
    assert (await start(first, client_cert[2])).type == "pair.started"
    assert (await start(second, client_cert[2])).data["code"] == "pairing_busy"
    first.writer.close()  # counts as the first failed attempt
    await asyncio.sleep(0.05)

    for _ in range(2):
        client = await open_(server)
        await start(client, client_cert[2])
        await client.send("pair.cancel", {"reason": "rejected"})
        await asyncio.sleep(0.05)
    client = await open_(server)
    assert (await start(client, client_cert[2])).data["code"] == "pairing_rate_limited"


async def test_session_needs_pairing(server: ControlServer) -> None:
    Sessions(server, FakeEngine())
    client = await connect(server)
    await client.hello()
    await client.send("session.start", id_=1)
    assert (await client.receive()).data["code"] == "not_paired"
