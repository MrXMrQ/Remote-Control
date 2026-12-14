"""Host settings: on/off switches shown in the tray menu and the window."""

from collections.abc import Callable
from dataclasses import dataclass


@dataclass(frozen=True, slots=True)
class Setting:
    """One switch. `get` and `set` may be called from any thread."""

    key: str
    label: str
    hint: str
    get: Callable[[], bool]
    set: Callable[[bool], None]
