# Looks

**Fuji** (Provia, Velvia, Astia, Classic Chrome, Reala Ace, Classic Neg, Nostalgic Neg, Pro Neg Hi, Pro Neg Std,
Eterna, Bleach Bypass): the `.table` files are adapted from
[abpy/FujifilmCameraProfiles](https://github.com/abpy/FujifilmCameraProfiles), licensed
[CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/). That project based them on the camera
matching profiles Adobe offers for an X-Trans IV camera. Changes: Provia's grey curve is undone first, blues
are held near their original hue so skies stay blue, and the tables are resampled, see `tools/make_fuji_looks.py`. The adapted tables carry the same license: credit the source, share
alike, and do not sell them.

**Kodak, Leica, Hasselblad, Canon**: original recipes written for this app, tuned by eye. No color tables, profiles or
software from those companies are used.

The names say what each look follows. None of these companies made or endorsed this app.
