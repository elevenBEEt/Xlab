package com.xlab.core

import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.night.mergeBurst
import com.xlab.core.night.meta
import com.xlab.core.night.raw
import com.xlab.core.raw.ArrayRaw
import com.xlab.core.raw.BayerImage
import com.xlab.core.raw.Cfa
import com.xlab.core.raw.DevelopParams
import com.xlab.core.raw.DirectRaw
import com.xlab.core.NativeImage.toDirect
import com.xlab.core.NativeImage.toFloatArray
import com.xlab.core.NativeImage.toIntArray
import com.xlab.core.raw.MergedRaw
import com.xlab.core.raw.PackedImage
import com.xlab.core.raw.ShadingMap
import com.xlab.core.raw.develop
import com.xlab.core.render.Frame
import com.xlab.core.render.LightMap
import com.xlab.core.render.encodePhoto
import com.xlab.core.render.lightFor
import com.xlab.core.render.renderPhoto
import com.xlab.core.render.withStamp
import com.xlab.core.render.yuvToPacked
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The fast C++ must make the same picture as the readable Kotlin. */
class NativeTest {
    /** Like camera memory: rows are longer than the picture. */
    class Direct(private val r: ArrayRaw) : DirectRaw {
        override val width = r.width
        override val height = r.height
        override val stride = r.width * 2 + 32
        override val buffer: ByteBuffer = ByteBuffer.allocateDirect(stride * r.height).order(ByteOrder.nativeOrder()).also { b ->
            for (y in 0 until height) for (x in 0 until width) b.putShort(y * stride + 2 * x, r.data[y * width + x])
        }
        override fun row(y: Int, out: ShortArray, offset: Int) = r.row(y, out, offset)
    }

    private fun scene(x: Int, y: Int) = 0.02f + 0.4f * (0.5f + 0.5f * sin(x * 0.07f) * sin(y * 0.05f + x * 0.01f)) + if ((x / 40 + y / 40) % 5 == 0) 0.3f else 0f

    /** A handheld burst with something small walking through it. */
    private fun burst(w: Int = 320, h: Int = 240) = List(5) { n ->
        Direct(raw(w, h, 10L + n) { x, y -> if (x in 60 + 20 * n..90 + 20 * n && y in 100..140) 0.8f else scene(x + 2 * n, y - 4 * n) })
    }

    private fun shaded(cfa: Cfa) = meta(cfa, floatArrayOf(1.9f, 1f, 1.02f, 1.6f)).copy(
        shading = ShadingMap(5, 4, FloatArray(80) { 1f + 0.08f * (it / 4 % 5 - 2) * (it / 4 % 5 - 2) + 0.02f * (it % 4) }),
    )

    private fun compare(name: String, a: PackedImage, b: PackedImage, average: Double, most: Int) {
        var sum = 0L
        var top = 0
        for (i in a.data.indices) for (shift in intArrayOf(0, 10, 20)) {
            val d = abs((a.data[i] shr shift and 1023) - (b.data[i] shr shift and 1023))
            sum += d
            top = maxOf(top, d)
        }
        val mean = sum / (a.data.size * 3.0)
        println("$name: average difference $mean of 1023, largest $top")
        assertTrue("$name average $mean", mean < average)
        assertTrue("$name largest $top", top <= most)
    }

    @Test fun libraryLoads() = assertTrue(NativeImage.problem.toString(), NativeImage.available)

    @Test fun mergeMatches() {
        val a = mergeBurst(burst(), meta(), native = false)
        val b = mergeBurst(burst(), meta(), native = true)
        val worst = a.image.data.indices.maxOf { abs(a.image.data[it] - b.image.data[it]) }
        val average = a.image.data.indices.sumOf { abs(a.image.data[it] - b.image.data[it]).toDouble() } / a.image.data.size
        println("merge: average $average, largest $worst")
        assertTrue("$average", average < 1e-4)
        assertTrue("$worst", worst < 0.02f)
        assertEquals(a.frames, b.frames, 1e-5f)
        assertTrue(b.image.direct != null && b.image.direct!!.isDirect)
        assertTrue(b.weightDirect != null && b.weightDirect!!.isDirect)
        val fromBuffer = b.image.direct!!.toFloatArray(b.image.data.size)
        assertTrue(fromBuffer.indices.all { abs(fromBuffer[it] - b.image.data[it]) == 0f })
    }

    /** Tiles that show another color than the reference count for less, which must fade from tile to tile the same way. */
    @Test fun mergeMatchesUnderALampThatChangesItsColor() {
        val frames = List(4) { n ->
            Direct(raw(320, 240, 30L + n) { x, y ->
                val red = (x and 1) == 0 && (y and 1) == 0
                val blue = (x and 1) == 1 && (y and 1) == 1
                // stronger towards one side, and different in every frame
                val turn = 0.12f * n * (x / 320f) * (y / 240f)
                scene(x, y) * if (red) 1f + turn else if (blue) 1f - turn else 1f
            })
        }
        val (a, b) = listOf(false, true).map { mergeBurst(frames, meta(), 0, it) }
        val image = a.image.data.indices.map { abs(a.image.data[it] - b.image.data[it]) }
        val weight = a.weights!!.indices.map { abs(a.weights!![it] - b.weights!![it]) }
        println("changing lamp: average ${image.average()}, weights ${weight.average()} of ${a.frames}")
        assertTrue("some tiles have to count for less, ${a.frames}", a.frames < 3.9f)
        assertTrue("${image.average()}", image.average() < 1e-4)
        assertTrue("${weight.average()}", weight.average() < 2e-3)
    }

    /** A long exposure by hand is a single frame. */
    @Test fun oneFrameComesOutAsItIs() {
        val frame = burst().first()
        for (native in listOf(false, true)) {
            val out = mergeBurst(listOf(frame), meta(), native = native)
            assertEquals(1f, out.frames, 0f)
            val line = ShortArray(frame.width).also { frame.row(100, it, 0) }
            for (x in line.indices) assertEquals((line[x] - 64) / 959f, out.image.data[100 * frame.width + x], 1e-5f)
        }
    }

    @Test fun developMatchesForEverySetting() {
        for (cfa in listOf(Cfa.RGGB, Cfa.GRBG, Cfa.GBRG, Cfa.BGGR)) {
            // with and without lens data, and with each color reaching the sensor's limit first
            for (m in listOf(shaded(cfa), meta(cfa, floatArrayOf(1.9f, 1f, 1.02f, 1.6f)), meta(cfa, floatArrayOf(1f, 1.3f, 1.3f, 2.4f)), meta(cfa, floatArrayOf(1.5f, 1.2f, 1.2f, 1f)))) for (p in listOf(DevelopParams(), DevelopParams(2.5f, 0.5f, 1f, 0.3f), DevelopParams(1f, 0f, 0f, 0f))) {
                val merged = mergeBurst(burst(), m, native = false)
                compare("develop $cfa $p", develop(merged, m, p, native = false), develop(merged, m, p, native = true), 1.0, 12)
            }
        }
    }

