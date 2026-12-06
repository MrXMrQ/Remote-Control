//! Where input ends up: `SendInput` on Windows, nothing in dry runs and tests.

use crate::keys::Key;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Button {
    Left,
    Right,
    Middle,
}

impl Button {
    pub const ALL: [Button; 3] = [Button::Left, Button::Right, Button::Middle];

    pub fn index(self) -> usize {
        self as usize
    }
}

pub trait InputSink: Send {
    /// Relative pointer motion in pixels.
    fn move_by(&mut self, dx: i32, dy: i32);
    /// Wheel deltas, 120 per notch. Positive is up and right.
    fn wheel(&mut self, vertical: i32, horizontal: i32);
    fn button(&mut self, button: Button, down: bool);
    fn key(&mut self, key: Key, down: bool);
    /// Types text as Unicode input, independent of the keyboard layout. `\n` presses Enter.
    fn text(&mut self, text: &str);
}

/// Discards all input. Used for dry runs and on platforms without `SendInput`.
pub struct NullSink;

impl InputSink for NullSink {
    fn move_by(&mut self, _dx: i32, _dy: i32) {}
    fn wheel(&mut self, _vertical: i32, _horizontal: i32) {}
    fn button(&mut self, _button: Button, _down: bool) {}
    fn key(&mut self, _key: Key, _down: bool) {}
    fn text(&mut self, _text: &str) {}
}

#[cfg(windows)]
pub use windows::SendInputSink;

/// Sink used when the engine runs for real.
pub fn system_sink() -> Box<dyn InputSink> {
    #[cfg(windows)]
    {
        Box::new(SendInputSink)
    }
    #[cfg(not(windows))]
    {
        Box::new(NullSink)
    }
}

#[cfg(windows)]
mod windows {
    use super::{Button, InputSink};
    use crate::keys::{ENTER, Key};
    use windows_sys::Win32::UI::Input::KeyboardAndMouse::{
        INPUT, INPUT_0, INPUT_KEYBOARD, INPUT_MOUSE, KEYBD_EVENT_FLAGS, KEYBDINPUT,
        KEYEVENTF_EXTENDEDKEY, KEYEVENTF_KEYUP, KEYEVENTF_SCANCODE, KEYEVENTF_UNICODE,
        MOUSE_EVENT_FLAGS, MOUSEEVENTF_HWHEEL, MOUSEEVENTF_LEFTDOWN, MOUSEEVENTF_LEFTUP,
        MOUSEEVENTF_MIDDLEDOWN, MOUSEEVENTF_MIDDLEUP, MOUSEEVENTF_MOVE, MOUSEEVENTF_RIGHTDOWN,
        MOUSEEVENTF_RIGHTUP, MOUSEEVENTF_WHEEL, MOUSEINPUT, SendInput,
    };

    /// Injects input with `SendInput`. Relative motion is affected by the
    /// Windows pointer speed and "Enhance pointer precision".
    pub struct SendInputSink;

    fn mouse(flags: MOUSE_EVENT_FLAGS, dx: i32, dy: i32, data: i32) -> INPUT {
        INPUT {
            r#type: INPUT_MOUSE,
            Anonymous: INPUT_0 {
                mi: MOUSEINPUT {
                    dx,
                    dy,
                    // Wheel deltas are signed values in an unsigned field.
                    mouseData: data as u32,
                    dwFlags: flags,
                    time: 0,
                    dwExtraInfo: 0,
                },
            },
        }
    }

    fn keyboard(scan: u16, flags: KEYBD_EVENT_FLAGS) -> INPUT {
        INPUT {
            r#type: INPUT_KEYBOARD,
            Anonymous: INPUT_0 {
                ki: KEYBDINPUT {
                    wVk: 0,
                    wScan: scan,
                    dwFlags: flags,
                    time: 0,
                    dwExtraInfo: 0,
                },
            },
        }
    }

    fn scan_key(key: Key, down: bool) -> INPUT {
        let mut flags = KEYEVENTF_SCANCODE;
        if key.extended {
            flags |= KEYEVENTF_EXTENDEDKEY;
        }
        if !down {
            flags |= KEYEVENTF_KEYUP;
        }
        keyboard(key.scan, flags)
    }

    fn send(inputs: &[INPUT]) {
        // SAFETY: `inputs` is a valid slice of initialised INPUT structs and
        // the size argument matches the struct size.
        unsafe {
            SendInput(
                inputs.len() as u32,
                inputs.as_ptr(),
                size_of::<INPUT>() as i32,
            );
        }
    }

    impl InputSink for SendInputSink {
        fn move_by(&mut self, dx: i32, dy: i32) {
            send(&[mouse(MOUSEEVENTF_MOVE, dx, dy, 0)]);
        }

        fn wheel(&mut self, vertical: i32, horizontal: i32) {
            match (vertical, horizontal) {
                (0, 0) => {}
                (v, 0) => send(&[mouse(MOUSEEVENTF_WHEEL, 0, 0, v)]),
                (0, h) => send(&[mouse(MOUSEEVENTF_HWHEEL, 0, 0, h)]),
                (v, h) => send(&[
                    mouse(MOUSEEVENTF_WHEEL, 0, 0, v),
                    mouse(MOUSEEVENTF_HWHEEL, 0, 0, h),
                ]),
            }
        }

        fn button(&mut self, button: Button, down: bool) {
            let flags = match (button, down) {
                (Button::Left, true) => MOUSEEVENTF_LEFTDOWN,
                (Button::Left, false) => MOUSEEVENTF_LEFTUP,
                (Button::Right, true) => MOUSEEVENTF_RIGHTDOWN,
                (Button::Right, false) => MOUSEEVENTF_RIGHTUP,
                (Button::Middle, true) => MOUSEEVENTF_MIDDLEDOWN,
                (Button::Middle, false) => MOUSEEVENTF_MIDDLEUP,
            };
            send(&[mouse(flags, 0, 0, 0)]);
        }

        fn key(&mut self, key: Key, down: bool) {
            send(&[scan_key(key, down)]);
        }

        fn text(&mut self, text: &str) {
            // One SendInput call, so no other input lands in the middle of the text.
            let mut inputs = Vec::with_capacity(text.len() * 2);
            for c in text.chars() {
                match c {
                    '\r' => {}
                    '\n' => inputs.extend([scan_key(ENTER, true), scan_key(ENTER, false)]),
                    _ => {
                        let mut units = [0u16; 2];
                        for &unit in c.encode_utf16(&mut units).iter() {
                            inputs.push(keyboard(unit, KEYEVENTF_UNICODE));
                            inputs.push(keyboard(unit, KEYEVENTF_UNICODE | KEYEVENTF_KEYUP));
                        }
                    }
                }
            }
            send(&inputs);
        }
    }
}
