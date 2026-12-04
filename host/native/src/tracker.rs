//! Turns running totals from motion packets into pixel and wheel deltas.

use crate::packet::Motion;

/// Pointer settings, see `pointer.settings` in `docs/PROTOCOL.md`.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Config {
    pub sensitivity: f32,
    pub scroll_speed: f32,
    pub natural_scroll: bool,
}

impl Default for Config {
    fn default() -> Self {
        Self {
            sensitivity: 1.0,
            scroll_speed: 1.0,
            natural_scroll: true,
        }
    }
}

/// Pixels per dp at sensitivity 1.0. The acceleration curve comes on top later.
const PX_PER_DP: f32 = 1.5;
/// Wheel units per dp at scroll speed 1.0. One notch is 120 units.
const WHEEL_PER_DP: f32 = 3.0;
/// Totals are sent in 1/256 dp.
const UNITS_PER_DP: f32 = 256.0;

/// Deltas to inject for one packet.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct Output {
    pub dx: i32,
    pub dy: i32,
    /// Positive scrolls up, like `MOUSEEVENTF_WHEEL`.
    pub wheel: i32,
    /// Positive scrolls right, like `MOUSEEVENTF_HWHEEL`.
    pub hwheel: i32,
}

/// State of one session. Keeps sub pixel remainders so slow motion is not lost.
#[derive(Debug, Default)]
pub struct Tracker {
    last_seq: u32,
    last: Motion,
    remainder: [f32; 4],
}

impl Tracker {
    pub fn last_seq(&self) -> u32 {
        self.last_seq
    }

    /// Packets at or below the last applied sequence are replays or arrived late.
    pub fn is_new(&self, seq: u32) -> bool {
        seq > self.last_seq
    }

    /// Applies a packet that passed [`Tracker::is_new`].
    pub fn apply(&mut self, seq: u32, motion: &Motion, config: &Config) -> Output {
        // Wrapping difference: totals may overflow, the difference stays correct.
        let units = [
            motion.x.wrapping_sub(self.last.x),
            motion.y.wrapping_sub(self.last.y),
            motion.scroll_x.wrapping_sub(self.last.scroll_x),
            motion.scroll_y.wrapping_sub(self.last.scroll_y),
        ];
        self.last_seq = seq;
        self.last = *motion;

        let pointer = PX_PER_DP * config.sensitivity / UNITS_PER_DP;
        let wheel = WHEEL_PER_DP * config.scroll_speed / UNITS_PER_DP;
        // Natural scrolling: fingers down move the content down, which is wheel up.
        let direction = if config.natural_scroll { 1.0 } else { -1.0 };
        let scaled = [
            units[0] as f32 * pointer,
            units[1] as f32 * pointer,
            -(units[2] as f32) * wheel * direction,
            units[3] as f32 * wheel * direction,
        ];

        let mut out = [0i32; 4];
        for i in 0..4 {
            let value = scaled[i] + self.remainder[i];
            out[i] = value.trunc() as i32;
            self.remainder[i] = value - out[i] as f32;
        }
        Output {
            dx: out[0],
            dy: out[1],
            hwheel: out[2],
            wheel: out[3],
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn motion(x: i32, y: i32) -> Motion {
        Motion {
            x,
            y,
            ..Motion::default()
        }
    }

    fn scroll(scroll_x: i32, scroll_y: i32) -> Motion {
        Motion {
            scroll_x,
            scroll_y,
            ..Motion::default()
        }
    }

    #[test]
    fn converts_totals_to_pixels() {
        let mut t = Tracker::default();
        let out = t.apply(1, &motion(10 * 256, -20 * 256), &Config::default());
        assert_eq!((out.dx, out.dy), (15, -30));
        let out = t.apply(2, &motion(12 * 256, -20 * 256), &Config::default());
        assert_eq!((out.dx, out.dy), (3, 0));
    }

    #[test]
    fn lost_packet_loses_no_motion() {
        let mut t = Tracker::default();
        t.apply(1, &motion(256, 0), &Config::default());
        // Packet 2 is lost, packet 3 still carries the full total.
        let out = t.apply(3, &motion(3 * 256, 0), &Config::default());
        assert_eq!(out.dx, 3);
    }

    #[test]
    fn keeps_sub_pixel_remainder() {
        // 26/256 dp at 1.5 px per dp is 0.152 px per packet, never a pixel on its own.
        let mut t = Tracker::default();
        let sum: i32 = (1..=10u32)
            .map(|seq| {
                t.apply(seq, &motion(26 * seq as i32, 0), &Config::default())
                    .dx
            })
            .sum();
        assert_eq!(sum, 1);
    }

    #[test]
    fn handles_wrapping_totals() {
        let mut t = Tracker::default();
        t.apply(1, &motion(i32::MAX - 255, 0), &Config::default());
        let out = t.apply(
            2,
            &motion((i32::MAX - 255).wrapping_add(512), 0),
            &Config::default(),
        );
        assert_eq!(out.dx, 3);
    }

    #[test]
    fn rejects_old_sequence() {
        let mut t = Tracker::default();
        assert!(t.is_new(1));
        t.apply(5, &motion(0, 0), &Config::default());
        assert!(!t.is_new(5));
        assert!(!t.is_new(4));
        assert!(t.is_new(6));
    }

    #[test]
    fn scroll_direction() {
        let natural = Config::default();
        let classic = Config {
            natural_scroll: false,
            ..Config::default()
        };
        // Fingers move down and right by 40 dp.
        let out = Tracker::default().apply(1, &scroll(40 * 256, 40 * 256), &natural);
        assert_eq!((out.wheel, out.hwheel), (120, -120));
        let out = Tracker::default().apply(1, &scroll(40 * 256, 40 * 256), &classic);
        assert_eq!((out.wheel, out.hwheel), (-120, 120));
    }

    #[test]
    fn sensitivity_scales_motion() {
        let fast = Config {
            sensitivity: 2.0,
            ..Config::default()
        };
        let out = Tracker::default().apply(1, &motion(10 * 256, 0), &fast);
        assert_eq!(out.dx, 30);
    }
}
