"""Makes the Fuji color tables in app/src/main/assets/looks from abpy/FujifilmCameraProfiles (CC BY-NC-SA 4.0).

Usage: python tools/make_fuji_looks.py <folder of that project>

Those tables expect a picture without any contrast curve. A phone picture already has one, so each table
gets Provia's own grey curve undone first: Fuji builds every simulation on Provia as the standard. Greys
in the Provia look therefore stay as the phone made them, and every other look differs from it the way
Fuji's do.
"""
import pathlib
import sys

import numpy as np

SIZE = 33
NAMES = ["provia", "velvia", "astia", "classic chrome", "reala ace", "classic neg", "nostalgic neg",
         "pro neg hi", "pro neg std", "eterna", "bleach bypass"]


def read(path):
    lines = path.read_text().splitlines()
    n = next(int(l.split()[1]) for l in lines if l.startswith("LUT_3D_SIZE"))
    values = [[float(v) for v in l.split()] for l in lines if l and l[0] in "-0123456789"]
    return np.array(values).reshape(n, n, n, 3)  # blue, green, red


def sample(table, rgb):
    n = len(table)
    p = np.clip(rgb, 0, 1) * (n - 1)
    i = np.minimum(p.astype(int), n - 2)
    f = p - i
    out = 0
    for r in (0, 1):
        for g in (0, 1):
            for b in (0, 1):
                w = np.prod(np.where([r, g, b], f, 1 - f), axis=-1, keepdims=True)
                out = out + w * table[i[..., 2] + b, i[..., 1] + g, i[..., 0] + r]
    return out


def undo(rgb, grey):
    """Takes the curve off the strongest and weakest channel and keeps the hue, the way Adobe applies curves.

    Doing it to each channel alone turns blue skies purple.
    """
    low, high = rgb.min(-1, keepdims=True), rgb.max(-1, keepdims=True)
    back = lambda v: np.interp(v, grey, np.linspace(0, 1, len(grey)))
    share = (rgb - low) / np.maximum(high - low, 1e-6)
    return back(low) + (back(high) - back(low)) * share


def hue(rgb):
    r, g, b = np.moveaxis(rgb, -1, 0)
    high, spread = rgb.max(-1), np.maximum(rgb.max(-1) - rgb.min(-1), 1e-6)
    h = np.where(high == r, (g - b) / spread, np.where(high == g, (b - r) / spread + 2, (r - g) / spread + 4))
    return h * 60 % 360


def steady_skies(before, after):
    """Lets the film turn blues up to ten degrees toward cyan and none toward violet, with its own strength and light.

    Velvia and Classic Neg otherwise turn this phone's morning sky violet, and the pale part by the sun cyan.
    """
    was, now = hue(before), hue(after)
    wanted = np.clip(now, was - 10, was)
    share = np.clip((was - 185) / 15, 0, 1) * np.clip((255 - was) / 20, 0, 1)
    h = now + ((wanted - now + 180) % 360 - 180) * share
    low, high = after.min(-1), after.max(-1)
    # position of each channel between the weakest and strongest, from the hue
    k = (np.array([5, 3, 1]) + h[..., None] / 60) % 6
    turned = high[..., None] - (high - low)[..., None] * np.clip(np.minimum(k, 4 - k), 0, 1)
    return np.where(share[..., None] > 0, turned, after)


source = pathlib.Path(sys.argv[1]) / "cube lut"
target = pathlib.Path(__file__).parent.parent / "app/src/main/assets/looks"
provia = read(source / "provia_sRGB.cube")
n = len(provia)
grey = np.maximum.accumulate(provia[range(n), range(n), range(n)].mean(axis=1))
axis = np.linspace(0, 1, SIZE)
b, g, r = np.meshgrid(axis, axis, axis, indexing="ij")
colors = undo(np.stack([r, g, b], axis=-1), grey)
for name in NAMES:
    out = np.clip(sample(read(source / f"{name}_sRGB.cube"), colors), 0, 1)
    out = steady_skies(np.stack([r, g, b], axis=-1), out)
    data = np.array([SIZE], "<u2").tobytes() + np.round(out * 65535).astype("<u2").tobytes()
    (target / (name.replace(" ", "-") + ".table")).write_bytes(data)
    print(name, "greys", np.round(out[range(0, SIZE, 4), range(0, SIZE, 4), range(0, SIZE, 4), 1], 3))
