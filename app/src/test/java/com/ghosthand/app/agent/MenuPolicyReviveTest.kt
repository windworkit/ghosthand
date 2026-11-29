package com.ghosthand.app.agent

import com.ghosthand.app.game.WoodokuBlastProfile
import com.ghosthand.app.vision.OcrWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Live run 10: the revive offer's title "Continue?" was tapped. */
class MenuPolicyReviveTest {
    @Test
    fun reviveScreenGetsNoTapEvenThoughTitleIsAllowed() {
        val d = MenuPolicy.decide(listOf(
            OcrWord("Continue?", 0.5f, 0.30f, 0.3f, 0.03f),
            OcrWord("0", 0.5f, 0.45f, 0.05f, 0.04f),
            OcrWord("REVIVE", 0.5f, 0.75f, 0.2f, 0.03f),
        ), WoodokuBlastProfile)
        assertNull(d.tap)
    }

    @Test
    fun soCloseScreenStillTapsRetry() {
        val d = MenuPolicy.decide(listOf(
            OcrWord("So Close!", 0.5f, 0.30f, 0.3f, 0.03f),
            OcrWord("SHOW SOLUTION", 0.55f, 0.70f, 0.4f, 0.03f),
            OcrWord("RETRY", 0.55f, 0.77f, 0.2f, 0.03f),
        ), WoodokuBlastProfile)
        assertEquals("RETRY", d.tap?.text)
    }
}
