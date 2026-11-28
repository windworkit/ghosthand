package com.ghosthand.app.debug

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.content.FileProvider
import com.ghosthand.app.BuildConfig
import com.ghosthand.app.agent.FrameRecorder
import com.ghosthand.app.vision.CellKind
import com.ghosthand.app.vision.Frame
import com.ghosthand.app.vision.FrameAnalysis
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Debug builds: writes every analysed decision frame as PNG (raw, usable as a
 * test fixture), JSON (what vision read and what the agent decided) and an
 * annotated JPEG overlay into getExternalFilesDir("debug")/session_<time>/.
 * Pull with: adb pull /sdcard/Android/data/com.ghosthand.app/files/debug
 */
class DebugRecorder private constructor(private val dir: File) : FrameRecorder {
    private val executor = Executors.newSingleThreadExecutor()
    private val pending = AtomicInteger(0)
    private val counter = AtomicInteger(0)

    override fun record(tag: String, frame: Frame, analysis: FrameAnalysis?, extra: Map<String, Any?>) {
        if (pending.get() > MAX_PENDING) return // never let recording slow the agent down
        val n = counter.incrementAndGet()
        if (n > MAX_FRAMES) return
        pending.incrementAndGet()
        executor.execute {
            try {
                val base = File(dir, "%04d_%s".format(n, tag))
                val bmp = Bitmap.createBitmap(frame.argb, frame.width, frame.height, Bitmap.Config.ARGB_8888)
                FileOutputStream("$base.png").use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                File("$base.json").writeText(AnalysisJson.encode(analysis, extra + mapOf("tag" to tag, "w" to frame.width, "h" to frame.height)))
                val ov = bmp.copy(Bitmap.Config.ARGB_8888, true)
                bmp.recycle()
                drawOverlay(ov, analysis, extra)
                FileOutputStream("${base}_overlay.jpg").use { ov.compress(Bitmap.CompressFormat.JPEG, 80, it) }
                ov.recycle()
            } catch (e: Throwable) {
                android.util.Log.w("GhostHandDebug", "record failed", e)
            } finally {
                pending.decrementAndGet()
            }
        }
    }

    fun close() { executor.shutdown() }

    private fun drawOverlay(bmp: Bitmap, a: FrameAnalysis?, extra: Map<String, Any?>) {
        val c = Canvas(bmp)
        val line = Paint().apply { color = Color.CYAN; strokeWidth = 2f; style = Paint.Style.STROKE }
        val fill = Paint().apply { style = Paint.Style.FILL }
        val txt = Paint().apply { color = Color.WHITE; textSize = 34f; setShadowLayer(4f, 0f, 0f, Color.BLACK) }
        val g = a?.geometry
        if (g != null) {
            for (i in 0..g.n) {
                c.drawLine(g.x0 + i * g.pitch, g.y0, g.x0 + i * g.pitch, g.bottom, line)
                c.drawLine(g.x0, g.y0 + i * g.pitch, g.right, g.y0 + i * g.pitch, line)
            }
            a.board?.let { b ->
                for (r in 0 until b.n) for (col in 0 until b.n) {
                    val k = b[r, col]
                    if (k == CellKind.EMPTY) continue
                    fill.color = if (k == CellKind.OBSTACLE) 0x66FF2020 else 0x5520FF20
                    val x = g.x0 + col * g.pitch; val y = g.y0 + r * g.pitch
                    c.drawRect(x + 8, y + 8, x + g.pitch - 8, y + g.pitch - 8, fill)
                }
            }
        }
        a?.tray?.pieces?.forEach { p ->
            val box = Paint().apply { color = Color.YELLOW; strokeWidth = 3f; style = Paint.Style.STROKE }
            c.drawRect(p.left.toFloat(), p.top.toFloat(), p.right.toFloat(), p.bottom.toFloat(), box)
            c.drawText("${p.slot}:${p.w}x${p.h}", p.left.toFloat(), p.top - 8f, txt)
        }
        fun point(key: String, colour: Int) {
            val v = extra[key] as? List<*> ?: return
            val x = (v.getOrNull(0) as? Number)?.toFloat() ?: return
            val y = (v.getOrNull(1) as? Number)?.toFloat() ?: return
            val pp = Paint().apply { color = colour; strokeWidth = 4f; style = Paint.Style.STROKE }
            c.drawCircle(x, y, 22f, pp)
            c.drawText(key, x + 26, y, txt)
        }
        point("target", Color.MAGENTA)
        point("anchor", Color.GREEN)
        point("finger", Color.RED)
        point("down", Color.YELLOW)
        a?.problem?.let { c.drawText("problem: $it", 20f, 60f, txt) }
    }

    companion object {
        private const val MAX_PENDING = 6
        private const val MAX_FRAMES = 4000
        private const val KEEP_SESSIONS = 6

        fun enabled(ctx: Context): Boolean =
            BuildConfig.DEBUG || ctx.getSharedPreferences("ghosthand_agent", Context.MODE_PRIVATE).getBoolean("debug_recorder", false)

        fun root(ctx: Context): File = File(ctx.getExternalFilesDir(null), "debug").apply { mkdirs() }

        fun start(ctx: Context): DebugRecorder {
            val root = root(ctx)
            root.listFiles { f -> f.isDirectory && f.name.startsWith("session_") }
                ?.sortedByDescending { it.name }?.drop(KEEP_SESSIONS - 1)?.forEach { it.deleteRecursively() }
            val name = "session_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            return DebugRecorder(File(root, name).apply { mkdirs() })
        }

        /** Zips the newest sessions (JSON + overlays, plus PNGs of the newest session). */
        fun bundle(ctx: Context): File {
            val out = File(ctx.cacheDir, "ghosthand-debug.zip")
            val sessions = root(ctx).listFiles { f -> f.isDirectory }?.sortedByDescending { it.name } ?: emptyList()
            ZipOutputStream(FileOutputStream(out)).use { zip ->
                sessions.take(3).forEachIndexed { i, s ->
                    s.listFiles()?.sortedBy { it.name }?.forEach { f ->
                        if (f.extension == "png" && i > 0) return@forEach
                        zip.putNextEntry(ZipEntry("${s.name}/${f.name}"))
                        f.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            }
            return out
        }

        fun shareIntent(ctx: Context): Intent {
            val file = bundle(ctx)
            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
            return Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }
}
