"""Startup and wiring of all host parts."""

import argparse
import asyncio
import contextlib
import logging

from remote_control import __version__, rc_input
from remote_control.core.paths import data_dir
from remote_control.net import identity
from remote_control.net.pins import PINS_FILE, PinStore
from remote_control.net.server import DEFAULT_PORT, ControlServer

log = logging.getLogger(__name__)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="remote-control")
    parser.add_argument("--port", type=int, default=DEFAULT_PORT, help="TCP and UDP port")
    parser.add_argument("--check", action="store_true", help="load everything, then exit")
    args = parser.parse_args(argv)

    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(name)s: %(message)s")
    log.info("Remote Control host %s, native engine %s", __version__, rc_input.version())
    if args.check:
        return 0
    with contextlib.suppress(KeyboardInterrupt):
        asyncio.run(serve(args.port))
    return 0


async def serve(port: int) -> None:
    directory = data_dir()
    host_identity = identity.load_or_create(directory)
    pins = PinStore(directory / PINS_FILE)
    server = ControlServer(host_identity, pins, port=port)
    await server.start()
    log.info("Listening on port %d, host fingerprint %s", server.port, host_identity.fp.hex())
    try:
        await asyncio.Event().wait()
    finally:
        await server.stop()
