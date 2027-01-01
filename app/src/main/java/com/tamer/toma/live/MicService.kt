package com.tamer.toma.live

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.tamer.toma.MainActivity
import com.tamer.toma.core.TomaLog

/**
 * خدمة أمامية للمحادثة. startForeground أول حاجة في onCreate،
 * ومفيش إعادة بدء لو الخدمة شغالة.
 */
class MicService : Service() {

    companion object {
        private const val CH = "toma_live"
        private const val ID = 11
        @Volatile var running = false
            private set

        fun start(ctx: Context) {
            if (running) return
            runCatching {
                val i = Intent(ctx, MicService::class.java)
                ctx.startForegroundService(i)
            }.onFailure { TomaLog.line("SVC", "start-fail", it.javaClass.simpleName) }
        }

        fun stop(ctx: Context?) {
            runCatching { ctx?.stopService(Intent(ctx, MicService::class.java)) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        promote()
    }

    private fun promote() {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CH) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CH, "تومة", NotificationManager.IMPORTANCE_LOW)
                )
            }
            val open = PendingIntent.getActivity(
                this, 11, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val n: Notification = Notification.Builder(this, CH)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("تومة بتسمع")
                .setOngoing(true)
                .setContentIntent(open)
                .build()
            startForeground(ID, n)
        }.onFailure { TomaLog.line("SVC", "fg-fail", it.javaClass.simpleName) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        promote()
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        TomaLog.line("SVC", "destroy", "")
        super.onDestroy()
    }
}
