package com.ghosthand.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.accessibility.AccessibilityEvent
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.ghosthand.app.agent.Agent
import com.ghosthand.app.agent.AdSentinel
import com.ghosthand.app.agent.AgentBus
import com.ghosthand.app.agent.AgentCaptureService
import com.ghosthand.app.agent.Motor
import com.ghosthand.app.agent.PixelFlow
import com.ghosthand.app.agent.PixelFlowTiming
import com.ghosthand.app.agent.TapBurst
import com.ghosthand.app.agent.WaterSortPlayer
import com.ghosthand.app.vision.Ocr
import com.ghosthand.app.vision.ScreenClassifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.yield
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlin.random.Random

class AutoPlayerService : AccessibilityService() {

    data class PickOutcome(val session: Int, val x: Float, val y: Float)

    companion object {
        // Down and up must fall into different frames of the game: 40 ms covers one that draws 30 a second.
        // The same for up and the next down, at 60 a second.
        private const val LIFT_MS = 20L
        private val PILL_PREFIX = Regex("^(Level \\d+|Pixel Flow): ")

        var instance: AutoPlayerService? = null
            private set

        val isRunning = MutableStateFlow(false)
        val paused = MutableStateFlow(false)
        val statusText = MutableStateFlow("Idle — nothing playing")
        private val pickResult = MutableStateFlow<PickOutcome?>(null)
        private var pickSession = 0

        suspend fun awaitPick(session: Int): PickOutcome =
            pickResult.filterNotNull().first { it.session == session }
    }

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var playJob: Job? = null

    // Pixel Flow build only. The thread that reads, decides and taps does nothing else, and goes before
    // drawing and planning; saving pictures goes after everything.
    private val decider = lazy { thread("pixelflow-play", Process.THREAD_PRIORITY_URGENT_DISPLAY) }
    private val recorder = lazy { thread("pixelflow-record", 5) }
    private fun thread(name: String, priority: Int) = Executors.newSingleThreadExecutor { r ->
        Thread({ runCatching { Process.setThreadPriority(priority) }; r.run() }, name).apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private var activePickSession: Int? = null
    override fun onServiceConnected() {
        super.onServiceConnected(); instance = this
        if (PixelFlow.build) {
            owners.clear()
            getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, main)
        }
    }

