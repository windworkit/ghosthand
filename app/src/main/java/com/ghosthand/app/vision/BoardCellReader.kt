package com.ghosthand.app.vision

import kotlin.math.abs

/** Cell contents. Only EMPTY cells accept a piece. */
enum class CellKind(val code: Int) { EMPTY(0), BLOCK(1), OBSTACLE(2) }

data class EmptyColour(val r: Float, val g: Float, val b: Float)

class BoardRead(
    val n: Int,
    /** Row-major cell kinds. */
    val cells: Array<CellKind>,
    /** Learnt empty-cell colour, null when no empty cluster was found. */
    val empty: EmptyColour?,
    /** Number of cells in the empty-colour cluster (evidence for the empty colour). */
    val emptySupport: Int,
) {
    operator fun get(r: Int, c: Int) = cells[r * n + c]
    val occupiedCount get() = cells.count { it != CellKind.EMPTY }
    fun codes(): IntArray = IntArray(cells.size) { cells[it].code }
    fun sameAs(o: BoardRead?) = o != null && o.n == n && o.cells.contentEquals(cells)
    fun asText(): String = buildString {
        for (r in 0 until n) {
            if (r > 0) append('/')
            for (c in 0 until n) append(get(r, c).code)
        }
    }
}

/**
 * Classifies every board cell as empty, block or obstacle.
 *  - Empty colour is learnt per frame: the largest cluster of flat, dark cell
 *    centres (no fixed RGB constants), or a remembered colour for this board.
 *  - Obstacles are textured cells that form one multi-cell tile with a neighbour
 *    (no dark seam between them, similar colour): Woodoku Blast curtains are 2x2
 *    tiles. A lone textured cell (an icon such as a butterfly on a block) stays a
 *    clearable block.
 */
object BoardCellReader {
    private const val FLAT_SD = 8f
    private const val CLUSTER_RADIUS = 24f
    private const val OCCUPIED_DISTANCE = 30f
    private const val OCCUPIED_SD = 12f
    private const val TEXTURE_SD = 18f
    private const val SEAM_DARKNESS = 25f
    private const val TILE_COLOUR_DISTANCE = 90f
    private const val MIN_EMPTY_HINT_SUPPORT = 8

    fun read(
        frame: Frame,
        g: BoardGeometry,
        maxEmptyValue: Int,
        emptyHint: EmptyColour? = null,
        lum: IntArray? = null,
        obstacleColours: List<Int> = emptyList(),
        obstacleTolerance: Int = 35,
    ): BoardRead {
        val n = g.n
        val centre = Array(n * n) { i -> cellStats(frame, g, i / n, i % n, 0.5f) }

        data class Cluster(var r: Float, var g: Float, var b: Float, val members: MutableList<Int>)
        val clusters = mutableListOf<Cluster>()
        for (i in centre.indices.sortedBy { centre[it].sd }) {
            val s = centre[i]
            if (s.sd > FLAT_SD || s.maxChannel > maxEmptyValue) continue
            val hit = clusters.firstOrNull { abs(it.r - s.r) + abs(it.g - s.g) + abs(it.b - s.b) < CLUSTER_RADIUS }
            if (hit != null) {
                hit.members.add(i)
                val k = hit.members.size
                hit.r += (s.r - hit.r) / k; hit.g += (s.g - hit.g) / k; hit.b += (s.b - hit.b) / k
            } else clusters.add(Cluster(s.r, s.g, s.b, mutableListOf(i)))
        }
        clusters.sortByDescending { it.members.size }
        val empty: EmptyColour?
        val support: Int
        val bestCurrentCluster = clusters.firstOrNull()
        val hintedCluster = emptyHint?.let { hint ->
            clusters.firstOrNull {
                abs(it.r - hint.r) + abs(it.g - hint.g) + abs(it.b - hint.b) < CLUSTER_RADIUS
            }
        }

        // A remembered empty colour is only valid while the current frame still contains enough
        // matching empty-cell samples. Levels can change board palettes without changing board
        // geometry; blindly trusting the old hint then labels every genuinely empty cell BLOCK,
        // which makes the solver report "No piece fits" on an otherwise open board.
        if (emptyHint != null && (hintedCluster?.members?.size ?: 0) >= MIN_EMPTY_HINT_SUPPORT) {
            empty = emptyHint
            support = hintedCluster!!.members.size
        } else if (bestCurrentCluster != null &&
            bestCurrentCluster.members.size >= MIN_EMPTY_HINT_SUPPORT
        ) {
            empty = EmptyColour(bestCurrentCluster.r, bestCurrentCluster.g, bestCurrentCluster.b)
            support = bestCurrentCluster.members.size
        } else if (emptyHint != null) {
            // Do not learn a new colour from a tiny set of possible special blocks on an almost-full board.
            empty = emptyHint
            support = hintedCluster?.members?.size ?: 0
        } else if (bestCurrentCluster != null) {
            empty = EmptyColour(bestCurrentCluster.r, bestCurrentCluster.g, bestCurrentCluster.b)
            support = bestCurrentCluster.members.size
        } else {
            empty = null
            support = 0
        }

        val occupied = BooleanArray(n * n) { i ->
            val s = centre[i]
            empty == null || s.distance(empty.r, empty.g, empty.b) > OCCUPIED_DISTANCE || s.sd > OCCUPIED_SD
        }
        val kinds = if (obstacleColours.isNotEmpty()) {
            classifyByColour(frame, g, occupied, centre, obstacleColours, obstacleTolerance)
        } else classifyObstacles(frame, g, occupied, centre, lum ?: frame.lumPlane())
        return BoardRead(n, kinds, empty, support)
    }

