package com.xlab.camera

import com.xlab.camera.camera.FocusNews
import com.xlab.camera.camera.Found
import com.xlab.camera.camera.Sharpness
import com.xlab.camera.camera.TapFocus
import com.xlab.camera.camera.focusOnce
import com.xlab.camera.camera.hits
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A tap and the photos around it, with a pretend lens. */
class TapFocusTest {
    private val tap = TapFocus()

    /** Looks once for the tapped place. The lens stops at [stops], one after the other, and [during] happens while it moves. */
    private fun look(vararg stops: Float, during: () -> Unit = {}): Found {
        var i = 0
        return runBlocking { focusOnce(tap.stoodAt, { tap.photoWaits }) { during(); Sharpness(false, stops[i++]) } }.also(tap::came)
    }

    @Test fun aTapCutOffByAPhotoIsFinishedOnceAfterIt() {
        tap.tapped(1.7f)
        assertEquals(Found.CUT_OFF, look(3.8f) { tap.photoStarts() })
        assertFalse("not while the photo is taken", tap.takeUnfinished())
        tap.photoEnds()
        assertTrue(tap.takeUnfinished())
        assertFalse("only once", tap.takeUnfinished())
        assertEquals(Found.SHARP, look(3.8f, 3.7f))
        assertFalse(tap.takeUnfinished())
    }

    /** One photo right after the other, so that the second cuts off the new try as well. */
    @Test fun aSecondPhotoPutsItOffOnceMore() {
        tap.tapped(1.7f)
        look(3.8f) { tap.photoStarts() }
        tap.photoEnds()
        assertTrue(tap.takeUnfinished())
        assertEquals(Found.CUT_OFF, look(3.8f) { tap.photoStarts() })
        tap.photoEnds()
        assertTrue(tap.takeUnfinished())
    }

    @Test fun aSecondPhotoThatIsAlreadyWaitingIsNotDisturbed() {
        tap.tapped(1.7f)
        look(3.8f) { tap.photoStarts() }
        tap.photoEnds()
        tap.photoStarts()
        assertFalse(tap.takeUnfinished())
        tap.photoEnds()
        assertTrue(tap.takeUnfinished())
    }

    @Test fun aNewTapMakesTheOldOneForgotten() {
        tap.tapped(1.7f)
        look(3.8f) { tap.photoStarts() }
        tap.tapped(0.5f)
        assertFalse(tap.takeUnfinished())
        assertEquals("the lens may move again", Found.SHARP, look(3.8f, 3.7f))
    }

    /** It was measured for, and then there was no room for its frames. */
    @Test fun aPhotoThatIsNeverTakenDoesNotHoldTheLens() {
        tap.tapped(1.7f)
        tap.photoStarts()
        tap.photoEnds()
        assertEquals(Found.SHARP, look(3.8f, 3.7f))
    }

    @Test fun theLensOnlyStaysOnAFaceItReallyHit() {
        assertTrue(hits(Sharpness(false, 2.1f), near = 2f))
        assertFalse("far behind it", hits(Sharpness(false, 0.1f), near = 2f))
        assertFalse("the camera says it failed", hits(Sharpness(true, 2.1f), near = 2f))
        assertFalse("no answer", hits(null, near = 2f))
    }

    @Test fun picturesOnTheirWayDoNotCountAsNews() {
        val news = FocusNews()
        assertTrue("nothing was ordered yet", news.isNew(0, null))
        // the 100th picture is numbered 340, and the order goes out with number 344
        news.ordered(100)
        assertFalse("the camera has not answered", news.isNew(103, 343))
        news.carried(344)
        for (n in 341L..346L) assertFalse("$n", news.isNew(n - 240, n))
        assertTrue(news.isNew(107, 347))
        news.ordered(200)
        assertFalse("what was known no longer counts", news.isNew(201, 440))
        assertFalse(news.isNew(214, null))
        assertTrue("no answer at all", news.isNew(215, null))
    }
}
