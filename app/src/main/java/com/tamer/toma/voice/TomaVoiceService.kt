package com.tamer.toma.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.tamer.toma.MainActivity
import com.tamer.toma.data.TomaLog

/**
 * خدمة أمامية صغيرة: بتخلّي المحادثة المستمرة عايشة والتطبيق مش قدامه.
 * أندرويد ١٤ بيمنع تشغيل مايك من الخلفية من غيرها.
 */
class TomaVoiceService : Service() {

    companion object {
        @Volatile private var running = false
        fun isRunning(): Boolean = running

        private const val CHANNEL = "toma_voice"
        private const val ID = 4201

        fun start(ctx: Context) {
            // لو الخدمة شغالة مش بنعيد بدئها — إعادة البدء بتفتح نافذة الـ5 ثواني تاني
            if (running) {
                TomaLog.line("LOOP", "fgs-already", "الخدمة شغالة")
                return
            }
            runCatching {
                val i = Intent(ctx, TomaVoiceService::class.java)
                if (android.os.Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i)
                else ctx.startService(i)
            }.onFailure {
                // أندرويد بيمنع بدء خدمة مايك والتطبيق مش قدام المستخدم — بنكمّل من غيرها
                TomaLog.line("LOOP", "fgs-blocked", "${it.javaClass.simpleName}: ${it.message ?: ""}".take(120))
            }
        }

        fun stop(ctx: Context?) {
            runCatching { ctx?.stopService(Intent(ctx, TomaVoiceService::class.java)) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** أول حاجة في دورة الحياة: إشعار الخدمة قبل أي شغل ممكن يتأخر. */
    override fun onCreate() {
        super.onCreate()
        running = true
        promote()
    }

    private fun promote() {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, "المحادثة المستمرة", NotificationManager.IMPORTANCE_LOW)
                )
            }
            val open = PendingIntent.getActivity(
                this, 11, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val n: Notification = Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("تومة بتسمع")
                .setContentText("المحادثة المستمرة شغالة — دوس توقف")
                .setContentIntent(open)
                .setOngoing(true)
                .build()
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                startForeground(
                    ID, n,
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(ID, n)
            }
        }.onFailure { TomaLog.line("LOOP", "fgs-failed", "${it.message ?: ""}".take(120)) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        running = true
        promote()
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        // الخدمة اتقفلت من النظام → نقفل الحلقة معاها بدل ما تفضل معلقة
        if (VoiceLoop.isActive()) VoiceLoop.stop("الخدمة اتقفلت")
        super.onDestroy()
    }
}
