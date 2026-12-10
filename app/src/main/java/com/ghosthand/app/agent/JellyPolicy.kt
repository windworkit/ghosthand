package com.ghosthand.app.agent

import com.ghosthand.app.vision.JellyBoard
import com.ghosthand.app.vision.JellyPiece
import com.ghosthand.app.vision.OcrWord
import kotlin.math.abs

internal data class JellyAction(val name: String, val x: Float, val y: Float, val scene: Int = 0) {
    fun same(other: JellyAction?) = other != null && name == other.name &&
        abs(x-other.x)<.028 && abs(y-other.y)<.024
}

internal class JellyPolicy {
    private var pending: JellyAction? = null
    private val attempts = linkedMapOf<JellyAction,Int>()
    private var last: JellyAction? = null
    var readyAt = 0L
        private set

    fun interrupt() { pending = null }

    // Require two distinct frames at the same position, including after a pause.
    fun confirm(action: JellyAction?, now: Long): Boolean {
        val previous=pending
        pending=action
        return now>=readyAt && action!=null && action.same(previous) && tries(action)<2
    }

    private fun tries(a:JellyAction) = attempts.entries.firstOrNull {
        it.key.scene==a.scene && a.same(it.key)
    }?.value ?: 0

    fun sent(action:JellyAction, now:Long) {
        val key=attempts.keys.firstOrNull { action.same(it) && it.scene==action.scene } ?: action
        if (action.name!=last?.name && !action.isMove()) {
            // A new level or a free restart may present the same initial board.
            if (action.name in listOf("Play","Claim","Retry","Continue")) attempts.clear()
            else attempts.keys.removeAll { !it.isMove() }
        }
        attempts[key]=(attempts[key] ?: 0)+1
        if (attempts.size>48) attempts.remove(attempts.keys.first())
        last=action
        pending=null
        readyAt=now+if (action.isMove()) 5200 else 1800
    }

    private fun JellyAction.isMove() = name=="Launch" || name=="Replay"

    fun choose(board:JellyBoard):JellyAction? {
        if (board.moving) return null
        fun exposure(c:Int):Int {
            if (c>=12) return board.edges[c]
            return board.edges[c]+(board.edges[(c+11)%12]+board.edges[(c+1)%12])/4
        }
        fun action(p:JellyPiece)=JellyAction(if(p.parked) "Replay" else "Launch",p.x,p.y,board.fingerprint)
        return board.pieces.filter {
            tries(action(it))<2 && (it.parked || !it.linked || board.open>=2)
        }.maxByOrNull { p ->
            val visible=exposure(p.color)
            val useful=visible>2
            val cost=p.shots ?: 24
            val pressure=if (board.open<=2) 85 else 30
            val unlock = if (!p.parked && board.open>=2) minOf(18,p.behind?.let(::exposure) ?: 0) else 0
            unlock + minOf(visible,120) + (if (useful && p.parked) pressure else 0) +
                (if (useful && visible>=cost) 25 else 0) - cost/3 -
                (if (p.linked) 22 else 0) - tries(action(p))*200 -
                (if (p.parked && !useful) 28 else 0)
        }?.let { action(it) }
    }
}

internal object JellyMenus {
    private val ad=Regex("""\b(install|download|sponsored|advertisement|google play|play now|skip ad|ad choices|learn more|ad ends|advertiser)\b""")
    private val paid=Regex("""(x\s*[2-9]|×|[2-9]\s*x|watch|video|buy|coins?|refill|shop|price|unlock|offer|purchase|[$€£]|play on|\d{3,})""")
    fun find(lines:List<OcrWord>, pixels:IntArray,w:Int,h:Int, afterLevel:Boolean):JellyAction? {
        val labels=lines.filterNot { it.text.startsWith("Jelly:",ignoreCase=true) }.map { it.copy(text=it.text.trim().lowercase().replace(Regex("""\s+""")," ")) }
        val all=labels.joinToString(" ") { it.text }
        val advert=ad.containsMatchIn(all) || labels.any {
            it.text in listOf("skip","skip video","skip ads","close ad") && (it.x<.23 || it.x>.77)
        }
        val lost=Regex("out of space|level failed|play on|lose a life|give up|try again").containsMatchIn(all)
        val won=Regex("victory|level (complete|passed|won|cleared)|you win|well done|claim|congrats").containsMatchIn(all)
        fun OcrWord.corner()=(x<.23 || x>.77) && (y<.18 || y>.82)
        if (advert) {
            labels.firstOrNull { it.corner() && it.text.matches(Regex("skip( ad| ads| video)?|close( ad)?|x|×")) }
                ?.let { return JellyAction("Skip ad",it.x,it.y) }
            return cross(pixels,w,h,false)
        }
        if (Regex("privacy|terms of|consent|subscribe|sign in|payment|out of lives|refill lives").containsMatchIn(all)) return null
        for (line in labels.sortedByDescending { it.y }) {
            if (line.x !in .2f.. .8f || line.y !in .34f.. .94f) continue
            val level=line.text.matches(Regex("""level\s*\d+"""))
            val name=when {
                lost && line.text in listOf("retry","try again","give up","quit","no thanks","lose a life") -> "Retry"
                won && line.text.matches(Regex("""claim( 30)?""")) -> "Claim"
                (won || afterLevel) && line.text in listOf("next","next level","continue","tap to continue") -> "Continue"
                !lost && !won && (level || (line.text in listOf("play","start","resume") &&
                    Regex("level|jelly busters|paused|boosters").containsMatchIn(all))) -> "Play"
                else -> continue
            }
            if (labels.any { abs(it.y-line.y)<.05 && abs(it.x-line.x)<.3 &&
                    !(level && it==line) && paid.containsMatchIn(it.text) }) continue
            return JellyAction(name,line.x,line.y)
        }
        if (lost) return cross(pixels,w,h,true)
        if (afterLevel && !won && !all.contains("level") && !paid.containsMatchIn(all)) return cross(pixels,w,h,false)
        return null
    }

    // An icon-only close must have four contrasting diagonal arms around a common
    // centre. Reject a plus, a round countdown, a missing arm, and ambiguous matches.
    private fun cross(p:IntArray,w:Int,h:Int,dialog:Boolean):JellyAction? {
        if (w<180 || h<w || p.size!=w*h) return null
        fun light(x:Int,y:Int):Int {
            val v=p[y*w+x]
            return ((v shr 16 and 255)+2*(v shr 8 and 255)+(v and 255))/4
        }
        var match:JellyAction?=null
        val radius=w/22
        val range=if (dialog) h/8..h/2 else radius..h/7
        for (y in range) for (x in radius until w-radius) {
            if (if (dialog) x<w*.73 else x in w/6..w*5/6) continue
            val center=light(x,y)
            if (center in 75..180) continue
            val sign=if (center>180) 1 else -1
            for (r in maxOf(3,w/95)..w/37) {
                val bg=listOf(light(x-r,y),light(x+r,y),light(x,y-r),light(x,y+r))
                if (bg.any { (center-it)*sign<85 }) continue
                val base=bg.average()
                var ok=true
                for (i in 1..r) for (dx in listOf(-i,i)) for (dy in listOf(-i,i)) {
                    if ((light(x+dx,y+dy)-base)*sign<65) ok=false
                }
                if (!ok) continue
                val a=JellyAction(if(dialog) "Close loss" else "Close ad",x.toFloat()/w,y.toFloat()/h)
                if (match!=null && !a.same(match)) return null
                match=a
                break
            }
        }
        return match
    }
}
