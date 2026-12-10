package com.ghosthand.app.solver

import java.util.PriorityQueue

internal data class Pour(val from: Int, val to: Int)

/** Tube entries run from bottom to top. Colors are positive, with zero reserved for empty. */
internal object WaterSortSolver {
    const val CAPACITY = 4

    sealed interface Result {
        data class Plan(val pours: List<Pour>) : Result
        data object NoSolution : Result
        data object SearchLimit : Result
    }

    fun apply(board: List<List<Int>>, move: Pour): List<List<Int>>? {
        val source = board[move.from]
        val target = board[move.to]
        val color = source.lastOrNull() ?: return null
        if (move.from == move.to || target.size >= CAPACITY ||
            (target.isNotEmpty() && target.last() != color)
        ) return null
        val amount = minOf(source.asReversed().takeWhile { it == color }.size, CAPACITY - target.size)
        return board.toMutableList().apply {
            this[move.from] = source.dropLast(amount)
            this[move.to] = target + source.takeLast(amount)
        }
    }

    fun solve(
        board: List<List<Int>>,
        maxStates: Int = 60_000,
        shouldStop: () -> Boolean = { false }
    ): Result {
        if (board.any { it.size > CAPACITY } || board.flatten().any { it !in 1..31 } ||
            board.flatten().groupingBy { it }.eachCount().values.any { it != CAPACITY }
        ) return Result.NoSolution

        val initial = board.map { tube -> tube.foldRight(0) { color, stack -> (stack shl BITS) or color } }
            .toIntArray()
        val queue = PriorityQueue<Node>(compareBy<Node> { it.priority }.thenByDescending { it.depth })
        val visited = HashSet<List<Int>>()
        visited += initial.sorted()
        queue += Node(initial, null, null, 0)
        while (queue.isNotEmpty()) {
            if (shouldStop()) return Result.SearchLimit
            val node = queue.remove()
            if (node.unsorted == 0) {
                return Result.Plan(generateSequence(node) { it.parent }.mapNotNull { it.pour }.toList().asReversed())
            }
            val tubes = node.tubes
            val counts = IntArray(tubes.size) { size(tubes[it]) }
            val tops = IntArray(tubes.size) { index ->
                if (counts[index] == 0) 0 else (tubes[index] shr ((counts[index] - 1) * BITS)) and MASK
            }
            for (from in tubes.indices) {
                val height = counts[from]
                if (height == 0 || complete(tubes[from])) continue
                val color = tops[from]
                var run = 1
                while (run < height && (tubes[from] shr ((height - run - 1) * BITS)) and MASK == color) run++
                val tried = HashSet<Int>()
                for (to in tubes.indices) {
                    val target = counts[to]
                    if (from == to || target == CAPACITY || (target != 0 && tops[to] != color)) continue
                    // Moving a whole one-color tube to an empty tube only permutes positions.
                    if ((target == 0 && run == height) || !tried.add(tubes[to])) continue
                    val amount = minOf(run, CAPACITY - target)
                    val next = tubes.copyOf()
                    val remainingBits = (height - amount) * BITS
                    next[from] = tubes[from] and ((1 shl remainingBits) - 1)
                    next[to] = tubes[to] or ((tubes[from] shr remainingBits) shl (target * BITS))
                    if (!visited.add(next.sorted())) continue
                    if (visited.size > maxStates) return Result.SearchLimit
                    queue += Node(next, node, Pour(from, to), node.depth + 1)
                }
            }
        }
        return Result.NoSolution
    }

    private const val BITS = 5
    private const val MASK = (1 shl BITS) - 1

    private fun size(tube: Int): Int =
        (Int.SIZE_BITS - Integer.numberOfLeadingZeros(tube) + BITS - 1) / BITS

    private fun complete(tube: Int): Boolean {
        val color = tube and MASK
        return tube == color * (1 + (1 shl BITS) + (1 shl (2 * BITS)) + (1 shl (3 * BITS)))
    }

    private class Node(val tubes: IntArray, val parent: Node?, val pour: Pour?, val depth: Int) {
        val unsorted = tubes.count { !complete(it) }
        val priority = depth + 5 * unsorted + 7 * tubes.sumOf { tube ->
            var stack = tube
            var changes = 0
            while (stack > MASK) {
                if ((stack and MASK) != ((stack shr BITS) and MASK)) changes++
                stack = stack shr BITS
            }
            changes
        }
    }
}
