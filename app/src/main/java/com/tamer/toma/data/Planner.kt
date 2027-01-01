package com.tamer.toma.data

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * الموديل هو اللي يختار: بنبعتله طلب المستخدم + قايمة العناصر اللي على الشاشة،
 * وهو بيرجّع الأكشن ورقم العنصر. إحنا بننفّذ بس.
 */
object Planner {

    data class Plan(
        val action: String,
        val index: Int,
        val app: String,
        val direction: String,
        val say: String
    )

    private val http = okhttp3.OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private const val BASE = "https://generativelanguage.googleapis.com/v1beta"

    private val SYSTEM = """
        إنت تومة، مساعدة على موبايل تامر. بتشوف قايمة العناصر اللي على الشاشة
        (رقم | النص | نوع العنصر | الحدود | الأعلام) وبتختار أكشن واحد ينفّذ طلبه.

        الأكشنات المسموحة:
        - open_app: تفتح تطبيق. حط اسم التطبيق في app.
        - tap: تدوس على عنصر موجود في القايمة. حط رقمه في index.
        - scroll: تعمل سكرول. direction = "down" أو "up".
        - back: ترجع لورا.
        - done: الشغل خلص.
        - fail: مش لاقي اللي هو عايزه.

        قواعد:
        - اختار رقم من القايمة بس. ممنوع تخترع رقم مش موجود.
        - لو مفيش عنصر بيطابق الطلب، ارجّع fail وقول السبب في say.
        - متختارش عنصر مالوش علاقة. متدوسش على "إعلان" أو "إغلاق" من نفسك.
        - say: جملة قصيرة بالمصري بتقول اللي هتعمله أو اللي حصل.
        - رجّع JSON بس.
    """.trimIndent()

    fun plan(
        ctx: Context,
        request: String,
        screen: String,
        history: List<String>
    ): Plan? {
        val key = Prefs.geminiKey(ctx)
        if (key.isEmpty()) return null
        val historyText = if (history.isEmpty()) "(لسه مفيش خطوات)" else history.joinToString("\n")
        val prompt = """
            طلب تامر: $request

            اللي عملته لحد دلوقتي:
            $historyText

            العناصر اللي على الشاشة دلوقتي:
            $screen
        """.trimIndent()

        val schema = JSONObject()
            .put("type", "OBJECT")
            .put(
                "properties",
                JSONObject()
                    .put("action", JSONObject().put("type", "STRING")
                        .put("enum", JSONArray(listOf("open_app", "tap", "scroll", "back", "done", "fail"))))
                    .put("index", JSONObject().put("type", "INTEGER"))
                    .put("app", JSONObject().put("type", "STRING"))
                    .put("direction", JSONObject().put("type", "STRING"))
                    .put("say", JSONObject().put("type", "STRING"))
            )
            .put("required", JSONArray(listOf("action", "say")))

        val body = JSONObject()
            .put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", prompt)))
                )
            )
            .put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", SYSTEM)))
            )
            .put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0.2)
                    .put("responseMimeType", "application/json")
                    .put("responseSchema", schema)
            )

        val url = "$BASE/models/${Prefs.model(ctx)}:generateContent?key=$key"
        val req = Request.Builder()
            .url(url)
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        return try {
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    TomaLog.line("PLAN", "http-${resp.code}", raw.take(160))
                    return null
                }
                val text = JSONObject(raw)
                    .optJSONArray("candidates")?.optJSONObject(0)
                    ?.optJSONObject("content")?.optJSONArray("parts")
                    ?.optJSONObject(0)?.optString("text").orEmpty()
                if (text.isBlank()) return null
                val o = JSONObject(text)
                Plan(
                    action = o.optString("action", "fail"),
                    index = o.optInt("index", -1),
                    app = o.optString("app", ""),
                    direction = o.optString("direction", "down"),
                    say = o.optString("say", "")
                )
            }
        } catch (e: Exception) {
            TomaLog.line("PLAN", "error", (e.message ?: e.javaClass.simpleName).take(120))
            null
        }
    }
}
