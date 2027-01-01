# What was measured, and how well

Most of this is from when Xlab merged several frames for each photo. The numbers stay as they were measured. What they say about noise and
smoothing holds for merged photos, and has to be measured again for a photo from one frame.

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

## Less work per photo in version 0.9

The same count, on a picture of 320x240 with a lens map of 5x5, which is closer to a real photo:

| | 0.8.3 | 0.9 |
|---|---|---|
| Merge of six equal frames | 336 | 159 |
| Develop | 578 | 392 |
| Look and JPEG together | not counted | 94, with grain 146 |

Counts leave out the other half of the change: pictures are now worked on in small parts that fit into the processor's cache,
instead of whole pictures fetched from main memory for every step. On the phone 0.8.3 took 1.1 to 2.4 s to merge, 1.4 to 2.9 s
to develop, 0.5 to 1.2 s for the look and 0.3 to 1.0 s to save, always at heat status 2 and about 40 C. How long 0.9 takes
there is not known yet; its test record lists every step.

The JPEG writer was compared with libjpeg at quality 97 on a picture that was never a JPEG: 38.78 dB and 1108 KB against
38.74 dB and 1133 KB.

## Exposure in version 0.11 (`Exposure` in `Develop.kt`)

Until 0.10 a photo was as bright as the camera's own reading, times 1 to 1.6. It could never get darker. In 14 test photos the
middle brightness (of 255) was 166 to 190 in a white hall and 56 to 91 for what stood under a roof before a bright sky. Photos
from the phone's own camera app, of other places, lie at 92 to 113. The new rule was tried on light worked back from those
14 finished photos, so these are estimates until new photos are taken:

| Middle brightness | 0.10 | 0.11 |
|---|---|---|
| White hall, 7 photos | 166 to 190 | 149 to 165 |
| Under the roof, 121847, 121854, 121907, 121914 | 56, 64, 91, 83 | 89, 94, 107, 108 |

The merge of a normal photo costs 14 % more instructions where nothing is blown out and 27 % more in a scene full of blown out
patches, because the short frame is now checked against what blew out the others. Developing costs the same.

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

## Edges before a bright sky in version 0.12

Frames were lined up to whole blocks of 2x2 pixels, so the short frame could lie a pixel beside the others. Where it took over from
them, a slope from dark to bright jumped by up to 13 %, which showed as an outline around blurred windows. Its place is now measured
to a fraction of a pixel (Lucas and Kanade), and only blown out pixels are replaced instead of whole blocks. Generated scenes with
three frames and hand movement, from `BracketTest`, four movements each:

| | 0.11 | 0.12 |
|---|---|---|
| Soft edge, largest error of a 16 pixel strip | 20 to 40 % | under 7 % |
| Sharp edge, pixels more than twice too bright or dark | 485 to 1262 | under 20 |

Filling in colors now follows edges (`Demosaic.kt`) instead of Malvar, He and Cutler's fixed filter. Same tests, average error on a
scale of square roots from 0 to 1:

| | Malvar | 0.12 |
|---|---|---|
| Color, dark beam before a sky three times past white | 0.0080 to 0.0140 | 0.0001 to 0.0018 |
| Color, red beside green | 0.0071 to 0.0077 | 0.0010 to 0.0047 |

Malvar's filter also showed 3 pixel stripes a quarter stronger than they are. The new one does not, so such detail looks a little
softer. In near black its finest stripes stand out from the noise about 7 % less.

Why frames are not all equally dark, as in Google's first HDR+ (Hasinoff and others, 2016): with this sensor's noise, four or five
frames at a quarter of the light leave two and a half to four times the noise in shade.

ARM instructions per pixel, counted as above: developing 393 to 402, merging a scene full of blown out patches 127 to 141.

## Edges after a shaking hand in version 0.13

At 1/50 s every frame of a burst is smeared along its own way. Around blown out places 0.12 replaced only the colors that were full,
so beside a window red could come from one frame and green and blue from the other, which painted cyan and green lines. Thin bars that
drowned in the light of the long frames were taken for something that had moved, and removed.

Now the steepness of edges near blown out places is compared between the reference and the darkest frame, tile by tile, upright and
level edges separately. If the middle tile differs by more than about a quarter of a stop, the hand shook differently, and
all four colors around a blown out place come from the darkest frame. Without a shake everything stays as in 0.12, which is sharper.
Middle difference measured: 0.00 to 0.21 without a shake, 0.38 and more with one.

Generated window with three frames, smeared by 1 to 10 pixels, from `BracketTest`, four different shakes:

| | 0.12 | 0.13 |
|---|---|---|
| Colored pixels along gray edges | 222 to 667 | 0 to 29 |
| Bar of 5 pixels before a bright sky, share that is gone | 34 % | 2 % |

ARM instructions per pixel, merging a scene full of blown out patches: 142 to 158. Other scenes are unchanged.

## Time on the phone, versions 0.10 to 0.12

From the test notes of Roja's own photos, Redmi Note 13 Pro 4G:

| | Cool (38 to 39.5 °C, 9 photos of 0.10 and 0.11) | Hot (41.3 °C, 4 photos of 0.12) |
|---|---|---|
| Taking the frames | 271 to 377 ms | 450 to 581 ms |
| Merge | 0.77 to 1.29 s | 1.83 to 2.29 s |
| Develop | 1.10 to 1.52 s | 2.05 to 2.66 s |
| Look and JPEG | 0.19 to 0.55 s | 0.63 to 0.72 s |

Three photos of 0.11, taken at 38.4 to 39.2 °C, are not in the cool column: merge and develop took up to 2.6 s each. The versions differ
too, so this does not show what heat alone costs.

This phone offers other apps no HDR or Night extension, on neither camera (CameraX Info 1.3.0, December 2026).

## Zoom and exposure by hand in version 0.14

A 1x photo is bit for bit the one of 0.13, for the same work (`tools/arm/bench.inc`: merge 157, develop 402 instructions per pixel).
At 2x only a quarter of the pixels is merged and developed. Counted on small pictures that is 31 % of the work for the merge and 32 %
for developing, less the bigger the picture.

Generated scenes: a burst that is cut before the merge differs from the same part of the whole one by 0.45 % on average, which is
noise. Twice the light in a photo exposed by hand comes out 0.98 to 1.02 stops brighter in the shade.

## Film glow, extras and editing in version 0.15

With everything off, the finished file is byte for byte the one of 0.14 for all looks, for the same work.

ARM instructions per pixel for sharpening, look and JPEG together, on a noisy picture of 480x360, without grain: 150.2 in 0.13 and in
0.15 without glow, 170.1 with light added to every pixel. In 26 real photos the glow touched 3 to 15 % of the picture. Finding the
bright spots of a 12 MP photo and spreading them takes 10 to 24 ms on the build computer.

Real film glow is measured nowhere here: its color and width follow published descriptions of halation, its strength was chosen by eye.

Straightening a 12 MP photo takes 145 to 170 ms on the build computer, a quarter turn 20 ms. Stripes of 4 pixels keep their full
contrast after 3 degrees. Not yet timed on the phone; each saved edit writes its time into the log.

## Windows in HDR and skin tones in version 0.16

Generated room with a view through a window five stops brighter, from `BracketTest`:

| | Short frame as before | Darker frame |
|---|---|---|
| Average of the room, of 255 | 109.6 | 109.5 |
| Average of the view | 250 | 240 |
| Share of the view that is plain white | 55 % | 3 % |

Noise in the view stays under 3 %. No photo from the phone has shown this yet. The test note says how much of each dark frame was too
bright and which one was used.

The tone curve of a look used to bend red, green and blue each on their own, which turned light skin toward yellow and dark skin toward
red. Now the middle color keeps its place between the other two. Largest turn of hue (CIELAB) over ten Monk skin tones and two
ColorChecker patches, leaving out tones too weak in color to judge: Neutral 6.9 degrees before, 1.9 now. Films stay within 10. Velvia
makes one pale tone 12 degrees greener, as its table does. In four real photos 95 % of the pixels change by at most 1 of 255.

## Haze, faces and lamp edges in version 0.17

A lens spreads a little of all light over the whole picture. In four selfies with a lamp behind, the darkest places held 3.5 to 4.7 % of
the average light, outdoors 1 to 3 %. The old lift of the shadows then raised it up to five times. Now the haze is measured per photo from
the darkest places and taken out before anything else is decided, and what is far darker than the shade of a scene is lifted less and less.

Drawn scene with a lamp behind someone, five noisy frames at ISO 100, levels of 255:

| | Before | Now |
|---|---|---|
| Black shirt | 84, grain 1.7 | 22, grain 2.4 |
| Black hair | 79, grain 2.0 | 10, grain 3.5 |
| Face | 111 | 115 |
| Wall | 216 | 214 |

A face is lit by changing only what has the color of its skin. Changing all shadows also raised hair beside a bright wall and black cloth,
as these are often just as light as a face in shade.

