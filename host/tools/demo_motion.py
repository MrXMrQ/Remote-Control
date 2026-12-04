"""Moves the mouse in a circle through the full input path, without the app.

Builds encrypted motion packets like the app does and sends them to a local
engine over UDP: decryption, replay check and SendInput all run for real.

    uv run python tools/demo_motion.py
"""

import math
import os
import socket
import time

from remote_control.rc_input import Engine, seal_motion

RATE_HZ = 120
SECONDS = 3
RADIUS_DP = 100  # about 150 px at sensitivity 1.0


def main() -> None:
    key = os.urandom(32)
    engine = Engine(host="127.0.0.1", port=0)
    engine.set_session(1, key)

    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as client:
        client.connect(("127.0.0.1", engine.port))
        start = time.perf_counter()
        frames = RATE_HZ * SECONDS
        for seq in range(1, frames + 1):
            angle = 2 * math.pi * seq / frames
            # Running totals in 1/256 dp, starting at 0 like a new session.
            x = round(RADIUS_DP * (math.cos(angle) - 1) * 256)
            y = round(RADIUS_DP * math.sin(angle) * 256)
            client.send(seal_motion(key, 1, seq, x, y))
            time.sleep(max(0.0, start + seq / RATE_HZ - time.perf_counter()))

    time.sleep(0.05)
    print(engine.stats())
    engine.stop()


if __name__ == "__main__":
    main()