    /** C++ works on parts of the picture, a few rows at a time. Every part has to know enough of what is above and beside it. */
    @Test fun developMatchesWhereItsPartsMeet() {
        val m = shaded(Cfa.GRBG)
        // several parts across and down, and an end that fills only half of the last one
        val merged = mergeBurst(listOf(raw(610, 1090, 5) { x, y -> scene(x, y) }), m, native = true)
        for (p in listOf(DevelopParams(2.5f, 0.5f, 1f), DevelopParams(2.5f, 0.5f, 0f), DevelopParams(2.5f, 0.35f, 0.6f, auto = 0.5f, dim = 0.7f), DevelopParams(1f, 0f, 1f))) {
            compare("parts $p", develop(merged, m, p, native = false), develop(merged, m, p, native = true), 0.1, 3)
        }
    }

    /** Blotches are looked for in cells of 8 and 32 pixels, which the right and lower edges cut through. Something walks through, so not every place has as many frames. */
    @Test fun developMatchesWhereCellsAreCutOff() {
        val m = shaded(Cfa.GRBG)
        for ((w, h) in listOf(330 to 250, 70 to 42, 38 to 74)) {
            // dark and of different colors, so that blotches matter
            fun dark(x: Int, y: Int) = (0.004f + 0.03f * scene(x, y)) * if (x > w / 2 && (x and 1) == (y and 1)) 1.3f else 1f
            val frames = List(5) { n -> Direct(raw(w, h, 50L + n) { x, y -> if (x in 10 + 5 * n..25 + 5 * n && y in 12..30) 0.2f else dark(x, y) }) }
            val merged = mergeBurst(frames, m, 0, native = true)
            val p = DevelopParams(6f, 0.35f, 0.6f, auto = 0.5f)
            compare("cut cells $w x $h", develop(merged, m, p, native = false), develop(merged, m, p, native = true), 0.1, 3)
        }
    }

    /** A lamp's glow is whitened by how sure the lamp is, and its color counts only up to a limit. A strongly blue one reaches both. */
    @Test fun developMatchesAroundAStronglyColoredLamp() {
        val m = meta(Cfa.RGGB, floatArrayOf(1f, 1f, 1f, 1f))
        fun lamp(x: Int, y: Int) = minOf(hypot(x - 256f, y - 150f), hypot(x - 256f, y - 230f))
        for (glow in listOf(floatArrayOf(0.2f, 1f, 2.6f), floatArrayOf(2.4f, 1f, 0.2f), floatArrayOf(1.2f, 1f, 0.8f))) for (wall in listOf(0.35f, 3f)) {
            val image = BayerImage(512, 384, FloatArray(512 * 384) {
                val x = it % 512
                val y = it / 512
                val there = when {
                    lamp(x, y) < 12f -> 6f
                    x in 236 until 276 && y in 170 until 210 || y > 340 -> 0.002f
                    else -> (0.03f + wall * exp(-lamp(x, y) / 45f)) * floatArrayOf(1.02f, 1f, 0.86f)[m.cfa.channel(x, y)]
                }
                (there + 0.1f * exp(-lamp(x, y) / 55f) * glow[m.cfa.channel(x, y)]) / 6f
            })
            val merged = MergedRaw(image, 30f)
            val p = DevelopParams(6f, 0.5f, 0f)
            compare("lamp ${glow.toList()} wall $wall", develop(merged, m, p, native = false), develop(merged, m, p, native = true), 0.1, 2)
        }
    }

    /** The first column is as much part of the picture as the others, also where a color is full. */
    @Test fun developMatchesWhereTheFirstColumnIsFull() {
        for (cfa in listOf(Cfa.RGGB, Cfa.GRBG)) for (gains in listOf(floatArrayOf(1f, 1.3f, 1.3f, 2.4f), floatArrayOf(1.5f, 1.2f, 1.2f, 1f), floatArrayOf(1.9f, 1f, 1f, 1.6f))) {
            val m = meta(cfa, gains)
            val merged = mergeBurst(listOf(raw(96, 64, 7) { x, _ -> if (x < 6) 1.6f else 0.3f }), m, native = true)
            val (a, b) = listOf(false, true).map { develop(merged, m, DevelopParams(0.5f, 0f, 0f, 0f), it) }
            val most = (0 until 64).maxOf { y -> (0..2).maxOf { abs(a.rgb(0, y)[it] - b.rgb(0, y)[it]) } } * 1023
            assertTrue("$cfa ${gains.toList()}: $most", most < 3f)
        }
    }

    /** How bright a pixel can get differs from place to place under lens shading, and more rows of that are needed than of the picture. */
    @Test fun developMatchesInBrightPlacesTowardsTheCorners() {
        val m = shaded(Cfa.GRBG).copy(shading = ShadingMap(5, 4, FloatArray(80) { 1f + 0.9f * (it / 20) + 0.1f * (it % 4) }))
        val image = raw(200, 330, 6) { x, y -> 0.5f + 0.6f * sin(x * 0.5f) * sin(y * 0.9f) }
        val merged = mergeBurst(listOf(image), m, native = true)
        for (p in listOf(DevelopParams(1f, 0.35f, 0.6f), DevelopParams(3f, 0.35f, 0f))) {
            compare("bright $p", develop(merged, m, p, native = false), develop(merged, m, p, native = true), 0.05, 2)
        }
    }

    @Test fun finalPictureMatches() {
        val rnd = Random(4)
        val src = PackedImage(200, 150, IntArray(30_000) { rnd.nextInt() and 0x3fffffff })
        val lut = CubeLut(17, FloatArray(17 * 17 * 17 * 3) { rnd.nextFloat() })
        val look = Look("x", "X", grain = 0.7f, grainSize = 2f, grainRough = 0.6f, vignette = 0.5f, sharpen = 0.4f)
        val frame = Frame(10, 6, 180, 140)
        fun draw(native: Boolean) = IntArray(180 * 140).also { out ->
            renderPhoto(src, lut, look, frame, 0.3f, 9, native) { y, rows, px -> px.copyInto(out, y * 180, 0, rows * 180) }
        }
        val a = draw(false)
        val b = draw(true)
        assertTrue(a.indices.all { i -> listOf(0, 8, 16, 24).all { abs((a[i] ushr it and 255) - (b[i] ushr it and 255)) <= 1 } })
    }