White lamp that moved between the frames, pixels with a colored tint: 246 to 327 before and at most 77 now at a hard edge, 309 to 635
before and none now at a soft one.

ARM instructions per pixel (`tools/arm/bench.inc`): merge 241 before and 252 now, develop 646 and 664. Finding the face comes on top and
is written into the log. Photos were judged on scenes rebuilt from finished JPEGs, not on raw data.

## Faces, skin and thin edges in version 0.18

**Dim room, light of a window on the face.** The room was made half a stop brighter and its shadows lifted as far as they go, then only
the skin was made darker again. So hair and cloth stayed grey. Now light on a face counts as the picture, and the room behind may stay dim.
Drawn from the light levels of a real photo: hair .27 of white before and at most .19 now, dark shirt .35 and at most .29.

**Skin in Neutral.** The look alone made skin 1.3 to 1.5 times as colorful as it is, now 0.78 to 1.1 times. Mean strength of color
(CIELAB) in six scenes, rebuilt from finished JPEGs, beside photos of the same places from the phone's own camera app:

| | Phone | 0.17 | 0.18 |
|---|---|---|---|
| Window beside | 26 | 36 | 27 |
| Window, dim room | 18 | 24 | 20 |
| Room, light from one side | 28 | 56 | 40 |
| Wall lamps behind | 16 | 30 | 23 |
| Ceiling lamp behind | 22 | 29 | 22 |
| Living room | 31 | 38 | 30 |

**Thin things before a bright window.** A hair is thinner than the distance between two pixels of one color, so it turned green or purple.
Such an edge now takes its color from all the light around it, and none from what is close to the sensor's limit. Color can only be taken
away there, never added. Drawn scenes of 256 by 192 pixels, three frames up to 1.7 pixels apart, pixels with a clearly wrong color:

| Window, 1 is white | Hair before | Hair now | Net before | Net now |
|---|---|---|---|---|
| 0.5 | 71 | 0 | 252 | 186 |
| 1.2 | 2271 | 12 | 13186 | 157 |
| 3 | 4075 | 450 | 29471 | 48 |
| 8 | 1871 | 645 | 20280 | 77 |

ARM instructions per pixel: develop 664 before and 679 now, merge unchanged. None of this has been tried on the phone yet.

## Dim rooms in version 0.19

First photos of 0.18 from the phone in dim rooms, all at ISO 6400 and 1/30 s and up to seven times darker than the phone's metering
asked for. Cloth, hair and skin had blotches of color 10 to 30 pixels wide. The merged picture holds plain noise that differs from pixel
to pixel, just as much as expected. But colors were averaged over 17 pixels at most, which is too little when it is this dark.

Color is now also averaged in cells of 8x8 and of 32x32 pixels, and gives way to these where it differs by no more than noise would.
Weak stuck pixels are found once more in the merged picture, where there is less noise to hide them. And a dim room gets 1/20 s.

Strength of color noise (CIELAB, a and b together) in a dark room, rebuilt from a finished JPEG with the noise and the lens map of
this phone, five frames that do not move:

| | 0.18 | 0.19, 1/30 s | 0.19, 1/20 s |
|---|---|---|---|
| Black cloth | 21.9 | 6.0 | 4.9 |
| Skin in the shade | 7.8 | 2.0 | 1.5 |
| Wooden door | 4.9 | 1.9 | 1.7 |

In drawn scenes: blotches on black cloth 14.3 of 255 before and 3.6 now. Weak stuck pixels more than 25 levels too bright: 26 of 48
before, 5 now. Colored stripes of 16 pixels keep at least 88 % of their color as before, those of 8 pixels 80 % instead of 85 %. Stripes
of 4 pixels that are buried in noise keep 58 % of their contrast instead of 62 %.

ARM instructions per pixel: develop 679 before and 704 now, merge 251 and 255. Taking five frames of 1/20 s takes up to 83 ms longer
than of 1/30 s, and nothing more on a warm phone, whose frames came 67 ms apart. None of this has been tried on the phone yet.

## Fewer trips to main memory in version 0.20

On the phone, developing took 0.9 to 1.9 s, several times longer than its number of instructions explains. Counted with a simulated cache,
it fetched 2.85 lines of 64 bytes from main memory for every pixel, while the picture itself is only a seventh of a line. Each core
worked on 32 rows at once and kept about 800 KB, but only has something like 256 KB close by. That size is taken from a chip with the
same cores (MediaTek MT8186: 128 KB for each small core, 256 KB for each big one, 1 MB for all), as none is published for this one.

Now a core works on two rows at a time. Every step remembers only the rows the next steps still need, and new rows take the place of the
oldest instead of moving everything up. The parts are 192 instead of 256 pixels wide, and the tables for brightness half as large.

| Lines from main memory per pixel, cache for one core | 0.19 | 0.20 |
|---|---|---|
| 256 KB | 2.85 | 0.92 |
| 512 KB | 2.21 | 0.61 |

Simulated with cachegrind (32 KB first level, one thread, 1024 by 768 pixels, no reading ahead). The price is 5 % more instructions, as
narrower parts overlap more. On a computer with 2 MB for each core that makes it 7 % slower. How much faster it is on the phone has not
been measured yet. For that the test note now says how many cores were busy during each step, and what caches the phone reports.

The picture is the same: 0.5 % of all color values differ, by 1 of 1023, because of the smaller tables. Without them it is the same bit for bit.

## Dim rooms stay dim in version 0.21

At night photos came out far brighter than those of the phone's own app, and what was lifted was mostly noise. Two scenes were taken with
both apps within minutes. Average levels of 255, with the photos of 0.20 turned back into raw light and developed again:

| | Phone's app | 0.20 | 0.21 |
|---|---|---|---|
| First room, whole picture | 84 | 125 | 94 |
| Lit wall | 180 | 230 | 193 |
| Wall in the shade | 124 | 193 | 141 |
| Black shirt | 14 | 67 | 31 |
| Second room, whole picture | 73 | 127 | 94 |

The cause was the exposure Xlab chooses itself: it lifted shade as in a room by day. Now the light the camera measured tells how dim a
place is, from 0 in a room with its lamps on (150 seconds times ISO) to 1 with a single lamp (900). There shade is lifted less, the whole
picture comes out up to 1.6 stops darker, and only a face is held up. Average level of the face before and after: 141 and 130 in the first
room, 122 and 104 with two lamps right behind the person. Of 15 night photos, those in well lit rooms change by at most 12 levels.

Grain on black cloth, in a dark room rebuilt with the sensor's own noise, falls from 8.0 to 3.4 (lightness, spread), as it is no longer
lifted. Nothing changes by day.

Tried on the phone the same evening: six scenes, each taken with 0.21 and with the phone's app within two minutes. Average level of the
whole picture, 0.21 and the phone's app: 88 and 99 in the dimmest room, 112 and 103, 127 and 117 in better lit ones. With lamps in the
picture 0.21 is still brighter: 111 and 99, 103 and 62, 130 and 83. The lamps make the camera measure a bright place there.

## Less smoothing and more light at night in version 0.26

Brightness was smoothed as strongly as color, which turned skin and wood into mush. Now it is smoothed half as much, except where it is
dark enough to be mostly noise: there less smoothing brought back three times the grain and no detail. Color is cleaned as before.

Measured in the dark room of 0.19, rebuilt with this sensor's noise. Detail is how much of the true fine contrast is left, grain is what
was added to it, in levels of 255. "Still" stands for frames of 1/10 s, which Xlab takes when phone and scene hold still:

| | Wooden door, detail | grain | Face, detail | grain | Black shirt, grain |
|---|---|---|---|---|---|
| Photo in 0.24, 5 of 1/20 s | 52 % | 2.5 | 85 % | 3.7 | 5.4 |
| Photo with less smoothing alone | 54 % | 2.9 | 86 % | 4.3 | 5.4 |
| Photo, still, 4 long frames | 69 % | 3.5 | 91 % | 4.0 | 3.0 |
| Night in 0.24, 15 of 1/30 s | 50 % | 2.5 | 82 % | 3.4 | 4.7 |
| Night, still, 15 of 1/10 s | 72 % | 2.6 | 93 % | 2.8 | 1.5 |

Drawn lines two pixels wide, a tenth brighter and darker than a lit surface: 32 % of their contrast before, 62 % now. ARM instructions
per pixel for develop: 709 before, 711 now.

In the simulation nothing moves and nothing shakes. How calm a hand is, and how much of its shake the lens takes away in 1/10 s, has not
been measured on the phone yet. The test note says for every photo what was seen and decided.

Whether something moves is seen in two copies of the live picture of 48 by 64 points. In drawn scenes with head and shoulders before a
wall, a movement of 13 pixels of the photo in 1/10 s was noticed in 127 of 128 pairs, one of 19 pixels always. Of 160 pairs in which
nothing moved, 156 counted as still, with a hand that shifted the picture by up to 5 pixels in half of them.

