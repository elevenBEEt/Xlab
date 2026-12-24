package com.xlab.core.diag

import org.junit.Assert.assertEquals
import org.junit.Test

class LogTrimTest {
    @Test fun appendsALine() = assertEquals("a\nb\n", appendTrimmed("a\n", "b", 100))

    @Test fun dropsOldestWholeLinesWhenTooLong() =
        assertEquals("bbbb\ncccc\n", appendTrimmed("aaaa\nbbbb\n", "cccc", 12))

    @Test fun keepsTheEndOfAnOversizedLine() = assertEquals("6789\n", appendTrimmed("", "0123456789", 5))
}
