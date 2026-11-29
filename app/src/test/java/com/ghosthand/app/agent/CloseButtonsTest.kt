package com.ghosthand.app.agent

import com.ghosthand.app.fixtures.Fixtures
import com.ghosthand.app.game.WoodokuBlastProfile
import com.ghosthand.app.vision.OcrWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CloseButtonsTest {
    // "ARE YOU SURE?" title as OCR reports it on cover_return_home_dialog (hand-measured).
    private val title = OcrWord("ARE YOU SURE?", 0.502f, 0.467f, 0.30f, 0.016f)

    @Test
    fun findsReturnHomeDialogCloseIconOnRealFrame() {
        val xy = CloseButtons.dialogClose(Fixtures.frame("cover_return_home_dialog"), title, WoodokuBlastProfile.dialogCloseColour!!)
        assertNotNull(xy)
        assertEquals(890f, xy!!.first, 25f)
        assertEquals(1180f, xy.second, 25f)
    }

    @Test
    fun noDialogIconOnGameplay() {
        assertNull(CloseButtons.dialogClose(Fixtures.frame("cover_l117_tnt_stars"), title, WoodokuBlastProfile.dialogCloseColour!!))
    }

    @Test
    fun adCloseOnlyInTopCorners() {
        assertNotNull(CloseButtons.adClose(listOf(OcrWord("X", 0.94f, 0.05f, 0.03f, 0.02f))))
        assertNotNull(CloseButtons.adClose(listOf(OcrWord("Skip", 0.08f, 0.06f, 0.06f, 0.02f))))
        assertNull(CloseButtons.adClose(listOf(OcrWord("X", 0.5f, 0.05f, 0.03f, 0.02f))))      // top centre
        assertNull(CloseButtons.adClose(listOf(OcrWord("X", 0.94f, 0.50f, 0.03f, 0.02f))))     // mid-screen
        assertNull(CloseButtons.adClose(listOf(OcrWord("Install", 0.94f, 0.05f, 0.1f, 0.02f)))) // not a close word
    }
}