## The focus and faces in version 0.27

Sometimes the camera calls the picture sharp with the lens far from where a face has to be. In 37 photos with a face that was sharp enough,
the lens stood at 0.43 to 1.71 times the nearness that goes with the size of the face, and at 3.2 times in one that was blurred. So when the
camera itself reports a face in the live picture and the lens is set to more than twice that nearness or less than a third of it, and more
than a diopter off, it focuses once more on that face. That can take up to 1.5 s, and nothing when the focus fits. It does not help where no
face is seen.

Xlab's own search looked at every other place only for heads of up to 50 points, in a small copy of 290 by 220 points. These got half as
many votes as larger ones, in drawn faces 0 to 14 where 7 are needed, and now 18 or more. Where it finds none, the face the camera saw
is used for the brightness. Whether this phone's camera looks for faces, and whether that costs heat, is not known yet: the test note says
which face the camera saw and what was done about the focus.

## Warm light in version 0.28

The camera makes white white in any light. In 57 photos of one evening its help for blue was 0.14 to 0.68 stops less than for red under
cold lamps, and 0.65 to 0.97 stops more under warm ones, with nothing in between. The same lamps came out golden in the first case and
white with blue bands in the second. Now half of that lead of blue over red is taken back: about a third to four tenths of the warmth,
counted from light as cold as by day. Cold light and a white balance chosen by hand stay as they are.

In a drawn room a beam with a fifth more blue than the rest is no longer blue, a white wall turns slightly cream, and the brightness stays.
How much to keep was chosen by eye, on finished photos recolored that way. It has not been tried on the phone. The live picture and
Fast 8 MP photos keep the phone's own white balance.

## Colored dots in version 0.29

In 53 full size photos of one evening the same small colored dots came back at the same places, one of them in 11 photos. Seen up close
they are two kinds. In some, two pixels side by side are faulty. Each has a bright neighbor then, and Xlab took that for a tiny lamp. The
others lie in the three outermost rows and columns, which were never checked. Now a lamp has to light at least two neighbors, the second
one with a quarter of the light of the first, and the edge is checked as well.

In drawn frames 84 of 96 such pixels were left before, and none now. Of drawn stars as many stay as before: all of them, except up to 3 of
40 when the lens draws them sharper than a pixel. Three or more faulty pixels in one place are still taken for a lamp.

## Blacks in HDR in version 0.30

In two scenes taken in Photo and in HDR, white came out alike, but black things were 0.3 to 0.8 stops lighter in HDR. It lifted everything
dark by more, black things as well. What HDR lifts more than Photo now ends one stop below the shade of the scene. In a drawn room, green
in levels of 255:

| | Photo | HDR before | HDR now |
|---|---|---|---|
| black cloth | 24 | 32 | 24 |
| black cloth in the light of the lamp | 39 | 50 | 42 |
| shade | 78 | 93 | 93 |
| wall | 167 | 166 | 166 |

What is black but shines right under a lamp stays grey there.

## Lamps in the live picture in version 0.31

Before a long frame Xlab looks whether anything moves in the live picture. A lamp there is white however long the camera exposes. When the
exposure changed by 5 to 10 % in between, everything else changed and the lamp did not, which was taken for movement: in drawn pictures 0
of 8 pairs counted as still, and now all 8. What is white in both pictures no longer counts. Things that move or appear are noticed as
before, also while the exposure changes.

## Pace of the sensor frames, version 0.37

Notes of 55 photos from version 0.25: with 20 to 33 ms of exposure a frame came every 58 to 67 ms, with 50 ms every 67 to 96 ms.
All were asked for with the best sharpening and noise reduction, which sensor frames should not use and which Android says may slow
the camera down. Now they ask for the fast ones, which may not. Whether the camera gets faster has not been tried on the phone:
the notes now also hold the pace the camera itself claims for sensor frames ("the camera's own pace").

## The night sky in version 0.40

A night sky came out at 40 to 59 of 255, as a camera's reading aims at grey, and next to no light comes from it, so it showed mostly
noise. Most of that is coarse, wider than 8 pixels. In twelve photos a night sky had 17 to 98 millionths of the exposure the phone
measured, and walls by lamplight 230 and more. So what is even, reaches the upper edge and has less than 150 millionths counts as sky. It
gets darker, to 18 to 30 of 255, and smoother. Every place in it is judged by its own light: what is dark already stays, and from 60
millionths on the effect fades. So a sky that gets lighter toward a lamp stays one soft fade. The exposure slider needs no correction, as the
phone's reading holds it already. Four real skies, developed again from light worked out from the finished photos:

| | before | now |
|---|---|---|
| level | 57, 59, 41, 40 | 24, 18, 23, 20 |
| grain | 3.4, 3.3, 2.6, 3.5 | 1.3, 1.5, 1.5, 0.6 |
| blotches, over 8 pixels | 2.4, 2.3, 2.3, 2.6 | 0.5, 0.8, 1.3, 0.3 |

Nothing else is smoothed. Two rooms did not change in a single pixel. Dark things right beside the sky, like the edge of a tree, get
darker with it, or they would melt into it. A first version left a light rim around trees, 37 beside the tree and 27 further away. Now
both are 26.

Very thin or faint wires can break up where they hardly differ from the sky. Without a sky it costs 8 of 711 instructions per pixel.
None of this has been tried on the phone.

## Rooms with a lamp in the picture in version 0.41

A lamp in the picture makes the camera measure a bright place, so the room around it was treated as one with all its lamps on. How dark the
rest of the picture is now tells how dim it really is there. This only counts where the rest is more than 3.2 stops below white on average, nothing was tapped and no
face was found: whoever is in the picture comes first, and got darker with it. It counts more with every doubling of the part that is far
brighter than white, from 0.02 to 0.6 % of the picture. A first version did all of it between 0.1 and 0.3 %, and the shade of a drawn
room fell from 67 to 32 when a little more of the lamp came into view. Now it changes by at most 12 each time the lamp doubles.

Finished photos of 0.21, turned back into raw light and developed again, beside the phone's app within two minutes. Levels of 255:

| | Before | Now | Phone's app |
|---|---|---|---|
| One lamp, whole picture | 110 | 86 | 99 |
| lit wall | 183 | 151 | 149 |
| wall in the shade | 107 | 78 | 87 |
| black | 10 | 5 | 16 |
| Two lamps, whole picture | 103 | 80 | 62 |
| wall | 130 | 104 | 99 |
| wall in the shade | 127 | 98 | 73 |
| black | 5 | 2 | 9 |

The numbers behind it come from three photos with lamps, so they may not fit every room. Night mode takes no darker frame, so there the
lamp cannot be told from a white wall and nothing changes. It has not been tried on the phone.

## Would the graphics chip help? (26 December 2026)

`tools/phone/estimate.py` puts the phone's own step times next to what Arm's compiler says a shader takes on its Mali-G57. The two
denoisers, about 30 % of developing, are the best candidates: 93 ms at best on the graphics chip, 235 ms on eight cores.

With both working at once a whole photo would take between 10 % less and 3 % more time. Where in that range the phone lands depends on
waiting for memory, which cannot be worked out here. For comparison: photos developed on two cores instead of eight took about 60 % longer
to develop. Heat was not estimated.

## A shorter shutter for people in version 0.48

In 0.47 a face that moved in a room by day was smeared sideways, while the room behind it stayed sharp. The notes of 23 photos of people
taken by day say why: all had 1/33 to 1/30 s, at 39 to 141 seconds times ISO. The shutter only followed the light, never who was in the
picture. Six photos by lamplight had 239 and more.

People now get 1/50 s up to 160 seconds times ISO and 1/30 s up to 266, at ISO 6400 at most. 1/60 s would not hold whole flickers of a
lamp at 50 Hz. A burst rebuilt with this sensor's noise, one short and four long frames, once still and once moving by 700 pixels per
second. Fine contrast in levels of 255, in smooth skin (grain, part of it from the picture it was made of) and where there is most detail:

| Light | Shutter | Still: grain | detail | Moving: grain | detail |
|---|---|---|---|---|---|
| 83 | 1/30 s, before | 2.9 | 14.3 | 1.7 | 2.5 |
| | 1/50 s, now | 3.1 | 14.3 | 2.2 | 3.2 |
| | 1/100 s | 3.3 | 14.1 | 3.0 | 4.3 |
| 133 | 1/30 s, before | 3.0 | 14.4 | 2.0 | 2.6 |
| | 1/50 s, now | 3.2 | 14.3 | 2.5 | 3.4 |
| | 1/100 s | 3.6 | 14.2 | 3.3 | 4.5 |
| 240 | 1/20 s, before | 3.1 | 14.7 | 2.0 | 2.3 |
| | 1/30 s, now | 3.2 | 14.6 | 2.3 | 2.8 |

The smear is 40 % shorter by day, not gone. Night and lamplight are as before. It needs a face the camera itself sees before the photo.
None of this has been tried on the phone.