    /** Drawing a developed picture must read the direct buffer and leave the Java array unmade. */
    @Test fun renderReadsADirectPictureWithoutMakingTheArray() {
        val picture = develop(mergeBurst(burst(), shaded(Cfa.GRBG), native = true), shaded(Cfa.GRBG), DevelopParams(1.2f, 0.3f), native = true)
        assertFalse(picture.arrayHeld)
        val look = Look("x", "X", grain = 0.4f, vignette = 0.3f, sharpen = 0.2f)
        val lut = CubeLut.identity(17)
        val frame = Frame(0, 0, picture.width, picture.height)
        val drawn = IntArray(picture.width * picture.height)
        renderPhoto(picture, lut, look, frame, 0.1f, 3, native = true) { y, rows, px -> px.copyInto(drawn, y * picture.width, 0, rows * picture.width) }
        assertFalse(picture.arrayHeld)
        val fromArray = IntArray(drawn.size)
        renderPhoto(PackedImage(picture.width, picture.height, IntArray(picture.width * picture.height) { picture[it] }), lut, look, frame, 0.1f, 3, native = true) { y, rows, px ->
            px.copyInto(fromArray, y * picture.width, 0, rows * picture.width)
        }
        assertTrue(drawn.indices.all { i -> listOf(0, 8, 16).all { abs((drawn[i] ushr it and 255) - (fromArray[i] ushr it and 255)) <= 1 } })
        val original = encodePhoto(picture, CubeLut.identity(2), Look("original", "Original"), frame, 0f, 1, 97)
        assertFalse(picture.arrayHeld)
        val originalFromArray = encodePhoto(PackedImage(picture.width, picture.height, IntArray(picture.width * picture.height) { picture[it] }), CubeLut.identity(2), Look("original", "Original"), frame, 0f, 1, 97)
        assertTrue(original.contentEquals(originalFromArray))
    }

    /** Native develop leaves the packed picture in a direct buffer, and encode has to read that buffer, not a blank copy. */
    @Test fun nativeDevelopedPictureEncodesFromItsBuffer() {
        val m = shaded(Cfa.GRBG)
        val merged = mergeBurst(burst(), m, native = true)
        val picture = develop(merged, m, DevelopParams(1.2f, 0.3f), native = true)
        assertTrue(picture.direct != null && picture.direct!!.isDirect)
        val fromBuffer = picture.direct!!.toIntArray(picture.data.size)
        assertTrue(fromBuffer.contentEquals(picture.data))
        val look = Look("x", "X", grain = 0.4f, grainSize = 2f, vignette = 0.5f, sharpen = 0.2f)
        val lut = CubeLut.identity(17)
        val frame = Frame(0, 0, picture.width, picture.height)
        val drawn = IntArray(picture.width * picture.height)
        renderPhoto(picture, lut, look, frame, 0.1f, 3, native = false) { y, rows, px -> px.copyInto(drawn, y * picture.width, 0, rows * picture.width) }
        val file = encodePhoto(picture, lut, look, frame, 0.1f, 3, 97)
        val fromArray = encodePhoto(PackedImage(picture.width, picture.height, picture.data), lut, look, frame, 0.1f, 3, 97)
        assertTrue("buffer encode ${file.size} B, array encode ${fromArray.size} B", file.contentEquals(fromArray))
        val shown = ImageIO.read(ByteArrayInputStream(file))
        assertEquals(picture.width to picture.height, shown.width to shown.height)
        var total = 0.0
        var worst = 0
        for (i in drawn.indices) for (shift in listOf(0, 8, 16)) {
            val d = abs((drawn[i] ushr shift and 255) - (shown.getRGB(i % picture.width, i / picture.width) ushr shift and 255))
            total += d
            worst = maxOf(worst, d)
        }
        assertTrue("mean ${total / drawn.size / 3}, worst $worst", total / drawn.size / 3 < 2 && worst <= 24)
        val blank = PackedImage(picture.width, picture.height, null, NativeImage.directBytes(picture.width * picture.height * 4))
        val blankFile = encodePhoto(blank, lut, look, frame, 0.1f, 3, 97)
        assertFalse(blankFile.contentEquals(file))
        val blankShown = ImageIO.read(ByteArrayInputStream(blankFile))
        var blankMean = 0.0
        for (i in drawn.indices) blankMean += abs((drawn[i] and 255) - (blankShown.getRGB(i % picture.width, i / picture.width) and 255))
        blankMean /= drawn.size
        assertTrue("encode ignored the buffer, blank mean $blankMean", blankMean > 5)
    }

    /** The date is written into the picture, then encode has to see those pixels, including when they live off the heap. */
    @Test fun dateStampAppearsInTheEncodedJpeg() {
        val m = shaded(Cfa.GRBG)
        val picture = develop(mergeBurst(burst(), m, native = true), m, DevelopParams(1.2f, 0.3f), native = true)
        val look = Look("x", "X")
        val lut = CubeLut.identity(17)
        val frame = Frame(0, 0, picture.width, picture.height)
        val plain = ImageIO.read(ByteArrayInputStream(encodePhoto(picture, lut, look, frame, 0f, 1, 97)))
        val stamped = picture.withStamp("'26 12 27", frame, 0) {
            ImageIO.read(ByteArrayInputStream(encodePhoto(picture, lut, look, frame, 0f, 1, 97)))
        }
        val arrayPicture = PackedImage(picture.width, picture.height, IntArray(picture.width * picture.height) { picture[it] })
        val arrayStamped = arrayPicture.withStamp("'26 12 27", frame, 0) {
            ImageIO.read(ByteArrayInputStream(encodePhoto(arrayPicture, lut, look, frame, 0f, 1, 97)))
        }
        var changed = 0
        var worst = 0
        for (y in 0 until picture.height) for (x in 0 until picture.width) {
            val a = stamped.getRGB(x, y)
            val b = arrayStamped.getRGB(x, y)
            val p = plain.getRGB(x, y)
            if (a != p) changed++
            for (shift in listOf(0, 8, 16)) worst = maxOf(worst, abs((a ushr shift and 255) - (b ushr shift and 255)))
        }
        assertTrue("stamp changed $changed pixels", changed > 50)
        assertTrue("array and buffer stamp differ by $worst", worst <= 1)
        val plainFile = encodePhoto(picture, lut, look, frame, 0f, 1, 97)
        picture.withStamp("'26 12 27", frame, 0) { encodePhoto(picture, lut, look, frame, 0f, 1, 97) }
        assertTrue(plainFile.contentEquals(encodePhoto(picture, lut, look, frame, 0f, 1, 97)))
    }

