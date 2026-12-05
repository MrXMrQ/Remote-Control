"""Locations of host data on disk."""

import os
from pathlib import Path

APP_DIR_NAME = "RemoteControl"


def data_dir() -> Path:
    """Returns the directory for keys, pins and settings and creates it if needed.

    `RC_DATA_DIR` overrides the default `%APPDATA%\\RemoteControl`, e.g. for tests.
    """
    override = os.environ.get("RC_DATA_DIR")
    if override:
        path = Path(override)
    else:
        path = Path(os.environ.get("APPDATA") or Path.home()) / APP_DIR_NAME
    path.mkdir(parents=True, exist_ok=True)
    return path
