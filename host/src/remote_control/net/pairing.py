"""Pairing by comparing a 6 digit code on both screens, see docs/PROTOCOL.md (Pairing)."""

import asyncio
import base64
import binascii
import contextlib
import hashlib
import logging
import os
import time
from collections import deque
from collections.abc import Awaitable, Callable
from dataclasses import dataclass, field

from cryptography import x509

from remote_control.net.framing import Message, ProtocolError
from remote_control.net.identity import fingerprint
from remote_control.net.server import Connection, ControlServer

log = logging.getLogger(__name__)

TIMEOUT = 60.0
MAX_FAILURES = 3
FAILURE_WINDOW = 10 * 60.0
LOCKOUT = 5 * 60.0
NONCE_SIZE = 32

# Shows the code and device name to the user; returns True if the user confirmed.
AskUser = Callable[[str, str], Awaitable[bool]]


def commitment(fp_h: bytes, fp_a: bytes, nh: bytes) -> bytes:
    return hashlib.sha256(b"rc-pair-commit-v1" + fp_h + fp_a + nh).digest()


def pairing_code(fp_h: bytes, fp_a: bytes, nh: bytes, na: bytes) -> str:
    digest = hashlib.sha256(b"rc-pair-code-v1" + fp_h + fp_a + nh + na).digest()
    return f"{int.from_bytes(digest[:4], 'big') % 1_000_000:06d}"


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
    nh: bytes
    nonce: asyncio.Future[bytes] = field(default_factory=asyncio.Future)
    app_confirmed: asyncio.Future[None] = field(default_factory=asyncio.Future)
    task: asyncio.Task[None] | None = None

    def cancel(self, reason: str) -> None:
        """Called when the app cancels or the connection closes."""
        if self.task is not None and self.task.done():
            return
        for future in (self.nonce, self.app_confirmed):
            if not future.done():
                future.set_exception(Cancelled(reason, notify=False))


class Pairing:
    """Handles the `pair` namespace. Runs one attempt at a time."""

    def __init__(self, server: ControlServer, ask_user: AskUser) -> None:
        self._server = server
        self._ask_user = ask_user
        self._attempt: _Attempt | None = None
        self._failures: deque[float] = deque()
        self._locked_until = 0.0
        server.register("pair", self.handle)

    async def handle(self, conn: Connection, message: Message) -> None:
        match message.type:
            case "pair.start":
                await self._start(conn, message)
            case "pair.nonce":
                attempt = self._current(conn)
                nonce = _bytes(message, "nonce", NONCE_SIZE)
                if attempt.nonce.done():
                    raise ProtocolError("invalid_message", "nonce already sent")
                attempt.nonce.set_result(nonce)
            case "pair.confirm":
                attempt = self._current(conn)
                if attempt.nonce.done() and not attempt.app_confirmed.done():
                    attempt.app_confirmed.set_result(None)
            case "pair.cancel":
                if self._attempt and self._attempt.conn is conn:
                    reason = message.data.get("reason")
                    self._attempt.cancel(reason if isinstance(reason, str) else "rejected")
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

        attempt = _Attempt(conn, name.strip()[:64], cert, os.urandom(NONCE_SIZE))
        self._attempt = attempt
        fp_h, fp_a = self._server.identity.fp, fingerprint(cert)
        await conn.reply(
            message, "pair.commit", {"commit": _b64(commitment(fp_h, fp_a, attempt.nh))}
        )
        conn.on_close.append(lambda: attempt.cancel("closed"))
        attempt.task = asyncio.create_task(self._run(attempt))

    async def _run(self, attempt: _Attempt) -> None:
        conn = attempt.conn
        user: asyncio.Task[None] | None = None
        try:
            async with asyncio.timeout(TIMEOUT):
                na = await attempt.nonce
                await conn.send(Message("pair.reveal", {"nonce": _b64(attempt.nh)}))
                code = pairing_code(
                    self._server.identity.fp, fingerprint(attempt.cert), attempt.nh, na
                )
                user = asyncio.create_task(self._confirm_on_host(attempt.name, code))
                await asyncio.wait(
                    (user, attempt.app_confirmed), return_when=asyncio.FIRST_EXCEPTION
                )
                for step in (attempt.app_confirmed, user):
                    if step.done() and (error := step.exception()) is not None:
                        raise error
        except TimeoutError:
            await self._fail(attempt, "timeout")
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
            if user is not None and not user.done():
                user.cancel()
            for future in (attempt.nonce, attempt.app_confirmed):
                if not future.done():
                    future.cancel()
                elif not future.cancelled():
                    future.exception()  # mark as retrieved
            self._attempt = None

    async def _confirm_on_host(self, name: str, code: str) -> None:
        if not await self._ask_user(name, code):
            raise Cancelled("rejected")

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
