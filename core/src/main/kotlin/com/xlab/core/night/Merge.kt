package com.xlab.core.night

import com.xlab.core.NativeImage
import com.xlab.core.parallelChunks
import com.xlab.core.raw.BayerImage
import com.xlab.core.raw.DirectRaw
import com.xlab.core.raw.MergedRaw
import com.xlab.core.raw.RawMeta
import com.xlab.core.raw.RawSource
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.sqrt

/** What white light looks like to each pixel of the 2x2 pattern when even the least sensitive color is just full. */
private fun brightestWhite(m: RawMeta) = FloatArray(4) { m.wbGains.max() / maxOf(m.wbGains[m.cfa.plane(it % 2, it / 2)], 1e-3f) }

private fun load(frame: RawSource, into: ShortArray, m: RawMeta, pattern: SensorPattern?, amount: Int, index: Int) {
    parallelChunks(frame.height, 32) { from, until -> for (y in from until until) frame.row(y, into, y * frame.width) }
    if (amount != 0) pattern?.takeFrom(into, frame.width, minOf(frame.height, pattern.height), amount, index, m.white.toInt())
    removeStuckPixels(into, frame.width, frame.height, m)
}

/**
 * What the pixels around one at [x] and [y] say about it: their average, and how bright they are at most. Those of other colors tell
 * by how much they stand out from the ones further away, as a small lamp shines on all of them. Just comparing them would not do: on
 * skin a blue pixel is darker than its neighbors to begin with.
 */
private class Around(x: Int, y: Int, white: FloatArray, at: (Int, Int) -> Float) {
    var average = 0f
    var most = 0f

    init {
        val own = white[(y and 1) * 2 + (x and 1)]
        var lit = 0f
        var next = 0f
        for (j in -1..1) for (i in -1..1) if (i != 0 || j != 0) {
            val far = at(x + 2 * i, y + 2 * j)
            average += far / 8f
            most = maxOf(most, far)
            // from both sides, as one pixel alone may be noise
            val away = (at(x + 3 * i, y + 3 * j) + at(x - 3 * i, y - 3 * j)) / 2f
            val beside = (at(x + i, y + j) - away) * own / white[(y + j and 1) * 2 + (x + i and 1)]
            if (beside > lit) { next = lit; lit = beside } else next = maxOf(next, beside)
        }
        // a lamp shines on more than one of them. If only one is lit, that is faulty as well
        if (next < lit * LONELY) lit = next
        most = maxOf(most, average + lit)
    }
}

/** The brightest neighbor says nothing about a pixel when the next one has less than this share of its light. */
private const val LONELY = 0.25f

/** Beyond the edge the pixels further in stand for the missing ones: of the same color, and not themselves neighbors of the edge. */
private fun inside(i: Int, size: Int) = if (i < 0) i + 6 else if (i >= size) i - 6 else i

/** Replaces one or two pixels far brighter than everything around them. No lens can draw a light that small. */
private fun removeStuckPixels(raw: ShortArray, w: Int, h: Int, m: RawMeta) {
    val range = m.white - m.black.average().toFloat()
    val white = brightestWhite(m)
    val found = ArrayList<Pair<Int, Short>>()
    // the edge can wait for removeFaintStuckPixels()
    for (y in 3 until h - 3) for (x in 3 until w - 3) {
        fun value(i: Int, j: Int) = raw[j * w + i].toInt() and 0xffff
        fun at(i: Int, j: Int) = value(i, j) - m.black[(j and 1) * 2 + (i and 1)]
        val v = at(x, y)
        if (v <= 2f * maxOf(at(x - 2, y), at(x + 2, y), 0f) + 6f * sqrt(m.noiseO) * range) continue
        val top = Around(x, y, white, ::at).most
        if (v <= 2f * top + 6f * sqrt(m.noiseS * range * top + m.noiseO * range * range)) continue
        found += y * w + x to ((value(x - 2, y) + value(x + 2, y) + value(x, y - 2) + value(x, y + 2) + 2) / 4).toShort()
    }
    for ((i, v) in found) raw[i] = v
}

/**
 * The same once the frames are one picture. That has far less noise, so weaker ones stand out as well: more than twice as bright as
 * the brightest pixel around, and by more than noise than the average one.
 */
private fun removeFaintStuckPixels(sum: FloatArray, w: Int, h: Int, m: RawMeta, frames: Float) {
    val white = brightestWhite(m)
    val least = 4f * sqrt(m.noiseO / frames)
    val found = ArrayList<Pair<Int, Float>>()
    for (y in 0 until h) for (x in 0 until w) {
        fun at(a: Int, b: Int) = sum[inside(b, h) * w + inside(a, w)]
        val i = y * w + x
        val v = sum[i]
        if (v <= maxOf(2f * maxOf(at(x - 2, y), at(x + 2, y)), least)) continue
        val around = Around(x, y, white, ::at)
        if (v <= 2f * around.most || v <= 2f * around.average + 4f * sqrt((m.noiseS * maxOf(around.average, 0f) + m.noiseO) / frames)) continue
        found += i to around.average
    }
    for ((i, v) in found) sum[i] = v
}

/**
 * One brightness value per 2x2 block. With [times] the frame is shown as it would look with that much more light, and every color
 * stops at the sensor's limit by itself. Otherwise a blown out sky would not match itself, and any wrong place would fit better.
 */
private fun gray(raw: ShortArray, width: Int, height: Int, m: RawMeta, times: Float = 1f): GrayImage {
    val w = width / 2
    val h = height / 2
    val out = FloatArray(w * h)
    val black = m.black.average().toFloat()
    val scale = 1f / (m.white - black) / 4f
    parallelChunks(h, 32) { from, until ->
        for (y in from until until) for (x in 0 until w) {
            val i = 2 * y * width + 2 * x
            fun at(k: Int) = (raw[k].toInt() and 0xffff).let { if (times == 1f) it.toFloat() else minOf((it - black) * times + black, m.white) }
            out[y * w + x] = (at(i) + at(i + 1) + at(i + width) + at(i + width + 1) - 4f * black) * scale
        }
    }
    return GrayImage(w, h, out)
}

