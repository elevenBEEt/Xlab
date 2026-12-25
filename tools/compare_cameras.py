"""Estimates how Canon, Leica and Hasselblad change colors, from the photos in camera_photos.txt.

Usage: python tools/compare_cameras.py FOLDER     (downloads 700 MB into FOLDER the first time)
Needs numpy, scipy, Pillow and rawpy.

Every raw file holds the picture the camera made of it. That is compared with a neutral development of the same raw
file: white balance and a tone curve are fitted per photo, and one set of changes per hue for the whole brand. The
numbers have the meaning of the hue.* lines in the look files: turn in degrees, strength, lightness.

Four or five photos per brand cannot settle much. The count in brackets says how many of them show that hue at all, and
a hue in less than two is a guess. So the looks take only the direction of reds, oranges and yellows from here; greens,
blues and the curves are tuned by eye.
"""
import hashlib
import io
import pathlib
import sys
import urllib.request
from multiprocessing import get_context

import numpy as np
import rawpy
from PIL import Image, ImageOps
from scipy.optimize import least_squares

HUES = dict(red=0, orange=30, yellow=60, green=120, cyan=180, blue=240, magenta=300)
WIDTHS = [35 if h <= 60 else 60 for h in HUES.values()]
LIGHT = np.array([.2126, .7152, .0722])


def fetch(line, folder):
    address, name, digest = line.split()
    path = folder / name
    if not path.exists():
        print("downloading", name, flush=True)
        path.write_bytes(urllib.request.urlopen(address).read())
    assert hashlib.sha256(path.read_bytes()).hexdigest() == digest, f"{name} is not the file that was used"
    return path


def hue_of(p):
    r, g, b = p.T
    high, spread = p.max(1), np.maximum(np.ptp(p, 1), 1e-6)
    return np.where(high == r, (g - b) / spread, np.where(high == g, (b - r) / spread + 2, (r - g) / spread + 4)) * 60 % 360


def away(h, center):
    return abs((h - center + 540) % 360 - 180)


