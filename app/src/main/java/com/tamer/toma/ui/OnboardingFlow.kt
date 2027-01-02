package com.tamer.toma.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.tamer.toma.data.TomaLog
import java.net.HttpURLConnection
import java.net.URL

/**
 * منطق شاشة البداية: هل خلصت؟ + فحص المفتاح قبل ما يتحفظ.
 * الحالة هنا مشتركة بين الشاشة والإعدادات («أعد الإعداد»).
 * مفيش أي لمس لملفات live/access/voice/data/ocr/input.
 */
object OnboardingFlow {

    private const val FILE = "toma_onboarding"
    private const val KEY_DONE = "done"

    /** هل شاشة البداية خلصت؟ الإعدادات بتقرا نفس الحالة. */
    val done = mutableStateOf(true)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun load(ctx: Context) {
        done.value = prefs(ctx).getBoolean(KEY_DONE, false)
        TomaLog.line("ONBOARD", "load", "done=${done.value}")
    }

    fun finish(ctx: Context) {
        prefs(ctx).edit().putBoolean(KEY_DONE, true).apply()
        done.value = true
        TomaLog.line("ONBOARD", "finish", "")
    }

    /** «أعد الإعداد»: الشاشة ترجع تظهر من الأول. */
    fun reset(ctx: Context) {
        prefs(ctx).edit().putBoolean(KEY_DONE, false).apply()
        done.value = false
        TomaLog.line("ONBOARD", "reset", "من الإعدادات")
    }

    sealed class KeyCheck {
        object Ok : KeyCheck()
        /** مرفوض من جوجل نفسه — مش بنحفظه. */
        data class Rejected(val message: String) : KeyCheck()
        /** مقدرناش نتأكد (نت/سيرفر) — بنحفظه بس بنقول له. */
        data class Unknown(val message: String) : KeyCheck()
    }

    /** أرخص نداء ممكن: قائمة الموديلات. 200 = المفتاح شغال. */
    suspend fun checkKey(key: String): KeyCheck = withContext(Dispatchers.IO) {
        val k = key.trim()
        if (k.isEmpty()) return@withContext KeyCheck.Rejected("المفتاح فاضي")
        val started = System.currentTimeMillis()
        val conn = runCatching {
            (URL("https://generativelanguage.googleapis.com/v1beta/models?key=$k")
                .openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 8000
            }
        }.getOrNull() ?: return@withContext KeyCheck.Unknown("مش قادر أفتح اتصال — راجع النت")
        try {
            val code = runCatching { conn.responseCode }.getOrElse {
                return@withContext KeyCheck.Unknown("مفيش نت للتأكد من المفتاح — جرّب تاني")
            }
            val took = System.currentTimeMillis() - started
            TomaLog.line("ONBOARD", "key-check", "http=$code | ${took}ms")
            when (code) {
                200 -> KeyCheck.Ok
                400, 401, 403 -> KeyCheck.Rejected("المفتاح مش مقبول — راجع المفتاح من Google AI Studio")
                429 -> KeyCheck.Unknown("المفتاح مقبول بس عليه ضغط دلوقتي — جرّب بعد شوية")
                else -> KeyCheck.Unknown("مقدرتش أتأكد من المفتاح (كود $code) — راجع النت")
            }
        } finally {
            runCatching { conn.disconnect() }
        }
    }
}
