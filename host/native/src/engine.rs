//! Input thread: receives motion packets and injects input.
//!
//! The thread owns all state. Python talks to it only through a channel, so
//! the hot path never waits for a lock or for the GIL.

use std::collections::VecDeque;
use std::io;
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr, UdpSocket};
use std::sync::Arc;
use std::sync::Mutex;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::mpsc::{self, Receiver, Sender};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use crate::keys::Key;
use crate::packet::{self, Cipher, PacketError};
use crate::sink::{Button, InputSink};
use crate::tracker::{Config, Tracker};

/// A button waits at most this long for the motion packet it follows.
const BUTTON_WAIT: Duration = Duration::from_millis(50);
/// After a rekey, packets of the old session are accepted this long.
const OLD_SESSION_GRACE: Duration = Duration::from_secs(1);
/// Upper bound for how long the thread sleeps without packets or commands.
const IDLE_TICK: Duration = Duration::from_millis(10);

/// Down, up, or both at once (click, key press).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ButtonAction {
    Down,
    Up,
    Click,
}

/// Input from the control channel. Applied in the order it was sent.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Action {
    Button(Button, ButtonAction),
    Key(Key, ButtonAction),
    /// Presses keys in order and releases them in reverse order.
    Combo(Vec<Key>),
    Text(String),
}

pub enum Command {
    SetSession {
        id: u32,
        key: [u8; 32],
    },
    EndSession,
    /// `after` is the motion packet the action waits for, 0 for none.
    Input {
        action: Action,
        after: u32,
    },
    Configure(Config),
    Stop,
}

/// Counters, readable from any thread.
#[derive(Debug, Default)]
pub struct Stats {
    pub received: AtomicU64,
    pub applied: AtomicU64,
    pub malformed: AtomicU64,
    pub unknown_session: AtomicU64,
    pub replayed: AtomicU64,
    pub auth_failed: AtomicU64,
}

impl Stats {
    pub fn snapshot(&self) -> [(&'static str, u64); 6] {
        let get = |c: &AtomicU64| c.load(Ordering::Relaxed);
        [
            ("received", get(&self.received)),
            ("applied", get(&self.applied)),
            ("malformed", get(&self.malformed)),
            ("unknown_session", get(&self.unknown_session)),
            ("replayed", get(&self.replayed)),
            ("auth_failed", get(&self.auth_failed)),
        ]
    }
}

fn bump(counter: &AtomicU64) {
    counter.fetch_add(1, Ordering::Relaxed);
}

/// Handle to the input thread. Stops the thread when dropped.
pub struct Engine {
    commands: Sender<Command>,
    waker: UdpSocket,
    local_addr: SocketAddr,
    stats: Arc<Stats>,
    thread: Mutex<Option<JoinHandle<()>>>,
}

impl Engine {
    pub fn start(addr: SocketAddr, sink: Box<dyn InputSink>) -> io::Result<Self> {
        let socket = UdpSocket::bind(addr)?;
        socket.set_read_timeout(Some(IDLE_TICK))?;
        let local_addr = socket.local_addr()?;
        let waker = UdpSocket::bind(SocketAddr::new(loopback(local_addr.ip()), 0))?;
        waker.connect(SocketAddr::new(
            reachable(local_addr.ip()),
            local_addr.port(),
        ))?;

        let (commands, receiver) = mpsc::channel();
        let stats = Arc::new(Stats::default());
        let thread_stats = Arc::clone(&stats);
        let thread = thread::Builder::new()
            .name("rc-input".into())
            .spawn(move || Worker::new(sink, thread_stats).run(&socket, &receiver))?;

        Ok(Self {
            commands,
            waker,
            local_addr,
            stats,
            thread: Mutex::new(Some(thread)),
        })
    }

    pub fn local_addr(&self) -> SocketAddr {
        self.local_addr
    }

    pub fn stats(&self) -> &Stats {
        &self.stats
    }

    /// Queues a command and wakes the thread, so it does not wait for the idle tick.
    pub fn send(&self, command: Command) {
        if self.commands.send(command).is_ok() {
            // An empty datagram only wakes the thread; it is never counted.
            let _ = self.waker.send(&[]);
        }
    }

