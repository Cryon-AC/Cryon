#!/usr/bin/env python3
"""Click/mouse coupling (F3), click timing (C6) and Fitts' law (F4) on real traces.

Input: the per-tick dumps of MotorDumpTest and the packet dumps of SwingTimingDumpTest (same file names):
  ./gradlew :replay:test --tests '*MotorDumpTest*' -Dmotordump=<dirs> -Dmotordump.out=/tmp/md
  ./gradlew :replay:test --tests '*SwingTimingDumpTest*' -Dswingdump=<dirs> -Dswingdump.out=/tmp/sd
  python3 -I docs/research/motor-coupling.py /tmp/md /tmp/sd
Duplicate traces (same dump) are counted once. Groups come from the file names (see GROUPS).
"""
import hashlib
import os
import re
import sys

import numpy as np

COLS = "nanos look forced cam yaw pitch clicks attacks swung x y z ground sneak sprint tid tx ty tz atk".split()
# Hand = own clicks (delta002, Charli LEGITCPS, the owner ~7 CPS). Clicker-fight = PvP with an autoclicker per the
# trace notes (alfa's "legit" corpus traces, Charli test1, Bravo1 test2). Clicker-bench = autoclicker traces.
GROUPS = [
    ("hand", r"delta002|LEGITCPS|autoclicker-human"),
    ("clicker-bench", r"autoclicker-(drip|vape|slinky)"),
    ("clicker-fight", r"legit-pvp|legit-player|legit-highping|velocity-test1_|velocity-test2_"),
    ("charli-velocity", r"velocity-(vape-.*charli|Test6|test3|test4)"),
    ("aimassist", r"aimassist"),
]


def group(f):
    for g, p in GROUPS:
        if re.search(p, f):
            return g
    return None


def files(d):
    seen, out = set(), []
    for f in sorted(os.listdir(d)):
        h = hashlib.md5(open(os.path.join(d, f), "rb").read()).hexdigest()
        if h not in seen:
            seen.add(h)
            out.append(f)
    return out


def load(d, f):
    a = np.genfromtxt(os.path.join(d, f), delimiter="\t", skip_header=1, dtype=np.float64)
    if a.ndim < 2 or len(a) < 50:
        return None
    return {c: a[:, i] for i, c in enumerate(COLS)}


def wrap(d):
    return (d + 180.0) % 360.0 - 180.0


def window_any(flag, before, after):
    n = len(flag)
    cs = np.concatenate([[0], np.cumsum(flag.astype(int))])
    i = np.arange(n)
    return cs[np.clip(i + after + 1, 0, n)] - cs[np.clip(i - before, 0, n)] > 0


def prep(T):
    n = len(T["yaw"])
    ok = (T["forced"] == 0) & (T["cam"] == 0)
    dy = np.zeros(n)
    dp = np.zeros(n)
    dy[1:] = wrap(np.diff(T["yaw"]))
    dp[1:] = np.diff(T["pitch"])
    valid = ok.copy()
    valid[0] = False
    valid[1:] &= ok[:-1]
    valid &= np.abs(dy) < 60
    clk = T["clicks"] > 0
    # clicking stretch: a click within 5 ticks before and after; fight: an attack within 20 ticks
    act = window_any(clk, 5, 0) & window_any(clk, 0, 5)
    fight = window_any(T["attacks"] > 0, 20, 20)
    return dy, dp, valid, clk, act, fight


def aim(T):
    dx = T["tx"] - T["x"]
    dz = T["tz"] - T["z"]
    dist = np.hypot(dx, dz)
    err = wrap(T["yaw"] - (np.degrees(np.arctan2(dz, dx)) - 90))
    half = np.degrees(np.arctan2(0.4, np.maximum(dist, 0.1)))
    return err, dist, half


