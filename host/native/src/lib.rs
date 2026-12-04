//! Native input engine of the host.
//!
//! Runs the input path without the Python GIL: UDP receive, decryption,
//! jitter buffer, acceleration curve, input loop and `SendInput`.
//! See `docs/ARCHITECTURE.md`.

use pyo3::prelude::*;

/// Version of the native engine. Matches the host version.
pub const VERSION: &str = env!("CARGO_PKG_VERSION");

/// Returns the version of the native engine.
#[pyfunction]
fn version() -> &'static str {
    VERSION
}

#[pymodule]
fn rc_input(m: &Bound<'_, PyModule>) -> PyResult<()> {
    m.add_function(wrap_pyfunction!(version, m)?)?;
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