    @Test fun nativeRefusesBuffersItCannotUse() {
        val w = 32
        val h = 24
        val image = NativeImage.directBytes(w * h * 4)
        val out = NativeImage.directBytes(w * h * 4)
        val cfa = intArrayOf(0, 1, 1, 2)
        val plane = intArrayOf(0, 1, 2, 3)
        val wb = floatArrayOf(1f, 1f, 1f, 1f)
        val matrix = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        val params = FloatArray(19)
        fun developWith(src: ByteBuffer, dest: ByteBuffer = out) = NativeImage.develop(
            src, w, h, 1f, null, cfa, plane, wb, matrix, 1e-4f, 1e-6f, 0, 0, null, params, dest,
        )
        fun refused(block: () -> Unit) = try {
            block()
            false
        } catch (_: IllegalStateException) {
            true
        }
        assertTrue(refused { developWith(ByteBuffer.allocate(w * h * 4).order(ByteOrder.nativeOrder())) })
        assertTrue(refused { developWith(NativeImage.directBytes(w * h * 4 - 4)) })
        assertTrue(refused { developWith(image.duplicate().apply { position(4) }) })
        assertTrue(refused { developWith(image, out.asReadOnlyBuffer().order(ByteOrder.nativeOrder())) })
        developWith(image.asReadOnlyBuffer().order(ByteOrder.nativeOrder()), NativeImage.directBytes(w * h * 4))
        val table = FloatArray(2 * 2 * 2 * 3) { 0.5f }
        fun encodeWith(src: ByteBuffer) = NativeImage.encodeDirect(
            src, w, h, table, 2, 0, 0, w, h, 0f, 1.01f, 0f, 0f, 0f, 1, null, 0, 0, 1, 0, 0, 90,
        )
        assertTrue(refused { encodeWith(ByteBuffer.allocate(w * h * 4)) })
        assertTrue(refused { encodeWith(NativeImage.directBytes(w * h * 4 - 4)) })
        assertTrue(refused { encodeWith(out.duplicate().apply { position(4) }) })
        assertTrue(encodeWith(out.asReadOnlyBuffer().order(ByteOrder.nativeOrder())).isNotEmpty())
        val drawn = IntArray(w * h)
        fun drawWith(src: ByteBuffer) = NativeImage.renderRowsDirect(
            src, w, h, table, 2, 0, 0, w, h, 0f, 1.01f, 0f, 0f, 0f, 1, null, 0, 0, 1, 0, 1, drawn,
        )
        assertTrue(refused { drawWith(ByteBuffer.allocate(w * h * 4)) })
        assertTrue(refused { drawWith(NativeImage.directBytes(w * h * 4 - 4)) })
        drawWith(out.asReadOnlyBuffer().order(ByteOrder.nativeOrder()))
        val yuv = NativeImage.directBytes(w * h * 4)
        fun yuvWith(dest: ByteBuffer) = NativeImage.yuvRowsDirect(
            NativeImage.directBytes(w * h), w, NativeImage.directBytes(w * h / 2), NativeImage.directBytes(w * h / 2), w, 1, w, h, 0, h, dest,
        )
        assertTrue(refused { yuvWith(ByteBuffer.allocate(w * h * 4)) })
        assertTrue(refused { yuvWith(NativeImage.directBytes(w * h * 4 - 4)) })
        yuvWith(yuv)
        assertTrue(refused {
            NativeImage.merge(arrayOf(NativeImage.directBytes(w * h * 2)), w * 2, w, h, floatArrayOf(0f, 0f, 0f, 0f), 1f, 1e-4f, 1e-6f, 0, NativeImage.directBytes(4), NativeImage.directBytes(w * h), null, floatArrayOf(1f, 1f, 1f, 1f), null, 0, null)
        })
        val raw = NativeImage.directBytes(w * h * 2)
        val sum = NativeImage.directBytes(w * h * 4)
        val weight = NativeImage.directBytes((w / 2) * (h / 2) * 4)
        assertTrue(refused {
            NativeImage.merge(
                arrayOf(raw), w * 2, w, h, floatArrayOf(0f, 0f, 0f, 0f), 1f, 1e-4f, 1e-6f, 0,
                sum.asReadOnlyBuffer().order(ByteOrder.nativeOrder()), weight, null, floatArrayOf(1f, 1f, 1f, 1f), null, 0, null,
            )
        })
        assertTrue(refused {
            NativeImage.merge(
                arrayOf(raw), w * 2, w, h, floatArrayOf(0f, 0f, 0f, 0f), 1f, 1e-4f, 1e-6f, 0,
                sum, weight.asReadOnlyBuffer().order(ByteOrder.nativeOrder()), null, floatArrayOf(1f, 1f, 1f, 1f), null, 0, null,
            )
        })
    }

    /** lightFor on a direct picture has to match the array and Kotlin maps, and must not copy the picture into a Java array. */
    @Test fun lightForReadsADirectPictureWithoutMakingTheArray() {
        val src = grey(201, 151) { x, y -> if (hypot(x - 100.5f, y - 75.5f) < 6f) 1f else 0.15f }
        val direct = PackedImage(src.width, src.height, null, src.data.toDirect())
        assertFalse(direct.arrayHeld)
        val frame = Frame(0, 0, 201, 151)
        val kotlin = lightFor(src, frame, 0.5f, 0.3f, 3, native = false)
        val fromArray = lightFor(src, frame, 0.5f, 0.3f, 3, native = true)
        val fromDirect = lightFor(direct, frame, 0.5f, 0.3f, 3, native = true)
        compareLight("direct glow", kotlin, fromDirect)
        compareLight("array glow", fromArray, fromDirect)
        assertFalse(direct.arrayHeld)
        assertThrows(IllegalStateException::class.java) {
            NativeImage.lightForDirect(ByteBuffer.allocate(201 * 151 * 4), 201, 151, 0, 0, 201, 151, 0.5f, 0f, 1)
        }
        assertThrows(IllegalStateException::class.java) {
            NativeImage.lightForDirect(NativeImage.directBytes(201 * 151 * 4 - 4), 201, 151, 0, 0, 201, 151, 0.5f, 0f, 1)
        }
        assertThrows(IllegalStateException::class.java) {
            NativeImage.lightForDirect(direct.direct!!.duplicate().apply { position(4) }, 201, 151, 0, 0, 201, 151, 0.5f, 0f, 1)
        }
        assertThrows(IllegalStateException::class.java) {
            NativeImage.lightForDirect(direct.direct!!, 201, 151, 10, 10, 201, 151, 0.5f, 0f, 1)
        }
        assertFalse(direct.arrayHeld)
    }

