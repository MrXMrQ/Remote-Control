import pytest

from remote_control.net import cpace
from remote_control.net.pairing import channel_id

h = bytes.fromhex

# Test vectors from draft-irtf-cfrg-cpace, CPace using group X25519 and hash SHA-512
CI = h("0b415f696e69746961746f720b425f726573706f6e646572")
SID = h("7e4b4791d6a8ef019b936c79fb7f2c57")
YA = h("21b4f4bd9e64ed355c3eb676a28ebedaf6d8f17bdc365995b319097153044080")
YB = h("848b0779ff415f0af4ea14df9dd1d3c29ac41d836c7808896c4eba19c51ac40a")


def test_string_utilities() -> None:
    assert cpace.prepend_len(b"").hex() == "00"
    assert cpace.prepend_len(bytes(range(128)))[:2].hex() == "8001"
    assert cpace.lv_cat(b"1234", b"5", b"", b"678").hex() == "043132333401350003363738"
    assert cpace.transcript_ir(b"123", b"PartyA", b"234", b"PartyB").hex() == (
        "03313233065061727479410332333406506172747942"
    )


def test_draft_vectors() -> None:
    g = cpace.calculate_generator(b"Password", CI, SID)
    assert g.hex() == "d04bf6d41f6a289632a2e929fa29bebd51092512a7829fdde7d314b62f05a73f"
    share_a, share_b = cpace.scalar_mult_vfy(YA, g), cpace.scalar_mult_vfy(YB, g)
    assert share_a.hex() == "1d13c89278cdadd826f6d8d7f887701430f8380ddc17611cdd6dc989ce0c9f32"
    assert share_b.hex() == "248cccf6d5cdc3646f0ad593f9e6cef4e69d4945f8372e623512ecea32185623"
    k = cpace.scalar_mult_vfy(YA, share_b)
    assert k == cpace.scalar_mult_vfy(YB, share_a)
    assert k.hex() == "5b067effbdc0b2a0e1d907b21ebb25cfedb96a852179a847c37e43ee71322c6b"
    isk = cpace.isk(SID, k, cpace.transcript_ir(share_a, b"ADa", share_b, b"ADb"))
    assert isk.hex() == (
        "6e19b875f7a561d6b3ca3dbb9ef42ac55de3e717881018204b8922b4d5e53bb2"
        "aa82c300bea7b65d2b671da71922ddf6472301b79bc270adfa8bf413285f2263"
    )


S = h("af46e36bf0527c9d3b16154b82465edd62144c0ac1fc5a18506a2244ba449aff")


@pytest.mark.parametrize(
    "point",
    [
        "0000000000000000000000000000000000000000000000000000000000000000",
        "0100000000000000000000000000000000000000000000000000000000000000",
        "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
        "e0eb7a7c3b41b8ae1656e3faf19fc46ada098deb9c32b1fd866205165f49b800",
        "5f9c95bca3508c24b1d0b1559c83ef5b04445cc4581c8e86d8224eddd09f1157",
        "edffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
        "eeffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
    ],
)
def test_low_order_points_abort(point: str) -> None:
    with pytest.raises(cpace.CPaceError):
        cpace.scalar_mult_vfy(S, h(point))


def test_non_canonical_points() -> None:
    cases = {
        "daffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff": (
            "d8e2c776bbacd510d09fd9278b7edcd25fc5ae9adfba3b6e040e8d3b71b21806"
        ),
        "4c9c95bca3508c24b1d0b1559c83ef5b04445cc4581c8e86d8224eddd09f11d7": (
            "993c6ad11c4c29da9a56f7691fd0ff8d732e49de6250b6c2e80003ff4629a175"
        ),
    }
    for point, result in cases.items():
        assert cpace.scalar_mult_vfy(S, h(point)).hex() == result


def test_pairing_vectors_from_protocol_spec() -> None:
    ci = channel_id(fp_a=b"\x22" * 32, fp_h=b"\x11" * 32)
    sid = b"\x33" * 16 + b"\x44" * 16
    app = cpace.Initiator(b"123456", ci, sid, YA)
    host = cpace.Responder(b"123456", ci, sid, YB)
    assert app.share.hex() == "e24d31e426bf9408f4bfb8fe645717070c14fab4df616e87e6901e4273659228"
    assert host.share.hex() == "9ddac6e303cd71983326182d09d6cd31111fbeb0e437a92a4074223c86ef992f"
    tag_b = host.respond(app.share)
    assert tag_b.hex().startswith("0bc297cac1d187b5a2067f1ab93ce5e8")
    tag_a = app.finish(host.share, tag_b)
    assert tag_a is not None and tag_a.hex().startswith("a177321f81114e1b08931bf9ef9e4274")
    assert host.verify(tag_a)


def test_wrong_code_fails_on_both_sides() -> None:
    ci, sid = channel_id(b"a" * 32, b"h" * 32), b"s" * 32
    app = cpace.Initiator(b"123457", ci, sid)
    host = cpace.Responder(b"123456", ci, sid)
    tag_b = host.respond(app.share)
    assert app.finish(host.share, tag_b) is None
    assert not host.verify(cpace.confirmation_tag(sid, app.isk, app.share))