## The glow around windows in version 0.49

In a room by day the wall beside a window came out brighter the closer to the window it was, about 197 of 255 against 157 further away.
In the phone's own photos it was 130 against 148. The light is in the sensor's data already, on the black frame of the window as well as
on the wall, so it comes from the lens. The app took out only about a fifth of it beside the frame: the search for its strength ended too
early in all windows by day, and the darkest places forbid more than about half, as this lens spreads more light to some sides than others.

Now the search goes on to eight times the strength it had to stop at before, with a spread that is narrower at the lamp. The more of the
light there is haze for sure, the darker the places around the lamp get as a whole, 2.4 stops at most. That is part of the local tone, so
it costs nothing per pixel. People and what is seen through the window are left out.

If the only dark things are far from a lamp, they do not tell how much it glows, and the first version of this painted a dark ring around a
small lamp on a pale ceiling. So pale places beside a lamp may lose half a stop, and more only as long as they stay as light as those
further out. In 960 drawn ceilings, with no glow up to what this lens does, the darkest place beside the lamp is at most 11 levels darker than
the ceiling further out. With 0.48 it was up to 79, in 41 of the 192 without glow more than 12.

Strengths that explain the picture almost as well count together, so nothing jumps between two photos of the same place.

Drawn wall with a window, levels of 255, 16 and 36 pixels from the glass and far away:

| | Beside | Next | Away |
|---|---|---|---|
| Before | 199 | 165 | 156 |
| Now | 174 | 161 | 156 |
| A perfect lens, now | 155 | 155 | 155 |

A little glow stays, most of all right at the frame. The wall beside it can be slightly yellower than before.
Developed again from sensor data. Not tried on the phone.

## The wait before the first frame in version 0.50

Until now "taking the frames" began once the camera had been measured, so nobody saw how long the focus kept a photo waiting. The test note
now has the time from the button to the first frame, and how much of it went to which part of the focus and what ended that.

What the code says: with the lens at rest nothing is waited for. While the camera looks by itself a photo waits until it is done, 0.7 s at
most. Right after a tap it waits up to 1.5 s for the lens, and a second try on a face can take 1.5 s more. The brightness is never waited
for. The slowest case so far is a tap the camera does not answer: a photo taken then waits the full 1.5 s. The log now tells what
the camera said meanwhile, which has to be known before that can be made shorter without blurring a photo.

## A tap on something dark in version 0.51

A tap made the camera measure that one place only. In real photos it then asked for up to 2.5 times the light, and Xlab added up to
one more stop to lift what was tapped. Together that washed out the room. Now a tap never asks for more light than there was before it,
and brightens the photo by a third of a stop at most. A tap on something bright still darkens as before.

In a drawn room with black wood, where the camera asks for 2.5 times the light, the wall is at 145 of 255 without a tap and at 163 with one. Before
this change it was at 228. This has not been tried on the phone.

## The color of the haze in version 0.52

With only warm lamps on, dark things beside a lamp turned purple. The color of the haze was read from single points, and the darker a point
the more it counted. In a dark room those were a few black points with nothing but noise. Now it is read from whole squares, the ones with
the most haze count most, and when too little of the picture shows the haze it counts as grey.

A drawn box below a lamp, warm grey, with the haze grey and three patterns of noise (red, green, blue of 255, C++):

| Noise | Before | Now |
|---|---|---|
| 1 | 75, 81, 61 | 73, 71, 71 |
| 2 | 30, 35, 40 | 39, 39, 38 |
| 3 | 30, 35, 23 | 23, 23, 22 |

With a lamp in the picture developing takes 799 instead of 797 instructions per pixel, without one the same as before. Developed again from
sensor data, the purple beside a lamp is gone. Not tried on the phone.

## Where warm light turns white in version 0.53

Colors reach the sensor's limit one after another, so color has to be gone before the first one does. It went within the last 15 % below that
limit. On a wall lit by a warm lamp that is a step from warm to white with a hard edge, and white shapes lay around the lamp. Pale warm light
beside a lamp now loses its color over the upper half, but only where it comes out bright. Blue sky, strong colors and skin are treated
as before: at a middle brightness there is no white for a face to go over into, and it would turn grey.

A drawn warm wall that gets 2 % brighter at every step: the color fell by about 7 of 255 in one step, now by 1.9 at most. Developed again from
sensor data of seven window scenes the average color moves by 0.03 or less. Not tried on the phone.

## The black box of a lamp in version 0.54

With only a wall lamp on, its box was at 0 of 255 where the phone's own camera showed about 72. The lens' glow is measured so that the
darkest 1 % of the picture may turn black, and the box is about that large. The lit wall also looks just like glow. Now half of the glow
stays right beside a lamp when little of the picture tells how strong it is (6 % or less: half, 13 % or more: none).

Black hair in the glow of a lamp looks just like the box. So nothing changes further away from the lamp, nor around a face that was found.

| Brightness, 0 to 255 | 0.53 | 0.54 |
|---|---|---|
| Drawn wall with a lamp, the box | 0 | 69 |
| Lamp from sensor data, highlights cut off as in Photo mode, middle of the box | 26 | 78 |
| Black hair 60 pixels from a drawn lamp, picture 512 wide, no face found | 4 and 24 | 8 and 23 |
| Black hair 40 pixels away, face found | 15 and 46 | 17 and 46 |

Hair within about 40 pixels of a lamp gets clearly paler when no face is found. The lower part of the box is still darker and bluer than
the rest. Seven window scenes developed from sensor data came out exactly as before. Not tried on the phone.

## A face beside a lamp in version 0.55

In 0.53 and 0.54 a known face right beside a lamp lost most of its color when the picture was made much brighter, as at night: pale warm
light turns white early there, and skin is pale and warm. Now nothing around a known face does so, and neither does anything where the
glow lies on the whole picture alike.

| Color left, drawn tan skin at 80 % of the sensor's limit | Picture 2 times brighter | 4 times | 16 times |
|---|---|---|---|
| 0.52 | 0.28 | 0.21 | 0.18 |
| 0.53 and 0.54 | 0.28 | 0.08 | 0.06 |
| 0.55 | 0.28 | 0.21 | 0.18 |

The wall lamp developed from sensor data came out exactly as in 0.54. Not tried on the phone.

## Glow map in C++ in version 0.56

`lightFor` in `Light.kt` was the last full 12 MP Kotlin scan on the finish path. It now runs in `xlab.cpp`, reading the packed frame in place. Kotlin stays as the twin.

On this computer, a drawn 4080×3060 picture with a lamp, glow 0.5 and leak 0.3, eight rounds after three warmups:

| | Kotlin | C++ |
|---|---|---|
| `lightFor` | 16.0, 15.75, 16.75 ms | 10.25, 10.0, 10.0 ms |
| `lightFor` and JPEG encode | 173.5, 167.375, 168.5 ms | 158.25, 157.0, 156.375 ms |

ARM instructions per pixel, `aarch64-linux-gnu-g++ -O3 -ffast-math` and `qemu-aarch64`. Startup is taken off, as in the older counts:

| | 320×240 | 1280×960 | 4080×3060 |
|---|---|---|---|
| `lightFor` | 365 | 58 | 10.6 |
| `lightFor` and JPEG encode | 504 | 171 | not counted |

On 4080×3060, `lightFor` took 132140999 instructions more than filling the picture, over 12484800 pixels. The small pictures inflate the count. JPEG encode of 12 MP was not counted: the 1280×960 encode trace was already 25 GB. Not tried on the phone.

## Less copying across JNI

On a 12 MP photo, merge, develop and encode used to pass about 50 MB `float[]` / `int[]` arrays through `GetFloatArrayElements` /
`GetIntArrayElements`. On ART those calls can copy the arrays. `GetPrimitiveArrayCritical` would avoid the copy, but merge and develop
run for hundreds of milliseconds on several threads, and the JNI rules say a critical hold must be short: no blocking, and the VM may
stop GC meanwhile. The large pictures now live in direct `ByteBuffer`s. C++ reads them with `GetDirectBufferAddress`. The Kotlin arrays
stay, filled from those buffers, so the readable twins and `NativeTest` still compare the same numbers. Merge also returns the average
weight, which it already sums, so Kotlin no longer walks `weight` again.

Host, `NativeTest.fullSizeSpeed`, picture 4080×3060, three runs, C++ path:

| | merge of 4 | develop | look |
|---|---|---|---|
| before | 139, 163, 147 ms | 324, 326, 322 ms | 80, 81, 76 ms |
| after | 146, 131, 132 ms | 280, 286, 276 ms | 79, 78, 87 ms |

ARM instructions per pixel (`tools/arm/count.sh`): merge of 6: 268 before and after, merge of a normal photo 249 and 249, develop 733
and 732, develop without denoise 537 and 536. The math did not change. Not tried on the phone.

