package com.ghosthand.app

import com.ghosthand.app.agent.JellyMenus
import com.ghosthand.app.agent.JellyPolicy
import com.ghosthand.app.vision.JellyBoard
import com.ghosthand.app.vision.JellyPiece
import com.ghosthand.app.vision.JellyReader
import com.ghosthand.app.vision.OcrWord
import org.junit.Assert.*
import org.junit.Test

class JellyTest {
    private val pixels=IntArray(320*720)
    private fun label(s:String,y:Float=.7f,x:Float=.5f)=OcrWord(s,x,y,.15f,.04f)
    private fun menu(vararg labels:OcrWord)=JellyMenus.find(labels.toList(),pixels,320,720,false)
    private val red=JellyPiece(.32f,.8f,0,false,40)
    private val blue=JellyPiece(.5f,.7f,8,true,7)
    private val board=JellyBoard(listOf(red,blue),2,List(16){ if(it==8) 20 else 0 },17,false)

    @Test fun exposedParkedJellyGetsPriority() {
        assertEquals("Replay",JellyPolicy().choose(board)?.name)
        assertNull(JellyPolicy().choose(board.copy(moving=true)))
        assertNull(JellyPolicy().choose(board.copy(open=1,pieces=listOf(red.copy(linked=true)))))
    }

    @Test fun blockedFrontCanExposeTheNeededColourWithoutTappingBackRow() {
        val first=red.copy(behind=8)
        val other=red.copy(x=.65f,behind=3)
        val b=board.copy(open=4,pieces=listOf(other,first))
        assertEquals(first.x,JellyPolicy().choose(b)!!.x,.001f)
    }

    @Test fun waitsForConfirmationAndDoesNotRepeatStalledMove() {
        val policy=JellyPolicy()
        val tap=policy.choose(board)!!
        assertFalse(policy.confirm(tap,0))
        policy.interrupt()
        assertFalse(policy.confirm(tap,100))
        assertTrue(policy.confirm(tap,600))
        policy.sent(tap,600)
        assertFalse(policy.confirm(tap,1000))
        assertFalse(policy.confirm(tap,1500))
        policy.sent(tap,8000)
        assertEquals("Launch",policy.choose(board)?.name)
        assertEquals("Replay",policy.choose(board.copy(fingerprint=18))?.name)
    }

    @Test fun skipsPaidOrRewardedOffers() {
        assertNull(menu(label("Play On"),label("800")))
        assertNull(menu(label("Play On"),label("Level 22",.4f)))
        assertNull(menu(label("Skip",.5f,.5f)))
        assertNull(menu(label("Level Complete",.3f),label("Claim x2")))
        assertNull(menu(label("Claim"),label("x2",.7f,.64f)))
        assertNull(menu(label("Play Now"),label("Level 32")))
        assertNull(menu(label("Continue")))
        assertNull(menu(label("Refill lives"),label("Retry")))
        assertNull(menu(label("Install")))
    }

    @Test fun progressesViaFreeControls() {
        assertEquals("Play",menu(label("Level 77"))?.name)
        assertEquals("Claim",menu(label("Claim x2",.6f),label("Claim",.82f))?.name)
        assertEquals("Continue",menu(label("You win!",.3f),label("Next Level"))?.name)
        assertEquals("Retry",menu(label("Level failed",.3f),label("Retry"))?.name)
        assertEquals("Skip ad",menu(label("Skip Ad",.08f,.9f))?.name)
        assertEquals("Skip ad",menu(label("Skip",.08f,.9f))?.name)
    }

    @Test fun closeIconRequiresAdContextAndDiagonalArms() {
        for(i in -6..6) {
            pixels[40*320+298+i]=0xffffff
            pixels[(40+i)*320+298]=0xffffff
        }
        assertNull(menu(label("Install")))
        pixels.fill(0)
        for(i in -6..6) {
            pixels[(40+i)*320+298+i]=0xffffff
            pixels[(40+i)*320+298-i]=0xffffff
        }
        assertNull(menu())
        assertEquals("Close ad",menu(label("Install"))?.name)
    }

    @Test fun findsFrontRowOnTallDisplayAndIgnoresLowerRows() {
        pixels.fill(0x897b80)
        fun rect(x:Int,y:Int,w:Int,h:Int,c:Int) {
            for(j in y until y+h) for(i in x until x+w) pixels[j*320+i]=c
        }
        rect(21,80,278,335,0x554639)
        rect(46,105,228,285,0x897b80)
        rect(80,170,160,150,0xff0000)
        for(i in -2..2) rect(141+i*54,480,38,38,0xffb760)
        for(y in listOf(553,607)) {
            rect(140,y-24,40,48,0xff0000)
            rect(150,y-7,20,14,0x101010)
            rect(154,y-5,12,10,0xffffff)
        }
        val result=JellyReader(pixels,320,720).read()!!
        assertEquals(5,result.open)
        assertTrue(result.edges[0]>100)
        assertEquals(0,result.pieces.single().color)
        assertEquals(553f,result.pieces.single().y*720,8f)
        assertTrue(JellyReader(pixels,320,720).read(listOf(label("2/5",.58f,.14f)))!!.moving)
        assertNull(JellyReader(IntArray(320*720),320,720).read())
    }
}
