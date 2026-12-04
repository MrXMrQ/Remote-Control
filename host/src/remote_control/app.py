"""Startup and wiring of all host parts."""

import logging

from remote_control import __version__, rc_input

log = logging.getLogger(__name__)


def main() -> int:
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(name)s: %(message)s")
    log.info("Remote Control host %s, native engine %s", __version__, rc_input.version())
    return 0
