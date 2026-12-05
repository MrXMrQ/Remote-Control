from remote_control import __version__, rc_input
from remote_control.app import main


def test_native_version_matches_package() -> None:
    assert rc_input.version() == __version__


def test_main_exits_cleanly() -> None:
    assert main(["--check"]) == 0
