"""Compares Criterion results of two baselines and prints a Markdown table.

    python bench_compare.py <criterion dir> [base] [pr]

Writes `level=ok|warn|fail` to $GITHUB_OUTPUT when set. Benchmarks missing in
one of the baselines are listed but not judged.
"""

import json
import os
import sys
from pathlib import Path

# Slower by more than this share: warning comment / failed job.
WARN = 0.10
FAIL = 0.25
# Smaller absolute differences are runner noise, whatever the share.
MIN_DIFF_NS = 20.0


def median_ns(path: Path) -> float | None:
    try:
        return json.loads(path.read_text())["median"]["point_estimate"]
    except (OSError, ValueError, KeyError):
        return None


def fmt(ns: float | None) -> str:
    if ns is None:
        return "·"
    for unit, scale in (("s", 1e9), ("ms", 1e6), ("µs", 1e3)):
        if ns >= scale:
            return f"{ns / scale:.2f} {unit}"
    return f"{ns:.1f} ns"


def main() -> int:
    root = Path(sys.argv[1])
    base, pr = (sys.argv[2:4] + ["base", "pr"][len(sys.argv[2:4]) :])[:2]
    names = sorted(
        {p.parent.parent.relative_to(root).as_posix() for p in root.glob("**/estimates.json")}
        - {"report"}
    )

    level = "ok"
    rows = ["| Benchmark | Base | PR | Change | |", "| --- | ---: | ---: | ---: | --- |"]
    for name in names:
        before = median_ns(root / name / base / "estimates.json")
        after = median_ns(root / name / pr / "estimates.json")
        if before is None or after is None:
            rows.append(f"| `{name}` | {fmt(before)} | {fmt(after)} | · | new or removed |")
            continue
        change = (after - before) / before
        mark = "✓"
        if after - before >= MIN_DIFF_NS and change > FAIL:
            mark, level = "✗ slower", "fail"
        elif after - before >= MIN_DIFF_NS and change > WARN:
            mark = "slower"
            level = "warn" if level == "ok" else level
        rows.append(f"| `{name}` | {fmt(before)} | {fmt(after)} | {change:+.1%} | {mark} |")

    print("### Benchmarks\n")
    print(f"Median per benchmark. Warning above +{WARN:.0%}, failure above +{FAIL:.0%}.\n")
    print("\n".join(rows) if names else "No benchmarks found.")

    if out := os.environ.get("GITHUB_OUTPUT"):
        with open(out, "a", encoding="utf-8") as f:
            f.write(f"level={level}\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
