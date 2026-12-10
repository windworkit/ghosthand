package com.ghosthand.app.vision

import kotlin.math.abs
import kotlin.math.roundToInt

internal data class JellyPiece(val x: Float, val y: Float, val color: Int, val parked: Boolean,
                               val shots: Int? = null, val linked: Boolean = false, val behind: Int? = null)
internal data class JellyBoard(val pieces: List<JellyPiece>, val open: Int, val edges: List<Int>,
                               val fingerprint: Int, val moving: Boolean)

/** Locates the brown rail and the five apricot pads independently of display height. */
internal class JellyReader(private val pixels: IntArray, private val w: Int, private val h: Int) {
    private val Int.r get() = (this shr 16) and 255
    private val Int.g get() = (this shr 8) and 255
    private val Int.b get() = this and 255
    private fun pixel(x: Int, y: Int) = pixels[y.coerceIn(0,h-1)*w + x.coerceIn(0,w-1)]
    private fun rail(c: Int) = c.r in 55..114 && c.r-c.g in 6..32 && c.g-c.b in -2..23
    private fun pad(c: Int) = c.r >= 226 && c.g in 148..237 && c.r-c.g >= 18 &&
        c.g-c.b >= 24 && c.b >= 62

    // 12 hue families plus charcoal, white, brown and burgundy. Ignore the mauve floor.
    private fun color(c: Int): Int {
        val r=c.r
        val g=c.g
        val b=c.b
        val max=maxOf(r,g,b)
        val d=max-minOf(r,g,b)
        if (max < 68 && d < 42) return 12
        if (max > 179 && d < 36) return 13
        if (d < 39) return -1
        if (r == max && r < 157 && g < 85) return if (g > b+6) 14 else 15
        val hue = when (max) {
            r -> 60*(g-b)/d
            g -> 120+60*(b-r)/d
            else -> 240+60*(r-g)/d
        }
        return ((hue+375)%360)/30
    }

