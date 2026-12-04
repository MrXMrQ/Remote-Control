//! Native input engine of the host.
//!
//! Runs the input path without the Python GIL: UDP receive, decryption and
//! `SendInput` on a dedicated thread. See `docs/ARCHITECTURE.md` and the
//! wire format in `docs/PROTOCOL.md`.

pub mod engine;
pub mod packet;
pub mod sink;
pub mod tracker;

use std::collections::HashMap;
use std::net::{IpAddr, SocketAddr};

use pyo3::exceptions::{PyOSError, PyValueError};
use pyo3::prelude::*;

use engine::{ButtonAction, Command, Engine};
use packet::{Cipher, Motion};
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
        let action = match action {
            "down" => ButtonAction::Down,
            "up" => ButtonAction::Up,
            "click" => ButtonAction::Click,
            _ => return Err(PyValueError::new_err("action must be down, up or click")),
        };
        self.inner.send(Command::Button {
            button,
            action,
            after,
        });
        Ok(())
    }

    /// Pointer settings, ranges as in `pointer.settings`.
    #[pyo3(signature = (sensitivity = 1.0, scroll_speed = 1.0, natural_scroll = true))]
    fn configure(&self, sensitivity: f32, scroll_speed: f32, natural_scroll: bool) -> PyResult<()> {
        check_range("sensitivity", sensitivity, 0.1, 5.0)?;
        check_range("scroll_speed", scroll_speed, 0.1, 5.0)?;
        self.inner.send(Command::Configure(Config {
            sensitivity,
            scroll_speed,
            natural_scroll,
        }));
        Ok(())
    }

    /// Packet counters since start.
    fn stats(&self) -> HashMap<&'static str, u64> {
        self.inner.stats().snapshot().into_iter().collect()
    }

    /// Stops the thread and releases held buttons. Called on drop as well.
    fn stop(&self, py: Python<'_>) {
        py.detach(|| self.inner.stop());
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
