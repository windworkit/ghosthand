package com.ghosthand.app

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.provider.MediaStore
import com.ghosthand.app.agent.PixelFlowLog
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Keeps the last pictures of the game in memory and writes them, with the decision log, to one zip
 * in Downloads. Nothing leaves the phone; the user can choose to send the file.
 */
class PixelFlowReport(private val context: Context) {
    private val shots = ArrayDeque<Pair<String, ByteArray>>()
    /** Ads that showed no way out for a while: play must not push these out. */
    private val ads = ArrayDeque<Pair<String, ByteArray>>()
    private var savedAt = 0L

    /** Call off the main thread. */
    @Synchronized fun add(kind: String, frame: Bitmap) {
        val small = Bitmap.createScaledBitmap(frame, frame.width * 3 / 5, frame.height * 3 / 5, true)
        val out = ByteArrayOutputStream()
        small.compress(Bitmap.CompressFormat.JPEG, 80, out)
        val shot = "${android.os.SystemClock.elapsedRealtime()}-$kind.jpg" to out.toByteArray()
        if (kind == "ad") { ads.addLast(shot); while (ads.size > 20) ads.removeFirst(); save(ADS, ads); return }
        shots.addLast(shot)
        while (shots.size > 60) shots.removeFirst()
        val now = android.os.SystemClock.elapsedRealtime()
        if (kind != "tick" || now - savedAt > 30_000) { savedAt = now; keep(NAME) }
        // A loss gets its own file, so later play cannot overwrite it.
        if (kind == "loss" || kind == "stuck") keep(LOSS)
    }

    /** One file that cannot be written must not cost the other. */
    private fun keep(file: String) { runCatching { save(file) }.onFailure { android.util.Log.w("GhostHandPixelFlow", "$file not saved: $it") } }

    private fun save(file: String, shots: Collection<Pair<String, ByteArray>> = this.shots) {
        if (Build.VERSION.SDK_INT < 29) return
        val resolver = context.contentResolver
        // An older install's file keeps the plain name and is out of reach, so ours may be "... (1).zip". Looking
        // for the plain name only made a new one each time, until Android refused the 32nd and nothing was saved.
        // Each version has names of its own, so the leftovers of older installs cannot use them up either.
        val store = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val uri = resolver.query(store, arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?", arrayOf(file.removeSuffix(".zip") + "%"), "${MediaStore.MediaColumns._ID} DESC")
            ?.use { if (it.moveToFirst()) ContentUris.withAppendedId(store, it.getLong(0)) else null }
            ?: resolver.insert(store, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file); put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
            }) ?: return
        resolver.openOutputStream(uri, "wt")?.use { raw ->
            ZipOutputStream(raw).use { zip ->
                zip.putNextEntry(ZipEntry("log.txt"))
                zip.write("GhostHand Pixel Flow ${BuildConfig.VERSION_NAME}\n${PixelFlowLog.text()}".toByteArray()); zip.closeEntry()
                for ((name, bytes) in shots) { zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() }
            }
        }
    }

    private companion object { const val NAME = "GhostHand-PixelFlow-report-${BuildConfig.VERSION_NAME}.zip"; const val LOSS = "GhostHand-PixelFlow-loss-${BuildConfig.VERSION_NAME}.zip"
        const val ADS = "GhostHand-PixelFlow-ads.zip" }
}
