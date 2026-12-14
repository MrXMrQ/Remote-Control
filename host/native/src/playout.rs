//! Jitter buffer: plays motion back on the host clock, spread evenly over ticks.
//!
//! Wi-Fi delivers packets in bursts. Every packet carries the phone time of its
//! touch sample. The buffer maps phone time to host time and plays each sample
//! a short delay after it was taken, interpolating between samples, so a burst
//! turns back into even motion. See `docs/ARCHITECTURE.md`, mouse pipeline.

use std::collections::VecDeque;

/// How late a packet may arrive and still be played smoothly.
///
/// Playing between two samples needs the next one, so every sample waits one
/// packet interval plus this tolerance.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum Delay {
    /// One frame: the measured interval between packets.
    #[default]
    Auto,
    /// Tolerance in microseconds.
    Fixed(u32),
    /// No buffer: every packet is played as soon as it arrives.
    Off,
}

/// Upper bound for the tolerance and for the packet interval.
pub const MAX_TOLERANCE_US: i64 = 16_000;
/// A longer pause between two packets starts a new stroke.
const MAX_GAP_US: i64 = 100_000;
/// Packet interval assumed until one is measured (120 Hz).
const DEFAULT_INTERVAL_US: f32 = 8_333.0;
const MIN_INTERVAL_US: f32 = 1_000.0;
/// The clock offset rises by this share of elapsed host time (2 ms per second),
/// so it follows clock drift and lasting changes of the network delay.
const OFFSET_RISE: f64 = 0.002;
/// Samples kept at most. When full, the oldest sample is played at once.
const CAPACITY: usize = 64;

/// Integer deltas for one tick: pointer pixels and wheel units.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct Output {
    pub dx: i32,
    pub dy: i32,
    /// Positive scrolls up, like `MOUSEEVENTF_WHEEL`.
    pub wheel: i32,
    /// Positive scrolls right, like `MOUSEEVENTF_HWHEEL`.
    pub hwheel: i32,
}

/// A point of the motion curve: running totals at a phone time.
#[derive(Debug, Clone, Copy, Default)]
struct Sample {
    time: i64,
    seq: u32,
    total: [f64; 4],
}

/// Jitter buffer of one session. Does not allocate after creation.
#[derive(Debug)]
pub struct Playout {
    queue: VecDeque<Sample>,
    /// Last sample that was played completely.
    base: Sample,
    /// Sum of all pushed deltas.
    total: [f64; 4],
    /// Sum of all emitted deltas. The rest of the played position is the sub pixel remainder.
    emitted: [i64; 4],
    /// Host time minus phone time of the least delayed packet, rising slowly.
    offset: Option<f64>,
    offset_at: i64,
    /// Smoothed interval between packets, in phone time.
    interval: f32,
    last_time: Option<i64>,
    /// Played position in phone time. Never goes back.
    cursor: i64,
}

impl Default for Playout {
    fn default() -> Self {
        Self {
            queue: VecDeque::with_capacity(CAPACITY),
            base: Sample::default(),
            total: [0.0; 4],
            emitted: [0; 4],
            offset: None,
            offset_at: 0,
            interval: DEFAULT_INTERVAL_US,
            last_time: None,
            cursor: i64::MIN,
        }
    }
}

impl Playout {
    /// Adds the deltas of one packet: `[dx, dy, wheel, hwheel]` in pixels and wheel units.
    /// `phone_us` is the packet's `time_us`, `now_us` the host time it arrived.
    pub fn push(&mut self, seq: u32, phone_us: u64, now_us: i64, delta: [f32; 4]) {
        let phone = i64::try_from(phone_us).unwrap_or(i64::MAX);
        // Phone time never goes back, even if a broken clock says so.
        let time = self.last_time.map_or(phone, |last| phone.max(last));
        let gap = self.last_time.map(|last| time - last);
        self.last_time = Some(time);

        let measured = (now_us - time) as f64;
        let offset = match self.offset {
            Some(o) => (o + (now_us - self.offset_at) as f64 * OFFSET_RISE).min(measured),
            None => measured,
        };
        self.offset = Some(offset);
        self.offset_at = now_us;

        match gap {
            Some(gap) if gap <= MAX_GAP_US => {
                if gap > 0 {
                    let interval = self.interval + (gap as f32 - self.interval) / 8.0;
                    self.interval = interval.clamp(MIN_INTERVAL_US, MAX_TOLERANCE_US as f32);
                }
            }
            // New stroke: ramp in over one frame instead of jumping, and do not
            // spread the motion over the pause before it.
            _ if self.queue.is_empty() => self.base.time = time - self.interval as i64,
            _ => {}
        }

        if self.queue.len() == CAPACITY {
            self.base = self.queue.pop_front().expect("queue is full");
        }
        for (total, delta) in self.total.iter_mut().zip(delta) {
            *total += f64::from(delta);
        }
        self.queue.push_back(Sample {
            time,
            seq,
            total: self.total,
        });
    }

