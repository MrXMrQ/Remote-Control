"""Tray icon with status and menu (pystray). `run` blocks the main thread.

Menu callbacks run on the tray thread and must return quickly: they only hand work to the
event loop. `update` may be called from any thread.
"""

import logging
import os
from collections.abc import Callable, Sequence
from pathlib import Path

import pystray

from remote_control.core.settings import Setting
from remote_control.core.status import Device, HostStatus
from remote_control.tray.images import status_icon

log = logging.getLogger(__name__)

APP_NAME = "Remote Control"


class Tray:
    def __init__(
        self,
        status: HostStatus,
        *,
        remove_device: Callable[[bytes], None],
        quit: Callable[[], None],
        open_window: Callable[[], None] | None = None,
        settings: Sequence[Setting] = (),
        log_dir: Path | None = None,
    ) -> None:
        self._status = status
        self._remove_device = remove_device
        self._quit = quit
        self._open_window = open_window
        self._settings = settings
        self._log_dir = log_dir
        self._icon = pystray.Icon(
            "RemoteControl",
            status_icon(False),
            tooltip(status),
            menu=pystray.Menu(self._items),
        )

    def run(self, on_ready: Callable[[], None] | None = None) -> None:
        """Blocks until `stop`. `on_ready` runs once the icon is shown."""

        def setup(icon: pystray.Icon) -> None:
            icon.visible = True
            if on_ready is not None:
                on_ready()

        self._icon.run(setup)

    def stop(self) -> None:
        self._icon.stop()

    def notify(self, title: str, text: str) -> None:
        self._icon.notify(text, title)

    def update(self, status: HostStatus) -> None:
        old, self._status = self._status, status
        if bool(old.connected) != bool(status.connected):
            self._icon.icon = status_icon(bool(status.connected))
        self._icon.title = tooltip(status)
        self._icon.update_menu()

    def _items(self) -> list[pystray.MenuItem]:
        status = self._status
        opener = []
        if self._open_window is not None:
            # Default item: a left click on the icon runs it
            opener = [pystray.MenuItem("Open Remote Control", self._on_open, default=True)]
        return [
            *opener,
            pystray.MenuItem(f"{status.host_name} · {status.summary()}", None, enabled=False),
            pystray.Menu.SEPARATOR,
            pystray.MenuItem("Paired devices", pystray.Menu(*self._device_items(status.devices))),
            pystray.MenuItem("Settings", pystray.Menu(*self._setting_items())),
            pystray.Menu.SEPARATOR,
            pystray.MenuItem("Quit", self._on_quit),
        ]

    def _device_items(self, devices: tuple[Device, ...]) -> list[pystray.MenuItem]:
        if not devices:
            return [pystray.MenuItem("No paired devices", None, enabled=False)]
        return [
            pystray.MenuItem(
                f"{device.name} (connected)" if device.connected else device.name,
                pystray.Menu(pystray.MenuItem("Remove", self._remover(device))),
            )
            for device in devices
        ]

    def _setting_items(self) -> list[pystray.MenuItem]:
        items = [
            pystray.MenuItem(setting.label, self._toggler(setting), checked=_checked(setting))
            for setting in self._settings
        ]
        if self._log_dir is not None:
            items.append(pystray.MenuItem("Open log folder", self._open_logs))
        return items or [pystray.MenuItem("No settings", None, enabled=False)]

    def _remover(self, device: Device) -> Callable[[], None]:
        def remove() -> None:
            log.info("removing %s from the tray", device.name)
            self._remove_device(device.fp)

        return remove

    def _toggler(self, setting: Setting) -> Callable[[], None]:
        def toggle() -> None:
            try:
                setting.set(not setting.get())
            except OSError:
                log.exception("could not change %s", setting.label)
            self._icon.update_menu()

        return toggle

    def _open_logs(self) -> None:
        if self._log_dir is not None:
            os.startfile(self._log_dir)  # type: ignore[attr-defined]  # Windows only

    def refresh(self) -> None:
        """Rebuilds the menu, e.g. after a setting changed elsewhere."""
        self._icon.update_menu()

    def _on_open(self) -> None:
        if self._open_window is not None:
            self._open_window()

    def _on_quit(self) -> None:
        self._quit()
        self._icon.stop()


def _checked(setting: Setting) -> Callable[[pystray.MenuItem], bool]:
    return lambda _item: setting.get()


def tooltip(status: HostStatus) -> str:
    # Windows cuts tray tooltips at 127 characters
    return f"{APP_NAME}: {status.summary()}"[:127]
