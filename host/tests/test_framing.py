import asyncio

import pytest

from remote_control.net.framing import MAX_CONTROL_FRAME, Message, ProtocolError, read_message


def read(data: bytes, max_size: int = MAX_CONTROL_FRAME) -> Message:
    async def run() -> Message:
        reader = asyncio.StreamReader()
        reader.feed_data(data)
        reader.feed_eof()
        return await read_message(reader, max_size)

    return asyncio.run(run())


def test_round_trip() -> None:
    message = Message("pointer.button", {"button": "left", "action": "click"}, id=12)
    assert read(message.encode()) == message


def test_skips_unknown_frame_types() -> None:
    unknown = (3).to_bytes(4, "big") + b"\x07ab"
    message = Message("core.ping")
    assert read(unknown + message.encode()) == message


@pytest.mark.parametrize(
    "payload",
    [b"not json", b"[]", b'{"data": {}}', b'{"type": "nodot"}', b'{"type": "a.b", "id": "1"}'],
)
def test_rejects_malformed_messages(payload: bytes) -> None:
    frame = (len(payload) + 1).to_bytes(4, "big") + b"\x01" + payload
    with pytest.raises(ProtocolError) as error:
        read(frame)
    assert error.value.code == "invalid_message"


def test_rejects_too_large_frames() -> None:
    with pytest.raises(ProtocolError):
        read((MAX_CONTROL_FRAME + 1).to_bytes(4, "big"))