    /// Advances playback to host time `now_us` and returns what to inject.
    pub fn tick(&mut self, now_us: i64, delay: Delay) -> Output {
        let Some(offset) = self.offset else {
            return Output::default();
        };
        let target = now_us - offset.round() as i64 - self.delay_us(delay);
        self.cursor = self.cursor.max(target);

        while let Some(next) = self.queue.front()
            && next.time <= self.cursor
        {
            self.base = self.queue.pop_front().expect("front exists");
        }
        let position = match self.queue.front() {
            Some(next) => {
                let span = (next.time - self.base.time) as f64;
                let share = if span > 0.0 {
                    ((self.cursor - self.base.time) as f64 / span).clamp(0.0, 1.0)
                } else {
                    0.0
                };
                let mut position = self.base.total;
                for (p, n) in position.iter_mut().zip(next.total) {
                    *p += (n - *p) * share;
                }
                position
            }
            None => self.base.total,
        };

        let mut out = [0i32; 4];
        for i in 0..4 {
            let whole = position[i].trunc() as i64;
            out[i] = (whole - self.emitted[i]).clamp(i32::MIN.into(), i32::MAX.into()) as i32;
            self.emitted[i] = whole;
        }
        Output {
            dx: out[0],
            dy: out[1],
            wheel: out[2],
            hwheel: out[3],
        }
    }

    /// Sequence number of the last packet that was played completely.
    pub fn played_seq(&self) -> u32 {
        self.base.seq
    }

    /// True while samples wait to be played, so the input loop must keep ticking.
    pub fn is_playing(&self) -> bool {
        !self.queue.is_empty()
    }

