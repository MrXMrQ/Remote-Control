"""Start with Windows: an entry under HKCU\\...\\Run, no admin rights needed."""

import sys
import winreg
from pathlib import Path

RUN_KEY = r"Software\Microsoft\Windows\CurrentVersion\Run"
# Task Manager's "Startup apps" switch. A value starting with an odd byte means disabled.
APPROVED_KEY = r"Software\Microsoft\Windows\CurrentVersion\Explorer\StartupApproved\Run"
VALUE_NAME = "RemoteControl"


def command() -> str:
    """The command line that starts this host without a console window."""
    exe = Path(sys.executable)
    if getattr(sys, "frozen", False):  # packaged build
        return f'"{exe}"'
    pythonw = exe.with_name("pythonw.exe")
    return f'"{pythonw if pythonw.exists() else exe}" -m remote_control'


def is_enabled() -> bool:
    if _read(RUN_KEY) is None:
        return False
    approved = _read(APPROVED_KEY)
    return not (isinstance(approved, bytes) and approved and approved[0] & 1)


def set_enabled(enabled: bool) -> None:
    if enabled:
        with winreg.CreateKey(winreg.HKEY_CURRENT_USER, RUN_KEY) as key:
            winreg.SetValueEx(key, VALUE_NAME, 0, winreg.REG_SZ, command())
        _delete(APPROVED_KEY)  # clear a "disabled" from Task Manager
    else:
        _delete(RUN_KEY)
        _delete(APPROVED_KEY)


def refresh() -> None:
    """Points an existing entry to the current install, e.g. after the folder moved."""
    if _read(RUN_KEY) not in (None, command()):
        with winreg.CreateKey(winreg.HKEY_CURRENT_USER, RUN_KEY) as key:
            winreg.SetValueEx(key, VALUE_NAME, 0, winreg.REG_SZ, command())


def _read(path: str) -> object | None:
    try:
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, path) as key:
            return winreg.QueryValueEx(key, VALUE_NAME)[0]
    except FileNotFoundError:
        return None


def _delete(path: str) -> None:
    try:
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, path, 0, winreg.KEY_SET_VALUE) as key:
            winreg.DeleteValue(key, VALUE_NAME)
    except FileNotFoundError:
        pass
