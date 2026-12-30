package com.xlab.core

import java.io.File
import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A new native function on one side without a line in [NativePairs] has to fail here.
 * The picture tests still compare Kotlin and C++; this only keeps the list complete.
 */
class NativePairsTest {
    @Test fun everyNativeImageJniEntryIsInNativePairs() {
        val fromClass = NativeImage::class.java.declaredMethods
            .filter { Modifier.isNative(it.modifiers) }
            .map { it.name }
            .toSet()
        assertEquals(
            "NativeImage JNI methods and NativePairs drifted. Add the new entry to NativePairs, or drop a stale one.",
            fromClass,
            NativePairs.nativeMethods,
        )
        assertEquals(
            "Image-processing JNI methods must be lockstep pairs, not helpers.",
            fromClass - NativePairs.helpers.map { it.native }.toSet(),
            NativePairs.imageNativeMethods,
        )
    }

    @Test fun everyXlabJniExportIsInNativePairs() {
        val cpp = source("src/main/cpp").listFiles()!!.sorted().joinToString("\n") { it.readText() }
        val fromCpp = Regex("""Java_com_xlab_core_NativeImage_(\w+)""")
            .findAll(cpp)
            .map { it.groupValues[1] }
            .toSet()
        assertEquals(
            "The JNI exports in C++ and NativePairs drifted. Add the new export to NativePairs, or drop a stale one.",
            fromCpp,
            NativePairs.nativeMethods,
        )
        val expectedJni = NativePairs.nativeMethods.map { "Java_com_xlab_core_NativeImage_$it" }.toSet()
        assertEquals(expectedJni, NativePairs.jniNames)
        for (name in NativePairs.jniNames) {
            assertTrue("$name is listed in NativePairs but missing from the C++", name in cpp)
        }
    }

    @Test fun nativeImageSourceDeclaresTheSameExternalFunctions() {
        val source = source("src/main/kotlin/com/xlab/core/NativeImage.kt").readText()
        val fromSource = Regex("""external fun (\w+)""")
            .findAll(source)
            .map { it.groupValues[1] }
            .toSet()
        assertEquals(fromSource, NativePairs.nativeMethods)
    }

    @Test fun everyPairNamesItsTwinToleranceAndCriticalNumbers() {
        assertTrue(NativePairs.pairs.isNotEmpty())
        val names = NativePairs.pairs.map { it.name }
        assertEquals("pair names must be unique", names.toSet().size, names.size)
        val natives = NativePairs.pairs.flatMap { it.native } + NativePairs.helpers.map { it.native }
        assertEquals("a JNI method is listed twice", natives.toSet().size, natives.size)
        for (pair in NativePairs.pairs) {
            assertTrue("${pair.name} kotlin", pair.kotlin.isNotBlank())
            assertTrue("${pair.name} cpp", pair.cpp.isNotBlank())
            assertTrue("${pair.name} tolerance", pair.tolerance.isNotBlank())
            assertTrue("${pair.name} critical", pair.critical.isNotEmpty() && pair.critical.all { it.isNotBlank() })
            assertTrue("${pair.name} native", pair.native.isNotEmpty())
            assertEquals("${pair.name} jni count", pair.native.size, pair.jni.size)
            pair.native.zip(pair.jni).forEach { (method, jni) ->
                assertEquals("Java_com_xlab_core_NativeImage_$method", jni)
            }
            for (file in pair.kotlinFiles) {
                assertTrue("${pair.name} missing $file", source("src/main/kotlin/com/xlab/core/$file").isFile)
            }
        }
        for (helper in NativePairs.helpers) {
            assertEquals("Java_com_xlab_core_NativeImage_${helper.native}", helper.jni)
            assertTrue(helper.notes.isNotBlank())
        }
        assertEquals(
            setOf("merge", "develop", "light", "render", "slant", "warp", "detail", "localLight", "yuv"),
            NativePairs.pairs.map { it.name }.toSet(),
        )
    }

    private fun source(relative: String): File {
        val start = File(System.getProperty("user.dir") ?: ".")
        val candidates = generateSequence(start) { it.parentFile }.take(6).flatMap { dir ->
            sequenceOf(dir.resolve(relative), dir.resolve("core").resolve(relative))
        }
        return candidates.firstOrNull { it.exists() }
            ?: error("cannot find $relative from ${start.absolutePath}")
    }
}
