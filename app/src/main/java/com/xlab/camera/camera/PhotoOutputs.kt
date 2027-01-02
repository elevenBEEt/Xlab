package com.xlab.camera.camera

import android.app.ActivityManager
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.util.Size
import android.view.Surface
import com.xlab.camera.Diagnostics
import com.xlab.core.camera.Streams
import com.xlab.core.camera.rawRoom
import com.xlab.core.camera.streamsToTry
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.argbToPacked
import com.xlab.core.render.yuvToPacked
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

private const val PHOTOS_AT_ONCE = 5

/** All the memory this phone has, in bytes. */
fun Context.allMemory(): Long =
    ActivityManager.MemoryInfo().also { getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem

/** Asks for one after the other until one is accepted. When none is, the first answer counts, as it is about what was wanted most. */
suspend fun <S, T> firstAccepted(all: List<S>, ask: suspend (S) -> T): T {
    var first: Exception? = null
    for (one in all) try {
        return ask(one)
    } catch (e: Exception) {
        if (!e.isRefusal()) throw e
        Diagnostics.log("The camera refused $one", e)
        first = first ?: e
    }
    throw first ?: IllegalStateException("The camera gives no pictures that Xlab can read")
}

/** One that does not answer in time counts too. Being cancelled is also an illegal state to Java, but nobody waits any more then. */
private fun Exception.isRefusal() = when (this) {
    is TimeoutCancellationException -> true
    is CancellationException -> false
    else -> this is CameraAccessException || this is IllegalArgumentException || this is IllegalStateException
}

/** The readers that stay open beside the live picture, as many as the camera accepts. [listen] gets each new reader. */
class PhotoOutputs(private val memory: Long, private val listen: (SharedReader, raw: Boolean) -> Unit) {
    /** The phone's own picture, as YUV or else as JPEG. */
    var photo: SharedReader? = null
        private set
    var raw: SharedReader? = null
        private set
    private var accepted: Streams? = null

    /** Calls [configure] with the surfaces beside the live picture, until the camera takes them. What it refused is not asked for again. */
    suspend fun <T> start(lens: LensFacts, configure: suspend (List<Surface>) -> T): T {
        val yuvSize = lens.photoSize(ImageFormat.YUV_420_888)
        val jpegSize = lens.photoSize(ImageFormat.JPEG)
        val rawSize = lens.photoSize(ImageFormat.RAW_SENSOR)
        val room = if (rawSize == null || lens.characteristics.get(CameraCharacteristics.REQUEST_MAX_NUM_OUTPUT_RAW) == 0) 0
        else rawRoom(rawSize.width.toLong() * rawSize.height, memory)
        val best = accepted ?: Streams.entries.first()
        val order = streamsToTry(yuvSize != null, jpegSize != null, room > 0).filter { it >= best }
        return firstAccepted(order) { streams ->
            val photo =
                if (streams == Streams.JPEG) photoReader(jpegSize, ImageFormat.JPEG) else photoReader(yuvSize, ImageFormat.YUV_420_888)
            val raw = if (streams == Streams.YUV_AND_RAW) rawReader(rawSize, room) else null
            if (raw == null) retireRaw()
            configure(listOfNotNull(photo.surface, raw?.surface)).also {
                accepted = streams
                Diagnostics.log("The camera gives $streams, with room for ${raw?.room ?: 0} sensor frames")
            }
        }
    }

    private fun photoReader(size: Size?, format: Int): SharedReader {
        photo?.let { if (it.format == format) return it else it.retire() }
        return SharedReader(checkNotNull(size), format, PHOTOS_AT_ONCE).also { photo = it; listen(it, false) }
    }

    private fun rawReader(size: Size?, room: Int): SharedReader =
        raw ?: SharedReader(checkNotNull(size), ImageFormat.RAW_SENSOR, room).also { raw = it; listen(it, true) }

    private fun retireRaw() {
        raw?.retire()
        raw = null
    }

    fun retire() {
        photo?.retire()
        photo = null
        retireRaw()
        accepted = null
    }
}

/** Takes the phone's own picture out of camera memory and closes it there. What it returns makes its colors, which takes longer. */
fun HeldImage.copiedPhoto(): () -> PackedImage {
    if (image.format != ImageFormat.JPEG) {
        val c = copiedYuv()
        return { yuvToPacked(c.width, c.height, c.y, c.yStride, c.u, c.v, c.uvStride, c.uvStep) }
    }
    val bytes = use { held -> held.image.planes[0].buffer.let { b -> ByteArray(b.remaining()).also(b::get) } }
    return { jpegToPacked(bytes) }
}

/** As the sensor sees it, like every other picture here: how the phone was held is added when the photo is saved. */
fun jpegToPacked(bytes: ByteArray): PackedImage {
    val bitmap = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)) { "The camera's JPEG could not be read" }
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    return argbToPacked(bitmap.width, bitmap.height, pixels).also { bitmap.recycle() }
}