private fun blur3(g: GrayImage): FloatArray {
    val out = FloatArray(g.data.size)
    val w = g.width
    parallelChunks(g.height, 32) { from, until ->
        for (y in from until until) {
            val a = maxOf(y - 1, 0) * w
            val b = y * w
            val c = minOf(y + 1, g.height - 1) * w
            for (x in 0 until w) {
                val l = maxOf(x - 1, 0)
                val r = minOf(x + 1, w - 1)
                out[b + x] = (g.data[a + l] + g.data[a + x] + g.data[a + r] + g.data[b + l] + g.data[b + x] + g.data[b + r] +
                    g.data[c + l] + g.data[c + x] + g.data[c + r]) / 9f
            }
        }
    }
    return out
}

/** How much neighboring 2x2 blocks differ. Reads only every eighth row of blocks, because camera memory is slow. */
private fun sharpness(frame: RawSource): Long {
    val a = ShortArray(frame.width)
    val b = ShortArray(frame.width)
    var sum = 0L
    for (y in 4 until frame.height / 2 step 8) {
        frame.row(2 * y, a, 0)
        frame.row(2 * y + 1, b, 0)
        fun block(x: Int) = (a[2 * x].toInt() and 0xffff) + (a[2 * x + 1].toInt() and 0xffff) + (b[2 * x].toInt() and 0xffff) + (b[2 * x + 1].toInt() and 0xffff)
        for (x in 1 until frame.width / 2) sum += abs(block(x) - block(x - 1))
    }
    return sum
}

/**
 * What a frame recorded compared with the darkest one of its burst: [ratio] times the light, and the noise of its own numbers.
 * A bright frame makes the picture, because it is the cleanest. The darkest one fills in what the bright ones blew out.
 */
data class FrameLight(val ratio: Float, val noiseS: Float, val noiseO: Float)

/** Light by which the worth of frames is compared: deep shade, as seen by the darkest frame. */
private const val SHADE = 0.002f

/** Edges may differ this much of their own steepness before a frame counts as out of place. */
private const val SLACK = 0.1f

/** Inverse of the noise. Only the proportion between frames matters. */
private fun worth(l: FrameLight) = 1e-6f / (l.noiseS * SHADE / l.ratio + l.noiseO / (l.ratio * l.ratio))

/** Fades a brighter frame out before it is blown out. [value] is the brightest of four pixels, of the sensor's range. */
private fun open(value: Float) = ((0.95f - value) * 10f).coerceIn(0f, 1f)

/** How bright a color must be, compared with one that is just full, to tell how bright the full ones beside it are. */
private const val NEAR_FULL = 0.35f

/** From this share of a color on, two frames do not show the same thing. At twice as much it is certain. */
private const val CLASH = 0.3f

/** From this much of the sensor's range on, a pixel counts as blown out. */
private const val BLOWN = 0.95f

/** Whether four neighboring tiles went the same way, up to what turning the camera does. */
private fun goTogether(p: Place, tiles: IntArray) = listOf(p.x, p.y).all { a -> tiles.maxOf { a[it] } - tiles.minOf { a[it] } <= 1f }

/** How much two frames may differ about a block before they do not show the same. */
private fun tolerance(seen: Float) = 0.15f * seen + 0.01f

/** How much of a color may differ between frames before they do not show the same: less than an eye sees between two walls. */
private const val TINT = 0.03f

/** How many blocks around a place may show what a shaking hand smeared onto it. */
private const val REACH = 3

/** Where every tile of the darkest frame lies, to a fraction of a block. */
private class Place(val x: FloatArray, val y: FloatArray)

/**
 * Lining up finds whole blocks of 2x2 pixels, so a frame may be a pixel off. Where the darkest frame takes over from the reference
 * that shows as an outline, so there its place is measured to a fraction (Lucas and Kanade), each tile together with its neighbors.
 */
