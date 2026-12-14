//! Native input engine of the host.
//!
//! Runs the input path without the Python GIL: UDP receive, decryption and
//! `SendInput` on a dedicated thread. See `docs/ARCHITECTURE.md` and the
//! wire format in `docs/PROTOCOL.md`.

pub mod engine;
pub mod focus;
pub mod keys;
pub mod packet;
pub mod playout;
pub mod sink;
pub mod timer;
pub mod tracker;

use std::collections::HashMap;
use std::net::{IpAddr, SocketAddr};
use std::sync::Mutex;

use pyo3::exceptions::{PyOSError, PyValueError};
use pyo3::prelude::*;

use engine::{Action, ButtonAction, Command, Engine};
use focus::FocusWatcher;
use keys::Key;
use packet::{Cipher, Motion};
use playout::Delay;
use sink::{Button, NullSink, system_sink};
use tracker::Config;

/// Version of the native engine. Matches the host version.
pub const VERSION: &str = env!("CARGO_PKG_VERSION");

/// Returns the version of the native engine.
#[pyfunction]
fn version() -> &'static str {
    VERSION
}

fn key_from(key: &[u8]) -> PyResult<[u8; 32]> {
    key.try_into()
        .map_err(|_| PyValueError::new_err("key must be 32 bytes"))
}

fn parse_action(action: &str, press: &str) -> PyResult<ButtonAction> {
    match action {
        "down" => Ok(ButtonAction::Down),
        "up" => Ok(ButtonAction::Up),
        a if a == press => Ok(ButtonAction::Click),
        _ => Err(PyValueError::new_err(format!(
            "action must be down, up or {press}"
        ))),
    }
}

fn parse_key(code: &str) -> PyResult<Key> {
    keys::lookup(code).ok_or_else(|| PyValueError::new_err(format!("unknown key code {code}")))
}

/// Longest text accepted by `keyboard.text`, in characters.
const MAX_TEXT: usize = 4096;

fn check_range(name: &str, value: f32, min: f32, max: f32) -> PyResult<()> {
    if (min..=max).contains(&value) {
        Ok(())
    } else {
        Err(PyValueError::new_err(format!(
            "{name} must be between {min} and {max}"
        )))
    }
}

/// Input thread. Receives motion packets on a UDP port and injects input.
#[pyclass(name = "Engine", module = "remote_control.rc_input", frozen)]
struct PyEngine {
    inner: Engine,
}

#[pymethods]
impl PyEngine {
    #[new]
    #[pyo3(signature = (host = "0.0.0.0", port = 47820, dry_run = false))]
    fn new(host: &str, port: u16, dry_run: bool) -> PyResult<Self> {
        let ip: IpAddr = host
            .parse()
            .map_err(|_| PyValueError::new_err("invalid host address"))?;
        let sink = if dry_run {
            Box::new(NullSink)
        } else {
            system_sink()
        };
        let inner = Engine::start(SocketAddr::new(ip, port), sink)
            .map_err(|e| PyOSError::new_err(e.to_string()))?;
        Ok(Self { inner })
    }

    /// UDP port the engine listens on. Useful when started with port 0.
    #[getter]
    fn port(&self) -> u16 {
        self.inner.local_addr().port()
    }

    /// Starts a session or replaces it (rekey). Packets of the old session
    /// are accepted for one more second.
    fn set_session(&self, session_id: u32, key: &[u8]) -> PyResult<()> {
        if session_id == 0 {
            return Err(PyValueError::new_err("session_id must not be 0"));
        }
        self.inner.send(Command::SetSession {
            id: session_id,
            key: key_from(key)?,
        });
        Ok(())
    }

    /// Ends the session and releases all held buttons.
    fn end_session(&self) {
        self.inner.send(Command::EndSession);
    }

    /// Mouse button, applied after motion packet `after` (`pointer.button`).
    #[pyo3(signature = (button, action, after = 0))]
    fn button(&self, button: &str, action: &str, after: u32) -> PyResult<()> {
        let button = match button {
            "left" => Button::Left,
            "right" => Button::Right,
            "middle" => Button::Middle,
            _ => {
                return Err(PyValueError::new_err(
                    "button must be left, right or middle",
                ));
            }
        };
        let action = parse_action(action, "click")?;
        self.inner.send(Command::Input {
            action: Action::Button(button, action),
            after,
        });
        Ok(())
    }

    /// Single key by `KeyboardEvent.code` (`keyboard.key`). Action `down`, `up` or `press`.
    fn key(&self, code: &str, action: &str) -> PyResult<()> {
        let action = Action::Key(parse_key(code)?, parse_action(action, "press")?);
        self.inner.send(Command::Input { action, after: 0 });
        Ok(())
    }

