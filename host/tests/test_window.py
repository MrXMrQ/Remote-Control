import os
import sys
import threading
from pathlib import Path
from typing import Any

os.environ.setdefault("PYSTRAY_BACKEND", "dummy")  # no real tray in tests

from remote_control.core.settings import Setting
from remote_control.core.status import Device, HostStatus
from remote_control.desktop import Desktop
from remote_control.window.process import WindowProcess

# Stands in for the window: answers each status with open_logs, echoes focus
FAKE_WINDOW = """
import json, sys
for line in sys.stdin:
    message = json.loads(line)
    if message["type"] == "status":
        print(json.dumps({"type": "open_logs", "seen": message["n"]}), flush=True)
    elif message["type"] == "focus":
        print("not json", flush=True)
        print(json.dumps({"type": "focused"}), flush=True)
"""


def test_window_process_exchanges_messages() -> None:
    received: list[dict[str, Any]] = []
    arrived = threading.Semaphore(0)

    def on_message(message: dict[str, Any]) -> None:
        received.append(message)
        arrived.release()

    window = WindowProcess(on_message, [sys.executable, "-c", FAKE_WINDOW])
    window.send({"type": "status", "n": 1})  # kept until the window opens
    window.send({"type": "status", "n": 2})  # replaces n=1
    window.open()
    try:
        assert arrived.acquire(timeout=10)
        window.open()  # already open: focus instead of a second process
        assert arrived.acquire(timeout=10)
        window.send({"type": "status", "n": 3})
        assert arrived.acquire(timeout=10)
        assert received == [
            {"type": "open_logs", "seen": 2},
            {"type": "focused"},
            {"type": "open_logs", "seen": 3},
        ]
        assert window.is_open
    finally:
        window.close()
    assert not window.is_open


def test_desktop_checks_window_messages(tmp_path: Path) -> None:
    values = {"autostart": True}
    setting = Setting("autostart", "Start", "", lambda: values["autostart"], _setter(values))
    desktop = Desktop(tmp_path, tmp_path, 0, [setting])
    removed: list[bytes] = []
    desktop.host.remove_device = removed.append  # type: ignore[method-assign]
    desktop.tray._icon._update_menu = lambda: None  # dummy backend has no native menu
    desktop._on_status(HostStatus("PC", (Device(b"\x01\x02", "Pixel", True),)))

    desktop._on_window_message({"type": "remove_device", "id": "ffff"})
    desktop._on_window_message({"type": "remove_device", "id": 5})
    desktop._on_window_message({"type": "remove_device", "id": "0102"})
    assert removed == [b"\x01\x02"]

    desktop._on_window_message({"type": "set_setting", "key": "autostart", "value": "no"})
    assert values["autostart"] is True
    desktop._on_window_message({"type": "set_setting", "key": "autostart", "value": False})
    assert values["autostart"] is False
    desktop._on_window_message({"type": "set_setting", "key": "unknown", "value": True})


def _setter(values: dict[str, bool]) -> Any:
    def set_value(value: bool) -> None:
        values["autostart"] = value

    return set_value
