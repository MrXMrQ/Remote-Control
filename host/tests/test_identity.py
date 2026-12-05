import ssl
import sys
from pathlib import Path

import pytest

from remote_control.net import identity
from remote_control.platform.win32 import dpapi

pytestmark = pytest.mark.skipif(sys.platform != "win32", reason="DPAPI is Windows only")


def test_dpapi_round_trip() -> None:
    secret = b"secret"
    blob = dpapi.protect(secret)
    assert blob != secret
    assert dpapi.unprotect(blob) == secret


def test_identity_is_created_once_and_stable(tmp_path: Path) -> None:
    first = identity.load_or_create(tmp_path)
    second = identity.load_or_create(tmp_path)
    assert first.fp == second.fp
    assert len(first.fp) == 32
    assert b"ENCRYPTED" in first.key_path.read_bytes()


def test_identity_loads_into_ssl(tmp_path: Path) -> None:
    ident = identity.load_or_create(tmp_path)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(ident.cert_path, ident.key_path, password=ident.passphrase)
