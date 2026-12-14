import asyncio
import sys
import threading
from pathlib import Path

import pytest
from conftest import connect

from remote_control.app import Host, status_of
from remote_control.core.status import Device, HostStatus
from remote_control.net.identity import Identity, fingerprint
from remote_control.net.pins import PinStore
from remote_control.net.server import ControlServer


def test_summary() -> None:
    phone = Device(b"a", "Pixel", connected=True)
    tablet = Device(b"b", "Tab", connected=False)
    assert HostStatus("PC").summary() == "Waiting for phone"
    assert HostStatus("PC", (tablet,)).summary() == "Waiting for phone"
    assert HostStatus("PC", (phone, tablet)).summary() == "Connected to Pixel"


async def test_status_follows_devices(
    host_identity: Identity, client_cert: tuple[Path, Path, bytes], tmp_path: Path
) -> None:
    cert_path, key_path, der = client_cert
    pins = PinStore(tmp_path / "devices.json")
    pins.add(der, "Pixel")
    server = ControlServer(host_identity, pins, host="127.0.0.1", port=0, host_name="PC")
    seen: list[HostStatus] = []
    server.on_change.append(lambda: seen.append(status_of(server)))
    await server.start()
    try:
        (device,) = status_of(server).devices
        assert (device.fp, device.name, device.connected) == (fingerprint(der), "Pixel", False)
        assert device.paired_at
        client = await connect(server, (cert_path, key_path))
        await client.hello()
        (device,) = seen[-1].connected
        assert (device.name, device.address) == ("Pixel", "127.0.0.1")

        await server.revoke(fingerprint(der))
        await client.receive()  # core.bye
        await asyncio.sleep(0.05)
        assert seen[-1].devices == ()
    finally:
        await server.stop()


def test_host_thread_starts_and_stops(host_identity: Identity, tmp_path: Path) -> None:
    statuses: list[HostStatus] = []
    host = Host(tmp_path / "host", 0, _NoDisplay(), statuses.append, dry_run=True)
    ready = threading.Event()
    thread = threading.Thread(target=lambda: asyncio.run(host.run(ready.set)))
    thread.start()
    try:
        assert ready.wait(10), host.error
        assert statuses and statuses[-1].devices == ()
    finally:
        host.stop()
        thread.join(10)
    assert not thread.is_alive()
    assert host.error is None


def test_stop_before_start(tmp_path: Path) -> None:
    host = Host(tmp_path, 0, _NoDisplay(), dry_run=True)
    host.stop()
    asyncio.run(host.run())
    assert host.error is None


@pytest.mark.skipif(sys.platform != "win32", reason="registry is Windows only")
def test_autostart_toggles(monkeypatch: pytest.MonkeyPatch) -> None:
    from remote_control.platform.win32 import autostart

    monkeypatch.setattr(autostart, "VALUE_NAME", "RemoteControlTest")
    try:
        autostart.set_enabled(True)
        assert autostart.is_enabled()
        assert autostart._read(autostart.RUN_KEY) == autostart.command()
        autostart.set_enabled(False)
        assert not autostart.is_enabled()
    finally:
        autostart.set_enabled(False)


class _NoDisplay:
    def show(self, name: str, code: str) -> None: ...

    def hide(self) -> None: ...
