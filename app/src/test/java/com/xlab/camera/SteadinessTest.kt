package com.xlab.camera

import com.xlab.camera.camera.Shake
import com.xlab.camera.camera.stillness
import com.xlab.core.night.SmallPicture
import com.xlab.core.night.Stillness
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SteadinessTest {
    private fun picture(at: Int) = SmallPicture(64, 48, FloatArray(64 * 48) { if (it % 64 in at until at + 14 && it / 64 > 12) 0.6f else 0.2f })
    private var peeks = 0

    @Test fun aCalmHandIsKnownAfterTwoPictures() = runBlocking {
        assertTrue(stillness(600, { 0.01f }) { peeks++; picture(20) }.still)
        assertEquals(2, peeks)
    }

    @Test fun aHandThatCalmsDownIsWaitedFor() = runBlocking {
        assertTrue(stillness(2_000, { if (peeks < 4) 0.1f else 0.01f }) { peeks++; picture(20) }.still)
        assertEquals(4, peeks)
    }

    /** The last look alone does not tell a hand that never calms down from one that only shook from pressing the button. */
    @Test fun everyLookIsTold() = runBlocking {
        val looks = ArrayList<Stillness>()
        val last = stillness(2_000, { if (peeks < 4) 0.1f else 0.01f }, looks::add) { peeks++; picture(20) }
        assertEquals(listOf(0.1f, 0.1f, 0.01f), looks.map { it.shake })
        assertEquals(last, looks.last())
    }

    @Test fun someoneWhoMovesIsNotWaitedForForever() = runBlocking {
        val start = System.nanoTime()
        val s = stillness(300, { 0.01f }) { picture(5 + 6 * (peeks++ % 5)) }
        assertTrue("$s", !s.still && s.moved!! > 100f)
        assertTrue(System.nanoTime() - start < 1_500_000_000L)
    }

    @Test fun withoutPictureOrSensorNothingIsStill() = runBlocking {
        assertEquals(Stillness(null, null), stillness(300, { 0.01f }) { null })
        assertEquals(Stillness(null, null), stillness(200, { 0.01f }) { awaitCancellation() })
        assertTrue(!stillness(300, { null }) { picture(20) }.still)
    }

    @Test fun shakeForgetsThePressOfTheButton() {
        val s = Shake()
        assertNull(s.now())
        for (i in 0 until 5) s.add(i * 20_000_000L, 0.3f, 0f, 0.4f)
        assertEquals(0.5f, s.now()!!, 1e-3f)
        for (i in 5 until 11) s.add(i * 20_000_000L, 0.003f, 0.004f, 0f)
        assertEquals(0.005f, s.now()!!, 1e-4f)
    }
}