def coupling(T):
    """corr(click_t, log(1+|rotation_{t+L}|)) for L=-3..3 in fights, P(move | click) after 2 still ticks."""
    dy, dp, valid, clk, act, fight = prep(T)
    m = act & fight & valid
    mag = np.log1p(np.hypot(dy, dp))
    idx = np.where(m)[0]
    xc = []
    for lag in range(-3, 4):
        j = idx[(idx + lag >= 0) & (idx + lag < len(mag))]
        j = j[m[j + lag]]
        a = clk[j].astype(float)
        b = mag[j + lag]
        xc.append(np.corrcoef(a, b)[0, 1] if len(j) > 100 and a.std() > 0 and b.std() > 0 else np.nan)
    mv = (dy != 0) | (dp != 0)
    still = np.zeros(len(mv), bool)
    still[2:] = ~mv[1:-1] & ~mv[:-2] & valid[1:-1]
    s = act & valid & still
    pm = (mv[s & clk].mean(), mv[s & ~clk].mean(), int((s & clk).sum())) if (s & clk).sum() >= 30 and (s & ~clk).sum() >= 30 else None
    # click probability by rotation speed (fight ticks) and by aim on/off the attacked player
    sp = np.hypot(dy, dp)
    k = clk[m]
    q = sp[m]
    hi = k[q >= np.quantile(q, 0.9)].mean() if len(q) > 200 else np.nan
    mid = k[(q >= np.quantile(q, 0.4)) & (q < np.quantile(q, 0.6))].mean() if len(q) > 200 else np.nan
    err, dist, half = aim(T)
    has = m & (T["tid"] >= 0) & (dist > 0.5) & (dist < 6)
    on = clk[has & (np.abs(err) < half)]
    off = clk[has & (np.abs(err) >= 3 * half)]
    onoff = off.mean() / on.mean() if len(on) > 30 and len(off) > 30 else np.nan
    return int(m.sum()), xc, pm, hi / mid if mid else np.nan, onoff


def swings(sd, f):
    """Share of click swings that arrive within 2 ms before the flying packet that ends their tick."""
    p = os.path.join(sd, f)
    if not os.path.exists(p):
        return None
    ev = [l.split("\t") for l in open(p).read().split("\n") if l]
    kinds = np.array([e[0] for e in ev])
    t = np.array([int(e[1]) for e in ev], dtype=np.int64)
    ft = t[kinds == "F"]
    if len(ft) < 100:
        return None
    last_dig = last_place = -10 ** 18
    gaps = []
    for kd, tt in zip(kinds, t):
        if kd == "D":
            last_dig = tt
        elif kd == "P":
            last_place = tt
        elif kd == "S" and tt - last_dig > 400e6 and tt - last_place > 60e6:
            j = np.searchsorted(ft, tt, side="right")
            if 0 < j < len(ft):
                gaps.append((ft[j] - tt) / 1e6)
    return (np.mean(np.array(gaps) < 2), len(gaps)) if len(gaps) >= 50 else None


def fitts(T):
    """Acquisitions: yaw 2+ hitbox half-widths off the attacked player, then inside its box within 30 ticks."""
    dy, dp, valid, clk, act, fight = prep(T)
    err, dist, half = aim(T)
    tid = T["tid"]
    ok = valid & fight & (tid >= 0) & (dist > 1) & (dist < 6)
    n = len(err)
    tps = []
    i = 1
    while i < n:
        if not (ok[i] and abs(err[i]) > 2 * half[i]):
            i += 1
            continue
        k = i + 1
        while k < n and k < i + 30 and ok[k] and tid[k] == tid[i] and abs(err[k]) > half[k]:
            k += 1
        if k < n and k < i + 30 and ok[k] and tid[k] == tid[i]:
            seg = np.abs(err[i:k + 1])
            on = i + int(np.argmax(seg))
            mt = k - on
            if mt >= 1 and seg.max() > 2 * half[on]:
                tps.append(np.log2(seg.max() / (2 * half[on]) + 1) / (mt * 0.05))
        i = k + 1
    return tps


def main(md, sd):
    rows = []
    for f in files(md):
        g = group(f)
        if g is None:
            continue
        T = load(md, f)
        if T is None:
            continue
        n, xc, pm, speed, onoff = coupling(T)
        sw = swings(sd, f)
        tp = fitts(T) if (T["attacks"] > 0).sum() >= 40 else []
        rows.append((g, f, n, xc, pm, speed, onoff, sw, tp))
    rows.sort()
    print("group\ttrace\tfight-click-ticks\tcorr lag-1/0/+1\tP(move|click)/P(move|no click) after still\t"
          "click rate fast/mid turn\tclick rate off/on target\tswings <2ms before flying\tacquisitions\tmedian bit/s")
    for g, f, n, xc, pm, speed, onoff, sw, tp in rows:
        print("%s\t%s\t%d\t%s\t%s\t%.2f\t%.2f\t%s\t%d\t%s" % (
            g, f[:60], n, "/".join("%+.3f" % v for v in xc[2:5]),
            "%.3f/%.3f (%d)" % pm if pm else "-", speed, onoff,
            "%.2f (%d)" % sw if sw else "-", len(tp), "%.1f" % np.median(tp) if len(tp) >= 5 else "-"))


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
