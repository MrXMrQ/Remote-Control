"""Small Win32 UI helpers that need no window of our own."""

import ctypes
from collections.abc import Callable

MB_OK = 0x0
MB_ICONWARNING = 0x30
MB_SETFOREGROUND = 0x10000
DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2 = -4


def message_box(title: str, text: str) -> None:
    """Blocking message box, e.g. for errors when there is no console."""
    ctypes.windll.user32.MessageBoxW(None, text, title, MB_OK | MB_ICONWARNING | MB_SETFOREGROUND)


def enable_dpi_awareness() -> None:
    """Sharp windows and tray icon on scaled displays. Must run before any window exists."""
    user32 = ctypes.windll.user32
    if not user32.SetProcessDpiAwarenessContext(
        ctypes.c_void_p(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2)
    ):
        user32.SetProcessDPIAware()  # older Windows 10


_HandlerRoutine = ctypes.WINFUNCTYPE(ctypes.c_bool, ctypes.c_uint)
_handlers: list[object] = []  # keeps the ctypes callbacks alive


def on_console_stop(callback: Callable[[], None]) -> None:
    """Calls `callback` on Ctrl+C, Ctrl+Break or when the console window closes.

    Needed because the tray message loop blocks the main thread, so Python never sees Ctrl+C.
    Windows calls the handler on a thread of its own.
    """

    def handler(_event: int) -> bool:
        callback()
        return True

    routine = _HandlerRoutine(handler)
    _handlers.append(routine)
    ctypes.windll.kernel32.SetConsoleCtrlHandler(routine, True)
