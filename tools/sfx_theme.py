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


# ---------------------------------------------------------------- boot theme
# An original ~6 s cue timed to the boot screen (six status lines, one every 0.63 s, final line ≈ 3.8 s):
# a synthesised choir swells through Em – C – D – B, a holographic lead sings the motif, taiko-style
# drums push it on, a riser lifts into a bright E-major hit as "MASTER CHIEF … STANDING BY" appears.

def biquad_bandpass(x, f0, q):
    w0 = 2 * np.pi * f0 / SR
    alpha = np.sin(w0) / (2 * q)
    b0, b1, b2 = alpha, 0.0, -alpha
    a0, a1, a2 = 1 + alpha, -2 * np.cos(w0), 1 - alpha
    b0, b1, b2, a1, a2 = b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0
    y = np.zeros_like(x)
    x1 = x2 = y1 = y2 = 0.0
    for i in range(len(x)):
        xi = x[i]
        yi = b0 * xi + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2, x1, y2, y1 = x1, xi, y1, yi
        y[i] = yi
    return y


def choir(notes, dur, vowel="ah", swell=0.5, release=0.4):
    """Several voices per note (detuned, with slow vibrato) shaped by vowel formants."""
    t = t_(dur)
    src = np.zeros_like(t)
    for f in notes:
        for k in range(4):
            det = 1 + 0.004 * (k - 1.5) + 0.002 * np.sin(2 * np.pi * (4.8 + k * 0.4) * t + k)
            ph = np.cumsum(f * det) / SR
            src += 2 * ((ph + rng.random()) % 1.0) - 1
    src /= (len(notes) * 4)
    formants = {"ah": [(800, 6, 1.0), (1150, 8, 0.6), (2900, 10, 0.25)], "oo": [(400, 5, 1.0), (800, 7, 0.5), (2600, 10, 0.1)]}[vowel]
    out = sum(biquad_bandpass(src, f, q) * g for f, q, g in formants)
    env = np.minimum(1, t / swell) * np.minimum(1, (dur - t) / release).clip(0, 1)
    return out * env


def taiko(dur=0.9, pitch=70, amp=1.0):
    t = t_(dur)
    f = pitch * (1 + 1.2 * np.exp(-t / 0.03))
    body = np.sin(2 * np.pi * np.cumsum(f) / SR) * np.exp(-t / 0.28)
    skin = lowpass(noise(dur), 1800) * np.exp(-t / 0.04) * 0.5
    return (body + skin) * amp


def lead(f, dur, amp=1.0):
    """Holographic lead: soft sine with a glassy bell strike and gentle vibrato."""
    t = t_(dur)
    vib = 1 + 0.006 * np.sin(2 * np.pi * 5.5 * t) * np.minimum(1, t / 0.25)
    body = np.sin(2 * np.pi * np.cumsum(f * vib) / SR) * adsr(len(t), 0.04, 0.1, 0.8, min(0.25, dur * 0.4))
    return (body * 0.8 + bell(f, dur, ratio=2.0, index=1.0, decay=0.25) * 0.35) * amp


C3, D3, FS3, A3, G3 = 130.81, 146.83, 185.00, 220.00, 196.00
C4, D4, A4, G4, FS4, DS4 = 261.63, 293.66, 440.00, 392.00, 369.99, 311.13
B2, C5, D5 = 123.47, 523.25, 587.33

L = 6.4
song = np.zeros(int(SR * L))


def put(at, sig, gain=1.0):
    i = int(at * SR)
    j = min(len(song), i + len(sig))
    song[i:j] += sig[: j - i] * gain


# choir through the progression (male "oo" low, "ah" above)
prog = [(0.00, 1.36, [E3, G3, B3, E4]), (1.26, 1.36, [C3, E3, G3, C4]), (2.52, 0.98, [D3, FS3, A3, D4]), (3.40, 0.45, [B2, FS3, B3, DS4])]
for at, d, notes in prog:
    put(at, choir(notes, d, "ah", swell=0.5 if at == 0 else 0.12, release=0.12), 0.55)
    put(at, choir([notes[0] / 2, notes[0]], d, "oo", swell=0.4 if at == 0 else 0.1, release=0.12), 0.35)
