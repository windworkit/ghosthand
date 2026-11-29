package com.ghosthand.app.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.util.Log
import com.ghosthand.app.AutoPlayerService
import com.ghosthand.app.agent.ForegroundTracker
import com.ghosthand.app.game.GameRegistry
import com.ghosthand.app.solver.BoardBits
import com.ghosthand.app.solver.MoveSolver
import com.ghosthand.app.solver.Rules
import com.ghosthand.app.solver.Shape
import com.ghosthand.app.vision.Frame
import com.ghosthand.app.vision.GameFrameAnalyzer
import java.io.File

/**
 * adb-only test hooks (debug builds; the receiver requires android.permission.DUMP):
 *
 *   adb push shot.png /sdcard/Android/data/com.ghosthand.app/files/in/shot.png
 *   adb shell am broadcast -a com.ghosthand.debug.ANALYZE --es name shot.png
 *     -> files/in/shot.png.result.json and a logcat line (tag GhostHandDebug)
 *   adb shell am broadcast -a com.ghosthand.debug.DRAG --ef x1 540 --ef y1 1950 --ef x2 300 --ef y2 1500 --el move_ms 400 --el hold_ms 300
 *   adb shell am broadcast -a com.ghosthand.debug.TAP --ef x 540 --ef y 1800
 *   adb shell am broadcast -a com.ghosthand.debug.FG
 *   adb shell am broadcast -a com.ghosthand.debug.BUNDLE
 */
class DebugCommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        when (intent.action) {
            "com.ghosthand.debug.ANALYZE" -> {
                val pending = goAsync()
                Thread {
                    try { analyze(app, intent) } catch (e: Throwable) { Log.e(TAG, "analyze failed", e) } finally { pending.finish() }
                }.start()
            }
            "com.ghosthand.debug.DRAG" -> {
                val svc = AutoPlayerService.instance ?: return run { Log.w(TAG, "drag: accessibility service not connected") }
                val x1 = intent.getFloatExtra("x1", 0f); val y1 = intent.getFloatExtra("y1", 0f)
                val x2 = intent.getFloatExtra("x2", 0f); val y2 = intent.getFloatExtra("y2", 0f)
                val move = intent.getLongExtra("move_ms", 400L); val hold = intent.getLongExtra("hold_ms", 250L)
                svc.launchDebug {
                    val ok = svc.debugDrag(x1, y1, x2, y2, move, hold)
                    Log.i(TAG, "drag ok=$ok from=$x1,$y1 to=$x2,$y2 move_ms=$move hold_ms=$hold")
                }
            }
            "com.ghosthand.debug.TAP" -> {
                val svc = AutoPlayerService.instance ?: return run { Log.w(TAG, "tap: accessibility service not connected") }
                val x = intent.getFloatExtra("x", 0f); val y = intent.getFloatExtra("y", 0f)
                svc.launchDebug { Log.i(TAG, "tap ok=${svc.debugTap(x, y)} at=$x,$y") }
            }
            "com.ghosthand.debug.FG" -> {
                val fg = ForegroundTracker.current()
                Log.i(TAG, "fg pkg=${fg.packageName} activity=${fg.activity} service=${AutoPlayerService.instance != null}")
            }
            "com.ghosthand.debug.BUNDLE" -> {
                val f = DebugRecorder.bundle(app)
                val dest = File(app.getExternalFilesDir(null), "ghosthand-debug.zip")
                f.copyTo(dest, overwrite = true)
                Log.i(TAG, "bundle path=${dest.absolutePath} bytes=${dest.length()}")
            }
        }
    }

    private fun analyze(ctx: Context, intent: Intent) {
        val dir = File(ctx.getExternalFilesDir(null), "in").apply { mkdirs() }
        val name = intent.getStringExtra("name") ?: "shot.png"
        val file = File(dir, name)
        val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: return run { Log.w(TAG, "analyze: cannot decode $file") }
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        val frame = Frame(bmp.width, bmp.height, px)
        bmp.recycle()
        val profile = GameRegistry.default
        val t0 = System.currentTimeMillis()
        val a = GameFrameAnalyzer(profile).analyze(frame)
        val t1 = System.currentTimeMillis()
        var plan: Any? = null
        if (a.isGameplay) {
            val rules = Rules(profile.clearRules, profile.obstacleRule)
            val p = MoveSolver(rules).solve(BoardBits.fromCodes(a.board!!.n, a.board!!.codes()), a.pieces.map { Shape(it.cells) })
            plan = p.moves.map { listOf(it.piece, it.row, it.col) }
        }
        val t2 = System.currentTimeMillis()
        val json = AnalysisJson.encode(a, mapOf("plan" to plan, "analyze_ms" to (t1 - t0), "solve_ms" to (t2 - t1)))
        File(dir, "$name.result.json").writeText(json)
        Log.i(TAG, "analyze name=$name ms=${t1 - t0}/${t2 - t1} $json")
    }

    companion object { const val TAG = "GhostHandDebug" }
}
