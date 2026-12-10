"""Pairing by entering the code shown on the PC in the app, see docs/PROTOCOL.md (Pairing).

The code is the password of a CPace run. Both certificates are bound into it, so a device
in the middle can only guess the code once per attempt and cannot test codes offline.
"""

import asyncio
import base64
import binascii
import contextlib
import logging
import os
import secrets
import time
from collections import deque
from dataclasses import dataclass, field
from typing import Protocol

from cryptography import x509

from remote_control.net import cpace
from remote_control.net.framing import Message, ProtocolError
from remote_control.net.identity import fingerprint
from remote_control.net.server import Connection, ControlServer

log = logging.getLogger(__name__)

TIMEOUT = 60.0
MAX_FAILURES = 3
FAILURE_WINDOW = 10 * 60.0
LOCKOUT = 5 * 60.0
NONCE_SIZE = 16
TAG_SIZE = 64


class CodeDisplay(Protocol):
    """Shows the code on the PC while a pairing runs."""

    def show(self, name: str, code: str) -> None: ...

    def hide(self) -> None: ...


def new_code() -> str:
    return f"{secrets.randbelow(1_000_000):06d}"


def channel_id(fp_a: bytes, fp_h: bytes) -> bytes:
    """CPace CI: protocol label, then the initiator (app) and responder (host) fp."""
    return cpace.lv_cat(b"rc-pair-v2", fp_a, fp_h)


class Cancelled(Exception):
    def __init__(self, reason: str, notify: bool = True) -> None:
        super().__init__(reason)
        self.reason = reason
        self.notify = notify  # False if the app cancelled or left, so it needs no pair.cancel


@dataclass
class _Attempt:
    conn: Connection
    name: str
    cert: bytes
    responder: cpace.Responder
    share: asyncio.Future[bytes] = field(default_factory=asyncio.Future)
    tag: asyncio.Future[bytes] = field(default_factory=asyncio.Future)
    task: asyncio.Task[None] | None = None

    def cancel(self, reason: str) -> None:
        """Called when the app cancels or the connection closes."""
        if self.task is not None and self.task.done():
            return
        for future in (self.share, self.tag):
            if not future.done():
                future.set_exception(Cancelled(reason, notify=False))


class Pairing:
    """Handles the `pair` namespace. Runs one attempt at a time."""

    def __init__(self, server: ControlServer, display: CodeDisplay) -> None:
        self._server = server
        self._display = display
        self._attempt: _Attempt | None = None
        self._failures: deque[float] = deque()
        self._locked_until = 0.0
        server.register("pair", self.handle)

    async def handle(self, conn: Connection, message: Message) -> None:
        match message.type:
            case "pair.start":
                await self._start(conn, message)
            case "pair.share":
                attempt = self._current(conn)
                share = _bytes(message, "share", cpace.SHARE_SIZE)
                if attempt.share.done():
                    raise ProtocolError("invalid_message", "share already sent")
                attempt.share.set_result(share)
            case "pair.confirm":
                attempt = self._current(conn)
                tag = _bytes(message, "confirm", TAG_SIZE)
                if attempt.share.done() and not attempt.tag.done():
                    attempt.tag.set_result(tag)
            case "pair.cancel":
                attempt = self._attempt
                if attempt and attempt.conn is conn:
                    reason = message.data.get("reason")
                    attempt.cancel(reason if isinstance(reason, str) else "rejected")
                    if attempt.task is not None:
                        # Finish first, so a pair.start right after it is not busy
                        await asyncio.wait((attempt.task,))
            case "pair.remove":
                if conn.paired and conn.peer_fp:
                    await self._server.revoke(conn.peer_fp)
            case _:
                if message.id is not None:
                    raise ProtocolError("unknown_type", message.type)

    async def _start(self, conn: Connection, message: Message) -> None:
        if conn.paired:
            raise ProtocolError("invalid_message", "already paired")
        now = time.monotonic()
        if now < self._locked_until:
            raise ProtocolError("pairing_rate_limited", "too many failed attempts")
        if self._attempt is not None:
            raise ProtocolError("pairing_busy", "another pairing is in progress")
        name = message.data.get("name")
        if not isinstance(name, str) or not name.strip():
            raise ProtocolError("invalid_message", "name is missing")
        cert = _bytes(message, "cert")
        try:
            x509.load_der_x509_certificate(cert)
        except ValueError as e:
            raise ProtocolError("invalid_message", "cert is not a DER certificate") from e
        na = _bytes(message, "nonce", NONCE_SIZE)

        nh, code = os.urandom(NONCE_SIZE), new_code()
        ci = channel_id(fingerprint(cert), self._server.identity.fp)
        responder = cpace.Responder(code.encode(), ci, na + nh)
        attempt = _Attempt(conn, name.strip()[:64], cert, responder)
        self._attempt = attempt
        await conn.reply(message, "pair.started", {"nonce": _b64(nh)})
        conn.on_close.append(lambda: attempt.cancel("closed"))
        self._display.show(attempt.name, code)
        attempt.task = asyncio.create_task(self._run(attempt))

    async def _run(self, attempt: _Attempt) -> None:
        conn = attempt.conn
        try:
            async with asyncio.timeout(TIMEOUT):
                share = await attempt.share
                tag = attempt.responder.respond(share)
                await conn.send(
                    Message(
                        "pair.share",
                        {"share": _b64(attempt.responder.share), "confirm": _b64(tag)},
                    )
                )
                if not attempt.responder.verify(await attempt.tag):
                    raise Cancelled("wrong_code")
        except TimeoutError:
            await self._fail(attempt, "timeout")
        except cpace.CPaceError:
            await self._fail(attempt, "wrong_code")
        except Cancelled as e:
            await self._fail(attempt, e.reason, e.notify)
        except Exception:
            log.exception("pairing failed")
            await self._fail(attempt, "rejected")
        else:
            self._server.pin(conn, attempt.cert, attempt.name)
            log.info("paired with %s", attempt.name)
            with contextlib.suppress(OSError):
                await conn.send(Message("pair.done"))
        finally:
            self._display.hide()
            for future in (attempt.share, attempt.tag):
                if not future.done():
                    future.cancel()
                elif not future.cancelled():
                    future.exception()  # mark as retrieved
            self._attempt = None

    async def _fail(self, attempt: _Attempt, reason: str, notify: bool = True) -> None:
        log.info("pairing with %s failed: %s", attempt.name, reason)
        now = time.monotonic()
        self._failures.append(now)
        while self._failures and now - self._failures[0] > FAILURE_WINDOW:
            self._failures.popleft()
        if len(self._failures) >= MAX_FAILURES:
            self._failures.clear()
            self._locked_until = now + LOCKOUT
        if notify:
            with contextlib.suppress(OSError):
                await attempt.conn.send(Message("pair.cancel", {"reason": reason}))

    def _current(self, conn: Connection) -> _Attempt:
        if self._attempt is None or self._attempt.conn is not conn:
            raise ProtocolError("pairing_failed", "no pairing in progress")
        return self._attempt


def _b64(data: bytes) -> str:
    return base64.b64encode(data).decode()


def _bytes(message: Message, key: str, size: int | None = None) -> bytes:
    value = message.data.get(key)
    try:
        data = base64.b64decode(value, validate=True) if isinstance(value, str) else None
    except binascii.Error:
        data = None
    if data is None or (size is not None and len(data) != size):
        raise ProtocolError("invalid_message", f"{key} is missing or malformed")
    return data
