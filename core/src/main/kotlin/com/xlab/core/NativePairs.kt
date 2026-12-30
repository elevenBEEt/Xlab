package com.xlab.core

/**
 * Source of truth for every Kotlin ↔ C++ pair that must stay in lockstep.
 *
 * Heavy math lives in `xlab.cpp` with a readable twin in Kotlin. Change a weight, a search limit, a `shown()` time, or a
 * JNI name on one side only after updating this list and the twin. [com.xlab.core.NativePairsTest] fails when
 * `NativeImage` or `xlab.cpp` grows a JNI entry that is missing here.
 *
 * Direct-buffer JNI forms (`*Direct`) are the same pair as the array form: same formulas, picture already off the Java heap.
 */
object NativePairs {
    /**
     * One lockstep pair. [native] lists every `NativeImage` JNI method that runs this pair.
     * [jni] lists the matching `Java_com_xlab_core_NativeImage_*` exports in `xlab.cpp`.
     */
    data class Pair(
        val name: String,
        val kotlin: String,
        val kotlinFiles: List<String>,
        val native: List<String>,
        val jni: List<String>,
        val cpp: String,
        val tolerance: String,
        val critical: List<String>,
    )

    /**
     * JNI on `NativeImage` that does not compute a picture. Still listed so a new native method cannot hide here.
     * [pace] never changes the result. [timing] only reports how long the last merge or develop took.
     */
    data class Helper(
        val native: String,
        val jni: String,
        val cpp: String,
        val notes: String,
    )

