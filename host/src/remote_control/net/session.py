"""Sessions: hand out the UDP key and tie the input engine to a control connection."""

import asyncio
import base64
import contextlib
import logging
import os
import secrets
from typing import Protocol

from remote_control.net.framing import Message, ProtocolError
from remote_control.net.server import Connection, ControlServer

log = logging.getLogger(__name__)


class SessionEngine(Protocol):
    """The part of `rc_input.Engine` that sessions use."""

    @property
    def port(self) -> int: ...
    def set_session(self, session_id: int, key: bytes) -> None: ...
    def end_session(self) -> None: ...
    def stats(self) -> dict[str, int]: ...


class Sessions:
    """Handles the `session` namespace.

    The engine holds one session for now; a new session replaces the previous one.
    Several phones at once come with the multi phone input work.
    """

    def __init__(self, server: ControlServer, engine: SessionEngine) -> None:
        self._engine = engine
        self._owner: Connection | None = None
        self._rate: asyncio.Task[None] | None = None
        server.register("session", self.handle)

    async def handle(self, conn: Connection, message: Message) -> None:
        if message.type not in ("session.start", "session.rekey"):
            raise ProtocolError("unknown_type", message.type)
        session_id = secrets.randbelow(2**32 - 1) + 1
        key = os.urandom(32)
        self._engine.set_session(session_id, key)
        if self._owner is not conn:
            conn.on_close.append(lambda: self._end(conn))
            if self._rate:
                self._rate.cancel()
            self._rate = asyncio.create_task(self._measure_rate())
        self._owner = conn
        await conn.reply(
            message,
            "session.started",
            {
                "session_id": session_id,
                "key": base64.b64encode(key).decode(),
                "udp_port": self._engine.port,
            },
        )

    def _end(self, conn: Connection) -> None:
        if self._owner is conn:
            self._owner = None
            self._engine.end_session()
            if self._rate:
                self._rate.cancel()
                self._rate = None

    async def _measure_rate(self) -> None:
        """Logs the highest motion packet rate of a session, e.g. to check the touch rate."""
        peak = total = 0
        last = self._engine.stats().get("applied", 0)
        with contextlib.suppress(asyncio.CancelledError):
            while True:
                await asyncio.sleep(1)
                now = self._engine.stats().get("applied", 0)
                peak, total, last = max(peak, now - last), total + now - last, now
        log.info("Session ended: %d motion packets, at most %d/s", total, peak)
