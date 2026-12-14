"""TLS control server: connections, hello and welcome, keepalive, dispatch to handlers.

Handlers are registered per namespace (`pair`, `session`, module names). A handler runs on the
connection's read loop, so it must return quickly; long waits (e.g. user confirmation) belong
in a task.
"""

import asyncio
import contextlib
import logging
import socket
import ssl
import time
from collections.abc import Awaitable, Callable
from typing import Any

from remote_control import __version__
from remote_control.net import tls
from remote_control.net.framing import MAX_CONTROL_FRAME, Message, ProtocolError, read_message
from remote_control.net.identity import Identity, fingerprint
from remote_control.net.pins import Pin, PinStore

log = logging.getLogger(__name__)

PROTOCOL_VERSION = 1
DEFAULT_PORT = 47820
PING_AFTER = 5.0
RECEIVE_TIMEOUT = 15.0
HANDSHAKE_TIMEOUT = 10.0
UNPAIRED_NAMESPACES = frozenset({"core", "pair"})

Handler = Callable[["Connection", Message], Awaitable[None]]


class Connection:
    """One control connection from an app."""

    def __init__(
        self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter, peer_cert: bytes | None
    ) -> None:
        self.reader = reader
        self.writer = writer
        self.peer_cert = peer_cert
        self.peer_fp = fingerprint(peer_cert) if peer_cert else None
        self.paired = False
        self.device: dict[str, Any] = {}
        self.modules: dict[str, int] = {}
        self.closed = asyncio.Event()
        self.on_close: list[Callable[[], None]] = []
        self._last_sent = time.monotonic()
        self._next_id = 1
        peer = writer.get_extra_info("peername")
        self.address = f"{peer[0]}:{peer[1]}" if peer else "?"

    @property
    def name(self) -> str:
        return str(self.device.get("name", self.address))

    def next_id(self) -> int:
        self._next_id += 1
        return self._next_id - 1

    async def send(self, message: Message) -> None:
        if self.closed.is_set():
            return
        self.writer.write(message.encode())
        self._last_sent = time.monotonic()
        await self.writer.drain()

    async def reply(self, request: Message, type_: str, data: dict[str, Any] | None = None) -> None:
        await self.send(Message(type_, data or {}, re=request.id))

    async def error(self, code: str, message: str = "", re: int | None = None) -> None:
        await self.send(Message("core.error", {"code": code, "message": message}, re=re))

    async def close(self, reason: str | None = None) -> None:
        if self.closed.is_set():
            return
        with contextlib.suppress(OSError, ssl.SSLError):
            if reason:
                await self.send(Message("core.bye", {"reason": reason}))
        self.closed.set()
        for callback in self.on_close:
            try:
                callback()
            except Exception:
                log.exception("close callback failed")
        self.writer.close()
        with contextlib.suppress(OSError, ssl.SSLError):
            await self.writer.wait_closed()

    async def keepalive(self) -> None:
        with contextlib.suppress(OSError, ssl.SSLError):
            while not self.closed.is_set():
                idle = time.monotonic() - self._last_sent
                if idle >= PING_AFTER:
                    await self.send(Message("core.ping"))
                    idle = 0
                await asyncio.sleep(PING_AFTER - idle)


