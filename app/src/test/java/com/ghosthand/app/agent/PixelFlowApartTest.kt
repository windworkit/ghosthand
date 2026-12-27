package com.ghosthand.app.agent

import com.ghosthand.app.vision.OcrWord
import org.junit.Assert.*
import org.junit.Test

/** The real win panel of level 12: a green Continue beside a yellow "80 x2" that would start an ad. */
class PixelFlowApartTest {
    private val title = OcrWord("LEVEL 12", .5f, .35f, .28f, .02f)
    private val done = OcrWord("COMPLETED!", .5f, .375f, .34f, .015f)
    private val go = OcrWord("Continue", .31f, .66f, .27f, .02f)
    private val coins = OcrWord("80", .69f, .66f, .09f, .02f)
    private val twice = OcrWord("x2", .81f, .652f, .05f, .012f)
    private val words = listOf(OcrWord("LEVEL", .44f, .35f, .17f, .02f), OcrWord("12", .59f, .35f, .07f, .02f), done, go, coins, twice)

    @Test fun joinedButtonsAreToldApart() {
        val joined = listOf(title, done, OcrWord("Continue 80 x2", .51f, .66f, .67f, .02f))
        assertNull(PixelFlowMenus.find(joined))
        for (lines in listOf(joined, listOf(title, done, go, coins, twice), listOf(title, done, OcrWord("Continue 80", .46f, .66f, .56f, .02f), twice))) {
            val tap = PixelFlowMenus.find(PixelFlowMenus.apart(lines, words))
            assertNotNull(tap); assertEquals("Next", tap!!.name); assertEquals(.31f, tap.x, .01f)
        }
    }

    @Test fun aWordInsideASentenceOrAPriceIsNoButton() {
        val w = listOf(OcrWord("Continue", .4f, .66f, .2f, .02f), OcrWord("900", .56f, .66f, .08f, .02f))
        assertNull(PixelFlowMenus.find(PixelFlowMenus.apart(listOf(OcrWord("Continue 900", .45f, .66f, .3f, .02f)), w)))
        val s = listOf(OcrWord("Watch", .3f, .66f, .14f, .02f), OcrWord("to", .42f, .66f, .05f, .02f), OcrWord("Continue", .58f, .66f, .2f, .02f))
        assertNull(PixelFlowMenus.find(PixelFlowMenus.apart(listOf(OcrWord("Watch to Continue", .45f, .66f, .46f, .02f)), s)))
    }
}
