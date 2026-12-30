# Looks

The films and presets of the editor, and everything else that was borrowed.

**Fuji** (Provia, Velvia, Astia, Classic Chrome, Reala Ace, Classic Neg, Nostalgic Neg, Pro Neg Hi, Pro Neg Std,
Eterna, Bleach Bypass): the `.table` files are adapted from
[abpy/FujifilmCameraProfiles](https://github.com/abpy/FujifilmCameraProfiles), licensed
[CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/). That project based them on the camera
matching profiles Adobe offers for an X-Trans IV camera. Changes: Provia's grey curve is undone first, blues
may turn at most ten degrees toward cyan and none toward violet so skies stay blue, and the tables are resampled, see `tools/make_fuji_looks.py`. The adapted tables carry the same license: credit the source, share
alike, and do not sell them.

**Kodak, Leica, Hasselblad, Canon**: original recipes written for this app, tuned by eye. Reds, oranges and yellows of
the last three were then adjusted by comparing the picture each camera makes with a neutral development of the same raw
file, for 13 public domain (CC0) photos from [raw.pixls.us](https://raw.pixls.us). The photos are listed in `tools/camera_photos.txt`
and the comparison is `tools/compare_cameras.py`; `docs/measurements.md` says how little it can prove. No color tables, profiles or
software from those companies are used.

**Warm, cool and black and white presets** (`warm-*`, `cool-*`, `mono-*`): original recipes written for this app.

**Sample picture** (`app/src/test/resources/sample.jpg`, only for tests): a crop of image 23 of the Kodak Lossless True Color
Image Suite. The site it comes from, [r0k.us](https://r0k.us/graphics/kodak/), understands the suite to be released by Kodak for
unrestricted use.

**Skin tones** in `SkinTest.kt`: the [Monk Skin Tone Scale](https://en.wikipedia.org/wiki/Monk_Skin_Tone_Scale) by Ellis Monk and Google,
[CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), unchanged, and the two skin patches of the
[ColorChecker](https://en.wikipedia.org/wiki/ColorChecker) chart. They only test the looks and are not part of the app.

**Lettering** (`res/font/barlow_*.ttf`): [Barlow](https://github.com/jpt/barlow) by Jeremy Tribby, unchanged, under the SIL Open Font License 1.1.
Its license is in `assets/fonts/Barlow-OFL.txt`.

**Finding faces** (`core/src/main/resources/com/xlab/core/face/frontal.table`): the numbers of `haarcascade_frontalface_alt2.xml` by
Rainer Lienhart from [OpenCV](https://opencv.org), Copyright (C) 2000, Intel Corporation, in a shorter form made by
`tools/make_face_table.py`. Its license is in `LICENSE.txt` beside it.

The names say what each look follows. None of these companies made or endorsed this app.