    @Test fun writtenFileShowsThePicture() {
        val look = Look("x", "X", grain = 0.4f, grainSize = 2f, vignette = 0.5f, sharpen = 0.2f)
        for ((w, h) in listOf(200 to 150, 208 to 144, 35 to 17)) {
            // soft, as JPEG keeps color at half the size
            val src = PackedImage(w + 8, h + 6, IntArray((w + 8) * (h + 6)) { i ->
                val x = i % (w + 8)
                val y = i / (w + 8)
                PackedImage.pack(0.5f + 0.45f * sin(x * 0.05f), 0.5f + 0.4f * sin(y * 0.07f), 0.5f + 0.5f * sin((x + y) * 0.03f))
            })
            val lut = CubeLut.identity(17)
            val frame = Frame(4, 2, w, h)
            val drawn = IntArray(w * h)
            renderPhoto(src, lut, look, frame, 0.1f, 3, native = false) { y, rows, px -> px.copyInto(drawn, y * w, 0, rows * w) }
            val file = encodePhoto(src, lut, look, frame, 0.1f, 3, 97)
            val shown = ImageIO.read(ByteArrayInputStream(file))
            assertEquals(w to h, shown.width to shown.height)
            var total = 0.0
            var worst = 0
            for (i in drawn.indices) for (shift in listOf(0, 8, 16)) {
                val d = abs((drawn[i] ushr shift and 255) - (shown.getRGB(i % w, i / w) ushr shift and 255))
                total += d
                worst = maxOf(worst, d)
            }
            assertTrue("$w x $h: mean ${total / drawn.size / 3}, worst $worst", total / drawn.size / 3 < 1.2 && worst <= 12)
        }
    }

    /** What grain pushes below black or above white is cut off in the first column too. */
    @Test fun writtenFileCutsOffTheFirstColumn() {
        val look = Look("x", "X", grain = 1f, grainSize = 1f)
        // in color, as a reader cuts off what is grey by itself
        val (red, cyan) = floatArrayOf(0.99f, 0.01f, 0.01f) to floatArrayOf(0.01f, 0.99f, 0.99f)
        for (first in listOf(red, cyan)) {
            val src = PackedImage(64, 48, IntArray(64 * 48) { PackedImage.pack(first[0], first[1], first[2]) })
            val frame = Frame(0, 0, 64, 48)
            val drawn = IntArray(64 * 48)
            renderPhoto(src, CubeLut.identity(17), look, frame, 0.1f, 3, native = false) { y, rows, px -> px.copyInto(drawn, y * 64, 0, rows * 64) }
            val shown = ImageIO.read(ByteArrayInputStream(encodePhoto(src, CubeLut.identity(17), look, frame, 0.1f, 3, 100)))
            fun light(c: Int) = 0.299f * (c shr 16 and 255) + 0.587f * (c shr 8 and 255) + 0.114f * (c and 255)
            val off = (0..3).map { x -> (0 until 48).map { y -> abs(light(drawn[y * 64 + x]) - light(shown.getRGB(x, y))) }.average() }
            // 1.2 and 1.4 where the first column was left as it was
            assertTrue("${first.toList()}: $off", off[0] < 1.1 && off[1] < 1.25)
        }
    }

    /** Extreme pictures make the longest codes and the most bytes that look like markers. */
    @Test fun writtenFileSurvivesNoise() {
        val rnd = Random(8)
        val grey = PackedImage(640, 480, IntArray(640 * 480) { (if (rnd.nextBoolean()) rnd.nextInt(2) * 1023 else rnd.nextInt(1024)) * 0x100401 })
        val color = PackedImage(640, 480, IntArray(640 * 480) { if (rnd.nextBoolean()) 0x3fffffff else rnd.nextInt() and 0x3fffffff })
        for (quality in listOf(100, 97, 40, 1)) for (src in listOf(grey, color)) {
            val file = encodePhoto(src, CubeLut.identity(2), Look("x", "X"), Frame(0, 0, 640, 480), 0f, 1, quality)
            val shown = ImageIO.read(ByteArrayInputStream(file))
            assertEquals(640 to 480, shown.width to shown.height)
            if (quality != 100 || src !== grey) continue
            val mean = src.data.indices.sumOf { i -> abs((src.data[i] and 1023) / 1023.0 * 255 - (shown.getRGB(i % 640, i / 640) and 255)) } / src.data.size
            assertTrue("mean $mean", mean < 1)
        }
    }

    /** A phone may keep the thread that starts the work on two of its cores, and every thread made from there inherits that. */
    @Test fun workLeavesTheCoresItWasBornOn() {
        fun tasks() = File("/proc/self/task").listFiles()!!.associate { it.name to (runCatching { File(it, "status").readText() }.getOrNull()?.substringAfter("Cpus_allowed_list:")?.lines()?.first()?.trim() ?: "gone") }
        fun hold(cores: String) = assertEquals(0, ProcessBuilder("taskset", "-apc", cores, ProcessHandle.current().pid().toString()).redirectErrorStream(true).start().also { it.inputStream.readBytes() }.waitFor())
        val before = tasks().values.first()
        val cores = Runtime.getRuntime().availableProcessors()
        assumeTrue("this computer already holds the tests to $before", cores > 1 && before == "0-${cores - 1}")
        val m = shaded(Cfa.GRBG)
        val merged = mergeBurst(burst(), m, native = true)
        try {
            hold("0")
            develop(merged, m, DevelopParams(2f, 0.4f), native = true)
            val free = tasks().values.count { it == before }
            assertTrue("$free of $cores threads may use every core: ${tasks()}", free >= cores)
            assertTrue(NativeImage.timing(), "held to 1 of $cores cores" in NativeImage.timing())
            develop(merged, m, DevelopParams(2f, 0.4f), native = true)
            assertFalse(NativeImage.timing(), "held to" in NativeImage.timing())
        } finally {
            hold(before)
        }
    }

    /** Pace is about heat and time only. */
    @Test fun paceNeverChangesThePicture() {
        val m = shaded(Cfa.GRBG)
        fun make() = develop(mergeBurst(burst(), m, native = true), m, DevelopParams(2f, 0.4f), native = true).data
        val usual = make()
        try {
            for ((threads, gentle) in listOf(1 to false, 2 to true, 4 to true)) {
                NativeImage.pace(threads, gentle)
                assertTrue("$threads threads", usual.contentEquals(make()))
            }
        } finally {
            NativeImage.pace(0, false)
        }
        val cores = "( by \\d\\.\\d cores)?"
        assertTrue(NativeImage.timing(), Regex("measure \\d+$cores, blotches \\d+$cores, develop \\d+$cores, \\d+ threads?").matches(NativeImage.timing()))
        NativeImage.pace(2, false)
        make()
        assertTrue(NativeImage.timing(), NativeImage.timing().endsWith("2 threads"))
        NativeImage.pace(0, false)
    }

