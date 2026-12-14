import os
import socket
import time

import pytest

from remote_control.rc_input import Engine, seal_motion

KEY = os.urandom(32)


HANDLED = ("applied", "malformed", "unknown_session", "replayed", "auth_failed")


def wait_until_handled(engine: Engine, packets: int) -> dict[str, int]:
    """Waits until every sent packet was applied or dropped."""
    deadline = time.monotonic() + 2
    while sum((stats := engine.stats())[n] for n in HANDLED) < packets:
        if time.monotonic() > deadline:
            break
        time.sleep(0.005)
    return stats


@pytest.fixture
def engine():
    engine = Engine(host="127.0.0.1", port=0, dry_run=True)
    engine.set_session(1, KEY)
    yield engine
    engine.stop()


def test_applies_valid_packets_and_drops_the_rest(engine: Engine) -> None:
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as client:
        client.connect(("127.0.0.1", engine.port))
        for seq in (1, 2, 3):
            client.send(seal_motion(KEY, 1, seq, x=seq * 256, y=0))
        client.send(seal_motion(KEY, 1, 2, x=0, y=0))
        client.send(b"garbage")
        client.send(seal_motion(os.urandom(32), 1, 9, x=0, y=0))
        stats = wait_until_handled(engine, 6)

    assert stats["applied"] == 3
    assert stats["replayed"] == 1
    assert stats["malformed"] == 1
    assert stats["auth_failed"] == 1


def test_rejects_invalid_arguments(engine: Engine) -> None:
    with pytest.raises(ValueError):
        engine.set_session(1, b"short")
    with pytest.raises(ValueError):
        engine.set_session(0, KEY)
    with pytest.raises(ValueError):
        engine.button("back", "click")
    with pytest.raises(ValueError):
        engine.configure(sensitivity=10)
    with pytest.raises(ValueError):
        engine.configure(acceleration=4)
    with pytest.raises(ValueError):
        engine.configure(jitter_buffer_ms=17)
    with pytest.raises(ValueError):
        engine.key("NotAKey", "press")
    with pytest.raises(ValueError):
        engine.key("KeyA", "click")
    with pytest.raises(ValueError):
        engine.combo([])
    with pytest.raises(ValueError):
        engine.text("x" * 4097)


def test_accepts_keyboard_input(engine: Engine) -> None:
    engine.key("KeyA", "press")
    engine.combo(["ControlLeft", "KeyC"])
    engine.text("Hallo ä")
