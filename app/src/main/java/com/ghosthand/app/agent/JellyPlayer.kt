package com.ghosthand.app.agent

import android.graphics.Bitmap
import android.os.SystemClock
import com.ghosthand.app.vision.JellyReader
import com.ghosthand.app.vision.Ocr
import com.ghosthand.app.vision.OcrResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

internal class JellyPlayer(
    private val ocr: Ocr,
    private val motor: Motor,
    private val scope: CoroutineScope,
    private val active: () -> Boolean,
    private val status: (String) -> Unit
) {
    companion object { const val PACKAGE = "com.moonactive.jellybusters" }
    private val policy=JellyPolicy()
    private var afterLevel=false
    private var lastBoard=0L

    private data class TextFrame(val signature: IntArray, val text: OcrResult)
    private var pendingText: Deferred<TextFrame>? = null

    fun interrupt() {
        policy.interrupt()
    }

    // One recognizer request in flight. Only use its result on a visually
    // matching capture. Board geometry remains available while OCR warms up.
    private suspend fun readText(frame: Bitmap, pixels: IntArray): OcrResult? {
        val signature = IntArray(32 * 48) { index ->
            val x = (index % 32 * frame.width + frame.width/2) / 32
            val y = (index / 32 * frame.height + frame.height/2) / 48
            pixels[y * frame.width + x] and 0x00f0f0f0
        }
        val pending = pendingText
        if (pending != null && !pending.isCompleted) return null
        val completed = pending?.await()
        pendingText = scope.async { TextFrame(signature, ocr.recognize(frame)) }
        if (completed == null) return null
        val changes = signature.indices.count { signature[it] != completed.signature[it] }
        return completed.text.takeIf { changes <= signature.size / 50 }
    }

    suspend fun step(frame:Bitmap) {
        val now=SystemClock.elapsedRealtime()
        if (now<policy.readyAt || frame.isRecycled) return
        val w=frame.width
        val h=frame.height
        if (h<=w) { status("Jelly: use portrait"); return }
        val pixels=IntArray(w*h)
        frame.getPixels(pixels,0,w,0,0,w,h)
        val capturedAt=AgentBus.lastFrameAtMs
        val text=readText(frame,pixels)
        val board=JellyReader(pixels,w,h).read(text?.words.orEmpty())
        val action=if (board!=null) {
            afterLevel=false
            lastBoard=now
            policy.choose(board)
        } else {
            if (text == null) { status("Jelly: reading screen"); return }
            JellyMenus.find(text.lines,pixels,w,h,afterLevel || (lastBoard>0 && now-lastBoard<45000))
        }
        val time=SystemClock.elapsedRealtime()
        if (!active() || time-capturedAt>1050 || time-now>950 || !motor.isFrameFresh() || !motor.isFrameAligned(w,h)) {
            status("Jelly: refreshing screen")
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