    /** Kotlin and C++ have to agree in HDR and in Night, not only in a normal photo. */
    @Test fun developMatchesInHdrAndNight() {
        val m = shaded(Cfa.GRBG)
        val merged = mergeBurst(burst(), m, native = true)
        val hdr = DevelopParams(2.5f, 0.5f, 0.6f, auto = 0.8f, counted = 0.7f)
        val night = DevelopParams(7f, 0.35f, 0.6f, auto = 0.5f, dim = 1f, measured = 1792f, rotation = 90)
        compare("hdr", develop(merged, m, hdr, native = false), develop(merged, m, hdr, native = true), 0.1, 3)
        compare("night", develop(merged, m, night, native = false), develop(merged, m, night, native = true), 0.1, 3)
        // a picture whose sides are not a multiple of the tile, and a single row of tiles
        for ((w, h) in listOf(194 to 80, 64 to 512, 408 to 66)) {
            val odd = mergeBurst(listOf(raw(w, h, 9) { x, y -> scene(x, y) }), m, native = true)
            compare("edge $w x $h", develop(odd, m, DevelopParams(2f, 0.4f), native = false), develop(odd, m, DevelopParams(2f, 0.4f), native = true), 0.1, 3)
        }
    }

    /** Lens shading that changes from row to row, so a stored row used for the wrong line shows up. */
    @Test fun developMatchesWhereShadingChangesDownThePicture() {
        for (h in listOf(80, 96, 330)) {
            val m = meta(Cfa.GRBG, floatArrayOf(1.9f, 1f, 1.02f, 1.6f)).copy(
                shading = ShadingMap(3, h, FloatArray(3 * h * 4) { 0.7f + 1.6f * (it / 4 / 3) / (h - 1f) + 0.03f * (it % 4) }),
            )
            val merged = mergeBurst(listOf(raw(200, h, 6) { x, y -> 0.55f + 0.4f * scene(x, y) }), m, native = true)
            for (p in listOf(DevelopParams(3.5f, 0.4f, 0.6f), DevelopParams(3.5f, 0.4f, 0f))) {
                compare("steep shade $h $p", develop(merged, m, p, native = false), develop(merged, m, p, native = true), 0.035, 1)
            }
        }
    }

    /**
     * A phone holds work with a kernel cpuset. Asking for every core again does not get the missing cores back, and Crew
     * must start no more threads than those cores. A taskset hold is not this: settle can widen that.
     */
    @Test fun crewStartsNoMoreThreadsThanAKernelHoldAllows() {
        fun allowed() = File("/proc/self/status").readLines().first { it.startsWith("Cpus_allowed_list:") }
            .substringAfter(":").trim().split(",").sumOf { part ->
                val ends = part.split("-").map { it.toInt() }
                ends.last() - ends.first() + 1
            }
        val root = File("/sys/fs/cgroup")
        val held = File(root, "xlab-crew-hold")
        val origin = File("/proc/self/cgroup").readText().substringAfter("::").trim()
        val ready = runCatching {
            if (!held.exists()) held.mkdir()
            File(held, "cpuset.cpus").writeText("0-1")
            File(held, "cgroup.procs").writeText(ProcessHandle.current().pid().toString())
            allowed() <= 2
        }.getOrDefault(false)
        assumeTrue("this computer cannot put the tests in a kernel cpuset", ready)
        val m = shaded(Cfa.GRBG)
        try {
            develop(mergeBurst(burst(), m, native = true), m, DevelopParams(2f, 0.4f), native = true)
            val threads = Regex("(\\d+) threads?").find(NativeImage.timing())!!.groupValues[1].toInt()
            assertTrue("held to ${allowed()} cores, started $threads threads: ${NativeImage.timing()}", threads <= allowed() && threads <= 2)
            assertTrue(NativeImage.timing(), "held to" in NativeImage.timing())
        } finally {
            try {
                File(root, origin.trimStart('/')).resolve("cgroup.procs").writeText(ProcessHandle.current().pid().toString())
            } catch (_: Exception) {
            }
            held.delete()
        }
    }

    private fun mapOf(frame: Frame, data: FloatArray): LightMap {
        val cell = maxOf(1, (maxOf(frame.width, frame.height) / 510f).roundToInt())
        return LightMap(cell, (frame.width + cell - 1) / cell, (frame.height + cell - 1) / cell, data)
    }

    private fun nativeLight(src: PackedImage, frame: Frame, glow: Float, leak: Float, seed: Int): LightMap? {
        val data = NativeImage.lightFor(src.data, src.width, src.height, frame.x, frame.y, frame.width, frame.height, glow, leak, seed) ?: return null
        return mapOf(frame, data)
    }

    private fun picture(w: Int, h: Int, of: (Int, Int) -> Triple<Float, Float, Float>) =
        PackedImage(w, h, IntArray(w * h) { i -> of(i % w, i / w).let { PackedImage.pack(it.first, it.second, it.third) } })

    private fun grey(w: Int, h: Int, of: (Int, Int) -> Float) = picture(w, h) { x, y -> of(x, y).let { Triple(it, it, it) } }

    private fun compareLight(name: String, a: LightMap?, b: LightMap?) {
        if (a == null || b == null) {
            assertEquals("$name: one map is missing", a == null, b == null)
            return
        }
        assertEquals("$name cell", a.cell, b.cell)
        assertEquals("$name width", a.width, b.width)
        assertEquals("$name height", a.height, b.height)
        var sum = 0.0
        var top = 0f
        for (i in a.data.indices) {
            val d = abs(a.data[i] - b.data[i])
            sum += d
            top = maxOf(top, d)
        }
        val mean = sum / a.data.size
        println("$name: glow map average $mean, largest $top")
        assertTrue("$name average $mean", mean < 1e-6)
        assertTrue("$name largest $top", top <= 1e-5f)
    }

    private fun drawn(src: PackedImage, light: LightMap?, frame: Frame) = IntArray(frame.width * frame.height).also { out ->
        renderPhoto(src, CubeLut.identity(33), Look("x", "X", glow = 0.5f), frame, 0f, 1, true, light) { y, rows, px ->
            px.copyInto(out, y * frame.width, 0, rows * frame.width)
        }
    }

    private fun assertPixels(name: String, a: IntArray, b: IntArray) {
        var top = 0
        for (i in a.indices) for (shift in intArrayOf(0, 8, 16)) {
            top = maxOf(top, abs((a[i] ushr shift and 255) - (b[i] ushr shift and 255)))
        }
        println("$name: largest pixel difference $top of 255")
        assertTrue("$name largest $top", top <= 1)
    }

