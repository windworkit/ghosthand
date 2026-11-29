package com.ghosthand.app.solver

import com.ghosthand.app.game.ClearRules
import com.ghosthand.app.game.ObstacleRule
import com.ghosthand.app.vision.PieceCell

/** A piece shape as per-row bit masks (bit x = column x of the shape). */
class Shape(val cells: List<PieceCell>) {
    val w: Int = cells.maxOf { it.x } + 1
    val h: Int = cells.maxOf { it.y } + 1
    val rows: IntArray = IntArray(h).also { r -> for (c in cells) r[c.y] = r[c.y] or (1 shl c.x) }
    val size get() = cells.size
}

/**
 * Board as row bit masks: bit c of blocks[r] is a clearable block at (r, c),
 * bit c of obstacles[r] an obstacle tile.
 */
class BoardBits(val n: Int, val blocks: IntArray, val obstacles: IntArray) {
    init { require(n in 2..16) }
    val full: Int get() = (1 shl n) - 1
    fun occupied(r: Int) = blocks[r] or obstacles[r]
    fun isFree(r: Int, c: Int) = (occupied(r) shr c) and 1 == 0

    companion object {
        /** codes: 0 empty, 1 block, 2 obstacle, row-major. */
        fun fromCodes(n: Int, codes: IntArray): BoardBits {
            val b = IntArray(n); val o = IntArray(n)
            for (r in 0 until n) for (c in 0 until n) when (codes[r * n + c]) {
                1 -> b[r] = b[r] or (1 shl c)
                2 -> o[r] = o[r] or (1 shl c)
            }
            return BoardBits(n, b, o)
        }
    }

    fun toCodes(): IntArray = IntArray(n * n) { i ->
        val r = i / n; val c = i % n
        when {
            (blocks[r] shr c) and 1 == 1 -> 1
            (obstacles[r] shr c) and 1 == 1 -> 2
            else -> 0
        }
    }
}

data class Placement(val piece: Int, val row: Int, val col: Int)

data class PlaceResult(val blocks: IntArray, val linesCleared: Int, val clearedRows: Int, val clearedCols: Int, val clearedBoxes: Int)

data class Plan(val moves: List<Placement>, val score: Double, val lines: Int, val placedAll: Boolean)

/** Game rules shared by the planner and by post-drop verification. */
class Rules(val clear: ClearRules, val obstacleRule: ObstacleRule) {

    fun fits(board: BoardBits, shape: Shape, r: Int, c: Int): Boolean {
        if (r < 0 || c < 0 || r + shape.h > board.n || c + shape.w > board.n) return false
        for (i in 0 until shape.h) if (board.occupied(r + i) and (shape.rows[i] shl c) != 0) return false
        return true
    }

    /** Places the shape (must fit) and applies every completed row/column/box at once. */
    fun place(board: BoardBits, shape: Shape, r: Int, c: Int): PlaceResult {
        val n = board.n
        val nb = board.blocks.copyOf()
        for (i in 0 until shape.h) nb[r + i] = nb[r + i] or (shape.rows[i] shl c)
        return clearLines(n, nb, board.obstacles)
    }

    fun clearLines(n: Int, blocks: IntArray, obstacles: IntArray): PlaceResult {
        val full = (1 shl n) - 1
        val src = IntArray(n) { if (obstacleRule == ObstacleRule.COUNTS_AS_FILLED) blocks[it] or obstacles[it] else blocks[it] }
        var rowMask = 0
        if (clear.rows) for (r in 0 until n) if (src[r] == full) rowMask = rowMask or (1 shl r)
        var colMask = 0
        if (clear.columns) {
            var and = full
            for (r in 0 until n) and = and and src[r]
            colMask = and
        }
        val box = clear.boxSize
        val boxClear = ArrayList<Int>()
        if (box > 1 && n % box == 0) {
            val bm = (1 shl box) - 1
            for (br in 0 until n / box) for (bc in 0 until n / box) {
                var ok = true
                for (r in br * box until br * box + box) if ((src[r] shr (bc * box)) and bm != bm) { ok = false; break }
                if (ok) boxClear.add(br * (n / box) + bc)
            }
        }
        val out = blocks.copyOf()
        for (r in 0 until n) {
            if ((rowMask shr r) and 1 == 1) out[r] = 0
            out[r] = out[r] and colMask.inv()
        }
        if (boxClear.isNotEmpty()) {
            val bm = (1 shl box) - 1
            for (k in boxClear) {
                val br = k / (n / box); val bc = k % (n / box)
                for (r in br * box until br * box + box) out[r] = out[r] and (bm shl (bc * box)).inv()
            }
        }
        val rows = Integer.bitCount(rowMask)
        val cols = Integer.bitCount(colMask)
        return PlaceResult(out, rows + cols + boxClear.size, rows, cols, boxClear.size)
    }
}

