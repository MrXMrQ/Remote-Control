"""Module `keyboard`: keys, shortcuts and text, see docs/PROTOCOL.md (Keyboard)."""

import asyncio
import contextlib
import logging
import ssl
from collections.abc import Callable
from typing import Any, Protocol

from remote_control.net.framing import Message, ProtocolError
from remote_control.net.server import Connection, ControlServer

log = logging.getLogger(__name__)

NAMESPACE = "keyboard"
VERSION = 1
ACTIONS = ("down", "up", "press")
MAX_TEXT = 4096


class KeyboardEngine(Protocol):
    def key(self, code: str, action: str) -> None: ...
    def combo(self, codes: list[str]) -> None: ...
    def text(self, text: str) -> None: ...


class FocusWatcher(Protocol):
    def stop(self) -> None: ...


# Starts watching; the callback gets `editable` on another thread. `rc_input.FocusWatcher`.
WatchFocus = Callable[[Callable[[bool], None]], FocusWatcher]


class Keyboard:
    def __init__(
        self,
        server: ControlServer,
        engine: KeyboardEngine,
        watch_focus: WatchFocus | None = None,
    ) -> None:
        self._engine = engine
        self._watch_focus = watch_focus
        self._watcher: FocusWatcher | None = None
        self._watchers: set[Connection] = set()
        self._editable: bool | None = None
        self._tasks: set[asyncio.Task[None]] = set()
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
                case "keyboard.watch":
                    focus = data.get("focus")
                    if not isinstance(focus, bool):
                        raise ProtocolError("invalid_message", "focus must be a boolean")
                    if focus:
                        await self._watch(conn)
                    else:
                        self._unwatch(conn)
                case _:
                    raise ProtocolError("unknown_type", message.type)
        except ValueError as e:  # unknown key code, raised by the engine
            raise ProtocolError("invalid_message", str(e)) from e

    # Focus: the host only watches while an app asks for it, see docs/PROTOCOL.md (Keyboard).

    async def _watch(self, conn: Connection) -> None:
        if conn in self._watchers:
            return
        self._watchers.add(conn)
        conn.on_close.append(lambda: self._unwatch(conn))
        if self._watcher is None and self._watch_focus is not None:
            loop = asyncio.get_running_loop()
            log.info("Watching the keyboard focus for %s", conn.name)
            try:
                self._watcher = self._watch_focus(
                    lambda editable: loop.call_soon_threadsafe(self._focus_changed, editable)
                )
            except OSError:
                log.exception("Cannot watch the keyboard focus")
        elif self._editable is not None:
            await _send_focus(conn, self._editable)

    def _unwatch(self, conn: Connection) -> None:
        self._watchers.discard(conn)
        if not self._watchers and self._watcher is not None:
            self._watcher.stop()
            self._watcher = None
            self._editable = None

    def _focus_changed(self, editable: bool) -> None:
        if self._watcher is None:
            return
        self._editable = editable
        log.debug("Keyboard focus: %s", "text field" if editable else "no text field")
        for conn in self._watchers:
            task = asyncio.create_task(_send_focus(conn, editable))
            self._tasks.add(task)
            task.add_done_callback(self._tasks.discard)


async def _send_focus(conn: Connection, editable: bool) -> None:
    with contextlib.suppress(OSError, ssl.SSLError):
        await conn.send(Message("keyboard.focus", {"editable": editable}))


def _str(data: dict[str, Any], key: str) -> str:
    value = data.get(key)
    if not isinstance(value, str):
        raise ProtocolError("invalid_message", f"{key} must be a string")
    return value
