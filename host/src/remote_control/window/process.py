"""Host side of the window: starts the window process and exchanges messages with it."""

import contextlib
import json
import logging
import subprocess
import sys
import threading
from collections.abc import Callable
from pathlib import Path
from typing import IO, Any

log = logging.getLogger(__name__)

CLOSE_TIMEOUT = 3.0
# Messages the window needs again when it opens; the latest of each type is kept
STICKY = ("status", "pairing")

Message = dict[str, Any]


def default_command() -> list[str]:
    if getattr(sys, "frozen", False):  # packaged build
        return [sys.executable, "--window"]
    return [sys.executable, "-m", "remote_control", "--window"]


class WindowProcess:
    """Opens at most one window. `open`, `send` and `close` may be called from any thread.

    `on_message` runs on a reader thread for each message from the window.
    """

    def __init__(
        self,
        on_message: Callable[[Message], None],
        command: list[str] | None = None,
        log_file: Path | None = None,
    ) -> None:
        """`log_file` receives the window's stderr, e.g. when WebView2 fails to start."""
        self._on_message = on_message
        self._command = command or default_command()
        self._log_file = log_file
        self._lock = threading.Lock()
        self._proc: subprocess.Popen[str] | None = None
        self._latest: dict[str, str] = {}

    @property
    def is_open(self) -> bool:
        with self._lock:
            return self._proc is not None and self._proc.poll() is None

    def open(self) -> None:
        with self._lock:
            if self._proc is not None and self._proc.poll() is None:
                self._write(self._proc, json.dumps({"type": "focus"}))
                return
            flags = subprocess.CREATE_NO_WINDOW if sys.platform == "win32" else 0
            with contextlib.ExitStack() as stack:
                stderr: IO[str] | int = subprocess.DEVNULL
                if self._log_file is not None:
                    stderr = stack.enter_context(self._log_file.open("w", encoding="utf-8"))
                proc = subprocess.Popen(
                    self._command,
                    stdin=subprocess.PIPE,
                    stdout=subprocess.PIPE,
                    stderr=stderr,
                    text=True,
                    encoding="utf-8",
                    bufsize=1,
                    creationflags=flags,
                )
            self._proc = proc
            for line in self._latest.values():
                self._write(proc, line)
        threading.Thread(target=self._read, args=(proc,), name="window-reader", daemon=True).start()
        log.info("window opened (pid %d)", proc.pid)

    def send(self, message: Message) -> None:
        line = json.dumps(message, separators=(",", ":"))
        with self._lock:
            if message.get("type") in STICKY:
                self._latest[message["type"]] = line
            if self._proc is not None:
                self._write(self._proc, line)

    def close(self) -> None:
        with self._lock:
            proc, self._proc = self._proc, None
        if proc is None:
            return
        if proc.stdin is not None:
            with contextlib.suppress(OSError):
                proc.stdin.close()  # the window closes itself on end of input
        try:
            proc.wait(CLOSE_TIMEOUT)
        except subprocess.TimeoutExpired:
            proc.kill()

    def _write(self, proc: subprocess.Popen[str], line: str) -> None:
        stdin: IO[str] | None = proc.stdin
        if stdin is None or proc.poll() is not None:
            return
        try:
            stdin.write(line + "\n")
            stdin.flush()
        except OSError:
            pass  # window is closing, the reader cleans up

    def _read(self, proc: subprocess.Popen[str]) -> None:
        assert proc.stdout is not None
        for line in proc.stdout:
            try:
                message = json.loads(line)
            except ValueError:
                continue  # stray output of a library
            if isinstance(message, dict):
                try:
                    self._on_message(message)
                except Exception:
                    log.exception("window message failed: %s", message.get("type"))
        proc.wait()
        with self._lock:
            if self._proc is proc:
                self._proc = None
        log.info("window closed")
