"""CPace (CPACE-X25519-SHA512) from draft-irtf-cfrg-cpace, initiator-responder mode.

Used for pairing, see docs/PROTOCOL.md (Pairing). The app is the initiator A, the host the
responder B. Party identities go into CI, ADa and ADb stay empty.
"""

import hashlib
import hmac
import os

from cryptography.hazmat.primitives.asymmetric.x25519 import X25519PrivateKey, X25519PublicKey

DSI = b"CPace255"
SHARE_SIZE = 32
_P = 2**255 - 19
_A = 486662
_Z = 2  # non-square for Elligator 2 on Curve25519
_HASH_BLOCK = 128  # SHA-512 input block size


class CPaceError(Exception):
    """The peer sent an invalid share (low order point)."""


def prepend_len(data: bytes) -> bytes:
    length, encoded = len(data), bytearray()
    while True:
        encoded.append((length & 0x7F) | (0x80 if length >= 128 else 0))
        length >>= 7
        if length == 0:
            return bytes(encoded) + data


def lv_cat(*parts: bytes) -> bytes:
    return b"".join(prepend_len(part) for part in parts)


def generator_string(prs: bytes, ci: bytes, sid: bytes) -> bytes:
    zpad = max(0, _HASH_BLOCK - 1 - len(prepend_len(prs)) - len(prepend_len(DSI)))
    return lv_cat(DSI, prs, bytes(zpad), ci, sid)


def elligator2(r: int) -> int:
    """Maps a field element to a u coordinate on Curve25519 (RFC 9380, Montgomery form)."""
    v = -_A * pow(1 + _Z * r * r, _P - 2, _P) % _P
    epsilon = pow((v * v * v + _A * v * v + v) % _P, (_P - 1) // 2, _P)
    return (epsilon * v - (1 - epsilon) * _A * pow(2, _P - 2, _P)) % _P


def calculate_generator(prs: bytes, ci: bytes, sid: bytes) -> bytes:
    digest = hashlib.sha512(generator_string(prs, ci, sid)).digest()[:32]
    u = int.from_bytes(digest, "little") & ((1 << 255) - 1)
    return elligator2(u).to_bytes(32, "little")


def scalar_mult_vfy(scalar: bytes, point: bytes) -> bytes:
    """X25519; raises CPaceError where the draft returns the neutral element."""
    try:
        private = X25519PrivateKey.from_private_bytes(scalar)
        return private.exchange(X25519PublicKey.from_public_bytes(point))
    except ValueError as e:  # all zero result: low order point
        raise CPaceError("invalid share") from e


def transcript_ir(ya: bytes, ada: bytes, yb: bytes, adb: bytes) -> bytes:
    return lv_cat(ya, ada) + lv_cat(yb, adb)


def isk(sid: bytes, k: bytes, transcript: bytes) -> bytes:
    return hashlib.sha512(lv_cat(DSI + b"_ISK", sid, k) + transcript).digest()


def confirmation_tag(sid: bytes, isk_: bytes, share: bytes, ad: bytes = b"") -> bytes:
    """Explicit key confirmation as suggested in the draft (Key confirmation)."""
    mac_key = hashlib.sha512(b"CPaceMac" + sid + isk_).digest()
    return hmac.new(mac_key, lv_cat(share, ad), hashlib.sha512).digest()


class Responder:
    """Side B. Create it with the password, feed it the share of A with `respond`."""

    def __init__(self, prs: bytes, ci: bytes, sid: bytes, scalar: bytes | None = None) -> None:
        self._sid = sid
        self._y = scalar if scalar is not None else os.urandom(32)
        self.share = scalar_mult_vfy(self._y, calculate_generator(prs, ci, sid))
        self._peer_share = b""
        self.isk = b""

    def respond(self, peer_share: bytes) -> bytes:
        """Takes Ya, returns the tag Tb that proves knowledge of the password."""
        k = scalar_mult_vfy(self._y, peer_share)
        self._peer_share = peer_share
        self.isk = isk(self._sid, k, transcript_ir(peer_share, b"", self.share, b""))
        return confirmation_tag(self._sid, self.isk, self.share)

    def verify(self, peer_tag: bytes) -> bool:
        expected = confirmation_tag(self._sid, self.isk, self._peer_share)
        return bool(self.isk) and hmac.compare_digest(expected, peer_tag)


class Initiator:
    """Side A. The host never runs it; tests use it to stand in for the app."""

    def __init__(self, prs: bytes, ci: bytes, sid: bytes, scalar: bytes | None = None) -> None:
        self._sid = sid
        self._y = scalar if scalar is not None else os.urandom(32)
        self.share = scalar_mult_vfy(self._y, calculate_generator(prs, ci, sid))
        self.isk = b""
        self._peer_share = b""

    def finish(self, peer_share: bytes, peer_tag: bytes) -> bytes | None:
        """Takes Yb and Tb. Returns the tag Ta, or None if the password was wrong."""
        k = scalar_mult_vfy(self._y, peer_share)
        self.isk = isk(self._sid, k, transcript_ir(self.share, b"", peer_share, b""))
        expected = confirmation_tag(self._sid, self.isk, peer_share)
        if not hmac.compare_digest(expected, peer_tag):
            return None
        return confirmation_tag(self._sid, self.isk, self.share)