    /** Kotlin lightFor is the readable twin. C++ has to make the same glow map, and the same finished photo. */
    @Test fun lightMatches() {
        val w = 1020
        val h = 765
        val whole = Frame(0, 0, w, h)
        val lamp = grey(w, h) { x, y -> if (hypot(x - 500f, y - 380f) < 12f) 1f else 0.2f }
        val yellowLamp = picture(w, h) { x, y -> if (hypot(x - 240f, y - 180f) < 10f) Triple(1f, 0.98f, 0.7f) else Triple(0.18f, 0.16f, 0.12f) }
        val window = grey(w, h) { x, y -> if (x in 300..700 && y in 200..500) 1f else 0.45f }
        val dark = grey(w, h) { _, _ -> 0.08f }
        val walls = grey(w, h) { x, _ -> if (x < 500) 180 / 255f else 0.2f }
        val normal = picture(w, h) { x, y ->
            Triple(0.25f + 0.4f * x / w, 0.22f + 0.35f * y / h, 0.2f + 0.3f * ((x + y) % 80) / 80f)
        }
        val spots = grey(w, h) { x, y -> if ((x / 60 + y / 50) % 7 == 0) 1f else 0.1f + 0.5f * x / w }
        val scenes = listOf(
            "lamp" to lamp, "yellow lamp" to yellowLamp, "window" to window, "dark" to dark,
            "walls" to walls, "normal" to normal, "spots" to spots,
        )
        val frames = listOf(whole, Frame(30, 41, 901, 603), Frame(0, 0, 510, 382), Frame(4, 2, 200, 150))
        for ((name, src) in scenes) for (frame in frames) {
            if (frame.x + frame.width > src.width || frame.y + frame.height > src.height) continue
            for ((glow, leak, seed) in listOf(Triple(0.5f, 0f, 3), Triple(0f, 0.6f, 5), Triple(0.35f, 0.3f, 9), Triple(0f, 0f, 1), Triple(1f, 0.8f, 6))) {
                val kotlin = lightFor(src, frame, glow, leak, seed, native = false)
                val cpp = nativeLight(src, frame, glow, leak, seed)
                compareLight("$name ${frame.width}x${frame.height} glow $glow leak $leak seed $seed", kotlin, cpp)
            }
        }
        // dark and ordinary walls must stay without a glow map
        assertNull(nativeLight(dark, whole, 1f, 0f, 1))
        assertNull(nativeLight(walls, whole, 1f, 0f, 1))
        assertNull(nativeLight(normal, whole, 1f, 0f, 1))
        assertNotNull(nativeLight(lamp, whole, 0.35f, 0f, 1))
        assertNotNull(nativeLight(yellowLamp, whole, 0.35f, 0f, 1))
        assertNull(nativeLight(lamp, whole, 0f, 0f, 1))
    }

    /** The glow map from C++ has to finish the same photo as the Kotlin map, drawn and written as JPEG. */
    @Test fun lightPhotoMatches() {
        val w = 1020
        val h = 765
        val frame = Frame(0, 0, w, h)
        val look = Look("x", "X", glow = 0.5f, grain = 0.2f, vignette = 0.2f)
        val lut = CubeLut.identity(33)
        val scenes = listOf(
            grey(w, h) { x, y -> if (hypot(x - 500f, y - 380f) < 12f) 1f else 0.2f },
            grey(w, h) { _, _ -> 0.08f },
            picture(w, h) { x, y -> Triple(0.25f + 0.4f * x / w, 0.22f + 0.35f * y / h, 0.2f + 0.3f * ((x + y) % 80) / 80f) },
            grey(w, h) { x, y -> if (x in 300..700 && y in 200..500) 1f else 0.45f },
        )
        for ((n, src) in scenes.withIndex()) {
            val kotlin = lightFor(src, frame, 0.5f, 0.3f, 3, native = false)
            val cpp = nativeLight(src, frame, 0.5f, 0.3f, 3)
            compareLight("photo $n map", kotlin, cpp)
            assertPixels("photo $n drawn", drawn(src, kotlin, frame), drawn(src, cpp, frame))
            val a = encodePhoto(src, lut, look, frame, 0.1f, 3, 97, kotlin)
            val b = encodePhoto(src, lut, look, frame, 0.1f, 3, 97, cpp)
            val shownA = ImageIO.read(ByteArrayInputStream(a))
            val shownB = ImageIO.read(ByteArrayInputStream(b))
            assertEquals(w to h, shownA.width to shownA.height)
            val pa = IntArray(w * h) { shownA.getRGB(it % w, it / w) }
            val pb = IntArray(w * h) { shownB.getRGB(it % w, it / w) }
            assertPixels("photo $n jpeg", pa, pb)
        }
    }

    /** Small, odd and negatively seeded pictures, and frames that do not fit the packed array. */
    @Test fun lightEdges() {
        fun lamp(w: Int, h: Int) = grey(w, h) { x, y -> if (hypot(x - w / 2f, y - h / 2f) < 6f) 1f else 0.15f }
        for ((w, h) in listOf(160 to 120, 199 to 149, 201 to 151, 35 to 17)) {
            val src = lamp(w, h)
            val frame = Frame(0, 0, w, h)
            for ((glow, leak, seed) in listOf(Triple(0.5f, 0f, 3), Triple(0f, 0.6f, -42), Triple(0.35f, 0.3f, -42), Triple(1f, 0.8f, 6))) {
                compareLight(
                    "$w x $h glow $glow leak $leak seed $seed",
                    lightFor(src, frame, glow, leak, seed, native = false),
                    nativeLight(src, frame, glow, leak, seed),
                )
            }
            assertNotNull(nativeLight(src, frame, 0.5f, 0f, -42))
        }
        val src = lamp(201, 151)
        val frame = Frame(0, 0, 201, 151)
        compareLight("negative seed leak", lightFor(src, frame, 0f, 0.6f, -42, native = false), nativeLight(src, frame, 0f, 0.6f, -42))
        assertThrows(IllegalStateException::class.java) {
            NativeImage.lightFor(IntArray(10), 201, 151, 0, 0, 201, 151, 0.5f, 0f, 1)
        }
        assertThrows(IllegalStateException::class.java) {
            NativeImage.lightFor(src.data, 201, 151, 10, 10, 201, 151, 0.5f, 0f, 1)
        }
        assertThrows(IllegalStateException::class.java) {
            NativeImage.lightFor(src.data, 0, 151, 0, 0, 201, 151, 0.5f, 0f, 1)
        }
        assertThrows(IllegalStateException::class.java) {
            NativeImage.lightFor(src.data, 201, 151, -1, 0, 201, 151, 0.5f, 0f, 1)
        }
    }

    @Test fun yuvMatches() {
        val rnd = Random(5)
        fun bytes(n: Int) = ByteBuffer.allocateDirect(n).also { b -> repeat(n) { i -> b.put(i, rnd.nextInt().toByte()) } }
        val y = bytes(80 * 48)
        val uv = bytes(80 * 24 + 1)
        val v = uv.duplicate().apply { position(1) }.slice()
        fun make(native: Boolean) = yuvToPacked(64, 48, y, 80, uv, v, 80, 2, native)
        compare("yuv", make(false), make(true), 0.1, 1)
        val packed = make(true)
        assertTrue(packed.direct != null && packed.direct!!.isDirect)
        assertFalse(packed.arrayHeld)
        val file = encodePhoto(packed, CubeLut.identity(2), Look("x", "X"), Frame(0, 0, 64, 48), 0f, 1, 97)
        assertFalse(packed.arrayHeld)
        assertTrue(file.size > 100)
    }

