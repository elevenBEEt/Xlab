# What was measured, and how well

## Sensor noise (`noiseFor` in `Raw.kt`)

Script: `tools/measure_noise.py`. Input: the test files of ten HDR and Night photos from this phone, ISO 50 to 6400. They are
private and not in this repository, so the numbers below cannot be repeated without test files of your own.

Variance of one pixel in one frame, in millionths of the sensor's range squared, by brightness:

| | 0.0014 | 0.0054 | 0.021 | 0.042 | 0.083 | 0.16 |
|---|---|---|---|---|---|---|
| ISO 50 measured | 0.69 | (5.6) | (615) | 1.1 | 1.4 | 2.8 |
| ISO 50 model | 0.52 | 0.57 | 0.77 | 1.0 | 1.5 | 2.6 |
| ISO 1051 measured | | 2.0 | 6.0 | 11 | 20 | 41 |
| ISO 1051 model | 1.4 | 2.5 | 6.6 | 12 | 23 | 44 |
| ISO 6400 measured, two photos | 9.8, 34 | 16, 24 | 35, 36 | 55, 60 | 99, 91 | |
| ISO 6400 model | 23 | 30 | 55 | 88 | 154 | 283 |

Numbers in parentheses are texture in the scene, not noise. The model is good to about a factor of two; at ISO 6400 it is
too high in brighter parts. The phone itself claimed S = 0.00287 and O = 0 at ISO 6400, and S = 0.000836 and O = 0 at ISO 50.
Since version 0.8.1 the test record holds both what the phone claims and what is used.

`noiseFor` believes a phone that reports any O above 0. This phone never has. If it ever does, the record will show it.

## Canon, Leica and Hasselblad (`assets/looks`)

Script: `tools/compare_cameras.py`, photos: `tools/camera_photos.txt`. Five Canon and four photos each from Leica and
Hasselblad. The script leaves out one photo at a time to show how much hangs on each.

This is thin evidence. Only Canon's reds and oranges and Hasselblad's oranges are seen in three photos. Leica's reds, oranges
and yellows, Canon's yellows and Hasselblad's reds are seen in one, Hasselblad's yellows in none. Greens, cyans and blues are
seen in none, so what the script prints for them means nothing. The looks took a direction from it where it had one, and the
rest is tuned by eye. They are inspired by those cameras, not measured copies.

## "Cooler running" in version 0.6

Script: `tools/arm/count.sh`. ARM instructions per pixel, in an emulator, on a tiny picture, which inflates all of them:

| | 0.5 | 0.6 | 0.8 |
|---|---|---|---|
| Merge of six equal frames | 422 | 414 | 470 |
| Develop | 1014 | 684 | 696 |

So developing took a third fewer instructions. The phone's temperature was never measured, and "cooler" was a conclusion, not a
measurement. Version 0.8 does slightly more per frame but takes fewer frames, three or four instead of six. Since 0.8 the test
record holds the battery temperature and Android's heat status.

## Noise reduction in near black (`MOSTLY_NOISE`)

A striped surface, a quarter brighter and darker than its average, 15 simulated frames at ISO 6400. Each cell gives the
contrast of the stripes that is kept without and with the extra cleaning:

| Average brightness | 3 px stripes | 4 px | 6 px | 8 px | Speckle left |
|---|---|---|---|---|---|
| 0.002 | 36 %, 12 % | 52 %, 34 % | 73 %, 64 % | 81 %, 74 % | 0.0122, 0.0076 |
| 0.004 | 59 %, 45 % | 73 %, 63 % | 84 %, 80 % | 90 %, 86 % | 0.0091, 0.0056 |
| 0.008 | 88 %, 84 % | 94 %, 93 % | 98 %, 97 % | 98 %, 97 % | 0.0074, 0.0053 |

It removes about a third of the speckle. Coarse texture pays little for that. Fine texture in near black pays a lot: at 0.002
most of what was left of 3 px detail is lost. Whether that is the right trade is to be judged on real Night photos.
`DevelopTest` checks speckle and texture.
