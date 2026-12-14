"""Window process: a pywebview (WebView2) window that shows web/index.html.

Lines from the host on stdin are handed to the page (`app.receive`), messages from the page
(`pywebview.api.send`) go to the host on stdout. End of stdin closes the window.
"""

import json
import logging
import os
import sys
import threading
from pathlib import Path
from typing import Any

log = logging.getLogger(__name__)

WEB = Path(__file__).with_name("web")
TO_HOST = ("remove_device", "set_setting", "open_logs")


class Api:
    """Exposed to the page as `window.pywebview.api`."""

    def __init__(self, out: Any) -> None:
        self._out = out
        self._lock = threading.Lock()

    def send(self, message: Any) -> None:
        if not isinstance(message, dict) or message.get("type") not in TO_HOST:
            return
        with self._lock:
            self._out.write(json.dumps(message) + "\n")
            self._out.flush()


def run() -> int:
    import webview

    logging.basicConfig(level=logging.WARNING)  # to stderr, which the host writes to window.log

    # Our protocol owns stdout; anything a library prints goes to stderr instead
    out = os.fdopen(os.dup(sys.stdout.fileno()), "w", encoding="utf-8")
    sys.stdout = sys.stderr
    window = webview.create_window(
        "Remote Control",
        url=str(WEB / "index.html"),
        js_api=Api(out),
        width=1000,
        height=680,
        min_size=(720, 480),
        background_color="#F7F8FA",
    )
    loaded = threading.Event()
    window.events.loaded += lambda *_: loaded.set()
    threading.Thread(
        target=_read_host, args=(window, loaded), name="host-reader", daemon=True
    ).start()
    webview.start(private_mode=True)
    return 0


def _read_host(window: Any, loaded: threading.Event) -> None:
    stdin = open(sys.stdin.fileno(), encoding="utf-8", closefd=False)  # noqa: SIM115
    for line in stdin:
        try:
            message = json.loads(line)
        except ValueError:
            continue
        if not isinstance(message, dict):
            continue
        if message.get("type") == "focus":
            window.restore()
            window.show()
            window.on_top = True  # bring to front, then behave like a normal window
            window.on_top = False
            continue
        loaded.wait()
        # json.dumps output is a valid JS expression, so no string escaping is needed
        window.run_js(f"window.app && window.app.receive({json.dumps(message)})")
    window.destroy()  # host is gone or closed us