/**
 * Exhaustive planner over every order and placement of the tray pieces, scored on
 * cleared lines and the shape of the board that is left. Row bit masks keep it
 * fast enough on the phone (about 1.5M leaves for three pieces on an empty 8x8).
 */
class MoveSolver(private val rules: Rules) {

    private val probes: List<Pair<Shape, Double>> = listOf(
        "000102101112202122" to 6.0, // 3x3
        "0010203040" to 4.0, // 1x5
        "0001020304" to 4.0, // 5x1
        "00011011" to 2.0, // 2x2
        "0010200102" to 2.0, // L corners (3x3, 5 cells)
        "0010202122" to 2.0,
        "0001021222" to 2.0,
        "2021220212" to 2.0,
    ).map { (s, wgt) -> Shape(s.chunked(2).map { PieceCell(it[0] - '0', it[1] - '0') }) to wgt }

    fun solve(board: BoardBits, pieces: List<Shape>): Plan {
        val n = board.n
        val stack = Array(pieces.size + 1) { IntArray(n) }
        board.blocks.copyInto(stack[0])
        val obs = board.obstacles
        val used = BooleanArray(pieces.size)
        val cur = ArrayList<Placement>()
        var best: Plan? = null
        val rulesN = n

        fun record(depth: Int, lines: Int, score: Double) {
            if (best == null || score > best!!.score) best = Plan(ArrayList(cur), score, lines, depth == pieces.size)
        }

        fun rec(depth: Int, lines: Int, combo: Int) {
            val blocks = stack[depth]
            if (depth == pieces.size) {
                record(depth, lines, lines * 40.0 + combo * 10.0 + evaluate(rulesN, blocks, obs))
                return
            }
            var placedAny = false
            for (pi in pieces.indices) {
                if (used[pi]) continue
                val s = pieces[pi]
                for (r in 0..n - s.h) for (c in 0..n - s.w) {
                    var ok = true
                    for (i in 0 until s.h) if ((blocks[r + i] or obs[r + i]) and (s.rows[i] shl c) != 0) { ok = false; break }
                    if (!ok) continue
                    placedAny = true
                    val next = stack[depth + 1]
                    blocks.copyInto(next)
                    for (i in 0 until s.h) next[r + i] = next[r + i] or (s.rows[i] shl c)
                    val res = rules.clearLines(n, next, obs)
                    res.blocks.copyInto(next)
                    used[pi] = true
                    cur.add(Placement(pi, r, c))
                    rec(depth + 1, lines + res.linesCleared, combo + res.linesCleared * res.linesCleared)
                    cur.removeAt(cur.size - 1)
                    used[pi] = false
                }
            }
            if (!placedAny) {
                record(depth, lines, lines * 40.0 + evaluate(rulesN, blocks, obs) - 1000.0 * (pieces.size - depth))
            }
        }
        rec(0, 0, 0)
        return best ?: Plan(emptyList(), Double.NEGATIVE_INFINITY, 0, pieces.isEmpty())
    }

    /** Board quality: free space, few holes, short empty perimeter, room for big pieces. */
    fun evaluate(n: Int, blocks: IntArray, obstacles: IntArray): Double {
        val full = (1 shl n) - 1
        val occ = IntArray(n) { blocks[it] or obstacles[it] }
        val e = IntArray(n) { occ[it].inv() and full }
        var empty = 0; var holes = 0; var perim = 0
        for (r in 0 until n) {
            val up = if (r == 0) full else occ[r - 1]
            val down = if (r == n - 1) full else occ[r + 1]
            val left = ((occ[r] shl 1) or 1) and full
            val right = (occ[r] shr 1) or (1 shl (n - 1))
            val er = e[r]
            empty += Integer.bitCount(er)
            holes += Integer.bitCount(er and up and down and left and right)
            perim += Integer.bitCount(er and up) + Integer.bitCount(er and down) +
                Integer.bitCount(er and left) + Integer.bitCount(er and right)
        }
        var fit = 0.0
        for ((shape, wgt) in probes) if (anyFit(n, e, shape)) fit += wgt
        return empty - holes * 6.0 - perim * 0.6 + fit * 3.0
    }

    private fun anyFit(n: Int, e: IntArray, s: Shape): Boolean {
        for (r in 0..n - s.h) {
            var cols = -1
            for (i in 0 until s.h) {
                val m = s.rows[i]
                var x = 0
                var mm = m
                var rowOk = e[r + i]
                var acc = -1
                while (mm != 0) {
                    if (mm and 1 == 1) acc = acc and (rowOk shr x)
                    mm = mm ushr 1; x++
                }
                cols = cols and acc
                if (cols == 0) break
            }
            if (cols and ((1 shl (n - s.w + 1)) - 1) != 0) return true
        }
        return false
    }
}
