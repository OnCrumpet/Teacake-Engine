#!/usr/bin/env python3
"""Computes the alarm, notification and ringing sounds of the system (/system/media/audio on Android) as WAV files.

usage: make_sounds.py OUTPUT_DIRECTORY FILE...

The melodies are written down here, so there are no recordings of others in the tree.
"""
import array
import math
import os
import sys
import wave

RATE = 22050


def note(name):
    """frequency of a note such as "C5" or "F#4" """
    steps = {"C": -9, "D": -7, "E": -5, "F": -4, "G": -2, "A": 0, "B": 2}
    half = steps[name[0]] + (1 if "#" in name else 0) + 12 * (int(name[-1]) - 4)
    return 440 * 2 ** (half / 12)


# (partial, strength, decay per second)
BELL = [(1, 1.0, 2.5), (2.0, 0.5, 4), (3.01, 0.25, 6), (4.2, 0.12, 9)]
MARIMBA = [(1, 1.0, 7), (3.93, 0.35, 22), (9.2, 0.08, 45)]
SPOON = [(1, 1.0, 6), (2.76, 0.6, 8), (5.4, 0.3, 14)]
PLUCK = [(1, 1.0, 9), (2, 0.4, 14), (3, 0.15, 20)]


def strike(out, start, frequency, partials, strength=1.0, seconds=1.8):
    first = int(start * RATE)
    count = min(int(seconds * RATE), len(out) - first)
    for partial, level, decay in partials:
        turn = 2 * math.pi * frequency * partial / RATE
        if frequency * partial > RATE * 0.45:
            continue
        for i in range(count):
            t = i / RATE
            out[first + i] += strength * level * min(1, t * 400) * math.exp(-decay * t) * math.sin(turn * i)


def beep(out, start, seconds, frequencies, strength=0.8, warble=0):
    first, count = int(start * RATE), int(seconds * RATE)
    for i in range(min(count, len(out) - first)):
        t = i / RATE
        edge = min(1, t * 150, (seconds - t) * 150)
        level = strength * edge * (0.6 + 0.4 * math.sin(2 * math.pi * warble * t) if warble else 1)
        out[first + i] += level * sum(math.sin(2 * math.pi * f * t) + 0.25 * math.sin(6 * math.pi * f * t) for f in frequencies) / len(frequencies)


def melody(seconds, partials, notes, step):
    out = [0.0] * int(seconds * RATE)
    for at, name in notes:
        strike(out, at * step, note(name), partials)
    return out


def morning_bells():
    return melody(4.0, BELL, list(enumerate(["C5", "E5", "G5", "C6", "G5", "E5"])) + [(8, "D5"), (9, "F5"), (10, "A5"), (11, "D6"), (12, "A5"), (13, "F5")], 0.25)


def four_beeps():
    out = [0.0] * int(1.2 * RATE)
    for i in range(4):
        beep(out, i * 0.14, 0.08, [2093.0])
    return out


def kettle():
    out = [0.0] * int(3.0 * RATE)
    for i in range(6):
        beep(out, i * 0.4, 0.36, [note("E5") * 2 ** (i / 12), note("B5") * 2 ** (i / 12)], 0.3 + 0.1 * i, 18)
    return out


def crumb():
    return melody(0.7, MARIMBA, [(0, "G5"), (1, "C6")], 0.09)


def teaspoon():
    return melody(1.2, SPOON, [(0, "E6")], 0.1)


def doorstep():
    return melody(1.0, PLUCK, [(0, "C5"), (1, "E5"), (2, "A5")], 0.12)


def tea_time():
    tune = ["G4", "C5", "E5", "G5", None, "E5", "C5", "E5", "A4", "D5", "F5", "A5", None, "F5", "D5", "B4"]
    return melody(4.8, MARIMBA, [(i, n) for i, n in enumerate(tune) if n], 0.2)


def old_telephone():
    out = [0.0] * int(3.0 * RATE)
    for i in range(24):
        strike(out, i * 0.05, 1046 if i % 2 else 1318, SPOON, 0.6, 0.5)
    return out


def stroll():
    tune = [(0, "E5"), (1.5, "G5"), (2, "A5"), (3, "G5"), (4, "E5"), (5.5, "D5"), (6, "C5"), (7, "D5"),
            (8, "E5"), (9.5, "G5"), (10, "A5"), (11, "C6"), (12, "A5"), (14, "G5")]
    return melody(4.0, PLUCK, tune, 0.25)


for path in sys.argv[2:]:
    samples = globals()[os.path.basename(path)[:-4].lower().replace(" ", "_")]()
    scale = 26000 / max(map(abs, samples))
    data = array.array("h", (int(s * scale) for s in samples))
    if sys.byteorder == "big":
        data.byteswap()
    with wave.open(os.path.join(sys.argv[1], os.path.basename(path)), "wb") as file:
        file.setnchannels(1)
        file.setsampwidth(2)
        file.setframerate(RATE)
        file.writeframes(data.tobytes())
