import json
from collections.abc import Callable
from pathlib import Path
from typing import Any

import pytest
from conftest import Client, ClientCert, connect

from remote_control.input.pointer import Pointer
from remote_control.modules.keyboard import Keyboard
from remote_control.net.server import ControlServer


class RecordingEngine:
    def __init__(self) -> None:
        self.calls: list[tuple[str, Any]] = []

    def button(self, button: str, action: str, after: int = 0) -> None:
        self.calls.append(("button", (button, action, after)))

    def configure(
        self,
        sensitivity: float,
        acceleration: float,
        scroll_speed: float,
        natural_scroll: bool,
        jitter_buffer_ms: int,
    ) -> None:
        args = (sensitivity, acceleration, scroll_speed, natural_scroll, jitter_buffer_ms)
        self.calls.append(("configure", args))

    def key(self, code: str, action: str) -> None:
        if code == "Nope":
            raise ValueError("unknown key code Nope")
        self.calls.append(("key", (code, action)))

    def combo(self, codes: list[str]) -> None:
        self.calls.append(("combo", codes))

    def text(self, text: str) -> None:
        self.calls.append(("text", text))


async def paired_client(server: ControlServer, client_cert: ClientCert) -> Client:
    cert_path, key_path, der = client_cert
    first = await connect(server)
    await first.hello()
    server.pin(next(iter(server._connections)), der, "Test")
    client = await connect(server, (cert_path, key_path))
    assert (await client.hello()).data["paired"] is True
    await first.receive()  # core.bye replaced
    return client


@pytest.fixture
def engine() -> RecordingEngine:
    return RecordingEngine()


async def test_button_reaches_engine(
    server: ControlServer, client_cert: ClientCert, engine: RecordingEngine, tmp_path: Path
) -> None:
    Pointer(server, engine, tmp_path / "pointer.json")
    client = await paired_client(server, client_cert)
    await client.send("pointer.button", {"button": "left", "action": "click", "after": 42})
    await client.send("pointer.button", {"button": "back", "action": "click"}, id_=1)
    error = await client.receive()
    assert (error.data["code"], error.re) == ("invalid_message", 1)
    assert ("button", ("left", "click", 42)) in engine.calls


async def test_settings_are_validated_saved_and_sent(
    server: ControlServer, client_cert: ClientCert, engine: RecordingEngine, tmp_path: Path
) -> None:
    path = tmp_path / "pointer.json"
    Pointer(server, engine, path)
    client = await paired_client(server, client_cert)

    await client.send("pointer.set_settings", {"sensitivity": 2, "scroll_speed": 9}, id_=1)
    assert (await client.receive()).data["code"] == "invalid_message"

    changes = {"sensitivity": 2, "natural_scroll": False, "jitter_buffer_ms": 4}
    await client.send("pointer.set_settings", changes, id_=2)
    reply = await client.receive()
    assert (reply.type, reply.re) == ("pointer.settings", 2)
    assert reply.data["sensitivity"] == 2.0
    assert reply.data["scroll_speed"] == 1.0
    assert engine.calls[-1] == ("configure", (2.0, 1.0, 1.0, False, 4))
    assert json.loads(path.read_text())["natural_scroll"] is False

    restarted = Pointer(server, RecordingEngine(), path)
    assert restarted.settings.sensitivity == 2.0


async def test_keyboard(
    server: ControlServer, client_cert: ClientCert, engine: RecordingEngine
) -> None:
    Keyboard(server, engine)
    assert server.modules == {"keyboard": 1}
    client = await paired_client(server, client_cert)

    await client.send("keyboard.key", {"code": "Enter", "action": "press"})
    await client.send("keyboard.combo", {"codes": ["ControlLeft", "KeyC"]})
    await client.send("keyboard.text", {"text": "Hallo ä"})
    await client.send("keyboard.key", {"code": "Nope"}, id_=1)
    error = await client.receive()
    assert (error.data["code"], error.re) == ("invalid_message", 1)
    assert engine.calls == [
        ("key", ("Enter", "press")),
        ("combo", ["ControlLeft", "KeyC"]),
        ("text", "Hallo ä"),
    ]


class FakeWatcher:
    def __init__(self, callback: Callable[[bool], None]) -> None:
        self.callback = callback
        self.stopped = False
        callback(False)

    def stop(self) -> None:
        self.stopped = True


async def test_keyboard_focus_is_sent_while_watched(
    server: ControlServer, client_cert: ClientCert, engine: RecordingEngine
) -> None:
    watchers: list[FakeWatcher] = []

    def watch(callback: Callable[[bool], None]) -> FakeWatcher:
        watchers.append(FakeWatcher(callback))
        return watchers[-1]

    Keyboard(server, engine, watch)
    client = await paired_client(server, client_cert)
    assert watchers == []

    await client.send("keyboard.watch", {"focus": True})
    assert (await client.receive()).data == {"editable": False}
    watchers[0].callback(True)
    focus = await client.receive()
    assert (focus.type, focus.data) == ("keyboard.focus", {"editable": True})

    await client.send("keyboard.watch", {"focus": False})
    await client.send("keyboard.watch", {"focus": "yes"}, id_=1)
    assert (await client.receive()).data["code"] == "invalid_message"
    assert watchers[0].stopped
