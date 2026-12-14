"""Desktop side of the host: tray icon and window around `app.Host`.

Threads: the tray owns the main thread, the host runs its event loop in the "host" thread,
the window is a child process (see `window`).
"""

import asyncio
import logging
import os
import socket
import sys
import threading
import time
from pathlib import Path
from typing import Any

from remote_control import __version__
from remote_control.app import Host, alert
from remote_control.core.settings import Setting
from remote_control.core.status import HostStatus
from remote_control.net.pairing import TIMEOUT as PAIRING_TIMEOUT
from remote_control.tray.icon import Tray
from remote_control.window.process import WindowProcess

log = logging.getLogger(__name__)


def run_desktop(directory: Path, log_dir: Path, port: int) -> int:
    settings: list[Setting] = []
    if sys.platform == "win32":
        from remote_control.platform.win32 import autostart, ui

        ui.enable_dpi_awareness()
        autostart.refresh()
        settings.append(
            Setting(
                "autostart",
                "Start with Windows",
                "Runs in the tray after sign-in, without a window",
                autostart.is_enabled,
                autostart.set_enabled,
            )
        )
    desktop = Desktop(directory, log_dir, port, settings)
    return desktop.run()


class Desktop:
    def __init__(self, directory: Path, log_dir: Path, port: int, settings: list[Setting]) -> None:
        self._log_dir = log_dir
        self._port = port
        self._settings = {s.key: s for s in settings}
        self._status = HostStatus(socket.gethostname())
        self.window = WindowProcess(self._on_window_message, log_file=log_dir / "window.log")
        self.tray = Tray(
            self._status,
            remove_device=lambda fp: self.host.remove_device(fp),
            quit=lambda: self.host.stop(),
            open_window=self.window.open,
            settings=[_observed(s, self._settings_changed) for s in settings],
            log_dir=log_dir,
        )
        self.host = Host(directory, port, self, on_status=self._on_status)

    def run(self) -> int:
        def run_host() -> None:
            try:
                asyncio.run(self.host.run())
            finally:
                self.tray.stop()  # the tray ends with the host, also after a crash

        if sys.platform == "win32":
            from remote_control.platform.win32 import ui

            ui.on_console_stop(self.host.stop)  # Ctrl+C when started from a terminal

        thread = threading.Thread(target=run_host, name="host")
        self.tray.run(on_ready=thread.start)  # start the host once the tray can be stopped
        self.host.stop()
        self.window.close()
        if thread.ident is not None:  # started
            thread.join()
        if self.host.error is not None:
            alert(f"Remote Control stopped: {self.host.error}\n\nDetails: {self._log_dir}")
            return 1
        return 0

    # net.pairing.CodeDisplay, called on the event loop thread

    def show(self, name: str, code: str) -> None:
        expires_at = int((time.time() + PAIRING_TIMEOUT) * 1000)
        self.window.send(
            {
                "type": "pairing",
                "active": True,
                "name": name,
                "code": code,
                "expires_at": expires_at,
                "timeout": PAIRING_TIMEOUT,
            }
        )
        try:
            self.window.open()  # shows the code; brings an open window to the front
        except OSError:
            log.exception("could not open the window")
            self.tray.notify(f"Pair with {name}", f"Enter {code[:3]} {code[3:]} on the phone")

    def hide(self) -> None:
        self.window.send({"type": "pairing", "active": False})

    # Status and settings

    def _on_status(self, status: HostStatus) -> None:
        self._status = status
        self.tray.update(status)
        self._send_status()

    def _settings_changed(self) -> None:
        self.tray.refresh()
        self._send_status()

    def _send_status(self) -> None:
        status = self._status
        self.window.send(
            {
                "type": "status",
                "host": status.host_name,
                "summary": status.summary(),
                "version": __version__,
                "port": self._port,
                "devices": [
                    {
                        "id": d.fp.hex(),
                        "name": d.name,
                        "connected": d.connected,
                        "paired_at": d.paired_at,
                        "address": d.address,
                    }
                    for d in status.devices
                ],
                "settings": [
                    {"key": s.key, "label": s.label, "hint": s.hint, "value": _safe_get(s)}
                    for s in self._settings.values()
                ],
            }
        )

    def _on_window_message(self, message: dict[str, Any]) -> None:
        """Runs on the window reader thread. Everything from the window is checked here."""
        match message.get("type"):
            case "remove_device":
                device_id = message.get("id")
                known = {d.fp.hex(): d.fp for d in self._status.devices}
                if isinstance(device_id, str) and device_id in known:
                    self.host.remove_device(known[device_id])
            case "set_setting":
                setting = self._settings.get(str(message.get("key")))
                value = message.get("value")
                if setting is not None and isinstance(value, bool):
                    try:
                        setting.set(value)
                    except OSError:
                        log.exception("could not change %s", setting.key)
                    self._settings_changed()
            case "open_logs":
                if sys.platform == "win32":
                    os.startfile(self._log_dir)  # type: ignore[attr-defined]


def _observed(setting: Setting, changed: Any) -> Setting:
    """Same setting, but `changed()` runs after each change, e.g. from the tray menu."""

    def set_and_notify(value: bool) -> None:
        setting.set(value)
        changed()

    return Setting(setting.key, setting.label, setting.hint, setting.get, set_and_notify)


def _safe_get(setting: Setting) -> bool:
    try:
        return setting.get()
    except OSError:
        return False
