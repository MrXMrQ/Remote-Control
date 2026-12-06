"""Namespace `pointer`: buttons and pointer settings, see docs/PROTOCOL.md (Pointer)."""

import json
import logging
from dataclasses import asdict, dataclass, fields
from pathlib import Path
from typing import Any, Protocol

from remote_control.net.framing import Message, ProtocolError
from remote_control.net.server import Connection, ControlServer

log = logging.getLogger(__name__)

SETTINGS_FILE = "pointer.json"
BUTTONS = ("left", "right", "middle")
ACTIONS = ("down", "up", "click")


class PointerEngine(Protocol):
    def button(self, button: str, action: str, after: int = 0) -> None: ...
    def configure(
        self, sensitivity: float, acceleration: float, scroll_speed: float, natural_scroll: bool
    ) -> None: ...


@dataclass
class PointerSettings:
    sensitivity: float = 1.0
    acceleration: float = 1.0
    scroll_speed: float = 1.0
    natural_scroll: bool = True
    jitter_buffer_ms: int = 0


# Allowed range per numeric field, as in the protocol.
RANGES: dict[str, tuple[float, float]] = {
    "sensitivity": (0.1, 5.0),
    "acceleration": (0.0, 3.0),
    "scroll_speed": (0.1, 5.0),
    "jitter_buffer_ms": (0, 16),
}


def validate(changes: dict[str, Any]) -> dict[str, Any]:
    """Checks changed fields. Raises `ProtocolError` and changes nothing on any bad field."""
    types = {f.name: f.type for f in fields(PointerSettings)}
    for name, value in changes.items():
        expected = types.get(name)
        if expected is None:
            raise ProtocolError("invalid_message", f"unknown setting {name}")
        if expected is bool:
            ok = isinstance(value, bool)
        elif expected is int:
            ok = isinstance(value, int) and not isinstance(value, bool)
        else:
            ok = isinstance(value, int | float) and not isinstance(value, bool)
        if ok and name in RANGES:
            low, high = RANGES[name]
            ok = low <= value <= high
        if not ok:
            raise ProtocolError("invalid_message", f"invalid value for {name}")
    return {name: float(v) if types[name] is float else v for name, v in changes.items()}


class Pointer:
    """Handles the `pointer` namespace. Settings live on the host and survive restarts.

    `jitter_buffer_ms` is stored and announced already; the engine applies it once the
    jitter buffer exists.
    """

    def __init__(self, server: ControlServer, engine: PointerEngine, settings_path: Path) -> None:
        self._server = server
        self._engine = engine
        self._path = settings_path
        self.settings = self._load()
        self._apply()
        server.register("pointer", self.handle)

    async def handle(self, conn: Connection, message: Message) -> None:
        match message.type:
            case "pointer.button":
                self._button(message.data)
            case "pointer.get_settings":
                await conn.reply(message, "pointer.settings", asdict(self.settings))
            case "pointer.set_settings":
                await self.update(validate(message.data), reply_to=(conn, message))
            case _:
                raise ProtocolError("unknown_type", message.type)

    async def update(
        self, changes: dict[str, Any], reply_to: tuple[Connection, Message] | None = None
    ) -> None:
        """Changes settings and sends them to every paired device, e.g. from the tray."""
        for name, value in changes.items():
            setattr(self.settings, name, value)
        self._apply()
        self._save()
        data = asdict(self.settings)
        for conn in self._server.paired():
            if reply_to and conn is reply_to[0]:
                await conn.reply(reply_to[1], "pointer.settings", data)
            else:
                await conn.send(Message("pointer.settings", data))

    def _button(self, data: dict[str, Any]) -> None:
        button, action, after = data.get("button"), data.get("action"), data.get("after", 0)
        if button not in BUTTONS or action not in ACTIONS:
            raise ProtocolError("invalid_message", "invalid button or action")
        if not isinstance(after, int) or isinstance(after, bool) or not 0 <= after < 2**32:
            raise ProtocolError("invalid_message", "invalid after")
        self._engine.button(button, action, after)

    def _apply(self) -> None:
        s = self.settings
        self._engine.configure(s.sensitivity, s.acceleration, s.scroll_speed, s.natural_scroll)

    def _load(self) -> PointerSettings:
        try:
            stored = json.loads(self._path.read_text("utf-8"))
            return PointerSettings(**validate(stored))
        except FileNotFoundError:
            return PointerSettings()
        except (ValueError, TypeError, ProtocolError):
            log.warning("ignoring invalid %s", self._path.name)
            return PointerSettings()

    def _save(self) -> None:
        tmp = self._path.with_suffix(".tmp")
        tmp.write_text(json.dumps(asdict(self.settings), indent=2), "utf-8")
        tmp.replace(self._path)