private fun placeExactly(ref: GrayImage, alt: GrayImage, m: MotionField, lost: BooleanArray): Place {
    val n = lost.size
    val w = ref.width
    val h = ref.height
    fun left(t: Int) = minOf(t % m.columns * m.tile, maxOf(0, w - m.tile))
    fun top(t: Int) = minOf(t / m.columns * m.tile, maxOf(0, h - m.tile))
    /** Calls [use] with every known tile up to [reach] away. */
    fun around(t: Int, reach: Int, use: (tile: Int, dx: Int, dy: Int) -> Unit) {
        for (ty in maxOf(t / m.columns - reach, 0)..minOf(t / m.columns + reach, m.rows - 1)) for (tx in maxOf(t % m.columns - reach, 0)..minOf(t % m.columns + reach, m.columns - 1))
            if (!lost[ty * m.columns + tx]) use(ty * m.columns + tx, tx - t % m.columns, ty - t / m.columns)
    }

    // a tile that sees one straight edge may slide along it unnoticed. If the way its neighbors went fits it about as well, it goes there
    val foundX = m.x.copyOf()
    val foundY = m.y.copyOf()
    for (t in 0 until n) if (!lost[t]) {
        val xs = mutableListOf<Int>()
        val ys = mutableListOf<Int>()
        around(t, 2) { i, _, _ ->
            xs += foundX[i]
            ys += foundY[i]
        }
        val mx = xs.sorted()[xs.size / 2]
        val my = ys.sorted()[ys.size / 2]
        if (abs(mx - foundX[t]) <= 1 && abs(my - foundY[t]) <= 1) continue
        fun misfit(dx: Int, dy: Int) = difference(ref, alt, left(t), top(t), minOf(left(t) + m.tile, w), minOf(top(t) + m.tile, h), dx, dy, 1, Float.MAX_VALUE)
        var least = Float.MAX_VALUE
        var bx = mx
        var by = my
        for (dy in -1..1) for (dx in -1..1) misfit(mx + dx, my + dy).let {
            if (it < least) {
                least = it
                bx = mx + dx
                by = my + dy
            }
        }
        if (least > ABOUT * misfit(foundX[t], foundY[t]) + 0.002f) continue
        m.x[t] = bx
        m.y[t] = by
    }

    val place = Place(FloatArray(n) { m.x[it].toFloat() }, FloatArray(n) { m.y[it].toFloat() })
    repeat(2) { pass ->
        val sums = Array(n) { t ->
            val o = FloatArray(5)
            val fx = floor(place.x[t]).toInt()
            val fy = floor(place.y[t]).toInt()
            val ax = place.x[t] - fx
            val ay = place.y[t] - fy
            if (!lost[t]) for (y in maxOf(top(t), 1, 1 - fy) until minOf(top(t) + m.tile, h - 1, h - 2 - fy) step 2 - pass) for (x in maxOf(left(t), 1, 1 - fx) until minOf(left(t) + m.tile, w - 1, w - 2 - fx)) {
                val a = y * w + x
                fun there(i: Int): Float {
                    val up = alt.data[i] + (alt.data[i + 1] - alt.data[i]) * ax
                    val down = alt.data[i + w] + (alt.data[i + w + 1] - alt.data[i + w]) * ax
                    return up + (down - up) * ay
                }
                val gx = (ref.data[a + 1] - ref.data[a - 1]) / 2f
                val gy = (ref.data[a + w] - ref.data[a - w]) / 2f
                val e = there((y + fy) * w + x + fx) - ref.data[a]
                o[0] += gx * gx
                o[1] += gx * gy
                o[2] += gy * gy
                o[3] += gx * e
                o[4] += gy * e
            }
            o
        }
        val x = place.x.copyOf()
        val y = place.y.copyOf()
        for (t in 0 until n) if (!lost[t]) {
            // without anything to go by it stays where it is
            var a = STAY
            var b = 0f
            var c = STAY
            var p = STAY * x[t]
            var q = STAY * y[t]
            around(t, 1) { i, dx, dy ->
                if (abs(x[i] - x[t]) > 1.5f || abs(y[i] - y[t]) > 1.5f) return@around
                val k = (if (dx == 0) 1f else 0.5f) * (if (dy == 0) 1f else 0.5f)
                val s = sums[i]
                a += k * s[0]
                b += k * s[1]
                c += k * s[2]
                p += k * (s[0] * x[i] + s[1] * y[i] - s[3])
                q += k * (s[1] * x[i] + s[2] * y[i] - s[4])
            }
            val det = a * c - b * b
            place.x[t] = ((c * p - b * q) / det).coerceIn(m.x[t] - 1.5f, m.x[t] + 1.5f)
            place.y[t] = ((a * q - b * p) / det).coerceIn(m.y[t] - 1.5f, m.y[t] + 1.5f)
        }
    }
    return place
}

/** A tile follows its neighbors if that fits it at most this many times worse than the place it found alone. */
private const val ABOUT = 1.5f

/** How much brightness has to change within a tile before it says where the frame lies. */
private const val STAY = 0.002f

/**
 * Where the reference is blown out nothing shows how the camera moved. Such tiles take over the movement of what is around them,
 * [lost] saying which they are. Each on its own would find a random one, and a sky would fall into squares.
 */
private fun followSurroundings(m: MotionField, place: Place, lost: BooleanArray) {
    if (lost.none { it } || lost.all { it }) return
    val known = BooleanArray(lost.size) { !lost[it] }
    val x = place.x
    val y = place.y
    fun average(i: Int): Boolean {
        var n = 0
        var sx = 0f
        var sy = 0f
        for ((dx, dy) in listOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)) {
            val tx = i % m.columns + dx
            val ty = i / m.columns + dy
            if (tx !in 0 until m.columns || ty !in 0 until m.rows || !known[ty * m.columns + tx]) continue
            n++
            sx += x[ty * m.columns + tx]
            sy += y[ty * m.columns + tx]
        }
        if (n == 0) return false
        x[i] = sx / n
        y[i] = sy / n
        return true
    }
    // inwards from the border of the blown out area, ring by ring, then evened out
    var left = lost.indices.filter { lost[it] }
    while (left.isNotEmpty()) {
        val done = left.filter { average(it) }
        if (done.isEmpty()) break
        for (i in done) known[i] = true
        left = left.filter { !known[it] }
    }
    repeat(EVENING) { for (i in lost.indices) if (lost[i]) average(i) }
    for (i in lost.indices) if (lost[i]) {
        m.x[i] = floor(x[i] + 0.5f).toInt()
        m.y[i] = floor(y[i] + 0.5f).toInt()
    }
}

private const val EVENING = 20

/** Lowest value within two blocks, then the average within two: a frame takes over for a whole area, not for single pixels. */
private fun spread(a: FloatArray, w: Int, h: Int): FloatArray {
    fun pass(from: FloatArray, dx: Int, dy: Int, join: (List<Float>) -> Float) = FloatArray(a.size) { i ->
        join((-2..2).map { from[(i / w + it * dy).coerceIn(0, h - 1) * w + (i % w + it * dx).coerceIn(0, w - 1)] })
    }
    val low = pass(pass(a, 1, 0) { it.min() }, 0, 1) { it.min() }
    return pass(pass(low, 1, 0) { it.sum() / 5f }, 0, 1) { it.sum() / 5f }
}

