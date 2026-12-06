"""Module `keyboard`: keys, shortcuts and text, see docs/PROTOCOL.md (Keyboard)."""

from typing import Any, Protocol

from remote_control.net.framing import Message, ProtocolError
from remote_control.net.server import Connection, ControlServer

NAMESPACE = "keyboard"
VERSION = 1
ACTIONS = ("down", "up", "press")
MAX_TEXT = 4096


class KeyboardEngine(Protocol):
    def key(self, code: str, action: str) -> None: ...
    def combo(self, codes: list[str]) -> None: ...
    def text(self, text: str) -> None: ...


class Keyboard:
    def __init__(self, server: ControlServer, engine: KeyboardEngine) -> None:
        self._engine = engine
        server.register(NAMESPACE, self.handle, VERSION)

    async def handle(self, conn: Connection, message: Message) -> None:
        data = message.data
        try:
            match message.type:
                case "keyboard.key":
                    code, action = _str(data, "code"), data.get("action", "press")
                    if action not in ACTIONS:
                        raise ProtocolError("invalid_message", "invalid action")
                    self._engine.key(code, action)
                case "keyboard.combo":
                    codes = data.get("codes")
                    if not isinstance(codes, list) or not codes:
                        raise ProtocolError("invalid_message", "codes must be a list")
                    if not all(isinstance(c, str) for c in codes):
                        raise ProtocolError("invalid_message", "codes must be strings")
                    self._engine.combo(codes)
                case "keyboard.text":
                    text = _str(data, "text")
                    if len(text) > MAX_TEXT:
                        raise ProtocolError("invalid_message", "text is too long")
                    self._engine.text(text)
                case _:
                    raise ProtocolError("unknown_type", message.type)
        except ValueError as e:  # unknown key code, raised by the engine
            raise ProtocolError("invalid_message", str(e)) from e


def _str(data: dict[str, Any], key: str) -> str:
    value = data.get(key)
    if not isinstance(value, str):
        raise ProtocolError("invalid_message", f"{key} must be a string")
    return value
