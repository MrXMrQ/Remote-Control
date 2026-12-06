"""Startup and wiring of all host parts."""

import argparse
import asyncio
import contextlib
import logging

from remote_control import __version__, rc_input
from remote_control.core.paths import data_dir
from remote_control.input.pointer import SETTINGS_FILE, Pointer
from remote_control.modules.keyboard import Keyboard
from remote_control.net import identity
from remote_control.net.discovery import Announcer
from remote_control.net.pairing import Pairing
from remote_control.net.pins import PINS_FILE, PinStore
from remote_control.net.server import DEFAULT_PORT, ControlServer
from remote_control.net.session import Sessions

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
    engine = rc_input.Engine(port=port)
    server = ControlServer(host_identity, pins, port=port)
    Pairing(server, confirm_in_console)
    Sessions(server, engine)
    Pointer(server, engine, directory / SETTINGS_FILE)
    Keyboard(server, engine)
    await server.start()
    log.info("Listening on port %d, host fingerprint %s", server.port, host_identity.fp.hex())
    announcer = Announcer(host_identity.fp, server.port, engine.port)
    await announcer.start()
    try:
        await asyncio.Event().wait()
    finally:
        await announcer.stop()
        await server.stop()
        engine.stop()


async def confirm_in_console(name: str, code: str) -> bool:
    """Asks for the pairing confirmation until the tray window exists."""
    prompt = f"Pair with {name}? Code {code[:3]} {code[3:]}. Same code on the phone? [y/N] "
    answer = await asyncio.to_thread(input, prompt)
    return answer.strip().lower() in ("y", "yes", "j", "ja")
