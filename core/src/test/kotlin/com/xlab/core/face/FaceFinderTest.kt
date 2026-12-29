package com.xlab.core.face

import com.xlab.core.night.meta
import com.xlab.core.night.raw
import com.xlab.core.night.texture
import java.util.Random
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A drawn face: hair, skin, eyes, brows, nose and mouth as soft ovals. [skin] and [behind] are light, 0 to 1. Everything in units of its radius. */
fun drawnFace(x: Float, y: Float, skin: Float, behind: Float): Float {
    var v = behind
    fun oval(cx: Float, cy: Float, rx: Float, ry: Float, value: Float, soft: Float = 1f) {
        val d = (x - cx) * (x - cx) / (rx * rx) + (y - cy) * (y - cy) / (ry * ry)
        v += (value - v) * ((1f + soft - d) / soft).coerceIn(0f, 1f)
    }
    oval(0f, -0.15f, 1f, 1.3f, skin * 0.06f, 0.25f)
    oval(0f, 0f, 0.85f, 1.15f, skin, 0.25f)
    for (s in listOf(-1f, 1f)) {
        oval(0.38f * s, -0.32f, 0.24f, 0.06f, skin * 0.12f)
        oval(0.36f * s, -0.15f, 0.2f, 0.1f, skin * 0.15f)
        oval(0.45f * s, 0.2f, 0.25f, 0.2f, skin * 1.2f)
    }
    oval(0f, 0.05f, 0.1f, 0.3f, skin * 1.4f)
    oval(0f, 0.32f, 0.17f, 0.05f, skin * 0.3f)
    oval(0f, 0.6f, 0.32f, 0.08f, skin * 0.25f)
    return v
}

class FaceFinderTest {
    /** The upright place (x, y) of a sensor pixel when the picture has to be turned right by [quarter] quarters. */
    private fun upright(x: Int, y: Int, w: Int, h: Int, quarter: Int) = when (quarter) { 0 -> x to y; 1 -> h - 1 - y to x; 2 -> w - 1 - x to h - 1 - y; else -> y to w - 1 - x }

    @Test fun findsAFaceHoweverThePhoneIsHeld() {
        val w = 800
        val h = 600
        for (quarter in 0..3) for ((skin, behind) in listOf(0.2f to 0.5f, 0.012f to 0.9f, 0.5f to 0.03f)) {
            val center = if (quarter % 2 == 0) 300f to 330f else 260f to 420f
            val frame = raw(w, h, 5) { x, y -> upright(x, y, w, h, quarter).let { (a, b) -> drawnFace((a - center.first) / 110f, (b - center.second) / 110f, skin, behind) } }
            val area = FaceFinder.skinIn(frame, meta(), 90 * quarter)
            assertTrue("turned $quarter, skin $skin before $behind: nothing found", area != null)
            val (a, b) = upright(((area!!.left + area.right) / 2 * w).toInt(), ((area.top + area.bottom) / 2 * h).toInt(), w, h, quarter)
            assertEquals("turned $quarter across", center.first, a.toFloat(), 25f)
            assertEquals("turned $quarter down", center.second, b.toFloat(), 45f)
            assertTrue("$area", (area.right - area.left) * w in 80f..170f && (area.bottom - area.top) * h in 80f..170f)
        }
    }

    /** The search goes through sizes in steps, and each has to be found with votes to spare. Heads of 40 to 55 points got half of them. */
    @Test fun findsFacesOfEverySizeWithVotesToSpare() {
        for (r in 18..44 step 2) for (move in 0..3) {
            val light = IntArray(200 * 150) { i -> (1023 * drawnFace((i % 200 - 100.5f - move) / r, (i / 200 - 74.5f - move / 2) / r, 0.2f, 0.5f)).toInt() }
            val votes = FaceFinder.find(light, 200, 150, 24).firstOrNull()?.votes ?: 0
            assertTrue("a radius of $r, moved by $move: $votes votes", votes >= 14) // was 0 to 14 up to a radius of 22
        }
    }

    /** Hair down to the brows, a tilted head or light from one side leave a close face with 3 to 6 votes, where 7 are needed. */
    @Test fun findsACloseFaceUnderHairOrTilted() {
        for ((fringe, side, tilt) in listOf(Triple(0.3f, 0.6f, 0.2f), Triple(0.4f, 0f, 0f), Triple(0.4f, 0.3f, 0.12f), Triple(0.1f, 1f, 0.2f))) {
            val light = IntArray(200 * 250) { i ->
                val a = (i % 200 - 100.5f) / 45
                val b = (i / 200 - 124.5f) / 45
                val x = a + tilt * b
                val y = b - tilt * a
                val v = if (y < fringe - 0.5f && x * x + y * y / 1.6f < 1f) 0.02f else drawnFace(x, y, 0.2f, 0.5f)
                (1023 * (v * (1f + side * x)).coerceIn(0f, 1f)).toInt()
            }
            val face = FaceFinder.find(light, 200, 250, 30).firstOrNull()
            assertTrue("hair $fringe, side $side, tilt $tilt: nothing found", face != null)
            assertEquals("across", 100f, face!!.x + face.size / 2f, 12f)
            assertEquals("down", 125f, face.y + face.size / 2f, 15f)
        }
    }

    @Test fun seesNoFaceWhereThereIsNone() {
        val t = texture(800, 600)
        assertNull(FaceFinder.skinIn(raw(800, 600, 6) { x, y -> 0.02f + 0.5f * t.data[y * 800 + x] }, meta(), 0))
        assertNull(FaceFinder.skinIn(raw(800, 600, 7) { _, _ -> 0.02f }, meta(), 90))
        assertNull(FaceFinder.skinIn(raw(800, 600, 8) { x, y -> if ((x / 50 + y / 50) % 2 == 0) 0.6f else 0.05f }, meta(), 0))
    }

    /** Soft blobs of any size and brightness look a little like a face here and there, once or up to five times over. */
    @Test fun aChanceLikenessIsNoFace() {
        // 39 and the first four after 43 need the second look, the last three also its mirror
        for (seed in (36L..43L) + listOf(105L, 111L, 170L, 241L) + listOf(1180L, 2458L, 3710L)) {
            val random = Random(seed)
            val blobs = List(60) { floatArrayOf(random.nextFloat() * 800, random.nextFloat() * 600, 8f + random.nextFloat() * 40, 8f + random.nextFloat() * 40, random.nextFloat() * 0.6f) }
            val frame = raw(800, 600, seed) { x, y ->
                blobs.fold(0.3f) { v, (cx, cy, rx, ry, light) -> v + (light - v) * (1.5f - ((x - cx) / rx).pow(2) - ((y - cy) / ry).pow(2)).coerceIn(0f, 1f) }
            }
            assertNull("picture $seed", FaceFinder.skinIn(frame, meta(), 0))
        }
    }
}