    pub fn stop(&self) {
        let handle = self.thread.lock().unwrap_or_else(|e| e.into_inner()).take();
        if let Some(handle) = handle {
            self.send(Command::Stop);
            let _ = handle.join();
        }
    }
}

impl Drop for Engine {
    fn drop(&mut self) {
        self.stop();
    }
}

fn loopback(ip: IpAddr) -> IpAddr {
    match ip {
        IpAddr::V4(_) => IpAddr::V4(Ipv4Addr::LOCALHOST),
        IpAddr::V6(_) => IpAddr::V6(Ipv6Addr::LOCALHOST),
    }
}

fn reachable(ip: IpAddr) -> IpAddr {
    if ip.is_unspecified() {
        loopback(ip)
    } else {
        ip
    }
}

struct Session {
    id: u32,
    cipher: Cipher,
    tracker: Tracker,
}

struct Pending {
    action: Action,
    after: u32,
    since: Instant,
}

struct Worker {
    sink: Box<dyn InputSink>,
    stats: Arc<Stats>,
    config: Config,
    session: Option<Session>,
    previous: Option<(Session, Instant)>,
    pending: VecDeque<Pending>,
    held: [bool; 3],
    held_keys: Vec<Key>,
}

impl Worker {
    fn new(sink: Box<dyn InputSink>, stats: Arc<Stats>) -> Self {
        Self {
            sink,
            stats,
            config: Config::default(),
            session: None,
            previous: None,
            pending: VecDeque::new(),
            held: [false; 3],
            held_keys: Vec::new(),
        }
    }

    fn run(mut self, socket: &UdpSocket, commands: &Receiver<Command>) {
        raise_priority();
        // Larger than a packet, so oversized datagrams are seen and dropped.
        let mut buf = [0u8; 128];
        loop {
            while let Ok(command) = commands.try_recv() {
                if !self.handle(command) {
                    self.release_all();
                    return;
                }
            }
            // Errors (timeouts, ICMP resets on Windows) only mean: no packet now.
            if let Ok(len) = socket.recv(&mut buf)
                && len > 0
            {
                self.packet(&buf[..len]);
            }
            self.flush_buttons(Instant::now());
        }
    }

    /// Returns false when the thread should stop.
    fn handle(&mut self, command: Command) -> bool {
        match command {
            Command::SetSession { id, key } => {
                let new = Session {
                    id,
                    cipher: Cipher::new(&key),
                    tracker: Tracker::default(),
                };
                self.previous = self.session.replace(new).map(|old| (old, Instant::now()));
            }
            Command::EndSession => {
                // Buttons sent before the end still apply in order; waiting ones are dropped.
                self.flush_buttons(Instant::now());
                self.session = None;
                self.previous = None;
                self.pending.clear();
                self.release_all();
            }
            Command::Input { action, after } => {
                self.pending.push_back(Pending {
                    action,
                    after,
                    since: Instant::now(),
                });
                self.flush_buttons(Instant::now());
            }
            Command::Configure(config) => self.config = config,
            Command::Stop => return false,
        }
        true
    }

    fn packet(&mut self, buf: &[u8]) {
        bump(&self.stats.received);
        let header = match packet::parse_header(buf) {
            Ok(header) => header,
            Err(_) => return bump(&self.stats.malformed),
        };

        if let Some((_, since)) = &self.previous
            && since.elapsed() > OLD_SESSION_GRACE
        {
            self.previous = None;
        }
        let session = match (&mut self.session, &mut self.previous) {
            (Some(s), _) if s.id == header.session_id => s,
            (_, Some((s, _))) if s.id == header.session_id => s,
            _ => return bump(&self.stats.unknown_session),
        };

        if !session.tracker.is_new(header.seq) {
            return bump(&self.stats.replayed);
        }
        let motion = match session.cipher.open(buf, &header) {
            Ok(motion) => motion,
            Err(PacketError::Auth | PacketError::Malformed) => {
                return bump(&self.stats.auth_failed);
            }
        };

        let out = session.tracker.apply(header.seq, &motion, &self.config);
        if out.dx != 0 || out.dy != 0 {
            self.sink.move_by(out.dx, out.dy);
        }
        if out.wheel != 0 || out.hwheel != 0 {
            self.sink.wheel(out.wheel, out.hwheel);
        }
        bump(&self.stats.applied);
    }

    /// Applies actions in order, each once its motion packet arrived or it waited long enough.
    /// An action never overtakes an earlier one, so modifiers and clicks stay in order.
    fn flush_buttons(&mut self, now: Instant) {
        let applied = self.session.as_ref().map_or(0, |s| s.tracker.last_seq());
        while let Some(next) = self.pending.front() {
            if next.after > applied && now.duration_since(next.since) < BUTTON_WAIT {
                break;
            }
            let Pending { action, .. } = self.pending.pop_front().expect("front exists");
            self.apply(action);
        }
    }