/** Even ground: brightness changes at most by this share within five blocks. */
private const val EVEN = 0.15f

/** The brightness of [alt] over that of [ref], measured where both can see. The camera does not always do exactly what it reports. */
private fun measuredRatio(ref: GrayImage, alt: GrayImage, motion: MotionField, place: Place?, claimed: Float): Float {
    var a = 0.0
    var r = 0.0
    for (y in 2 until ref.height - 2 step 2) for (x in 2 until ref.width - 2 step 4) {
        val t = minOf(y / motion.tile, motion.rows - 1) * motion.columns + minOf(x / motion.tile, motion.columns - 1)
        // a whole block may be off by a pixel, which on a slope looks like another brightness
        val px = if (place != null) place.x[t] else motion.x[t].toFloat()
        val py = if (place != null) place.y[t] else motion.y[t].toFloat()
        val ax = x + floor(px).toInt()
        val ay = y + floor(py).toInt()
        if (ax < 0 || ay < 0 || ax >= ref.width - 1 || ay >= ref.height - 1) continue
        val i = ay * ref.width + ax
        val fx = px - floor(px)
        val upper = alt.data[i] + (alt.data[i + 1] - alt.data[i]) * fx
        val lower = alt.data[i + ref.width] + (alt.data[i + ref.width + 1] - alt.data[i + ref.width]) * fx
        val v = upper + (lower - upper) * (py - floor(py))
        val u = ref.data[y * ref.width + x]
        // two greens alone make half of a block, so above that one of them may be cut off. Chosen by the reference alone, as choosing
        // by the noisy numbers of a dark frame would keep the ones that are too high
        if (u < 0.02f || u > 0.48f) continue
        // and only on even ground, where being a little out of place changes nothing
        val at = y * ref.width + x
        if (abs(ref.data[at + 2] - ref.data[at - 2]) + abs(ref.data[at + 2 * ref.width] - ref.data[at - 2 * ref.width]) > EVEN * u) continue
        a += v
        r += u
    }
    val measured = if (r > 1.0) (a / r).toFloat() else claimed
    return if (measured / claimed in 0.8f..1.25f) measured else claimed
}

/**
 * Averages a burst onto its sharpest early frame, leaving out whatever moved or does not line up to the pixel.
 * With [light] the frames may differ in brightness. The result then is as bright as the darkest one. The [pattern] of the sensor is taken
 * out of each frame first, times its number in [amounts], see [SensorPattern.amount].
 */
