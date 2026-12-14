"""Only one host per Windows user, e.g. autostart plus a manual start."""

import ctypes
from ctypes import wintypes

ERROR_ALREADY_EXISTS = 183
MUTEX_NAME = "Local\\RemoteControlHost"

_kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
_kernel32.CreateMutexW.argtypes = (ctypes.c_void_p, wintypes.BOOL, wintypes.LPCWSTR)
_kernel32.CreateMutexW.restype = wintypes.HANDLE
_handle: int | None = None


def acquire() -> bool:
    """True if this is the only running host. Windows releases the mutex when the process ends."""
    global _handle
    handle = _kernel32.CreateMutexW(None, False, MUTEX_NAME)
    if not handle:
        return True  # cannot tell, so do not block the start
    if ctypes.get_last_error() == ERROR_ALREADY_EXISTS:
        _kernel32.CloseHandle(handle)
        return False
    _handle = handle
    return True
