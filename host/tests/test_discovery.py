import asyncio

from zeroconf import IPVersion
from zeroconf.asyncio import AsyncServiceInfo, AsyncZeroconf

from remote_control.net.discovery import SERVICE_TYPE, Announcer, local_addresses, service_info

FP = bytes(range(32))


def test_txt_record_matches_spec() -> None:
    info = service_info(FP, 47820, 47821, ["192.168.1.20"], name="DESKTOP-1")
    assert info.name == "DESKTOP-1._remotecontrol._tcp.local."
    assert info.port == 47820
    assert info.properties == {b"v": b"1", b"id": FP.hex().encode(), b"udp": b"47821"}
    assert info.parsed_addresses() == ["192.168.1.20"]


def test_local_addresses_skip_loopback() -> None:
    assert "127.0.0.1" not in local_addresses()


async def test_announced_host_can_be_resolved() -> None:
    announcer = Announcer(FP, 47820, 47820)
    await announcer.start()
    try:
        assert announcer._info is not None
        client = AsyncZeroconf(ip_version=IPVersion.V4Only)
        try:
            info = AsyncServiceInfo(SERVICE_TYPE, announcer._info.name)
            assert await info.async_request(client.zeroconf, 3000)
            assert info.properties[b"id"] == FP.hex().encode()
        finally:
            await client.async_close()
    finally:
        await announcer.stop()
    await asyncio.sleep(0)
