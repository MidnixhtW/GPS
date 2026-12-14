#!/usr/bin/env python3
"""Writes a placeholder WAV for every clip id: 16 kHz mono 16-bit, 120 ms of 880 Hz at -12 dBFS with
10 ms fades, then 80 ms of silence. Standard library only.

Usage: tools/make_placeholder_clips.py <clip-ids.txt> <out-dir>

The shipping voice is recorded (see voice/README.md). This script still makes the two tones,
overspeed_tone and report_sent_tone, and stand-in clips for a voice folder that has no recordings yet.
"""
import math
import os
import struct
import sys
import wave

RATE = 16_000
TONE_MS = 120
FADE_MS = 10
SILENCE_MS = 80
FREQ = 880.0
AMPLITUDE = 10 ** (-12 / 20) * 32767


def samples():
    tone = int(RATE * TONE_MS / 1000)
    fade = int(RATE * FADE_MS / 1000)
    for i in range(tone):
        gain = min(1.0, i / fade, (tone - 1 - i) / fade)
        yield int(AMPLITUDE * gain * math.sin(2 * math.pi * FREQ * i / RATE))
    for _ in range(int(RATE * SILENCE_MS / 1000)):
        yield 0


def main(ids_path: str, out_dir: str) -> None:
    with open(ids_path, encoding="utf-8") as f:
        ids = [line.strip() for line in f if line.strip()]
    os.makedirs(out_dir, exist_ok=True)
    frames = b"".join(struct.pack("<h", s) for s in samples())
    for clip in ids:
        with wave.open(os.path.join(out_dir, f"{clip}.wav"), "wb") as w:
            w.setnchannels(1)
            w.setsampwidth(2)
            w.setframerate(RATE)
            w.writeframes(frames)
    print(f"wrote {len(ids)} clips to {out_dir}")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    main(sys.argv[1], sys.argv[2])
