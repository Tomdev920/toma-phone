package com.tamer.toma.live

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Base64
import com.tamer.toma.access.AgentLoop
import com.tamer.toma.data.Prefs
import com.tamer.toma.data.TomaLog
import com.tamer.toma.voice.VoiceRunner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * وضع Live: جلسة صوت واحدة مفتوحة على BidiGenerateContent.
 * المايك 16kHz طالع، الرد 24kHz نازل، وأداة واحدة بتاخد سطور أوامر
 * وبتنفّذها بنفس المنفّذ بتاع الوضع الحالي.
 *
 * الوضع الحالي مالوش أي علاقة بالملف ده — لو الجلسة فشلت بنرجع له على طول.
 */
object LiveSession {

    private const val DEFAULT_MODEL = "gemini-4-live"

    private const val WS_BASE =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    private const val MIC_RATE = 16_000
    private const val OUT_RATE = 24_000
    private const val FRAME_BYTES = 3200 // ~100ms @16k mono PCM16
    private const val MIC_GAIN = 3.0
    /** قمة تعني إنه بيتكلم فعلًا وسط رد تومة. */
    private const val BARGE_PEAK = 4000
    // أقل قمة تتحسب كلام. تحته = سكوت. مش بوابة: الصوت بيتبعت دايمًا، دي للمعلومة بس.
    private const val SILENCE_PEAK = 600

    /** قد إيه سكوت قبل ما الفقاعة تقول «مش سامعك». */
    private const val SILENT_LABEL_MS = 5000L
    private const val STREAM_END_SILENCE_MS = 500L
    // كام فريم متتالي فوق حد الصوت قبل ما نعتبره كلام (الفريم ~100ms)
    private const val SPEECH_FRAMES_MIN = 3
    /** تحت الرقم ده الفريم سكوت مش كلام. */
    /** أقصى عمر للجلسة قبل تدوير هادي. */
    private const val ROTATE_MS = 45_000L
    private const val IDLE_CLOSE_MS = 60_000L
    private const val MAX_SESSION_MS = 10 * 60_000L

