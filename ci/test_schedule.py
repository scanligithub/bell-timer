#!/usr/bin/env python3
"""Schedule-logic regression test (no Android needed).

Mirrors the alarm-code / strike-time math in AlarmScheduler
(src/com/li/belltimer/Main.kt):

  code: -1 = finish, >=1000 = strike (1000 + point*100 + strike)
  strike time = endAtWall - point_sec*1000 + strike*4000 ms
                (2s bell + 2s gap between strikes of one point)
  point i (0-based, sorted by remaining time descending) strikes i+1 times

If Main.kt changes this math, update here too — that is the point:
a mismatch fails CI instead of silently shipping.
"""
import sys

def events(total_sec, points_sec):
    """Return [(offset_from_start_ms, code), ...] sorted by time."""
    end_ms = total_sec * 1000
    out = []
    for i, p in enumerate(points_sec):
        for strike in range(i + 1):
            at = end_ms - p * 1000 + strike * 4000
            out.append((at, 1000 + i * 100 + strike))
    out.append((end_ms, -1))
    return sorted(out)

def check(name, got, want):
    if got != want:
        print(f"FAIL {name}\n  got  {got}\n  want {want}")
        sys.exit(1)
    print(f"ok   {name}")

# The 3-minute screen-off test used on the real phone:
# total 180s, points at remaining 120s (1 strike) and 60s (2 strikes).
check("3min 2:00/1:00", events(180, [120, 60]), [
    (60_000, 1000),            # remaining 2:00, strike 1/1
    (120_000, 1100),           # remaining 1:00, strike 1/2
    (124_000, 1101),           # +4s (2s bell + 2s gap), strike 2/2
    (180_000, -1),             # finish long ring
])

# Spec example: 60min, points 30/20/10min -> 1/2/3 strikes.
ev = events(3600, [1800, 1200, 600])
check("60min strike counts", [sum(1 for _, c in ev if c // 100 == 10 + i) for i in range(3)], [1, 2, 3])
check("60min finish last", ev[-1], (3_600_000, -1))
check("60min first strike at half", ev[0], (1_800_000, 1000))

# Max points (10): last point strikes 10 times, codes stay unique,
# and no strike lands at/after the finish for sane point spacing.
pts = [3000 - 300 * i for i in range(10)]
ev = events(3600, pts)
codes = [c for _, c in ev]
check("10 points unique codes", len(codes), len(set(codes)))
check("10 points total strikes", len([c for c in codes if c >= 1000]), 55)
check("10 points all before finish", all(t < 3_600_000 for t, c in ev if c >= 1000), True)

# Dedup key sanity: exact-alarm and alarm-clock paths share the same code,
# so strikeDone/finished flags dedupe the double trigger.
check("code roundtrip point", (1101 - 1000) // 100, 1)

print("all schedule tests passed")
