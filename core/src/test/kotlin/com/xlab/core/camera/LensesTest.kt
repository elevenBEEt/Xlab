package com.xlab.core.camera

import com.xlab.core.camera.LensKind.MAIN
import com.xlab.core.camera.LensKind.OTHER
import com.xlab.core.camera.LensKind.TELEPHOTO
import com.xlab.core.camera.LensKind.ULTRA_WIDE
import com.xlab.core.camera.Side.BACK
import com.xlab.core.camera.Side.EXTERNAL
import com.xlab.core.camera.Side.FRONT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LensesTest {
    private fun camera(id: String, side: Side, mm: Float?, vararg parts: CameraFacts) = CameraFacts(id, side, mm, parts.toList())

    private fun told(vararg all: CameraFacts) = lensesOf(all.toList()).map { Triple(it.id, it.side, it.kind) }

    @Test fun aLensIsNamedByHowMuchItShowsBesideTheFirstOfItsSide() = assertEquals(
        listOf(
            Triple("0", BACK, MAIN), Triple("1", FRONT, MAIN), Triple("2", BACK, ULTRA_WIDE),
            Triple("3", BACK, TELEPHOTO), Triple("4", BACK, OTHER), Triple("5", FRONT, ULTRA_WIDE),
        ),
        told(
            camera("0", BACK, 24f), camera("1", FRONT, 26f), camera("2", BACK, 15f),
            camera("3", BACK, 50f), camera("4", BACK, 26f), camera("5", FRONT, 17f),
        ),
    )

    @Test fun theLimitsBelongToTheNarrowAndTheWide() = assertEquals(
        listOf(MAIN, ULTRA_WIDE, OTHER, OTHER, TELEPHOTO),
        lensesOf(listOf(20f, 15f, 15.2f, 29.8f, 30f).mapIndexed { i, mm -> camera("$i", BACK, mm) }).map { it.kind },
    )

    @Test fun aLensThatDoesNotTellItsLengthIsNotGuessed() {
        assertEquals(listOf(MAIN, OTHER), lensesOf(listOf(camera("0", BACK, 24f), camera("2", BACK, null))).map { it.kind })
        assertEquals(listOf(MAIN, OTHER), lensesOf(listOf(camera("0", BACK, null), camera("2", BACK, 15f))).map { it.kind })
    }

    @Test fun theLensesBehindOneCameraAreNamedToo() {
        val all = lensesOf(listOf(camera("0", BACK, 24f, camera("20", BACK, 24f), camera("21", BACK, 14f), camera("22", BACK, 72f))))
        assertEquals(listOf("0"), all.map { it.id })
        assertEquals(listOf("20" to MAIN, "21" to ULTRA_WIDE, "22" to TELEPHOTO), all[0].parts.map { it.id to it.kind })
    }

    @Test fun aPluggedInCameraIsNotCountedToTheBack() = assertEquals(
        listOf(Triple("0", BACK, MAIN), Triple("9", EXTERNAL, MAIN)), told(camera("0", BACK, 24f), camera("9", EXTERNAL, 60f)),
    )

    @Test fun theLengthIsComparedWithFilm() {
        // a full frame sensor is film
        assertEquals(50f, checkNotNull(filmLength(50f, 36f, 24f)), 0.01f)
        assertEquals(24.4f, checkNotNull(filmLength(5.64f, 8f, 6f)), 0.05f)
        for ((focal, wide) in listOf(0f to 8f, Float.NaN to 8f, 5f to 0f, 5f to Float.NaN)) assertNull(filmLength(focal, wide, wide))
    }
}