fun mergeBurst(
    frames: List<RawSource>,
    meta: RawMeta,
    reference: Int? = null,
    native: Boolean = NativeImage.available,
    light: List<FrameLight>? = null,
    pattern: SensorPattern? = null,
    amounts: IntArray? = null,
): MergedRaw {
    require((pattern == null) == (amounts == null) && (amounts == null || amounts.size == frames.size)) { "Every frame needs to know how much of the pattern it holds" }
    require(light == null || light.size == frames.size) { "Every frame needs its light" }
    require(frames.isNotEmpty()) { "The burst is empty" }
    val width = frames[0].width and 1.inv()
    val height = frames[0].height and 1.inv()
    require(frames.all { it.width == frames[0].width && it.height == frames[0].height }) { "Frames differ in size" }
    require(width == frames[0].width) { "Odd RAW width is not supported" }
    require(pattern == null || pattern.width == width && pattern.height >= height) { "The pattern does not fit the frames" }
    val direct = frames.filterIsInstance<DirectRaw>()
    if (native && direct.size == frames.size && direct.all { it.stride == direct[0].stride && it.buffer.isDirect }) {
        val sum = NativeImage.directBytes(width * height * 4)
        val weight = NativeImage.directBytes((width / 2) * (height / 2) * 4)
        val frames = NativeImage.merge(
            Array(direct.size) { direct[it].buffer }, direct[0].stride, width, height, meta.black, meta.white, meta.noiseS, meta.noiseO, reference ?: -1, sum, weight,
            light?.let { l -> FloatArray(3 * l.size) { l[it / 3].run { if (it % 3 == 0) ratio else if (it % 3 == 1) noiseS else noiseO } } }, brightestWhite(meta),
            pattern?.direct(), pattern?.stride ?: 0, amounts,
        )
        return MergedRaw(BayerImage(width, height, null, sum), frames, null, weight)
    }
    val raw = ShortArray(frames[0].width * frames[0].height)
    val brightest = light?.maxOf { it.ratio } ?: 1f
    val early = frames.indices.filter { light == null || light[it].ratio > 0.9f * brightest }.take(3)
    val refIndex = reference ?: early.maxBy { sharpness(frames[it]) }
    val ref = light?.get(refIndex) ?: FrameLight(1f, meta.noiseS, meta.noiseO)
    // all sums are in the light of the darkest frame
    val refS = ref.noiseS / ref.ratio
    val refO = ref.noiseO / (ref.ratio * ref.ratio)
    load(frames[refIndex], raw, meta.copy(noiseS = ref.noiseS, noiseO = ref.noiseO), pattern, amounts?.get(refIndex) ?: 0, refIndex)
    val refGray = gray(raw, width, height, meta)
    val refBlur = blur3(refGray)
    val refPyramid = pyramid(if (ref.ratio == brightest) refGray else gray(raw, width, height, meta, brightest / ref.ratio))
    val refRaw = raw.copyOf()
    val w = refGray.width
    val h = refGray.height
    val scale = FloatArray(4) { 1f / (meta.white - meta.black[it]) }
    fun linear(from: ShortArray, i: Int, p: Int) = ((from[i + (p shr 1) * width + (p and 1)].toInt() and 0xffff) - meta.black[p]) * scale[p]
    /** The highest of four pixels, of the sensor's range. */
    fun most(from: ShortArray, i: Int) = (0..3).maxOf { (from[i + (it shr 1) * width + (it and 1)].toInt() and 0xffff) - meta.black[0] } * scale[0]
    // white light that blows out every color of the reference, before white balance
    val whiteLight = brightestWhite(meta)
    // where all colors fill up at the same light, a blown out pixel has no tint to get rid of
    val tints = ((1f - whiteLight.min() / whiteLight.max() - 0.05f) * 10f).coerceIn(0f, 1f)

    val sum = FloatArray(width * height)
    parallelChunks(height, 32) { from, until ->
        for (y in from until until) for (x in 0 until width) {
            val p = (y and 1) * 2 + (x and 1)
            sum[y * width + x] = ((raw[y * width + x].toInt() and 0xffff) - meta.black[p]) * scale[p]
        }
    }
    // near blown out places the other bright frames cannot be checked. There the reference stands alone, its blown out pixels mended
    // from the darkest frame
    val clear = if (light == null) FloatArray(w * h) { 1f } else spread(FloatArray(w * h) { q ->
        open(most(raw, 2 * (q / w) * width + 2 * (q % w)))
    }, w, h)
    val refWorth = if (light == null) 1f else worth(ref)
    val weight = FloatArray(w * h) { refWorth }
    for (i in sum.indices) sum[i] *= refWorth / ref.ratio
    // the noise that adds up in each block, needed only when the frames are not alike
    val noise = light?.let { FloatArray(w * h) { weight[it] * weight[it] * (refS * maxOf(refBlur[it] / ref.ratio, 0f) + refO) } }

    // the darkest frame keeps its own numbers, or its blown out places would no longer read as full
    var anchor = 1f
    for ((index, frame) in frames.withIndex()) {
        if (index == refIndex) continue
        val own = light?.get(index)
        load(frame, raw, if (own == null) meta else meta.copy(noiseS = own.noiseS, noiseO = own.noiseO), pattern, amounts?.get(index) ?: 0, index)
        val altGray = gray(raw, width, height, meta)
        val altPyramid = pyramid(if (own == null || own.ratio == brightest) altGray else gray(raw, width, height, meta, brightest / own.ratio))
        val motion = align(refPyramid, altPyramid)
        val darkest = own != null && own.ratio <= 1f
        val place = if (!darkest) null else {
            val lost = BooleanArray(motion.columns * motion.rows) { t ->
                // the part of the picture this tile was compared on, looked at in every second block
                val x0 = minOf(t % motion.columns * motion.tile, maxOf(0, w - motion.tile))
                val y0 = minOf(t / motion.columns * motion.tile, maxOf(0, h - motion.tile))
                var blown = 0
                var all = 0
                for (y in y0 until minOf(y0 + motion.tile, h) step 2) for (x in x0 until minOf(x0 + motion.tile, w) step 2) {
                    all++
                    if (most(refRaw, 2 * y * width + 2 * x) >= BLOWN) blown++
                }
                16 * blown > 15 * all
            }
            placeExactly(refPyramid[0], altPyramid[0], motion, lost).also { followSurroundings(motion, it, lost) }
        }
        val ratio = if (own == null) 1f else ref.ratio * measuredRatio(refGray, altGray, motion, place, own.ratio / ref.ratio)
        val worth = if (own == null) 1f else worth(own)
        if (darkest) anchor = ratio
        // the reported light is exact enough for judging noise, and the same for frames taken alike
        val altS = (own?.noiseS ?: meta.noiseS) / (own?.ratio ?: 1f)
        val altO = (own?.noiseO ?: meta.noiseO) / (own?.let { it.ratio * it.ratio } ?: 1f)
        val altBlur = blur3(altGray)
        val tile = motion.tile
        // Brightness alone does not tell a frame that fits. When a lamp changes its color, or something of another color moves in, both are
        // equally bright somewhere, and there the wrong color would come in as a patch. So every tile compares the colors of what it
        // would let in, in each of the four squares it reaches into, and counts for less where one of them differs
        val alike = FloatArray(motion.columns * motion.rows) { t ->
            val tx = t % motion.columns
            val ty = t / motion.columns
            val mx = motion.x[t]
            val my = motion.y[t]
            (0..3).minOf { part ->
                val left = tx * tile - tile / 2 + part % 2 * tile
                val top = ty * tile - tile / 2 + part / 2 * tile
                val refSum = FloatArray(4)
                val altSum = FloatArray(4)
                var n = 0
                for (y in top + 4 until top + tile step 8) for (x in left until left + tile) {
                    if (x < 0 || y < 0 || x >= w || y >= h || x + mx < 0 || y + my < 0 || x + mx >= w || y + my >= h) continue
                    val here = refBlur[y * w + x] / ref.ratio
                    val d = altBlur[(y + my) * w + x + mx] / ratio - here
                    if (d * d > ((refS + altS) * maxOf(here, 0f) + refO + altO) / 2f) continue
                    val a = 2 * y * width + 2 * x
                    val b = 2 * (y + my) * width + 2 * (x + mx)
                    if (maxOf(most(refRaw, a), most(raw, b)) > 0.85f) continue
                    n++
                    for (p in 0..3) {
                        refSum[p] += linear(refRaw, a, p) / ref.ratio
                        altSum[p] += linear(raw, b, p) / ratio
                    }
                }
                val even = refSum.sum() / altSum.sum()
                if (n < 4 || altSum.sum() <= 0f || refSum.sum() <= 0f) 1f else 2f - (0..3).maxOf { p ->
                    val apart = altSum[p] * even - refSum[p]
                    val tint = TINT * refSum[p]
                    apart * apart / (tint * tint + 6f * ((refS + altS) * maxOf(refSum[p], 0f) + n * (refO + altO)))
                }.coerceIn(1f, 2f)
            }
        }
        val fade = FloatArray(tile) { 0.5f - 0.5f * cos(Math.PI.toFloat() * (it + 0.5f) / tile) }
        val times = ref.ratio / ratio
        /** Where the darkest frame shows a block, between the places of the four tiles around it. */
        fun whereExactly(x: Int, y: Int, tiles: IntArray, fx: Float, fy: Float): Pair<Float, Float> {
            fun between(a: FloatArray): Float {
                val upper = a[tiles[0]] + (a[tiles[1]] - a[tiles[0]]) * fx
                val lower = a[tiles[2]] + (a[tiles[3]] - a[tiles[2]]) * fx
                return upper + (lower - upper) * fy
            }
            // between tiles that go different ways nothing lies halfway, so there the nearest one decides
            val together = goTogether(place!!, tiles)
            val nearest = tiles[(if (fx > 0.5f) 1 else 0) + (if (fy > 0.5f) 2 else 0)]
            return (x + if (together) between(place.x) else place.x[nearest]).coerceIn(0f, w - 1f) to (y + if (together) between(place.y) else place.y[nearest]).coerceIn(0f, h - 1f)
        }
        /** The average of a block, every color cut off where the reference is full. */
        fun shownRef(i: Int) = (0..3).sumOf { minOf(linear(refRaw, i, it), 1f).toDouble() }.toFloat() / 4f
        fun shown(i: Int) = (0..3).sumOf { minOf(linear(raw, i, it) * times, 1f).toDouble() }.toFloat() / 4f
        /** How far [seen] lies outside everything this frame shows up to [reach] blocks around a place. */
        fun beyond(seen: Float, px: Float, py: Float, reach: Int): Float {
            var low = Float.MAX_VALUE
            var high = 0f
            for (y in maxOf((py + 0.5f).toInt() - reach, 0)..minOf((py + 0.5f).toInt() + reach, h - 1)) for (x in maxOf((px + 0.5f).toInt() - reach, 0)..minOf((px + 0.5f).toInt() + reach, w - 1))
                shown(2 * y * width + 2 * x).let {
                    low = minOf(low, it)
                    high = maxOf(high, it)
                }
            return maxOf(low - seen, seen - high, 0f)
        }
        // before anything is mended: did the hand shake differently in the two frames, and where did something really move?
        val movedAt = place?.let { BooleanArray(motion.columns * motion.rows) }
        var shaken = 0f
        if (movedAt != null) {
            // smearing an edge makes it less steep. Summed up per tile, upright edges first, then level ones: a hand that shakes
            // sideways leaves the level ones as they are
            val edges = IntArray(2 * movedAt.size)
            val here = FloatArray(edges.size)
            val there = FloatArray(edges.size)
            val found = BooleanArray(movedAt.size)
            val tiles = IntArray(4)
            for (y in 1 until h - 1 step 2) for (x in 1 until w - 1 step 2) {
                if (clear[y * w + x] >= 1f) continue
                val ty = Math.floorDiv(y - tile / 2, tile)
                val tx = Math.floorDiv(x - tile / 2, tile)
                for (k in 0..3) tiles[k] = (ty + k / 2).coerceIn(0, motion.rows - 1) * motion.columns + (tx + k % 2).coerceIn(0, motion.columns - 1)
                val (px, py) = whereExactly(x, y, tiles, fade[x - tile / 2 - tx * tile], fade[y - tile / 2 - ty * tile])
                val i = 2 * y * width + 2 * x
                val t = minOf(y / tile, motion.rows - 1) * motion.columns + minOf(x / tile, motion.columns - 1)
                val seen = shownRef(i)
                val at = 2 * (py + 0.5f).toInt().coerceIn(1, h - 2) * width + 2 * (px + 0.5f).toInt().coerceIn(1, w - 2)
                val own = shown(at)
                if (abs(own - seen) > tolerance(seen) && beyond(seen, px, py, REACH) > 0.3f * seen + 0.02f) found[t] = true
                // between tiles that went different ways something moved, which says nothing about the hand
                if (goTogether(place, tiles)) for (way in 0..1) {
                    val step = if (way == 0) 2 else 2 * width
                    val a = shownRef(i + step) - shownRef(i - step)
                    val b = shown(at + step) - shown(at - step)
                    if (maxOf(abs(a), abs(b)) <= tolerance(seen)) continue
                    edges[t + way * movedAt.size]++
                    here[t + way * movedAt.size] += a * a
                    there[t + way * movedAt.size] += b * b
                }
            }
            for (t in found.indices) movedAt[t] = (-1..1).any { j -> (-1..1).any { i ->
                val x = t % motion.columns + i
                val y = t / motion.columns + j
                x in 0 until motion.columns && y in 0 until motion.rows && found[y * motion.columns + x]
            } }
            // a shake is everywhere and makes one frame the softer one, so the middle one of all tiles tells. What moved by itself fills only
            // a few, and what is a matter of chance goes either way
            val middle = (0..1).maxOf { way ->
                val steeper = movedAt.indices.filter { !movedAt[it] }.map { it + way * movedAt.size }.filter { edges[it] >= 4 }.map { log2((there[it] + 1e-3f) / (here[it] + 1e-3f)) }.sorted()
                if (steeper.isEmpty()) 0f else abs(steeper[steeper.size / 2])
            }
            shaken = ((middle - 0.22f) / 0.12f).coerceIn(0f, 1f)
        }
        parallelChunks(h, 32) { from, until ->
            val part = FloatArray(4)
            val tileAt = IntArray(4)
            val value = FloatArray(4)
            val was = FloatArray(4)
            val apart = FloatArray(4)
            for (y in from until until) {
                val ty = Math.floorDiv(y - tile / 2, tile)
                val fy = fade[y - tile / 2 - ty * tile]
                val ty0 = ty.coerceIn(0, motion.rows - 1)
                val ty1 = (ty + 1).coerceIn(0, motion.rows - 1)
                val up = maxOf(y - 1, 0) * w
                val down = minOf(y + 1, h - 1) * w
                for (x in 0 until w) {
                    val tx = Math.floorDiv(x - tile / 2, tile)
                    val fx = fade[x - tile / 2 - tx * tile]
                    val tx0 = tx.coerceIn(0, motion.columns - 1)
                    val tx1 = (tx + 1).coerceIn(0, motion.columns - 1)
                    tileAt[0] = ty0 * motion.columns + tx0
                    tileAt[1] = ty0 * motion.columns + tx1
                    tileAt[2] = ty1 * motion.columns + tx0
                    tileAt[3] = ty1 * motion.columns + tx1
                    part[0] = (1 - fx) * (1 - fy)
                    part[1] = fx * (1 - fy)
                    part[2] = (1 - fx) * fy
                    part[3] = fx * fy
                    val same = (1..3).all { motion.x[tileAt[it]] == motion.x[tileAt[0]] && motion.y[tileAt[it]] == motion.y[tileAt[0]] }
                    if (same) part[0] = (0..3).sumOf { (part[it] * alike[tileAt[it]]).toDouble() }.toFloat() else for (k in 0..3) part[k] *= alike[tileAt[k]]

                    val q = y * w + x
                    val here = refBlur[q] / ref.ratio
                    val slope = abs(refBlur[y * w + minOf(x + 1, w - 1)] - refBlur[y * w + maxOf(x - 1, 0)]) +
                        abs(refBlur[down + x] - refBlur[up + x])
                    val steep = SLACK * slope / ref.ratio
                    val expected = (refS + altS) * maxOf(here, 0f) + refO + altO
                    val allowed = 6f * expected / 36f + steep * steep
                    val allowedAlone = 6f * expected / 4f
                    for (k in 0 until if (same) 1 else 4) {
                        val ax = x + motion.x[tileAt[k]]
                        val ay = y + motion.y[tileAt[k]]
                        if (ax < 0 || ay < 0 || ax >= w || ay >= h) continue
                        val d = altBlur[ay * w + ax] / ratio - here
                        // the average of 3x3 blocks shows what moved, one block alone shows fine texture that does not line up
                        val e = altGray.data[ay * w + ax] / ratio - refGray.data[q] / ref.ratio
                        val at = 2 * ay * width + 2 * ax
                        var trust = (1.5f - 0.5f * maxOf(d * d / allowed, e * e / allowedAlone)).coerceIn(0f, 1f)
                        // a brighter frame has nothing to say where it is blown out, and none where the reference is and cannot check it
                        if (own != null) trust *= minOf(if (darkest) 1f else open(most(raw, at)), clear[q])
                        trust *= part[k] * worth
                        if (trust <= 0f) continue
                        weight[q] += trust
                        if (noise != null) noise[q] += trust * trust * (altS * maxOf(here, 0f) + altO)
                        val to = 2 * y * width + 2 * x
                        trust /= ratio
                        for (p in 0..3) sum[to + (p shr 1) * width + (p and 1)] += trust * linear(raw, at, p)
                    }

                    // what blew out the reference comes from the darkest frame, from exactly where it shows that place
                    if (place == null || clear[q] >= 1f) continue
                    val to = 2 * y * width + 2 * x
                    val least = open(most(refRaw, to))
                    val (px, py) = whereExactly(x, y, tileAt, fx, fy)
                    val cx = minOf(px.toInt(), w - 2)
                    val cy = minOf(py.toInt(), h - 2)
                    val at = 2 * cy * width + 2 * cx
                    // halfway between full and not full lies a false color, so beside a full pixel the nearest one is taken as it is
                    val whole = maxOf(most(raw, at), most(raw, at + 2), most(raw, at + 2 * width), most(raw, at + 2 * width + 2)) >= BLOWN
                    val ax = if (whole) floor(px - cx + 0.5f) else px - cx
                    val ay = if (whole) floor(py - cy + 0.5f) else py - cy
                    for (p in 0..3) {
                        val upper = linear(raw, at, p) + (linear(raw, at + 2, p) - linear(raw, at, p)) * ax
                        val lower = linear(raw, at + 2 * width, p) + (linear(raw, at + 2 * width + 2, p) - linear(raw, at + 2 * width, p)) * ax
                        value[p] = upper + (lower - upper) * ay
                    }
                    // the hand shakes differently in every frame, and then an edge never quite agrees. Mixing colors there would paint it, so
                    // all four come from this frame, as long as the reference shows something that lies around here
                    var share = (1f - clear[q]) * shaken
                    if (share > 0f) {
                        val seen = shownRef(to)
                        val own = (0..3).sumOf { minOf(value[it] * times, 1f).toDouble() }.toFloat() / 4f
                        if (abs(own - seen) > tolerance(seen)) share *= (2f - beyond(seen, px, py, REACH) / tolerance(seen)).coerceIn(0f, 1f)
                    }
                    // what blew out the reference was at least that bright. Where this frame is much darker, the edge of something may lie
                    // beside it, and the brightest block around tells more. If that is dark too, something was in the way that has moved
                    // since, and white light is closest to the truth. After a shake it is simply the edge that was smeared
                    val full = (0..3).filter { linear(refRaw, to, it) >= BLOWN }
                    fun tooDark() = if (full.isEmpty()) 0f else ((0.7f - full.sumOf { value[it].toDouble() }.toFloat() / full.size * times) / 0.15f).coerceIn(0f, 1f)
                    // how much of it is only white light by guess. When the whole camera swung that is still the best there is
                    var guessed = 0f
                    val beside = tooDark() * if (movedAt!![minOf(y / tile, motion.rows - 1) * motion.columns + minOf(x / tile, motion.columns - 1)]) 1f else 1f - shaken
                    if (beside > 0f) {
                        val mx = (px + 0.5f).toInt().coerceIn(1, w - 2)
                        val my = (py + 0.5f).toInt().coerceIn(1, h - 2)
                        val best = (0..8).map { 2 * (my + it / 3 - 1) * width + 2 * (mx + it % 3 - 1) }.maxBy { i -> (0..3).sumOf { linear(raw, i, it).toDouble() }.toFloat() }
                        for (p in 0..3) value[p] += (linear(raw, best, p) - value[p]) * beside
                        val moved = tooDark() * beside
                        guessed = moved * (1f - shaken)
                        for (p in 0..3) value[p] += (minOf(whiteLight[p] / times, 1f) - value[p]) * moved
                    }
                    // beside an edge the two do not show quite the same. The colors the reference still sees then stay, and the blown out ones
                    // come from this frame made as bright as those. Taken as they are they would paint a colored line around every lamp
                    var seenOpen = 0f
                    var ownOpen = 0f
                    var differs = 0f
                    var clash = 0f
                    var faintest = 1f
                    for (p in 0..3) {
                        was[p] = linear(refRaw, to, p)
                        val sees = open(was[p])
                        seenOpen += sees * was[p]
                        ownOpen += sees * value[p] * times
                        val off = abs(value[p] * times - was[p]) / maxOf(was[p], 0.02f)
                        apart[p] = ((off - 0.1f) * 10f).coerceIn(0f, 1f)
                        clash = maxOf(clash, sees * ((off - CLASH) / CLASH).coerceIn(0f, 1f))
                        differs = maxOf(differs, sees * apart[p])
                        faintest = minOf(faintest, was[p] / whiteLight[p])
                    }
                    // where one of them is far from full, the edge itself runs through these four, and the dark ones say nothing about the bright
                    differs *= tints * ((faintest - NEAR_FULL) * 10f).coerceIn(0f, 1f)
                    val alike = if (ownOpen <= 0f) 1f else 1f + ((seenOpen / ownOpen).coerceIn(0.125f, 8f) - 1f) * differs
                    // After a swing of the camera both may show a whole area quite differently: white here, and there only one color full. Mixed, that
                    // one would glow, so all four come from this frame. Not at an edge, where the two often disagree by a pixel and it would show as
                    // an outline. Not where the mix is no stronger a color than this frame has. And not where this frame is darker than what was
                    // full or only a guess: beside someone who walks past it may show another place
                    if (clash > 0f && least < 1f && share < 1f) {
                        fun even(from: ShortArray, bx: Int, by: Int): Float {
                            fun light(dx: Int, dy: Int) = (2 * (by + dy).coerceIn(0, h - 1) * width + 2 * (bx + dx).coerceIn(0, w - 1)).let { i -> linear(from, i, 0) + linear(from, i, 1) + linear(from, i, 2) + linear(from, i, 3) }
                            val a = floatArrayOf(light(0, 0), light(-1, 0), light(1, 0), light(0, -1), light(0, 1))
                            return ((a.min() / maxOf(a.max(), 1e-3f) - 0.6f) * 5f).coerceIn(0f, 1f)
                        }
                        fun pale(of: (Int) -> Float) = FloatArray(4) { of(it) / whiteLight[it] }.let { a -> maxOf(a.min(), 0f) / maxOf(a.max(), 1e-6f) }
                        val mix = pale { p ->
                            val sees = least + (open(was[p]) - least) * apart[p]
                            val alone = (1f - sees) * if (was[p] < BLOWN) open(value[p]) else 1f
                            alone * value[p] * (if (was[p] < BLOWN) 1f else alike) * times + (1f - alone) * was[p]
                        }
                        val glows = ((pale { value[it] * times } - mix) * 5f).coerceIn(0f, 1f)
                        val fits = full.minOfOrNull { ((value[it] * times / was[it] - 1f) * 5f).coerceIn(0f, 1f) } ?: 1f
                        share += (1f - share) * clash * (1f - least) * tints * glows * fits * (1f - guessed) * minOf(even(refRaw, x, y), even(raw, (px + 0.5f).toInt(), (py + 0.5f).toInt()))
                    }
                    for (p in 0..3) {
                        // where both show the same, all four colors come from one frame, or a small difference in brightness would be a tint
                        val sees = least + (open(was[p]) - least) * apart[p]
                        // what is full here but not in the reference lies elsewhere
                        val alone = (1f - sees) * if (was[p] < BLOWN) open(value[p]) else 1f
                        sum[to + (p shr 1) * width + (p and 1)] += refWorth * ((share * value[p] + (1f - share) * alone * (if (was[p] < BLOWN) value[p] else value[p] * alike)) / ratio - (share + (1f - share) * alone) * was[p] / ref.ratio)
                    }
                    val kept = (1f - share) * least
                    val light = maxOf(here, 0f)
                    noise!![q] += refWorth * refWorth * ((1f - kept) * (1f - kept) * (altS * light + altO) - (1f - kept * kept) * (refS * light + refO))
                }
            }
        }
    }
    parallelChunks(height, 32) { from, until ->
        for (y in from until until) for (x in 0 until width) sum[y * width + x] *= anchor / weight[(y / 2) * w + x / 2]
    }
    // from here on a weight means: as clean as this many of the darkest frame
    if (noise != null) for (q in weight.indices) weight[q] = weight[q] * weight[q] * (meta.noiseS * maxOf(refBlur[q] / ref.ratio, 0f) + meta.noiseO) / noise[q]
    val average = weight.average().toFloat()
    removeFaintStuckPixels(sum, width, height, meta, average)
    return MergedRaw(BayerImage(width, height, sum), average, weight)
}
