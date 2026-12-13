"""
Spartan OS theme tones — original synthesised sounds (no samples, no existing music).

Every tone is built from one signature motif: a root, its fifth and the octave (E – B – E'),
with glassy FM bells for Cortana, brassy filtered saws and servo clicks for Master Chief,
and a short holographic reverb so they sit in the same "space".

Usage: python3 tools/sfx_theme.py app/src/main/res/raw
"""
import os
import sys
import wave

import numpy as np

SR = 32000
OUT = sys.argv[1] if len(sys.argv) > 1 else "."
rng = np.random.default_rng(117)

# signature pitches
E4, GS4, B4 = 329.63, 415.30, 493.88
E5, GS5, B5 = 659.25, 830.61, 987.77
E6, GS6, B6 = 1318.5, 1661.2, 1975.5
E3, B3, E2 = 164.81, 246.94, 82.41


def t_(dur):
    return np.arange(int(SR * dur)) / SR


def adsr(n, a=0.005, d=0.08, s=0.6, r=0.2):
    a_n, d_n, r_n = int(a * SR), int(d * SR), int(r * SR)
    s_n = max(0, n - a_n - d_n - r_n)
    env = np.concatenate([
        np.linspace(0, 1, max(a_n, 1)),
        np.linspace(1, s, max(d_n, 1)),
        np.full(s_n, s),
        np.linspace(s, 0, max(r_n, 1)),
    ])
    return env[:n] if len(env) >= n else np.pad(env, (0, n - len(env)))


def bell(f, dur, ratio=3.5, index=2.2, decay=0.35, amp=1.0):
    """FM bell: bright glassy strike that mellows as it decays."""
    t = t_(dur)
    env = np.exp(-t / decay)
    mod = index * np.exp(-t / (decay * 0.5)) * np.sin(2 * np.pi * f * ratio * t)
    attack = np.minimum(1, t / 0.002)
    return amp * attack * env * np.sin(2 * np.pi * f * t + mod)


def saw(f, dur, detune=0.006, voices=3):
    t = t_(dur)
    out = np.zeros_like(t)
    for k in range(voices):
        ff = f * (1 + detune * (k - (voices - 1) / 2))
        ph = (ff * t + rng.random()) % 1.0
        out += 2 * ph - 1
    return out / voices


def square(f, dur, duty=0.5):
    t = t_(dur)
    return np.where((f * t) % 1.0 < duty, 1.0, -1.0)


def noise(dur):
    return rng.standard_normal(int(SR * dur))


def lowpass(x, cutoff):
    """One-pole low-pass; cutoff may be an array (sweeps)."""
    c = np.broadcast_to(np.asarray(cutoff, dtype=float), x.shape)
    a = 1 - np.exp(-2 * np.pi * c / SR)
    y = np.zeros_like(x)
    acc = 0.0
    for i in range(len(x)):
        acc += a[i] * (x[i] - acc)
        y[i] = acc
    return y


def lowpass2(x, cutoff):
    return lowpass(lowpass(x, cutoff), cutoff)


def highpass(x, cutoff):
    return x - lowpass(x, cutoff)


def bandpass(x, lo, hi):
    return highpass(lowpass2(x, hi), lo)


def chirp(f0, f1, dur, shape="sine"):
    t = t_(dur)
    f = np.geomspace(f0, f1, len(t))
    ph = 2 * np.pi * np.cumsum(f) / SR
    if shape == "sine":
        return np.sin(ph)
    if shape == "tri":
        return 2 / np.pi * np.arcsin(np.sin(ph))
    return np.sign(np.sin(ph))


def mix(*parts):
    """parts: (offset_seconds, signal[, gain])"""
    n = max(int(p[0] * SR) + len(p[1]) for p in parts)
    o = np.zeros(n)
    for p in parts:
        off, sig = int(p[0] * SR), p[1]
        g = p[2] if len(p) > 2 else 1.0
        o[off:off + len(sig)] += sig * g
    return o


