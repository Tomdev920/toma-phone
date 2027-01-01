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
        val pkg: String,
        val direction: String,
        val say: String
    )

    /** نجاح أو فشل بسبب مكتوب — مفيش صندوق أسود. */
    sealed class PlanResult {
        data class Ok(val plan: Plan) : PlanResult()
        data class Err(val message: String) : PlanResult()
    }

    private val http = okhttp3.OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private const val BASE = "https://generativelanguage.googleapis.com/v1beta"

    private val SYSTEM = """
        إنت تومة، مساعدة على موبايل تامر. بتشوف قايمة العناصر اللي على الشاشة
        (رقم | النص | نوع العنصر | الحدود | الأعلام) وبتختار أكشن واحد ينفّذ طلبه.

        الأكشنات المسموحة:
        - open_app: تفتح تطبيق. اختار الباكدج من قايمة التطبيقات اللي تحت وحطه في package.
        - list_apps: لو محتاج قايمة التطبيقات كاملة (بتتبعتلك في الرد اللي بعده).
        - tap: تدوس على عنصر موجود في القايمة. حط رقمه في index.
        - scroll: تعمل سكرول. direction = "down" أو "up".
        - back: ترجع لورا.
        - done: الشغل خلص.
        - fail: مش لاقي اللي هو عايزه.

        قواعد:
        - اختار رقم عنصر من قايمة الشاشة بس، وباكدج من قايمة التطبيقات بس.
        - ممنوع تخترع رقم أو باكدج مش موجود في القوايم.
        - لو مفيش عنصر بيطابق الطلب، ارجّع fail وقول السبب في say.
        - متختارش عنصر مالوش علاقة. متدوسش على "إعلان" أو "إغلاق" من نفسك.
        - say: جملة قصيرة بالمصري بتقول اللي هتعمله أو اللي حصل.
        - رجّع JSON بس.
    """.trimIndent()

    fun plan(
        ctx: Context,
        request: String,
        apps: String,
        screen: String,
        history: List<String>
    ): PlanResult {
        val key = Prefs.geminiKey(ctx)
        if (key.isEmpty()) return PlanResult.Err("مفيش مفتاح Gemini محفوظ — اكتبه في الشاشة واضغط «حفظ المفتاح»")
        val historyText = if (history.isEmpty()) "(لسه مفيش خطوات)" else history.joinToString("\n")
        val prompt = """
            طلب تامر: $request

            اللي عملته لحد دلوقتي:
            $historyText

            التطبيقات المتركّبة على الجهاز (اسم — باكدج):
            $apps

            العناصر اللي على الشاشة دلوقتي (رقم | نص | نوع | حدود | أعلام):
            $screen
        """.trimIndent()

        val schema = JSONObject()
            .put("type", "OBJECT")
            .put(
                "properties",
                JSONObject()
                    .put("action", JSONObject().put("type", "STRING")
                        .put("enum", JSONArray(listOf("open_app", "tap", "scroll", "back", "list_apps", "done", "fail"))))
                    .put("index", JSONObject().put("type", "INTEGER"))
                    .put("package", JSONObject().put("type", "STRING"))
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

        val model = resolveModel(ctx, key)
        TomaLog.block("REQ", "prompt | model=$model", prompt)
        val url = "$BASE/models/$model:generateContent?key=$key"
        val req = Request.Builder()
            .url(url)
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        return try {
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                TomaLog.block("RESP", "http=${resp.code} | model=$model", raw, maxLines = 20)
                if (!resp.isSuccessful) {
                    val detail = apiError(raw, resp.code)
                    TomaLog.line("PLAN", "http-${resp.code}", "$model | $detail")
                    return PlanResult.Err("جيميني رد ${resp.code}: $detail")
                }
                val text = JSONObject(raw)
                    .optJSONArray("candidates")?.optJSONObject(0)
                    ?.optJSONObject("content")?.optJSONArray("parts")
                    ?.optJSONObject(0)?.optString("text").orEmpty()
                if (text.isBlank()) {
                    TomaLog.line("PLAN", "empty", "$model | ${raw.take(120)}")
                    return PlanResult.Err("جيميني رد رد فاضي (${resp.code}) — غالبًا الرد اتقطع")
                }
                val o = JSONObject(text)
                PlanResult.Ok(
                    Plan(
                        action = o.optString("action", "fail"),
                        index = o.optInt("index", -1),
                        pkg = o.optString("package", "").ifEmpty { o.optString("app", "") },
                        direction = o.optString("direction", "down"),
                        say = o.optString("say", "")
                    )
                )
            }
        } catch (e: Exception) {
            val why = "${e.javaClass.simpleName}: ${e.message ?: ""}".take(140)
            TomaLog.line("PLAN", "error", "$model | $why")
            PlanResult.Err("مش قادر أوصل لجيميني — $why")
        }
    }

    /** نص الخطأ من رد جوجل: الكود والحالة والرسالة. */
    private fun apiError(raw: String, httpCode: Int): String {
        val o = runCatching { JSONObject(raw) }.getOrNull()
        val err = o?.optJSONObject("error")
        val status = err?.optString("status").orEmpty()
        val msg = err?.optString("message").orEmpty().ifEmpty { raw }
        val joined = listOf(status, msg).filter { it.isNotBlank() }.joinToString(" — ")
        return joined.replace("\n", " ").take(180).ifBlank { "HTTP $httpCode" }
    }

    @Volatile private var cachedModel: String = ""
    @Volatile private var modelCheckedAt = 0L

    /**
     * بيتأكد إن اسم الموديل موجود فعلًا للمفتاح ده، ولو مش موجود ياخد أول موديل
     * flash متاح. النتيجة بتتكاش ١٠ دقايق.
     */
    fun resolveModel(ctx: Context, key: String): String {
        val now = System.currentTimeMillis()
        if (cachedModel.isNotEmpty() && now - modelCheckedAt < 10 * 60_000L) return cachedModel
        val preferred = Prefs.model(ctx)
        val models = listModels(key)
        val chosen = when {
            models.isEmpty() -> preferred
            models.any { it == preferred } -> preferred
            else -> models.firstOrNull { it.contains("flash") && !it.contains("thinking") }
                ?: models.first()
        }
        if (models.isNotEmpty() && chosen != preferred) {
            TomaLog.line("PLAN", "model-switch", "$preferred مش متاح — بستخدم $chosen")
        }
        cachedModel = chosen
        modelCheckedAt = now
        return chosen
    }

    /** أسماء الموديلات المتاحة للمفتاح ده (من غير بادئة models/). */
    fun listModels(key: String): List<String> {
        if (key.isEmpty()) return emptyList()
        return try {
            TomaLog.line("MODELS", "list", "requesting model list")
            val req = Request.Builder().url("$BASE/models?pageSize=200&key=$key").get().build()
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    TomaLog.line("PLAN", "models-http-${resp.code}", apiError(raw, resp.code))
                    return emptyList()
                }
                val arr = JSONObject(raw).optJSONArray("models") ?: return emptyList()
                val out = ArrayList<String>()
                for (i in 0 until arr.length()) {
                    val m = arr.optJSONObject(i) ?: continue
                    val methods = m.optJSONArray("supportedGenerationMethods")
                    val canGenerate = methods == null || (0 until methods.length())
                        .any { methods.optString(it).equals("generateContent", true) }
                    if (!canGenerate) continue
                    out.add(m.optString("name").removePrefix("models/"))
                }
                TomaLog.line("PLAN", "models", "count=${out.size}")
                out
            }
        } catch (e: Exception) {
            TomaLog.line("PLAN", "models-error", "${e.javaClass.simpleName}: ${e.message}")
            emptyList()
        }
    }

    /** فحص المفتاح لشاشة الإعدادات: رسالة عربية واحدة فيها الحقيقة كاملة. */
    fun checkKey(ctx: Context): String {
        val key = Prefs.geminiKey(ctx)
        if (key.isEmpty()) return "مفيش مفتاح محفوظ — اكتبه واضغط «حفظ المفتاح»"
        val models = listModels(key)
        if (models.isEmpty()) return "المفتاح مرفوض أو الشبكة واقعة — شوف سطر PLAN في اللوج"
        val preferred = Prefs.model(ctx)
        val has = models.any { it == preferred }
        val flash = models.filter { it.contains("flash") }.take(4)
        return buildString {
            append("المفتاح شغال ✓ — ${models.size} موديل متاح.")
            if (has) append("\n$preferred موجود.")
            else append("\n$preferred مش موجود — هنستخدم ${resolveModel(ctx, key)}.")
            if (flash.isNotEmpty()) append("\nflash: ${flash.joinToString(", ")}")
        }
    }
}
