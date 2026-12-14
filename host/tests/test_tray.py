import os

os.environ.setdefault("PYSTRAY_BACKEND", "dummy")  # no real tray in tests

import pystray

from remote_control.core.settings import Setting
from remote_control.core.status import Device, HostStatus
from remote_control.tray.icon import Tray, tooltip


def _texts(menu: pystray.Menu) -> list[str]:
    return [item.text for item in menu.items]


def _find(menu: pystray.Menu, text: str) -> pystray.MenuItem:
    return next(item for item in menu.items if item.text.startswith(text))


def test_menu_follows_status() -> None:
    removed: list[bytes] = []
    quit_calls: list[bool] = []
    enabled = [False]

    def set_enabled(value: bool) -> None:
        enabled[0] = value

    tray = Tray(
        HostStatus("PC"),
        remove_device=removed.append,
        quit=lambda: quit_calls.append(True),
        settings=[Setting("autostart", "Start with Windows", "", lambda: enabled[0], set_enabled)],
    )
    tray._icon._update_menu = lambda: None  # the dummy backend has no native menu
    menu = tray._icon.menu
    assert _texts(menu)[0] == "PC · Waiting for phone"
    assert _texts(_find(menu, "Paired devices").submenu) == ["No paired devices"]

    tray.update(HostStatus("PC", (Device(b"fp", "Pixel", connected=True),)))
    assert tray._icon.title == "Remote Control: Connected to Pixel"
    device = _find(menu, "Paired devices").submenu.items[0]
    assert device.text == "Pixel (connected)"
    device.submenu.items[0](tray._icon)  # Remove
    assert removed == [b"fp"]

    autostart = _find(menu, "Settings").submenu.items[0]
    assert not autostart.checked
    autostart(tray._icon)
    assert enabled == [True]
    assert autostart.checked

    _find(menu, "Quit")(tray._icon)
    assert quit_calls == [True]


def test_tooltip_fits_windows_limit() -> None:
    devices = tuple(Device(bytes([i]), "x" * 40, connected=True) for i in range(5))
    assert len(tooltip(HostStatus("PC", devices))) <= 127