def reverb(x, wet=0.25, size=1.0, tail=0.6):
    """Small Schroeder reverb: a holographic room."""
    x = np.concatenate([x, np.zeros(int(SR * tail))])
    combs = [int(SR * d * size) for d in (0.0297, 0.0371, 0.0411, 0.0437)]
    fb = 0.72
    out = np.zeros_like(x)
    for d in combs:
        buf = np.zeros_like(x)
        for i in range(len(x)):
            buf[i] = x[i] + (fb * buf[i - d] if i >= d else 0.0)
        out += buf
    out /= len(combs)
    for d, g in ((int(SR * 0.005), 0.7), (int(SR * 0.0017), 0.7)):
        y = np.zeros_like(out)
        for i in range(len(out)):
            delayed = out[i - d] if i >= d else 0.0
            ydel = y[i - d] if i >= d else 0.0
            y[i] = -g * out[i] + delayed + g * ydel
        out = y
    return x * (1 - wet) + out * wet


def fade_out(x, dur=0.03):
    n = min(len(x), int(SR * dur))
    x = x.copy()
    x[-n:] *= np.linspace(1, 0, n)
    return x


def save(name, x, peak=0.85):
    x = fade_out(x)
    x = x / (np.max(np.abs(x)) + 1e-9) * peak
    with wave.open(os.path.join(OUT, name + ".wav"), "w") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes((x * 32767).astype(np.int16).tobytes())
    print(f"{name}: {len(x) / SR:.2f}s")


# ---------------------------------------------------------------- the set

# Action complete: two quick glass notes up a fourth (B5 → E6) — "done".
done = mix((0, bell(B5, 0.35, decay=0.12), 0.8), (0.075, bell(E6, 0.6, decay=0.22)))
save("sfx_done", reverb(done, 0.22, 0.8, 0.35))

# Sent / approved: an airy whoosh rising into a bright ping.
sweep = noise(0.32) * adsr(int(SR * 0.32), 0.12, 0.05, 0.8, 0.12)
sweep = lowpass2(sweep, np.geomspace(500, 6000, len(sweep))) * 0.9
sent = mix((0, sweep, 0.7), (0.24, bell(E6, 0.7, ratio=2.0, index=1.4, decay=0.25)), (0.27, bell(B6, 0.5, decay=0.15), 0.35))
save("sfx_sent", reverb(sent, 0.25, 0.9, 0.4))

# Approval needed: a polite two-tone question (E5 → B5, then a soft echo), glassy.
ap = mix((0, bell(E5, 0.5, ratio=2.0, index=1.0, decay=0.2)), (0.16, bell(B5, 0.7, ratio=2.0, index=1.0, decay=0.28)),
         (0.42, bell(B5, 0.5, ratio=2.0, index=0.8, decay=0.2), 0.3))
save("sfx_approve", reverb(ap, 0.28, 1.0, 0.5))

# Cortana nudge: a crystalline rising arpeggio E6 – G#6 – B6 with sparkle.
nd = mix((0, bell(E6, 0.6, decay=0.2), 0.7), (0.09, bell(GS6, 0.6, decay=0.2), 0.65), (0.18, bell(B6, 0.9, decay=0.32), 0.7),
         (0.18, bell(E6 * 2, 0.5, ratio=1.5, index=0.6, decay=0.12), 0.15))
save("sfx_nudge", reverb(nd, 0.35, 1.1, 0.7))

# Reminder: the motif twice with a pulse underneath — easy to notice, not harsh.
def motif(o=0.0):
    return [(o, bell(B5, 0.3, decay=0.1), 0.9), (o + 0.12, bell(E6, 0.3, decay=0.1)), (o + 0.24, bell(B6, 0.5, decay=0.18), 0.8)]
pulse = lowpass(square(E3, 1.4, 0.3), 900) * adsr(int(SR * 1.4), 0.01, 0.2, 0.35, 0.4) * 0.25
rem = mix((0, pulse), *motif(0.0), *motif(0.65))
save("sfx_reminder", reverb(rem, 0.25, 1.0, 0.5))