    fun cellStats(frame: Frame, g: BoardGeometry, r: Int, c: Int, frac: Float): RegionStats {
        val cx = g.x0 + (c + 0.5f) * g.pitch
        val cy = g.y0 + (r + 0.5f) * g.pitch
        val hw = g.pitch * frac / 2f
        return frame.regionStats((cx - hw).toInt(), (cy - hw).toInt(), (cx + hw).toInt(), (cy + hw).toInt())
    }

    /** How much darker the shared border is than the faces on both sides of it. */
    fun seamDarkness(lum: IntArray, w: Int, g: BoardGeometry, r: Int, c: Int, horizontal: Boolean): Float {
        val p = g.pitch
        fun bandX(xx: Float, y0: Int, y1: Int): Float {
            var s = 0L; var k = 0
            val xi = xx.toInt()
            for (y in y0 until y1) for (x in xi - 2..xi + 2) { s += lum[y * w + x]; k++ }
            return if (k == 0) 0f else s.toFloat() / k
        }
        fun bandY(yy: Float, x0: Int, x1: Int): Float {
            var s = 0L; var k = 0
            val yi = yy.toInt()
            for (y in yi - 2..yi + 2) for (x in x0 until x1) { s += lum[y * w + x]; k++ }
            return if (k == 0) 0f else s.toFloat() / k
        }
        return if (horizontal) {
            val x = g.x0 + (c + 1) * p
            val y0 = (g.y0 + (r + 0.2f) * p).toInt(); val y1 = (g.y0 + (r + 0.8f) * p).toInt()
            minOf(bandX(x - 0.15f * p, y0, y1), bandX(x + 0.15f * p, y0, y1)) - bandX(x, y0, y1)
        } else {
            val y = g.y0 + (r + 1) * p
            val x0 = (g.x0 + (c + 0.2f) * p).toInt(); val x1 = (g.x0 + (c + 0.8f) * p).toInt()
            minOf(bandY(y - 0.15f * p, x0, x1), bandY(y + 0.15f * p, x0, x1)) - bandY(y, x0, x1)
        }
    }

    /**
     * Obstacle = textured cell whose centre matches a profile obstacle colour and
     * that has a matching neighbour (tiles span several cells). Icons on blocks
     * (butterflies, apples) are textured but keep their block colour.
     */
    private fun classifyByColour(
        frame: Frame,
        g: BoardGeometry,
        occupied: BooleanArray,
        centre: Array<RegionStats>,
        colours: List<Int>,
        tolerance: Int,
    ): Array<CellKind> {
        val n = g.n
        val match = BooleanArray(n * n) { i ->
            occupied[i] && colours.any { c ->
                centre[i].distance(((c shr 16) and 0xFF).toFloat(), ((c shr 8) and 0xFF).toFloat(), (c and 0xFF).toFloat()) < tolerance
            } && cellStats(frame, g, i / n, i % n, 0.7f).sd > TEXTURE_SD
        }
        return Array(n * n) { i ->
            val r = i / n; val c = i % n
            val nb = (c + 1 < n && match[i + 1]) || (c > 0 && match[i - 1]) ||
                (r + 1 < n && match[i + n]) || (r > 0 && match[i - n])
            when {
                !occupied[i] -> CellKind.EMPTY
                match[i] && nb -> CellKind.OBSTACLE
                else -> CellKind.BLOCK
            }
        }
    }

    private fun classifyObstacles(
        frame: Frame,
        g: BoardGeometry,
        occupied: BooleanArray,
        centre: Array<RegionStats>,
        lum: IntArray,
    ): Array<CellKind> {
        val n = g.n
        val textured = BooleanArray(n * n) { i ->
            occupied[i] && cellStats(frame, g, i / n, i % n, 0.7f).sd > TEXTURE_SD
        }
        val parent = IntArray(n * n) { it }
        fun find(i: Int): Int {
            var x = i
            while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x] }
            return x
        }
        for (r in 0 until n) for (c in 0 until n) {
            val i = r * n + c
            if (!textured[i]) continue
            if (c + 1 < n && textured[i + 1] &&
                seamDarkness(lum, frame.width, g, r, c, true) < SEAM_DARKNESS &&
                centre[i].distance(centre[i + 1]) < TILE_COLOUR_DISTANCE
            ) parent[find(i)] = find(i + 1)
            if (r + 1 < n && textured[i + n] &&
                seamDarkness(lum, frame.width, g, r, c, false) < SEAM_DARKNESS &&
                centre[i].distance(centre[i + n]) < TILE_COLOUR_DISTANCE
            ) parent[find(i)] = find(i + n)
        }
        val size = IntArray(n * n)
        for (i in 0 until n * n) size[find(i)]++
        return Array(n * n) { i ->
            when {
                !occupied[i] -> CellKind.EMPTY
                textured[i] && size[find(i)] >= 2 -> CellKind.OBSTACLE
                else -> CellKind.BLOCK
            }
        }
    }
}
