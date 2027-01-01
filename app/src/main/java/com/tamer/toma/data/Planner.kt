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
    /** موديل زي ما جوجل بترجّعه: id للنداء، واسم ودود للعرض. */
    data class Model(val id: String, val display: String)

    /** آخر موديل رد فعلًا — بتتعرض في الشاشة. */
    val modelLabel = androidx.compose.runtime.mutableStateOf("")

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

        TomaLog.block("REQ", "prompt | chars=${prompt.length}", prompt, maxLines = 25)

        val models = candidateModels(key)
        if (models.isEmpty()) return PlanResult.Err("مفيش موديل متاح للمفتاح ده — دوس «افحص المفتاح»")

        var lastMessage = ""
        for (model in models) {
            var attempt = 0
            while (attempt < MAX_ATTEMPTS) {
                attempt += 1
                val startedAt = System.currentTimeMillis()
                val outcome = callOnce(model, body, key)
                val took = System.currentTimeMillis() - startedAt
                TomaLog.line("PLAN", "latency", "model=${model.id} | ${took}ms | ${outcome.javaClass.simpleName}")
                when (outcome) {
                    is Outcome.Ok -> {
                        lastGoodModel = model.id
                        modelLabel.value = model.display
                        TomaLog.line("PLAN", "ok", "model=${model.id} | name=${model.display} | attempt=$attempt")
                        return PlanResult.Ok(outcome.plan)
                    }
                    is Outcome.Retry -> {
                        lastMessage = outcome.message
                        TomaLog.line("PLAN", "retry", "model=${model.id} | ${outcome.code} | attempt=$attempt | ${outcome.message.take(80)}")
                        if (attempt < MAX_ATTEMPTS) {
                            runCatching { Thread.sleep(BACKOFF_MS * attempt) }
                        }
                    }
                    is Outcome.Fatal -> {
                        // 400/401/403: مفيش فايدة من موديل تاني ولا محاولة تانية
                        TomaLog.line("PLAN", "fatal", "model=${model.id} | ${outcome.code} | ${outcome.message.take(100)}")
                        return PlanResult.Err(outcome.message)
                    }
                }
            }
            TomaLog.line("PLAN", "model-skip", "model=${model.id} مش متاح دلوقتي — بجرّب اللي بعده")
        }
        TomaLog.line("PLAN", "all-busy", models.joinToString(",") { it.id })
        return PlanResult.Err(
            "الموديل مشغول دلوقتي (كل المحاولات رجعت مشغولة). جرّب تاني بعد لحظة." +
                if (lastMessage.isNotBlank()) "\nآخر رد: ${lastMessage.take(120)}" else ""
        )
    }

    /** نص الخطأ من رد جوجل: الحالة والرسالة. */
    private fun apiError(raw: String, httpCode: Int): String {
        val o = runCatching { JSONObject(raw) }.getOrNull()
        val err = o?.optJSONObject("error")
        val status = err?.optString("status").orEmpty()
        val msg = err?.optString("message").orEmpty().ifEmpty { raw }
        val joined = listOf(status, msg).filter { it.isNotBlank() }.joinToString(" — ")
        return joined.replace("\n", " ").take(180).ifBlank { "HTTP $httpCode" }
    }

    private const val MAX_ATTEMPTS = 3
    private const val BACKOFF_MS = 400L

    @Volatile private var lastGoodModel: String = ""

    private sealed class Outcome {
        data class Ok(val plan: Plan) : Outcome()
        data class Retry(val code: Int, val message: String) : Outcome()
        data class Fatal(val code: Int, val message: String) : Outcome()
    }

    private fun callOnce(model: Model, body: JSONObject, key: String): Outcome {
        val url = "$BASE/models/${model.id}:generateContent?key=$key"
        val req = Request.Builder()
            .url(url)
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        return try {
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                TomaLog.block("RESP", "http=${resp.code} | model=${model.id}", raw, maxLines = 12)
                if (!resp.isSuccessful) {
                    val detail = apiError(raw, resp.code)
                    return when (resp.code) {
                        429, 500, 502, 503, 504 -> Outcome.Retry(resp.code, detail)
                        else -> Outcome.Fatal(resp.code, "جيميني رد ${resp.code}: $detail")
                    }
                }
                val text = JSONObject(raw)
                    .optJSONArray("candidates")?.optJSONObject(0)
                    ?.optJSONObject("content")?.optJSONArray("parts")
                    ?.optJSONObject(0)?.optString("text").orEmpty()
                if (text.isBlank()) {
                    return Outcome.Retry(resp.code, "رد فاضي من الموديل")
                }
                val o = JSONObject(text)
                Outcome.Ok(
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
            TomaLog.line("PLAN", "error", "${model.id} | $why")
            // مشكلة شبكة: تستاهل محاولة تانية بنفس الموديل
            Outcome.Retry(0, "مشكلة اتصال — $why")
        }
    }

    /**
     * ترتيب التفضيل، متفلتر على اللي المفتاح شايفه فعلًا:
     * 3.5 Flash Lite → 3.8 Flash → Helium → Hydrogen → أي flash.
     * Helium بقى احتياطي مش أول اختيار: جرّبناه واتأخر ٣٠ ثانية.
     * دالة واحدة صغيرة عشان إضافة مزوّدين تانيين بعدين تبقى سهلة.
     */
    private fun candidateModels(key: String): List<Model> {
        val models = listModels(key)
        if (models.isEmpty()) return emptyList()
        val ordered = LinkedHashSet<Model>()
        fun addMatching(needle: String) {
            models.filter {
                it.id.contains(needle, true) || it.display.contains(needle, true)
            }.forEach { ordered.add(it) }
        }
        // الترتيب عن تجربة: flash-lite بيرد في ثانية أو اتنين، Helium اتأخر ٣٠ ثانية.
        addMatching("3.5-flash-lite")
        addMatching("3.8")
        addMatching("helium")
        addMatching("hydrogen")
        models.filter {
            it.id.contains("flash", true) || it.display.contains("flash", true)
        }.forEach { ordered.add(it) }
        if (ordered.isEmpty()) models.take(2).forEach { ordered.add(it) }
        return ordered.take(4).toList()
    }

    /**
     * بيتأكد إن اسم الموديل موجود فعلًا للمفتاح ده، ولو مش موجود ياخد أول موديل
     * flash متاح. النتيجة بتتكاش ١٠ دقايق.
     */
    fun resolveModel(ctx: Context, key: String): Model {
        val ordered = candidateModels(key)
        return ordered.firstOrNull() ?: Model(Prefs.model(ctx), Prefs.model(ctx))
    }

    @Volatile private var cachedModels: List<Model> = emptyList()
    @Volatile private var modelsAt = 0L

    /** أسماء الموديلات المتاحة للمفتاح ده (من غير بادئة models/). متكاشة ١٠ دقايق. */
    fun listModels(key: String): List<Model> {
        if (key.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        if (cachedModels.isNotEmpty() && now - modelsAt < 10 * 60_000L) return cachedModels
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
                val out = ArrayList<Model>()
                for (i in 0 until arr.length()) {
                    val m = arr.optJSONObject(i) ?: continue
                    val methods = m.optJSONArray("supportedGenerationMethods")
                    val canGenerate = methods == null || (0 until methods.length())
                        .any { methods.optString(it).equals("generateContent", true) }
                    if (!canGenerate) continue
                    val id = m.optString("name").removePrefix("models/")
                    val display = m.optString("displayName").ifBlank { id }
                    out.add(Model(id, display))
                }
                TomaLog.line("PLAN", "models", "count=${out.size}")
                cachedModels = out
                modelsAt = System.currentTimeMillis()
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
        val ordered = candidateModels(key)
        val preferred = Prefs.model(ctx)
        val has = models.any { it.id == preferred }
        val flash = ordered.take(4).map { it.display }
        return buildString {
            append("المفتاح شغال ✓ — ${models.size} موديل متاح.")
            append("\nالترتيب: ${flash.joinToString(" → ")}")
            if (!has) append("\n$preferred نفسه مش موجود، بس فيه بدائل فوق.")
        }
    }
}