# final E major, held and fading
put(3.78, choir([E3, GS3 := 207.65, B3, E4, GS4], 2.6, "ah", swell=0.05, release=1.6), 0.75)
put(3.78, choir([E2, E3], 2.6, "oo", swell=0.05, release=1.6), 0.45)

# lead motif (original): B4 . E5 D5 | C5 B4 | A4 B4 | — E5 (with B5 above)
for at, f, d in [(0.30, B4, 0.55), (0.88, E5, 0.32), (1.12, D5, 0.2), (1.30, C5, 0.6), (1.92, B4, 0.55), (2.55, A4, 0.4), (2.98, B4, 0.42),
                 (3.42, FS4, 0.32)]:
    put(at, lead(f, d), 0.32)
put(3.78, lead(E5, 2.0), 0.42)
put(3.78, bell(B5, 2.0, ratio=2.0, index=1.2, decay=0.7), 0.22)
put(3.80, bell(E6, 1.6, decay=0.5), 0.12)

# drums
for at, p, a in [(0.0, 55, 1.0), (1.26, 65, 0.7), (2.52, 65, 0.7), (3.15, 80, 0.45), (3.40, 70, 0.6), (3.55, 75, 0.5), (3.66, 80, 0.55), (3.78, 50, 1.1)]:
    put(at, taiko(0.9, p, a), 0.55)
# deep sub boom on the first and last hits
put(0.0, np.sin(2 * np.pi * 41 * t_(1.6)) * np.exp(-t_(1.6) / 0.5), 0.45)
put(3.78, np.sin(2 * np.pi * 41 * t_(2.0)) * np.exp(-t_(2.0) / 0.6), 0.5)

# riser into the final hit
rz = noise(1.0) * np.linspace(0, 1, int(SR * 1.0)) ** 2
put(2.78, lowpass2(rz, np.geomspace(300, 7000, len(rz))), 0.22)

# a data blip on each boot line
for i in range(6):
    put(0.33 + i * 0.63, bell(2637, 0.09, ratio=1.5, index=0.8, decay=0.025), 0.12)

theme = reverb(song, 0.3, 1.4, 1.2)
# gentle master glue: soft-clip
theme = np.tanh(theme / (np.max(np.abs(theme)) + 1e-9) * 1.6)
theme = theme[: int(SR * 6.2)]
theme[-int(SR * 0.6):] *= np.linspace(1, 0, int(SR * 0.6))
save("sfx_boot_theme", theme, 0.9)

# ---------------------------------------------------------------- markets

G5, G4 = 783.99, 392.00

# Market up: a ticker blip, then a bright rising three-step (E5 → B5 → E6) — good news, clean.
blip = bell(E6 * 2, 0.08, ratio=1.0, index=0.3, decay=0.03)
mu = mix((0, blip, 0.35), (0.06, bell(E5, 0.4, ratio=2.0, index=1.2, decay=0.14), 0.7),
         (0.14, bell(B5, 0.4, ratio=2.0, index=1.2, decay=0.14), 0.7), (0.22, bell(E6, 0.8, ratio=2.0, index=1.6, decay=0.3), 0.8))
save("sfx_market_up", reverb(mu, 0.28, 0.9, 0.45))

# Market down: the same blip, then a darker falling three-step (B5 → G5 → E5) over a low pulse — pay attention.
md = mix((0, blip, 0.35), (0.06, bell(B5, 0.4, ratio=1.4, index=1.0, decay=0.14), 0.7),
         (0.15, bell(G5, 0.4, ratio=1.4, index=1.0, decay=0.14), 0.7), (0.24, bell(E5, 0.9, ratio=1.4, index=1.4, decay=0.32), 0.8),
         (0.24, bell(E3, 0.7, ratio=1.0, index=0.5, decay=0.25), 0.45))
save("sfx_market_down", reverb(md, 0.3, 1.0, 0.5))
