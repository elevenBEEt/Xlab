package com.xlab.core.edit

import com.xlab.core.look.LUT_SIZE
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.half
import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MasksTest {
    /** The left half red, the right half blue, darker toward the bottom. */
    private fun two(w: Int = 400, h: Int = 300) = PackedImage(w, h, IntArray(w * h) { i ->
        val l = 1f - 0.7f * (i / w) / h
        if (i % w < w / 2) PackedImage.pack(0.8f * l, 0.2f * l, 0.2f * l) else PackedImage.pack(0.2f * l, 0.3f * l, 0.8f * l)
    })

    private fun cover(m: Mask, p: PackedImage = two()) = maskPicture(m, p).let { b -> { x: Float, y: Float -> (b[(y * p.height).toInt() * p.width + (x * p.width).toInt()].toInt() and 255) / 255f } }
    private fun of(vararg p: Piece, inverted: Boolean = false) = Mask("m", p.toList(), inverted = inverted)
    private val line = Stroke(listOf(Spot(0.2f, 0.5f), Spot(0.8f, 0.5f)), 0.05f)

    @Test fun aBrushIsFullInTheMiddleAndSoftAtItsEdge() {
        val at = cover(of(Piece(PieceKind.BRUSH, strokes = listOf(line))))
        assertEquals(1f, at(0.5f, 0.5f), 0.02f)
        // 0.05 of the longer side is 20 pixels of 300
        assertTrue(at(0.5f, 0.55f) in 0.2f..0.8f)
        assertEquals(0f, at(0.5f, 0.58f), 0.01f)
        assertEquals(0f, at(0.1f, 0.5f), 0.01f)
    }

    @Test fun flowAddsUpToDensityAndAnEraserTakesAway() {
        val weak = line.copy(flow = 0.4f, density = 0.7f)
        fun at(n: Int) = cover(of(Piece(PieceKind.BRUSH, strokes = List(n) { weak })))(0.5f, 0.5f)
        assertEquals(0.28f, at(1), 0.02f)
        assertTrue(at(2) > at(1) + 0.1f)
        assertEquals(0.7f, at(20), 0.02f)
        val gone = cover(of(Piece(PieceKind.BRUSH, strokes = listOf(line, Stroke(listOf(Spot(0.5f, 0.5f)), 0.05f, erase = true)))))
        assertEquals(0f, gone(0.5f, 0.5f), 0.02f)
        assertEquals(1f, gone(0.3f, 0.5f), 0.02f)
    }

    @Test fun autoStaysOnTheColorUnderTheBrush() {
        val down = Stroke(listOf(Spot(0.45f, 0.2f), Spot(0.45f, 0.6f)), 0.1f, 0.1f)
        val plain = cover(of(Piece(PieceKind.BRUSH, strokes = listOf(down))))
        val auto = cover(of(Piece(PieceKind.BRUSH, strokes = listOf(down.copy(auto = true)))))
        assertTrue(plain(0.52f, 0.4f) > 0.9f)
        assertEquals(0f, auto(0.52f, 0.4f), 0.02f)
        assertTrue(auto(0.45f, 0.4f) > 0.9f)
    }

    /** The color under the brush is that of the place it is at, not of where the stroke began. */
    @Test fun autoFollowsTheColorAlongTheStroke() {
        val across = Stroke(listOf(Spot(0.2f, 0.3f), Spot(0.35f, 0.3f), Spot(0.65f, 0.3f), Spot(0.8f, 0.3f)), 0.05f, 0.1f, auto = true)
        val at = cover(of(Piece(PieceKind.BRUSH, strokes = listOf(across))))
        assertTrue("${at(0.25f, 0.3f)} ${at(0.75f, 0.3f)}", at(0.25f, 0.3f) > 0.9f && at(0.75f, 0.3f) > 0.9f)
    }

    /** The density says how much is painted at most. An eraser takes all of it away, whatever that is set to. */
    @Test fun anEraserIgnoresTheDensity() {
        val gone = cover(of(Piece(PieceKind.BRUSH, strokes = listOf(line, line.copy(erase = true, density = 0.2f)))))
        assertEquals(0f, gone(0.5f, 0.5f), 0.01f)
    }

    /** What is seen right after painting is what the saved copy shows. */
    @Test fun aStrokeThatLeavesThePhotoKeepsItsWay() {
        val far = Stroke(listOf(Spot(0.5f, 0.5f), Spot(1.5f, 0.8f), Spot(1.5f, 1.4f), Spot(0.5f, 0.6f)), 0.03f)
        val kept = far.onPhoto()
        assertTrue("${kept.points}", kept.points.all { it.x in 0f..1f && it.y in 0f..1f })
        assertEquals(Spot(1f, 0.65f), kept.points[1].let { Spot(it.x, Math.round(it.y * 1000) / 1000f) })
        // in again at the lower edge, as the last way crosses that one first
        assertEquals(1f, kept.points[kept.points.size - 2].let { maxOf(it.x, it.y) }, 1e-5f)
        assertSame(line, line.onPhoto())
        fun edit(s: Stroke) = PhotoEdit(masks = listOf(of(Piece(PieceKind.BRUSH, strokes = listOf(s))).copy(adjust = Adjust(exposure = 1f))))
        val back = parsePhotoEdit(edit(kept).toText())!!.masks[0].pieces[0].strokes[0]
        for ((a, b) in kept.points.zip(back.points)) assertEquals(0f, maxOf(abs(a.x - b.x), abs(a.y - b.y)), 1f / 4095f)
        // however it was made, the line that is written is the same
        assertEquals(edit(kept).toText(), edit(far).toText())
        // never on the photo, and only passing a corner outside
        for (s in listOf(listOf(Spot(1.2f, 0.2f), Spot(1.4f, 0.9f)), listOf(Spot(0.9f, -0.3f), Spot(1.4f, 0.2f)), listOf(Spot(-1f, 0.5f), Spot(2f, 0.5f))).map { Stroke(it) })
            assertTrue(s.onPhoto().points.all { it.x in 0f..1f && it.y in 0f..1f })
    }

    @Test fun shapesCoverWhatTheyShould() {
        val linear = cover(of(Piece(PieceKind.LINEAR, listOf(0.5f, 0.2f, 0.5f, 0.8f))))
        assertEquals(1f, linear(0.1f, 0.1f), 0.01f)
        assertEquals(0.5f, linear(0.9f, 0.5f), 0.03f)
        assertEquals(0f, linear(0.5f, 0.9f), 0.01f)
        // half as wide as high, and lying on its side when turned
        val radial = listOf(0.5f, 0.5f, 0.1f, 0.3f, 0f, 0.2f)
        assertEquals(1f, cover(of(Piece(PieceKind.RADIAL, radial)))(0.5f, 0.75f), 0.01f)
        assertEquals(0f, cover(of(Piece(PieceKind.RADIAL, radial)))(0.65f, 0.5f), 0.01f)
        val turned = cover(of(Piece(PieceKind.RADIAL, radial.toMutableList().also { it[4] = 90f })))
        assertEquals(1f, turned(0.7f, 0.5f), 0.01f)
        assertEquals(0f, turned(0.5f, 0.75f), 0.01f)
        // clockwise: its long side goes from the upper right to the lower left
        val slanted = cover(of(Piece(PieceKind.RADIAL, radial.toMutableList().also { it[4] = 45f })), PackedImage(300, 300, IntArray(90_000)))
        assertEquals(1f, slanted(0.35f, 0.65f), 0.01f)
        assertEquals(0f, slanted(0.65f, 0.65f), 0.01f)
        val inverted = cover(of(Piece(PieceKind.RADIAL, radial, inverted = true)))
        assertEquals(0f, inverted(0.5f, 0.5f), 0.01f)
        assertEquals(1f, inverted(0.9f, 0.5f), 0.01f)
    }

    @Test fun rangesFindBrightnessAndColor() {
        val light = cover(of(Piece(PieceKind.LIGHT, listOf(0f, 0f, 0.12f, 0.2f))))
        assertEquals(1f, light(0.2f, 0.97f), 0.02f)
        assertEquals(0f, light(0.2f, 0.02f), 0.02f)
        val color = cover(of(Piece(PieceKind.COLOR, listOf(0.3f, 0.6f, 0.15f, 0.15f))))
        for (y in listOf(0.05f, 0.5f, 0.95f)) {
            assertTrue("$y ${color(0.2f, y)}", color(0.2f, y) > 0.9f)
            assertEquals(0f, color(0.8f, y), 0.02f)
        }
    }

    @Test fun partsAreAddedTakenAwayAndCrossed() {
        val a = Piece(PieceKind.LINEAR, listOf(0.5f, 0.5f, 0.501f, 0.5f))
        val b = Piece(PieceKind.LINEAR, listOf(0.5f, 0.5f, 0.5f, 0.501f))
        fun corners(m: Mask) = cover(m).let { f -> listOf(f(0.2f, 0.2f), f(0.8f, 0.2f), f(0.2f, 0.8f), f(0.8f, 0.8f)).map { Math.round(it) } }
        assertEquals(listOf(1, 1, 1, 0), corners(of(a, b)))
        assertEquals(listOf(0, 0, 1, 0), corners(of(a, b.copy(join = Join.SUBTRACT))))
        assertEquals(listOf(1, 0, 0, 0), corners(of(a, b.copy(join = Join.INTERSECT))))
        assertEquals(listOf(0, 1, 1, 1), corners(of(a, b.copy(join = Join.INTERSECT), inverted = true)))
    }

    private val left = Piece(PieceKind.LINEAR, listOf(0.5f, 0.5f, 0.501f, 0.5f))
    private fun after(e: PhotoEdit, p: PackedImage = two()) = Worked(p).of(e)

    @Test fun onlyWhatIsCoveredChangesAndNothingElseBySingleSteps() {
        val p = two()
        for (a in listOf(Adjust(exposure = 1f), Adjust(shadows = 1f), Adjust(clarity = 1f), Adjust(hue = 0.5f), Adjust(noise = 1f, sharpness = 1f, highlights = -1f))) {
            val q = after(PhotoEdit(masks = listOf(Mask("m", listOf(left), a))), p)
            assertTrue("$a", p.data.indices.any { it % 400 < 195 && p[it] != q[it] })
            for (y in listOf(10, 150, 290)) for (x in 210 until 400 step 7) assertEquals("$a", p[y * 400 + x], q[y * 400 + x])
        }
    }

    @Test fun amountHiddenAndOrder() {
        val p = two()
        fun red(m: List<Mask>) = after(PhotoEdit(masks = m), p)[150 * 400 + 100] ushr 20
        val m = Mask("m", listOf(left), Adjust(exposure = -2f))
        assertEquals((red(emptyList()) + red(listOf(m))) / 2f, red(listOf(m.copy(amount = 0.5f))).toFloat(), 2f)
        assertEquals(red(emptyList()), red(listOf(m.copy(shown = false))))
        // the second looks for brightness in the photo as it was, not as the first left it
        val dark = Mask("n", listOf(Piece(PieceKind.LIGHT, listOf(0f, 0f, 0.05f, 0.08f))), Adjust(exposure = 3f))
        assertEquals(red(listOf(m)), red(listOf(m, dark)))
    }

    private val all = PhotoEdit(
        adjust = Adjust(highlights = -0.5f, shadows = 0.5f, clarity = 0.4f, sharpness = 0.5f),
        masks = listOf(
            Mask("a", listOf(left, Piece(PieceKind.LIGHT, listOf(0.1f, 0.2f, 0.9f, 1f), join = Join.INTERSECT)), Adjust(exposure = 0.7f, texture = 0.5f)),
            Mask("b", listOf(Piece(PieceKind.BRUSH, strokes = listOf(line.copy(auto = true)))), Adjust(saturation = -1f, hue = 0.3f)),
        ),
    )

    /** The second looks for what is dark, and the first has made more of it dark. */
    private val afterEachOther = PhotoEdit(masks = listOf(Mask("a", listOf(left), Adjust(exposure = -2f)), Mask("b", listOf(Piece(PieceKind.LIGHT, listOf(0f, 0f, 0.1f, 0.15f))), Adjust(saturation = -1f, exposure = 2f))))

    @Test fun savingMakesTheSameAsLookingFromFarAndClose() {
        for (e in listOf(all, afterEachOther, all.copy(masks = all.masks.take(1), adjust = Adjust()), all.copy(masks = all.masks.drop(1)), all.copy(adjust = Adjust(haze = 0.5f)), all.copy(adjust = Adjust(shadows = 1f)), PhotoEdit())) {
            val p = two()
            val seen = Worked(p).of(e).data.copyOf()
            assertArrayEquals(seen, Worked(p, lean = true).of(e).data)
            assertArrayEquals(seen, workedOnce(two(), e, LUT_SIZE).data)
            // looking never changes the photo that was opened
            assertArrayEquals(two().data, p.data)
        }
    }

    @Test fun aChangeInTheMiddleIsNotForgotten() {
        val steps = listOf(
            all, all.copy(adjust = all.adjust.copy(shadows = 0f)), PhotoEdit(), all.copy(masks = all.masks.reversed()), all.copy(masks = emptyList()), all,
            all.copy(masks = all.masks.map { it.copy(shown = false) }), all.copy(adjust = Adjust()), all.copy(adjust = Adjust(clarity = 0.4f)), all.copy(masks = all.masks.map { it.copy(amount = 0.5f) }), all,
        )
        for (lean in listOf(false, true)) {
            val kept = Worked(two(), lean)
            for (e in steps) assertArrayEquals(Worked(two()).of(e).data, kept.of(e).data)
            // what the table does, and what a mask is called, asks for nothing new
            assertSame(kept.of(all), kept.of(all.copy(adjust = all.adjust.copy(saturation = 0.5f), masks = all.masks.map { it.copy(name = "x") })))
        }
    }

    /** Strokes are kept while a slider moves and added to, and what the earlier masks make is too. None of that may be seen. */
    @Test fun whatIsKeptIsNeverOld() {
        val photo = two()
        val random = Random(4)
        val kept = Worked(photo)
        val lean = Worked(photo, lean = true)
        fun stroke() = Stroke(List(3) { Spot(random.nextFloat(), random.nextFloat()) }, 0.08f, auto = random.nextBoolean(), erase = random.nextInt(4) == 0)
        var e = PhotoEdit(masks = List(3) { Mask("$it", listOf(Piece(PieceKind.BRUSH, strokes = listOf(stroke()))), Adjust(exposure = 0.5f)) })
        repeat(60) { n ->
            val i = random.nextInt(maxOf(1, e.masks.size))
            fun with(m: (Mask) -> Mask) = e.copy(masks = e.masks.mapIndexed { k, old -> if (k == i) m(old) else old })
            fun strokes(s: (List<Stroke>) -> List<Stroke>) = with { m -> m.copy(pieces = m.pieces.map { p -> p.copy(strokes = s(p.strokes)) }) }
            e = when (random.nextInt(8)) {
                0, 1 -> with { it.copy(adjust = it.adjust.copy(exposure = random.nextFloat())) }
                2, 3 -> strokes { it + stroke() }
                4 -> strokes { it.dropLast(1) }
                5 -> strokes { it.drop(1) + stroke() }
                6 -> e.copy(adjust = e.adjust.copy(shadows = random.nextFloat(), clarity = random.nextInt(2) * 0.5f))
                else -> e.copy(masks = e.masks.shuffled(random).take(2) + Mask("new", listOf(Piece(PieceKind.BRUSH, strokes = listOf(stroke()))), Adjust(temperature = 0.4f)))
            }
            val fresh = workedOnce(PackedImage(photo.width, photo.height, photo.data.copyOf()), e, LUT_SIZE).data
            assertArrayEquals("$n", fresh, kept.of(e).data)
            assertArrayEquals("$n", fresh, lean.of(e).data)
        }
        assertArrayEquals(two().data, photo.data)
    }

    /** The saved photo is as large as it gets, so it gets finer colors than the preview. */
    @Test fun savingTakesAFinerTable() {
        val e = PhotoEdit(masks = listOf(of(Piece(PieceKind.LINEAR, listOf(0.5f, 2f, 0.5f, 3f))).copy(adjust = Adjust(exposure = 3f, contrast = 1f))))
        fun at(size: Int) = workedOnce(two(), e, size).data
        // without any table
        val exact = EditColor(PhotoEdit(adjust = e.masks[0].adjust), Films(null, null)).let { color -> two().data.map { v -> FloatArray(3) { (v shr 20 - 10 * it and 1023) / 1023f }.also(color::paint)[1] * 1023f } }
        fun off(size: Int) = at(size).let { a -> a.indices.sumOf { i -> abs((a[i] shr 10 and 1023) - exact[i]).toDouble() } }
        assertTrue("${off(EDIT_TABLE)} ${off(33)}", off(EDIT_TABLE) < off(33) * 0.7)
        assertArrayEquals(at(EDIT_TABLE), workedOnce(two(), e).data)
    }

    @Test fun aSmallerCopyShowsTheSame() {
        val large = two(2000, 1500)
        val e = all.copy(adjust = Adjust(highlights = -0.5f, shadows = 0.5f))
        val a = Worked(large).of(e).half()
        val b = Worked(large.half()).of(e)
        val off = b.data.indices.sumOf { abs((a.data[it] shr 10 and 1023) - (b.data[it] shr 10 and 1023)).toDouble() } / b.data.size * 255 / 1023
        println("masks in a smaller copy are off by $off levels")
        assertTrue("$off", off < 1.0)
    }

    private fun r(v: Float) = Math.round(v * 4095f) / 4095f

    /** A fixed line, as it will lie in saved photos. A copy must open the same with every later version. */
    @Test fun masksStayAsTheyWereWritten() {
        val s = Stroke(listOf(Spot(r(0.1f), r(0.2f)), Spot(r(0.7f), 1f)), 0.03f, 0.4f, 0.8f, 0.9f, erase = true, auto = true)
        val e = PhotoEdit(masks = listOf(
            Mask("Sky; a=b|ü", listOf(Piece(PieceKind.BRUSH, strokes = listOf(s, s.copy(auto = false))), Piece(PieceKind.COLOR, listOf(0.3f, 0.1f, 0.2f, 0.3f), join = Join.SUBTRACT, inverted = true)),
                Adjust(exposure = -0.5f, hue = 0.2f, sharpness = 0.3f, grading = Grading(all = Shade(200f, 0.3f))), shown = false, inverted = true, amount = 0.6f),
            Mask("Two", listOf(Piece(PieceKind.RADIAL, listOf(0.5f, 0.5f, 0.2f, 0.3f, 45f, 0.5f), join = Join.INTERSECT))),
        ))
        val line = "Xlab edit 1;mask.0=false|true|0.6|Sky%3B+a%3Db%7C%C3%BC;mask.0.piece.0=BRUSH|ADD|false||0.03,0.4,0.8,0.9,1,1:GaMzsz__/0.03,0.4,0.8,0.9,1,0:GaMzsz__;" +
            "mask.0.piece.1=COLOR|SUBTRACT|true|0.3,0.1,0.2,0.3|;mask.0.exposure=-0.5;mask.0.sharpness=0.3;mask.0.hue=0.2;mask.0.wheel.all=200.0,0.3,0.0;" +
            "mask.1=true|false|1.0|Two;mask.1.piece.0=RADIAL|INTERSECT|false|0.5,0.5,0.2,0.3,45.0,0.5|"
        assertEquals(line, e.toText())
        assertEquals(e, parsePhotoEdit(line))
    }

    @Test fun aBrokenLineLosesOnlyWhatIsBroken() {
        val rand = Random(1)
        val text = all.toText()
        repeat(400) {
            val at = rand.nextInt(12, text.length)
            // whatever a damaged file holds, it is read or refused, but never stops the editor
            parsePhotoEdit(text.substring(0, at) + "x;=|:,9e99"[rand.nextInt(10)] + text.substring(minOf(text.length, at + rand.nextInt(6))))?.let { Worked(two(40, 30)).of(it) }
        }
        val some = parsePhotoEdit("Xlab edit 1;mask.0=true|false|1.0|A;mask.0.piece.0=LINEAR|ADD|false|1,2|;mask.0.piece.1=LINEAR|ADD|false|0,0,1,1|;mask.1=yes")!!
        assertEquals(listOf(Mask("A", listOf(Piece(PieceKind.LINEAR, listOf(0f, 0f, 1f, 1f))))), some.masks)
    }

    @Test fun manyStrokesGetCoarserUntilTheyFit() {
        val rand = Random(3)
        fun e(n: Int) = PhotoEdit(masks = listOf(Mask("m", listOf(Piece(PieceKind.BRUSH, strokes = List(n) { val y = rand.nextFloat(); Stroke(List(100) { Spot(it / 100f, y) }, 0.05f) })), Adjust(exposure = 1f))))
        assertEquals(e(3).copy().toText().length, e(3).textWithin(60_000)!!.length)
        val much = e(200)
        assertTrue(much.toText().length > 60_000)
        val kept = parsePhotoEdit(much.textWithin(60_000)!!)!!
        assertEquals(200, kept.masks[0].pieces[0].strokes.size)
        // a line of dabs still is a line
        val at = cover(much.copy().masks[0].copy(pieces = listOf(Piece(PieceKind.BRUSH, strokes = much.masks[0].pieces[0].strokes.take(1)))))
        val then = cover(kept.masks[0].copy(pieces = listOf(Piece(PieceKind.BRUSH, strokes = kept.masks[0].pieces[0].strokes.take(1)))))
        for (x in 1..19) for (y in 1..19) assertEquals(at(x / 20f, y / 20f), then(x / 20f, y / 20f), 0.03f)
        assertNull(e(5_000).textWithin(60_000))
    }

    @Test fun theFirstPartHasNothingToTakeAwayFrom() {
        val radial = Piece(PieceKind.RADIAL, listOf(0.5f, 0.5f, 0.2f, 0.2f, 0f, 0.2f))
        for (join in Join.entries) assertEquals("$join", 1f, cover(of(radial.copy(join = join)))(0.5f, 0.5f), 0.01f)
    }

    @Test fun aChoiceFollowsWhatWasChosen() {
        val abc = listOf("a", "b", "c")
        assertEquals(1, abc.follow(1, abc))
        assertEquals("moved", 0, abc.follow(1, listOf("b", "a", "c")))
        assertEquals("changed itself", 1, abc.follow(1, listOf("a", "x", "c")))
        assertNull("gone", abc.follow(1, listOf("a", "c")))
        assertNull("another list", abc.follow(1, listOf("x", "y", "z")))
        assertNull(abc.follow(5, abc))
    }

    @Test fun hueTurnsColorsAndLeavesGrey() {
        fun paint(a: Adjust, vararg p: Float) = p.also { EditColor(PhotoEdit(adjust = a), Films(null, null)).paint(it) }
        val p = paint(Adjust(hue = 2 / 3f), 0.6f, 0.3f, 0.3f)
        assertTrue("${p.toList()}", p[1] > p[0] + 0.1f && p[1] > p[2] + 0.1f)
        // a color that turns stays as bright as it was
        fun light(c: FloatArray) = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2]
        for (hue in listOf(-0.7f, 0.3f, 2 / 3f, 1f)) assertEquals("$hue", light(paint(Adjust(), 0.6f, 0.4f, 0.35f)), light(paint(Adjust(hue = hue), 0.6f, 0.4f, 0.35f)), 0.005f)
        paint(Adjust(hue = 1f), 0.5f, 0.5f, 0.5f).forEach { assertEquals(0.5f, it, 0.01f) }
    }

    @Test fun aStepInAMaskHasAName() {
        fun name(m: List<Mask>) = all.stepTo(all.copy(masks = m))
        val (a, b) = all.masks
        assertEquals("Exposure", name(listOf(a.copy(adjust = a.adjust.copy(exposure = 0f)), b)))
        assertEquals("Amount", name(listOf(a, b.copy(amount = 0.5f))))
        assertEquals("Mask", name(listOf(a, b.copy(inverted = true))))
        assertEquals("Mask", name(listOf(a)))
        assertEquals("Mask", name(emptyList()))
    }

    /** The circle written down plainly, one pixel at a time. */
    private fun plainCircle(v: List<Float>, x: Float, y: Float, width: Int, height: Int): Float {
        val a = Math.toRadians(v[4].toDouble())
        val long = maxOf(width, height)
        val dx = (x - v[0] * width) / long
        val dy = (y - v[1] * height) / long
        val away = kotlin.math.hypot((dx * kotlin.math.cos(a) + dy * kotlin.math.sin(a)) / maxOf(v[2], 0.002f), (dy * kotlin.math.cos(a) - dx * kotlin.math.sin(a)) / maxOf(v[3], 0.002f))
        val t = ((away - 1 + v[5]) / maxOf(v[5], 0.02f)).coerceIn(0.0, 1.0)
        return (1 - t * t * (3 - 2 * t)).toFloat()
    }

    @Test fun aCircleIsTheSameWithTheShortWay() {
        val src = PackedImage(160, 120, IntArray(160 * 120))
        val out = FloatArray(160)
        val tmp = FloatArray(160)
        for (soft in listOf(0f, 0.01f, 0.3f, 1f)) for (turn in listOf(0f, 37f, -90f)) for ((wide, high) in listOf(0.3f to 0.15f, 0f to 0.2f, 2f to 1.5f)) for (x in listOf(0.5f, -0.1f)) {
            val v = listOf(x, 0.4f, wide, high, turn, soft)
            val weights = MaskWeights(Mask("", listOf(Piece(PieceKind.RADIAL, v)), Adjust(exposure = 1f)), src)
            for (y in 0 until 120) {
                weights.row(y, out, tmp)
                for (i in 0 until 160) assertEquals("$v at $i $y", plainCircle(v, i + 0.5f, y + 0.5f, 160, 120), out[i], 2e-4f)
            }
        }
    }

    @Test fun aGrowingStrokeDoesNotDrawThoseBeforeItAgain() {
        val src = PackedImage(200, 150, IntArray(200 * 150))
        fun stroke(y: Float, points: Int) = Stroke(List(points) { Spot(0.1f + 0.05f * it, y) }, 0.06f)
        val before = listOf(stroke(0.2f, 9), stroke(0.5f, 9).copy(erase = true), stroke(0.7f, 9))
        val covers = Covers()
        // opened with all of them there at once
        covers.of(before + stroke(0.4f, 2), src)
        covers.tidy()
        val first = covers.strokesDrawn
        for (n in 3..9) {
            val now = before + stroke(0.4f, n)
            org.junit.Assert.assertArrayEquals(drawn(now, src).v, covers.of(now, src).v, 0f)
            covers.tidy()
        }
        assertEquals("one for each step", 7, covers.strokesDrawn - first)
        // and the next one begins on top of it
        covers.of(before + stroke(0.4f, 9) + stroke(0.9f, 2), src)
        assertEquals(8, covers.strokesDrawn - first)
    }
}
