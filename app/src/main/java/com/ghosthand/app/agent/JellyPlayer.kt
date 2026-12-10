package com.ghosthand.app.agent

import android.graphics.Bitmap
import android.os.SystemClock
import com.ghosthand.app.vision.JellyReader
import com.ghosthand.app.vision.Ocr

internal class JellyPlayer(
    private val ocr: Ocr,
    private val motor: Motor,
    private val active: () -> Boolean,
    private val status: (String) -> Unit
) {
    companion object { const val PACKAGE = "com.moonactive.jellybusters" }
    private val policy=JellyPolicy()
    private var afterLevel=false
    private var lastBoard=0L

    fun interrupt() = policy.interrupt()

    suspend fun step(frame:Bitmap) {
        val now=SystemClock.elapsedRealtime()
        if (now<policy.readyAt || frame.isRecycled) return
        val w=frame.width
        val h=frame.height
        if (h<=w) { status("Jelly: use portrait"); return }
        val pixels=IntArray(w*h)
        frame.getPixels(pixels,0,w,0,0,w,h)
        val capturedAt=AgentBus.lastFrameAtMs
        val text=ocr.recognize(frame)
        val board=JellyReader(pixels,w,h).read(text.words)
        val action=if (board!=null) {
            afterLevel=false
            lastBoard=now
            policy.choose(board)
        } else {
            JellyMenus.find(text.lines,pixels,w,h,afterLevel || (lastBoard>0 && now-lastBoard<45000))
        }
        val time=SystemClock.elapsedRealtime()
        if (!active() || time-capturedAt>1050 || time-now>950 || !motor.isFrameFresh() || !motor.isFrameAligned(w,h)) {
            interrupt()
            return
        }
        if (!policy.confirm(action,time) || action==null) {
            status(when {
                board?.moving==true -> "Jelly: waiting for lap"
                action!=null -> "Jelly: checking ${action.name}"
                board!=null -> "Jelly: waiting for change"
                else -> "Jelly: waiting for screen"
            })
            return
        }
        if (motor.tapGame(action.x,action.y,PACKAGE)) {
            policy.sent(action,time)
            if (board==null) afterLevel=true
            status("Jelly: ${action.name}")
        } else interrupt()
    }
}
