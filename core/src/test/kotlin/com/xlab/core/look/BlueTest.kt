package com.xlab.core.look

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** Neutral shows blue as light as it is. It used to take so much light out that a pale blue room looked deep blue and folds in blue cloth ran together. */
class BlueTest {
    private val look = parseLook("neutral", File("../app/src/main/assets/looks/neutral.properties").readText())

    /** The colors in the photo, and what they would be if the look had no rule for any color, only its contrast. */
    private fun shown(color: Int) = listOf(look, look.copy(hues = emptyMap())).map { l ->
        FloatArray(3) { (color shr 16 - 8 * it and 255) / 255f }.also { bakeLook(l, Correction(), null).sample(it[0], it[1], it[2], it) }.map { it * 255 }
    }

    private fun light(c: List<Float>) = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2]

    // a blue room, a sky, a deep sky, cloth, cloth in the shade, something blue-green
    private val blues = listOf(0x6a99c9, 0x6b9ee0, 0x4073cc, 0x1a4096, 0x1e2846, 0x1a8080)

    @Test fun blueStaysAsLightAsItIs() {
        for (blue in blues) {
            val (now, plain) = shown(blue)
            assertTrue("%06x: $now, without rules $plain".format(blue), light(now) in 0.92f * light(plain)..1.08f * light(plain))
        }
    }

    @Test fun blueGetsOnlyALittleStronger() {
        for (blue in blues) {
            val (now, plain) = shown(blue)
            val more = (now.max() - now.min()) / (plain.max() - plain.min())
            assertTrue("%06x: $now, without rules $plain".format(blue), more in 1f..1.15f && now.min() > 0.3f * plain.min())
        }
    }

    @Test fun aBlueSkyDoesNotTurnPurple() {
        // green sits further above red than it did
        fun green(c: List<Float>) = (c[1] - c[0]) / (c[2] - c[0])
        for (sky in listOf(0x6a99c9, 0x6b9ee0, 0x4073cc)) {
            val (now, plain) = shown(sky)
            assertTrue("%06x: $now, without rules $plain".format(sky), green(now) > green(plain) + 0.03f)
        }
    }
}
