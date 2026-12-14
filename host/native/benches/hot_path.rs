//! Hot path benchmarks, compared base against pull request in CI (`docs/CI.md`).

use std::hint::black_box;

use criterion::{BatchSize, Criterion, criterion_group, criterion_main};
use rc_input::engine::Pipeline;
use rc_input::packet::{self, Cipher, Motion};
use rc_input::playout::{Delay, Playout};
use rc_input::sink::NullSink;
use rc_input::tracker::{Config, Tracker};

const KEY: [u8; 32] = [7; 32];
const SESSION: u32 = 1;
/// Packets per stroke: one second at 120 Hz.
const STROKE: u32 = 120;
const FRAME_US: u64 = 8_333;

fn motion(seq: u32) -> Motion {
    Motion {
        time_us: u64::from(seq) * FRAME_US,
        x: seq as i32 * 300,
        y: seq as i32 * -200,
        ..Motion::default()
    }
}

/// Encrypted packets of one stroke, as the app sends them.
fn stroke() -> Vec<[u8; packet::PACKET_LEN]> {
    let cipher = Cipher::new(&KEY);
    (1..=STROKE)
        .map(|seq| cipher.seal(SESSION, seq, &motion(seq)))
        .collect()
}

fn benches(c: &mut Criterion) {
    let packets = stroke();
    let cipher = Cipher::new(&KEY);
    let header = packet::parse_header(&packets[0]).unwrap();

    c.bench_function("parse_header", |b| {
        b.iter(|| packet::parse_header(black_box(&packets[0])))
    });

    c.bench_function("decrypt", |b| {
        b.iter(|| cipher.open(black_box(&packets[0]), &header))
    });

    c.bench_function("curve", |b| {
        let config = Config::default();
        b.iter_batched_ref(
            Tracker::default,
            |t| {
                for seq in 1..=STROKE {
                    black_box(t.apply(seq, &motion(seq), &config));
                }
            },
            BatchSize::SmallInput,
        )
    });

    c.bench_function("jitter_buffer", |b| {
        // One stroke in bursts of three, ticked at 1 kHz.
        b.iter_batched_ref(
            Playout::default,
            |p| {
                let mut now = 0i64;
                for seq in 1..=STROKE {
                    let time = u64::from(seq) * FRAME_US;
                    let arrival = (seq.div_ceil(3) * 3) as i64 * FRAME_US as i64;
                    p.push(seq, time, arrival, [2.5, -1.5, 0.0, 0.0]);
                    while now < arrival {
                        black_box(p.tick(now, Delay::Auto));
                        now += 1_000;
                    }
                }
            },
            BatchSize::SmallInput,
        )
    });

    c.bench_function("packet_to_sink", |b| {
        // Full path per packet, stubbed SendInput.
        b.iter_batched_ref(
            || Pipeline::new(Box::new(NullSink), SESSION, KEY),
            |pipeline| {
                for packet in &packets {
                    pipeline.packet(black_box(packet));
                }
            },
            BatchSize::SmallInput,
        )
    });
}

criterion_group!(hot_path, benches);
criterion_main!(hot_path);