    /// How long after it was taken a sample is played.
    fn delay_us(&self, delay: Delay) -> i64 {
        let interval = self.interval as i64;
        let tolerance = match delay {
            Delay::Off => return 0,
            Delay::Auto => interval,
            Delay::Fixed(us) => i64::from(us),
        };
        interval + tolerance.min(MAX_TOLERANCE_US)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const FRAME: i64 = 8_000;

    fn px(dx: f32) -> [f32; 4] {
        [dx, 0.0, 0.0, 0.0]
    }

    /// Ticks every millisecond from 0 to `end_us`. Packets are `(seq, phone time,
    /// arrival, dx)` and are pushed before the first tick at or after their arrival.
    fn run(packets: &[(u32, u64, i64, f32)], delay: Delay, end_us: i64) -> Vec<i32> {
        let mut p = Playout::default();
        let mut pending = packets.iter().peekable();
        let mut steps = Vec::new();
        for now in (0..=end_us).step_by(1_000) {
            while let Some(&&(seq, phone, arrival, dx)) = pending.peek() {
                if arrival > now {
                    break;
                }
                p.push(seq, phone, arrival, px(dx));
                pending.next();
            }
            steps.push(p.tick(now, delay).dx);
        }
        steps
    }

    /// Samples every 8 ms, 8 px each. Sample 2 is held back and arrives with sample 3.
    const BURST: [(u32, u64, i64, f32); 5] = [
        (1, 0, 0, 8.0),
        (2, 8_000, 16_000, 8.0),
        (3, 16_000, 16_000, 8.0),
        (4, 24_000, 24_000, 8.0),
        (5, 32_000, 32_000, 8.0),
    ];

    #[test]
    fn without_buffer_a_burst_jumps() {
        let steps = run(&BURST, Delay::Off, 60_000);
        assert_eq!(steps.iter().sum::<i32>(), 40);
        assert_eq!(steps[16], 16);
    }

    #[test]
    fn buffer_spreads_a_burst_evenly() {
        let steps = run(&BURST, Delay::Fixed(8_000), 60_000);
        assert_eq!(steps.iter().sum::<i32>(), 40);
        // From the first sample on, one pixel per millisecond, no step.
        let moving: Vec<i32> = steps[17..48].to_vec();
        assert!(moving.iter().all(|&d| d == 1), "{steps:?}");
    }

    #[test]
    fn plays_each_sample_one_interval_plus_tolerance_later() {
        let mut p = Playout::default();
        let delay = Delay::Fixed(FRAME as u32);
        p.push(1, 1_000_000, 0, px(4.0));
        assert_eq!(p.delay_us(delay), DEFAULT_INTERVAL_US as i64 + FRAME);
        assert_eq!(p.tick(FRAME, delay).dx, 0);
        assert_eq!(p.played_seq(), 0);
        assert!(p.is_playing());
        assert_eq!(p.tick(p.delay_us(delay), delay).dx, 4);
        assert_eq!(p.played_seq(), 1);
        assert!(!p.is_playing());
    }

    #[test]
    fn off_plays_at_once() {
        let mut p = Playout::default();
        p.push(1, 0, 5_000, px(10.0));
        assert_eq!(p.tick(5_000, Delay::Off).dx, 10);
        // Later packets are slower than the first one, so never ahead of the clock.
        p.push(2, 8_000, 15_000, px(10.0));
        assert_eq!(p.tick(15_000, Delay::Off).dx, 10);
    }

    #[test]
    fn late_packet_plays_at_once() {
        let mut p = Playout::default();
        let delay = Delay::Fixed(FRAME as u32);
        p.push(1, 0, 0, px(1.0));
        p.tick(20_000, delay);
        // Taken at 8 ms, arrives 40 ms later: far behind the buffer.
        p.push(2, 8_000, 48_000, px(5.0));
        assert_eq!(p.tick(48_000, delay).dx, 5);
    }

    #[test]
    fn keeps_sub_pixel_remainder() {
        let mut p = Playout::default();
        let sum: i32 = (1..=10u32)
            .map(|seq| {
                let t = i64::from(seq) * FRAME;
                p.push(seq, t as u64, t, px(0.15));
                p.tick(t, Delay::Off).dx
            })
            .sum();
        assert_eq!(sum, 1);
    }

    #[test]
    fn new_stroke_does_not_spread_over_the_pause() {
        let mut p = Playout::default();
        p.push(1, 0, 0, px(1.0));
        p.tick(0, Delay::Off);
        // Next touch one second later: ramps in over one frame, not over a second.
        let delay = Delay::Fixed(FRAME as u32);
        p.push(2, 1_000_000, 1_000_000, px(9.0));
        let start = 1_000_000 + p.delay_us(delay) - DEFAULT_INTERVAL_US as i64;
        let moved: Vec<i32> = (0..=10)
            .map(|ms| p.tick(start + ms * 1_000, delay).dx)
            .collect();
        assert_eq!(moved.iter().sum::<i32>(), 9);
        assert!(moved.iter().all(|&d| d <= 2), "{moved:?}");
    }

    #[test]
    fn auto_delay_follows_packet_rate() {
        let mut p = Playout::default();
        for seq in 1..=50u32 {
            let t = i64::from(seq) * 4_000;
            p.push(seq, t as u64, t, px(1.0));
        }
        // One interval to interpolate plus one frame of tolerance.
        let delay = p.delay_us(Delay::Auto);
        assert!((7_800..=8_200).contains(&delay), "{delay}");
        let max = p.delay_us(Delay::Fixed(50_000));
        assert!(max <= 4_100 + MAX_TOLERANCE_US, "{max}");
    }

    #[test]
    fn full_queue_plays_oldest() {
        let mut p = Playout::default();
        for seq in 1..=CAPACITY as u32 + 1 {
            p.push(seq, u64::from(seq) * 1_000, 0, px(1.0));
        }
        assert_eq!(p.played_seq(), 1);
    }

    #[test]
    fn negative_motion_and_wheel() {
        let mut p = Playout::default();
        p.push(1, 0, 0, [-2.5, 3.5, 120.0, -60.0]);
        let out = p.tick(0, Delay::Off);
        assert_eq!(
            out,
            Output {
                dx: -2,
                dy: 3,
                wheel: 120,
                hwheel: -60
            }
        );
    }
}
