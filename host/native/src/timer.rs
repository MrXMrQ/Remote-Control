//! Sleeps until a deadline with sub millisecond precision, for the 1 kHz input loop.
//!
//! Windows: high resolution waitable timer (Windows 10 1803 and later), without
//! raising the system wide timer resolution. Elsewhere `thread::sleep`, which is
//! precise enough for tests.

use std::time::Instant;

pub struct Timer {
    #[cfg(windows)]
    handle: windows_sys::Win32::Foundation::HANDLE,
}

// SAFETY: the timer handle is owned by this struct and may be used from any thread.
#[cfg(windows)]
unsafe impl Send for Timer {}

impl Timer {
    pub fn new() -> Self {
        #[cfg(windows)]
        {
            use windows_sys::Win32::System::Threading::{
                CREATE_WAITABLE_TIMER_HIGH_RESOLUTION, CreateWaitableTimerExW, TIMER_ALL_ACCESS,
            };
            // SAFETY: null attributes and name are allowed. A null handle is handled in `sleep_until`.
            let mut handle = unsafe {
                CreateWaitableTimerExW(
                    std::ptr::null(),
                    std::ptr::null(),
                    CREATE_WAITABLE_TIMER_HIGH_RESOLUTION,
                    TIMER_ALL_ACCESS,
                )
            };
            if handle.is_null() {
                // Older Windows: normal timer, about 1 ms coarser.
                // SAFETY: as above.
                handle = unsafe {
                    CreateWaitableTimerExW(std::ptr::null(), std::ptr::null(), 0, TIMER_ALL_ACCESS)
                };
            }
            Self { handle }
        }
        #[cfg(not(windows))]
        {
            Self {}
        }
    }

    /// Returns at `deadline` or right away if it has passed.
    pub fn sleep_until(&self, deadline: Instant) {
        let Some(wait) = deadline.checked_duration_since(Instant::now()) else {
            return;
        };
        #[cfg(windows)]
        {
            use windows_sys::Win32::System::Threading::{
                INFINITE, SetWaitableTimer, WaitForSingleObject,
            };
            if self.handle.is_null() {
                return std::thread::sleep(wait);
            }
            // Negative: relative time in 100 ns units.
            let due = -i64::try_from(wait.as_nanos() / 100).unwrap_or(i64::MAX);
            // SAFETY: `handle` is a valid timer handle owned by `self`, `due` outlives the call.
            unsafe {
                if SetWaitableTimer(self.handle, &due, 0, None, std::ptr::null(), 0) != 0 {
                    WaitForSingleObject(self.handle, INFINITE);
                } else {
                    std::thread::sleep(wait);
                }
            }
        }
        #[cfg(not(windows))]
        std::thread::sleep(wait);
    }
}

impl Default for Timer {
    fn default() -> Self {
        Self::new()
    }
}

#[cfg(windows)]
impl Drop for Timer {
    fn drop(&mut self) {
        if !self.handle.is_null() {
            // SAFETY: the handle was created by `new` and is closed only here.
            unsafe {
                windows_sys::Win32::Foundation::CloseHandle(self.handle);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Duration;

    #[test]
    fn sleeps_until_deadline() {
        let timer = Timer::new();
        let start = Instant::now();
        timer.sleep_until(start + Duration::from_millis(2));
        assert!(start.elapsed() >= Duration::from_millis(2));
        // A passed deadline returns at once.
        let now = Instant::now();
        timer.sleep_until(start);
        assert!(now.elapsed() < Duration::from_millis(50));
    }
}