    val pairs: List<Pair> = listOf(
        Pair(
            name = "merge",
            kotlin = "mergeBurst",
            kotlinFiles = listOf("night/Merge.kt", "night/Align.kt"),
            native = listOf("merge"),
            jni = listOf("Java_com_xlab_core_NativeImage_merge"),
            cpp = "Merge::run, align, add, fillSeen, compare, mendRow",
            tolerance = "NativeTest.mergeMatches: average difference below 1e-4 of the sensor range, largest below 0.02; frames within 1e-5. Changing-lamp weights: average below 2e-3.",
            critical = listOf(
                "align tile 16, search 3; pyramid at most 4 levels, a level stays while both sides are at least 48",
                "whole-picture reach min(16, min(side)/4) on the coarsest level, then 2; tile reach search+1 on the start level, then 2",
                "a tile move must be clearly better: difference below best * 0.97",
                "SHADE 0.002, SLACK 0.1, BLOWN 0.95, TINT 0.03, REACH 3, NEAR_FULL 0.35, LONELY 0.25, ABOUT 1.5, STAY 0.002, EVEN 0.15",
                "open() fades from 0.95 over 0.1 of the sensor range; tolerance(seen) = 0.15 * seen + 0.01",
                "tints = clamp((1 - min(whiteLight)/max(whiteLight) - 0.05) * 10, 0, 1)",
                "HDR works out shown() of every block once (fillSeen), then compare and mendRow read that map. Do not change a weight, a search limit, or a shown() time on only one path",
                "NEON on the phone and SSE in host tests run the same add/align loops four floats or eight 16-bit values at a time",
            ),
        ),
        Pair(
            name = "develop",
            kotlin = "develop",
            kotlinFiles = listOf("raw/Develop.kt", "raw/Exposure.kt", "raw/Tone.kt", "raw/DenoiseDevelop.kt", "raw/FaceProtect.kt"),
            native = listOf("develop"),
            jni = listOf("Java_com_xlab_core_NativeImage_develop"),
            cpp = "Develop::run",
            tolerance = "Kotlin and C++ agree within 1 of 255. NativeTest.compare uses the 10-bit packed picture: parts and cut cells average below 0.1 and largest at most 3 of 1023; steep lens shading average below 0.035 and largest at most 1 of 1023. Under -ffast-math, steep lens shading can differ from an older C++ build by 1 of 1023; that is rounding. Without -ffast-math the same pictures match bit for bit.",
            critical = listOf(
                "params layout: [0] exposureGain, [1] localTone, [2] denoise, [3] contrast, [4] auto, [5] asked, [6] spotX, [7] spotY, [8] fixed, [9..12] face left/top/right/bottom, [13] dim, [14] measured, [15] rotation, [16] counted, [17] warm, [18] forShade. Missing spot is -1",
                "KNEE 0.6, KEEP 0.7, MIDDLE -2.47, BRIGHT -0.515, SPOT 0.05, DEEP 0.45, LITTLE 0.35, LAMP 51",
                "MOSTLY_NOISE 16, GENTLE 1.5, STRIP 64, NIGHT 150, FADES 1/0.15, FADES_EARLIER FADES-2, ALMOST_WHITE 0.45, WHITENS 0.35, VIVID 1.5, MARGIN 12, AROUND 6",
                "lamp beam and missed-face skin: WALL_WARMTH 0.40, SKIN_WARMTH 0.48, WALL_CAST 0.00, SKIN_CAST 0.06. Both counts, and only when a small lamp was recognised",
                "blotch cells of 8 and 32 pixels; develop works in strips with MARGIN rows around them",
                "lens shading map columns/rows and gains; Develop keeps the lens limits and the green shading of the rows it still needs",
            ),
        ),
        Pair(
            name = "light",
            kotlin = "lightFor",
            kotlinFiles = listOf("render/Light.kt"),
            native = listOf("lightFor", "lightForDirect"),
            jni = listOf(
                "Java_com_xlab_core_NativeImage_lightFor",
                "Java_com_xlab_core_NativeImage_lightForDirect",
            ),
            cpp = "lightFor, lightSpots, lightFromSpots, lightBlur, lightLeak, lightCell",
            tolerance = "Glow map: NativeTest.compareLight average below 1e-6, largest at most 1e-5. Finished drawing and JPEG stay within 1 of 255. Tighter than 1/255 because the map is linear light, not a displayed pixel.",
            critical = listOf(
                "cell = max(1, round(long side / 510)); lightCell uses floor(x + 0.5)",
                "BRIGHT 0.9 (230 of 255); sample step 2 when cell >= 4, else 1",
                "GLOW 1, 0.35, 0.08; LEAK 1, 0.3, 0.06; MOST 0.5",
                "blur reach 1 (near) and 6 (far), three box passes; glow mix 0.7 near + 0.3 far - spots; strength MOST * glow * 1.3 * g / (g + 0.3); skip g <= 1e-4",
                "leak Random(seed * 7919); glow <= 0 and leak <= 0 returns null",
                "lightForDirect reads the packed picture in place. Do not call PackedImage.data on the finish path",
            ),
        ),
        Pair(
            name = "render",
            kotlin = "renderPhoto, encodePhoto",
            kotlinFiles = listOf("render/RenderPhoto.kt"),
            native = listOf("renderRows", "renderRowsDirect", "encode", "encodeDirect"),
            jni = listOf(
                "Java_com_xlab_core_NativeImage_renderRows",
                "Java_com_xlab_core_NativeImage_renderRowsDirect",
                "Java_com_xlab_core_NativeImage_encode",
                "Java_com_xlab_core_NativeImage_encodeDirect",
            ),
            cpp = "Render::row, drawRows, jpegOf, Jpeg::encode",
            tolerance = "Drawn pixels within 1 of 255 (NativeTest.finalPictureMatches, Turn is separate). JPEG is the C++ encoder; NativeTest.writtenFileShowsThePicture allows mean below 1.2 and worst at most 12 of 255 against the drawn picture, from chroma at half size.",
            critical = listOf(
                "sharpen amount = 1.2 * (sharpen + look.sharpen); grainCell = max(1.01, size * longSide / 1300); GRAIN 0.42",
                "unsharp mask: luma 0.2126, 0.7152, 0.0722; detail clamped to ±0.06",
                "light map added as sqrt(c^2 + more) in linear-enough squares; vignette 1 - 0.55 * vignette * d^2",
                "hash constants 374761393, 668265263, 1274126177; grain turned by 0.8/0.6; extra hash uses seed+1",
                "ROWS 32. encodePhoto has no Kotlin JPEG twin: it always calls encode/encodeDirect. The look math twin is renderPhoto",
                "encodeDirect and renderRowsDirect read the packed picture in place. Do not call PackedImage.data on the finish path",
            ),
        ),
        Pair(
            name = "slant",
            kotlin = "turned, slanted",
            kotlinFiles = listOf("render/Turn.kt"),
            native = listOf("slant"),
            jni = listOf("Java_com_xlab_core_NativeImage_slant"),
            cpp = "Java_com_xlab_core_NativeImage_slant (Catmull-Rom resample)",
            tolerance = "TurnTest.nativeMatches: each 10-bit channel within 1 of 1023, which is tighter than 1 of 255.",
            critical = listOf(
                "Catmull-Rom weights: ((-0.5*t+1)*t-0.5)*t, (1.5*t-2.5)*t*t+1, ((-1.5*t+2)*t+0.5)*t, (0.5*t-0.5)*t*t",
                "sample origin x+0.5 - width/2, then cosine/sine; 4x4 neighbourhood; clamp to 0..1023 after +0.5",
                "quarter turns stay in Kotlin; slant runs only when angle is not 0",
            ),
        ),
        Pair(
            name = "lensBlur",
            kotlin = "blurred",
            kotlinFiles = listOf("edit/LensBlur.kt"),
            native = listOf("lensBlur"),
            jni = listOf("Java_com_xlab_core_NativeImage_lensBlur"),
            cpp = "Java_com_xlab_core_NativeImage_lensBlur",
            tolerance = "LensBlurTest.nativeMatches: each 10-bit channel within 4 of 1023, about 1 of 255.",
            critical = listOf(
                "half size and three times halved again; the level by how far apart the samples lie, bilinear within a level",
                "samples come from Kotlin as x, y and weight; the cat eye cuts them by the place in the picture",
                "light is squared and what is brighter than 0.7 counts up to 1 + 14 * lights more",
                "a sample that is sharper than it is far away does not bleed; sharp and blurred meet between 0.6 and 2 pixels of radius",
            ),
        ),
        Pair(
            name = "warp",
            kotlin = "turned with a Warp",
            kotlinFiles = listOf("render/Turn.kt", "render/Warp.kt"),
            native = listOf("warp"),
            jni = listOf("Java_com_xlab_core_NativeImage_warp"),
            cpp = "Java_com_xlab_core_NativeImage_warp",
            tolerance = "WarpTest.nativeMatches: each 10-bit channel within 4 of 1023, about 1 of 255. Bilinear places differ in the last bits of a float.",
            critical = listOf(
                "places counted from the middle in halves of the longer side; the matrix, then 1 + bend * r^2",
                "Catmull and Rom over four by four pixels, edges repeated; outside is black only without fill",
            ),
        ),
        Pair(
            name = "detail",
            kotlin = "detailed",
            kotlinFiles = listOf("edit/DetailWork.kt"),
            native = listOf("detail"),
            jni = listOf("Java_com_xlab_core_NativeImage_detail"),
            cpp = "smoothed, blurred, calmed, MapRow, Java_com_xlab_core_NativeImage_detail",
            tolerance = "DetailWorkTest.nativeMatches: each 10-bit channel within 1 of 1023, which is tighter than 1 of 255.",
            critical = listOf(
                "numbers: noise, noiseDetail, colorNoise, colorSmooth, sharpen, radius in pixels, fine, masking, texture, size against 4000 pixels, clarity, haze, showMasking, noiseContrast, colorDetail",
                "light 0.25 R + 0.5 G + 0.25 B; three levels for light with 0.028 * 0.6^octave, four for color with 0.07 * (0.5 + 0.4 * smooth)^octave; the first level times 1.3 - 0.8 or 0.6 * detail, the later ones of light times 1.05 - 0.5 * contrast; d keeps d^4 / (d^4 + t^4)",
                "sharpen 1.6 with a soft limit of 0.03 + 0.12 * fine; masking from the slope of the blurred light over 0.05 * masking",
                "texture between bells of 1 and 4 pixels, 1.3 up and 0.9 down, limit 0.15; clarity 1.1 up and 0.8 down times 4 L (1 - L)",
                "haze 0.9 * veil taken out, or 0.5 * (0.6 + 0.4 * veil) of 0.88 added; both maps are made in Kotlin only",
                "strips of 64 rows with a margin, so the size of a strip never shows",
            ),
        ),
        Pair(
            name = "localLight",
            kotlin = "locallyLit",
            kotlinFiles = listOf("edit/LocalLight.kt"),
            native = listOf("localLight"),
            jni = listOf("Java_com_xlab_core_NativeImage_localLight"),
            cpp = "Java_com_xlab_core_NativeImage_localLight",
            tolerance = "LocalLightTest.nativeMatches: each 10-bit channel within 1 of 1023, which is tighter than 1 of 255.",
            critical = listOf(
                "map place (x + 0.5) / cell - 0.5, clamped to the map; brightness around = slope * max(r, g, b) + level, clamped to 0..1",
                "gain between two of 257 steps; light v becomes k * v / (1 + v * (k - 1))",
                "half way between bending the brightest and darkest color and one share for all three; an even grey (below 1e-5) has only the share",
                "the map (surroundingsOf) and the gains are made in Kotlin only",
            ),
        ),
        Pair(
            name = "yuv",
            kotlin = "yuvToPacked",
            kotlinFiles = listOf("render/RenderPhoto.kt"),
            native = listOf("yuvRows", "yuvRowsDirect"),
            jni = listOf(
                "Java_com_xlab_core_NativeImage_yuvRows",
                "Java_com_xlab_core_NativeImage_yuvRowsDirect",
            ),
            cpp = "yuvBand",
            tolerance = "NativeTest.yuvMatches: average below 0.1 and largest at most 1 of 1023.",
            critical = listOf(
                "full-range BT.601: R = Y + 1.402 Cr, G = Y - 0.344136 Cb - 0.714136 Cr, B = Y + 1.772 Cb",
                "chroma upsample from (x - 0.5) / 2 and (row - 0.5) / 2, clamped to the chroma plane",
                "pack with v * (1023 / 255) + 0.5, clamped to 0..1023",
                "yuvRowsDirect writes the packed picture off the Java heap",
            ),
        ),
    )

    val helpers: List<Helper> = listOf(
        Helper(
            native = "pace",
            jni = "Java_com_xlab_core_NativeImage_pace",
            cpp = "crew.pace",
            notes = "Thread count and economical cores. NativeTest.paceNeverChangesThePicture: the developed picture is identical.",
        ),
        Helper(
            native = "timing",
            jni = "Java_com_xlab_core_NativeImage_timing",
            cpp = "watch.read",
            notes = "Milliseconds of the last merge or develop, cores busy, thread count. Does not change a picture.",
        ),
    )

    /** Every `NativeImage` JNI method, lockstep pairs and helpers. */
    val nativeMethods: Set<String> =
        (pairs.flatMap { it.native } + helpers.map { it.native }).toSet()

    /** Every JNI export name in `xlab.cpp` for those methods. */
    val jniNames: Set<String> =
        (pairs.flatMap { it.jni } + helpers.map { it.jni }).toSet()

    /** Image-processing JNI methods: every native method except [helpers]. */
    val imageNativeMethods: Set<String> = pairs.flatMap { it.native }.toSet()
}
