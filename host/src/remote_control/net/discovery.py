"""mDNS announcement of the host, see docs/PROTOCOL.md (Discovery)."""

import asyncio
import contextlib
import ipaddress
import logging
import socket

import ifaddr
from zeroconf import IPVersion
from zeroconf.asyncio import AsyncServiceInfo, AsyncZeroconf

log = logging.getLogger(__name__)

SERVICE_TYPE = "_remotecontrol._tcp.local."
PROTOCOL_VERSION = 1
# The router may hand out a new address while the host runs; check this often.
ADDRESS_CHECK_INTERVAL = 30.0


def local_addresses() -> list[str]:
    """IPv4 addresses of all interfaces that can reach the local network."""
    addresses = set()
    for adapter in ifaddr.get_adapters():
        for ip in adapter.ips:
            if not ip.is_IPv4:
                continue
            address = ipaddress.IPv4Address(ip.ip)
            if not (address.is_loopback or address.is_link_local or address.is_unspecified):
                addresses.add(str(address))
    return sorted(addresses)


def service_info(
    fp: bytes, tcp_port: int, udp_port: int, addresses: list[str], name: str | None = None
) -> AsyncServiceInfo:
    name = name or socket.gethostname()
    return AsyncServiceInfo(
        SERVICE_TYPE,
        f"{name}.{SERVICE_TYPE}",
        port=tcp_port,
        properties={"v": str(PROTOCOL_VERSION), "id": fp.hex(), "udp": str(udp_port)},
        server=f"{name.lower()}.local.",
        parsed_addresses=addresses,
    )


class Announcer:
    """Announces the host while it runs and follows address changes."""

    def __init__(self, fp: bytes, tcp_port: int, udp_port: int) -> None:
        self._fp, self._tcp_port, self._udp_port = fp, tcp_port, udp_port
        self._zeroconf: AsyncZeroconf | None = None
        self._info: AsyncServiceInfo | None = None
        self._watch: asyncio.Task[None] | None = None

    async def start(self) -> None:
        self._zeroconf = AsyncZeroconf(ip_version=IPVersion.V4Only)
        addresses = local_addresses()
        self._info = service_info(self._fp, self._tcp_port, self._udp_port, addresses)
        await self._zeroconf.async_register_service(self._info, allow_name_change=True)
        log.info("Announced as %s on %s", self._info.name, ", ".join(addresses) or "no address")
        self._watch = asyncio.create_task(self._follow_addresses(addresses))

    async def stop(self) -> None:
        if self._watch:
            self._watch.cancel()
            with contextlib.suppress(asyncio.CancelledError):
                await self._watch
        if self._zeroconf:
            await self._zeroconf.async_close()  # also unregisters the service

    async def _follow_addresses(self, current: list[str]) -> None:
        assert self._zeroconf is not None and self._info is not None
        while True:
            await asyncio.sleep(ADDRESS_CHECK_INTERVAL)
            addresses = local_addresses()
            if addresses == current:
                continue
            current = addresses
            # Keep the (possibly changed) instance name from the registration.
            name = self._info.name.removesuffix(f".{SERVICE_TYPE}")
            self._info = service_info(self._fp, self._tcp_port, self._udp_port, addresses, name)
            try:
                await self._zeroconf.async_update_service(self._info)
                log.info("Addresses changed: %s", ", ".join(addresses) or "none")
            except Exception:
                log.exception("updating the mDNS announcement failed")