    fn apply(&mut self, action: Action) {
        match action {
            Action::Button(button, ButtonAction::Down) => self.set_button(button, true),
            Action::Button(button, ButtonAction::Up) => self.set_button(button, false),
            Action::Button(button, ButtonAction::Click) => {
                self.set_button(button, true);
                self.set_button(button, false);
            }
            Action::Key(key, ButtonAction::Down) => self.set_key(key, true),
            Action::Key(key, ButtonAction::Up) => self.set_key(key, false),
            Action::Key(key, ButtonAction::Click) => {
                self.set_key(key, true);
                self.set_key(key, false);
            }
            Action::Combo(keys) => {
                for &key in &keys {
                    self.set_key(key, true);
                }
                for &key in keys.iter().rev() {
                    self.set_key(key, false);
                }
            }
            Action::Text(text) => self.sink.text(&text),
        }
    }

    fn set_button(&mut self, button: Button, down: bool) {
        self.held[button.index()] = down;
        self.sink.button(button, down);
    }

    fn set_key(&mut self, key: Key, down: bool) {
        self.held_keys.retain(|&held| held != key);
        if down {
            self.held_keys.push(key);
        }
        self.sink.key(key, down);
    }

    /// Releases held buttons and keys, so a lost connection never leaves one pressed.
    fn release_all(&mut self) {
        for button in Button::ALL {
            if self.held[button.index()] {
                self.set_button(button, false);
            }
        }
        while let Some(key) = self.held_keys.pop() {
            self.sink.key(key, false);
        }
    }
}

/// Registers the thread with MMCSS, so Windows schedules it ahead of normal work.
fn raise_priority() {
    #[cfg(windows)]
    {
        use windows_sys::Win32::System::Threading::AvSetMmThreadCharacteristicsW;
        let task: Vec<u16> = "Games\0".encode_utf16().collect();
        let mut index = 0u32;
        // SAFETY: `task` is a NUL terminated UTF-16 string that outlives the call.
        // The handle is released by Windows when the thread ends.
        unsafe {
            AvSetMmThreadCharacteristicsW(task.as_ptr(), &mut index);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::packet::Motion;

    #[derive(Debug, Clone, PartialEq, Eq)]
    enum Event {
        Move(i32, i32),
        Wheel(i32, i32),
        Button(Button, bool),
        Key(u16, bool),
        Text(String),
    }

    #[derive(Clone, Default)]
    struct Recorder(Arc<Mutex<Vec<Event>>>);

    impl InputSink for Recorder {
        fn move_by(&mut self, dx: i32, dy: i32) {
            self.0.lock().unwrap().push(Event::Move(dx, dy));
        }
        fn wheel(&mut self, vertical: i32, horizontal: i32) {
            self.0
                .lock()
                .unwrap()
                .push(Event::Wheel(vertical, horizontal));
        }
        fn button(&mut self, button: Button, down: bool) {
            self.0.lock().unwrap().push(Event::Button(button, down));
        }
        fn key(&mut self, key: Key, down: bool) {
            self.0.lock().unwrap().push(Event::Key(key.scan, down));
        }
        fn text(&mut self, text: &str) {
            self.0.lock().unwrap().push(Event::Text(text.into()));
        }
    }

    fn button(button: Button, action: ButtonAction, after: u32) -> Command {
        Command::Input {
            action: Action::Button(button, action),
            after,
        }
    }

    fn key(code: &str, action: ButtonAction) -> Command {
        Command::Input {
            action: Action::Key(crate::keys::lookup(code).unwrap(), action),
            after: 0,
        }
    }

    const KEY: [u8; 32] = [7; 32];

    struct Harness {
        engine: Engine,
        events: Recorder,
        client: UdpSocket,
        cipher: Cipher,
    }

    impl Harness {
        fn new() -> Self {
            let events = Recorder::default();
            let engine =
                Engine::start("127.0.0.1:0".parse().unwrap(), Box::new(events.clone())).unwrap();
            engine.send(Command::SetSession { id: 1, key: KEY });
            let client = UdpSocket::bind("127.0.0.1:0").unwrap();
            client.connect(engine.local_addr()).unwrap();
            Self {
                engine,
                events,
                client,
                cipher: Cipher::new(&KEY),
            }
        }

        fn send(&self, session: u32, seq: u32, x_dp: i32) {
            let motion = Motion {
                x: x_dp * 256,
                ..Motion::default()
            };
            self.client
                .send(&self.cipher.seal(session, seq, &motion))
                .unwrap();
        }

        fn wait_for(&self, check: impl Fn(&[Event]) -> bool) -> Vec<Event> {
            let deadline = Instant::now() + Duration::from_secs(2);
            loop {
                let events = self.events.0.lock().unwrap().clone();
                if check(&events) || Instant::now() > deadline {
                    return events;
                }
                thread::sleep(Duration::from_millis(2));
            }
        }

        fn wait_until(&self, check: impl Fn() -> bool) -> bool {
            let deadline = Instant::now() + Duration::from_secs(2);
            while !check() {
                if Instant::now() > deadline {
                    return false;
                }
                thread::sleep(Duration::from_millis(2));
            }
            true
        }

        fn count(&self, name: &str) -> u64 {
            self.engine
                .stats()
                .snapshot()
                .iter()
                .find(|(n, _)| *n == name)
                .unwrap()
                .1
        }
    }

    #[test]
    fn applies_motion_and_drops_bad_packets() {
        let h = Harness::new();
        h.send(1, 1, 10);
        h.send(1, 1, 10); // replay
        h.send(2, 2, 10); // unknown session
        h.client.send(&[1, 2, 3]).unwrap(); // malformed
        let mut forged = h.cipher.seal(1, 3, &Motion::default());
        forged[20] ^= 1;
        h.client.send(&forged).unwrap();
        h.send(1, 4, 20);

        let events = h.wait_for(|e| e.len() >= 2);
        assert_eq!(events, vec![Event::Move(15, 0), Event::Move(15, 0)]);
        assert_eq!(h.count("applied"), 2);
        assert_eq!(h.count("replayed"), 1);
        assert_eq!(h.count("unknown_session"), 1);
        assert_eq!(h.count("malformed"), 1);
        assert_eq!(h.count("auth_failed"), 1);
    }

    #[test]
    fn click_waits_for_its_motion() {
        let h = Harness::new();
        h.engine.send(button(Button::Left, ButtonAction::Click, 1));
        thread::sleep(Duration::from_millis(5));
        h.send(1, 1, 10);
        let events = h.wait_for(|e| e.len() >= 3);
        assert_eq!(
            events,
            vec![
                Event::Move(15, 0),
                Event::Button(Button::Left, true),
                Event::Button(Button::Left, false)
            ]
        );
    }

    #[test]
    fn click_is_applied_when_motion_is_lost() {
        let h = Harness::new();
        h.engine.send(button(Button::Right, ButtonAction::Click, 9));
        let events = h.wait_for(|e| e.len() >= 2);
        assert_eq!(
            events,
            vec![
                Event::Button(Button::Right, true),
                Event::Button(Button::Right, false)
            ]
        );
    }

    #[test]
    fn ending_session_releases_held_buttons() {
        let h = Harness::new();
        h.engine.send(button(Button::Left, ButtonAction::Down, 0));
        h.engine.send(key("ShiftLeft", ButtonAction::Down));
        h.engine.send(Command::EndSession);
        let events = h.wait_for(|e| e.len() >= 4);
        assert_eq!(
            events,
            vec![
                Event::Button(Button::Left, true),
                Event::Key(0x2A, true),
                Event::Button(Button::Left, false),
                Event::Key(0x2A, false),
            ]
        );
        h.send(1, 1, 10);
        assert!(h.wait_until(|| h.count("unknown_session") == 1));
    }

    #[test]
    fn rekey_accepts_old_session_briefly() {
        let h = Harness::new();
        h.engine.send(Command::SetSession { id: 2, key: KEY });
        h.send(1, 1, 10);
        h.send(2, 1, 10);
        let events = h.wait_for(|e| e.len() >= 2);
        assert_eq!(events.len(), 2);
    }

    #[test]
    fn modifier_waits_for_click_before_it() {
        let h = Harness::new();
        // Ctrl + click: the click waits for motion 1, the key release must not overtake it.
        h.engine.send(key("ControlLeft", ButtonAction::Down));
        h.engine.send(button(Button::Left, ButtonAction::Click, 1));
        h.engine.send(key("ControlLeft", ButtonAction::Up));
        thread::sleep(Duration::from_millis(5));
        h.send(1, 1, 10);
        let events = h.wait_for(|e| e.len() >= 5);
        assert_eq!(
            events,
            vec![
                Event::Key(0x1D, true),
                Event::Move(15, 0),
                Event::Button(Button::Left, true),
                Event::Button(Button::Left, false),
                Event::Key(0x1D, false),
            ]
        );
    }

    #[test]
    fn combo_releases_in_reverse_and_text_passes_through() {
        let h = Harness::new();
        let keys = ["ControlLeft", "KeyC"].map(|c| crate::keys::lookup(c).unwrap());
        h.engine.send(Command::Input {
            action: Action::Combo(keys.to_vec()),
            after: 0,
        });
        h.engine.send(Command::Input {
            action: Action::Text("Hallo ä".into()),
            after: 0,
        });
        let events = h.wait_for(|e| e.len() >= 5);
        assert_eq!(
            events,
            vec![
                Event::Key(0x1D, true),
                Event::Key(0x2E, true),
                Event::Key(0x2E, false),
                Event::Key(0x1D, false),
                Event::Text("Hallo ä".into()),
            ]
        );
    }
}
