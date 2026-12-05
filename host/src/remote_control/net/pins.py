"""Paired devices, identified by the fingerprint of their certificate."""

import base64
import datetime
import json
from dataclasses import dataclass
from pathlib import Path

from remote_control.net.identity import fingerprint

PINS_FILE = "devices.json"


@dataclass(frozen=True, slots=True)
class Pin:
    fp: bytes
    name: str
    cert_der: bytes
    paired_at: str


class PinStore:
    """Pinned devices, stored as JSON. Certificates are public, so no encryption is needed."""

    def __init__(self, path: Path) -> None:
        self._path = path
        self._pins: dict[bytes, Pin] = {}
        if path.exists():
            for entry in json.loads(path.read_text("utf-8"))["devices"]:
                cert = base64.b64decode(entry["cert"])
                pin = Pin(fingerprint(cert), entry["name"], cert, entry["paired_at"])
                self._pins[pin.fp] = pin

    def get(self, fp: bytes) -> Pin | None:
        return self._pins.get(fp)

    def all(self) -> list[Pin]:
        return list(self._pins.values())

    def add(self, cert_der: bytes, name: str) -> Pin:
        paired_at = datetime.datetime.now(datetime.UTC).isoformat(timespec="seconds")
        pin = Pin(fingerprint(cert_der), name, cert_der, paired_at)
        self._pins[pin.fp] = pin
        self._save()
        return pin

    def remove(self, fp: bytes) -> bool:
        if self._pins.pop(fp, None) is None:
            return False
        self._save()
        return True

    def _save(self) -> None:
        devices = [
            {
                "fp": pin.fp.hex(),
                "name": pin.name,
                "cert": base64.b64encode(pin.cert_der).decode(),
                "paired_at": pin.paired_at,
            }
            for pin in self._pins.values()
        ]
        tmp = self._path.with_suffix(".tmp")
        tmp.write_text(json.dumps({"version": 1, "devices": devices}, indent=2), "utf-8")
        tmp.replace(self._path)
