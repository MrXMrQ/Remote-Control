//! Key names from the W3C `KeyboardEvent.code` spec mapped to PC/AT scan codes (set 1).
//!
//! Scan codes name a key position, independent of the keyboard layout set in Windows.

/// A physical key. `extended` keys carry the 0xE0 prefix.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub struct Key {
    pub scan: u16,
    pub extended: bool,
}

const fn k(scan: u16) -> Key {
    Key {
        scan,
        extended: false,
    }
}

const fn e(scan: u16) -> Key {
    Key {
        scan,
        extended: true,
    }
}

/// Enter, used for line breaks in typed text.
pub const ENTER: Key = k(0x1C);

/// Looks up a `KeyboardEvent.code` value, e.g. `KeyA`, `Enter`, `ControlLeft`.
pub fn lookup(code: &str) -> Option<Key> {
    let key = match code {
        "KeyA" => k(0x1E),
        "KeyB" => k(0x30),
        "KeyC" => k(0x2E),
        "KeyD" => k(0x20),
        "KeyE" => k(0x12),
        "KeyF" => k(0x21),
        "KeyG" => k(0x22),
        "KeyH" => k(0x23),
        "KeyI" => k(0x17),
        "KeyJ" => k(0x24),
        "KeyK" => k(0x25),
        "KeyL" => k(0x26),
        "KeyM" => k(0x32),
        "KeyN" => k(0x31),
        "KeyO" => k(0x18),
        "KeyP" => k(0x19),
        "KeyQ" => k(0x10),
        "KeyR" => k(0x13),
        "KeyS" => k(0x1F),
        "KeyT" => k(0x14),
        "KeyU" => k(0x16),
        "KeyV" => k(0x2F),
        "KeyW" => k(0x11),
        "KeyX" => k(0x2D),
        "KeyY" => k(0x15),
        "KeyZ" => k(0x2C),
        "Digit1" => k(0x02),
        "Digit2" => k(0x03),
        "Digit3" => k(0x04),
        "Digit4" => k(0x05),
        "Digit5" => k(0x06),
        "Digit6" => k(0x07),
        "Digit7" => k(0x08),
        "Digit8" => k(0x09),
        "Digit9" => k(0x0A),
        "Digit0" => k(0x0B),
        "Escape" => k(0x01),
        "Minus" => k(0x0C),
        "Equal" => k(0x0D),
        "Backspace" => k(0x0E),
        "Tab" => k(0x0F),
        "BracketLeft" => k(0x1A),
        "BracketRight" => k(0x1B),
        "Enter" => ENTER,
        "Semicolon" => k(0x27),
        "Quote" => k(0x28),
        "Backquote" => k(0x29),
        "Backslash" => k(0x2B),
        "Comma" => k(0x33),
        "Period" => k(0x34),
        "Slash" => k(0x35),
        "IntlBackslash" => k(0x56),
        "Space" => k(0x39),
        "CapsLock" => k(0x3A),
        "F1" => k(0x3B),
        "F2" => k(0x3C),
        "F3" => k(0x3D),
        "F4" => k(0x3E),
        "F5" => k(0x3F),
        "F6" => k(0x40),
        "F7" => k(0x41),
        "F8" => k(0x42),
        "F9" => k(0x43),
        "F10" => k(0x44),
        "F11" => k(0x57),
        "F12" => k(0x58),
        "PrintScreen" => e(0x37),
        "ScrollLock" => k(0x46),
        "Insert" => e(0x52),
        "Home" => e(0x47),
        "PageUp" => e(0x49),
        "Delete" => e(0x53),
        "End" => e(0x4F),
        "PageDown" => e(0x51),
        "ArrowRight" => e(0x4D),
        "ArrowLeft" => e(0x4B),
        "ArrowDown" => e(0x50),
        "ArrowUp" => e(0x48),
        "NumLock" => k(0x45),
        "NumpadDivide" => e(0x35),
        "NumpadMultiply" => k(0x37),
        "NumpadSubtract" => k(0x4A),
        "NumpadAdd" => k(0x4E),
        "NumpadEnter" => e(0x1C),
        "Numpad1" => k(0x4F),
        "Numpad2" => k(0x50),
        "Numpad3" => k(0x51),
        "Numpad4" => k(0x4B),
        "Numpad5" => k(0x4C),
        "Numpad6" => k(0x4D),
        "Numpad7" => k(0x47),
        "Numpad8" => k(0x48),
        "Numpad9" => k(0x49),
        "Numpad0" => k(0x52),
        "NumpadDecimal" => k(0x53),
        "ContextMenu" => e(0x5D),
        "ControlLeft" => k(0x1D),
        "ShiftLeft" => k(0x2A),
        "AltLeft" => k(0x38),
        "MetaLeft" => e(0x5B),
        "ControlRight" => e(0x1D),
        "ShiftRight" => k(0x36),
        "AltRight" => e(0x38),
        "MetaRight" => e(0x5C),
        "AudioVolumeMute" => e(0x20),
        "AudioVolumeDown" => e(0x2E),
        "AudioVolumeUp" => e(0x30),
        "MediaTrackNext" => e(0x19),
        "MediaTrackPrevious" => e(0x10),
        "MediaStop" => e(0x24),
        "MediaPlayPause" => e(0x22),
        _ => return None,
    };
    Some(key)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn known_and_unknown_codes() {
        assert_eq!(lookup("KeyA"), Some(k(0x1E)));
        assert_eq!(lookup("ArrowLeft"), Some(e(0x4B)));
        assert_eq!(lookup("keya"), None);
        assert_eq!(lookup("Fn"), None);
    }
}
