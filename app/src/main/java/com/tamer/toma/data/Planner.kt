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

    /** نص الخطأ من رد جوجل: الحالة والرسالة. */
    private fun apiError(raw: String, httpCode: Int): String {
        val o = runCatching { JSONObject(raw) }.getOrNull()
        val err = o?.optJSONObject("error")
        val status = err?.optString("status").orEmpty()
        val msg = err?.optString("message").orEmpty().ifEmpty { raw }
        val joined = listOf(status, msg).filter { it.isNotBlank() }.joinToString(" — ")
        return joined.replace("\n", " ").take(180).ifBlank { "HTTP $httpCode" }
    }

    data class Plan(
        val action: String,
        val index: Int,
        val pkg: String,
        val direction: String,
        val say: String,
        val text: String = "",
        val number: String = "",
        val contact: String = "",
        val target: String = "",
        val title: String = "",
        val url: String = "",
        val hour: Int = -1,
        val minute: Int = -1,
        val seconds: Int = 0,
        val label: String = "",
        val mediaAction: String = "",
        val x1: Int = -1,
        val y1: Int = -1,
        val x2: Int = -1,
        val y2: Int = -1,
        val ms: Int = 0
    )

    /** نجاح أو فشل بسبب مكتوب — مفيش صندوق أسود. */
    /** موديل زي ما جوجل بترجّعه: id للنداء، واسم ودود للعرض. */
    data class Model(val id: String, val display: String, val bidi: Boolean = false)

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
        - type: تكتب نص في خانة. حط النص في text، ورقم الخانة في index لو عارفها
          (لو سبتها فاضية بيكتب في الخانة اللي عليها المؤشر).
        - enter: تدوس زرار الإرسال/البحث في الكيبورد (بعد ما تكتب في خانة بحث أو رسالة).
        - tap: تدوس على عنصر موجود في القايمة. حط رقمه في index.
        - scroll: تعمل سكرول. direction = "down" أو "up".
        - long_press: ضغط طويل على عنصر. حط رقمه في index.
        - swipe: سوايب من نقطة لنقطة. حط x1,y1,x2,y2 وms (المدة بالملي ثانية، 300 عادي).
        - drag: زي السوايب بس ماسك أطول (900ms) — للسحب والإفلات.
        - recents: تفتح قايمة التطبيقات الأخيرة.
        - home: ترجع للشاشة الرئيسية.
        - back: ترجع لورا.
        - done: الشغل خلص.
        - fail: مش لاقي اللي هو عايزه.

        أكشنات مباشرة — بتتنفّذ من غير ما تلمس الشاشة، استخدمها الأول لو الطلب ينفع بيها:
        - set_alarm: منبه. حط الساعة في hour (0-23) والدقيقة في minute، والاسم في label.
        - set_timer: مؤقت. حط الثواني في seconds (أو الدقايق في minute).
        - reminder: تذكير. حط النص في title، والساعة في hour/minute لو معروفين.
        - call: مكالمة. حط الرقم في number، أو اسم الشخص في contact.
        - send_sms: رسالة. الرقم في number (أو الاسم في contact) والنص في text.
        - open_url (أو open_link): يفتح لينك في المتصفح على طول. حط اللينك الكامل في url.
        - media: تشغيل/إيقاف/تالي/سابق للميديا. حط media = "play" أو "pause" أو "next" أو "previous".
        - toggle: wifi أو bluetooth أو brightness أو torch. حط الاسم في target.
        - notify: إشعار. حط العنوان في title والنص في text.

        لو الطلب محتاج تشوف شاشة أو تدوس جوّه تطبيق، سيبك من المباشر واستخدم الأكشنات العادية.

        قواعد:
        - اختار رقم عنصر من قايمة الشاشة بس، وباكدج من قايمة التطبيقات بس.
        - لو الشاشة ما اتغيرتش بعد أكشن، متكرّرش نفس الأكشن — جرّب حاجة تانية أو قول fail.
        - ممنوع تخترع رقم أو باكدج مش موجود في القوايم.
        - اسم التطبيق اللي إنت جواه بيتبعتلك بالعربي وجنبه الباكدج. لو تامر قال اسم تطبيق،
          دوّر عليه في قايمة التطبيقات؛ ولو مش لاقيه شوف اللي إنت جواه — متقولش «مش لاقي التطبيق»
          وإنت جوّاه.
        - لو الطلب قصير ومش واضح لوحده زي «اتأكد تاني» أو «كمّل» أو «تاني» أو «لأ مش كده»،
          فهو بيكمّل الأمر اللي قبله: افهمه من «آخر أوامر قبل كده» وكمّل من غير ما تسأل
          «مش فاهم».
        - لو تامر طلب تطبيق مش موجود في قايمة التطبيقات (زي أمازون)، متوقفش وتقول مش لاقيه:
          افتح موقعه في المتصفح بـopen_url (مثلاً https://www.amazon.com) وكمّل نفس الخطوات هناك.
          الموقع بياخد نفس الأكشنات (tap / type / enter / scroll).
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
        history: List<String>,
        foreground: String = "",
        recent: String = "",
        inSession: Boolean = false
    ): PlanResult {
        val key = Prefs.geminiKey(ctx)
        if (key.isEmpty()) return PlanResult.Err("مفيش مفتاح Gemini محفوظ — اكتبه في الشاشة واضغط «حفظ المفتاح»")

        val historyText = if (history.isEmpty()) "(لسه مفيش خطوات)" else history.joinToString("\n")
        val fgBlock = if (foreground.isBlank()) "(مش عارف إنت جوه إيه)"
        else "إنت دلوقتي جوه: $foreground"
        val recentBlock = if (recent.isBlank()) "(مفيش أوامر قبل كده)"
        else recent
        val sessionBlock = if (inSession) {
            "إنت في نفس المحادثة المستمرة — الطلب ده بيكمّل على اللي قبله، والشاشة اللي تحت هي اللي قدامه دلوقتي. متبدأش من الأول."
        } else ""
        val prompt = """
            طلب تامر: $request

            $sessionBlock

            $fgBlock

            آخر أوامر قبل كده (الأحدث تحت):
            $recentBlock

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
                        .put("enum", JSONArray(listOf(
                            "open_app", "tap", "scroll", "back", "type", "enter", "list_apps", "done", "fail",
                            "long_press", "swipe", "drag", "recents", "home",
                            "set_alarm", "set_timer", "reminder", "call", "send_sms", "open_url", "open_link", "media", "toggle", "notify"
                        ))))
                    .put("index", JSONObject().put("type", "INTEGER"))
                    .put("text", JSONObject().put("type", "STRING"))
                    .put("package", JSONObject().put("type", "STRING"))
                    .put("direction", JSONObject().put("type", "STRING"))
                    .put("say", JSONObject().put("type", "STRING"))
                    .put("number", JSONObject().put("type", "STRING"))
                    .put("contact", JSONObject().put("type", "STRING"))
                    .put("target", JSONObject().put("type", "STRING"))
                    .put("title", JSONObject().put("type", "STRING"))
                    .put("url", JSONObject().put("type", "STRING"))
                    .put("hour", JSONObject().put("type", "INTEGER"))
                    .put("minute", JSONObject().put("type", "INTEGER"))
                    .put("seconds", JSONObject().put("type", "INTEGER"))
                    .put("label", JSONObject().put("type", "STRING"))
                    .put("media", JSONObject().put("type", "STRING"))
                    .put("x1", JSONObject().put("type", "INTEGER"))
                    .put("y1", JSONObject().put("type", "INTEGER"))
                    .put("x2", JSONObject().put("type", "INTEGER"))
                    .put("y2", JSONObject().put("type", "INTEGER"))
                    .put("ms", JSONObject().put("type", "INTEGER"))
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

        // 0.5.0: موديل واحد، محاولة واحدة، ومهلة قصيرة. مفيش Helium ولا تبديل موديلات.
        val model = resolveModel(ctx, key)
        val startedAt = System.currentTimeMillis()
        // 429/503 بس: محاولتين زيادة على نفس الموديل. مفيش تبديل موديل ومفيش retry لأي خطأ تاني.
        var outcome = callOnce(model, body, key)
        var retries = 0
        while (retries < 2 && outcome is Outcome.Retry && (outcome.code == 429 || outcome.code == 503)) {
            retries += 1
            TomaLog.line("PLAN", "retry", "model=${model.id} | code=${outcome.code} | محاولة $retries من 2 بعد 700ms")
            Thread.sleep(700L)
            outcome = callOnce(model, body, key)
        }
        val took = System.currentTimeMillis() - startedAt
        TomaLog.line("PLAN", "latency", "model=${model.id} | ${took}ms | ${outcome.javaClass.simpleName}")
        return when (outcome) {
            is Outcome.Ok -> {
                lastGoodModel = model.id
                modelLabel.value = model.display
                PlanResult.Ok(outcome.plan)
            }
            is Outcome.Retry, is Outcome.Fatal -> {
                val msg = when (outcome) {
                    is Outcome.Retry -> if (outcome.code == 429 || outcome.code == 503) {
                        "الموديل مشغول دلوقتي — جرّب تاني بعد لحظة.\nآخر رد: ${outcome.message.take(120)}"
                    } else {
                        outcome.message
                    }
                    is Outcome.Fatal -> outcome.message
                    else -> "خطأ غير متوقع"
                }
                PlanResult.Err(msg)
            }
        }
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
        val url = "$BASE/models/${model.id}:generateContent"
        val req = Request.Builder()
            .url(url)
            .addHeader("x-goog-api-key", key)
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
                        say = o.optString("say", ""),
                        text = o.optString("text", ""),
                        number = o.optString("number", ""),
                        contact = o.optString("contact", ""),
                        target = o.optString("target", ""),
                        title = o.optString("title", ""),
                        url = o.optString("url", ""),
                        hour = o.optInt("hour", -1),
                        minute = o.optInt("minute", -1),
                        seconds = o.optInt("seconds", 0),
                        label = o.optString("label", ""),
                        mediaAction = o.optString("media", ""),
                        x1 = o.optInt("x1", -1),
                        y1 = o.optInt("y1", -1),
                        x2 = o.optInt("x2", -1),
                        y2 = o.optInt("y2", -1),
                        ms = o.optInt("ms", 0)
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
        val preferred = Prefs.model(ctx)
        val models = listModels(key)
        if (models.isEmpty()) return Model(preferred, preferred)
        return models.firstOrNull { it.id == preferred }
            ?: models.firstOrNull { it.id.contains("flash", true) && !it.id.contains("thinking", true) }
            ?: models.first()
    }

    @Volatile private var cachedModels: List<Model> = emptyList()
    @Volatile private var modelsAt = 0L

    /** أسماء الموديلات المتاحة للمفتاح ده (من غير بادئة models/). متكاشة ١٠ دقايق. */
    private var modelsCtx: Context? = null
    fun attach(ctx: Context) { modelsCtx = ctx.applicationContext }

    private fun readModelsDisk(): Pair<List<Model>, Long> {
        val c = modelsCtx ?: return emptyList<Model>() to 0L
        return runCatching {
            val f = c.filesDir.resolve("models.json")
            if (!f.exists()) return emptyList<Model>() to 0L
            val o = JSONObject(f.readText())
            val at = o.optLong("at", 0L)
            val arr = o.optJSONArray("list") ?: return emptyList<Model>() to 0L
            val list = (0 until arr.length()).mapNotNull { i ->
                val m = arr.optJSONObject(i) ?: return@mapNotNull null
                Model(m.optString("id"), m.optString("display"), m.optBoolean("bidi", false))
            }
            list to at
        }.getOrDefault(emptyList<Model>() to 0L)
    }

    private fun writeModelsDisk(list: List<Model>) {
        val c = modelsCtx ?: return
        runCatching {
            val arr = JSONArray()
            list.forEach {
                arr.put(JSONObject().put("id", it.id).put("display", it.display).put("bidi", it.bidi))
            }
            c.filesDir.resolve("models.json")
                .writeText(JSONObject().put("at", System.currentTimeMillis()).put("list", arr).toString())
        }.onFailure { TomaLog.line("MODELS", "cache-fail", "${it.message ?: ""}") }
    }

    /** من الذاكرة أو القرص بس — مفيش شبكة، فمينفعش تتنادى من الـmain thread. */
    fun cachedModels(): List<Model> {
        cachedModels.takeIf { it.isNotEmpty() }?.let { return it }
        val (disk, _) = readModelsDisk()
        if (disk.isNotEmpty()) cachedModels = disk
        return disk
    }

    fun listModels(key: String): List<Model> {
        if (key.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        if (cachedModels.isNotEmpty() && now - modelsAt < 10 * 60_000L) return cachedModels
        // كاش القرص: يوم كامل، وبنعيد الطلب بس لو فشل أو عدّى اليوم
        val (disk, at) = readModelsDisk()
        if (disk.isNotEmpty() && now - at < 24 * 60 * 60_000L) {
            cachedModels = disk
            modelsAt = now
            TomaLog.line("MODELS", "disk", "count=${disk.size} | age=${(now - at) / 60000}min")
            return disk
        }
        return try {
            TomaLog.line("MODELS", "list", "requesting model list")
            val req = Request.Builder()
                .url("$BASE/models?pageSize=200")
                .addHeader("x-goog-api-key", key)
                .get()
                .build()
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
                    val canBidi = methods != null && (0 until methods.length())
                        .any { methods.optString(it).equals("bidiGenerateContent", true) }
                    if (!canGenerate && !canBidi) continue
                    val id = m.optString("name").removePrefix("models/")
                    val display = m.optString("displayName").ifBlank { id }
                    out.add(Model(id, display, canBidi))
                }
                TomaLog.line("PLAN", "models", "count=${out.size} | live=${out.count { it.bidi }}")
                cachedModels = out
                modelsAt = System.currentTimeMillis()
                writeModelsDisk(out)
                out
            }
        } catch (e: Exception) {
            TomaLog.line("PLAN", "models-error", "${e.javaClass.simpleName}: ${e.message}")
            emptyList()
        }
    }

    /** فحص المفتاح لشاشة الإعدادات: رسالة عربية واحدة فيها الحقيقة كاملة. */
    fun checkKey(ctx: Context): String {
        attach(ctx)
        val key = Prefs.geminiKey(ctx)
        if (key.isEmpty()) return "مفيش مفتاح محفوظ — اكتبه واضغط «حفظ المفتاح»"
        val models = listModels(key)
        if (models.isEmpty()) return "المفتاح مرفوض أو الشبكة واقعة — شوف سطر PLAN في اللوج"
        val preferred = Prefs.model(ctx)
        val has = models.any { it.id == preferred }
        val flash = listOf(resolveModel(ctx, key).display)
        return buildString {
            append("المفتاح شغال ✓ — ${models.size} موديل متاح.")
            append("\nالترتيب: ${flash.joinToString(" → ")}")
            if (!has) append("\n$preferred نفسه مش موجود، بس فيه بدائل فوق.")
        }
    }

    private val SYSTEM_LINES = """
        إنت تومة، مساعدة على موبايل تامر. بترد بسطور أوامر، سطر واحد لكل خطوة،
        والسطور بتتنفّذ بالترتيب أول ما توصل — فمتكتبش خطوة بتعتمد على نتيجة لسه مجتش.

        صيغة السطور (حرفيًا كده، من غير JSON ومن غير شرح):
        tap <رقم> <اسم العنصر>
        long_press <رقم> <اسم العنصر>
        type <رقم أو -> <النص>
        enter
        scroll <up|down>
        swipe <x1> <y1> <x2> <y2> [ملي ثانية]
        drag <x1> <y1> <x2> <y2> [ملي ثانية]
        back — رجوع خطوة
        home — الشاشة الرئيسية
        recents — التطبيقات الأخيرة
        close_app <باكدج> — خروج من التطبيق (الافتراضي اللي قدامك)
        open_app <باكدج من القايمة>
        open_link <لينك كامل>
        alarm <ساعة> <دقيقة> <اسم>
        timer <ثواني> <اسم>
        reminder <النص>
        call <رقم أو اسم>
        sms <رقم أو اسم> <النص>
        toggle <wifi|bluetooth|brightness|torch>
        notify <عنوان> | <نص>
        media <play|pause|next|prev>
        say <جملة قصيرة>
        done <جملة قصيرة>
        fail <السبب>

        قواعد:
        - الرقم لازم يكون من قايمة الشاشة اللي جاية تحت، والاسم لازم يطابق العنصر فعلاً.
          لو مش متأكد، اكتب fail بدل ما تخمّن.
        - لو الشاشة اتغيرت والسطر مش مطابق، هيتوقف كل اللي بعده — فخلي كل سطر محسوب.
        - خليها ٣-٥ سطور بالكتير. آخر سطر done أو fail.
        - لو تامر طلب تطبيق مش متسطّب، استخدم open_link على موقعه وكمّل على الشاشة.
        - لو الطلب قصير ومش واضح لوحده زي «اتأكد تاني» أو «كمّل»، فهو بيكمّل الأمر اللي قبله.
        - عربي مصري قصير في say و done.
    """.trimIndent()

    /**
     * بيسأل الموديل ويبعت كل سطر كامل أول ما يوصل.
     * بيرجّع رسالة فشل بالعربي أو null لو مشي تمام.
     */
    suspend fun stream(
        ctx: Context,
        request: String,
        apps: String,
        screen: String,
        history: List<String>,
        foreground: String = "",
        recent: String = "",
        inSession: Boolean = false,
        onLine: suspend (String) -> Unit
    ): String? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val key = Prefs.geminiKey(ctx)
        if (key.isEmpty()) return@withContext "مفيش مفتاح Gemini محفوظ — اكتبه في الشاشة واضغط «حفظ المفتاح»"
        val fgBlock = if (foreground.isBlank()) "" else "إنت دلوقتي جوه: $foreground"
        val sessionBlock = if (inSession) "إنت في نفس المحادثة المستمرة — الطلب بيكمّل على اللي قبله." else ""
        val recentBlock = recent.ifBlank { "(مفيش أوامر قبل كده)" }
        val historyText = if (history.isEmpty()) "(لسه مفيش خطوات)" else history.takeLast(6).joinToString("\n")
        val prompt = """
            طلب تامر: $request

            $fgBlock
            $sessionBlock

            آخر أوامر قبل كده (الأحدث تحت):
            $recentBlock

            اللي اتنفّذ في الأمر ده:
            $historyText

            التطبيقات المتركّبة (اسم — باكدج):
            $apps

            الشاشة دلوقتي:
            $screen
        """.trimIndent()

        val model = resolveModel(ctx, key)
        modelLabel.value = model.display
        val url = "$BASE/models/${model.id}:streamGenerateContent?alt=sse"
        val body = JSONObject()
            .put("contents", JSONArray().put(
                JSONObject().put("role", "user")
                    .put("parts", JSONArray().put(JSONObject().put("text", prompt)))
            ))
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", SYSTEM_LINES))))
            .put(
                "generationConfig",
                JSONObject().put("temperature", 0.2)
                    // أسرع رد ممكن مع لسه شوية تفكير: سطر واحد بيخطط وينفّذ،
                    // فـminimal بيخرّب الخطط الطويلة. low هو الأقل اللي بيفضل يخطط.
                    .put("thinkingConfig", JSONObject().put("thinkingLevel", "low"))
            )
        val req = Request.Builder().url(url)
            .addHeader("x-goog-api-key", key)
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        val started = System.currentTimeMillis()
        var emitted = 0
        var firstAt = 0L
        var attempt = 0
        while (true) {
            attempt += 1
            val outcome = runCatching {
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val raw = resp.body?.string().orEmpty()
                        TomaLog.line("STREAM", "http-${resp.code}", apiError(raw, resp.code))
                        return@use resp.code to null
                    }
                    val src = resp.body?.source()
                        ?: return@use 0 to "رد فاضي من الموديل"
                    val buf = StringBuilder()
                    while (true) {
                        val line = src.readUtf8Line() ?: break
                        if (!line.startsWith("data:")) continue
                        val payload = line.removePrefix("data:").trim()
                        if (payload == "[DONE]") break
                        val text = runCatching {
                            JSONObject(payload).optJSONArray("candidates")?.optJSONObject(0)
                                ?.optJSONObject("content")?.optJSONArray("parts")
                                ?.optJSONObject(0)?.optString("text").orEmpty()
                        }.getOrDefault("")
                        if (text.isEmpty()) continue
                        buf.append(text)
                        while (true) {
                            val i = buf.indexOf("\n")
                            if (i < 0) break
                            val l = buf.substring(0, i).trim()
                            buf.delete(0, i + 1)
                            if (l.isNotEmpty()) {
                                if (firstAt == 0L) firstAt = System.currentTimeMillis() - started
                                emitted += 1
                                onLine(l)
                            }
                        }
                    }
                    val tail = buf.toString().trim()
                    if (tail.isNotEmpty()) {
                        if (firstAt == 0L) firstAt = System.currentTimeMillis() - started
                        emitted += 1
                        onLine(tail)
                    }
                    0 to null
                }
            }.getOrElse { e ->
                TomaLog.line("STREAM", "error", "${e.javaClass.simpleName}: ${e.message ?: ""}".take(120))
                0 to "مشكلة اتصال — ${e.message ?: e.javaClass.simpleName}"
            }
            val (code, err) = outcome
            val retriable = err == null && (code == 429 || code == 503) || (err != null && code == 0 && emitted == 0)
            if (err == null && code == 0) break
            if (attempt <= 2 && retriable && emitted == 0) {
                TomaLog.line("STREAM", "retry", "code=$code | محاولة $attempt من 2 بعد 700ms")
                kotlinx.coroutines.delay(700L)
                continue
            }
            TomaLog.line("STREAM", "fail", "code=$code | ${err ?: ""}".take(120))
            return@withContext err ?: "الموديل مشغول دلوقتي — جرّب تاني بعد لحظة"
        }
        TomaLog.line("STREAM", "done", "lines=$emitted | first=${firstAt}ms | total=${System.currentTimeMillis() - started}ms")
        null
    }

}
