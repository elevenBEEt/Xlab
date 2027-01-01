package com.xlab.core.edit

import com.xlab.core.look.Look
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.Frame
import com.xlab.core.render.half
import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkedTest {
    /** Dark on the left, bright on the right, with some grain. */
    private fun two(w: Int = 400, h: Int = 300) = Random(6).let { r ->
        PackedImage(w, h, IntArray(w * h) { i -> ((if (i % w < w / 2) 0.2f else 0.8f) + 0.05f * r.nextFloat()).let { PackedImage.pack(it, it * 0.9f, it * 0.8f) } })
    }

    private val light = Adjust(highlights = -0.5f, shadows = 0.5f)
    private val sharp = Adjust(sharpness = 0.7f, clarity = 0.4f)
    private val both = light.copy(sharpness = 0.7f, clarity = 0.4f)

    /** What is seen, seen close up and saved are three ways through the same steps. */
    @Test fun whatIsSavedIsWhatWasSeen() {
        for (a in listOf(Adjust(), light, sharp, both, both.copy(noise = 0.6f, colorNoise = 0.8f, haze = 0.5f, texture = -0.4f))) {
            val e = PhotoEdit(adjust = a)
            val seen = Worked(two()).of(e).data
            assertArrayEquals("$a", seen, Worked(two(), lean = true).of(e).data)
            assertArrayEquals("$a", seen, workedOnce(two(), e).data)
            // the light comes before the detail
            assertArrayEquals("$a", if (a.detail.nothing) locallyLit(two(), a).data else detailed(locallyLit(two(), a), a.detail).data, seen)
        }
    }

    @Test fun nothingOldIsKeptWhenASliderMoves() {
        val steps = listOf(light, both, both.copy(shadows = 0.2f), both.copy(exposure = 1f), sharp, both, both.copy(sharpness = 0.1f), light, Adjust(), sharp, light.copy(shadows = 0.1f), both,
            both.copy(haze = 0.6f), both.copy(shadows = -0.4f, haze = 0.6f), sharp.copy(haze = 0.6f), both.copy(haze = 0.3f))
        for (lean in listOf(false, true)) {
            val picture = two()
            val kept = Worked(picture, lean)
            for (a in steps) assertArrayEquals("$lean $a", Worked(two()).of(PhotoEdit(adjust = a)).data, kept.of(PhotoEdit(adjust = a)).data)
            assertArrayEquals("the photo itself stays", two().data, picture.data)
            // what belongs to the table or to the grain asks for nothing new
            assertSame(kept.of(PhotoEdit(adjust = both)), kept.of(PhotoEdit(film = "gold", adjust = both.copy(contrast = 0.5f, vignette = -0.5f, grain = 0.5f))))
        }
    }

    @Test fun aSmallerCopyShowsTheSame() {
        val large = two(2000, 1500)
        val e = PhotoEdit(adjust = light.copy(clarity = 0.6f, haze = 0.4f))
        val a = Worked(large).of(e).half()
        val b = Worked(large.half()).of(e)
        val off = b.data.indices.sumOf { abs((a.data[it] shr 10 and 1023) - (b.data[it] shr 10 and 1023)).toDouble() } / b.data.size * 255 / 1023
        println("light and clarity in a smaller copy are off by $off levels")
        assertTrue("$off", off < 1.0)
    }

    @Test fun grainComesOnTopOfTheFilmsOwn() {
        val film = Look("x", "X", grain = 0.2f, grainSize = 1.4f)
        assertEquals(film, PhotoEdit().finish(film))
        val e = PhotoEdit(adjust = Adjust(grain = 0.5f, grainSize = 1f, grainRough = 0.8f))
        assertEquals(0.5f, e.finish(film).grain, 1e-5f)
        assertEquals(3f, e.finish(film).grainSize, 1e-5f)
        assertEquals(0.8f, e.finish(null).grainRough, 0f)
        assertEquals(0.3f, e.finish(null).grain, 1e-5f)
    }

    /** Fixed lines, as they will lie in saved photos. A copy must open the same with every later version. */
    @Test fun detailAndEffectsStayAsTheyWereWritten() {
        val detail = "Xlab edit 1;exposure=0.5;sharpness=0.4;sharpRadius=2.0;sharpDetail=0.6;sharpMasking=0.3;noise=0.2;noiseDetail=0.1;noiseContrast=0.7;colorNoise=0.8;colorNoiseDetail=0.9;colorNoiseSmooth=0.15"
        val effects = "Xlab edit 1;texture=-0.4;clarity=0.3;haze=-0.2;vignette=-0.5;vignetteMiddle=0.2;vignetteFeather=0.9;vignetteRound=-0.3;vignetteLights=0.7;grain=0.4;grainSize=0.8;grainRough=0.1"
        val a = Adjust(exposure = 0.5f, sharpness = 0.4f, sharpRadius = 2f, sharpDetail = 0.6f, sharpMasking = 0.3f, noise = 0.2f, noiseDetail = 0.1f, noiseContrast = 0.7f, colorNoise = 0.8f, colorNoiseDetail = 0.9f, colorNoiseSmooth = 0.15f)
        val b = Adjust(texture = -0.4f, clarity = 0.3f, haze = -0.2f, vignette = -0.5f, vignetteMiddle = 0.2f, vignetteFeather = 0.9f, vignetteRound = -0.3f, vignetteLights = 0.7f, grain = 0.4f, grainSize = 0.8f, grainRough = 0.1f)
        for ((line, adjust) in listOf(detail to a, effects to b)) {
            assertEquals(PhotoEdit(adjust = adjust), parsePhotoEdit(line))
            assertEquals(line, PhotoEdit(adjust = adjust).toText())
        }
        assertEquals("Xlab edit 1", PhotoEdit().toText())
        // out of reach or no number at all
        assertEquals(PhotoEdit(adjust = Adjust(sharpRadius = 3f)), parsePhotoEdit("Xlab edit 1;sharpRadius=99;sharpness=;noiseDetail=NaN"))
    }

    @Test fun perspectiveStaysAsItWasWritten() {
        val line = "Xlab edit 1;quarter=1;angle=2.0;shape=full;zoom=1.2;x=0.4;y=0.6;vertical=0.1;horizontal=-0.2;distortion=0.3;aspect=-0.4;scale=1.2;shiftX=0.05;shiftY=-0.06;fill=false"
        val e = PhotoEdit(cut = com.xlab.core.render.Edit(1, 2f, "full", 1.2f, 0.4f, 0.6f, 0.1f, -0.2f, 0.3f, -0.4f, 1.2f, 0.05f, -0.06f, false))
        assertEquals(e, parsePhotoEdit(line))
        assertEquals(line, e.toText())
        assertEquals(PhotoEdit(cut = com.xlab.core.render.Edit(shape = "5:4")), parsePhotoEdit("Xlab edit 1;shape=5:4;scale=x"))
        assertEquals("a shape nobody knows", PhotoEdit(), parsePhotoEdit("Xlab edit 1;shape=9:1"))
    }

    @Test fun aVignetteFollowsTheFrameAndSparesItsMiddle() {
        val grey = PackedImage(400, 300, IntArray(120_000) { PackedImage.pack(0.5f, 0.5f, 0.5f) })
        val frame = Frame(100, 50, 200, 200)
        val a = Adjust(vignette = -1f)
        val p = vignetted(grey, frame, a)
        fun PackedImage.at(x: Int, y: Int) = (this[y * 400 + x] and 1023) / 1023f
        assertEquals(0.5f, p.at(200, 150), 0.002f)
        assertTrue(p.at(101, 51) < 0.3f)
        // outside of what is kept nothing happens, and it is the same on every side
        assertEquals(grey[0], p[0])
        assertEquals(p.at(101, 51), p.at(298, 248), 0.002f)
        assertTrue(vignetted(grey, frame, a.copy(vignette = 1f)).at(101, 51) in 0.6f..0.99f)
        assertTrue(vignetted(grey, frame, a.copy(vignetteMiddle = 1f)).at(130, 80) > vignetted(grey, frame, a.copy(vignetteMiddle = 0f)).at(130, 80) + 0.05f)
        assertTrue(vignetted(grey, frame, a.copy(vignetteLights = 1f)).at(101, 51) > p.at(101, 51))
        val wide = Frame(0, 0, 400, 100)
        assertTrue(vignetted(grey, wide, a.copy(vignetteRound = 1f)).at(200, 1) > vignetted(grey, wide, a).at(200, 1) + 0.05f)
        assertEquals("a smaller copy", p.at(110, 60), PackedImage(200, 150, IntArray(30_000) { grey[0] }).let { vignetted(it, Frame(50, 25, 100, 100), a)[30 * 200 + 55] and 1023 } / 1023f, 0.02f)
    }
}
