"""Small window that shows the pairing code. Implements `net.pairing.CodeDisplay`.

Tk runs in its own thread and only while a code is shown, so it costs nothing otherwise.
All Tk objects are created and destroyed in that thread.
"""

import gc
import logging
import threading
from collections.abc import Callable

log = logging.getLogger(__name__)

POLL_MS = 100
FONT = "Segoe UI"


class PairingWindow:
    def __init__(self, fallback: Callable[[str, str], None] | None = None) -> None:
        """`fallback(title, text)` shows the code another way if Tk fails, e.g. a tray balloon."""
        self._fallback = fallback
        self._lock = threading.Lock()
        self._close: threading.Event | None = None

    def show(self, name: str, code: str) -> None:
        close = threading.Event()
        with self._lock:
            if self._close is not None:
                self._close.set()
            self._close = close
        threading.Thread(
            target=self._run, args=(name, code, close), name="pairing-window", daemon=True
        ).start()

    def hide(self) -> None:
        with self._lock:
            if self._close is not None:
                self._close.set()
                self._close = None

    def _run(self, name: str, code: str, close: threading.Event) -> None:
        try:
            _window(name, code, close)
            # Free all Tk objects in this thread, otherwise Tcl aborts the process later
            gc.collect()
        except Exception:
            log.exception("pairing window failed")
            if self._fallback is not None:
                self._fallback(f"Pair with {name}", f"Enter {code[:3]} {code[3:]} on the phone")


def _window(name: str, code: str, close: threading.Event) -> None:
    import tkinter as tk

    root = tk.Tk()
    root.title("Remote Control")
    root.resizable(False, False)
    root.attributes("-topmost", True)
    root.configure(padx=32, pady=24)

    tk.Label(root, text=f"Pair with {name}", font=(FONT, 12)).pack()
    tk.Label(root, text=f"{code[:3]} {code[3:]}", font=(FONT, 36, "bold")).pack(pady=(8, 4))
    tk.Label(root, text="Enter this code on the phone", font=(FONT, 10), fg="#666666").pack()

    def poll() -> None:
        if close.is_set():
            root.destroy()
        else:
            root.after(POLL_MS, poll)

    # Center on the primary screen
    root.update_idletasks()
    x = (root.winfo_screenwidth() - root.winfo_width()) // 2
    y = (root.winfo_screenheight() - root.winfo_height()) // 3
    root.geometry(f"+{x}+{y}")
    root.focus_force()
    poll()
    root.mainloop()
