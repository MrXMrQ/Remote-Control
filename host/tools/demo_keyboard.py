"""Types text and a shortcut through the native engine, without the app.

Click into an empty editor within 3 seconds after starting:

    uv run python tools/demo_keyboard.py
"""

import time

from remote_control.rc_input import Engine


def main() -> None:
    engine = Engine(host="127.0.0.1", port=0)
    print("Click into an editor, typing starts in 3 s")
    time.sleep(3)
    engine.text("Hallo von Remote Control: äöü ß € 👍\n")
    engine.key("KeyA", "press")
    engine.combo(["ShiftLeft", "KeyB"])
    engine.key("Enter", "press")
    time.sleep(0.2)
    engine.stop()


if __name__ == "__main__":
    main()
