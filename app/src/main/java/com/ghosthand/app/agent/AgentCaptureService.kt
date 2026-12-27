package com.ghosthand.app.agent

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import androidx.core.app.NotificationCompat
import com.ghosthand.app.R
import com.ghosthand.app.AutoPlayerService
import com.ghosthand.app.vision.ScreenCaster

class AgentCaptureService : Service() {

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "data"
        const val EXTRA_STARTUP = "startup"
    }

    private var caster: ScreenCaster? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        @Suppress("DEPRECATION")
        val startup = intent?.getParcelableExtra<ResultReceiver>(EXTRA_STARTUP)
        if (caster != null) {
            startup?.send(Activity.RESULT_OK, null)
            return START_NOT_STICKY
        }
        try {
            val player = checkNotNull(AutoPlayerService.instance) { "Accessibility service disconnected" }
            @Suppress("DEPRECATION")
            val data = intent?.getParcelableExtra<Intent>(EXTRA_DATA)
            check(intent?.getIntExtra(EXTRA_RESULT_CODE, 0) == Activity.RESULT_OK && data != null) {
                "Screen capture permission missing"
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel("gh", "Smart play", NotificationManager.IMPORTANCE_LOW)
            )
            val notification = NotificationCompat.Builder(this, "gh")
                .setContentTitle("GhostHand is watching the screen")
                .setSmallIcon(R.drawable.ic_launcher)
                .setOngoing(true).build()
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else {
                startForeground(1, notification)
            }

            AgentBus.clear()
            val newCaster = ScreenCaster(this)
            caster = newCaster
            check(newCaster.start(Activity.RESULT_OK, data, onStopped = {
                mainHandler.post {
                    AgentBus.clear()
                    AutoPlayerService.instance?.onCaptureStopped()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }, onArrived = if (PixelFlow.build) AgentBus::arrived else null, onFrame = AgentBus::push)) { "Android did not start screen capture" }

            player.startSmartPlay()
            startup?.send(Activity.RESULT_OK, null)
        } catch (e: Exception) {
            android.util.Log.e("GhostHandCapture", "Screen capture startup failed", e)
            AgentBus.clear()
            AutoPlayerService.instance?.onCaptureStopped()
            startup?.send(Activity.RESULT_CANCELED, null)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        AgentBus.clear()
        caster?.stop(); caster = null
        AgentBus.clear() // A frame that arrived in between must not keep this capture referenced.
        super.onDestroy()
    }
    override fun onBind(intent: Intent?) = null
}
