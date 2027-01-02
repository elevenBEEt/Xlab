package com.xlab.camera.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import com.xlab.camera.Diagnostics
import com.xlab.core.camera.CameraFacts
import com.xlab.core.camera.Lens
import com.xlab.core.camera.Side
import com.xlab.core.camera.filmLength
import com.xlab.core.camera.lensesOf

/** The cameras this phone has, by what it tells of them. Nothing is known by a name such as "0". */
class CameraDeviceCatalog(private val manager: CameraManager) {
    /** What Xlab starts with: the first camera at the back, else the front. Mostly only one camera is asked, so the start stays quick. */
    val usual: LensFacts by lazy {
        val all = manager.cameraIdList.asSequence().mapNotNull(::read)
        checkNotNull(all.firstOrNull { it.side == Side.BACK } ?: all.minByOrNull { it.side }) { "This phone shows no camera" }
    }

    /** Every camera that takes pictures. Asks each of them, so it is not for the start. */
    fun lenses(): List<Lens> = lensesOf(manager.cameraIdList.mapNotNull(::read).map(::factsOf))

    /** The camera called [id], or null when it is not there or takes no pictures. */
    fun find(id: String): LensFacts? = if (id == usual.id) usual else read(id)

    private fun factsOf(lens: LensFacts): CameraFacts {
        val parts = lens.characteristics.partIds().mapNotNull(::read).map { CameraFacts(it.id, it.side, it.characteristics.mm()) }
        return CameraFacts(lens.id, lens.side, lens.characteristics.mm(), parts)
    }

    private fun read(id: String): LensFacts? = runCatching { LensFacts(id, manager.getCameraCharacteristics(id)) }
        .onFailure { Diagnostics.log("Camera $id does not tell what it is", it) }.getOrNull()
        ?.takeIf { it.characteristics.takesPictures() }
}

private fun CameraCharacteristics.can(what: Int): Boolean? = get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.contains(what)

/** Some cameras only measure depth or see heat. One that tells nothing gets its chance. */
private fun CameraCharacteristics.takesPictures() = can(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE) != false

private fun CameraCharacteristics.partIds(): Set<String> =
    if (can(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) == true) physicalCameraIds else emptySet()

private fun CameraCharacteristics.mm(): Float? {
    val focal = get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: return null
    val sensor = get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
    return filmLength(focal, sensor.width, sensor.height)
}
