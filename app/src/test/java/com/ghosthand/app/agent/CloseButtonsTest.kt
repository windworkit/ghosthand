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


    private fun control(
        label: String,
        left: Int = 990,
        top: Int = 100,
        right: Int = 1030,
        bottom: Int = 140,
        clickable: Boolean = true,
        enabled: Boolean = true,
    ) = AccessibilityControlCandidate(
        label, left, top, right, bottom, 1080, 2520, clickable, enabled
    )

    @Test
    fun accessibilityCloseMustBeUniqueClickableAndInATopCorner() {
        val hit = CloseButtons.adCloseControl(listOf(control("Close")), 1080, 2520)
        assertNotNull(hit)
        assertEquals(1010f, hit!!.x, 0.1f)
        assertEquals(120f, hit.y, 0.1f)

        assertNotNull(CloseButtons.adCloseControl(listOf(control("Skip ad")), 1080, 2520))
        assertNotNull(CloseButtons.adCloseControl(
            listOf(control("Close", top = 2360, bottom = 2400)), 1080, 2520
        ))
        assertNull(CloseButtons.adCloseControl(listOf(control("Install")), 1080, 2520))
        assertNull(CloseButtons.adCloseControl(listOf(control("Open Store")), 1080, 2520))
        assertNull(CloseButtons.adCloseControl(listOf(control("Play Now")), 1080, 2520))
        assertNull(CloseButtons.adCloseControl(listOf(control("Continue")), 1080, 2520))
        assertNull(CloseButtons.adCloseControl(listOf(control("Close", clickable = false)), 1080, 2520))
        assertNull(CloseButtons.adCloseControl(listOf(control("Close", enabled = false)), 1080, 2520))
        assertNull(CloseButtons.adCloseControl(listOf(control("Close", left = 500, right = 540)), 1080, 2520))
        assertNull(CloseButtons.adCloseControl(listOf(control("Close", left = 500, top = 800, right = 540, bottom = 840)), 1080, 2520))
        assertNull(CloseButtons.adCloseControl(listOf(control("Close", left = 800, right = 1070)), 1080, 2520))
        assertNull(CloseButtons.adCloseControl(listOf(control("Close"), control("Skip", left = 40, right = 80)), 1080, 2520))
        assertNull(CloseButtons.adCloseControl(listOf(control("Close")), 0, 2520))
    }

    @Test
    fun adPlayButtonIsNeverRecognisedAsACloseControl() {
        assertNull(CloseButtons.adClose(listOf(OcrWord("Play", 0.94f, 0.05f, 0.07f, 0.025f))))
        assertNull(CloseButtons.adCloseControl(listOf(control("Play")), 1080, 2520))
        assertNull(CloseButtons.adCloseControl(listOf(control("Play Now")), 1080, 2520))
    }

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
    fun ocrCloseRequiresOneUnambiguousTopCornerControl() {
        assertNotNull(CloseButtons.adClose(listOf(OcrWord("X", 0.94f, 0.05f, 0.03f, 0.02f))))
        assertNotNull(CloseButtons.adClose(listOf(OcrWord("Skip ad", 0.08f, 0.06f, 0.06f, 0.02f))))
        assertNull(CloseButtons.adClose(listOf(
            OcrWord("X", 0.94f, 0.05f, 0.03f, 0.02f),
            OcrWord("Close", 0.08f, 0.06f, 0.06f, 0.02f),
        )))
    }

    @Test
    fun adCloseOnlyInTopCorners() {
        assertNotNull(CloseButtons.adClose(listOf(OcrWord("X", 0.94f, 0.05f, 0.03f, 0.02f))))
        assertNotNull(CloseButtons.adClose(listOf(OcrWord("Skip", 0.08f, 0.06f, 0.06f, 0.02f))))
        assertNull(CloseButtons.adClose(listOf(OcrWord("X", 0.5f, 0.05f, 0.03f, 0.02f))))      // top centre
        assertNull(CloseButtons.adClose(listOf(OcrWord("X", 0.94f, 0.50f, 0.03f, 0.02f))))     // mid-screen
        assertNotNull(CloseButtons.adClose(listOf(OcrWord("X", 0.94f, 0.94f, 0.03f, 0.02f)))) // bottom-right
        assertNull(CloseButtons.adClose(listOf(OcrWord("X", 0.5f, 0.94f, 0.03f, 0.02f))))    // bottom-centre
        assertNull(CloseButtons.adClose(listOf(OcrWord("Install", 0.94f, 0.05f, 0.1f, 0.02f)))) // not a close word
        assertNull(CloseButtons.adClose(listOf(OcrWord("X", 0.94f, 0.05f, 0.22f, 0.10f)))) // oversized corner artwork is not a control
        assertNull(CloseButtons.adClose(listOf(OcrWord("X", 0.94f, 0.05f, 0.03f, 0.09f)))) // excessively tall OCR box
    }
}