    // An event can belong to a transient system window. Its package can remain
    // the last event sender indefinitely after the game regains focus.
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Ad SDKs open their own activity inside the game's package. Remember which class is up.
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            event.packageName != com.ghosthand.app.agent.PixelFlow.PACKAGE) return
        val name = event.className?.toString() ?: return
        if (!name.startsWith("android.")) gameWindowClass = name
        if (PixelFlow.isAdWindow(gameWindowClass) && !paused.value) hideGamePill(true)
    }

    @Volatile private var gameWindowClass: String? = null
    /** The one game a side-by-side test build plays. */
    private val soloGame = when {
        BuildConfig.APPLICATION_ID.endsWith(".jellytest") -> com.ghosthand.app.agent.JellyPlayer.PACKAGE
        com.ghosthand.app.agent.PixelFlow.build -> com.ghosthand.app.agent.PixelFlow.PACKAGE
        else -> null
    }

    @Volatile private var lastJellyWindowId = -1

    /**
     * Pixel Flow build: which package an app window belongs to. A window id is never reused and its owner
     * never changes, so only the first look at a window has to ask the app itself (that call waits for the
     * game's UI thread). WHICH window is in front is still asked every time: getWindows() is answered from
     * Android's own cache, which it drops on every window event.
     */
    private val owners = ConcurrentHashMap<Int, String>()
    private fun remember(window: AccessibilityWindowInfo, owner: String?) {
        if (!PixelFlow.build || owner == null || window.id < 0 || window.type != AccessibilityWindowInfo.TYPE_APPLICATION) return
        if (owners.size > 64) owners.clear()
        owners[window.id] = owner
    }
    @Volatile private var tipCheckedAt = 0L
    private fun tipDue(): Boolean {
        if (!PixelFlow.build) return true
        val now = SystemClock.elapsedRealtime()
        return (now - tipCheckedAt > 500).also { if (it) tipCheckedAt = now }
    }

    @Suppress("DEPRECATION")
    private fun currentForegroundPackage(tap: Point? = null): String? {
        val interactive = windows
        try {
            // Android returns windows in descending layer order. Prefer input
            // focus to accessibility focus, which can move when the pill updates.
            val candidates = interactive.filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
            val foreground = candidates.firstOrNull { it.isFocused }
                ?: candidates.firstOrNull { it.isActive }
                ?: return null
            if (foreground.type == AccessibilityWindowInfo.TYPE_SYSTEM &&
                soloGame != null && !paused.value
            ) {
                val game = candidates.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                if (game != null && game.belongsToJelly()) {
                    val systemRoot = if (tipDue()) foreground.root else null
                    if (systemRoot != null) {
                        try {
                            if (systemRoot.packageName in setOf("android", "com.android.systemui")) {
                                dismissImmersiveTip(systemRoot)
                            }
                        } finally { systemRoot.recycle() }
                    }
                    // A compact status panel can retain input focus without
                    // covering the playing area. Check every higher window
                    // again at the actual gesture coordinate.
                    val bounds = Rect().also(game::getBoundsInScreen)
                    val higher = interactive.takeWhile { it.id != game.id }
                    val clear = higher.all { window ->
                        val covered = Rect().also(window::getBoundsInScreen)
                        !covered.isEmpty && covered.height() < bounds.height() / 4 &&
                            (tap == null || !covered.contains(tap.x, tap.y))
                    }
                    return if (clear) soloGame else null
                }
            }
            owners[foreground.id]?.let { owner ->
                lastJellyWindowId = if (owner == soloGame) foreground.id else -1
                return owner
            }
            val root = foreground.root ?: return null
            return try {
                val owner = root.packageName?.toString()
                remember(foreground, owner)
                if (foreground.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                    lastJellyWindowId = if (owner != null && owner == (soloGame ?: com.ghosthand.app.agent.JellyPlayer.PACKAGE)) foreground.id else -1
                }
                owner
            } finally { root.recycle() }
        } finally {
            interactive.forEach { it.recycle() }
        }
    }

    @Suppress("DEPRECATION")
    private fun AccessibilityWindowInfo.belongsToJelly(): Boolean {
        owners[id]?.let { return it == soloGame }
        val node = root ?: return id == lastJellyWindowId
        remember(this, node.packageName?.toString())
        return try { node.packageName == (soloGame ?: com.ghosthand.app.agent.JellyPlayer.PACKAGE) }
        finally { node.recycle() }
    }

    @Suppress("DEPRECATION")
    private fun dismissImmersiveTip(root: AccessibilityNodeInfo) {
        // This is Android's first-use full-screen navigation tutorial. Its
        // distinctive title resource guards the otherwise generic OK button.
        val titles = root.findAccessibilityNodeInfosByViewId("android:id/immersive_cling_title")
        val isTip = titles.any { it.isVisibleToUser }
        titles.forEach { it.recycle() }
        if (!isTip) return
        val buttons = root.findAccessibilityNodeInfosByViewId("android:id/ok")
        try {
            buttons.singleOrNull { it.isVisibleToUser && it.isEnabled && it.isClickable }
                ?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } finally { buttons.forEach { it.recycle() } }
    }

    override fun onInterrupt() { stop() }

    override fun onDestroy() {
        instance = null
        stopCaptureService()
        runCatching { crossFrame?.let { wm().removeView(it) } }
        runCatching { pillFrame?.let { wm().removeView(it) } }
        crossFrame = null; pillFrame = null
        gameLabel?.let { runCatching { wm().removeView(it) } }
        gameLabel = null; AgentBus.pill = null
        scope.cancel()
        if (PixelFlow.build) runCatching { getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener) }
        listOf(decider, recorder).forEach { if (it.isInitialized()) it.value.close() }
        super.onDestroy()
    }

    fun play(script: Script) {
        if (isRunning.value || script.steps.isEmpty()) return
        isRunning.value = true
        paused.value = false
                statusText.value = "Starting… build ${BuildConfig.GIT_SHA}"
        main.post { showPill(script.keepAwake) }
        playJob = scope.launch {
            try {
                val passes = if (script.repeats <= 0) -1 else script.repeats
                var pass = 0
                while (isActive && (passes < 0 || pass < passes)) {
                    runPass(script, pass, passes)
                    pass++
                }
                statusText.value = "Finished — $pass pass(es) complete"
            } catch (e: CancellationException) {
                statusText.value = "Stopped"
                throw e
            } finally {
                isRunning.value = false
                paused.value = false
                main.post { hidePill() }
            }
        }
    }

    private fun stopCaptureService() {
        runCatching { stopService(Intent(this, AgentCaptureService::class.java)) }
    }

    fun stop() {
        playJob?.cancel()
        // Smart Play owns the screen-capture session. Stopping automation must
        // also stop the foreground projection service so it does not keep
        // recording the screen after the user has pressed Stop.
        stopCaptureService()
    }

    /** Short labels of small, visible controls in the app window, for an ad's own close button. */
    @Suppress("DEPRECATION")
    private fun closeLabels(): List<com.ghosthand.app.agent.PfControl> {
        val out = ArrayList<com.ghosthand.app.agent.PfControl>()
        val (w, h) = screen()
        var budget = 400
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 30 || budget-- <= 0) return
            val label = (n.contentDescription ?: n.text)?.toString()
            if (label != null && label.length <= 30 && n.isVisibleToUser) {
                val r = Rect().also(n::getBoundsInScreen)
                if (!r.isEmpty) out += com.ghosthand.app.agent.PfControl(label, r.exactCenterX() / w, r.exactCenterY() / h, r.width().toFloat() / w, r.height().toFloat() / h)
            }
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        runCatching { walk(rootInActiveWindow, 0) }
        return out
    }

    /** Keeps a few screens on the phone, so an unfamiliar one can be looked at later. */
    private val report by lazy { PixelFlowReport(applicationContext) }

    private fun recordFrame(kind: String, frame: android.graphics.Bitmap) {
        if (!BuildConfig.DEBUG && !com.ghosthand.app.agent.PixelFlow.build) return
        // Every waiting picture holds a whole frame. The one-a-second pictures can be skipped.
        if (PixelFlow.build && kind == "tick" && recording.get() > 0) return
        recording.incrementAndGet()
        scope.launch(if (PixelFlow.build) recorder.value else Dispatchers.IO) {
            runCatching { report.add(kind, frame) }.onFailure { android.util.Log.w("GhostHandPixelFlow", "report", it) }
            if (kind == "tick") return@launch
            runCatching {
                val dir = java.io.File(getExternalFilesDir(null), "pixelflow").apply { mkdirs() }
                dir.listFiles()?.sortedBy { it.lastModified() }?.dropLast(59)?.forEach { it.delete() }
                // The phone's own log is gone after a restart, so a lost try keeps its decisions beside its picture.
                if (kind == "loss" || kind == "stuck") java.io.File(dir, "${System.currentTimeMillis()}-$kind.txt").writeText(com.ghosthand.app.agent.PixelFlowLog.text())
                java.io.File(dir, "${System.currentTimeMillis()}-$kind.png").outputStream().use {
                    frame.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
            }
        }.invokeOnCompletion { recording.decrementAndGet() }
    }
    private val recording = AtomicInteger()

    /** Cancel automation after projection has already ended; do not stop the
     * capture service again from inside its own shutdown callback. */
    fun onCaptureStopped() {
        playJob?.cancel()
    }

    fun togglePause() {
        paused.value = !paused.value
        statusText.value = if (paused.value) "Paused — resume from the pill" else "Running…"
        main.post { pillPauseBtn?.text = if (paused.value) "\u25B6" else "\u275A\u275A"; hideGamePill(false) }
    }

    private suspend fun runPass(s: Script, pass: Int, passes: Int) {
        val steps = s.steps
        val (endOf, startOf) = matchBrackets(steps)
        val loopStack = ArrayDeque<IntArray>()
        var i = 0
        while (i < steps.size && kotlin.coroutines.coroutineContext.isActive) {
            while (paused.value && kotlin.coroutines.coroutineContext.isActive) delay(200)
            val st = steps[i]
            val passTag = if (passes < 0) "P${pass + 1}" else "P${pass + 1}/$passes"
            statusText.value = "$passTag · S${i + 1} ${describe(st)}"
            main.post { pillLabel?.text = "$passTag·S${i + 1}" }
            when (st) {
                is Step.LoopStart -> {
                    val top = loopStack.lastOrNull()
                    if (top != null && top[0] == i) {
                        if (top[1] == Int.MAX_VALUE) i++
                        else if (--top[1] > 0) i++
                        else { loopStack.removeLast(); i = (endOf[i] ?: steps.lastIndex) + 1 }
                    } else {
                        loopStack.addLast(intArrayOf(i, if (st.times <= 0) Int.MAX_VALUE else st.times))
                        i++
                    }
                }
                is Step.LoopEnd -> {
                    val back = startOf[i]
                    if (back == null) i++ else i = back
                    delay(2); yield()
                }
                is Step.Tap       -> { doTap(s, st.x, st.y, 46 + rnd(38)); dwell() }
                is Step.LongPress -> { doTap(s, st.x, st.y, st.ms.coerceAtLeast(280)); dwell() }
                is Step.Swipe     -> { doSwipe(s, st); dwell() }
                is Step.Wait      -> delay((st.ms + rnd2(-s.jitterMs, s.jitterMs)).coerceAtLeast(30))
            }
            yield()
        }
    }

    private fun matchBrackets(steps: List<Step>): Pair<Map<Int, Int>, Map<Int, Int>> {
        val endOf = mutableMapOf<Int, Int>(); val startOf = mutableMapOf<Int, Int>()
        val open = ArrayDeque<Int>()
        steps.forEachIndexed { i, st ->
            when (st) {
                is Step.LoopStart -> open.addLast(i)
                is Step.LoopEnd -> if (open.isNotEmpty()) {
                    val s = open.removeLast(); endOf[s] = i; startOf[i] = s
                }
                else -> {}
            }
        }
        return endOf to startOf
    }

    private suspend fun doTap(s: Script, nx: Float, ny: Float, durationMs: Long) {
        val (w, h) = screen(); val a = amp(s)
        dispatch(Path().apply { moveTo(nx * w + off(a), ny * h + off(a)) }, durationMs)
    }

    private suspend fun doSwipe(s: Script, st: Step.Swipe) {
        val (w, h) = screen(); val a = amp(s)
        val x1 = st.x1 * w + off(a); val y1 = st.y1 * h + off(a)
        val x2 = st.x2 * w + off(a); val y2 = st.y2 * h + off(a)
        val mx = (x1 + x2) / 2f; val my = (y1 + y2) / 2f
        val dx = x2 - x1; val dy = y2 - y1
        val dist = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1f)
        val bow = (Random.nextFloat() * 2 - 1) * dist * 0.07f
        val px = -dy / dist * bow; val py = dx / dist * bow
        val path = Path().apply { moveTo(x1, y1); quadTo(mx + px, my + py, x2, y2) }
        dispatch(path, st.ms)
    }

    private suspend fun dispatch(path: Path, durationMs: Long): Boolean {
        val dur = durationMs.coerceIn(40L, 60_000L)
        return suspendCancellableCoroutine { cont ->
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, dur))
                .build()
            val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }
                override fun onCancelled(g: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            }, null)
            if (!accepted && cont.isActive) cont.resume(false)
        }
    }

    /**
     * One continuous touch made of three chained strokes (API 26+
     * continueStroke): hold at the start, travel, hold at the end. The finger
     * never lifts between segments, so the game sees a single drag.
     */
    // An in-progress touch kept down between strokes (Smart Play aim fixing).
    private var heldStroke: GestureDescription.StrokeDescription? = null
    private var heldX = 0f
    private var heldY = 0f

    private suspend fun beginHeldDrag(x1: Float, y1: Float, x2: Float, y2: Float, moveMs: Long): Boolean {
        heldStroke = null
        val hold1 = Path().apply { moveTo(x1, y1); lineTo(x1 + 1f, y1) }
        val first = GestureDescription.StrokeDescription(hold1, 0, 220L, true)
        if (!dispatchStroke(first)) return false
        val move = Path().apply { moveTo(x1 + 1f, y1); lineTo(x2, y2) }
        val second = first.continueStroke(move, 0, moveMs, true)
        if (!dispatchStroke(second)) return false
        val settle = Path().apply { moveTo(x2, y2); lineTo(x2 + 1f, y2) }
        val third = second.continueStroke(settle, 0, 150L, true)
        if (!dispatchStroke(third)) return false
        heldStroke = third
        heldX = x2 + 1f
        heldY = y2
        return true
    }

    private suspend fun moveHeldTo(x: Float, y: Float, moveMs: Long): Boolean {
        val held = heldStroke ?: return false
        val move = Path().apply { moveTo(heldX, heldY); lineTo(x, y) }
        val moved = held.continueStroke(move, 0, moveMs.coerceIn(80L, 1000L), true)
        if (!dispatchStroke(moved)) { heldStroke = null; return false }
        val settle = Path().apply { moveTo(x, y); lineTo(x + 1f, y) }
        val settled = moved.continueStroke(settle, 0, 150L, true)
        if (!dispatchStroke(settled)) { heldStroke = null; return false }
        heldStroke = settled
        heldX = x + 1f
        heldY = y
        return true
    }

    private suspend fun releaseHeldTouch(): Boolean {
        val held = heldStroke ?: return false
        heldStroke = null
        val lift = Path().apply { moveTo(heldX, heldY); lineTo(heldX - 1f, heldY) }
        return dispatchStroke(held.continueStroke(lift, 0, 120L, false))
    }

    private suspend fun dispatchHeldDrag(
        x1: Float, y1: Float, x2: Float, y2: Float,
        moveMs: Long, holdStartMs: Long = 220L, holdEndMs: Long = 200L
    ): Boolean {
        val hold1 = Path().apply { moveTo(x1, y1); lineTo(x1 + 1f, y1) }
        val first = GestureDescription.StrokeDescription(hold1, 0, holdStartMs, true)
        if (!dispatchStroke(first)) return false

        val move = Path().apply { moveTo(x1 + 1f, y1); lineTo(x2, y2) }
        val second = first.continueStroke(move, 0, moveMs, true)
        if (!dispatchStroke(second)) return false

        val hold2 = Path().apply { moveTo(x2, y2); lineTo(x2 + 1f, y2) }
        val third = second.continueStroke(hold2, 0, holdEndMs, false)
        return dispatchStroke(third)
    }

    private suspend fun dispatchStroke(stroke: GestureDescription.StrokeDescription): Boolean =
        suspendCancellableCoroutine { cont ->
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }
                override fun onCancelled(g: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            }, null)
            if (!accepted && cont.isActive) cont.resume(false)
        }

    private suspend fun dwell() { delay(rnd2(40L, 130L)) }
    private fun rnd(spread: Long) = if (spread <= 0) 0L else Random.nextLong(0, spread + 1)
    private fun rnd2(from: Long, to: Long) = if (to <= from) from else Random.nextLong(from, to + 1)
    private fun amp(s: Script) = s.jitterDp * resources.displayMetrics.density
    private fun off(a: Float) = if (a <= 0f) 0f else (Random.nextFloat() * 2 - 1) * a

    /**
     * The panel's size. Measuring it builds two contexts, too much for every frame and tap, so the Pixel
     * Flow build keeps it until a display event (folding, rotating), and for a second at most.
     */
    private fun screen(): Pair<Int, Int> {
        if (!PixelFlow.build) return measureScreen()
        val now = SystemClock.elapsedRealtime()
        measured?.let { if (now - it.first < 1000) return it.second }
        return measureScreen().also { measured = now to it }
    }
    @Volatile private var measured: Pair<Long, Pair<Int, Int>>? = null
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) { measured = null }
        override fun onDisplayRemoved(id: Int) { measured = null }
        override fun onDisplayChanged(id: Int) { measured = null }
    }

    private fun measureScreen(): Pair<Int, Int> = try {
        // Use the same active default-display bounds as ScreenCaster. The
        // default display changes dimensions when a Galaxy Fold moves between
        // cover and inner panels; service/app resource metrics can be stale.
        val display = getSystemService(DisplayManager::class.java)
            .getDisplay(Display.DEFAULT_DISPLAY)
        val displayContext = if (display != null) createDisplayContext(display) else this
        val bounds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && display != null) {
            runCatching {
                displayContext.createWindowContext(
                    WindowManager.LayoutParams.TYPE_APPLICATION, null
                ).getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            }.getOrNull()
        } else null

        val size = Point()
        if (bounds == null || bounds.width() <= 0 || bounds.height() <= 0) {
            runCatching {
                @Suppress("DEPRECATION")
                display?.getRealSize(size)
            }
        }
        val width = bounds?.width()?.takeIf { it > 0 }
            ?: size.x.takeIf { it > 0 }
            ?: displayContext.resources.displayMetrics.widthPixels
        val height = bounds?.height()?.takeIf { it > 0 }
            ?: size.y.takeIf { it > 0 }
            ?: displayContext.resources.displayMetrics.heightPixels
        width to height
    } catch (e: Exception) {
        resources.displayMetrics.widthPixels to resources.displayMetrics.heightPixels
    }

    // ---------------- smart play (agent mode) ----------------

    private val ocr by lazy { Ocr() }

    fun startSmartPlay() {
        if (isRunning.value) return
        isRunning.value = true
        paused.value = false
        statusText.value = "Starting screen reader…"
        main.post { showPill(true) }

        val motor = object : Motor {
            override suspend fun tap(x: Float, y: Float) {
                val (w, h) = screen()
                val j = 5f * resources.displayMetrics.density
                dispatch(Path().apply { moveTo(x * w + off(j), y * h + off(j)) }, 48 + rnd(40))
            }
            override suspend fun tapGame(x: Float, y: Float, game: String): Boolean {
                if (game !in setOf(com.ghosthand.app.agent.JellyPlayer.PACKAGE, com.ghosthand.app.agent.PixelFlow.PACKAGE) ||
                    paused.value || !isFrameFresh() ||
                    x !in 0.01f..0.99f || y !in 0.01f..0.99f
                ) return false
                if (PixelFlow.build) {
                    burst?.await()
                    return launchTaps(listOf(x to y), game)?.await()?.single() ?: false
                }
                val (w, h) = screen()
                if (currentForegroundPackage(Point((x*w).toInt(), (y*h).toInt())) != game) return false
                return dispatch(Path().apply { moveTo(x * w, y * h) }, 65)
            }

            // Both belong to the decision loop; the tap lane only writes liftedAt.
            private var burst: TapBurst? = null
            @Volatile private var liftedAt = 0L
            override val tapping get() = burst?.finished == false

            override fun launchTaps(points: List<Pair<Float, Float>>, game: String, gapMs: Long): TapBurst? {
                if (!PixelFlow.build || points.isEmpty() || tapping) return null
                val b = TapBurst(points)
                burst = b
                val window = gameWindowClass
                val seen = AgentBus.lastFrameAtMs
                // One gesture per tap instead of one with many strokes: Android cannot take back strokes
                // already sent, so an ad opening half-way would get the rest. The gap is needed anyway.
                // UNDISPATCHED: the first tap leaves from the caller's thread, before this returns.
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        for ((i, p) in points.withIndex()) {
                            val next = maxOf(liftedAt + LIFT_MS, if (i > 0) b.downAt(i - 1) + gapMs else 0L)
                            val rest = next - SystemClock.elapsedRealtime()
                            if (rest > 0) delay(rest)
                            // An ad's activity is part of the game's package, but its class is another one.
                            if (gameWindowClass != window || !mayTap(p.first, p.second, game)) break
                            val (w, h) = screen()
                            val down = SystemClock.elapsedRealtime()
                            b.down(i, down)
                            PixelFlowTiming.down(if (i == 0) seen else 0, down)
                            val done = dispatch(Path().apply { moveTo(p.first * w, p.second * h) }, 40L)
                            liftedAt = SystemClock.elapsedRealtime()
                            b.up(i, done)
                            PixelFlowTiming.up(liftedAt - down, done)
                            if (!done) break
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        android.util.Log.e("GhostHandPixelFlow", "tap", e)
                    } finally { b.finish() }
                }
                return b.takeIf { it.state(0) != TapBurst.State.NOT_SENT && it.state(0) != TapBurst.State.LOST }
            }

            private fun mayTap(x: Float, y: Float, game: String): Boolean {
                if (game != PixelFlow.PACKAGE || paused.value || playJob?.isActive != true || !isFrameFresh() ||
                    x !in 0.01f..0.99f || y !in 0.01f..0.99f
                ) return false
                if (!pillOpen && AgentBus.pill?.buttons?.contains(x, y) == true) { main.post { letThrough() }; return false }
                val (w, h) = screen()
                return currentForegroundPackage(Point((x * w).toInt(), (y * h).toInt())) == game
            }
            override suspend fun tapExact(x: Float, y: Float): Boolean {
                if (paused.value || !WaterSortPlayer.supports(currentForegroundPackage()) ||
                    x !in 0.01f..0.99f || y !in 0.01f..0.99f
                ) return false
                val (w, h) = screen()
                return dispatch(Path().apply { moveTo(x * w, y * h) }, 65)
            }
            override suspend fun drag(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long): Boolean {
                val (w, h) = screen()

                // Smart Play relies on cell-level placement. Random offsets or
                // a short drag can start outside a tile and cause a tap instead.
                // Use exact normalized coordinates and a deliberate straight drag.
                val startX = x1.coerceIn(0.01f, 0.99f) * w
                val startY = y1.coerceIn(0.01f, 0.99f) * h
                val endX = x2.coerceIn(0.01f, 0.99f) * w
                val endY = y2.coerceIn(0.01f, 0.99f) * h
                // Press-and-hold, move, then hold before lifting. A drag that
                // starts moving on touch-down and lifts while still moving
                // was ignored by Woodoku Blast on the Fold 7 (board unchanged
                // on every probe); games need the press to pick a piece up
                // and a settled finger to accept the drop.
                val completed = dispatchHeldDrag(
                    startX, startY, endX, endY,
                    moveMs = ms.coerceIn(500, 1800)
                )
                delay(220)
                return completed
            }

            override suspend fun dragAndHold(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long): Boolean {
                val (w, h) = screen()
                return beginHeldDrag(
                    x1.coerceIn(0.01f, 0.99f) * w, y1.coerceIn(0.01f, 0.99f) * h,
                    x2.coerceIn(0.01f, 0.99f) * w, y2.coerceIn(0.01f, 0.99f) * h,
                    ms.coerceIn(500, 1800)
                )
            }

            override suspend fun moveHeld(x: Float, y: Float, ms: Long): Boolean {
                val (w, h) = screen()
                return moveHeldTo(x.coerceIn(0.01f, 0.99f) * w, y.coerceIn(0.01f, 0.99f) * h, ms)
            }

            override suspend fun releaseHeld(): Boolean {
                val released = releaseHeldTouch()
                delay(220)
                return released
            }
            override fun isFrameFresh(): Boolean = AgentBus.isFrameFresh()

            override fun isFrameAligned(frameWidth: Int, frameHeight: Int): Boolean {
                if (frameWidth <= 0 || frameHeight <= 0) return false
                val (displayWidth, displayHeight) = screen()
                if (displayWidth <= 0 || displayHeight <= 0) return false
                val frameAspect = frameWidth.toFloat() / frameHeight
                val displayAspect = displayWidth.toFloat() / displayHeight
                val relativeError = kotlin.math.abs(frameAspect - displayAspect) / displayAspect
                // Full-display capture should match closely. Refuse to drag
                // when Android has centered/letterboxed an app-only capture or
                // when the Fold changed panels after capture began.
                return relativeError <= 0.015f
            }
            override suspend fun idle(ms: Long) = delay(ms)
            override fun back() = !paused.value && performGlobalAction(GLOBAL_ACTION_BACK)
            override fun reopen(game: String) {
                val i = packageManager.getLaunchIntentForPackage(game) ?: return
                runCatching { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            override fun restart(game: String) {
                val i = packageManager.getLaunchIntentForPackage(game) ?: return
                runCatching { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) }
            }
            override fun adWindow() = com.ghosthand.app.agent.PixelFlow.isAdWindow(gameWindowClass)
            override fun controls() = closeLabels()
            override fun overlay(frameWidth: Int, frameHeight: Int): com.ghosthand.app.agent.PfRect? {
                if (PixelFlow.build) return AgentBus.pill?.buttons?.let {
                    com.ghosthand.app.agent.PfRect((it.left * frameWidth).toInt() - 4, (it.top * frameHeight).toInt() - 4,
                        (it.right * frameWidth).toInt() + 4, (it.bottom * frameHeight).toInt() + 4)
                }
                val v = pillFrame ?: return null
                val at = IntArray(2).also { v.getLocationOnScreen(it) }
                val (w, h) = screen()
                val pad = 8
                return com.ghosthand.app.agent.PfRect((at[0] - pad) * frameWidth / w, (at[1] - pad) * frameHeight / h,
                    (at[0] + v.width + pad) * frameWidth / w, (at[1] + v.height + pad) * frameHeight / h)
            }
        }

        playJob = scope.launch(if (PixelFlow.build) decider.value else EmptyCoroutineContext) {
            try {
                Agent(
                    ocr, ScreenClassifier(ocr), AdSentinel(ocr, motor), motor,
                    isPaused = { paused.value },
                    foregroundPackage = { currentForegroundPackage() },
                    record = ::recordFrame,
                ) {
                    if ((BuildConfig.DEBUG || com.ghosthand.app.agent.PixelFlow.build) && soloGame != null && statusText.value != it) {
                        android.util.Log.d(if (com.ghosthand.app.agent.PixelFlow.build) "GhostHandPixelFlow" else "GhostHandJelly", it)
                    }
                    statusText.value = it
                    if (PixelFlow.build) showStatus(it) else main.post {
                        pillLabel?.text = if (it.startsWith("No fit:")) it.take(64) else it.take(28)
                    }
                }.loop { AgentBus.frame.value }
            } catch (e: CancellationException) {
                statusText.value = "Stopped"
                throw e
            } catch (e: Exception) {
                statusText.value = "Smart Play error: ${e.message ?: e.javaClass.simpleName}"
                android.util.Log.e("GhostHand", "Smart Play agent crashed", e)
                stopCaptureService()
            } finally {
                isRunning.value = false
                paused.value = false
                main.post { hidePill() }
            }
        }
    }

    // ---------------- crosshair picker ----------------

    private var crossFrame: LinearLayout? = null
    private var crossRing: View? = null
    private var crossLp: WindowManager.LayoutParams? = null

    fun beginPick(): Int {
        val s = ++pickSession
        activePickSession?.let { old -> pickResult.value = PickOutcome(old, -1f, -1f) }
        activePickSession = s
        pickResult.value = null
        main.post { showCrosshair(s) }
        return s
    }

    private fun showCrosshair(session: Int) {
        hideCrosshair()
        val (sw, sh) = screen()
        val ringSize = dp(112)

        val ring = object : View(this) {
            val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f * resources.displayMetrics.density
                color = 0xFFF2AE3C.toInt()
            }
            val dashed = Paint(stroke).apply {
                pathEffect = DashPathEffect(floatArrayOf(dp(7).toFloat(), dp(7).toFloat()), 0f)
            }
            val tint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0x28F2AE3C }
            override fun onMeasure(w: Int, h: Int) { setMeasuredDimension(ringSize, ringSize) }
            override fun onDraw(c: Canvas) {
                val cx = width / 2f; val cy = height / 2f; val r = ringSize / 2f - dp(6)
                c.drawCircle(cx, cy, r, tint)
                c.drawCircle(cx, cy, r, dashed)
                c.drawCircle(cx, cy, r * 0.42f, stroke)
                c.drawLine(cx - r, cy, cx - r * 0.62f, cy, stroke)
                c.drawLine(cx + r * 0.62f, cy, cx + r, cy, stroke)
                c.drawLine(cx, cy - r, cx, cy - r * 0.62f, stroke)
                c.drawLine(cx, cy + r * 0.62f, cx, cy + r, stroke)
                c.drawCircle(cx, cy, dp(4).toFloat(), stroke)
            }
        }
        crossRing = ring

        fun token(label: String, fg: Int, fill: Int): TextView = TextView(this).apply {
            text = label; textSize = 20f; gravity = Gravity.CENTER
            setTextColor(fg); typeface = Typeface.MONOSPACE
            background = GradientDrawable().apply { setColor(fill); cornerRadius = dp(21).toFloat() }
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(8) }
        }

        val ok = token("\u2713", 0xFF17130C.toInt(), 0xFFF2AE3C.toInt())
        val no = token("\u2715", 0xFFEDE4D3.toInt(), 0xFF3B372B.toInt())
        ok.setOnClickListener {
            val lp = crossLp ?: return@setOnClickListener
            val frame = crossFrame ?: return@setOnClickListener
            val r = crossRing
            val nx = ((lp.x + frame.width / 2f) / sw).coerceIn(0.02f, 0.98f)
            val ny = ((lp.y + (r?.top ?: 0) + (r?.height ?: 0) / 2f) / sh).coerceIn(0.02f, 0.98f)
            resolvePick(session, nx, ny)
        }
        no.setOnClickListener { resolvePick(session, -1f, -1f) }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply {
                setColor(0xF21D1A14.toInt()); cornerRadius = dp(22).toFloat()
                setStroke(dp(1), 0x66F2AE3C)
            }
        }
        bar.addView(ok); bar.addView(no)

        val frame = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
        }
        frame.addView(ring); frame.addView(bar)
        crossFrame = frame

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (sw - dp(180)) / 2
            y = (sh * 0.4f).toInt()
        }
        crossLp = lp

        var lastX = 0; var lastY = 0
        ring.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { lastX = lp.x - e.rawX.toInt(); lastY = lp.y - e.rawY.toInt(); true }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = e.rawX.toInt() + lastX; lp.y = e.rawY.toInt() + lastY
                    runCatching { wm().updateViewLayout(frame, lp) }; true
                }
                else -> false
            }
        }
        runCatching { wm().addView(frame, lp) }
        Toast.makeText(applicationContext, "Drag the ring onto the target, then ✓", Toast.LENGTH_LONG).show()
    }

    private fun resolvePick(session: Int, nx: Float, ny: Float) {
        hideCrosshair()
        if (activePickSession == session) {
            pickResult.value = PickOutcome(session, nx, ny)
            activePickSession = null
        }
        if (ny >= 0f) {
            Toast.makeText(applicationContext,
                "Captured ${(nx * 100).roundToInt()}%, ${(ny * 100).roundToInt()}%",
                Toast.LENGTH_SHORT).show()
            hopToApp()
        }
    }

    private fun hideCrosshair() {
        crossFrame?.let { runCatching { wm().removeView(it) } }
        crossFrame = null; crossRing = null; crossLp = null
    }

    private fun hopToApp() {
        runCatching {
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
    }

    // ---------------- floating control pill ----------------

    private var pillFrame: LinearLayout? = null
    private var pillLabel: TextView? = null
    private var pillPauseBtn: TextView? = null

    private fun showPill(keepAwake: Boolean) {
        if (pillFrame != null) return
        if (PixelFlow.build) { showGamePill(); return }
        val frame = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply {
                setColor(0xF21D1A14.toInt()); cornerRadius = dp(22).toFloat()
                setStroke(dp(1), 0x80F2AE3C.toInt())
            }
        }
        val label = TextView(this).apply {
            text = "Starting…"; textSize = 10f
            setTextColor(0xFFF2AE3C.toInt()); typeface = Typeface.MONOSPACE
        }
        pillLabel = label
        frame.addView(label)

        val pause = TextView(this).apply {
            text = "\u275A\u275A"; textSize = 15f; gravity = Gravity.CENTER
            setTextColor(0xFFEDE4D3.toInt())
            background = GradientDrawable().apply { setColor(0xFF302B20.toInt()); cornerRadius = dp(17).toFloat() }
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginStart = dp(8) }
        }
        pause.setOnClickListener { togglePause() }
        pillPauseBtn = pause
        frame.addView(pause)

        val stop = TextView(this).apply {
            text = "\u25A0"; textSize = 13f; gravity = Gravity.CENTER
            setTextColor(0xFFE36952.toInt())
            background = GradientDrawable().apply { setColor(0xFF33221C.toInt()); cornerRadius = dp(17).toFloat() }
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { marginStart = dp(6) }
        }
        stop.setOnClickListener { stop() }
        frame.addView(stop)
        pillFrame = frame

        val jellyControls = keepAwake && soloGame != null
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                (if (keepAwake) WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON else 0),
            PixelFormat.TRANSLUCENT
        ).apply {
            setTitle("GhostHand player controls")
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            // Leave the upper rail and ad close controls visible.
            y = if (jellyControls) screen().second - dp(65) else dp(52)
        }

        var lastX = 0; var lastY = 0
        label.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { lastX = lp.x - e.rawX.toInt(); lastY = lp.y - e.rawY.toInt(); true }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = e.rawX.toInt() + lastX; lp.y = e.rawY.toInt() + lastY
                    runCatching { wm().updateViewLayout(frame, lp) }; true
                }
                else -> false
            }
        }
        try {
            wm().addView(frame, lp)
        } catch (e: Exception) {
            pillFrame = null
            pillLabel = null
            pillPauseBtn = null
            statusText.value = "Controls unavailable: ${e.javaClass.simpleName}"
            android.util.Log.e("GhostHand", "Unable to display accessibility control pill", e)
            Toast.makeText(
                applicationContext,
                "GhostHand couldn't display its controls: ${e.javaClass.simpleName}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun hidePill() {
        pillFrame?.let { runCatching { wm().removeView(it) } }
        pillFrame = null; pillLabel = null; pillPauseBtn = null
        gameLabel?.let { runCatching { wm().removeView(it) } }
        gameLabel = null
        AgentBus.pill = null
    }

    // Pixel Flow build. Every edge of this game is in use (the boosters sit at the bottom), but the floor
    // between its pause button and the level label is always empty, and so is the edge above. Two small
    // windows go there: pause and stop, and a line of text that touches pass through. Fixed sizes: a
    // changing text must not move windows about while playing. All in fractions of the width, like the game.
    private var gameLabel: TextView? = null
    private val statusQueued = AtomicBoolean()
    @Volatile private var status = ""
    /** Touches go through the buttons for the moment, see [letThrough]. */
    @Volatile private var pillOpen = false

    private fun showGamePill() {
        val w = screen().first.toFloat()
        fun window(x: Float, y: Float, width: Float, height: Float, extra: Int) = WindowManager.LayoutParams(
            (width * w).toInt(), (height * w).toInt(), WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or extra,
            PixelFormat.TRANSLUCENT
        ).apply {
            setTitle("GhostHand player controls")
            gravity = Gravity.TOP or Gravity.START
            this.x = (x * w).toInt(); this.y = (y * w).toInt()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // Count from the panel's own corner, not from below the camera.
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                setFitInsetsTypes(0)
            }
        }
        fun text(value: String, size: Float, fg: Long, fill: Long) = TextView(this).apply {
            text = value; gravity = Gravity.CENTER; includeFontPadding = false
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, size * w); setTextColor(fg.toInt())
            background = GradientDrawable().apply { setColor(fill.toInt()); cornerRadius = .012f * w }
        }
        val pause = text(if (paused.value) "\u25B6" else "\u275A\u275A", .032f, 0xFFEDE4D3, 0xFF302B20)
        pause.setOnClickListener { togglePause() }
        val stop = text("\u25A0", .032f, 0xFFE36952, 0xFF33221C)
        stop.setOnClickListener { stop() }
        val frame = LinearLayout(this).apply {
            addView(pause, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = (.006f * w).toInt() })
            addView(stop, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> post { notePill() } }
        }
        val label = text("Starting…", .025f, 0xFFF2AE3C, 0xF21D1A14).apply {
            typeface = Typeface.create("sans-serif-condensed", Typeface.NORMAL)
            setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END
        }
        try {
            wm().addView(frame, window(.215f, .065f, .135f, .104f, 0))
            pillFrame = frame; pillPauseBtn = pause
            wm().addView(label, window(.215f, 0f, .25f, .048f, WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE))
            gameLabel = label
        } catch (e: Exception) {
            statusText.value = "Controls unavailable: ${e.javaClass.simpleName}"
            android.util.Log.e("GhostHand", "Unable to display accessibility control pill", e)
        }
    }

    /** Any thread. At most five updates a second reach the main thread, which also delivers window events. */
    private fun showStatus(text: String) {
        status = text
        if (statusQueued.compareAndSet(false, true)) main.postDelayed({
            statusQueued.set(false)
            val now = status
            gameLabel?.text = now.replace(PILL_PREFIX, "")
            // An ad may have its X where our buttons are.
            hideGamePill(now.startsWith("Ad:") && !paused.value)
        }, 200)
    }

    /** Main thread. */
    private fun hideGamePill(hide: Boolean) {
        val v = pillFrame ?: return
        if (!PixelFlow.build || hide == (v.visibility != View.VISIBLE)) return
        if (!hide) notePill()
        val to = if (hide) View.INVISIBLE else View.VISIBLE
        v.visibility = to; gameLabel?.visibility = to
        // It is still in the pictures of the next frame or two.
        if (hide) main.postDelayed({ if (pillFrame?.visibility != View.VISIBLE) AgentBus.pill = null }, 60)
    }

    /** Main thread: tells the frame reader and the tap check where the pill is. */
    private fun notePill() {
        val v = pillFrame ?: return
        val (w, h) = screen()
        fun place(v: View): RectF {
            val at = IntArray(2).also { v.getLocationOnScreen(it) }
            return RectF(at[0].toFloat() / w, at[1].toFloat() / h, (at[0] + v.width).toFloat() / w, (at[1] + v.height).toFloat() / h)
        }
        AgentBus.pill = AgentBus.Pill(place(v), gameLabel?.let(::place) ?: RectF())
    }

    /** Main thread: something to tap lies under the buttons. Touches pass through them for a moment; the player tries again. */
    private fun letThrough() {
        val v = pillFrame ?: return
        val lp = v.layoutParams as? WindowManager.LayoutParams ?: return
        val through = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        if (lp.flags and through != 0) return
        lp.flags = lp.flags or through
        if (runCatching { wm().updateViewLayout(v, lp) }.isFailure) return
        main.postDelayed({ pillOpen = true }, 60)
        main.postDelayed({ pillOpen = false }, 900)
        main.postDelayed({
            lp.flags = lp.flags and through.inv()
            if (pillFrame === v) runCatching { wm().updateViewLayout(v, lp) }
        }, 1000)
    }

    private fun wm(): WindowManager = getSystemService(WindowManager::class.java)
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
