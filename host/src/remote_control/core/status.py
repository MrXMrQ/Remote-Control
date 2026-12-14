"""Snapshot of the host state for the tray. Immutable, so it can cross threads."""

from dataclasses import dataclass


@dataclass(frozen=True, slots=True)
class Device:
    fp: bytes
    name: str
    connected: bool
    paired_at: str = ""  # ISO 8601, UTC
    address: str = ""  # IP while connected


@dataclass(frozen=True, slots=True)
class HostStatus:
    host_name: str
    devices: tuple[Device, ...] = ()

    @property
    def connected(self) -> tuple[Device, ...]:
        return tuple(device for device in self.devices if device.connected)

    def summary(self) -> str:
        """One line, e.g. for the tray tooltip."""
        names = [device.name for device in self.connected]
        if not names:
            return "Waiting for phone"
        return "Connected to " + ", ".join(names)
