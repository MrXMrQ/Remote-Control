"""Startup and wiring of all host parts.

With the tray (default), the main thread runs the tray and the asyncio part runs in the
"host" thread. `--no-tray` runs only the asyncio part, with the pairing code in the console.
"""

import argparse
import asyncio
import contextlib
import logging
import socket
import sys
import threading
from collections.abc import Callable
from pathlib import Path

from remote_control import __version__, rc_input
from remote_control.core import logs
from remote_control.core.paths import data_dir
from remote_control.core.status import Device, HostStatus
from remote_control.input.pointer import SETTINGS_FILE, Pointer
from remote_control.modules.keyboard import Keyboard
from remote_control.net import identity
from remote_control.net.discovery import Announcer
from remote_control.net.pairing import CodeDisplay, Pairing
from remote_control.net.pins import PINS_FILE, PinStore
from remote_control.net.server import DEFAULT_PORT, ControlServer
from remote_control.net.session import Sessions

log = logging.getLogger(__name__)

APP_TITLE = "Remote Control"


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="remote-control")
    parser.add_argument("--port", type=int, default=DEFAULT_PORT, help="TCP and UDP port")
    parser.add_argument("--no-tray", action="store_true", help="console only, no tray icon")
    parser.add_argument("--check", action="store_true", help="load everything, then exit")
    args = parser.parse_args(argv)

    if args.check:
        logging.basicConfig(level=logging.INFO, format="%(levelname)s %(name)s: %(message)s")
        log.info("Remote Control host %s, native engine %s", __version__, rc_input.version())
        return 0

    if sys.platform == "win32":
        from remote_control.platform.win32 import instance

        if not instance.acquire():  # checked first, so only one process writes the log
            _alert("Remote Control is already running. Look for its icon in the tray.")
            return 1
    directory = data_dir()
    log_dir = logs.setup(directory)
    log.info("Remote Control host %s, native engine %s", __version__, rc_input.version())

    if args.no_tray:
        host = Host(directory, args.port, ConsoleCodeDisplay())
        with contextlib.suppress(KeyboardInterrupt):
            asyncio.run(host.run())
        return 0 if host.error is None else 1
    return run_with_tray(directory, log_dir, args.port)


def run_with_tray(directory: Path, log_dir: Path, port: int) -> int:
    from remote_control.tray.icon import Setting, Tray
    from remote_control.tray.pairing_window import PairingWindow

    settings: list[Setting] = []
    if sys.platform == "win32":
        from remote_control.platform.win32 import autostart, ui

        ui.enable_dpi_awareness()
        autostart.refresh()
        settings.append(Setting("Start with Windows", autostart.is_enabled, autostart.set_enabled))

    status = HostStatus(socket.gethostname())
    tray = Tray(
        status,
        remove_device=lambda fp: host.remove_device(fp),
        quit=lambda: host.stop(),
        settings=settings,
        log_dir=log_dir,
    )
    host = Host(directory, port, PairingWindow(fallback=tray.notify), on_status=tray.update)

    def run_host() -> None:
        try:
            asyncio.run(host.run())
        finally:
            tray.stop()  # the tray ends with the host, also after a crash

    if sys.platform == "win32":
        ui.on_console_stop(host.stop)  # Ctrl+C when started from a terminal

    thread = threading.Thread(target=run_host, name="host")
    tray.run(on_ready=thread.start)  # start the host once the tray can be stopped
    host.stop()
    if thread.ident is not None:  # started
        thread.join()
    if host.error is not None:
        _alert(f"Remote Control stopped: {host.error}\n\nDetails: {log_dir}")
        return 1
    return 0


class Host:
    """The asyncio part: server, pairing, sessions and modules.

    `stop` and `remove_device` may be called from any thread. `on_status` is called on the
    event loop thread whenever paired or connected devices change.
    """

    def __init__(
        self,
        directory: Path,
        port: int,
        display: CodeDisplay,
        on_status: Callable[[HostStatus], None] | None = None,
        *,
        dry_run: bool = False,
    ) -> None:
        self.error: BaseException | None = None
        self._directory = directory
        self._port = port
        self._display = display
        self._on_status = on_status
        self._dry_run = dry_run
        self._loop: asyncio.AbstractEventLoop | None = None
        self._stopping: asyncio.Event | None = None
        self._stop_requested = False
        self._server: ControlServer | None = None
        self._status: HostStatus | None = None

    async def run(self, ready: Callable[[], None] | None = None) -> None:
        """Serves until `stop`. Errors are logged and kept in `error`."""
        self._loop = asyncio.get_running_loop()
        self._stopping = asyncio.Event()
        if self._stop_requested:
            return
        try:
            await self._serve(ready)
        except Exception as e:
            log.exception("host failed")
            self.error = e

    async def _serve(self, ready: Callable[[], None] | None) -> None:
        assert self._stopping is not None
        host_identity = identity.load_or_create(self._directory)
        pins = PinStore(self._directory / PINS_FILE)
        engine = rc_input.Engine(port=self._port, dry_run=self._dry_run)
        try:
            server = ControlServer(host_identity, pins, port=self._port)
            self._server = server
            Pairing(server, self._display)
            Sessions(server, engine)
            Pointer(server, engine, self._directory / SETTINGS_FILE)
            Keyboard(server, engine, None if self._dry_run else rc_input.FocusWatcher)
            server.on_change.append(self._publish)
            await server.start()
            log.info(
                "Listening on port %d, host fingerprint %s", server.port, host_identity.fp.hex()
            )
            announcer = Announcer(host_identity.fp, server.port, engine.port)
            await announcer.start()
            self._publish()
            if ready is not None:
                ready()
            try:
                await self._stopping.wait()
            finally:
                await announcer.stop()
                await server.stop()
        finally:
            engine.stop()

    def stop(self) -> None:
        self._stop_requested = True
        if self._loop is not None and self._stopping is not None:
            with contextlib.suppress(RuntimeError):  # loop already closed
                self._loop.call_soon_threadsafe(self._stopping.set)

    def remove_device(self, fp: bytes) -> None:
        if self._loop is not None and self._server is not None:
            asyncio.run_coroutine_threadsafe(self._server.revoke(fp), self._loop)

    def _publish(self) -> None:
        if self._server is None or self._on_status is None:
            return
        status = status_of(self._server)
        if status != self._status:
            self._status = status
            self._on_status(status)


def status_of(server: ControlServer) -> HostStatus:
    connected = {conn.peer_fp for conn in server.paired()}
    devices = tuple(Device(pin.fp, pin.name, pin.fp in connected) for pin in server.pins.all())
    return HostStatus(server.host_name, devices)


class ConsoleCodeDisplay:
    """Shows the pairing code in the console (`--no-tray`)."""

    def show(self, name: str, code: str) -> None:
        print(f"Pairing with {name}. Enter this code on the phone: {code[:3]} {code[3:]}")

    def hide(self) -> None:
        print("Pairing ended.")


def _alert(text: str) -> None:
    """Message box on Windows, since autostart has no console. Logged in any case."""
    log.warning(text)
    if sys.platform == "win32":
        from remote_control.platform.win32 import ui

        ui.message_box(APP_TITLE, text)
