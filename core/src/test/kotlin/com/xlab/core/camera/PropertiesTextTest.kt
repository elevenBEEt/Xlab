package com.xlab.core.camera

import java.io.StringReader
import java.util.Properties
import org.junit.Assert.assertEquals
import org.junit.Test

class PropertiesTextTest {
    @Test fun writesValuesThatReadBack() {
        val p = Properties()
        p.load(StringReader(propertiesText(listOf("whiteLevel" to 1023, "gains" to floatArrayOf(2f, 1f, 1f, 1.5f), "note" to null))))
        assertEquals("1023", p.getProperty("whiteLevel"))
        assertEquals("2.0,1.0,1.0,1.5", p.getProperty("gains"))
        assertEquals("", p.getProperty("note"))
    }
}
