package com.xlab.core.edit

import com.xlab.core.raw.PackedImage
import kotlin.math.log2
import kotlin.math.pow

/** Warmth and tint that make a color of the original grey. It undoes [tinted] exactly, so the place that was touched really is grey. */
fun balanceFor(r: Float, g: Float, b: Float): Pair<Float, Float> {
    fun log(v: Float) = linear(v.coerceIn(0.004f, 0.996f)).let { log2(it / (1f - it)) }
    val warmth = ((log(b) - log(r)) / 1.3f).coerceIn(-1f, 1f)
    // where warmth comes to its end, green goes between the other two
    val tint = (log(g) - (log(r) + 0.55f * warmth + log(b) - 0.75f * warmth) / 2f) / 0.55f
    return warmth to tint.coerceIn(-1f, 1f)
}

/** Warmth and tint for the light of a photo. Only part of the way, as a yellow lamp should stay a yellow lamp. */
fun autoBalance(src: PackedImage): Pair<Float, Float> {
    val sum = DoubleArray(3)
    val step = maxOf(1, src.data.size / 40_000)
    for (i in src.data.indices step step) {
        val v = src.data[i]
        // what is lost to white or black says nothing about the light
        if (brightest(v) > 1000 || brightest(v) < 40) continue
        // the brighter ones count more: that is where the light is
        for (c in 0..2) sum[c] += linear((v shr (20 - 10 * c) and 1023) / 1023f).toDouble().pow(4)
    }
    if (sum.min() <= 0.0) return 0f to 0f
    val n = sum.max()
    fun mean(c: Int) = display((0.4 * (sum[c] / n).pow(0.25)).toFloat())
    val (warmth, tint) = balanceFor(mean(0), mean(1), mean(2))
    fun step(v: Float) = Math.round(v * 60f) / 100f
    return step(warmth) to step(tint)
}

/** Exposure, whites, blacks and the lights and shadows between, from how bright the photo is. Its colors stay as they are. */
fun autoLight(src: PackedImage, a: Adjust): Adjust {
    val counts = IntArray(256)
    val step = maxOf(1, src.data.size / 60_000)
    for (i in src.data.indices step step) counts[brightest(src.data[i]) shr 2]++
    val all = counts.sum()
    fun below(part: Float): Float {
        var left = part * all
        for (i in 0..255) { left -= counts[i]; if (left <= 0f) return i / 255f }
        return 1f
    }
    val middle = below(0.5f).coerceAtLeast(0.02f)
    // dark with lamps in it is a night, and stays one with only a little more to see. A dim room is brighter than that, and a photo
    // without anything bright was taken too dark. Both get all they need
    val day = maxOf((middle - 0.12f) / 0.13f, (0.7f - below(0.995f)) / 0.4f).coerceIn(0f, 1f)
    val most = 0.4f + 1.1f * day
    // only part of the way to an even picture
    val aim = 0.5f * middle + 0.5f * 0.46f
    // a bright photo is mostly a white wall, snow or sky, and has to stay white
    val stops = log2(linear(aim) / linear(middle)).coerceIn(-0.15f, most)
    val bright = exposed(stops)
    val low = bright(below(0.005f))
    val high = bright(below(0.995f))
    fun step(v: Float, far: Float) = Math.round(v.coerceIn(-far, far) * 100f) / 100f
    return a.copy(
        exposure = step(stops, 1.5f), contrast = 0.08f,
        whites = step((0.97f - high) * 1.5f, 0.4f).coerceAtLeast(0f), blacks = step((0.02f - low) * 3f, 0.1f + 0.3f * day).coerceAtMost(0f),
        highlights = step(-4f * (bright(below(0.95f)) - 0.92f), 0.35f).coerceAtMost(0f), shadows = step(1.2f * (0.22f - bright(below(0.15f))), 0.1f + 0.25f * day).coerceAtLeast(0f),
    )
}