The first version copied every direct buffer back into a Java array at once, about 112 MB on a 12 MP shot, and the date stamp wrote
only the array, so encode missed it. The arrays are now made only when a caller reads them. The stamp writes both copies. After
develop the merge buffers are released.

Host, same 4080×3060 picture, three runs, C++ path, merge then develop then encode:

| | merge of 4 | develop | encode |
|---|---|---|---|
| arrays copied at once | 133, 132, 133 ms | 285, 279, 291 ms | 102, 101, 100 ms |
| arrays made when read | 114, 113, 114 ms | 263, 291, 264 ms | 101, 99, 101 ms |

## Wider averaging of night blacks (`claude/night-blacks`, not taken)

Commit `41d2cf4` on `claude/night-blacks` tried to calm grain on black cloth in a dark room. Where noise was at least half the light,
brightness would come from 18x18 pixels instead of 7x7, compared by smoothed 2x2 blocks, and color would be cleaned more. That branch
was never tested, never compared between Kotlin and C++, and never timed. It is 139 commits behind current `main`.

The same drawn scenes as that branch, five frames at ISO 6400, develop with gain 4.7, denoise 0.6, auto 0.5. Grain is the spread of
lightness on the cloth, in levels of 255. Folds and hairs are how much of the contrast without noise is still there after denoise.
Kotlin, current `main` against that wider average put onto current denoise:

| | grain on black cloth | 24 px folds kept | 2 px hairs kept | 8 px folds kept |
|---|---|---|---|---|
| current `main` | 9.30 | 0.85 | 0.78 | 0.53 |
| 18x18 average, full blend | 4.53 | 0.75 | 0.65 | 0.25 |
| same, 35 % of the blend | 7.16 | 0.81 | 0.74 | 0.42 |

The wider average does calm the cloth. It also takes contrast from the folds and from hairs that catch the light. A smaller share of
the blend still loses fine folds. Current `main` already averages 7x7 and keeps the whole cleaned pixel where the dark is mostly noise
(`MOSTLY_NOISE` in `Develop.kt`). Putting the 18x18 path in would make night photos smoother and less detailed, so it is not in the app.

Not tried on the phone. No ARM instruction count: the change was not kept.

## Finish path and burst handoff

The developed 12 MP picture already lived in a direct buffer, and look + JPEG already read that buffer. What was left: `renderPhoto`
still asked for `PackedImage.data`, Fast 8 MP wrote YUV into an `IntArray`, a kept original called `lightFor` even with glow and leak
off, the JPEG parts were copied into the Java file one by one, a reader callback took only one image, and merge held the camera RAW
images until it was done.

Host, drawn 4080×3060 picture after develop, C++ path, `NativeTest.finishPathSpeed`. Glow 0.5, look and JPEG quality 97, then the
original at quality 97. Three runs, three rounds each, after one warmup:

| | lightFor | look and JPEG | original |
|---|---|---|---|
| before | 13, 9, 9 ms | 118, 114, 112 ms | 35, 34, 35 ms |
| after | 8, 8, 8 ms; 8, 8, 8 ms; 8, 8, 8 ms | 116, 114, 112 ms; 118, 114, 112 ms; 115, 113, 114 ms | 36, 34, 35 ms; 34, 33, 33 ms; 35, 36, 37 ms |

Look and JPEG stayed within a few milliseconds: that pass was already on the direct buffer. The original no longer builds an empty
glow map. On the phone the original encode now runs while the finished file is saved, so the extra wait is the longer of those two,
not their sum. That overlap was not timed on this computer. JPEG bytes of the look and of the original match the array path.
`renderPhoto` and Fast YUV no longer make the 50 MB array.

The burst drain and the copy that frees camera buffers cannot be timed without the phone. `CaptureHandoffTest` checks that every
waiting frame is taken and that a frame missing an image is left out. `RawCopyTest` checks that a copied RAW frame keeps every sensor
value and the row padding. Not tried on the phone.

## The color of lamp glow

The light a lens spreads around a lamp was already taken out in its own color when the glow was weak. Stronger glow made the darker strengths look as if they would paint a dark ring, so they were refused. Then too little haze was found, its color was not seen, and black hair and a black shirt stayed bright and blue beside a cold lamp, or warm beside a warm one.

Dark things in the glow now tell that the stronger haze is real. A pale ceiling with dark only far from the lamp still refuses those strengths, so no dark ring comes back. The color of the haze may also be a bit stronger than before, 0.6 of its light instead of 0.3.

Drawn person before a pale wall, lamp behind, levels of 255. Color is red minus green and blue minus green. Grey glow leaves both at 0.

| Hair | Weak glow, haze 1 | Strong glow, haze 2 | Stronger glow, haze 3 |
|---|---|---|---|
| Cold lamp, tint 0.5, before | -10.5, 9.0 | -34.9, 24.2 | -41.9, 29.4 |
| Cold lamp, tint 0.5, now | -6.2, 5.7 | -1.2, 1.5 | -14.0, 11.0 |
| Warm lamp, tint -0.5, before | 10.0, -11.7 | 26.2, -38.9 | 29.4, -41.9 |
| Warm lamp, tint -0.5, now | 5.7, -6.7 | 1.0, -1.2 | 13.5, -17.2 |

Hair in grey glow of strength 2 fell from 72 to 30. Weak glow of strength 1 stays about as light as before; its leftover color is smaller because more of the lamp's own color may be taken out. The pale wall beside the lamp stayed within 3 of the far wall. A ceiling with no glow, a window wall, a room whose HDR dark frame changes, a known face beside a lamp and warm light turning white stayed as they were. Kotlin and C++ agreed. Not tried on the phone.

## Faster merge, same picture

On the phone, merge of the 26 December notes was the slowest step: 12,460 ms across six shots. Align already used NEON for 16x16
tiles. Adding a frame, starting a row, dividing by the weight, and the HDR compare and mend still walked one block at a time. Those
loops now take four blocks at a time. The formulas are the ones in `Merge.kt`. Kotlin is unchanged. `NativeTest.mergeMatches` still
agrees with Kotlin to an average of 2.2e-8.

Host, drawn picture, C++ path, five runs after two warmups, this computer with 4 cores. Times in milliseconds:

| | merge of 6, 4080×3060 | HDR bracket, 4080×3060 | Night of 10, 4080×3060 |
|---|---|---|---|
| `main` | 125, 117, 117, 118, 117 | 172, 173, 159, 158, 160 | 217, 212, 208, 213, 209 |
| now | 126, 107, 103, 106, 110 | 141, 139, 141, 139, 144 | 211, 210, 204, 205, 198 |

Mean: Photo 119 ms to 110 ms, HDR 165 ms to 141 ms, Night 212 ms to 206 ms.

The same bench under `qemu-aarch64`, 1280×960, five runs:

| | merge of 6 | HDR bracket | Night of 10 |
|---|---|---|---|
| `main` | 239, 249, 243, 261, 238 | 354, 372, 378, 361, 385 | 404, 424, 449, 389, 382 |
| now | 243, 221, 216, 237, 249 | 279, 280, 272, 268, 266 | 324, 320, 326, 325, 321 |

Mean: Photo 246 ms to 233 ms, HDR 370 ms to 273 ms, Night 409 ms to 323 ms. qemu is not the phone.

ARM instructions per pixel (`tools/arm/count.sh`): merge of 6: 268 before and 259 now, merge of a normal photo 250 and 239, develop
732 and 733, develop without denoise 537 and 537. Not tried on the phone.

## The white tip of a lamp's beam, and a missed face beside it

This sits on 0.57 after the colored lamp glow and the faster merge. `versionCode` and `versionName` stay 60 and 0.57.

With darker frames, as in HDR, the sensor's limit is about 8 times brighter than white. The wall between a lamp and its beam came out as
bright as can be and still cream, and the beam beyond it, where even those frames are full, was a white shape of its own. What a lamp
makes brighter than white loses its color little by little: all of it at about 4 times white.

This is only done around a small lamp whose glow was recognised. By its color alone the wall cannot be told from a yellow wall in the sun
outside a window, and that has to stay yellow.

A known face beside a lamp already kept its color, from 0.55. Face detection can miss a profile at the edge of the picture. That skin is
pale and warm like the wall, and in HDR it is shown brighter than white, so it lost its color the same way. A cream wall is low both in
red minus blue, about 0.34 of its light, and in `(red + blue - 2 green) / light`, about -0.05. Pale and very pale skin are kept by that
second count, about 0.09 to 0.12. Golden and olive skin are low on that count and are kept by red minus blue, about 0.50. Either count
is enough. The beam still turns white. A beige, peach or tan wall can look like skin and keep more color. The skin check runs only when
a small lamp was recognised.

| Red minus blue, 0 to 255 | before this change | after |
|---|---|---|
| Drawn wall between lamp and beam | 23 | 6 |
| The same wall further away | 22 | 22 |
| Drawn yellow wall outside a window | 23 | 23 |

