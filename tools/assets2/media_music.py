"""Original promo soundtrack for the section 7 video (CC0). Pure numpy synthesis, no samples.

30 s, 48 kHz stereo WAV: detuned-saw pad over a D-minor-family progression, sine sub-bass, a soft plucked
arpeggio that densifies for take-off and climb, two filtered-noise swells (take-off, cloud break) and a
synthetic exponential-decay reverb (FFT convolution). Deterministic (fixed seed).

Run: python3 tools/assets2/media_music.py OUT.wav
"""
import sys
import wave

import numpy as np

SR = 48000
DUR = 30.0
N = int(SR * DUR)
t = np.arange(N) / SR
rng = np.random.default_rng(7)


def hz(midi):
    return 440.0 * 2 ** ((midi - 69) / 12.0)


def lowpass(x, fc):
    """One-pole low-pass; fc may be an array (time-varying)."""
    a = np.exp(-2 * np.pi * np.broadcast_to(fc, x.shape) / SR)
    y = np.empty_like(x)
    acc = 0.0
    for i in range(0, len(x), 512):  # block-wise with per-block coefficient keeps it fast enough
        ai = float(a[i])
        seg = x[i:i + 512]
        out = np.empty_like(seg)
        for j in range(len(seg)):
            acc = (1 - ai) * seg[j] + ai * acc
            out[j] = acc
        y[i:i + 512] = out
    return y


def saw(f, ph=0.0):
    return 2 * ((f * t + ph) % 1.0) - 1


def env_adsr(start, length, a, r):
    e = np.zeros(N)
    i0, i1 = int(start * SR), min(N, int((start + length) * SR))
    seg = np.arange(i1 - i0) / SR
    up = np.clip(seg / a, 0, 1)
    down = np.clip((length - seg) / r, 0, 1)
    e[i0:i1] = np.minimum(up, down)
    return e


# chord timeline (start s, length s, midi notes) - D minor family
CHORDS = [
    (0.0, 6.0, [50, 57, 62, 64, 65]),     # Dm(add9)
    (6.0, 5.0, [46, 53, 58, 62, 65]),     # Bbmaj7-ish
    (11.0, 6.0, [53, 60, 65, 67, 69]),    # F(add9)
    (17.0, 6.0, [48, 55, 60, 62, 67]),    # Csus2/add
    (23.0, 7.0, [50, 57, 62, 65, 69]),    # Dm
]

pad = np.zeros(N)
for st, ln, notes in CHORDS:
    e = env_adsr(st - 0.4 if st > 0 else 0.0, ln + 0.9, 1.4, 1.2) ** 1.5
    for m in notes:
        f = hz(m)
        v = sum(saw(f * d, rng.random()) for d in (0.996, 1.0, 1.004)) / 3
        pad += v * e * (0.7 if m < 52 else 0.45)
cut = 500 + 1400 * np.clip((t - 10.5) / 7, 0, 1) - 700 * np.clip((t - 23) / 3, 0, 1)
pad = lowpass(pad, cut)

sub = np.zeros(N)
for st, ln, notes in CHORDS:
    sub += np.sin(2 * np.pi * hz(notes[0] - 12) * t) * env_adsr(st, ln, 0.6, 0.6)

# plucked arpeggio: 100 BPM eighths from 6 s, sixteenths 11-23 s, sparse bells after 23 s
arp = np.zeros(N)
beat = 60.0 / 100
def pluck(start, midi, amp, decay=0.35, bright=1.0):
    i0 = int(start * SR)
    if i0 >= N:
        return
    L = min(N - i0, int(SR * decay * 6))
    s = np.arange(L) / SR
    f = hz(midi)
    tone = np.sin(2 * np.pi * f * s) + 0.35 * bright * np.sin(2 * np.pi * 2 * f * s) + 0.12 * bright * np.sin(2 * np.pi * 3 * f * s)
    arp[i0:i0 + L] += amp * tone * np.exp(-s / decay) * np.clip(s / 0.004, 0, 1)

tt = 6.0
k = 0
while tt < 29.0:
    chord = [c for c in CHORDS if c[0] <= tt < c[0] + c[1]][0][2]
    pattern = [chord[2], chord[3], chord[4], chord[3]]
    if tt < 11.0:
        step, amp, br = beat / 2, 0.16, 0.6
    elif tt < 23.0:
        step, amp, br = beat / 4, 0.12 + 0.05 * min(1, (tt - 11) / 6), 1.0
    else:
        step, amp, br = beat, 0.16, 1.4
    oct_up = 12 if tt >= 23.0 else 0
    pluck(tt, pattern[k % 4] + oct_up, amp * (1.0 if k % 4 == 0 else 0.7), 0.30 if tt < 23 else 0.9, br)
    tt += step
    k += 1

# noise swells (take-off roll, cloud break)
noise = rng.standard_normal(N)
sw = np.zeros(N)
for st, ln in ((9.0, 3.2), (15.6, 2.4)):
    e = np.clip((t - st) / ln, 0, 1) ** 2 * (t < st + ln + 0.25)
    sw += e
swell = lowpass(noise * sw, 300 + 3500 * sw) * 0.5

mixL = 0.30 * pad + 0.35 * sub + arp + swell
mixR = 0.30 * np.roll(pad, 240) + 0.35 * sub + np.roll(arp, 360) + swell * 0.9

# synthetic reverb: exponentially decaying noise impulse response, FFT convolution
L = int(SR * 2.4)
ir_t = np.arange(L) / SR
def reverb(x, seed):
    r = np.random.default_rng(seed).standard_normal(L) * np.exp(-ir_t / 0.55)
    r[:int(0.02 * SR)] = 0
    n = 1 << int(np.ceil(np.log2(len(x) + L)))
    y = np.fft.irfft(np.fft.rfft(x, n) * np.fft.rfft(r, n), n)[:len(x)]
    return y / np.max(np.abs(r)) * 0.012
outL = mixL + reverb(mixL, 1)
outR = mixR + reverb(mixR, 2)
fade = np.clip(t / 0.8, 0, 1) * np.clip((DUR - t) / 2.5, 0, 1)
st = np.stack([outL * fade, outR * fade], 1)
st = st / np.max(np.abs(st)) * 0.79   # about -2 dBFS peak
pcm = (st * 32767).astype("<i2")
with wave.open(sys.argv[1], "wb") as w:
    w.setnchannels(2)
    w.setsampwidth(2)
    w.setframerate(SR)
    w.writeframes(pcm.tobytes())
print("wrote", sys.argv[1], "%.1f s" % DUR)
