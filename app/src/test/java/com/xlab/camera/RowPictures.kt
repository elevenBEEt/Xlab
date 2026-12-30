package com.xlab.camera

import androidx.compose.ui.test.onNodeWithContentDescription
import com.xlab.core.edit.Adjust
import com.xlab.core.edit.PhotoEdit
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class RowPictures : EditorOnScreen() {
    private fun all(size: String) {
        show(PhotoEdit(adjust = Adjust(exposure = 0.4f, contrast = 0.2f, temperature = 0.2f)))
        tool("Light"); picture("row-$size-light")
        tool("Light"); picture("row-$size-folded")
        tool("Color"); picture("row-$size-color")
        tap("Mixer"); picture("row-$size-mixer")
        tool("Light"); tap("Curve"); picture("row-$size-curve")
    }
    @Test @Config(qualifiers = "w393dp-h873dp-xhdpi") fun phone() = all("phone")
    @Test @Config(qualifiers = "w360dp-h640dp-xhdpi", fontScale = 2f) fun large() = all("large")
    @Test @Config(qualifiers = "w360dp-h640dp-xhdpi") fun small() = all("small")
}