| Color left, missed profile beside a lamp, HDR | Picture 4 times brighter | 6 times | 8 times |
|---|---|---|---|
| Tan skin, before | 0.063 of 0.207 | 0.007 of 0.180 | 0 of 0.183 |
| Tan skin, after | 0.181 of 0.207 | 0.178 of 0.194 | 0.176 of 0.183 |
| Light skin, after | 0.123 of 0.139 | 0.121 of 0.129 | 0.121 of 0.125 |

| Red minus blue, pale missed face, gain 8 | red 0.50 | 0.60 | 0.72 |
|---|---|---|---|
| Pale `[1, 0.80, 0.70]`, main | 22.9 | 20.2 | 13.2 |
| The same, first skin check | 2.2 | 0.0 | 0.0 |
| The same, now | 22.9 | 22.7 | 22.4 |
| Very pale `[1, 0.86, 0.80]`, main | 14.2 | 12.5 | 13.7 |
| The same, now | 14.2 | 14.2 | 13.7 |
| Golden `[1, 0.84, 0.58]`, main | 35.4 | 31.2 | 21.9 |
| The same, now | 35.4 | 35.4 | 35.1 |

With only the cast check, that golden face fell to 0 beside the lamp. Both counts together keep it.

On this computer, `tools/arm/count.sh` develop of a picture with no lamp: 729 instructions per pixel, 732 on `main`. Without denoise 534 and 536. The skin check does not run when no small lamp was recognised.

Kotlin and C++ gave the same numbers. Not tried on the phone.

## Develop keeps the shading of the rows it still needs

On 26 December, notes of six photos said developing took 8,779 ms together: 819 to 1,262 ms on a cool phone, 3,509 ms when the phone
held the work to 4 of 8 cores. Develop was shading every finished row a second time, and `Crew` started one thread per core even when
the phone had already held the process to fewer.

Each tile now keeps the lens limit and the green shading of the rows the next steps still need. A finished row reads those, instead of
working the lens map out again. `Crew` looks at the cores this process may use after `settle`, and starts no more threads than that.
The test note ends with the thread count. Kotlin stays the twin: a division by 4 became a multiply by 0.25, which is the same number.

The picture of the host bench is the same bit for bit, hash `94da38cb` on 4080×3060 and `92c23c95` on 1280×960. That bench uses a
gentle lens map.

Steep lens shading is a different check. Kotlin and C++ stay within 1 of 1023 at heights 80, 96 and 330. Against current `main`,
the C++ picture can differ by 1 of 1023 on a few pixels when the library is built with `-ffast-math`. The same cases match bit for
bit without `-ffast-math`. Leaving `readBayer` as on `main` and storing the shading in a second pass also matches bit for bit, so
the stored row is the right row. The 1 of 1023 is rounding from compiling the extra stores, not a wrap of the row buffer. Height 80
is not a cliff: the same 1 of 1023 shows up at 76 and at 96.

`settle` runs before the thread count on purpose. A thread born on one core must be allowed to use every core again. On this
computer a `taskset` hold of 2 cores was widened, and Develop still started 4 threads. A kernel cpuset of 2 cores could not be
widened: affinity stayed 0-1, and Develop started 2 threads. The phone's thermal hold is that kind of cpuset. Not tried on the
Redmi Note 13 Pro 4G: a photo while it holds 4 of 8 cores should say so in the test note and end with 4 threads.

Host, drawn picture, C++ path, against current `main`, five runs after two warmups, this computer with 4 cores:

| | 1280×960 | 4080×3060 | 4080×3060, 2 threads | 4080×3060, 1 thread |
|---|---|---|---|---|
| `main` | 28.8, 30.3, 30.0, 29.3, 29.3 ms | 285, 286, 309, 300, 293 ms | 540, 528, 505 ms | 942, 950, 948, 944, 947 ms |
| this change | 28.4, 28.4, 29.3, 28.8, 32.0 ms | 281, 294, 282, 291, 284 ms | 525, 517, 489 ms | 1017, 932, 946, 925, 955 ms |

Mean of 4080×3060 on 4 threads: 294 ms on `main`, 287 ms now. Two threads: 524 ms and 510 ms. One thread: 946 ms and 955 ms.

ARM instructions per pixel (`tools/arm/count.sh`): develop 729 on `main` and 702 now, develop without denoise 534 and 510. Merge of 6
is 258 on `main` and 259 now. A normal photo merge stays 239. Not tried on the phone.

## Night keeps lamps (`claude/night-lamps`)

Night took every frame as the camera metered, so a street lamp and the light around it were blown out in all of them: Night mode takes
no darker frame (see above). Two ways were tried, the frames merged with the C++ of `main`, on a drawn night street with a lamp,
10 frames, ARM instructions per pixel (`aarch64-linux-gnu-g++ -O3 -ffast-math -static`, `qemu-aarch64`, 128×96, startup taken off):

| | merge of 10 Night frames |
|---|---|
| as metered, 10 alike (`main`) | 724 |
| 9 alike and one short frame 2.5 stops darker, as in HDR | 849 |
| 10 alike, one stop darker (this change) | 721 |

A short frame sends Night down the HDR path, which does 17 % more work, so it was left out. Instead, as in HDR+ (Hasinoff et al. 2016,
"Burst photography for high dynamic range and low-light imaging on mobile cameras"), every frame is taken one stop darker when the live
picture shows a lamp: at least 2 of its 48×64 points as good as white, and at most 15 %. The shutter stays and the ISO halves, or the
shutter gets shorter at the ISO floor, so taking the frames never takes longer. Develop brightens the picture back. Where it would have
to brighten more than 32 times, nothing changes. The live picture is read while the camera meters, and waited for 40 ms at most after.