    fun read(words: List<OcrWord> = emptyList()): JellyBoard? {
        if (w < 200 || h < w*1.35 || pixels.size != w*h) return null
        val mid = w/2
        val scan = h/5..h/2 step 3
        fun side(x: Int) = scan.count { rail(pixel(x,it)) && rail(pixel(w-1-x,it)) }
        val left = (w/18..w/5).maxBy { side(it) }
        if (side(left) < scan.count()*0.48) return null
        val span = w-2*left
        var pitch = (span*0.205).roundToInt()
        val cross = w/4..3*w/4 step 3
        fun across(y: Int) = cross.count { rail(pixel(it,y)) }
        val bottom = (h*42/100..h*70/100).lastOrNull { across(it) >= cross.count()*0.52 } ?: return null
        val top = (h/20..h/4).firstOrNull { across(it) >= cross.count()*0.52 } ?: return null
        if (bottom-top !in (span*0.91).toInt()..(span*1.55).toInt()) return null

        // Count the interior of each pad, so one remaining free slot is enough.
        fun centers() = (-2..2).map { mid+it*pitch }
        fun fullness(x: Int, y: Int): Int {
            var count=0
            for (i in -2..2) for (j in -2..2)
                if (pad(pixel(x+i*pitch/9, y+j*pitch/9))) count++
            return count
        }
        val rows = bottom+pitch*3/4..minOf(bottom+pitch*5/2,h*81/100) step 2
        fun score(y: Int) = centers().sumOf { fullness(it,y) }
        val peak = rows.maxOfOrNull { score(it) } ?: return null
        if (peak < 19) return null
        val first = rows.first { score(it) >= peak*0.86 }
        val row = rows.filter { it-first < pitch/2 && score(it) >= peak*0.86 }.average().roundToInt()
        // Match pad edges to correct for track thickness and narrower stages.
        val guess=pitch
        pitch=(guess*86/100..guess*114/100).maxBy { candidate ->
            (-2..2).sumOf { col ->
                val x=mid+col*candidate
                var fit=0
                for (i in -6..6) {
                    if (pad(pixel(x+i*candidate/12,row))) fit+=if (abs(i)<=4) 1 else -2
                }
                fit
            }
        }
        val open = centers().count { fullness(it,row) >= 18 }
        if (open == 0) return null

        // Sweep from each side until a visible cube, skipping the background and
        // isolated compression noise. Keep an interior digest for failed-lap detection.
        val edges=IntArray(16)
        val x0=left+pitch*2/3
        val x1=w-1-x0
        val y0=top+pitch
        val y1=bottom-pitch
        fun ray(x: Int,y: Int,dx: Int,dy: Int,n: Int) {
            for (i in 0 until n-1) {
                val c=color(pixel(x+i*dx,y+i*dy))
                if (c < 0 || color(pixel(x+(i+1)*dx,y+(i+1)*dy)) < 0) continue
                // Thin dark bevels surround even brightly coloured cubes.
                val inside=color(pixel(x+(i+4)*dx,y+(i+4)*dy))
                edges[if ((c == 12 || c >= 14) && inside >= 0) inside else c]++
                return
            }
        }
        for (x in x0..x1 step 2) {
            ray(x,y0,0,1,y1-y0)
            ray(x,y1,0,-1,y1-y0)
        }
        for (y in y0..y1 step 2) {
            ray(x0,y,1,0,x1-x0)
            ray(x1,y,-1,0,x1-x0)
        }
        var hash=1
        for (x in x0..x1 step 6) for (y in y0..y1 step 6) hash=31*hash+color(pixel(x,y))

        fun piece(x: Int,y: Int,parked: Boolean): JellyPiece? {
            if (fullness(x,y) >= 18) return null
            val colors=IntArray(16)
            var lit=0
            var dark=0
            var body=0
            for (i in -8..8) for (j in -9..9) {
                val c=pixel(x+i*pitch/24,y+j*pitch/24)
                if (abs(i)<=5 && abs(j)<=3) {
                    if (minOf(c.r,c.g,c.b)>181) lit++
                    if (maxOf(c.r,c.g,c.b)<118) dark++
                } else {
                    val id=color(c)
                    if (id >= 0) { colors[id]++; body++ }
                }
            }
            val best=colors.indices.maxBy { colors[it] }
            if (lit < 2 || (dark < 2 && best!=13) || body < 105 || colors[best]<68) return null
            val number=words.firstOrNull { abs(it.x*w-x)<pitch*.38 && abs(it.y*h-y)<pitch*.32 }
                ?.text?.toIntOrNull()?.takeIf { it in 1..99 }
            return JellyPiece(x.toFloat()/w,y.toFloat()/h,best,parked,number)
        }
        fun line(y:Int, parked:Boolean):List<JellyPiece> {
            // Even queues straddle the centre. Odd queues and the five slots share a grid.
            val layouts = listOf(listOf(-4,-2,0,2,4), listOf(-3,-1,1,3))
            return layouts.map { layout ->
                layout.mapNotNull { column ->
                    val x = mid+column*pitch/2
                    listOf(0,-1,1).firstNotNullOfOrNull { piece(x,y+it*pitch/8,parked) }
                }
            }.maxBy { it.size }
        }
        val parked=if (open==5) emptyList() else line(row-pitch/9,true)
        val front=line(row+pitch,false)
        val pieces=parked+front.map { p ->
            val linked=front.any { q ->
                val gap=abs(p.x-q.x)*w
                if (gap !in pitch*.9..pitch*1.1) false else {
                    val x=((p.x+q.x)*w/2).roundToInt()
                    val y=((p.y+q.y)*h/2).roundToInt()
                    (-2..2).count { color(pixel(x,y+it)) >= 0 } >= 3
                }
            }
            // Sample the next piece in this column to break ties when the
            // front colour is blocked. This point is never a gesture target.
            val nextY=(p.y*h).roundToInt()+pitch
            val behind=if (nextY < h-pitch/2) piece((p.x*w).roundToInt(),nextY,false)?.color else null
            p.copy(linked=linked,behind=behind)
        }
        if (pieces.isEmpty()) return null
        val moving=words.any { it.x < .26f && abs(it.y*h-bottom)<pitch*.55 &&
            Regex("[0-4]\\s*/\\s*5").matches(it.text) }
        return JellyBoard(pieces,open,edges.toList(),hash,moving)
    }
}