# Morning briefing theme: a slow E-major pad swell with the E–B–E' motif rising over it.
dur = 2.4
pad = sum(saw(f, dur, 0.008) for f in (E3, B3, E4, GS4)) / 4
pad = lowpass2(pad, np.linspace(300, 2400, int(SR * dur))) * adsr(int(SR * dur), 0.9, 0.3, 0.8, 0.9)
br = mix((0, pad, 0.8), (0.55, bell(E5, 0.9, decay=0.4), 0.55), (0.9, bell(B5, 0.9, decay=0.4), 0.55), (1.25, bell(E6, 1.2, decay=0.6), 0.6))
save("sfx_briefing", reverb(br, 0.35, 1.3, 0.9))

# Master Chief — mission start: sub thump, power-up sweep and a servo lock.
thump = np.sin(2 * np.pi * np.cumsum(np.geomspace(120, 45, int(SR * 0.35))) / SR) * np.exp(-t_(0.35) / 0.12)
power = lowpass(chirp(110, 440, 0.55, "square"), np.geomspace(400, 3000, int(SR * 0.55))) * adsr(int(SR * 0.55), 0.02, 0.1, 0.7, 0.15) * 0.5
servo = bandpass(noise(0.05), 1500, 6000) * np.exp(-t_(0.05) / 0.01)
ms = mix((0, thump, 1.0), (0.05, power, 0.8), (0.58, servo, 0.9), (0.6, bell(E5, 0.3, ratio=1.0, index=0.5, decay=0.1), 0.4))
save("sfx_mission_start", reverb(ms, 0.18, 0.7, 0.3))

# Mission step: a short servo click + data chirp (quiet, used often).
step = mix((0, bandpass(noise(0.03), 2000, 8000) * np.exp(-t_(0.03) / 0.006), 0.8), (0.012, chirp(1500, 2200, 0.05, "tri") * np.exp(-t_(0.05) / 0.02), 0.5))
save("sfx_step", step, 0.6)

# Mission complete: a short brass-like fanfare (filtered saws) E3 – B3 – E4 – G#4.
def brass(f, dur, amp=1.0):
    n = int(SR * dur)
    env = adsr(n, 0.03, 0.12, 0.75, 0.18)
    return lowpass2(saw(f, dur, 0.004), 400 + 2600 * env) * env * amp
fan = mix((0, brass(E3, 0.22)), (0.2, brass(B3, 0.22)), (0.4, brass(E4, 0.9) + brass(B3, 0.9, 0.6) + brass(GS4, 0.9, 0.5)),
          (0.4, bell(E6, 0.8, decay=0.3), 0.2))
save("sfx_mission_done", reverb(fan, 0.25, 1.2, 0.6))

# Conversation ended: soft power-down (E6 → B5) with a closing filter.
pdn = mix((0, bell(E6, 0.3, ratio=2.0, index=0.6, decay=0.1), 0.6), (0.1, bell(B5, 0.5, ratio=2.0, index=0.6, decay=0.18), 0.6))
pdn = lowpass(pdn, np.geomspace(8000, 900, len(pdn)))
save("sfx_session_end", reverb(pdn, 0.2, 0.8, 0.3), 0.7)

# Interrupted: a quick double blip downwards — "go ahead".
intr = mix((0, chirp(2000, 1500, 0.05, "tri") * np.exp(-t_(0.05) / 0.02)), (0.07, chirp(1600, 1100, 0.06, "tri") * np.exp(-t_(0.06) / 0.025)))
save("sfx_interrupt", intr, 0.65)

# Clean-up done: a downward broom sweep of filtered noise, then a sparkle.
cl = noise(0.55) * adsr(int(SR * 0.55), 0.05, 0.1, 0.7, 0.25)
cl = lowpass2(cl, np.geomspace(7000, 400, len(cl)))
clean = mix((0, cl, 0.7), (0.45, bell(E6, 0.5, decay=0.18), 0.6), (0.52, bell(B6, 0.6, decay=0.22), 0.5), (0.6, bell(E6 * 2, 0.4, decay=0.12), 0.25))
save("sfx_clean", reverb(clean, 0.25, 1.0, 0.4))

# Scan / data blip while she's looking things up (tool use): tiny and soft.
scan = bell(2637, 0.09, ratio=1.5, index=0.8, decay=0.025) * 0.8
save("sfx_scan", scan, 0.45)