`NightLampTest`, 160×120, ten frames with this sensor's noise at ISO 3200, and ISO 1600 one stop darker: of the lamp's glow between 1.05
and 1.85 times what the sensor holds, more than 200 points are blown out as metered and come back within 5 % one stop darker, in Kotlin
and in C++. Grain in deep shade (0.004 of the sensor's range) rises from 0.00095 to 0.00101, 6 %. Kotlin and C++ agree within 0.002.

Seven planted bugs (one point taken for a lamp, a white wall taken for a lamp, no upper limit, no darker frames, no gain guard, a shutter
not shortened at the ISO floor, an ISO below the floor) each made a test fail. `tools/mutation-check.sh` still catches all three KNEE
changes.

The same seven planted bugs were tried again after the setting and `Shooter.night` were wired through `nightLampOutcome`. Each still
made a test fail, and the files were put back. `./gradlew --parallel --continue test lint :app:assembleRelease` succeeded: `:core` 374
tests, 0 failed, 1 skipped (`NativeTest.crewStartsNoMoreThreadsThanAKernelHoldAllows`, this computer has no kernel cpuset); `:app` 109
tests, 0 failed; lint 0 errors and 11 warnings, none from this change; `:app:assembleRelease` wrote the unsigned release APK. Not tried
on the phone.

## White walls in a lit room

Dark wood and a bed pull the middle of the picture down, so the whole picture was made brighter and a large white wall glared. Now the
lightest quarter of the picture, without its lamps, is held near 170 of 255. This is only done with a lamp in view, in a room as light as
one with its lamps on, and less in a dim room, which is made darker already. With a face in the picture or after a tap nothing changes.

| Brightness, 0 to 255 | Before | Now | The phone's camera |
|---|---|---|---|
| Large white wall in a lit room, rebuilt from a finished photo | 188 | 175 | 167 |
| Middle of that picture | 144 | 133 | 138 |
| Drawn wall, before the look | 170 | 160 | |

Four other rooms and two portraits rebuilt the same way, seven window scenes and three lamps from sensor data came out exactly as before.
White walls behind a face are still too bright. Not tried on the phone.

## Memory of a Night photo

Since the handoff above every RAW frame was copied before merge. On Android such a copy lies in the app's own memory, 25 MB for each
frame, so 15 Night frames took about 376 MB beside the 110 MB the merge and the finished picture need. An app often gets 512 MB. This is
worked out, nobody has seen it end the app. Now up to 6 frames are copied, at most 150 MB, and longer bursts are read where the camera
left them, as before 0.57. The camera has room for 17 frames, so after a Night photo the next one may have to wait for its merge or be
taken as Fast 8 MP. The recording of a burst keeps only the middle of each frame again. Not tried on the phone.

## Test mode and memory

In Test mode every HDR and Night photo also makes a small copy of the merged picture. Since the merge stays in a direct buffer, each thread
that worked on that copy made its own Java array of the whole picture, 50 MB each. On this computer that was 203 MB more, or up to 389 MB
by another count, on top of the merge. Now the copy reads the buffer where it lies: 2 MB, and 3 ms instead of about 40. `data` and
`weights` also give every thread the same array now. If the small copy fails, the photo is still saved.

The time for "develop" in the notes of 0.57 has the small copy in it for HDR and Night in Test mode, so it does not compare with older notes.
From now on it does not. Not measured on the phone.

## Skin under warm lamps

Since 0.28 half of a warm lamp's lead of blue over red is taken back, so the room stays golden. Skin is warm already, and the same step
made it orange: worked out with this phone's own color numbers, through to the finished photo in Neutral. Now a known person's skin gets
three quarters of that step back. Only what is about as warm as the skin of the face counts, near the face, on arms and on the neck.

| Color strength (chroma in CIELAB) | Without the kept warmth | With it | Now |
|---|---|---|---|
| Light, tan and dark skin, warm lamp | 25, 26, 28 | 39, 41, 41 | 28, 29, 31 |
| The same, very warm lamp | 25, 26, 28 | 46, 49, 48 | 29, 30, 33 |
| White wall, warm and very warm lamp | 1, 1 | 13 to 14, 20 | 13 to 14, 20 |

A white wall beside a second, warmer lamp is as warm as skin, but it lacks more blue than it has red. By warmth alone it lost some partway and
got a greenish band: 203, 160, 87 became 190, 168, 124. The direction of the color, compared with that of the face, now tells them apart, and
that wall stays within 6 of 255.

Wood in the color of the skin is taken for skin and loses some warmth too, also far from the person. Skin stays orange when no face was
found. Photos without a warm lamp or without a face come out exactly as before and cost the same: develop stays at 689 ARM instructions
per pixel. With a face and a warm lamp it is 729 instead of 707, counted on a small drawn picture that is mostly skin, so a real photo
should need less.

All of this is drawn skin. It was not compared on a real photo of a person under warm lamps, and not tried on the phone.

## Faces in Night

Night is 0.3 stops brighter than the camera measured, by the slider "Night brightness". The limit for how light a face may get went up
with it, so a face in good light burned out in Night and not in HDR. Now that slider lifts the room, and a dark face, but not a face that is
light enough already. The exposure slider on the picture still lifts everyone.

| Drawn face in good light, red of 255, Night a third of a stop up | Room with its lamps on | Dimmer room |
|---|---|---|
| Without that third | 189 | 179 |
| Before | 210 | 199 |
| Now | 189 | 179 |
| The wall, before and now | 172, 172 | 153, 153 |

Drawn pictures only. Not tried on the phone.

## Blue beside a window

The lens spreads a window's daylight over what is beside it. That light was taken out in one color for the whole picture. The large dark
places far away have more of it together than the few beside the window, so they decided the color, and right at the window it is bluer.
Only a part of the light there can be proven as well, and what stayed kept its blue. So black hair and a black frame came out deep blue.

Now places close to the window tell which way its daylight leans. What still leans that way there takes the color of the pale
places a bit further out: grey by day, a little blue at dusk, or a yellow ring would lie around the window. How light it is does not
change, so a pale glow stays. Lamps and pictures without a window are the same as before. Something with far more color than the
glow, like a blue cup, stays blue.

Drawn window with glow that leans 0.3 near it and 0.15 further out, blue minus red of 255, Kotlin and C++ within 1:

| | Before | Now |
|---|---|---|
| Black hair right below the window | 53 | 0 |
| Hair 12 pixels further | 41 | 0 |
| Black frame | 54 | 0 |
| White wall beside it | 20 | 0 |
| Blue cup in the glow, 109 in grey glow | 128 | 129 |
| Blue shirt 45 pixels from the window, 84 in grey glow | not measured | 61 |

In a room that is a little blue itself the far wall is at 19, and the wall and the hair beside the window come out at 19 as well. Turned
fully grey, that wall was at 1.

Develop stays at 689 ARM instructions per pixel. Only pieces of rows with strong haze from a window take 33 more.

How much color a thing needs to be blue itself depends on how much of its light is glow for sure: more on black hair, less on a shirt. A blue
shirt right at the window, up to about 30 pixels in a picture 512 wide, still loses most of its color, and so does anything pale blue there.
Not tried on the phone.

## A window that fills more of the picture

How bright a room may get was limited by the lightest twentieth of the picture. A window is far brighter than white, so as soon as it
filled 5 % it alone set that limit, and the whole room went dark at once. Now a window does not count for that by day, and only slowly comes
in again from a fifth to nine tenths of the picture, where it is the view itself. Outdoors by day, in the evening and where a small lamp was
recognised nothing changes: there the bright part is the sky or a lamp.

Drawn pale room, window 8 times as light as white, wall in levels of 255, Kotlin and C++:

| Window fills | 4.5 % | 5 % | 12 % | 20 % | 40 % |
|---|---|---|---|---|---|
| Photo, before | 130 | 105 | 103 | 101 | |
| Photo, now | 130 | 130 | 128 | 125 | 119 |

HDR lost only 3 levels there, and now none. A room with its lamps on still gets darker at once when more than 5 % is far brighter than
white. A lamp that was not recognised counts as a window, and its room may get a little lighter. Not tried on the phone.

## A window and a lamp in one picture

Two things made a whole room lighter or darker at once, from a tiny change:

- Whether haze comes from a lamp is guessed from the haze alone. With a window and a lamp in one room a slightly lighter wall could turn that guess,
  and with it the rule for windows above. Now a clear window decides: 1.5 to 3 % of the picture brighter than about 1.5 stops. In photos with
  only lamps it was less than 1 %.
- The light of the room was read at one point, the lightest twentieth. When a window or lampshade grew or got brighter, that point fell from it onto
  the wall. Now it is the average of the lightest 15 %.

Largest step in drawn rooms, levels of 255:

| | Before both | Guess only | Now |
|---|---|---|---|
| Window and lamp, wall lighter by 1 % at a time | 11.5 | 0.5 | under 2 |
| Lampshade growing past 5 % | 15.7 | 15.7 | under 2 |
| Window dimmer at the bottom, 6 % more light at a time | | 24 to 28 | under 8 |
| Same window, growing by 1 % of the width at a time | | 29 to 31 | under 16 |
| 48 sweeps of light, size, wall and lamp: over 10 levels | | 32 | 12 |
| same, over 20 levels | | 14 | 4 |
| 330 random rooms, wall lighter by 3 % at a time: over 8 levels | 6 | 2 | 2 |

The four sweeps over 20 are those where the window reaches the place that was read. Of 18 photos rebuilt from their sensor data 16 came out exactly
as before. Two with lamps changed by 2 levels lighter and 3 darker on average, 5 at most. Not tried on the phone.

## Glowing spots after a swing of the camera

When the camera swings during the photo, the bright frame and the dark one may show quite different things at one place: there only green is
full, here it is all white. Green then came from the dark frame and red from the bright one, and the spot glowed green, yellow or pink. Now all
four pixels of such a place come from the dark frame, if the two differ by more than 30 to 60 %, neither has an edge there, and mixing them really
would make a stronger color than the dark frame has.

| Drawn scene, 60 random swings | Before | Now |
|---|---|---|
| Green, pink or yellow pixels that should not be there | 3087 | 1224 |
| Hand held still, pixels that are clearly off | 59081 | 58983 |

Without looking for edges 747 would be left, but a hand held still then got 10 % more pixels that are clearly off.

Someone who walks past a window that is just full must not bring this about. The dark frame is misplaced beside them, or shows nothing. So it is
not used where it is darker than what was full, or where the place is only a guess, unless the whole camera swung. Wrong pixels on the drawn
window, when the person moved between the frames:

| Window light, moved by | Before | Without that care | Now |
|---|---|---|---|
| 1.1, 40 pixels | 242 | 1805 | 242 |
| 1.1, 60 pixels | 1995 | 4633 | 1995 |
| 1.4, 40 pixels | 1644 | 2442 | 1644 |
| 1.4, 60 pixels | 3680 | 5107 | 3680 |

A photo with a swing stays blurred. The merge of a normal photo takes 248 instead of 240 ARM instructions per pixel, counted on a small drawn
picture. Not tried on the phone.

## Blue in Neutral

Neutral took light out of blue, a rule from version 0.7, when blue came out of developing much paler. Since then it made a pale blue room deep
blue, and dark blue lost all its red and green, so folds ran together. Now blue keeps its light. It is only turned slightly toward cyan, so
a sky does not look purple, and gets a little stronger. Colors of 255, straight through the table of the look:

| Going in | Before | Now | Without any rule |
|---|---|---|---|
| Pale blue wall 106 153 201 | 43 119 189 | 103 168 216 | 114 165 218 |
| Sky 107 158 224 | 20 106 203 | 99 169 232 | 114 166 233 |
| Blue cloth 26 64 150 | 0 0 118 | 9 73 163 | 21 65 164 |

Skies come out lighter than before. The other looks are as they were. Not tried on the phone.

## White walls behind a known face

A room that measures bright only because of its window or its lamps is made darker, so its walls do not glare. That was left out as soon as a
face was found, or the face would have got darker too. Now the room gets it either way, and the face alone stays as light as without it.

Drawn room in levels of 255, before the look, measured halfway between day and lamplight (`dim` -0.6):

| | Face not known | Known, before | Known, now |
|---|---|---|---|
| Light wall, window in view | 152 | 173 | 152 |
| Light wall, two lamps on it | 163 | 175 | 163 |
| Light skin, window in view | 106 | 128 | 127 |
| Dark skin, window in view | 58 | 105 | 105 |

By full daylight nothing changes. The light for the skin must not spill onto the wall behind the head, so beside the face only what has the color
of skin gets it. Around drawn heads of 60 and 100 pixels the wall is at most 5 levels lighter than further away, without that it was up to 23.
Where much of the light is haze the color says nothing, so a forehead in the haze of a window stays with the face (133, else 115 of 255).
A wall in lamplight as warm as skin cannot be told apart and stays as light as before. Hair and clothes follow the room. Not tried on the phone.

## Far places in the dark

In the dark the camera sometimes stops with the lens close by and calls that sharp. Of 283 photos with a note three had the lens in a wrong place,
all three in nearly no light, and the notes called all three sharp: a face at 7.06 diopters (since 0.27 checked by its size), a person with
the background sharp instead, and a yard at 2.13 diopters, 47 cm. Always going far there would blur a photo of oneself taken in the same light.

So Night takes two test frames when the light is at more than about half of what the live picture can show at most, the lens stands nearer
than 1.2 diopters, the camera sees no face, and nothing was tapped or set by hand. That fits 2 of the 283 photos. One frame is taken as it is
and one with the lens at 0.3 diopters. It stays far only if the middle gets sharper, nothing gets softer except
at the edge, and next to nothing there. Otherwise it goes back to where it was.

Finished photos turned back into sensor frames with the grain of ISO 6400, one part of them blurred by 17 pixels, which is what 1.8 diopters
do on this lens. Two levels of light:

| | Middle that gets sharper | Parts sharper for each one softer |
|---|---|---|
| Three far places, lens wrongly close | 52 to 100 % | 17 or more |
| Three photos of a person close by | 8 to 36 % | 4.4 or less |
| Limit | 45 % | 8 |

Something small close by, like a cup on a table, used to go out of focus. In the same three far places a drawn thing in the middle was put
in focus, in two levels of light for the place and for the thing. Without the thing
five of these six rightly go far, and in none of the five did anything away from the edge get softer. The darkest one stays as it is.

| Width of the thing | Goes far, before | Now |
|---|---|---|
| 200 pixels, 5 % of the long side | 10 of 12 | 7 of 12 |
| 300 pixels, 7 % | 10 of 12 | 5 of 12 |
| 400 pixels, 10 % | 9 of 12 | 1 of 12 |
| 600 pixels, 15 % | 8 of 12 | 0 of 12 |

So something thinner than about a tenth of the picture can still go out of focus. With faces switched off in the settings the camera reports none,
and then only this comparison protects whoever is close by.

A blur of 8 pixels is not noticed, so the lens stays. The other way round, a person blurred before a sharp background, is not covered when
the camera sees no face. The two frames and moving the lens take time in those photos, by estimate 0.5 to 1 s and at most 3.2 s if the
lens does not answer. The note says how long. Everything else starts as fast as before. Not tried on the phone.

## The table of the editor

Light, color, film, mixer and curves become one table. 6000 drawn colors through strong changes at once (exposure +2, contrast +60, highlights
-80, shadows +70, whites +30, blacks -40, warmth, tint, vibrance, saturation and a film at 80 %), against working each color out exactly
(`EditColorTest.theTableKeepsStrongChangesWithinOneLevel`). In levels of 255:

| | Steps 65 |
|---|---|
| Half of the colors within | 0.05 |
| 99 of 100 within | 1.05 |
| Most | 11.2 |

The most is reached only by almost pure colors, where one of the three just arrives at black or full inside a cell of the table. Making it took
28 ms on the computer, and 6 ms with the 33 steps used while a finger moves. Not measured on the phone.

How far the kept original can be brightened, on a drawn dark wall with the noise of a merged photo: the blotches a JPEG of quality 97 leaves
are 0.33 levels as it is, 0.60 after 2 stops, 0.80 after 3 and 1.42 after 5.

## Highlights and Shadows by what is around

Until 0.58 both were part of the table, so one brightness was treated the same everywhere. With Highlights at -100 and Shadows at 100 the middle
lost most of its contrast. Now each place gets its light by how bright it is around there. Drawn stripes of 3 pixels, 0.04 lighter and darker than the
grey they lie on (`LocalLightTest.bothAtTheirEndsKeepTheFoldsInCloth`). How much of their contrast stays:

| Grey | Now |
|---|---|
| 0.25 | 122 % |
| 0.4 | 98 % |
| 0.5 | 92 % |
| 0.6 | 98 % |
| 0.75 | 122 % |

In the table it was about 30 % at 0.5, worked out from its formula. An even wall gets the same light as before, as long as Exposure is at 0.
Beside a hard edge from 0.15 to 0.85 the light is off by at most 4 levels of 255. A copy of half the size differs from the full photo by 0.11 levels on
average. A photo of 12 MP takes 135 ms on the computer. Not measured on the phone.

## Detail and effects in the editor

Times for a photo of 12 MP on the computer with 4 cores (`DetailWorkTest.howLongItTakes`). Not measured on the phone, which takes longer.

| Step | Time |
|---|---|
| Noise | 117 ms |
| Color noise | 185 ms |
| Sharpening | 99 ms |
| Texture | 122 ms |
| Clarity and haze | 151 to 362 ms, in two runs |

One copy of 12 MP takes 49 MB of memory. Saving with these tools holds two at once, the photo and a second one to write into. Close up the editor
keeps two as well (`lean` in `Worked`), and a third for a moment when Highlights or Shadows are used with them. If memory runs out there, the
picture on the screen stays and the copy of 1800 pixels has to do.

## One frame in Manual

Manual can take a single sensor frame, to compare with Night and with the phone's own picture. It is as bright as the camera measured and has no
darker frame beside it, so what the sensor cannot hold stays white. Drawn dark halves of 0.01 and 0.06, developed with the same settings
(`DevelopTest.oneFrameHasMoreGrainButTheSameLightAndEdges`), grain in levels of 255:

| Frames, all alike | In the dark | Beside it |
|---|---|---|
| 1 | 5.0 | 3.8 |
| 5 | 2.3 | 1.6 |
| 10 | 2.5 | 1.1 |

Developing needed no change: it already works out the noise from how many frames there were. Brightness differs by at most 2 levels, and the
edge between the halves is as strong. Not tried on the phone.

## Masks, clarity and haze in the editor follow faster

One step of a drag, `PreviewSpeedTest`, drawn photo, computer with 4 cores, median of 25 steps, one run before and one after. 900x675 is what
is worked out while a finger moves, 1800x1350 when it is zoomed in or the finger rests. Not measured on the phone.

| Step | 900x675 before | after | 1800x1350 before | after |
|---|---|---|---|---|
| A circle is moved, the photo | 11.3 ms | 3.5 ms | 39.0 ms | 9.0 ms |
| A circle is moved, the red | 8.4 ms | 0.9 ms | 30.8 ms | 2.7 ms |
| The seventh brush stroke grows, the photo | 23.1 ms | 9.1 ms | 64.4 ms | 30.8 ms |
| The seventh brush stroke grows, the red | 17.6 ms | 4.3 ms | 45.2 ms | 14.9 ms |
| Clarity | 9.4 ms | 2.6 ms | 20.1 ms | 12.3 ms |

The circle worked out the sine and cosine of its angle for every pixel, a growing stroke drew all strokes before it again, and clarity and haze
looked at the surroundings in the whole photo anew. The red also has to become a picture for the screen, which is not in these numbers. A
gradient, light, color, noise and sharpening take as long as before.

## The red of circles and gradients moves with the handles

`EditTimerTest.aDraggedMaskAndABrushAreMeasured`, drawn photo of 600x450, the test's clock of 16 ms a frame: the red was 32 ms behind the
handles and is 0 ms behind them now. While a finger moves, a red of 240 places along the longer side of what is kept of the photo is made in
the frame that draws the handles. The fine one of 900 pixels follows once nothing moved for 120 ms.

Each place is looked up in the original by itself. Stretched to the same size, that is off from the fine one by at most 2 of 127 levels of red
and by 0.1 on average: a circle and a gradient, joined in 4 ways, each also turned inside out, with and without a border, 9 ways to cut and
turn, up to zoom 6, with the edge of the photo. Where a white border ends was left out, as the small one is softer there. A first way, cut out
of a small copy of the whole photo, left up to 7 % of the photo without red at zoom 6.

On a computer with 4 cores the small one takes 0.34 ms, 0.40 for 95 of 100, and 5.9 at worst. Where its places lie takes 1.7 ms, once for
each cut. Both are made where the screen is drawn, and were not measured on the phone.