class ControlServer:
    def __init__(
        self,
        identity: Identity,
        pins: PinStore,
        *,
        host: str | None = None,
        port: int = DEFAULT_PORT,
        host_name: str | None = None,
    ) -> None:
        self.identity = identity
        self.pins = pins
        self.host_name = host_name or socket.gethostname()
        self.modules: dict[str, int] = {}
        self.on_change: list[Callable[[], None]] = []
        self._handlers: dict[str, Handler] = {}
        self._host = host
        self._port = port
        self._ctx = tls.server_context(identity, (pin.cert_der for pin in pins.all()))
        self._server: asyncio.Server | None = None
        self._connections: set[Connection] = set()
        self._by_device: dict[bytes, Connection] = {}
        self._tasks: set[asyncio.Task[None]] = set()

    def register(self, namespace: str, handler: Handler, version: int | None = None) -> None:
        """Routes messages of `namespace` to `handler`. `version` announces a module."""
        self._handlers[namespace] = handler
        if version is not None:
            self.modules[namespace] = version

    @property
    def port(self) -> int:
        assert self._server is not None
        return self._server.sockets[0].getsockname()[1]

    async def start(self) -> None:
        self._server = await asyncio.start_server(
            self._serve,
            self._host,
            self._port,
            ssl=self._ctx,
            ssl_handshake_timeout=HANDSHAKE_TIMEOUT,
        )

    async def stop(self) -> None:
        if self._server:
            self._server.close()
        await asyncio.gather(*(c.close("shutdown") for c in list(self._connections)))
        if self._server:
            await self._server.wait_closed()

    def paired(self) -> list[Connection]:
        """Open connections of paired devices, one per device."""
        return list(self._by_device.values())

    def pin(self, conn: Connection, cert_der: bytes, name: str) -> Pin:
        """Pins a device after pairing. The connection counts as paired from now on."""
        pin = self.pins.add(cert_der, name)
        tls.trust(self._ctx, cert_der)
        conn.peer_cert, conn.peer_fp = cert_der, pin.fp
        self._mark_paired(conn)
        return pin

    async def revoke(self, fp: bytes) -> None:
        """Deletes a pin and disconnects the device."""
        self.pins.remove(fp)
        conn = self._by_device.get(fp)
        if conn:
            await conn.close("revoked")
        self._changed()

    def _mark_paired(self, conn: Connection) -> None:
        assert conn.peer_fp is not None
        conn.paired = True
        old = self._by_device.get(conn.peer_fp)
        self._by_device[conn.peer_fp] = conn
        if old is not None and old is not conn:
            task = asyncio.create_task(old.close("replaced"))
            self._tasks.add(task)
            task.add_done_callback(self._tasks.discard)
        self._changed()

    def _changed(self) -> None:
        """Tells listeners that paired or connected devices changed."""
        for callback in self.on_change:
            try:
                callback()
            except Exception:
                log.exception("change callback failed")

    async def _serve(self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
        sock = writer.get_extra_info("socket")
        if sock is not None:
            sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        ssl_object = writer.get_extra_info("ssl_object")
        conn = Connection(reader, writer, ssl_object.getpeercert(binary_form=True))
        self._connections.add(conn)
        keepalive = asyncio.create_task(conn.keepalive())
        try:
            await self._hello(conn, await self._receive(conn))
            while not conn.closed.is_set():
                await self._dispatch(conn, await self._receive(conn))
        except ProtocolError as e:
            log.info("%s: %s", conn.name, e)
            with contextlib.suppress(OSError, ssl.SSLError):
                await conn.error(e.code, str(e))
        except (asyncio.IncompleteReadError, TimeoutError, OSError, ssl.SSLError):
            pass
        finally:
            keepalive.cancel()
            self._connections.discard(conn)
            if conn.peer_fp and self._by_device.get(conn.peer_fp) is conn:
                del self._by_device[conn.peer_fp]
                self._changed()
            await conn.close()
            log.info("%s disconnected", conn.name)

    async def _receive(self, conn: Connection) -> Message:
        async with asyncio.timeout(RECEIVE_TIMEOUT):
            return await read_message(conn.reader, MAX_CONTROL_FRAME)

    async def _hello(self, conn: Connection, hello: Message) -> None:
        if hello.type != "core.hello":
            raise ProtocolError("invalid_message", "first message must be core.hello")
        if hello.data.get("protocol") != PROTOCOL_VERSION:
            raise ProtocolError("version_unsupported", f"host speaks protocol {PROTOCOL_VERSION}")
        if hello.data.get("channel", "control") != "control":
            raise ProtocolError("invalid_message", "only the control channel is supported")
        device = hello.data.get("device")
        modules = hello.data.get("modules")
        conn.device = device if isinstance(device, dict) else {}
        conn.modules = modules if isinstance(modules, dict) else {}
        if conn.peer_fp is not None and self.pins.get(conn.peer_fp) is not None:
            self._mark_paired(conn)
        await conn.reply(
            hello,
            "core.welcome",
            {
                "protocol": PROTOCOL_VERSION,
                "paired": conn.paired,
                "host": {"name": self.host_name, "host_version": __version__},
                "modules": self.modules,
            },
        )
        log.info("%s connected (paired: %s)", conn.name, conn.paired)

    async def _dispatch(self, conn: Connection, message: Message) -> None:
        match message.type:
            case "core.ping":
                await conn.send(Message("core.pong"))
                return
            case "core.pong" | "core.error":
                return
            case "core.bye":
                await conn.close()
                return
        namespace = message.namespace
        if not conn.paired and namespace not in UNPAIRED_NAMESPACES:
            await conn.error("not_paired", message.type, message.id)
            return
        handler = self._handlers.get(namespace)
        if handler is None:
            if message.id is not None:
                await conn.error("unknown_type", message.type, message.id)
            return
        try:
            await handler(conn, message)
        except ProtocolError as e:
            await conn.error(e.code, str(e), message.id)
        except Exception:
            log.exception("handler for %s failed", message.type)
            await conn.error("internal", "", message.id)
