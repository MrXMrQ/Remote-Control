"""TCP frames and JSON messages, see docs/PROTOCOL.md (Framing, Messages)."""

import asyncio
import json
from dataclasses import dataclass, field
from typing import Any

FRAME_JSON = 0x01
FRAME_BINARY = 0x02
MAX_CONTROL_FRAME = 64 * 1024
MAX_BULK_FRAME = 16 * 1024 * 1024


class ProtocolError(Exception):
    """A peer broke the protocol. `code` is a `core.error` code."""

    def __init__(self, code: str, message: str = "") -> None:
        super().__init__(message or code)
        self.code = code


@dataclass(slots=True)
class Message:
    type: str
    data: dict[str, Any] = field(default_factory=dict)
    id: int | None = None
    re: int | None = None

    @property
    def namespace(self) -> str:
        return self.type.partition(".")[0]

    def encode(self) -> bytes:
        body: dict[str, Any] = {"type": self.type}
        if self.id is not None:
            body["id"] = self.id
        if self.re is not None:
            body["re"] = self.re
        if self.data:
            body["data"] = self.data
        payload = json.dumps(body, separators=(",", ":"), ensure_ascii=False).encode()
        return (len(payload) + 1).to_bytes(4, "big") + bytes([FRAME_JSON]) + payload

    @classmethod
    def decode(cls, payload: bytes) -> "Message":
        try:
            body = json.loads(payload)
        except (UnicodeDecodeError, json.JSONDecodeError) as e:
            raise ProtocolError("invalid_message", "frame is not valid JSON") from e
        if not isinstance(body, dict):
            raise ProtocolError("invalid_message", "message is not an object")
        type_ = body.get("type")
        data = body.get("data", {})
        id_ = body.get("id")
        re_ = body.get("re")
        if not isinstance(type_, str) or "." not in type_:
            raise ProtocolError("invalid_message", "missing or malformed type")
        if not isinstance(data, dict):
            raise ProtocolError("invalid_message", "data is not an object")
        for value in (id_, re_):
            if value is not None and (not isinstance(value, int) or isinstance(value, bool)):
                raise ProtocolError("invalid_message", "id and re must be integers")
        return cls(type=type_, data=data, id=id_, re=re_)


async def read_message(reader: asyncio.StreamReader, max_size: int) -> Message:
    """Reads frames until a JSON message arrives. Unknown frame types are skipped.

    Raises `asyncio.IncompleteReadError` when the peer closed the connection.
    """
    while True:
        length = int.from_bytes(await reader.readexactly(4), "big")
        if length == 0:
            raise ProtocolError("invalid_message", "empty frame")
        if length > max_size:
            raise ProtocolError("invalid_message", f"frame of {length} bytes is too large")
        frame = await reader.readexactly(length)
        if frame[0] == FRAME_JSON:
            return Message.decode(frame[1:])
        # Binary frames belong to the bulk channel (v0.2.0); other types are skipped.