    @Test fun lightSpeed() {
        val w = 4080
        val h = 3060
        val src = PackedImage(w, h, IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            val dx = x - w * 0.5f
            val dy = y - h * 0.5f
            val v = if (dx * dx + dy * dy < 18f * 18f) 1f else 0.18f + 0.25f * x / w
            PackedImage.pack(v, v * 0.97f, v * 0.9f)
        })
        val frame = Frame(0, 0, w, h)
        val look = Look("x", "X", glow = 0.5f, grain = 0.2f, vignette = 0.2f)
        val lut = CubeLut.identity(17)
        repeat(3) {
            lightFor(src, frame, 0.5f, 0.3f, 3, native = false)
            lightFor(src, frame, 0.5f, 0.3f, 3, native = true)
        }
        fun ms(block: () -> Unit): Long {
            val t = System.nanoTime()
            block()
            return (System.nanoTime() - t) / 1_000_000
        }
        val rounds = 8
        var kLight = 0L
        var nLight = 0L
        var kEnc = 0L
        var nEnc = 0L
        repeat(rounds) {
            lateinit var kMap: LightMap
            lateinit var nMap: LightMap
            kLight += ms { kMap = lightFor(src, frame, 0.5f, 0.3f, 3, native = false)!! }
            nLight += ms { nMap = lightFor(src, frame, 0.5f, 0.3f, 3, native = true)!! }
            kEnc += ms { encodePhoto(src, lut, look, frame, 0.1f, 3, 97, kMap) }
            nEnc += ms { encodePhoto(src, lut, look, frame, 0.1f, 3, 97, nMap) }
        }
        println("lightSpeed ${w}x$h: Kotlin lightFor ${kLight / rounds.toDouble()} ms, C++ lightFor ${nLight / rounds.toDouble()} ms, " +
            "Kotlin lightFor+encode ${(kLight + kEnc) / rounds.toDouble()} ms, C++ lightFor+encode ${(nLight + nEnc) / rounds.toDouble()} ms")
    }

    @Test fun fullSizeSpeed() {
        // small scenes stretched, so building the frames does not take longer than the test
        val w = 4080
        val h = 3060
        val frames = List(4) { n ->
            val small = raw(510, 340, 3L + n) { x, y -> scene(x, y) }
            object : DirectRaw {
                override val width = w
                override val height = h
                override val stride = w * 2
                override val buffer: ByteBuffer = ByteBuffer.allocateDirect(stride * h).order(ByteOrder.nativeOrder()).also { b ->
                    val s = b.asShortBuffer()
                    for (y in 0 until h) for (k in 0 until 8) s.put(small.data, y % 340 * 510, 510)
                }
                override fun row(y: Int, out: ShortArray, offset: Int) { buffer.duplicate().order(ByteOrder.nativeOrder()).asShortBuffer().position(y * w).get(out, offset, w) }
            }
        }
        val m = shaded(Cfa.GRBG)
        val p = DevelopParams(1.2f, 0.3f)
        val look = Look("x", "X", grain = 0.5f, vignette = 0.1f)
        for (native in listOf(false, true)) {
            var t = System.nanoTime()
            fun lap() = ((System.nanoTime() - t) / 1_000_000).also { t = System.nanoTime() }
            val merged = mergeBurst(frames, m, native = native)
            val a = lap()
            val picture = develop(merged, m, p, native)
            val b = lap()
            if (native) encodePhoto(picture, CubeLut.identity(33), look, Frame(0, 0, w, h), 0.25f, 1, 90)
            val c = lap()
            renderPhoto(picture, CubeLut.identity(33), look, Frame(0, 0, w, h), 0.25f, 1, native) { _, _, _ -> }
            println("speed ${if (native) "C++, ${NativeImage.timing()}" else "Kotlin"}: merge of 4 $a ms, develop $b ms, encode $c ms, look ${lap()} ms")
        }
    }

    /**
     * The finish path of one photo: glow map, look and JPEG, then the kept original. Three rounds after one warmup, C++ only.
     * The picture stays off the Java heap, as it does after develop on the phone.
     */
    @Test fun finishPathSpeed() {
        val w = 4080
        val h = 3060
        val frames = List(4) { n ->
            val small = raw(510, 340, 3L + n) { x, y -> scene(x, y) }
            object : DirectRaw {
                override val width = w
                override val height = h
                override val stride = w * 2
                override val buffer: ByteBuffer = ByteBuffer.allocateDirect(stride * h).order(ByteOrder.nativeOrder()).also { b ->
                    val s = b.asShortBuffer()
                    for (y in 0 until h) for (k in 0 until 8) s.put(small.data, y % 340 * 510, 510)
                }
                override fun row(y: Int, out: ShortArray, offset: Int) { buffer.duplicate().order(ByteOrder.nativeOrder()).asShortBuffer().position(y * w).get(out, offset, w) }
            }
        }
        val picture = develop(mergeBurst(frames, shaded(Cfa.GRBG), native = true), shaded(Cfa.GRBG), DevelopParams(1.2f, 0.3f), native = true)
        val frame = Frame(0, 0, w, h)
        val look = Look("x", "X", glow = 0.5f, grain = 0.5f, vignette = 0.1f)
        val lut = CubeLut.identity(33)
        val originalLut = CubeLut.identity(2)
        val originalLook = Look("original", "Original")
        fun once(): Triple<Long, Long, Long> {
            val t0 = System.nanoTime()
            val map = lightFor(picture, frame, 0.5f, 0f, 1, native = true)
            val t1 = System.nanoTime()
            encodePhoto(picture, lut, look, frame, 0.25f, 1, 97, map)
            val t2 = System.nanoTime()
            lightFor(picture, frame, 0f, 0f, 1, native = true)
            encodePhoto(picture, originalLut, originalLook, frame, 0f, 1, 97)
            val t3 = System.nanoTime()
            return Triple((t1 - t0) / 1_000_000, (t2 - t1) / 1_000_000, (t3 - t2) / 1_000_000)
        }
        once()
        val rounds = List(3) { once() }
        println(
            "finishPathSpeed ${w}x$h arrayHeld=${picture.arrayHeld}: " +
                rounds.joinToString("; ") { "light ${it.first} ms, look+JPEG ${it.second} ms, original ${it.third} ms" },
        )
        assertFalse(picture.arrayHeld)
    }
}
