package com.xlab.core.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HeatTestTest {
    @Test fun everyRoundIsTimedAndTellsHowWarmThePhoneWas() {
        var asked = 0
        val heard = mutableListOf<HeatRound>()
        val rounds = heatTest(3, { "warm ${++asked}" }, { heard += it }, width = 160, height = 120, frames = 2)
        assertEquals(listOf(1, 2, 3), rounds.map { it.round })
        assertEquals(rounds, heard)
        assertEquals(listOf("warm 1", "warm 2", "warm 3"), rounds.map { it.phone })
        assertTrue(rounds.all { it.mergeMs >= 0 && it.developMs >= 0 && it.jpegMs >= 0 && it.jpegBytes > 1000 })
        assertEquals(rounds[0].mergeMs + rounds[0].developMs + rounds[0].jpegMs, rounds[0].totalMs)
    }

    @Test fun theSameWorkMakesTheSamePictureEveryRound() {
        val rounds = heatTest(2, { "" }, {}, width = 160, height = 120, frames = 2)
        assertEquals(rounds[0].jpegBytes, rounds[1].jpegBytes)
    }

    @Test fun theReportComparesTheLastRoundsWithTheFirst() {
        fun r(n: Int, ms: Long) = HeatRound(n, ms, 0, 0, 1000, "phone $n")
        val report = heatReport(listOf(r(1, 1000), r(2, 1000), r(3, 1000), r(4, 1500), r(5, 1500), r(6, 1500)))
        assertTrue(report, report.startsWith("Heat test, 6 photos: the first 3 took 1000 ms each, the last 3 took 1500 ms each, 50 % slower."))
        assertTrue(report, report.contains("4: 1500 ms (merge 1500, develop 0, JPEG 0), phone 4"))
        val steady = heatReport(listOf(r(1, 1000), r(2, 990)))
        assertTrue(steady, steady.startsWith("Heat test, 2 photos: the first 1 took 1000 ms each, the last 1 took 990 ms each, 1 % faster."))
    }
}
