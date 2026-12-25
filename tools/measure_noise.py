"""Measures the sensor's noise from the test files Xlab saves, and compares it with noiseFor() in Raw.kt.

Usage: python tools/measure_noise.py FILE:ISO:FRAMES ...
FILE is a ..._TEST.dng.bin, ISO and FRAMES ("average kept") are in the comment of the photo taken with it.
Needs numpy and rawpy.

A test file holds the merged burst, and each of its pixels is the average of 16 sensor pixels. So its variance times 16
times the frames is that of one sensor pixel in one frame. Texture only ever adds to it, so the quietest twentieth of all
8x8 blocks is taken, times 1.6 because those are also the luckiest ones. Good to about a factor of two, no better.
"""
import sys

import numpy as np
import rawpy

BLACK, WHITE, PIXELS = 1024, 65535, 16


def blocks(a):
    h, w = (n - n % 8 for n in a.shape)
    return a[:h, :w].reshape(h // 8, 8, w // 8, 8).mean((1, 3)).ravel()


def measure(path, frames, edges):
    raw = (rawpy.imread(path).raw_image.astype(float) - BLACK) / (WHITE - BLACK)
    level, noise = [], []
    for j in (0, 1):
        for i in (0, 1):
            p = raw[j::2, i::2]
            # the second difference both ways is blind to gradients
            d = (4 * p[1:-1, 1:-1] - 2 * (p[1:-1, :-2] + p[1:-1, 2:] + p[:-2, 1:-1] + p[2:, 1:-1])
                 + p[:-2, :-2] + p[:-2, 2:] + p[2:, :-2] + p[2:, 2:]) / 6
            level.append(blocks(p[1:-1, 1:-1]))
            noise.append(blocks(d * d))
    level, noise = np.concatenate(level), np.concatenate(noise)
    for low, high in zip(edges, edges[1:]):
        here = (level > low) & (level <= high)
        yield np.percentile(noise[here], 5) * 1.6 * frames * PIXELS if here.sum() > 60 else None


edges = np.geomspace(.0005, .9, 12)
middles = np.sqrt(edges[:-1] * edges[1:])
print("Variance of one pixel in one frame, in millionths of the sensor's range squared, by brightness")
print("  ISO         " + "".join(f"{m:9.4f}" for m in middles))
for argument in sys.argv[1:]:
    path, iso, frames = argument.rsplit(":", 2)
    iso = int(iso)
    print(f"{iso:5} measured" + "".join("        -" if v is None else f"{v * 1e6:9.2f}" for v in measure(path, float(frames), edges)))
    print("      model   " + "".join(f"{(2.5e-7 * iso * m + 5e-7 + 5e-13 * iso * iso) * 1e6:9.2f}" for m in middles))
