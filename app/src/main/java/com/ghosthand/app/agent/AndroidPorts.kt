package com.ghosthand.app.agent

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityWindowInfo
import com.ghosthand.app.vision.Frame
import com.ghosthand.app.vision.Ocr
import com.ghosthand.app.vision.OcrWord
import kotlinx.coroutines.delay

/**
 * Foreground activity as reported by TYPE_WINDOW_STATE_CHANGED events. Only real
 * activities update it (dialogs, toasts, the keyboard and GhostHand's own overlay
 * windows do not), so an ad SDK activity inside the game package is visible as
 * a different activity.
 */
object ForegroundTracker : ForegroundSource {
    @Volatile private var state = ForegroundState(null, null, 0L)
    private val activityCache = HashMap<String, Boolean>()
    private val lastActivity = HashMap<String, String>()
    @Volatile var service: AccessibilityService? = null
    @Volatile private var lastPollMs = 0L

    fun onWindowStateChanged(ctx: Context, pkg: String?, cls: String?) {
        if (pkg.isNullOrBlank()) return
        val isActivity = cls != null && synchronized(activityCache) {
            activityCache.getOrPut("$pkg/$cls") {
                runCatching { ctx.packageManager.getActivityInfo(ComponentName(pkg, cls), PackageManager.MATCH_ALL); true }
                    .getOrDefault(false)
            }
        }
        if (!isActivity) return
        synchronized(lastActivity) { lastActivity[pkg] = cls!! }
        set(pkg, cls, "event")
    }

    private fun set(pkg: String, cls: String?, via: String) {
        val prev = state
        if (prev.packageName != pkg || prev.activity != cls) {
            state = ForegroundState(pkg, cls, SystemClock.elapsedRealtime())
            Log.i(AgentLog.TAG, AgentLog.format("fg", arrayOf("pkg" to pkg, "activity" to cls, "via" to via)))
        }
    }

    /**
     * Returning to an already-resumed activity (e.g. from Recents) sends no window-state event on
     * Samsung, so also ask the window list which application window is focused. The activity is
     * the last one seen for that package (null if never seen, which the agent treats as unknown).
     */
    private fun poll() {
        val svc = service ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - lastPollMs < 400) return
        lastPollMs = now
        val pkg = runCatching {
            val wins = svc.windows
            val app = wins.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused }
                ?: wins.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive }
            app?.root?.packageName?.toString()
        }.getOrNull() ?: return
        if (pkg == state.packageName) return
        val cls = synchronized(lastActivity) { lastActivity[pkg] }
        set(pkg, cls, "windows")
    }

    override fun current(): ForegroundState { poll(); return state }
}

object LogcatAgentLog : AgentLog {
    override fun event(ev: String, vararg kv: Pair<String, Any?>) {
        Log.i(AgentLog.TAG, AgentLog.format(ev, kv))
    }
}

object SystemClockPort : Clock {
    override fun now(): Long = SystemClock.elapsedRealtime()
    override suspend fun sleep(ms: Long) = delay(ms)
}

class PrefsStore(ctx: Context) : KeyValueStore {
    private val prefs = ctx.getSharedPreferences("ghosthand_agent", Context.MODE_PRIVATE)
    override fun get(key: String): String? = prefs.getString(key, null)
    override fun put(key: String, value: String) { prefs.edit().putString(key, value).apply() }
}

/** ML Kit OCR on a downscaled copy of the frame (menus only). */
class OcrTextReader(private val ocr: Ocr) : TextReader {
    override suspend fun read(frame: Frame): List<OcrWord> {
        val full = Bitmap.createBitmap(frame.argb, frame.width, frame.height, Bitmap.Config.ARGB_8888)
        val scale = minOf(1f, 900f / frame.width)
        val bmp = if (scale < 1f) {
            Bitmap.createScaledBitmap(full, (frame.width * scale).toInt(), (frame.height * scale).toInt(), true)
                .also { full.recycle() }
        } else full
        return try { ocr.recognize(bmp).lines } finally { bmp.recycle() }
    }
}
