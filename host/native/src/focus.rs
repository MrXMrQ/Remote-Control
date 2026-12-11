//! Watches the keyboard focus: reports whether a text field on the PC has the focus.
//!
//! Windows sends a WinEvent for every focus change; the watcher then asks UI Automation what
//! the focused element is. Runs on its own thread and only while someone watches, so it costs
//! nothing otherwise.

use std::io;

#[cfg(windows)]
type Callback = Box<dyn Fn(bool) + Send>;

/// Calls the callback on its own thread with `true` when a text field gets the focus and
/// `false` when it loses it. Once right after the start with the current state, then on
/// changes only. Stops when dropped.
pub struct FocusWatcher {
    #[cfg(windows)]
    inner: Option<imp::Running>,
}

impl FocusWatcher {
    pub fn start(callback: impl Fn(bool) + Send + 'static) -> io::Result<Self> {
        #[cfg(windows)]
        {
            Ok(Self {
                inner: Some(imp::Running::start(Box::new(callback))?),
            })
        }
        #[cfg(not(windows))]
        {
            // No focus information on other systems: report "no text field" once.
            callback(false);
            Ok(Self {})
        }
    }

    pub fn stop(&mut self) {
        #[cfg(windows)]
        if let Some(running) = self.inner.take() {
            running.stop();
        }
    }
}

impl Drop for FocusWatcher {
    fn drop(&mut self) {
        self.stop();
    }
}

#[cfg(windows)]
mod imp {
    use std::cell::RefCell;
    use std::io;
    use std::sync::mpsc;
    use std::thread::JoinHandle;

    use windows::Win32::Foundation::{HWND, LPARAM, WPARAM};
    use windows::Win32::System::Com::{
        CLSCTX_INPROC_SERVER, COINIT_MULTITHREADED, CoCreateInstance, CoInitializeEx,
        CoUninitialize,
    };
    use windows::Win32::System::Threading::GetCurrentThreadId;
    use windows::Win32::UI::Accessibility::{
        CUIAutomation, HWINEVENTHOOK, IUIAutomation, IUIAutomationElement,
        IUIAutomationValuePattern, SetWinEventHook, UIA_DocumentControlTypeId,
        UIA_EditControlTypeId, UIA_ValuePatternId, UnhookWinEvent,
    };
    use windows::Win32::UI::WindowsAndMessaging::{
        DispatchMessageW, EVENT_OBJECT_FOCUS, GetMessageW, MSG, PM_NOREMOVE, PeekMessageW,
        PostThreadMessageW, WINEVENT_OUTOFCONTEXT, WINEVENT_SKIPOWNPROCESS, WM_QUIT,
    };

    use super::Callback;

    struct State {
        automation: IUIAutomation,
        callback: Callback,
        last: Option<bool>,
    }

    thread_local! {
        static STATE: RefCell<Option<State>> = const { RefCell::new(None) };
    }

    pub struct Running {
        thread_id: u32,
        thread: JoinHandle<()>,
    }

    impl Running {
        pub fn start(callback: Callback) -> io::Result<Self> {
            let (started, result) = mpsc::channel();
            let thread = std::thread::Builder::new()
                .name("rc-focus".into())
                .spawn(move || run(callback, started))?;
            match result.recv() {
                Ok(Ok(thread_id)) => Ok(Self { thread_id, thread }),
                Ok(Err(e)) => {
                    let _ = thread.join();
                    Err(e)
                }
                Err(_) => Err(io::Error::other("focus thread ended")),
            }
        }

        pub fn stop(self) {
            // SAFETY: posting to a thread id is always safe; a dead thread just fails.
            unsafe {
                let _ = PostThreadMessageW(self.thread_id, WM_QUIT, WPARAM(0), LPARAM(0));
            }
            let _ = self.thread.join();
        }
    }

    fn run(callback: Callback, started: mpsc::Sender<io::Result<u32>>) {
        // SAFETY: COM and the hook live on this thread only and are released before it ends.
        unsafe {
            // Multithreaded apartment: UI Automation calls then never dispatch messages
            // while they wait, so the hook cannot run while a check is in progress.
            if let Err(e) = CoInitializeEx(None, COINIT_MULTITHREADED).ok() {
                let _ = started.send(Err(io::Error::other(e)));
                return;
            }
            let automation: IUIAutomation =
                match CoCreateInstance(&CUIAutomation, None, CLSCTX_INPROC_SERVER) {
                    Ok(automation) => automation,
                    Err(e) => {
                        let _ = started.send(Err(io::Error::other(e)));
                        CoUninitialize();
                        return;
                    }
                };
            STATE.with(|state| {
                *state.borrow_mut() = Some(State {
                    automation,
                    callback,
                    last: None,
                })
            });
            let hook = SetWinEventHook(
                EVENT_OBJECT_FOCUS,
                EVENT_OBJECT_FOCUS,
                None,
                Some(on_focus),
                0,
                0,
                WINEVENT_OUTOFCONTEXT | WINEVENT_SKIPOWNPROCESS,
            );
            if hook.is_invalid() {
                let _ = started.send(Err(io::Error::other("SetWinEventHook failed")));
            } else {
                // Creates the message queue, so the WM_QUIT from stop() cannot get lost.
                let mut msg = MSG::default();
                let _ = PeekMessageW(&mut msg, None, 0, 0, PM_NOREMOVE);
                let _ = started.send(Ok(GetCurrentThreadId()));
                check();
                while GetMessageW(&mut msg, None, 0, 0).as_bool() {
                    DispatchMessageW(&msg);
                }
                let _ = UnhookWinEvent(hook);
            }
            // COM objects must be released before COM shuts down on this thread.
            STATE.with(|state| state.borrow_mut().take());
            CoUninitialize();
        }
    }

    unsafe extern "system" fn on_focus(
        _hook: HWINEVENTHOOK,
        _event: u32,
        _hwnd: HWND,
        _object: i32,
        _child: i32,
        _thread: u32,
        _time: u32,
    ) {
        check();
    }

    /// Asks for the focused element and reports a change.
    fn check() {
        STATE.with(|state| {
            let Ok(mut state) = state.try_borrow_mut() else {
                return;
            };
            let Some(state) = state.as_mut() else {
                return;
            };
            // SAFETY: plain COM calls on an initialized UI Automation object.
            let editable = unsafe { state.automation.GetFocusedElement() }
                .map(|element| is_editable(&element))
                .unwrap_or(false);
            if state.last != Some(editable) {
                state.last = Some(editable);
                (state.callback)(editable);
            }
        });
    }

    /// A text field: an edit control, or a document that takes text input (e.g. an editor).
    /// A web page is a read only document and does not count.
    fn is_editable(element: &IUIAutomationElement) -> bool {
        // SAFETY: plain COM calls on a valid element.
        unsafe {
            let Ok(kind) = element.CurrentControlType() else {
                return false;
            };
            let read_only = element
                .GetCurrentPatternAs::<IUIAutomationValuePattern>(UIA_ValuePatternId)
                .ok()
                .map(|value| value.CurrentIsReadOnly().map_or(true, |r| r.as_bool()));
            if kind == UIA_EditControlTypeId {
                read_only != Some(true)
            } else if kind == UIA_DocumentControlTypeId {
                read_only == Some(false)
            } else {
                false
            }
        }
    }
}