def pair(path):
    """Colors of the same places in the neutral development and in the camera's own picture."""
    with rawpy.imread(str(path)) as raw:
        made = raw.extract_thumb()
        if made.format == rawpy.ThumbFormat.JPEG:
            made = ImageOps.exif_transpose(Image.open(io.BytesIO(made.data))).convert("RGB")
        else:
            made = Image.fromarray(made.data)
        plain = raw.postprocess(half_size=True, use_camera_wb=True, output_bps=16, gamma=(1, 1), no_auto_bright=True)[::2, ::2] / 65535
    plain = plain / np.percentile(plain.mean(2), 90) * .45
    k = max(1, plain.shape[1] // 160)
    h, w = plain.shape[0] // k, plain.shape[1] // k
    plain = plain[:h * k, :w * k].reshape(h, k, w, k, 3).mean((1, 3))
    made = np.asarray(made.resize((w, h), Image.BOX)) / 255
    inner = slice(h // 10, -(h // 10)), slice(w // 10, -(w // 10))
    plain, made = plain[inner], made[inner]
    h, w = made.shape[:2]
    shift = lambda dy, dx: plain[3 + dy:h - 3 + dy, 3 + dx:w - 3 + dx]
    made = made[3:-3, 3:-3]
    alike = lambda d: np.corrcoef(shift(*d).mean(2).ravel() ** .45, made.mean(2).ravel())[0, 1]
    best = max(((y, x) for y in range(-3, 4) for x in range(-3, 4)), key=alike)
    match = alike(best)
    plain, made = shift(*best).reshape(-1, 3), made.reshape(-1, 3)
    good = (made.max(1) < .97) & (made.max(1) > .05) & (plain.max(1) < .95)
    plain, made = plain[good], made[good]
    # colorful places count for more, or greys would decide everything
    chance = np.ptp(made, 1) + .03
    some = np.random.default_rng(1).choice(len(made), min(500, len(made)), p=chance / chance.sum())
    return path.stem, plain[some], made[some], match


def encode(x):
    x = np.clip(x, 0, 1)
    return np.where(x <= .0031308, 12.92 * x, 1.055 * np.maximum(x, 1e-9) ** (1 / 2.4) - .055)


def change_hues(p, changes):
    """As in BakeLook.kt."""
    high, spread, h = p.max(1), np.maximum(np.ptp(p, 1), 1e-6), hue_of(p)
    colorful = np.minimum(1, 2 * spread / np.maximum(high, 1e-6))
    turn, strength, light = 0, 1, 0
    for center, width, (t, s, l) in zip(HUES.values(), WIDTHS, changes):
        d = away(h, center)
        share = np.where(d < width, .5 + .5 * np.cos(np.pi * d / width), 0) * colorful
        turn, strength, light = turn + t * 20 * share, strength * (1 + s * share), light + l * share * spread
    r, g, b = p.T
    c, q = np.cos(np.radians(turn)), np.sin(np.radians(turn)) / 3 ** .5
    k = (1 - c) / 3
    p = np.stack([(c + k) * r + (k - q) * g + (k + q) * b, (k + q) * r + (c + k) * g + (k - q) * b, (k - q) * r + (k + q) * g + (c + k) * b], 1)
    grey = (p @ LIGHT)[:, None]
    return np.clip(grey + (p - grey) * strength[:, None] + light[:, None], 0, 1)


def picture(plain, own, changes):
    curve = np.concatenate([[0], np.cumsum(np.exp(own[3:]))])
    return np.interp(change_hues(encode(plain * np.exp(own[:3])), changes), [0, .12, .3, .5, .7, .88, 1], curve)


def fit(job):
    title, photos = job
    start = np.zeros(21 + 9 * len(photos))
    for i in range(len(photos)):
        start[24 + 9 * i:30 + 9 * i] = np.log([.12, .18, .2, .2, .18, .12])
    low, high = start - 1.2, start + 1.2
    low[:21], high[:21] = -.8, .8
    own = lambda x, i: x[21 + 9 * i:30 + 9 * i]

    def miss(x):
        changes = x[:21].reshape(7, 3)
        # the last part keeps a hue that no photo shows at "no change"
        return np.concatenate([(picture(plain, own(x, i), changes) - made).ravel() for i, (_, plain, made, _) in enumerate(photos)] + [x[:21] * 1.5])

    x = least_squares(miss, start, loss="soft_l1", f_scale=.04, max_nfev=15, bounds=(low, high), x_scale=.1).x
    changes = x[:21].reshape(7, 3)
    shown = [sum(((away(hue_of(made), center) < 20) & (np.ptp(made, 1) > .15)).sum() > 80 for _, _, made, _ in photos) for center in HUES.values()]
    lines = [f"{n} [{k}] {t * 20:+.0f},{1 + s:.2f},{l:+.2f}" for n, k, (t, s, l) in zip(HUES, shown, changes)]
    return title + "\n   " + "  ".join(lines)


if __name__ == "__main__":
    folder = pathlib.Path(sys.argv[1])
    folder.mkdir(parents=True, exist_ok=True)
    wanted = [l for l in (pathlib.Path(__file__).parent / "camera_photos.txt").read_text().splitlines() if l and l[0] != "#"]
    with get_context("spawn").Pool(4) as pool:
        photos = [p for p in pool.map(pair, [fetch(l, folder) for l in wanted]) if p[3] > .9]
        jobs = []
        for brand in ("Canon", "Leica", "Hasselblad"):
            own = [p for p in photos if p[0].startswith(brand)]
            jobs += [(f"{brand}, {len(own)} photos", own)] + [(f"{brand} without {left[0]}", [p for p in own if p is not left]) for left in own]
        for text in pool.imap(fit, jobs):
            print(text, flush=True)
