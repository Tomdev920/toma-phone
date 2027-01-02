package com.tamer.toma

import android.app.Application
import com.tamer.toma.data.CrashStore
import com.tamer.toma.data.TomaLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * بيمسك أي كراش قبل ما العملية تموت: بيكتب الـstack كامل + الوقت + آخر سطور اللوج
 * في ملف، ويظهر أول حاجة في لوج التطوير بعد كده. مفيش بلع للأخطاء —
 * بيكتب وينادي المعالج القديم زي ما هو.
 */
class TomaApp : Application() {

    override fun onCreate() {
        super.onCreate()
        // أول حاجة خالص: اللوج على القرص، وبعده معالج الكراش
        TomaLog.init(this)
        com.tamer.toma.data.Recover.attach(this)
        installCrashHandler()
        // الفهرس من القرص فورًا، والتحديث في الخلفية
        com.tamer.toma.data.AppIndex.cached(this)
        com.tamer.toma.data.AppIndex.refreshAsync(this)
        // بصمة الصوت (لو متسجلة) — من غير تسجيل بتفضل مقفولة
        com.tamer.toma.voice.VoiceGate.init(this)
        TomaLog.line("APP", "start", "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
    }

    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                val trace = error.stackTraceToString().take(12_000)
                val tail = TomaLog.dump().takeLast(4000)
                val body = buildString {
                    append("=== كراش $stamp ===\n")
                    append("thread: ${thread.name}\n")
                    append("type: ${error.javaClass.name}\n")
                    append("message: ${error.message}\n\n")
                    append(trace)
                    append("\n\n--- آخر اللوج قبل الكراش ---\n")
                    append(tail)
                }
                CrashStore.save(applicationContext, body)
                // كراش جاي من رسم القطرة → المرة الجاية فقاعة عادية بدل ما نقع تاني
                val fromBubble = trace.contains("DropletBubble") || trace.contains("ComposeView") ||
                    trace.contains("androidx.compose") || trace.contains("BubbleController")
                if (fromBubble) {
                    com.tamer.toma.data.Prefs.setDroplet(applicationContext, false)
                    TomaLog.line("BUBBLE", "droplet-off", "كراش في رسم القطرة — رجعت للفقاعة العادية")
                }
                TomaLog.line("CRASH", error.javaClass.simpleName, error.message?.take(120).orEmpty())
            }
            previous?.uncaughtException(thread, error)
        }
    }
}
