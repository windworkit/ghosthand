package com.ghosthand.app.agent

import android.graphics.Bitmap
import android.os.SystemClock
import com.ghosthand.app.solver.Pour
import com.ghosthand.app.solver.WaterSortSolver
import com.ghosthand.app.vision.Ocr
import com.ghosthand.app.vision.OcrWord
import com.ghosthand.app.vision.WaterBoard
import com.ghosthand.app.vision.WaterSortReader
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.abs
import kotlin.math.roundToInt

internal class WaterSortPlayer(
    private val ocr: Ocr,
    private val motor: Motor,
    private val canAct: () -> Boolean,
    private val status: (String) -> Unit
) {
    private data class Plan(val board: WaterBoard, val pours: ArrayDeque<Pour>)
    private data class Pending(val expected: WaterBoard, val deadline: Long)

    private var candidate: WaterBoard? = null
    private var plan: Plan? = null
    private var pending: Pending? = null
    private var failed: WaterBoard? = null
    private var completionCandidate: OcrWord? = null
    private var solved = false
    private var awaitingNextBoard = false
    private var stopped = false
    private var frameObservedAt = 0L

    suspend fun step(frame: Bitmap) {
        frameObservedAt = SystemClock.elapsedRealtime()
        if (stopped) {
            status("Water Sort: restart Smart Play after checking the board")
            return
        }
        val reading = read(frame)
        if (reading == null) {
            candidate = null
            if ((solved || pending?.expected?.isSolved() == true) && handleCompletion(frame)) return
            val move = pending
            if (move != null && SystemClock.elapsedRealtime() > move.deadline) {
                stop("Water Sort: pour could not be verified")
            } else if (!awaitingNextBoard) {
                status("Water Sort: waiting for clear, upright tubes")
            }
            return
        }
        val previous = candidate
        candidate = reading
        if (previous == null || !reading.matches(previous.stacks, previous)) return

        val move = pending
        if (move != null) {
            if (!reading.matches(move.expected.stacks, move.expected)) {
                if (SystemClock.elapsedRealtime() > move.deadline) stop("Water Sort: pour did not match the plan")
                return
            }
            pending = null
        }
        if (reading.isSolved()) {
            if (!awaitingNextBoard) {
                solved = true
                status("Water Sort: level sorted")
                handleCompletion(frame)
            }
            return
        }
        completionCandidate = null
        if (awaitingNextBoard || solved) {
            awaitingNextBoard = false
            solved = false
            plan = null
        }
        val failedBoard = failed
        if (failedBoard != null && reading.matches(failedBoard.stacks, failedBoard)) return
        val hud = ocr.recognize(frame).lines.filter { it.y < 0.35f }.map { it.text.trim().lowercase() }
        if (hud.none { LEVEL.containsMatchIn(it) } || hud.none { MOVES.containsMatchIn(it) }) {
            status("Water Sort: open a Classic level")
            return
        }
        var active = plan
        if (active == null || !reading.matches(active.board.stacks, active.board)) {
            status("Water Sort: solving ${reading.tubes.size} tubes")
            val context = currentCoroutineContext()
            val deadline = SystemClock.elapsedRealtime() + 1100
            when (val result = WaterSortSolver.solve(reading.stacks, maxStates = 32_000) {
                !context.isActive || !canAct() || SystemClock.elapsedRealtime() > deadline
            }) {
                is WaterSortSolver.Result.Plan -> {
                    active = Plan(reading, ArrayDeque(result.pours))
                    plan = active
                }
                WaterSortSolver.Result.NoSolution, WaterSortSolver.Result.SearchLimit -> {
                    if (canAct()) {
                        failed = reading
                        status(if (result == WaterSortSolver.Result.NoSolution) {
                            "Water Sort: no legal solution for this board"
                        } else "Water Sort: search limit reached")
                    }
                    return
                }
            }
            // A later frame must still show the solved input before using the plan.
            return
        }

        val pour = active.pours.firstOrNull() ?: return
        val expected = WaterSortSolver.apply(active.board.stacks, pour) ?: run {
            plan = null
            return
        }
        if (!ready(frame)) return
        status("Water Sort: pour ${pour.from + 1} → ${pour.to + 1}")
        val source = reading.tubes[pour.from]
        val target = reading.tubes[pour.to]
        if (!motor.tapExact(source.x, source.y)) {
            stop("Water Sort: source tap interrupted")
            return
        }
        delay(150)
        if (!ready(frame) || !motor.tapExact(target.x, target.y)) {
            stop("Water Sort: destination tap interrupted")
            return
        }

        val expectedBoard = active.board.copy(stacks = expected)
        plan = active.copy(board = expectedBoard)
        active.pours.removeFirst()
        pending = Pending(expectedBoard, SystemClock.elapsedRealtime() + 5_000)
        candidate = null
        delay(750)
    }

    private fun ready(frame: Bitmap): Boolean =
        canAct() && SystemClock.elapsedRealtime() - frameObservedAt <= 1_100 &&
            motor.isFrameFresh() && motor.isFrameAligned(frame.width, frame.height)

    private fun stop(text: String) {
        stopped = true
        status(text)
    }

    private fun WaterBoard.isSolved(): Boolean = stacks.all { stack ->
        stack.isEmpty() || (stack.size == WaterSortSolver.CAPACITY && stack.all { it == stack[0] })
    }

    private suspend fun handleCompletion(frame: Bitmap): Boolean {
        if (awaitingNextBoard) return false
        val recognized = ocr.recognize(frame)
        val hasWin = recognized.lines.any {
            it.y in 0.20f..0.72f && WIN.containsMatchIn(it.text.lowercase().trim())
        }
        val button = if (hasWin) recognized.lines.filter {
            it.x in 0.22f..0.78f && it.y in 0.35f..0.85f &&
                it.text.trim().lowercase().trimEnd('!', '.', '›', '>').trim() in NEXT
        }.singleOrNull() else null
        val previous = completionCandidate
        completionCandidate = button
        if (button == null) return false
        if (previous != null && previous.text == button.text &&
            abs(previous.x - button.x) < 0.025f && abs(previous.y - button.y) < 0.025f &&
            ready(frame) && motor.tapExact(button.x, button.y)
        ) {
            awaitingNextBoard = true
            plan = null
            pending = null
            candidate = null
            completionCandidate = null
            status("Water Sort: waiting for the next level")
            delay(950)
        }
        return true
    }

    private fun read(frame: Bitmap): WaterBoard? {
        val width = minOf(360, frame.width)
        val height = (frame.height * (width.toFloat() / frame.width)).roundToInt()
        val scaled = Bitmap.createScaledBitmap(frame, width, height, true)
        try {
            val pixels = IntArray(width * height)
            scaled.getPixels(pixels, 0, width, 0, 0, width, height)
            return WaterSortReader.read(pixels, width, height)
        } finally {
            if (scaled !== frame) scaled.recycle()
        }
    }

    companion object {
        private val WIN = Regex("^\\s*(level\\s*(?:[0-9]+\\s*)?(?:complete[d]?|cleared|passed)|you win|well done)[.!]*\\s*$")
        private val LEVEL = Regex("\\b(classic|level)[ :#]*[0-9]+\\b")
        private val MOVES = Regex("\\bmoves[ :]*[0-9]+\\b")
        private val NEXT = setOf("next", "next level", "continue")

        fun supports(packageName: String?): Boolean = packageName == "com.playspare.watersort3d"
    }
}
