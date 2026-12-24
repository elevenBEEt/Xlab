package com.xlab.core.settings

import com.xlab.core.look.parseLook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BackupTest {
    @Test fun settingsAndLooksSurviveExportAndImport() {
        val s = Settings().with(Keys.GRID, "true")
        val looks = mapOf("mine" to parseLook("mine", "name=Mine = best\ncurve=0:0.1,1:0.9"))
        val back = importBackup(exportBackup(s, looks))!!
        assertEquals(s, back.first); assertEquals(looks, back.second)
    }

    @Test fun otherFilesAreRefused() {
        assertNull(importBackup("hello")); assertNull(importBackup("\\u12"))
    }

    @Test fun lookIdsCannotEscapeTheFolder() =
        assertEquals(emptySet<String>(), importBackup("xlab.backup=1\nlook.../../x=name=X")!!.second.keys)
}
