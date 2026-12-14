"""Moves the mouse in a circle through the full input path, without the app.

Builds encrypted motion packets like the app does and sends them to a local
engine over UDP: decryption, replay check, jitter buffer and SendInput all run
for real. `--burst 3` sends packets in groups of three like bad Wi-Fi does,
`--buffer 0` sets the shortest jitter buffer for comparison.

    uv run python tools/demo_motion.py --burst 3
    uv run python tools/demo_motion.py --burst 3 --buffer 1
"""

import argparse
import math
import os
import socket
import time

from remote_control.rc_input import Engine, seal_motion

RATE_HZ = 120
SECONDS = 3
RADIUS_DP = 100  # about 150 px at sensitivity 1.0


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--burst", type=int, default=1, help="packets sent at once")
    parser.add_argument("--buffer", type=int, default=0, help="jitter buffer in ms, 0 is auto")
    args = parser.parse_args()

    key = os.urandom(32)
    engine = Engine(host="127.0.0.1", port=0)
    engine.set_session(1, key)
    engine.configure(jitter_buffer_ms=args.buffer)

    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as client:
        client.connect(("127.0.0.1", engine.port))
        start = time.perf_counter()
        frames = RATE_HZ * SECONDS
        held: list[bytes] = []
        for seq in range(1, frames + 1):
            time.sleep(max(0.0, start + seq / RATE_HZ - time.perf_counter()))
            angle = 2 * math.pi * seq / frames
            # Running totals in 1/256 dp, starting at 0 like a new session.
            x = round(RADIUS_DP * (math.cos(angle) - 1) * 256)
            y = round(RADIUS_DP * math.sin(angle) * 256)
            time_us = round((time.perf_counter() - start) * 1_000_000)
            held.append(seal_motion(key, 1, seq, x, y, time_us=time_us))
            if len(held) >= args.burst or seq == frames:
                for packet in held:
                    client.send(packet)
                held.clear()

    time.sleep(0.05)
    print(engine.stats())
    engine.stop()


if __name__ == "__main__":
    main()
