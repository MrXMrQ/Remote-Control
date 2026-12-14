"""Logging to a file in the data directory, plus the console if there is one."""

import logging
import sys
import threading
from logging.handlers import RotatingFileHandler
from pathlib import Path

LOG_DIR = "logs"
LOG_FILE = "host.log"
FORMAT = "%(asctime)s %(levelname)s %(name)s: %(message)s"


def setup(data_dir: Path) -> Path:
    """Logs to `<data_dir>/logs/host.log` (rotating, 4 x 1 MB). Returns the log directory."""
    directory = data_dir / LOG_DIR
    directory.mkdir(exist_ok=True)
    handlers: list[logging.Handler] = [
        RotatingFileHandler(
            directory / LOG_FILE, maxBytes=1_000_000, backupCount=3, encoding="utf-8"
        )
    ]
    # pythonw (autostart) has no console, then sys.stderr is None
    if sys.stderr is not None:
        handlers.append(logging.StreamHandler())
    logging.basicConfig(level=logging.INFO, format=FORMAT, handlers=handlers, force=True)

    def log_thread_crash(args: threading.ExceptHookArgs) -> None:
        if args.exc_type is not SystemExit and args.exc_value is not None:
            name = args.thread.name if args.thread else "?"
            logging.getLogger(__name__).error(
                "thread %s crashed",
                name,
                exc_info=(args.exc_type, args.exc_value, args.exc_traceback),
            )

    threading.excepthook = log_thread_crash
    return directory