    private val http = OkHttpClient.Builder()
        .pingInterval(6, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** ثريد تنفيذ واحد — الأوامر بتتصف عليه. */
    private val execDispatcher = java.util.concurrent.Executors
        .newSingleThreadExecutor { r -> Thread(r, "toma-exec") }
        .asCoroutineDispatcher()
    private val execScope = CoroutineScope(SupervisorJob() + execDispatcher)
    private val seenCommands = java.util.Collections.synchronizedMap(LinkedHashMap<String, Long>())
    @Volatile var confirmed = false

    /** آخر أمر اتأكد واتنفّذ — عشان إعادة النداء من الموديل ماتنفّذوش تاني. */
    @Volatile private var confirmedKey = ""
    @Volatile private var confirmedAt = 0L
    @Volatile private var confirmedVerb = ""

    private fun markConfirmedRun(verb: String, lines: String) {
        confirmedKey = normKey(lines)
        confirmedVerb = verb
        confirmedAt = SystemClock.elapsedRealtime()
    }

    private fun alreadyRanConfirmed(lines: String): Boolean {
        if (confirmedKey.isEmpty()) return false
        if (SystemClock.elapsedRealtime() - confirmedAt > 20_000L) return false
        return confirmedKey == normKey(lines)
    }
    @Volatile var pendingVerb = ""
    @Volatile var pendingLines = ""
    @Volatile var pendingAt = 0L
    @Volatile var pendingTurn = 0
    @Volatile var turnCounter = 0
    private var ws: WebSocket? = null
    @Volatile var mic: AudioRecord? = null
    private var micSource = MediaRecorder.AudioSource.MIC
    private var audioManager: android.media.AudioManager? = null
    private var out: AudioTrack? = null
    private var readerJob: Job? = null
    private var guardJob: Job? = null

    private val active = AtomicBoolean(false)
    @Volatile private var lastActivity = 0L
    @Volatile private var startedAt = 0L
    @Volatile private var resumeHandle: String = ""
    @Volatile var appCtx: Context? = null
    @Volatile private var firstAudioAt = 0L
    @Volatile private var firstActionAt = 0L
    @Volatile private var openAt = 0L
    /** مش بنبعت صوت غير بعد setupComplete */
    @Volatile var ready = false
    @Volatile private var firstFrameLogged = false
    @Volatile private var setupSent = false
    @Volatile private var micChunks = 0L
    @Volatile private var micBytes = 0L
    @Volatile private var micLoggedAt = 0L
    @Volatile private var playBytes = 0L
    @Volatile private var frames = 0L
    @Volatile private var firstChunkLogged = false
    @Volatile private var playLoggedAt = 0L
    @Volatile private var playBadLoggedAt = 0L
    @Volatile private var micPeak = 0
    @Volatile private var gain = MIC_GAIN
    @Volatile private var speaking = false
    @Volatile private var playbackEndsAt = 0L
    @Volatile private var micMuted = 0L
    @Volatile private var muteSince = 0L
    @Volatile private var muteLogged = false
    @Volatile private var windowMax = 0
    @Volatile private var micStartedAt = 0L
    @Volatile private var micIdleLoggedAt = 0L
    @Volatile private var gatedFrames = 0L
    @Volatile private var noiseFloor = 0
    @Volatile private var gateLoggedAt = 0L
    @Volatile private var turnArmed = false
    @Volatile private var armedUntil = 0L
    @Volatile private var energySeen = false
    @Volatile private var armedPeak = 0
    @Volatile private var sessionOpenedAt = 0L
    @Volatile private var speechBlockedLogged = false
    @Volatile private var mediaMuted = false
    /** الفحص مرة واحدة بس في عمر العملية. */
    @Volatile private var probed = false
    @Volatile private var rollingMax = 0
    @Volatile private var zeroSince = 0L
    @Volatile private var raw5Max = 0
    @Volatile private var preferredInput: android.media.AudioDeviceInfo? = null
    private var deviceCallback: android.media.AudioDeviceCallback? = null
    @Volatile private var zeroReported = false
    @Volatile private var audioFirstLogged = false
    private var savedMusicVolume = -1
    private var focusRequest: android.media.AudioFocusRequest? = null
    @Volatile private var speechEndedAt = 0L
    @Volatile var useRealtimeConfig = true
    @Volatile var resumeAt = 0L
    /** اتسجّل مقبض resume في الـsetup اللي اتبعت؟ بنفرّق بيه بين رفض الاستكمال ورفض الإعداد. */
    @Volatile private var handleSent = false
    @Volatile private var freshTried = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var switchedToMic = false
    @Volatile private var toolBusy = false
    @Volatile private var lastFrameHash = 0
    @Volatile private var lastFrameAt = 0L
    @Volatile private var framesSent = 0L
    @Volatile private var framesSkipped = 0L
    @Volatile private var sendTextNext = true
    private var screenJob: Job? = null
    @Volatile private var sockId = 0
    @Volatile private var actionMode = false
    private val cancelledToolCallIds = java.util.Collections.synchronizedSet(HashSet<String>())
    private val reconnecting = AtomicBoolean(false)
    @Volatile private var forceFrame = false
    @Volatile private var lastSkipReason = ""
    @Volatile private var encodedFor = 0
    @Volatile private var encodedJpeg: ByteArray? = null
    /** سطر لكل شانك صوت — للتشخيص بس، مقفول. */
    private const val DEBUG_CHUNK_LOGS = false

    /** نوع آخر فريم من السيرفر وعدد مراته ورا بعض — بنلخصهم بدل سطر لكل فريم. */
    @Volatile private var lastFrameKind = ""
    @Volatile private var lastFrameRun = 0

    @Volatile private var sentChunks = 0L
    @Volatile private var sentBytes = 0L
    @Volatile private var sendLoggedAt = 0L
    @Volatile private var sendFirstLogged = false
    @Volatile private var serverContentSeen = 0L
    @Volatile private var scKeysLogged = false
    @Volatile var candidates: List<String> = emptyList()
    @Volatile var candIndex = 0
    @Volatile private var heardText = ""
    /** نص الدور الحالي زي ما السيرفر بيبعتّه (ممكن يجي أجزاء) — التأكيد بيتقاس على النص الكامل. */
    @Volatile private var turnHeard = ""
    /** إمتى بدأ الدور اللي بيتكلم فيه دلوقتي — بنعرف بيه إن كلامه ده رد على سؤال البوابة. */
    @Volatile private var pendingTurnStart = 0L
    @Volatile private var saidText = ""
    @Volatile private var noReplyLogged = false
    private var aec: android.media.audiofx.AcousticEchoCanceler? = null
    private var ns: android.media.audiofx.NoiseSuppressor? = null
    private var agc: android.media.audiofx.AutomaticGainControl? = null
    private var micBad = 0
    private var micBadLoggedAt = 0L

    fun isActive(): Boolean = active.get()

    /**
     * pre-open: الجلسة بتفتح والتطبيق جه قدام، عشان الدوسة تبدأ تسمع على طول.
     * الاتصال وsetupComplete هما التكلفة الكبيرة، والمايك بيفضل مقفول لحد الدوسة.
     * الجلسة المفتوحة من غير استخدام بتتقفل بحارس السكوت الموجود (60 ثانية).
     */
    fun prewarm(ctx: Context) {
        if (active.get()) {
            if (ready) TomaLog.line("LIVE", "prewarm", "reused | الجلسة مفتوحة أصلًا")
            return
        }
        prewarmAt = SystemClock.elapsedRealtime()
        prewarmHold = true
        val err = start(ctx)
        if (err != null) {
            prewarmAt = 0L
            prewarmHold = false
            TomaLog.line("LIVE", "prewarm", "fail | ${err.take(80)}")
        }
    }

    /** الدوسة على الفقاعة: لو فيه جلسة prewarm بنكمل بيها ونفتح المايك بس. */
    fun releasePrewarm(ctx: Context): Boolean {
        if (!active.get()) return false
        val held = prewarmHold
        prewarmHold = false
        lastActivity = SystemClock.elapsedRealtime()
        val since = if (prewarmAt > 0L) SystemClock.elapsedRealtime() - prewarmAt else -1L
        TomaLog.line("LIVE", "prewarm", "reused | ready=$ready | held=$held | ${since}ms من الفتح")
        if (ready && mic == null) startMic(ctx)
        return true
    }

    fun isReconnecting(): Boolean = reconnecting.get()

    /** بعد أي تغيير في المسار بنعيد تثبيت مايك الموبايل. */
    private fun reapplyPreferred() {
        val p = preferredInput ?: return
        val m = mic ?: return
        val ok = runCatching { m.setPreferredDevice(p) }.getOrDefault(false)
        TomaLog.line("MIC", "route-keep", "${devTypeName(p.type)}:${p.productName} | ok=$ok")
    }

    /** اسم نوع جهاز الإدخال — الدالة الساكنة مش موجودة في كل نسخ الـSDK. */
    private fun devTypeName(type: Int): String = when (type) {
        android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC -> "builtin_mic"
        android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "bt_sco"
        android.media.AudioDeviceInfo.TYPE_BLE_HEADSET -> "ble_headset"
        android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired_headset"
        android.media.AudioDeviceInfo.TYPE_USB_HEADSET -> "usb_headset"
        android.media.AudioDeviceInfo.TYPE_USB_DEVICE -> "usb"
        android.media.AudioDeviceInfo.TYPE_TELEPHONY -> "telephony"
        android.media.AudioDeviceInfo.TYPE_FM_TUNER -> "fm"
        android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC + 1000 -> "other"
        else -> "type$type"
    }

    /** نداء أداة من الموديل: run بسطور حرّة، أو move بحركة واحدة من القاموس. */
    data class ToolCall(
        val id: String,
        val name: String,
        val lines: String
    )

    // ---------- مطابقة جهات الاتصال لبوابة التأكيد ----------

    @Volatile private var contactCache: List<com.tamer.toma.data.TomaNames.Person> = emptyList()
    @Volatile private var contactCacheAt = 0L
    private const val CONTACT_TTL_MS = 5 * 60_000L

    private fun peopleSnapshot(): List<com.tamer.toma.data.TomaNames.Person> {
        val now = SystemClock.elapsedRealtime()
        if (contactCache.isNotEmpty() && now - contactCacheAt < CONTACT_TTL_MS) return contactCache
        val ctx = appCtx ?: return emptyList()
        if (ctx.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return emptyList()
        val out = ArrayList<com.tamer.toma.data.TomaNames.Person>()
        runCatching {
            ctx.contentResolver.query(
                android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER
                ), null, null, null
            )?.use { c ->
                while (c.moveToNext() && out.size < 3000) {
                    val name = c.getString(0)?.trim().orEmpty()
                    val num = c.getString(1)?.filter { it.isDigit() || it == '+' }.orEmpty()
                    if (name.isNotEmpty() && num.length >= 5) {
                        out.add(com.tamer.toma.data.TomaNames.Person(name, num))
                    }
                }
            }
        }.onFailure { TomaLog.line("GATE", "contacts-failed", "${it.message ?: ""}") }
        contactCache = out
        contactCacheAt = now
        return out
    }

    /** اتصال بلا تأكيد: رقم صريح، أو اسم مطابق تمامًا/كلمة قرابة عند حد واحد بس. */
    private fun exactCallTarget(raw: String): Boolean {
        val t = raw.trim()
        if (t.isEmpty()) return false
        val digits = t.filter { it.isDigit() || it == '+' }
        if (digits.length >= 5) return true
        val people = peopleSnapshot()
        if (people.isEmpty()) return false
        return com.tamer.toma.data.TomaNames.instant(t, people) is com.tamer.toma.data.TomaNames.Match.One
    }

    /** كام مللي ثانية من غير صوت مسموع — للفقاعة. */
    fun silentForMs(): Long {
        if (!active.get() || !ready) return 0L
        // لسه مفيش ولا فريم من المايك: مفيش حكم على السكوت أصلًا.
        // الساعة كانت بتبدأ من لحظة فتح الجلسة، فالسطر كان بيتكتب قبل أول فريم
        // والأرضية بتقرا صفر — «مش سامعك» من غير ما يكون فيه حاجة تتقاس.
        if (micChunks == 0L) return 0L
        // وقت ما تومة بتتكلم مفيش كلام من المستخدم — السكوت هنا مش عيب، والفقاعة بتقول «برد».
        if (speaking) return 0L
        val base = if (lastAudibleAt > 0L) lastAudibleAt else sessionOpenedAt
        if (base == 0L) return 0L
        // نفس الساعة اللي بيتكتب بيها lastAudibleAt وsessionOpenedAt (elapsedRealtime).
        // currentTimeMillis هنا كان بيرجّع فرق فلكي، فالفقاعة كانت تقول «مش سامعك» على طول.
        val ms = SystemClock.elapsedRealtime() - base
        if (ms > SILENT_LABEL_MS && !silentLogged) {
            silentLogged = true
            TomaLog.line("PANEL", "silent", "raw=$lastRawPeak | floor=$noiseFloor | mic=$micChunks | ms=$ms")
        }
        return ms
    }

    /** آخر مرة القمة كانت مسموعة — الفقاعة بتقول «مش سامعك» لو عدّى وقت. */
    @Volatile var lastAudibleAt = 0L

    /** آخر قمة خام، للّوج بس. */
    @Volatile private var lastRawPeak = 0

    /** كتبنا PANEL | silent في الجلسة دي؟ عشان اللوج ما يتكررش كل تِك. */
    @Volatile private var silentLogged = false

    // ---------- نص أولًا (أسرع) ----------

    /** آخر طلب قاله هو — بيستخدم في مطابقة المنتج قبل الدوس. */
    @Volatile var lastUserRequest = ""

    /**
     * كلام بيدّعي فعل («دورت»، «فتحت»، «دوست») من غير أي أداة اتنفّذت في النوبة دي.
     * الفقاعة مابتعرضهوش: المستخدم ما يسمعش فعل ماحصلش.
     */
    @Volatile private var toolCallsThisTurn = 0
    /** اترفض ادّعاء في النوبة دي؟ بعدها الكلام بيقف لحد ما أداة تتنفّذ فعلاً. */
    @Volatile private var claimRejectedThisTurn = false
    /** كام أداة ورا بعض في نفس الهدف — سقف للأوامر الطويلة. */
    @Volatile private var continueStreak = 0
    /** أفعال اتأكدت في النوبة دي — ممنوع نسأل عليها تاني. */
    private val confirmedThisTurn = HashSet<String>()
    /** set-of-mark: صورة مرقّمة إنقاذية. حد أقصى صورة كل ٣ خطوات، وممنوعة وقت الإعادة. */
    @Volatile private var lastShotStep = -99
    @Volatile private var stepCount = 0
    @Volatile private var tapFailsOnScreen = 0
    @Volatile private var lastShotSig = ""
    /** شاشات اتحلّت بالصورة: المرة الجاية الشجرة لوحدها تكفي. */
    private val solvedByImage = HashSet<String>()
    private val MAX_CONTINUE = 10

    /** ادّعاءات الإرسال: محتاجة فعل إرسال ناجح فعلًا في نفس الهدف. */
    private val SEND_CLAIM_WORDS = listOf("اتبعتت", "اتبعت", "بعتت", "أرسلت", "ارسلت", "sent", "i sent")

    private fun sendClaimBacked(): Boolean =
        com.tamer.toma.access.AgentLoop.lastRunOk &&
            com.tamer.toma.access.AgentLoop.lastRunKind in setOf("enter", "sms", "tap")

    private val CLAIM_WORDS = listOf(
        "دورت", "بحثت", "فتحت", "دوست", "ضغطت", "قفلت", "قفلته", "بعتت", "بعت",
        "مسحت", "حذفت", "شغلت", "نزلت", "كتبت", "عملت", "جربت",
        "i searched", "i opened", "i tapped", "i sent", "i closed", "i tried"
    )

    private val OPEN_REQUEST_WORDS = listOf("افتح", "افتحي", "شغل", "شغلي", "open")

    /** آخر طلب كان «افتح تطبيق»؟ */
    private fun lastRequestWasOpen(): Boolean {
        val r = lastUserRequest.trim().lowercase()
        if (r.isEmpty()) return false
        return OPEN_REQUEST_WORDS.any { r.contains(it) }
    }

    private fun looksLikeClaim(t: String): Boolean {
        val low = t.lowercase()
        return CLAIM_WORDS.any { low.contains(it) }
    }

    /**
     * صورة مرقّمة للشاشة — إنقاذ بس، ومحكومة بخمس قواعد:
     * الشجرة الأول، أربع حالات بس، ممنوع في الإعادة، صورة كل ٣ خطوات كحد أقصى،
     * والشاشة اللي اتحلّت بالصورة بتتسجل عشان الشجرة تكفي بعد كده.
     */
    /** فشل دوس بالاسم: اتنين على نفس الشاشة = الصورة المرقّمة بقت مسموحة. */
    fun noteTapFailure(pkg: String) {
        tapFailsOnScreen += 1
        TomaLog.line("SOM", "tap-fail", "pkg=$pkg | fails=$tapFailsOnScreen")
        if (tapFailsOnScreen >= 2) {
            tapFailsOnScreen = 0
            maybeSendNumberedShot("tap-failed-twice")
        }
    }

    fun maybeSendNumberedShot(reason: String) {
        val ctx = appCtx ?: return
        val svc = com.tamer.toma.access.TomaAccessibilityService.instance ?: return
        val sig = runCatching { svc.screenFingerprint() }.getOrDefault("")
        if (sig.isNotEmpty() && solvedByImage.contains(sig)) {
            TomaLog.line("SOM", "skip-solved", "sig=$sig")
            return
        }
        stepCount += 1
        if (stepCount - lastShotStep < 3) {
            TomaLog.line("SOM", "skip-rate", "step=$stepCount | last=$lastShotStep")
            return
        }
        val shot = runCatching { svc.takeScreenBitmap() }.getOrNull()
        if (shot == null) {
            TomaLog.line("SOM", "no-shot", "reason=$reason")
            return
        }
        val els = runCatching { svc.dumpScreen() }.getOrDefault(emptyList())
        val marked = runCatching {
            com.tamer.toma.access.NumberedShot.mark(shot, els, sig)
        }.getOrNull() ?: return
        if (marked.byNumber.isEmpty()) {
            TomaLog.line("SOM", "no-marks", "reason=$reason")
            return
        }
        lastShotStep = stepCount
        lastShotSig = sig
        val ok = sendImage(marked.bitmap)
        TomaLog.line("SOM", "sent", "reason=$reason | marks=${marked.byNumber.size} | ok=$ok | sig=$sig")
    }

    /** بيبعت الصورة للجلسة. لو الشكل مش مدعوم بيتسجل وبنكمل بالشجرة. */
    private fun sendImage(bmp: android.graphics.Bitmap): Boolean {
        val socket = ws ?: return false
        return runCatching {
            val bos = java.io.ByteArrayOutputStream()
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 70, bos)
            val b64 = android.util.Base64.encodeToString(bos.toByteArray(), android.util.Base64.NO_WRAP)
            // mediaChunks مهجور على الموديل ده (أول صورة بس هي اللي بتتقري)،
            // فالصورة بتروح كجزء من نوبة clientContent
            val part = JSONObject().put(
                "inlineData",
                JSONObject().put("mimeType", "image/jpeg").put("data", b64)
            )
            val frame = JSONObject().put(
                "clientContent",
                JSONObject()
                    .put("turns", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(part))))
                    .put("turnComplete", false)
            )
            socket.send(frame.toString())
            true
        }.onFailure { TomaLog.line("SOM", "send-fail", "${it.javaClass.simpleName}: ${it.message ?: ""}".take(80)) }
            .getOrDefault(false)
    }

    /** وضع صامت: مبنشغّلش صوت الرد، بنقرا النص من outputTranscription. */
    @Volatile private var silentOut = true

    /** الجلسة الحالية نص ولا صوت — بيتسجّل في اللوج. */
    @Volatile private var lastSpokenText = ""

    /** الصوت مقفول افتراضيًا في كل الحالات. بيتفتح لدور واحد بس لما يقول «اتكلم». */
    @Volatile private var speakOnce = false
    @Volatile private var silentDropLogged = false

    private fun shouldSpeak(): Boolean = speakOnce

    /** «اتكلم / اتكلمي» = الدور الجاي بصوت، وبعدها يرجع نص. */
    private fun isSpeakRequest(raw: String): Boolean {
        val t = raw.lowercase()
        return t.contains("اتكلم") || t.contains("إتكلم") || t.contains("تكلمي") ||
            t.contains("قول بصوت") || t.contains("بالصوت") || t.contains("speak")
    }

    /** رد الموديل النصي: بيظهر في الفقاعة، وبيتقال بس لو لازم يسمعه. */
    private fun onModelText(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        // ادّعاء فعل من غير أداة: بيترمي ومابيتقالش
        // بعد أول رفض: مفيش كلام خالص لحد ما أداة تتنفّذ. إعادة الصياغة ممنوعة
        if (claimRejectedThisTurn && toolCallsThisTurn == 0) {
            TomaLog.line("CLAIM", "muted", "toolCalls=0 | ${t.take(40)}")
            return
        }
        // ادّعاء إرسال من غير إرسال ناجح: بيترمي حتى لو أداة اتندهت في النوبة
        val low = t.lowercase()
        if (SEND_CLAIM_WORDS.any { low.contains(it) } && !sendClaimBacked()) {
            claimRejectedThisTurn = true
            TomaLog.line("CLAIM", "rejected-send", "kind=${com.tamer.toma.access.AgentLoop.lastRunKind} | ok=${com.tamer.toma.access.AgentLoop.lastRunOk} | ${t.take(50)}")
            return
        }
        if (toolCallsThisTurn == 0 && looksLikeClaim(t)) {
            claimRejectedThisTurn = true
            TomaLog.line("CLAIM", "rejected", "toolCalls=0 | ${t.take(60)}")
            return
        }
        // طلب فتح تطبيق من غير أي أداة: الرد بيترمي، والطلب لازم يعدّي على open_app
        if (toolCallsThisTurn == 0 && lastRequestWasOpen()) {
            TomaLog.line("CLAIM", "rejected-open", "toolCalls=0 | ${lastUserRequest.take(40)} | ${t.take(40)}")
            return
        }
        com.tamer.toma.voice.VoiceRunner.setSayText(t.take(400))
        if (shouldSpeak() && t != lastSpokenText) {
            lastSpokenText = t
            speakOnce = false // دور واحد بس بالصوت
            TomaLog.line("LIVE", "speak-once", "requested | ${t.take(40)}")
            runCatching { com.tamer.toma.voice.VoiceController.speak(t) }
        } else {
            TomaLog.line("LIVE", "text-out", t.take(60))
        }
    }

    // ---------- pre-open: الجلسة بتفتح قبل ما يدوس ----------

    /** إمتى بدأ الـprewarm (elapsedRealtime) — للّوج. */
    @Volatile private var prewarmAt = 0L

    /** مفتوحة استعدادًا: الاتصال وsetupComplete بس، والمايك يستنى الدوسة. */
    @Volatile private var prewarmHold = false

    /** بيرجّع رسالة خطأ بالعربي، أو null لو الجلسة فتحت. */
    fun start(ctx: Context): String? {
        val app = ctx.applicationContext
        if (active.get()) return null
        val key = Prefs.geminiKey(app)
        if (key.isEmpty()) return "مفيش مفتاح Gemini — الوضع الحالي شغال بيه، حطّه الأول"
        if (candidates.isEmpty()) candidates = liveCandidates()
        if (candIndex >= candidates.size) candIndex = 0
        val model = candidates.getOrNull(candIndex)
            ?: return "المفتاح مش شايف موديل Live — هيفضل على الوضع الحالي"
        TomaLog.line("LIVE", "model", "$model | ${candIndex + 1}/${candidates.size}")

        appCtx = app
        // وضع صامت (افتراضي): الصوت بيتولد بس مش بيتشغّل، والنص من الترانسكريبت
        silentOut = com.tamer.toma.data.Prefs.silent(app)
        TomaLog.line("LIVE", "output-mode", if (silentOut) "silent" else "voice")
        // عدد التطبيقات في الفهرس مع كل جلسة — السؤال «الفهرس كام» بيتجاوب من اللوج مباشرة
        runCatching {
            val n = com.tamer.toma.data.AppIndex.cached(app).size
            TomaLog.line("APPS", "index", "count=$n")
            if (n == 0) com.tamer.toma.data.AppIndex.refreshAsync(app)
        }
        active.set(true)
        startedAt = SystemClock.elapsedRealtime()
        lastActivity = startedAt
        firstAudioAt = 0L
        firstActionAt = 0L
        openAt = 0L
        ready = false
        firstFrameLogged = false
        setupSent = false
        micChunks = 0L
        micBytes = 0L
        micPeak = 0
        gain = MIC_GAIN
        speaking = false
        playbackEndsAt = 0L
        sessionOpenedAt = SystemClock.elapsedRealtime()
        lastFrameKind = ""
        lastFrameRun = 0
        lastAudibleAt = 0L
        lastRawPeak = 0
        silentLogged = false
        speechBlockedLogged = false
        micMuted = 0L
        gatedFrames = 0L
        rollingMax = 0
        audioFirstLogged = false
        noiseFloor = 0
        gateLoggedAt = 0L
        turnArmed = false
        armedUntil = 0L
        energySeen = false
        armedPeak = 0
        freshTried.set(false)
        muteSince = 0L
        muteLogged = false
        windowMax = 0
        switchedToMic = false
        toolBusy = false
        actionMode = false
        lastFrameHash = 0
        lastFrameAt = 0L
        framesSent = 0L
        framesSkipped = 0L
        reconnecting.set(false)
        speechEndedAt = 0L
        forceFrame = false
        lastSkipReason = ""
        encodedFor = 0
        encodedJpeg = null
        sendTextNext = true
        sentChunks = 0L
        sentBytes = 0L
        sendLoggedAt = 0L
        sendFirstLogged = false
        serverContentSeen = 0L
        scKeysLogged = false
        heardText = ""
        saidText = ""
        noReplyLogged = false
        micLoggedAt = 0L
        playBytes = 0L
        playLoggedAt = 0L
        playBadLoggedAt = 0L
        frames = 0L
        firstChunkLogged = false
        // المايك العادي بمستواه الكامل: VOICE_COMMUNICATION بيعمل إلغاء صدى
        // بس بيخفّض مستوى الكلام البعيد، وده اللي كان بيرجّع ٠–١١
        micSource = MediaRecorder.AudioSource.MIC
        Prefs.setLive(app, true)
        VoiceRunner.setListening(true)
        VoiceRunner.setPhase("think")

        TomaLog.line("LIVE", "url", WS_BASE)
        runCatching {
            val am = app.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
            audioManager = am
            // مبنغيّرش أي حاجة في نظام الصوت: لا mode، لا سماعة، لا فوليوم، لا focus.
            // بنقرا الحالة ونسجلها وبس — عشان نعرف إذا كان الجهاز نفسه هو المشكلة.
            TomaLog.line(
                "AUDIO", "untouched",
                "vol=${am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)} | mode=${am.mode} | " +
                    "speaker=${am.isSpeakerphoneOn} | deviceMicMuted=${am.isMicrophoneMute}"
            )
        }.onFailure { TomaLog.line("LIVE", "audio-mode-failed", (it.message ?: it.javaClass.simpleName).take(120)) }
        // إذن المايك: بنسجّل الحالة الحقيقية وبنسجّل الإذنات الممنوحة كلها،
        // عشان لو القراءة غلط تبان من أول سطر
        val granted = runCatching {
            app.packageManager.getPackageInfo(
                app.packageName,
                android.content.pm.PackageManager.GET_PERMISSIONS
            ).requestedPermissions.orEmpty().filter {
                app.checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED
            }.toList()
        }.getOrDefault(emptyList())
        val micOk = granted.contains(android.Manifest.permission.RECORD_AUDIO)
        TomaLog.line("LIVE", "perms", "record=$micOk | granted=$granted")
        if (!micOk) {
            TomaLog.line("LIVE", "mic-denied", "إذن المايك مش متفعّل — مش هفتح الجلسة")
            active.set(false)
            appCtx?.let { Prefs.setLive(it, false) }
            return "إذن المايك مش متفعّل"
        }
        val req = Request.Builder().url("$WS_BASE?key=$key").build()
        sockId += 1
        ws = http.newWebSocket(req, Listener(model, sockId))
        // المايك مش بيفتح غير بعد setupComplete
        startGuard(app)
        TomaLog.line("LIVE", "start", "model=$model | micPerm=$micOk | resume=${resumeHandle.isNotEmpty()}")
        return null
    }

    fun stop(reason: String) {
        if (!active.getAndSet(false)) return
        com.tamer.toma.voice.VoiceRunner.setBusy(false)
        prewarmAt = 0L
        prewarmHold = false
        // أمر مستني تأكيد ما يعيشش بعد الجلسة: أول «أيوه» في جلسة جديدة تنفّذه وهو مش قاصده
        if (pendingVerb.isNotEmpty() || confirmed) {
            TomaLog.line("GATE", "cleared", "stop | $pendingVerb")
        }
        pendingVerb = ""
        pendingLines = ""
        confirmed = false
        pendingTurnStart = 0L
        runCatching { readerJob?.cancel() }
        runCatching { screenJob?.cancel() }
        runCatching { guardJob?.cancel() }
        runCatching { mic?.stop() }
        runCatching { mic?.release() }
        runCatching { deviceCallback?.let { cb ->
            (appCtx?.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager)
                ?.unregisterAudioDeviceCallback(cb)
        } }
        deviceCallback = null
        runCatching { aec?.release() }
        runCatching { ns?.release() }
        aec = null
        ns = null
        runCatching { agc?.release() }
        aec = null
        ns = null
        agc = null
        runCatching { out?.stop() }
        runCatching { out?.release() }
        mic = null
        out = null
        runCatching { ws?.close(1000, reason.take(50)) }
        ws = null

        audioManager = null
        appCtx?.let { Prefs.setLive(it, false) }
        VoiceRunner.setListening(false)
        TomaLog.line(
            "LIVE", "stop",
            "$reason | عمر=${(SystemClock.elapsedRealtime() - startedAt) / 1000}s"
        )
    }

    /** موديل Live المتاح للمفتاح، أو null. */
    /**
     * الموديلات اللي تنفع لـLive بالصوت، بالترتيب:
     * gemini-4-live الأول، وبعدها أي *-live مش ترانسكريبت ومش ترجمة، وبعدها الباقي.
     * gemini-3.5-transcribe-live كان بيطلع الأول في القايمة — وهو ترانسكريبت بس،
     * بيرفض responseModalities=AUDIO ويقفل بـ1007. فبيتستبعد من الأول.
     */
    private fun liveCandidates(): List<String> {
        val models = com.tamer.toma.data.Planner.cachedModels()
        val bidi = models.filter { it.bidi }.map { it.id }
            .filter { !it.contains("transcribe", true) && !it.contains("translate", true) }
        TomaLog.line(
            "LIVE", "model-list",
            "bidi=${bidi.size} | ${bidi.take(6)}"
        )
        if (bidi.isEmpty()) {
            TomaLog.line("LIVE", "model-list", "مفيش كاش للموديلات — بجرب $DEFAULT_MODEL")
            return listOf(DEFAULT_MODEL)
        }
        val ordered = bidi.sortedWith(
            compareBy(
                { if (it.endsWith(DEFAULT_MODEL, true)) 0 else 1 },
                { if (it.contains("-live", true)) 0 else 1 }
            )
        )
        return ordered
    }

    private fun fmtGain(): String = String.format(java.util.Locale.US, "%.1f", gain)

    // ---------- الصوت ----------



    fun startMic(ctx: Context) {
        // قارئ واحد بس: لو فيه قارئ قديم شغّال بيسحب من ريكوردر اتقفل، بيتلغي الأول
        runCatching { readerJob?.cancel() }
        readerJob = null
        // ريكوردر واحد بس: أي واحد قديم بيتقفل الأول
        mic?.let {
            TomaLog.line("MIC", "stale-released", "state=${runCatching { it.recordingState }.getOrDefault(-1)}")
            runCatching { it.stop() }
            runCatching { it.release() }
            mic = null
        }
        // المايك العادي بمستواه الكامل: VOICE_COMMUNICATION بيعمل إلغاء صدى
        // بس بيخفّض مستوى الكلام البعيد، وده اللي كان بيرجّع ٠–١١
        micSource = MediaRecorder.AudioSource.MIC
        // مفيش أي تدخل في نظام الصوت: مفيش focus، مفيش كتم، مفيش تغيير فوليوم

        val minBuf = AudioRecord.getMinBufferSize(
            MIC_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        // نفس PhoneDive: maxOf(minBuf*2, chunk*4) — والمايك ممكن يكون ماسكه تطبيق تاني لحظة
        val bufSize = maxOf(minBuf * 2, FRAME_BYTES * 4)
        var rec: AudioRecord? = null
        var attempt = 0
        while (attempt < 6 && rec == null) {
            attempt += 1
            var err: String? = null
            val r = runCatching {
                AudioRecord(
                    micSource,
                    MIC_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    bufSize
                )
            }.onFailure { err = "${it.javaClass.simpleName}: ${it.message}" }.getOrNull()
            if (r != null && r.state == AudioRecord.STATE_INITIALIZED) {
                runCatching { r.startRecording() }
                if (r.recordingState == AudioRecord.RECORDSTATE_RECORDING) rec = r
                else runCatching { r.release() }
            } else {
                runCatching { r?.release() }
            }
            if (rec == null) {
                // تفاصيل أول فشل بس — الباقي بيكرر نفس الحاجة
                TomaLog.line(
                    "LIVE", "mic-try",
                    "محاولة $attempt فشلت | source=$micSource | state=${r?.state ?: -1} | " +
                        (err ?: "recordingState=${r?.recordingState ?: -1}")
                )
                Thread.sleep(150)
            }
        }
        val opened: AudioRecord? = rec
        if (opened == null) {
            TomaLog.line("LIVE", "mic-fail", "مش قادر أفتح المايك بعد 6 محاولات | source=$micSource")
            stop("المايك مش متاح")
            return
        }
        // المسار مش هيتقرر لوحده: بنفضّل مايك الموبايل نفسه قبل بدء التسجيل
        runCatching {
            val a = ctx.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
            val inputs = a.getDevices(android.media.AudioManager.GET_DEVICES_INPUTS)
            val builtin = inputs.firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC }
            if (builtin != null) {
                preferredInput = builtin
                val ok = opened.setPreferredDevice(builtin)
                TomaLog.line(
                    "MIC", "prefer",
                    "${devTypeName(builtin.type)}:${builtin.productName} | ok=$ok"
                )
            } else {
                TomaLog.line("MIC", "no-builtin", "مفيش مايك مبني — بستخدم اللي موجود")
            }
        }.onFailure { TomaLog.line("MIC", "prefer-fail", it.javaClass.simpleName) }
        // مفيش أي مؤثر صوتي في البيلد ده: عايزين نعرف إذا كان AEC هو اللي بيمسح صوته
        TomaLog.line("AEC", "off", "source=$micSource")
        TomaLog.line("MIC", "source", "$micSource")
        mic = opened
        micStartedAt = SystemClock.elapsedRealtime()
        // فين الصوت داخل بالظبط: كل أجهزة الإدخال، والجهاز اللي الريكوردر عليه، والمعدل
        runCatching {
            val a = ctx.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
            val inputs = a.getDevices(android.media.AudioManager.GET_DEVICES_INPUTS)
            val list = inputs.joinToString(" | ") { d ->
                "${devTypeName(d.type)}:${d.productName}"
            }
            TomaLog.line("MIC", "devices", list.ifBlank { "مفيش" })
            val routed = runCatching { opened.routedDevice }.getOrNull()
            TomaLog.line(
                "MIC", "routed",
                routed?.let { "${devTypeName(it.type)}:${it.productName}" } ?: "غير معروف"
            )
            val headset = inputs.any {
                it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    it.type == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    it.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    it.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET
            }
            if (headset) TomaLog.line("MIC", "warn", "headset-input")
            TomaLog.line(
                "MIC", "format",
                "recorder=${opened.sampleRate}Hz | ${opened.channelCount}ch | " +
                    "deviceOut=${a.getProperty(android.media.AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)}Hz"
            )
            deviceCallback = object : android.media.AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out android.media.AudioDeviceInfo>?) {
                    TomaLog.line("MIC", "route-change", "added | ${addedDevices?.size ?: 0}")
                    reapplyPreferred()
                }
                override fun onAudioDevicesRemoved(removedDevices: Array<out android.media.AudioDeviceInfo>?) {
                    TomaLog.line("MIC", "route-change", "removed | ${removedDevices?.size ?: 0}")
                    reapplyPreferred()
                }
            }
            deviceCallback?.let { a.registerAudioDeviceCallback(it, null) }
        }.onFailure { TomaLog.line("MIC", "devices-fail", it.javaClass.simpleName) }
        val bgRestricted = runCatching {
            val amgr = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            amgr.isBackgroundRestricted
        }.getOrDefault(false)
        TomaLog.line(
            "MIC", "fgs",
            "type=microphone | recordingState=${runCatching { opened.recordingState }.getOrDefault(-1)} | " +
                "backgroundAllowed=${!bgRestricted} | fgs=${com.tamer.toma.voice.TomaVoiceService.isRunning()}"
        )
        TomaLog.line(
            "LIVE", "mic-start",
            "state=${runCatching { opened.recordingState }.getOrDefault(-1)} | buf=$bufSize | source=$micSource | " +
                "aec=off | ns=off | gain=x${fmtGain()}"
        )
        readerJob = scope.launch {
            val buf = ByteArray(3200) // ~100ms
            // VAD هجين: إحنا كمان بنقيس السكوت، ولما يهدا 500ms بعد كلام بنقول للسيرفر
            // إن الكلام خلص فورًا (audioStreamEnd) بدل ما نستنى سكوته هو. هو الفالبك أب لو إحنا غلطنا.
            var lastVoiceAt = 0L
            var streamEndSent = false
            // كلام حقيقي اتشاف في الدور ده؟ (فريمات متتالية فوق الحد — البوب الواحد مش كلام)
            var speechRun = 0
            var utteranceSpoke = false
            while (isActive && active.get()) {
                if (!ready) {
                    // لسه مستنيين setupComplete — مش بنبعت حاجة قبلها ومش بنعدّ
                    val t = SystemClock.elapsedRealtime()
                    if (t - micIdleLoggedAt > 5000) {
                        micIdleLoggedAt = t
                        TomaLog.line(
                            "AUDIO", "keep",
                            "state=${runCatching { opened.recordingState }.getOrDefault(-1)} | reconnecting=$reconnecting"
                        )
                    }
                    delay(60)
                    continue
                }
                val n = runCatching { opened.read(buf, 0, buf.size) }.getOrDefault(-1)
                // المايك مفتوح دايمًا: مفيش كتم وقت الرد ولا وقت التنفيذ.
                // الصدى بيتعالج بالهاردوير (AEC)، والبarge-in هو الحاجة الوحيدة اللي بتوقف الصوت.
                if (n > 0 && speaking) {
                    var p0 = 0
                    var k = 0
                    while (k + 1 < n) {
                        val v = ((buf[k].toInt() and 0xFF) or (buf[k + 1].toInt() shl 8)).toShort().toInt()
                        val a = if (v < 0) -v else v
                        if (a > p0) p0 = a
                        k += 2
                    }
                    if (p0 > BARGE_PEAK) {
                        speaking = false
                        playbackEndsAt = 0L
                        flushOut()
                        TomaLog.line(
                            "LIVE", "barge-in",
                            "local | peak=$p0 | ${SystemClock.elapsedRealtime() - startedAt}ms"
                        )
                        com.tamer.toma.voice.VoiceRunner.setPhase("listen")
                    }
                }
                if (n > 0) {
                    micChunks += 1
                    micBytes += n.toLong()
                    val now = SystemClock.elapsedRealtime()
                    if (micLoggedAt == 0L) micLoggedAt = now
                    if (!firstChunkLogged) {
                        firstChunkLogged = true
                        TomaLog.line("LIVE", "mic-first", "bytes=$n | rate=$MIC_RATE | fmt=PCM16")
                    }
                    // بندي المايك مكسب برمجي: المستوى الخام على أجهزة كتير بيفضل 5% من المدى
                    // فالـVAD مش شايف كلام. المكسب بيتظبط كل ثانية حسب القمة، وبيلزق عند الحد.
                    var peak = 0
                    val pcmOut = ByteArray(n)
                    var i = 0
                    while (i + 1 < n) {
                        val v = ((buf[i].toInt() and 0xFF) or (buf[i + 1].toInt() shl 8)).toShort().toInt()
                        val a = if (v < 0) -v else v
                        if (a > peak) peak = a
                        var scaled = (v * gain).toInt()
                        if (scaled > 32767) scaled = 32767
                        if (scaled < -32768) scaled = -32768
                        pcmOut[i] = (scaled and 0xFF).toByte()
                        pcmOut[i + 1] = ((scaled shr 8) and 0xFF).toByte()
                        i += 2
                    }
                    var gPeak = 0
                    var gi = 0
                    while (gi + 1 < n) {
                        val v = ((pcmOut[gi].toInt() and 0xFF) or (pcmOut[gi + 1].toInt() shl 8)).toShort().toInt()
                        val a = if (v < 0) -v else v
                        if (a > gPeak) gPeak = a
                        gi += 2
                    }
                    if (gPeak > micPeak) micPeak = gPeak
                    if (peak > raw5Max) raw5Max = peak
                    if (now - micLoggedAt >= 5000) {
                        TomaLog.line("MIC", "read", "n=$n | raw-peak=$peak | gain=x${fmtGain()}")
                        TomaLog.line("MIC", "raw5", "max=$raw5Max | gain=0")
                        raw5Max = 0
                        micLoggedAt = now
                    }
                    // مفيش بوابة ومفيش أرضية: كل فريم بيرجع من الريكوردر بيتبعت.
                    // السيرفر هو اللي بيقرر بداية ونهاية الكلام. القمة للمعلومة بس.
                    // «سمعت» = قمة خام فوق حد السكوت. gPeak مع مكسب x3 كان تقريبًا دايمًا > 0
                    // فالمؤقّت كان بيتصفّر كل فريم والفقاعة عمرها ما تقول «مش سامعك».
                    // بصمة الصوت: الفريم الخام (من غير مكسب) للبوابة
                    runCatching { com.tamer.toma.voice.VoiceGate.addFrame(buf, n) }
                    lastRawPeak = peak
                    // الأرضية بتتحرك مع الهدوء: تنزل بسرعة لو الشاشة أهدى، وتطلع ببطء شديد.
                    // رقم ثابت مابيفرّقش عند جهازه (سكوت 244، كلام 236–429)، فالمقارنة بالأرضية.
                    noiseFloor = when {
                        noiseFloor <= 0 -> peak
                        peak < noiseFloor -> (noiseFloor * 0.7f + peak * 0.3f).toInt()
                        else -> (noiseFloor * 0.999f + peak * 0.001f).toInt()
                    }
                    if (noiseFloor < 30) noiseFloor = 30
                    if (peak > noiseFloor * 1.2f + 30f) {
                        lastAudibleAt = now
                        silentLogged = false
                    }
                    val b64 = Base64.encodeToString(pcmOut, Base64.NO_WRAP)
                    val blob = JSONObject()
                        .put("mimeType", "audio/pcm;rate=$MIC_RATE")
                        .put("data", b64)
                    // audio بس. mediaChunks مهجور والسيرفر بياخد أول واحد بس ويرمي الباقي.
                    val ri = JSONObject()
                    ri.put("audio", blob)
                    val frame = JSONObject().put("realtimeInput", ri)
                    if (!sendFirstLogged) {
                        sendFirstLogged = true
                        TomaLog.line(
                            "LIVE", "send-first",
                            "field=audio | len=${frame.toString().length} | " +
                                frame.toString().take(60)
                        )
                    }
                    val ok = send(frame)
                    if (ok) {
                        if (!audioFirstLogged) {
                            audioFirstLogged = true
                            TomaLog.line(
                                "LIVE", "audio-first",
                                "raw=$peak | gain=x${fmtGain()} | peak=$gPeak"
                            )
                        }
                        sentChunks += 1
                        // مش بنكتب سطر لكل شانك — بيغرق اللوج. التفصيل خلف العلم، والملخص كل ثانية.
                        if (DEBUG_CHUNK_LOGS) {
                            TomaLog.line("LIVE", "send-chunk", "bytes=${pcmOut.size} | total=$sentChunks")
                        }
                        // طاقة حقيقية عدّت البوابة في الدور ده
                        if (!energySeen) {
                            // أول صوت في الدور: نبدأ قراءة الشاشة بدل ما نستنى آخر الجملة
                            com.tamer.toma.access.Prefetch.start(
                                com.tamer.toma.access.TomaAccessibilityService.instance,
                                heardText
                            )
                        }
                        energySeen = true
                        if (peak > armedPeak) armedPeak = peak
                        sentBytes += n.toLong()
                        // هدوء 500ms بعد كلام حقيقي = نهاية الدور من عندنا.
                        // ممنوع يتبعت قبل ما يكون فيه كلام اتشاف فعلًا: صوته الأول قبل ما يتكلم
                        // كان بيقفل الدور فورًا والسيرفر ما بيردّش خالص.
                        if (peak > SILENCE_PEAK) {
                            speechRun += 1
                            lastVoiceAt = now
                            if (speechRun >= SPEECH_FRAMES_MIN) {
                                utteranceSpoke = true
                                streamEndSent = false
                            }
                        } else {
                            speechRun = 0
                            if (!streamEndSent && lastVoiceAt > 0 &&
                                now - lastVoiceAt >= STREAM_END_SILENCE_MS
                            ) {
                                val afterSpeech = utteranceSpoke
                                TomaLog.line(
                                    "LIVE", "stream-end",
                                    "silence=${now - lastVoiceAt}ms | peak=$peak | after-speech=$afterSpeech"
                                )
                                if (afterSpeech) {
                                    streamEndSent = true
                                    utteranceSpoke = false
                                    val se = JSONObject()
                                        .put("realtimeInput", JSONObject().put("audioStreamEnd", true))
                                    send(se)
                                } else {
                                    // مفيش كلام: مش بنبعت حاجة، وبنسيب الدور للسيرفر
                                    lastVoiceAt = 0L
                                }
                            }
                        }
                        val n2 = SystemClock.elapsedRealtime()
                        if (sendLoggedAt == 0L) sendLoggedAt = n2
                        if (n2 - sendLoggedAt >= 1000) {
                            TomaLog.line(
                                "LIVE", "send",
                                "chunks=$sentChunks | bytes=$sentBytes | ${n2 - sendLoggedAt}ms"
                            )
                            sendLoggedAt = n2
                        }
                    }
                    lastActivity = SystemClock.elapsedRealtime()
                } else {
                    delay(50)
                }
            }
        }
    }

    /**
     * فريمات الشاشة للموديل: صورة JPEG بعرض 768 بجودة 75، بحد أقصى كل 1.1 ثانية،
     * وبصمة للشاشة تمنع تكرار نفس الفريم. بتقف وقت تنفيذ أداة.
     * الفقاعة بتختفي للحظة التصوير بس وبترجع فورًا.
     */
    fun startScreen(ctx: Context) {
        screenJob?.cancel()
        screenJob = scope.launch {
            while (isActive && active.get()) {
                delay(200)
                if (!ready || ws == null) continue
                val svc = com.tamer.toma.access.TomaAccessibilityService.instance ?: continue
                // وقت تنفيذ أداة مفيش فريمات — الشاشة بتتغير تحت إيدينا
                if (toolBusy) {
                    if (lastSkipReason != "tool") {
                        lastSkipReason = "tool"
                        TomaLog.line("LIVE", "video-skip", "أداة شغالة")
                    }
                    continue
                }
                // ولا لما مفيش مايك شغال ولا الموديل مشغول
                if (micChunks == 0L && !speaking) continue
                val pkg = runCatching { svc.currentPackage() }.getOrDefault("?")
                val els = runCatching { svc.dumpScreen() }.getOrDefault(emptyList())
                val numbered = runCatching { com.tamer.toma.access.ScreenDump.render(els) }.getOrDefault("")
                // بصمة الشاشة: الباكدج + كل عنصر بلبه وقيمته وحدوده ومعرّفه وأعلامه
                val fp = buildString {
                    append(pkg).append('|')
                    els.forEach { e ->
                        append(e.label).append(',').append(e.text).append(',').append(e.hint)
                        append(',').append(e.bounds).append(',').append(e.id)
                        append(',').append(e.clickable).append(e.editable).append(e.scrollable)
                        append(';')
                    }
                }.hashCode()
                if (fp == lastFrameHash && !forceFrame) {
                    framesSkipped += 1
                    if (lastSkipReason != "fingerprint") {
                        lastSkipReason = "fingerprint"
                        TomaLog.line("LIVE", "video-skip", "نفس الشاشة | skipped=$framesSkipped")
                    }
                    continue
                }
                val now = SystemClock.elapsedRealtime()
                if (!forceFrame && now - lastFrameAt < 1100) {
                    // مش بنرمي التغيير: اللوب هيرجع بعد 200ms ويبعت آخر حالة (فريم تالي)
                    if (lastSkipReason != "cooldown") {
                        lastSkipReason = "cooldown"
                        TomaLog.line("LIVE", "video-skip", "في فترة الانتظار — فريم تالي")
                    }
                    continue
                }
                forceFrame = false
                lastSkipReason = ""
                // نفس الشاشة بتتخزن مش بتتعاد (الترميز غالي)
                var bytes = if (fp == encodedFor) encodedJpeg else null
                if (bytes == null) {
                    val latch = java.util.concurrent.CountDownLatch(1)
                    var fresh: ByteArray? = null
                    com.tamer.toma.access.BubbleController.hideBriefly {
                        runCatching {
                            val bmp = svc.takeScreenBitmap()
                            if (bmp != null) {
                                val w = 768
                                val h = (bmp.height * w / bmp.width.coerceAtLeast(1)).coerceAtLeast(1)
                                val scaled = android.graphics.Bitmap.createScaledBitmap(bmp, w, h, true)
                                val bos = java.io.ByteArrayOutputStream()
                                scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 75, bos)
                                fresh = bos.toByteArray()
                                runCatching { scaled.recycle() }
                                runCatching { bmp.recycle() }
                            }
                        }.onFailure { TomaLog.line("LIVE", "video-fail", it.javaClass.simpleName) }
                        latch.countDown()
                    }
                    latch.await(2, java.util.concurrent.TimeUnit.SECONDS)
                    bytes = fresh
                    if (bytes != null) {
                        encodedJpeg = bytes
                        encodedFor = fp
                    }
                }
                val frame = bytes ?: continue
                if (sendTextNext && numbered.isNotBlank()) {
                    send(
                        JSONObject().put(
                            "realtimeInput",
                            JSONObject().put("text", numbered.take(2000))
                        )
                    )
                    sendTextNext = false
                }
                val ok = send(
                    JSONObject().put(
                        "realtimeInput",
                        JSONObject().put(
                            "video",
                            JSONObject()
                                .put("mimeType", "image/jpeg")
                                .put("data", Base64.encodeToString(frame, Base64.NO_WRAP))
                        )
                    )
                )
                if (ok) {
                    lastFrameHash = fp
                    lastFrameAt = SystemClock.elapsedRealtime()
                    framesSent += 1
                    TomaLog.line(
                        "LIVE", "video",
                        "n=$framesSent | bytes=${frame.size} | skipped=$framesSkipped | pkg=$pkg"
                    )
                }
            }
        }
    }

    /** يلتقط صورة الشاشة الحالية ويبعتها فورًا قبل toolResponse عشان الموديل يشوف النافذة الجديدة مش القديمة. */
    private fun pushScreenNow(): Int {
        if (!ready || ws == null) return 0
        val svc = com.tamer.toma.access.TomaAccessibilityService.instance ?: return 0
        val latch = java.util.concurrent.CountDownLatch(1)
        var fresh: ByteArray? = null
        com.tamer.toma.access.BubbleController.hideBriefly {
            runCatching {
                val bmp = svc.takeScreenBitmap()
                if (bmp != null) {
                    val w = 768
                    val h = (bmp.height * w / bmp.width.coerceAtLeast(1)).coerceAtLeast(1)
                    val scaled = android.graphics.Bitmap.createScaledBitmap(bmp, w, h, true)
                    val bos = java.io.ByteArrayOutputStream()
                    scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 75, bos)
                    fresh = bos.toByteArray()
                    runCatching { scaled.recycle() }
                    runCatching { bmp.recycle() }
                }
            }.onFailure { TomaLog.line("LIVE", "video-fail", it.javaClass.simpleName) }
            latch.countDown()
        }
        latch.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
        val bytes = fresh ?: return 0
        val ok = send(
            JSONObject().put(
                "realtimeInput",
                JSONObject().put(
                    "video",
                    JSONObject()
                        .put("mimeType", "image/jpeg")
                        .put("data", Base64.encodeToString(bytes, Base64.NO_WRAP))
                )
            )
        )
        if (ok) {
            lastFrameAt = SystemClock.elapsedRealtime()
            framesSent += 1
        }
        return if (ok) bytes.size else 0
    }

    /** بيرجّع كل حالة الجلسة لأولها ويفتح سوكيت جديد. */
    fun reopen(ctx: Context): String? {
        val key = Prefs.geminiKey(ctx)
        if (key.isEmpty()) return "مفيش مفتاح"
        val model = candidates.getOrNull(candIndex) ?: return "مفيش موديل"
        ready = false
        setupSent = false
        firstFrameLogged = false
        scKeysLogged = false
        serverContentSeen = 0L
        frames = 0L
        sentChunks = 0L
        sentBytes = 0L
        sendFirstLogged = false
        sendLoggedAt = 0L
        micChunks = 0L
        micBytes = 0L
        micPeak = 0
        playBytes = 0L
        playLoggedAt = 0L
        speaking = false
        playbackEndsAt = 0L
        sessionOpenedAt = SystemClock.elapsedRealtime()
        lastAudibleAt = 0L
        lastRawPeak = 0
        silentLogged = false
        speechBlockedLogged = false
        micMuted = 0L
        gatedFrames = 0L
        rollingMax = 0
        audioFirstLogged = false
        noiseFloor = 0
        gateLoggedAt = 0L
        turnArmed = false
        armedUntil = 0L
        energySeen = false
        armedPeak = 0
        freshTried.set(false)
        muteSince = 0L
        muteLogged = false
        framesSkipped = 0L
        framesSent = 0L
        lastFrameHash = 0
        encodedFor = 0
        encodedJpeg = null
        reconnecting.set(false)
        speechEndedAt = 0L
        forceFrame = false
        lastSkipReason = ""
        heardText = ""
        saidText = ""
        noReplyLogged = false
        openAt = 0L
        speechEndedAt = 0L
        // نفس الحكاية في إعادة الفتح: مفيش تأكيد ولا أمر معلّق بيعيش
        if (pendingVerb.isNotEmpty() || confirmed) {
            TomaLog.line("GATE", "cleared", "reopen | $pendingVerb")
        }
        pendingVerb = ""
        pendingLines = ""
        confirmed = false
        pendingTurnStart = 0L
        // أي أداة جاية من الجلسة الميتة بتترمى، مش بتتنفّذ على شاشة اتغيرت
        turnArmed = false
        armedUntil = 0L
        energySeen = false
        armedPeak = 0
        val old = ws
        ws = null
        sockId += 1
        cancelledToolCallIds.clear()
        runCatching { old?.cancel() }
        val reopenAt = SystemClock.elapsedRealtime()
        val req = Request.Builder().url("$WS_BASE?key=$key").build()
        ws = http.newWebSocket(req, Listener(model, sockId))
        TomaLog.line("LIVE", "reopen", "model=$model | ${SystemClock.elapsedRealtime() - reopenAt}ms")
        return null
    }

    /**
     * إعادة الاتصال: السوكيت القديم بيتقفل بالكامل، الحالة بتترجع لأولها،
     * وبنجرب 1s ثم 2s ثم 4s. تلات مرات فشل = رجوع للوضع العادي ورسالة في الفقاعة.
     */
    fun reconnectNow(reason: String) {
        if (!reconnecting.compareAndSet(false, true) || !active.get()) return
        scope.launch {
            var attempt = 0
            // ٣ محاولات وبس، زي ما التعليق بيقول — بعدها بنسيب الحراسة تقفل الجلسة
            while (active.get() && attempt < 3) {
                attempt += 1
                val wait = minOf(15_000L, 1000L shl ((attempt - 1).coerceAtMost(4)))
                TomaLog.line("LIVE", "reconnect", "attempt=$attempt | wait=${wait}ms | $reason")
                com.tamer.toma.data.Recover.hit("reconnect", wait, attempt)
                delay(wait)
                val ctx = appCtx ?: break
                val err = reopen(ctx)
                if (err == null) {
                    val t0 = SystemClock.elapsedRealtime()
                    // السوكيت نفسه غير الـsetupComplete: لو الاتصال ما اتفتحش خالص
                    // مفيش معنى نستنى 8 ثواني على setupComplete — بنفشل أسرع ونعيد.
                    var socketOpened = false
                    while (SystemClock.elapsedRealtime() - t0 < 8000 && active.get() && !ready) {
                        if (!socketOpened && openAt > 0L) {
                            socketOpened = true
                            TomaLog.line("LIVE", "reconnect-open", "${SystemClock.elapsedRealtime() - t0}ms")
                        }
                        if (!socketOpened && SystemClock.elapsedRealtime() - t0 > 4000) {
                            TomaLog.line("LIVE", "reconnect-fail", "السوكيت مش فاتح في 4 ثواني")
                            break
                        }
                        delay(100)
                    }
                    if (ready) {
                        val took = SystemClock.elapsedRealtime() - t0
                        TomaLog.line("LIVE", "reconnected", "attempts=$attempt | ${took}ms")
                        com.tamer.toma.data.Recover.hit("reconnected", took, attempt)
                        if (mic == null) startMic(ctx)
                        reconnecting.set(false)
                        return@launch
                    }
                    TomaLog.line("LIVE", "reconnect-fail", "مفيش setupComplete في 8 ثواني")
                } else {
                    TomaLog.line("LIVE", "reconnect-fail", err)
                }
            }
            if (active.get()) {
                TomaLog.line("LIVE", "reconnect-giveup", "٣ محاولات فشلت | $reason")
            }
            reconnecting.set(false)
        }
    }

    private fun ensureTrack(): AudioTrack? {
        out?.let { return it }
        val minBuf = AudioTrack.getMinBufferSize(
            OUT_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = (minBuf * 2).coerceAtLeast(8192)
        fun build(usage: Int): AudioTrack? = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(usage)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(OUT_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull()
        // نفس اللي في tom-client: استخدام مكالمة، ولو الجهاز رفضه نرجع للميديا
        var usage = "VOICE_COMMUNICATION"
        var t = build(AudioAttributes.USAGE_VOICE_COMMUNICATION)
        if (t == null || t.state != AudioTrack.STATE_INITIALIZED) {
            TomaLog.line("LIVE", "speaker-failed", "VOICE_COMMUNICATION — بجرب USAGE_MEDIA")
            usage = "MEDIA"
            t = build(AudioAttributes.USAGE_MEDIA)
        }
        if (t == null || t.state != AudioTrack.STATE_INITIALIZED) {
            TomaLog.line("LIVE", "speaker-failed", "مش قادر أفتح مخرج الصوت")
            return null
        }
        runCatching { t.play() }
        out = t
        TomaLog.line(
            "LIVE", "play", "created | rate=$OUT_RATE | channels=1 | buf=$bufSize | usage=$usage"
        )
        TomaLog.line(
            "LIVE", "speaker-ready",
            "state=${t.state} | playState=${t.playState} | rate=${t.sampleRate} | buf=$bufSize | usage=$usage"
        )
        return t
    }

    private fun play(pcm: ByteArray) {
        val t = ensureTrack() ?: return
        if (firstAudioAt == 0L) {
            firstAudioAt = SystemClock.elapsedRealtime() - openAt
            TomaLog.line("TIME", "first-audio", "${firstAudioAt}ms")
            TomaLog.line("LIVE", "first-audio", "${firstAudioAt}ms من فتح الجلسة")
        }
        VoiceRunner.setPhase("speak")
        speaking = true
        // مدة الصوت المكتوب: بايت / (24000 * 2)
        playbackEndsAt = SystemClock.elapsedRealtime() + (pcm.size / 48L)
        val wrote = runCatching { t.write(pcm, 0, pcm.size) }.getOrDefault(-1)
        if (wrote <= 0) {
            val now = SystemClock.elapsedRealtime()
            if (now - playBadLoggedAt > 1000) {
                playBadLoggedAt = now
                TomaLog.line(
                    "LIVE", "play-write",
                    "wrote=$wrote | state=${t.state} | playState=${t.playState} | buf=$playBytes"
                )
            }
        }
        playBytes += pcm.size
        val nowMs = SystemClock.elapsedRealtime()
        if (playLoggedAt == 0L) playLoggedAt = nowMs
        if (nowMs - playLoggedAt >= 1000) {
            playLoggedAt = nowMs
            TomaLog.line(
                "LIVE", "play",
                "total=$playBytes | wrote=$wrote | playState=${t.playState} | ms=${nowMs - startedAt}"
            )
        }
        lastActivity = SystemClock.elapsedRealtime()
    }

    private fun flushOut() {
        runCatching { out?.pause() }
        runCatching { out?.flush() }
        runCatching { out?.play() }
    }

    // ---------- الحراسة: تكلفة الجلسة ----------

    private fun startGuard(ctx: Context) {
        guardJob = scope.launch {
            while (isActive && active.get()) {
                delay(5_000)
                val now = SystemClock.elapsedRealtime()
                // نعتمد على goAway وsessionResumption بدل التدوير القسري كل 45 ثانية أثناء الكلام.
                if (now - lastActivity > IDLE_CLOSE_MS) {
                    TomaLog.line("LIVE", "guard", "سكوت ${IDLE_CLOSE_MS / 1000}s — بقفل")
                    stop("سكوت")
                    break
                }
                if (ready && sentChunks > 0 && serverContentSeen == 0L && !noReplyLogged && now - openAt > 12_000) {
                    noReplyLogged = true
                    TomaLog.line(
                        "LIVE", "no-reply",
                        "sent=$sentChunks | bytes=$sentBytes | serverContent=0 | field=audio | " +
                            "frames=$frames"
                    )
                }
                if (ready && now - lastActivity > 15_000) {
                    // فريم صامت: بيخلّي الجلسة ما تقعدش ساكتة
                    val silence = ByteArray(3200)
                    val sBlob = JSONObject()
                        .put("mimeType", "audio/pcm;rate=$MIC_RATE")
                        .put("data", Base64.encodeToString(silence, Base64.NO_WRAP))
                    val sRi = JSONObject()
                    sRi.put("audio", sBlob)
                    send(JSONObject().put("realtimeInput", sRi))
                    TomaLog.line("LIVE", "keepalive", "فريم صامت")
                }
                if (now - startedAt > MAX_SESSION_MS) {
                    TomaLog.line("LIVE", "guard", "الحد الأقصى ${MAX_SESSION_MS / 60_000} دقايق — بقفل")
                    stop("الحد الأقصى")
                    break
                }
            }
        }
    }

    private fun send(o: JSONObject): Boolean {
        // مفيش أي فريم قبل الـsetup — السيرفر بيرفض ده بـ1007
        if (!setupSent) {
            TomaLog.line("LIVE", "blocked", "محاولة إرسال قبل setup — اتجاهلت")
            return false
        }
        val ok = runCatching { ws?.send(o.toString()) }.getOrNull() == true
        if (ok) lastActivity = SystemClock.elapsedRealtime()
        return ok
    }

    // ---------- الاستقبال ----------

    private class Listener(val model: String, val id: Int) : WebSocketListener() {

        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (id != LiveSession.sockId) return
            LiveSession.openAt = SystemClock.elapsedRealtime()
            TomaLog.line("LIVE", "open", "${LiveSession.openAt - LiveSession.startedAt}ms")
            // نسخة طبق الأصل من الإعداد اللي شغال في tom-client (Gemini.setup):
            // responseModalities + speechConfig(لغة وصوت) + systemInstruction(role=user)
            // + input/outputAudioTranscription + contextWindowCompression.
            // مفيش realtimeInputConfig ولا thinkingConfig ولا sessionResumption —
            // اللي كتبه بيقول أي حقل زيادة ممكن يخلي السيرفر ما يردّش.
            val speech = JSONObject()
                .put(
                    "voice_config",
                    JSONObject().put(
                        "prebuilt_voice_config",
                        // صوت الجلسة من الإعداد (Charon / Kore / Sulafat / Leda) — الافتراضي Leda
                        JSONObject().put(
                            "voice_name",
                            LiveSession.appCtx?.let { com.tamer.toma.data.Prefs.voice(it) } ?: "Leda"
                        )
                    )
                )
                .put("language_code", "ar-EG")
            val gc = JSONObject()
                // الموديلات دي بتقبل AUDIO بس (TEXT بيرجع 1007). الصامت = بنتجاهل الصوت.
                .put("responseModalities", JSONArray().put("AUDIO"))
                .put("speechConfig", speech)
                // MINIMAL: مفيش تفكير قبل التنفيذ — الرد يبقى أسرع
                .put("thinkingConfig", JSONObject().put("thinkingLevel", "MINIMAL"))
            val setup = JSONObject().put(
                "setup",
                JSONObject()
                    .put("model", "models/$model")
                    .put("generationConfig", gc)
                    .put(
                        "systemInstruction",
                        JSONObject()
                            .put(
                                "parts",
                                JSONArray().put(
                                    JSONObject().put("text", LiveSession.SYSTEM + LiveSession.appNamesLine())
                                )
                            )
                            .put("role", "user")
                    )
                    .apply {
                        if (LiveSession.useRealtimeConfig) {
                            put(
                                "realtimeInputConfig",
                                JSONObject()
                                    .put(
                                        "automaticActivityDetection",
                                        JSONObject()
                                            .put("disabled", false)
                                            .put("endOfSpeechSensitivity", "END_SENSITIVITY_LOW")
                                            .put("silenceDurationMs", 500)
                                    )
                                    .put("activityHandling", "START_OF_ACTIVITY_INTERRUPTS")
                            )
                        }
                    }
                    .put("inputAudioTranscription", JSONObject())
                    .put("outputAudioTranscription", JSONObject())
                    .put("contextWindowCompression", JSONObject().put("sliding_window", JSONObject()))
                    .put(
                        "sessionResumption",
                        JSONObject().apply {
                            LiveSession.handleSent = false
                            val age = System.currentTimeMillis() - LiveSession.resumeAt
                            if (LiveSession.resumeHandle.isNotBlank()) {
                                if (age > 5 * 60_000L) {
                                    TomaLog.line(
                                        "LIVE", "resume-stale",
                                        "age=${age / 60_000}min — جلسة جديدة"
                                    )
                                    LiveSession.resumeHandle = ""
                                } else {
                                    put("handle", LiveSession.resumeHandle)
                                    LiveSession.handleSent = true
                                }
                            }
                        }
                    )
                    .put(
                        "tools",
                        JSONArray().put(
                            JSONObject().put(
                                "functionDeclarations",
                                JSONArray().put(
                                    JSONObject()
                                        .put("name", "run")
                                        // BLOCKING: الأداة تخلّص قبل ما يكمّل كلامه
                                        .put("behavior", "BLOCKING")
                                        .put(
                                            "description",
                                            "تنفيذ خطوات على شاشة الموبايل، سطر لكل خطوة. " +
                                                "الدوس بالرقم من جدول العناصر فقط: tap <رقم العنصر> <اسمه>. " +
                                                "أي دوس بإحداثيات زي tap 500 500 هيتترفض."
                                        )
                                        .put(
                                            "parameters",
                                            JSONObject()
                                                .put("type", "OBJECT")
                                                .put(
                                                    "properties",
                                                    JSONObject().put(
                                                        "lines",
                                                        JSONObject().put("type", "STRING")
                                                            .put(
                                                                "description",
                                                                "سطور الأوامر مفصولة بسطر جديد. " +
                                                                    "الدوس بالرقم من الجدول مش بالإحداثيات: tap 3 زرار"
                                                            )
                                                    )
                                                )
                                                .put("required", JSONArray().put("lines"))
                                        )
                                )
                            )
                        )
                    )
            )
            val frame = setup.toString()
            TomaLog.line("LIVE", "setup-json", frame.take(400))
            val sent = webSocket.send(frame)
            LiveSession.setupSent = sent
            // لو setupComplete ما جاش والـrealtimeInputConfig موجود، بنعيد من غيره
            if (sent && LiveSession.useRealtimeConfig) {
                LiveSession.scope.launch {
                    kotlinx.coroutines.delay(3000)
                    if (LiveSession.active.get() && !LiveSession.ready) {
                        // مفيش setupComplete: جلسة جديدة بنفس الإعداد الكامل، مرة واحدة
                        if (LiveSession.freshTried.compareAndSet(false, true)) {
                            LiveSession.resumeHandle = ""
                            // وضع النص ممكن يكون مرفوض من الموديل — نرجع للصوت بدل ما نقع
                            TomaLog.line("LIVE", "setup-fallback", "fresh | مفيش setupComplete")
                            LiveSession.appCtx?.let { LiveSession.reopen(it) }
                        }
                    }
                }
            }
            TomaLog.line("LIVE", "setup", "sent=$sent | bytes=${frame.length} | keys=${setup.keys().asSequence().toList()}")
        }

        /** Gemini بيرد أحيانًا بفريم ثنائي؛ من غير ده السيرفر يبان ساكت. */
        override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) {
            onMessage(webSocket, bytes.utf8())
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (id != LiveSession.sockId) return
            LiveSession.lastActivity = SystemClock.elapsedRealtime()
            frames += 1
            if (!firstFrameLogged) {
                firstFrameLogged = true
                TomaLog.line("LIVE", "first-frame", text.take(320))
            }
            val o = runCatching { JSONObject(text) }.getOrNull() ?: return
            if (o.has("serverContent")) {
                if (serverContentSeen == 0L) {
                    TomaLog.line(
                        "TIME", "first-serverContent",
                        "${SystemClock.elapsedRealtime() - startedAt}ms"
                    )
                }
                serverContentSeen += 1
            }
            o.optJSONObject("error")?.let { e ->
                val msg = e.optString("message")
                TomaLog.line("LIVE", "server-error", "${e.optInt("code")} | ${msg.take(200)}")
                if (LiveSession.useRealtimeConfig &&
                    (msg.contains("realtimeInputConfig", true) || msg.contains("activity", true))
                ) {
                    LiveSession.useRealtimeConfig = false
                    TomaLog.line("LIVE", "setup-fallback", "no-realtimeInputConfig | رفض: ${msg.take(80)}")
                    LiveSession.appCtx?.let { LiveSession.reopen(it) }
                }
            }
            val kind = when {
                o.has("setupComplete") -> "setupComplete"
                o.has("toolCall") -> "toolCall"
                o.has("sessionResumptionUpdate") -> "sessionResumptionUpdate"
                o.has("goAway") -> "goAway"
                o.optJSONObject("serverContent")?.optBoolean("interrupted") == true -> "interrupted"
                o.optJSONObject("serverContent")?.optBoolean("turnComplete") == true -> "turnComplete"
                o.optJSONObject("serverContent")?.optJSONObject("modelTurn") != null -> "modelTurn"
                o.optJSONObject("serverContent") != null -> "serverContent"
                else -> "other:${o.keys().asSequence().toList()}"
            }
            if (kind != lastFrameKind) {
                if (lastFrameRun > 1) {
                    TomaLog.line("LIVE", "frames", "$lastFrameKind x$lastFrameRun")
                }
                lastFrameKind = kind
                lastFrameRun = 0
                TomaLog.line("LIVE", "frame", "#$frames | $kind | ${text.length}B")
            }
            lastFrameRun += 1
            if (o.has("setupComplete")) {
                ready = true
                TomaLog.line("LIVE", "setup-complete", "${SystemClock.elapsedRealtime() - LiveSession.openAt}ms من الفتح")
                if (LiveSession.prewarmAt > 0L) {
                    TomaLog.line(
                        "LIVE", "prewarm",
                        "ready in ${SystemClock.elapsedRealtime() - LiveSession.prewarmAt}ms | hold=${LiveSession.prewarmHold}"
                    )
                }
                // وقت الـprewarm المايك مقفول: المستخدم لسه ما داسش.
                if (LiveSession.mic == null && !LiveSession.prewarmHold) {
                    LiveSession.appCtx?.let { c -> LiveSession.scope.launch { LiveSession.startMic(c) } }
                }
                // مفيش فريم شاشة عند فتح الجلسة — الفتح بيبعت صوت بس
                TomaLog.line("VIDEO", "hold", "session-open")
            }
            // استئناف + goAway + إلغاء الأدوات
            o.optJSONObject("sessionResumptionUpdate")?.let {
                if (it.optBoolean("resumable", false)) {
                    LiveSession.resumeHandle = it.optString("newHandle").orEmpty()
                    LiveSession.resumeAt = System.currentTimeMillis()
                    TomaLog.line("LIVE", "resume-handle", "len=${LiveSession.resumeHandle.length}")
                }
            }
            if (o.has("goAway")) {
                TomaLog.line("LIVE", "go-away", "السيرفر طلب إعادة الاتصال — بفتح جلسة جديدة")
                LiveSession.reconnectNow("goAway")
                return
            }
            o.optJSONObject("toolCallCancellation")?.let { cancel ->
                val ids = cancel.optJSONArray("ids") ?: cancel.optJSONArray("functionIds")
                if (ids != null) {
                    for (i in 0 until ids.length()) {
                        val cid = ids.optString(i)
                        if (cid.isNotBlank()) LiveSession.cancelledToolCallIds.add(cid)
                    }
                    TomaLog.line("LIVE", "tool-cancel", "count=${ids.length()}")
                }
            }
            // النص اللي الموديل سمعه / قاله — ده اللي بيظهر في اللوحة وفي اللوج
            val sc = o.optJSONObject("serverContent")
            if (sc != null && !scKeysLogged) {
                scKeysLogged = true
                TomaLog.line("LIVE", "sc-keys", sc.keys().asSequence().toList().toString())
            }
            sc?.optJSONObject("inputTranscription")?.let { tr ->
                if (tr.optBoolean("finished", false) && speechEndedAt == 0L) {
                    speechEndedAt = SystemClock.elapsedRealtime()
                    TomaLog.line("LIVE", "speech-end", "${speechEndedAt - startedAt}ms")
                }
            }
            sc?.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotBlank() }?.let {
                val canArm = energySeen && mic != null
                if (canArm) {
                    turnArmed = true
                    actionMode = false
                    // نوبة جديدة من المستخدم: الطريق المسمّى يرجع يشتغل لو كان وقف،
                    // والتكرار اللي فات مش تكرار للطلب الجديد
                    LiveSession.resetDedupe()
                    com.tamer.toma.voice.VoiceGate.beginUtterance()
                    armedUntil = SystemClock.elapsedRealtime() + 3000
                    TomaLog.line("LIVE", "arm", "peak=$armedPeak | speaking=$speaking")
                } else if (!turnArmed) {
                    TomaLog.line(
                        "LIVE", "arm-skip",
                        "energy=$energySeen | speaking=$speaking | mic=${mic != null}"
                    )
                }
                // الترانسكريبت بييجي أجزاء: «go ahead» بيوصل «go» وبعدها «ahead».
                // بنجمّع الدور وبعدها بنقرر — مش على أول جزء.
                if (turnHeard.isEmpty()) pendingTurnStart = SystemClock.elapsedRealtime()
                turnHeard = (turnHeard + it)
                val gateNow = if (pendingVerb.isNotEmpty()) LiveSession.gateDecision(turnHeard) else null
                if (gateNow == false) {
                    val verb = pendingVerb
                    pendingVerb = ""
                    pendingLines = ""
                    confirmed = false
                    TomaLog.line("GATE", "resolve", "$verb | no | src=transcript | ok=dropped")
                }
                if (pendingVerb.isNotEmpty() && (gateNow == true || LiveSession.isStrictConfirm(turnHeard))) {
                    val verb = pendingVerb
                    val lines = pendingLines
                    confirmed = true
                    pendingVerb = ""
                    pendingLines = ""
                    TomaLog.line("GATE", "confirmed", verb)
                    // بننفّذ الأمر المعلّق مرة واحدة من غير ما نستنى الموديل يعيده،
                    // وبنعلّم إنه اتنفّذ عشان إعادة النداء ماتعملش الحاجة مرتين
                    if (lines.isNotBlank()) {
                        LiveSession.markConfirmedRun(verb, lines)
                        val c = appCtx
                        if (c != null) {
                            enqueueLines(c, lines) { r ->
                                LiveSession.confirmed = false
                                TomaLog.line("GATE", "resolve", "$verb | yes | src=transcript | ok=${r.take(40)}")
                            }
                        } else {
                            confirmed = false
                            TomaLog.line("GATE", "confirm", "$verb | resumed=false | no-ctx")
                        }
                    } else {
                        confirmed = false
                        TomaLog.line("GATE", "confirm", "$verb | resumed=false | no-lines")
                    }
                }
                if (LiveSession.isSpeakRequest(it)) {
                    LiveSession.speakOnce = true
                    TomaLog.line("LIVE", "speak-once", "requested-by-voice")
                }
                heardText = com.tamer.toma.data.TextOut.merge(heardText, it)
                LiveSession.lastUserRequest = heardText
                TomaLog.line("LIVE", "heard", it.take(160))
                com.tamer.toma.voice.VoiceRunner.setHeard(heardText.take(200))
                // leadingOpen: نفس المطابق اللحظي وهو لسه بيتكلم
                LiveSession.appCtx?.let { c ->
                    com.tamer.toma.voice.VoiceRunner.tryInstant(c, heardText, speak = false)
                }
            }
            sc?.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotBlank() }?.let {
                saidText = com.tamer.toma.data.TextOut.merge(saidText, it)
                // وضع صامت: النص هو الرد — بيظهر في الفقاعة (وبيتقال بس لو طلب «اتكلم»)
                LiveSession.onModelText(saidText)
                TomaLog.line("LIVE", "said", it.take(160))
                com.tamer.toma.voice.VoiceRunner.setSayText(saidText.take(200))
            }
            // صوت الرد
            val parts = o.optJSONObject("serverContent")?.optJSONObject("modelTurn")
                ?.optJSONArray("parts")
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val p = parts.optJSONObject(i) ?: continue
                    // نص من الموديل (وضع TEXT): للفقاعة، وبيتقال محليًا لو الشاشة مقفولة
                    val txt = p.optString("text").orEmpty()
                    if (txt.isNotBlank()) LiveSession.onModelText(txt)
                    val inline = p.optJSONObject("inlineData") ?: continue
                    val b64 = inline.optString("data")
                    if (b64.isNotEmpty()) {
                        val pcm = runCatching { Base64.decode(b64, Base64.NO_WRAP) }.getOrNull()
                        if (pcm != null) {
                            if (!LiveSession.turnArmed && SystemClock.elapsedRealtime() > LiveSession.armedUntil) {
                                // كلام من غير دور من المستخدم: بنسكته
                                if (!LiveSession.speechBlockedLogged) {
                                    LiveSession.speechBlockedLogged = true
                                    TomaLog.line("LIVE", "speech-blocked", "no-user-turn")
                                }
                            } else if (LiveSession.actionMode) {
                                // وضع صامت بعد التنفيذ عشان ما ترغيش بين الخطوات
                            } else if (LiveSession.silentOut && !LiveSession.speakOnce) {
                                // صامت: الصوت اتولد على السيرفر وبيترمي — النص هو اللي بيظهر
                                if (!LiveSession.silentDropLogged) {
                                    LiveSession.silentDropLogged = true
                                    TomaLog.line("LIVE", "silent-drop", "audio discarded | text only")
                                }
                            } else {
                                TomaLog.line("LIVE", "audio-in", "bytes=${pcm.size} | ${inline.optString("mimeType")}")
                                LiveSession.play(pcm)
                            }
                        }
                    }
                }
            }
            // مقاطعة: هو اتكلم وإحنا بنتكلم
            if (o.optJSONObject("serverContent")?.optBoolean("interrupted") == true) {
                LiveSession.speaking = false
                LiveSession.playbackEndsAt = SystemClock.elapsedRealtime()
                LiveSession.flushOut()
                TomaLog.line("LIVE", "barge-in", "وقف الصوت وسمع")
                VoiceRunner.setPhase("listen")
            }
            if (o.optJSONObject("serverContent")?.optBoolean("turnComplete") == true) {
                LiveSession.speaking = false
                heardText = ""
                saidText = ""
                turnArmed = false
                toolCallsThisTurn = 0
                claimRejectedThisTurn = false
                continueStreak = 0
                confirmedThisTurn.clear()
                val heardThisTurn = turnHeard
                turnHeard = ""
                energySeen = false
                armedPeak = 0
                turnCounter += 1
                if (pendingVerb.isNotEmpty() && pendingTurnStart > pendingAt &&
                    LiveSession.gateDecision(heardThisTurn) == false
                ) {
                    // رد على البوابة مش تأكيد: السكوت معناه لا
                    TomaLog.line("GATE", "expired", "$pendingVerb | reason=declined | heard=${heardThisTurn.take(40)}")
                    TomaLog.line("GATE", "confirm", "$pendingVerb | resumed=false | declined")
                    pendingVerb = ""
                    pendingLines = ""
                    confirmed = false
                } else if (pendingVerb.isNotEmpty() && turnCounter > pendingTurn) {
                    val age = SystemClock.elapsedRealtime() - pendingAt
                    if (age > 60_000) {
                        TomaLog.line("GATE", "expired", "$pendingVerb | reason=timeout")
                        pendingVerb = ""
                        pendingLines = ""
                    } else {
                        TomaLog.line("GATE", "pending", "$pendingVerb | ttl=${(60_000 - age) / 1000}s")
                    }
                }
                com.tamer.toma.voice.VoiceRunner.resetInstant()
                VoiceRunner.setPhase("listen")
            }
            // أداة: معالجة جميع functionCalls في الرسالة (وليس الأول فقط)
            val calls = o.optJSONObject("toolCall")?.optJSONArray("functionCalls")
            if (calls != null && calls.length() > 0) {
                toolCallsThisTurn += 1
                claimRejectedThisTurn = false
            }
            if (calls != null && calls.length() > 0 &&
                !turnArmed && SystemClock.elapsedRealtime() > armedUntil
            ) {
                TomaLog.line(
                    "LIVE", "tool-blocked",
                    "no-user-speech | peak=${micPeak} | heard=${heardText.take(40)}"
                )
                val blocked = JSONArray()
                for (i in 0 until calls.length()) {
                    val ci = calls.optJSONObject(i) ?: continue
                    blocked.put(
                        JSONObject().put("id", ci.optString("id")).put("name", ci.optString("name", "run"))
                            .put("response", JSONObject().put("result", "مفيش كلام من المستخدم — استنى"))
                    )
                }
                val resp = JSONObject().put("toolResponse", JSONObject().put("functionResponses", blocked))
                webSocket.send(resp.toString())
                return
            }
            if (calls != null && calls.length() > 0) {
                val ctx = LiveSession.appCtx ?: return
                // بوابة الصوت: رفض بس لو التشابه أقل بوضوح والجملة طويلة كفاية
                val verdict = runCatching { com.tamer.toma.voice.VoiceGate.decide() }.getOrDefault("accept")
                if (verdict == "refuse") {
                    TomaLog.line("VOICE", "blocked", "verdict=refuse")
                    val blockedVoice = JSONArray()
                    for (i in 0 until calls.length()) {
                        val ci = calls.optJSONObject(i) ?: continue
                        blockedVoice.put(
                            JSONObject().put("id", ci.optString("id")).put("name", ci.optString("name", "run"))
                                .put("response", JSONObject().put("result", "الصوت ده مش صوت تامر — مش هنفذ"))
                        )
                    }
                    runCatching {
                        webSocket.send(
                            JSONObject().put("toolResponse", JSONObject().put("functionResponses", blockedVoice)).toString()
                        )
                    }
                    return
                }
                val validCalls = ArrayList<ToolCall>()
                for (i in 0 until calls.length()) {
                    val c = calls.optJSONObject(i) ?: continue
                    val cid = c.optString("id")
                    val cname = c.optString("name", "run")
                    if (cid.isNotBlank() && cid in LiveSession.cancelledToolCallIds) {
                        TomaLog.line("LIVE", "tool-skip-cancelled", cid)
                        continue
                    }
                    val lines = c.optJSONObject("args")?.optString("lines").orEmpty()
                    validCalls.add(ToolCall(cid, cname, lines))
                }
                if (validCalls.isEmpty()) return
                val allLines = validCalls.joinToString("\n") { it.lines }
                TomaLog.line("LIVE", "tool", "calls=${validCalls.size} | ${allLines.take(80)}")
                if (LiveSession.firstActionAt == 0L) {
                    LiveSession.firstActionAt = SystemClock.elapsedRealtime() - LiveSession.openAt
                    val se = LiveSession.speechEndedAt
                    val gap = if (se > 0L) SystemClock.elapsedRealtime() - se else -1L
                    TomaLog.line(
                        "LIVE", "gap",
                        "آخر كلامه → أول أداة | ${if (gap >= 0) "${gap}ms" else "مفيش speech-end"}"
                    )
                }
                val danger = LiveSession.dangerousVerb(allLines)
                if (danger != null && LiveSession.pendingVerb.isNotEmpty()) {
                    // بوابة مفتوحة أصلًا: الموديل بيعيد النداء بدل ما يستنى.
                    // مفيش سؤال تاني ومفيش تصفير للـttl — بنرد عليه إن فيه تأكيد مستني.
                    TomaLog.line("GATE", "reissue", "$danger | ignored")
                    val held = JSONArray()
                    validCalls.forEach { c ->
                        held.put(
                            JSONObject().put("id", c.id).put("name", c.name)
                                .put("response", JSONObject().put("result", "مستني تأكيد تامر — مفيش تنفيذ تاني"))
                        )
                    }
                    if (held.length() > 0) {
                        webSocket.send(
                            JSONObject().put("toolResponse", JSONObject().put("functionResponses", held)).toString()
                        )
                    }
                    return
                }
                if (danger != null && LiveSession.alreadyRanConfirmed(allLines)) {
                    // هو قال أيوه، والأمر اتنفّذ فعلًا — إعادة النداء من الموديل مش تنفيذ تاني
                    TomaLog.line("GATE", "confirm", "$danger | resumed=true | ok=already-ran")
                    val done = JSONArray()
                    validCalls.forEach { c ->
                        done.put(
                            JSONObject().put("id", c.id).put("name", c.name)
                                .put("response", JSONObject().put("result", "اتنفّذ خلاص بعد تأكيده"))
                        )
                    }
                    if (done.length() > 0) {
                        webSocket.send(
                            JSONObject().put("toolResponse", JSONObject().put("functionResponses", done)).toString()
                        )
                    }
                    return
                }
                if (danger != null && !LiveSession.confirmed && danger !in LiveSession.confirmedThisTurn) {
                    LiveSession.pendingVerb = danger
                    LiveSession.pendingLines = allLines
                    LiveSession.pendingAt = SystemClock.elapsedRealtime()
                    LiveSession.pendingTurn = LiveSession.turnCounter
                    LiveSession.confirmed = false
                    TomaLog.line("GATE", "ask", "$danger | ttl=60s | ${allLines.take(50)}")
                    val askResponses = JSONArray()
                    validCalls.forEach { c ->
                        askResponses.put(
                            JSONObject().put("id", c.id).put("name", c.name)
                                .put("response", JSONObject().put("result", "محتاج تأكيد منه على «$danger» الأول"))
                        )
                    }
                    webSocket.send(JSONObject().put("toolResponse", JSONObject().put("functionResponses", askResponses)).toString())
                    return
                }
                if (danger != null && LiveSession.confirmed) {
                    TomaLog.line("GATE", "confirmed", danger)
                    LiveSession.confirmed = false
                    LiveSession.confirmedThisTurn.add(danger)
                    LiveSession.pendingVerb = ""
                }
                // نفس الفعل اتأكد في النوبة دي: بينفّذ من غير سؤال تاني
                if (danger != null && danger in LiveSession.confirmedThisTurn && !LiveSession.confirmed) {
                    TomaLog.line("GATE", "confirmed-once", danger)
                }
                LiveSession.actionMode = true
                LiveSession.flushOut()
                LiveSession.enqueueLines(ctx, allLines) { result ->
                        val frameStart = SystemClock.elapsedRealtime()
                        val frameBytes = LiveSession.pushScreenNow()
                        val frameMs = SystemClock.elapsedRealtime() - frameStart
                        TomaLog.line("BENCH", "live-frame", "frame_ms=$frameMs | kb=${"%.1f".format(frameBytes / 1024.0)}")
                        val responses = JSONArray()
                        validCalls.forEach { c ->
                            if (c.id.isBlank() || c.id !in LiveSession.cancelledToolCallIds) {
                                responses.put(
                                    JSONObject().put("id", c.id).put("name", c.name)
                                        .put("response", JSONObject().put("result", result))
                                )
                            }
                        }
                        if (responses.length() > 0 && id == LiveSession.sockId) {
                            val resp = JSONObject().put("toolResponse", JSONObject().put("functionResponses", responses))
                            runCatching { webSocket.send(resp.toString()) }
                        }
                        TomaLog.line("LIVE", "tool-done", "calls=${responses.length()} | result=${result.take(60)}")
                        VoiceRunner.setPhase("listen")
                }
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (id != LiveSession.sockId) return
            TomaLog.line(
                "LIVE", "fail",
                "${t.javaClass.simpleName}: ${(t.message ?: "").take(120)} | http=${response?.code} | " +
                    "url=$WS_BASE | model=models/${model}"
            )
            if (!LiveSession.active.get()) return
            LiveSession.reconnectNow("${t.javaClass.simpleName}: ${(t.message ?: "").take(60)}")
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            if (id != LiveSession.sockId) return
            TomaLog.line("LIVE", "closing", "$code | ${reason.take(120)}")
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (id != LiveSession.sockId) return
            TomaLog.line("LIVE", "closed", "$code | $reason")
            if (!LiveSession.active.get()) return
            // 1007/1008 على جلسة بعتت مقبض resume = السيرفر رفض الاستكمال.
            // بنمسح المقبض ونفتح جلسة جديدة واحدة بالإعداد الكامل — مش دوران موديلات.
            val resumeRefused = LiveSession.handleSent && (code == 1007 || code == 1008) &&
                (
                    reason.contains("not found", true) || reason.contains("expired", true) ||
                        reason.contains("session", true)
                    )
            if (resumeRefused) {
                LiveSession.resumeHandle = ""
                LiveSession.handleSent = false
                LiveSession.useRealtimeConfig = true
                TomaLog.line("LIVE", "resume-rejected", "$code | fresh")
                LiveSession.reconnectNow("resume مرفوض $code")
                return
            }
            val rejected = code == 1007 || code == 1008 ||
                reason.contains("not found", true) || reason.contains("unsupported", true) ||
                reason.contains("model", true)
            val model = LiveSession.candidates.getOrNull(LiveSession.candIndex).orEmpty()
            if (rejected && LiveSession.candIndex + 1 < LiveSession.candidates.size) {
                LiveSession.candIndex += 1
                val next = LiveSession.candidates[LiveSession.candIndex]
                TomaLog.line("LIVE", "model-next", "الموديل $model اترفض ($code) — بجرب $next")
                LiveSession.stop("موديل مرفوض")
                val ctx = LiveSession.appCtx
                if (ctx != null) LiveSession.start(ctx)
                return
            }
            TomaLog.line("LIVE", "model-giveup", "$model | $code | مفيش موديل تاني")
            LiveSession.reconnectNow("اتقفل $code")
        }
    }



    /**
     * التنفيذ على ثريد واحد لوحده: الاستماع والترانسكريبت ما بيقفوش،
     * والأوامر بتتصف في طابور واحد أمر ورا التاني.
     */
    fun enqueueLines(
        ctx: Context,
        lines: String,
        onDone: (String) -> Unit
    ) {
        val key = normKey(lines)
        val now = SystemClock.elapsedRealtime()
        // الجملة اللي هو قالها من شوية طلب جديد، مش تكرار. التكرار اللي بنمسكه
        // هو لوب من الموديل جوّه نفس النوبة، أو فعل مش بيرجع (اتصال/رسالة/منبه/تذكير/إشعار).
        val firstKind = lines.split("\n")
            .mapNotNull { com.tamer.toma.data.CommandLine.parse(it.trim())?.kind }
            .firstOrNull()
        val window = if (firstKind in IRREVERSIBLE_KINDS) DUP_SIDE_EFFECT_MS else DUP_SAME_TURN_MS
        // التنقّل مش تكرار: الرجوع مرتين ورا بعض طلب حقيقي، ومش بنمنعه
        if (firstKind in NAV_KINDS) {
            TomaLog.line("CMD", "nav-skip", "$firstKind | ${lines.take(40)}")
        } else synchronized(seenCommands) {
            val prev = seenCommands[key]
            if (prev != null && now - prev < window) {
                TomaLog.line("CMD", "dup", "$firstKind | ${now - prev}ms | window=$window | ${lines.take(40)}")
                onDone("عملت ده لسه دلوقتي — تحب أعيده؟")
                return
            }
            seenCommands[key] = now
            if (seenCommands.size > 50) {
                val oldest = seenCommands.entries.minByOrNull { it.value }?.key
                if (oldest != null) seenCommands.remove(oldest)
            }
        }
        val queuedAt = now
        val se = speechEndedAt
        execScope.launch {
            val startAt = SystemClock.elapsedRealtime()
            toolBusy = true
            VoiceRunner.setBusy(true)
            VoiceRunner.setPhase("act")
            val result = runCatching {
                AgentLoop.runLines(
                    ctx,
                    lines.split("\n").map { it.trim() }.filter { it.isNotEmpty() },
                    request = LiveSession.lastUserRequest
                )
            }.getOrElse { "فشل: ${it.javaClass.simpleName}" }
            toolBusy = false
            VoiceRunner.setBusy(false)
            sendTextNext = true
            forceFrame = true
            val doneAt = SystemClock.elapsedRealtime()
            TomaLog.line(
                "CMD", "timing",
                "speech-end=${if (se > 0) se - startedAt else -1} | queued=${queuedAt - startedAt} | " +
                    "start=${startAt - startedAt} | done=${doneAt - startedAt} | " +
                    "q2s=${startAt - queuedAt}ms | s2d=${doneAt - startAt}ms"
            )
            TomaLog.line("LIVE", "listen-resumed", "بعد الأداة | mic=${mic != null}")
            // أوامر طويلة: بعد كل أداة بنقول للموديل يكمّل لوحده لحد ما الهدف يخلص،
            // بدل ما يستنى تامر يتكلم تاني. وبعد حد أقصى بنقفله ونطلب منه يسأل.
            continueStreak += 1
            val directive = when {
                continueStreak > MAX_CONTINUE -> {
                    continueStreak = 0
                    "\n\n(قف هنا: قول اللي وصلت له في سطر واحد واسألني سؤال واحد لو محتاج قرار.)"
                }
                else -> "\n\n(كمّل للخطوة الجاية على طول من غير ما تكلّمني. " +
                    "لو الهدف اتحقق اكتب done. لو محتاج قرار مني اسأل سؤال واحد قصير.)"
            }
            onDone(result + directive)
        }
    }

    /** الأفعال اللي مش بترجع: دي بس اللي بنمسك تكرارها عبر النوبات. */
    private val IRREVERSIBLE_KINDS = setOf("call", "sms", "alarm", "reminder", "notify")
    /** أفعال تنقّل: مابتدخلش فحص التكرار أصلًا. */
    private val NAV_KINDS = setOf("enter", "back", "home", "recents", "close_app")
    private const val DUP_SAME_TURN_MS = 4_000L
    private const val DUP_SIDE_EFFECT_MS = 15_000L

    /** نوبة جديدة من المستخدم: التكرار اللي فات مش له علاقة بالنوبة دي. */
    fun resetDedupe() {
        synchronized(seenCommands) { seenCommands.clear() }
    }

    private fun normKey(s: String): String = s.lowercase()
        .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    /** الأفعال الخطيرة: تُفحص من الفعل الفعلي في السطر (CommandLine.parse) مش substring عشوائي. */
    private val DANGEROUS_VERBS = setOf("call", "sms")
    /**
     * البوابة للأفعال اللي مش بترجع بس: فلوس، كلام بيتبعت، اتصال، أو حذف.
     * أي دوس عادي (منتج، تنقّل، بحث، إعدادات) مابيتسألش عليه — ده كان بيخليه يستنى
     * وهو عايزه يدوس.
     */
    private val DANGEROUS_WORDS = setOf(
        // فلوس
        "pay", "purchase", "buy", "checkout", "order", "place",
        "ادفع", "دفع", "الدفع", "اشتري", "اشتر", "شراء", "اطلب", "الطلب", "اتمام", "إتمام", "تأكيد",
        // كلام بيتبعت
        "send", "ابعت", "ارسل", "أرسل",
        // حذف
        "delete", "remove", "امسح", "احذف", "مسح", "حذف"
    )
    private val STRICT_CONFIRM_WORDS = setOf(
        "ايوه", "ايوة", "ايوا", "أيوه", "أيوة", "اه", "أه", "آه", "نعم", "تمام", "ماشي",
        "موافق", "اكد", "أكد", "نفذ", "نفّذ", "اتفضل", "يلا", "اكمل", "أكمل",
        "yes", "yeah", "yep", "yup", "ok", "okay", "sure", "confirm", "approved",
        "go ahead", "do it", "go", "correct",
        // طبيعي إنه يقول كده: «أكدت لك» وقف عند البوابة لحد ما انتهت
        "اكدت", "أكدت", "اكيد", "أكيد", "مؤكد", "متمم", "تمم", "تمام كده", "ماشي كده",
        "نفذها", "نفّذها", "اعملها", "اعملها", "اعمله", "اعملو", "يلا اعمل", "يلا نعمل",
        "confirmed", "yes do it", "go for it", "do that", "approve"
    )

    private val GATE_YES = setOf(
        "ايوه", "ايوة", "ايوا", "أيوه", "أيوة", "اه", "أه", "آه", "نعم", "تمام", "ماشي",
        "اتفضل", "يلا", "اكمل", "أكمل", "موافق", "اكد", "أكد", "نفذ", "نفّذ",
        "ok", "okay", "yes", "yeah", "yep", "yup", "sure", "confirm", "go", "approved",
        "اكدت", "أكدت", "اكيد", "أكيد", "مؤكد", "متمم", "تمم", "نفذها", "اعملها", "اعمله",
        "اعملو", "confirmed", "approve"
    )
    private val GATE_NO = setOf(
        "لا", "لأ", "لاء", "بلاش", "مش", "كنسل", "الغاء", "إلغاء", "استنى", "استني",
        "بطل", "خلاص", "no", "nope", "cancel", "stop", "never", "not",
        // «بلاش» و«سيبها» و«متعملهاش» = رفض صريح، مش سكوت
        "سيبها", "سيبو", "متعملهاش", "ماتعملهاش", "متعملهوش", "مش عايز", "مش عاوز",
        "لا شكرا", "مش دلوقتي", "بعدين", "dont", "don t", "no thanks", "skip", "skip it"
    )

    /**
     * قرار التأكيد من كلامه هو — مش من الموديل.
     * true = أيوه، false = لأ، null = لسه مفيش قرار.
     */
    fun gateDecision(raw: String): Boolean? {
        val cleaned = raw.lowercase()
            .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.isEmpty()) return null
        val words = cleaned.split(' ').filter { it.isNotEmpty() }
        val head = words.firstOrNull() ?: return null
        if (head in GATE_YES) return true
        if (head in GATE_NO) return false
        if (words.size <= 3) {
            val phrase = words.joinToString(" ")
            if (phrase in GATE_YES) return true
            if (phrase in GATE_NO) return false
        }
        return null
    }

    /** تأكيد واضح: الكلمة لوحدها، أو جملة قصيرة بتبدأ بيها («أيوه اتصل»). */
    fun isStrictConfirm(raw: String): Boolean {
        val cleaned = raw.lowercase()
            .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.isEmpty()) return false
        if (cleaned in STRICT_CONFIRM_WORDS) return true
        val words = cleaned.split(' ').filter { it.isNotEmpty() }
        if (words.size > 3) return false
        val first = words.firstOrNull() ?: return false
        return first in STRICT_CONFIRM_WORDS || words.take(2).joinToString(" ") in STRICT_CONFIRM_WORDS
    }

    fun dangerousVerb(lines: String): String? {
        for (raw in lines.split("\n")) {
            val cmd = com.tamer.toma.data.CommandLine.parse(raw) ?: continue
            if (cmd.kind in DANGEROUS_VERBS) {
                // اتصال باسم مطابق تمامًا (أو رقم صريح) وواحد بس → مفيش تأكيد.
                // التأكيد بيفضل لما الاسم قريب مش مطابق، أو فيه أكتر من حد بنفس الطبقة.
                if (cmd.kind == "call" && exactCallTarget(cmd.text)) {
                    TomaLog.line("GATE", "skip", "call | exact | ${cmd.text.take(30)}")
                    continue
                }
                return cmd.kind
            }
            if (cmd.kind == "tap" || cmd.kind == "long_press") {
                val tokens = cmd.label.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
                val hit = tokens.firstOrNull { it in DANGEROUS_WORDS }
                if (hit != null) return hit
            }
        }
        return null
    }

    /** أسماء التطبيقات المثبتة، أسماء بس من غير باكدجات — عشان الموديل ما يخمّنش باكدج. */
    private fun appNamesLine(): String {
        val ctx = appCtx ?: return ""
        val names = runCatching {
            com.tamer.toma.data.AppIndex.cached(ctx).map { it.label }.filter { it.isNotBlank() }.distinct()
        }.getOrDefault(emptyList())
        if (names.isEmpty()) return ""
        return "\n\nالتطبيقات المثبتة على الجهاز (أسماء بس): " + names.joinToString("، ")
    }

    private val SYSTEM = """
        إنت تومة، مساعدة صوتية سريعة جدًا على موبايل تامر. بتنفّذي أوامر على الشاشة بأداة run.
        لما تحتاجي تعملي حاجة على الموبايل نادي run فورًا من غير أي كلام أو شرح قبله:
        الدوس بالرقم من جدول العناصر بس، مش بالإحداثيات. أي دوس بإحداثيات هيتترفض.
        tap <رقم العنصر> <اسمه> | long_press <رقم العنصر> <اسمه> | type <رقم أو -> <نص> | enter | scroll <up|down>
        swipe <x1> <y1> <x2> <y2> | drag <x1> <y1> <x2> <y2> | back | home | recents
        open_app <اسم التطبيق أو الباكدج> | open_link <لينك> | alarm <ساعة> <دقيقة> <اسم> | timer <ثواني> <اسم>
        أي طلب فيه «افتح/شغّل» + اسم تطبيق لازم يتنفّذ بـopen_app بالاسم زي ما هو مكتوب (مثال: open_app ديوني).
        ممنوع تردّي «مش لاقياه» من غير ما تنادي open_app الأول — الاسم هو اللي بيتحوّل لباكدج عندنا.
        back (رجوع) | home (الشاشة الرئيسية) | recents (التطبيقات الأخيرة) | close_app <باكدج> (خروج من التطبيق)
        reminder <نص> | call <رقم أو اسم> | sms <رقم> <نص> | toggle <wifi|bluetooth|brightness|torch>
        notify <عنوان> | <نص> | media <play|pause|next|prev> | done | fail <السبب>
        قواعد السرعة والدقة:
        - التزمي باسم التطبيق/النافذة اللي بيرجعلك في «النافذة الحالية» واستخدمي أرقام الشاشة اللي رجعتلك بس.
        - لو هتفتحي يوتيوب أو جوجل وتبحثي جواهم، استخدمي open_link المباشر لنتائج البحث بدل خطوات متعددة.
        - متقوليش إنك عملت حاجة قبل ما الأداة ترجّع إنها اتعملت.
        - بعد التنفيذ اسكتي إلا لو فيه خطأ أو سؤال توضيحي قصير جدًا.
    """.trimIndent()
}
