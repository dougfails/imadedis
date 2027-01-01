#!/usr/bin/env python3
"""IMadeDis's own sound effects, synthesised: cart insert, eject and shrink-wrap tear.
GPL-3.0-or-later. 48 kHz mono signed 16-bit little-endian PCM, the format the launcher plays
(Sounds.kt). Same lengths and timing as the clips they replace, because the launcher times the
insert to its click (the click lands 0.09 s in).

Plastic clicks are short noise bursts through a few damped resonances (a moulded part's modes);
the tear is hundreds of tiny crackles, dense at first and thinning out.

Needs numpy:  python3 tools/art/imadedis/make_sounds.py OUT_DIR
"""
import os
import sys

import numpy as np

RATE = 48000


def resonant(n, freqs, decays, rng):
    """A damped-mode 'tock': noise-excited decaying sines."""
    t = np.arange(n) / RATE
    out = np.zeros(n)
    for f, d in zip(freqs, decays):
        out += np.sin(2 * np.pi * f * t + rng.uniform(0, 6.28)) * np.exp(-t / d) * rng.uniform(0.6, 1.0)
    return out


def burst(n, rng, hp=0.92):
    """A short burst of brightened noise (first-order high-pass)."""
    x = rng.normal(0, 1, n)
    y = np.empty(n); prev_x = prev_y = 0.0
    for i in range(n):
        prev_y = hp * (prev_y + x[i] - prev_x); prev_x = x[i]; y[i] = prev_y
    return y * np.exp(-np.arange(n) / (n / 4))


def click(length, at, rng, freqs, decays, level):
    out = np.zeros(length)
    n = int(0.05 * RATE)
    s = burst(int(0.003 * RATE), rng, hp=0.55) * 0.35  # a soft strike; the modes carry the sound
    tock = resonant(n, freqs, decays, rng)
    tock[:len(s)] += s
    i = int(at * RATE)
    out[i:i + n] += tock[:max(0, min(n, length - i))]
    return out / (np.abs(out).max() + 1e-9) * level


def insert(rng):
    """Quiet slide, then the seat click at 0.09 s and a little rattle."""
    L = int(0.240 * RATE)
    out = click(L, 0.088, rng, (1700, 2600, 4100, 6200), (0.007, 0.005, 0.003, 0.0015), 0.33)
    slide = rng.normal(0, 1, L) * np.interp(np.arange(L), [0, 0.03 * RATE, 0.085 * RATE, 0.09 * RATE], [0, 0.01, 0.018, 0])
    out += np.convolve(slide, np.ones(14) / 14, mode="same")  # muffled: plastic on plastic
    out += click(L, 0.118, rng, (2900, 4800), (0.003, 0.002), 0.07)
    return out


def eject(rng):
    """The spring click at 0.02 s, a short slide out, and a faint tick as it settles."""
    L = int(0.315 * RATE)
    out = click(L, 0.018, rng, (1500, 2500, 3900, 6000), (0.008, 0.006, 0.003, 0.0015), 0.35)
    slide = rng.normal(0, 1, L) * np.interp(np.arange(L), [0.03 * RATE, 0.05 * RATE, 0.11 * RATE], [0, 0.012, 0])
    out += np.convolve(slide, np.ones(14) / 14, mode="same")
    out += click(L, 0.258, rng, (3300, 5200), (0.003, 0.002), 0.05)
    return out


def wrap_tear(rng):
    """Crinkling film: crackles at a density that falls from the start over 0.45 s."""
    L = int(0.480 * RATE)
    out = np.zeros(L)
    t = 0.0
    while t < 0.46:
        density = 2600 * np.exp(-t / 0.12) + 160          # crackles per second
        t += rng.exponential(1.0 / density)
        n = int(rng.uniform(0.0003, 0.0022) * RATE)
        i = int(t * RATE)
        if i + n >= L:
            break
        amp = rng.uniform(0.2, 1.0) * (0.35 + 0.65 * np.exp(-t / 0.16))
        out[i:i + n] += burst(n, rng, hp=0.97) * amp * rng.choice((-1, 1))
    hiss = rng.normal(0, 1, L) * 0.04 * np.exp(-np.arange(L) / (0.15 * RATE))
    out += hiss - np.concatenate(([0], hiss[:-1])) * 0.9      # thin, bright hiss under it
    return out / (np.abs(out).max() + 1e-9) * 0.55


def write(path, x):
    fade = min(len(x), int(0.004 * RATE))
    x = x.copy(); x[-fade:] *= np.linspace(1, 0, fade)
    pcm = np.clip(np.round(x * 32767), -32768, 32767).astype("<i2")
    with open(path, "wb") as f:
        f.write(pcm.tobytes())


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else "."
    os.makedirs(out, exist_ok=True)
    for name, make, seed in (("insert", insert, 41), ("eject", eject, 42), ("wrap_tear", wrap_tear, 43)):
        write(os.path.join(out, f"{name}.pcm"), make(np.random.default_rng(seed)))
        print(name)


if __name__ == "__main__":
    main()