    /// Presses keys in order and releases them in reverse order (`keyboard.combo`).
    fn combo(&self, codes: Vec<String>) -> PyResult<()> {
        if codes.is_empty() {
            return Err(PyValueError::new_err("combo needs at least one key"));
        }
        let keys = codes
            .iter()
            .map(|c| parse_key(c))
            .collect::<PyResult<Vec<_>>>()?;
        self.inner.send(Command::Input {
            action: Action::Combo(keys),
            after: 0,
        });
        Ok(())
    }

    /// Types text as Unicode input (`keyboard.text`).
    fn text(&self, text: String) -> PyResult<()> {
        if text.chars().count() > MAX_TEXT {
            return Err(PyValueError::new_err(format!(
                "text is longer than {MAX_TEXT} characters"
            )));
        }
        self.inner.send(Command::Input {
            action: Action::Text(text),
            after: 0,
        });
        Ok(())
    }

    /// Pointer settings, ranges as in `pointer.settings`.
    /// `jitter_buffer_ms` 0 is one frame, measured from the packet rate.
    #[pyo3(signature = (
        sensitivity = 1.0,
        acceleration = 1.0,
        scroll_speed = 1.0,
        natural_scroll = true,
        jitter_buffer_ms = 0,
    ))]
    fn configure(
        &self,
        sensitivity: f32,
        acceleration: f32,
        scroll_speed: f32,
        natural_scroll: bool,
        jitter_buffer_ms: u32,
    ) -> PyResult<()> {
        check_range("sensitivity", sensitivity, 0.1, 5.0)?;
        check_range("acceleration", acceleration, 0.0, 3.0)?;
        check_range("scroll_speed", scroll_speed, 0.1, 5.0)?;
        if jitter_buffer_ms > 16 {
            return Err(PyValueError::new_err(
                "jitter_buffer_ms must be between 0 and 16",
            ));
        }
        self.inner.send(Command::SetDelay(match jitter_buffer_ms {
            0 => Delay::Auto,
            ms => Delay::Fixed(ms * 1000),
        }));
        self.inner.send(Command::Configure(Config {
            sensitivity,
            acceleration,
            scroll_speed,
            natural_scroll,
        }));
        Ok(())
    }

    /// Packet and tick counters since start.
    fn stats(&self) -> HashMap<&'static str, u64> {
        self.inner.stats().snapshot().into_iter().collect()
    }

    /// Stops the thread and releases held buttons. Called on drop as well.
    fn stop(&self, py: Python<'_>) {
        py.detach(|| self.inner.stop());
    }
}

/// Watches whether a text field on the PC has the keyboard focus, see `focus.rs`.
/// `callback(editable)` runs on the watcher thread.
#[pyclass(name = "FocusWatcher", module = "remote_control.rc_input", frozen)]
struct PyFocusWatcher {
    inner: Mutex<Option<FocusWatcher>>,
}

#[pymethods]
impl PyFocusWatcher {
    #[new]
    fn new(callback: Py<PyAny>) -> PyResult<Self> {
        let watcher = FocusWatcher::start(move |editable| {
            Python::attach(|py| {
                if let Err(e) = callback.call1(py, (editable,)) {
                    e.print(py);
                }
            })
        })
        .map_err(|e| PyOSError::new_err(e.to_string()))?;
        Ok(Self {
            inner: Mutex::new(Some(watcher)),
        })
    }

    /// Stops watching. The callback is not called after this returns.
    fn stop(&self, py: Python<'_>) {
        let watcher = self.inner.lock().ok().and_then(|mut inner| inner.take());
        // Without the GIL, so a callback that waits for it can finish.
        py.detach(|| drop(watcher));
    }
}

/// Builds an encrypted motion packet as the app sends it. For tests and tools.
#[pyfunction]
#[pyo3(signature = (key, session_id, seq, x, y, scroll_x = 0, scroll_y = 0, time_us = 0))]
#[allow(clippy::too_many_arguments)]
fn seal_motion(
    key: &[u8],
    session_id: u32,
    seq: u32,
    x: i32,
    y: i32,
    scroll_x: i32,
    scroll_y: i32,
    time_us: u64,
) -> PyResult<Vec<u8>> {
    let motion = Motion {
        time_us,
        x,
        y,
        scroll_x,
        scroll_y,
    };
    Ok(Cipher::new(&key_from(key)?)
        .seal(session_id, seq, &motion)
        .to_vec())
}

#[pymodule]
fn rc_input(m: &Bound<'_, PyModule>) -> PyResult<()> {
    m.add_function(wrap_pyfunction!(version, m)?)?;
    m.add_function(wrap_pyfunction!(seal_motion, m)?)?;
    m.add_class::<PyEngine>()?;
    m.add_class::<PyFocusWatcher>()?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn version_is_set() {
        assert!(!VERSION.is_empty());
    }
}
