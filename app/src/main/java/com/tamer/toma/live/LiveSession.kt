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
    private const val IDLE_CLOSE_MS = 60_000L
    private const val MAX_SESSION_MS = 10 * 60_000L

    private val http = OkHttpClient.Builder()
        .pingInterval(6, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var ws: WebSocket? = null
    private var mic: AudioRecord? = null
    private var micSource = MediaRecorder.AudioSource.VOICE_COMMUNICATION
    private var audioManager: android.media.AudioManager? = null
    private var out: AudioTrack? = null
    private var readerJob: Job? = null
    private var guardJob: Job? = null

    private val active = AtomicBoolean(false)
    @Volatile private var lastActivity = 0L
    @Volatile private var startedAt = 0L
    @Volatile private var resumeHandle: String = ""
    @Volatile private var appCtx: Context? = null
    @Volatile private var firstAudioAt = 0L
    @Volatile private var firstActionAt = 0L
    @Volatile private var openAt = 0L
    /** مش بنبعت صوت غير بعد setupComplete */
    @Volatile private var ready = false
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
    private var micBad = 0
    private var micBadLoggedAt = 0L

    fun isActive(): Boolean = active.get()

    /** بيرجّع رسالة خطأ بالعربي، أو null لو الجلسة فتحت. */
    fun start(ctx: Context): String? {
        val app = ctx.applicationContext
        if (active.get()) return null
        val key = Prefs.geminiKey(app)
        if (key.isEmpty()) return "مفيش مفتاح Gemini — الوضع الحالي شغال بيه، حطّه الأول"
        val model = liveModel(app, key)
            ?: return "المفتاح مش شايف موديل Live — هيفضل على الوضع الحالي"

        appCtx = app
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
        micLoggedAt = 0L
        playBytes = 0L
        playLoggedAt = 0L
        playBadLoggedAt = 0L
        frames = 0L
        firstChunkLogged = false
        micSource = MediaRecorder.AudioSource.VOICE_COMMUNICATION
        Prefs.setLive(app, true)
        VoiceRunner.setListening(true)
        VoiceRunner.setPhase("think")

        TomaLog.line("LIVE", "url", WS_BASE)
        runCatching {
            val am = app.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
            audioManager = am
            am.mode = android.media.AudioManager.MODE_IN_COMMUNICATION
            // من غير دي الصوت بيروح للسماعة الداخلية وبيبقى مفيش صوت مسموع
            am.isSpeakerphoneOn = true
            am.isMicrophoneMute = false
            TomaLog.line("LIVE", "audio-mode", "mode=${am.mode} | speaker=${am.isSpeakerphoneOn} | micMute=${am.isMicrophoneMute}")
        }.onFailure { TomaLog.line("LIVE", "audio-mode-failed", (it.message ?: it.javaClass.simpleName).take(120)) }
        val req = Request.Builder().url("$WS_BASE?key=$key").build()
        ws = http.newWebSocket(req, Listener(model))
        startMic(app)
        startGuard(app)
        val micOk = runCatching {
            app.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        TomaLog.line("LIVE", "start", "model=$model | micPerm=$micOk | resume=${resumeHandle.isNotEmpty()}")
        if (!micOk) TomaLog.line("LIVE", "mic-denied", "إذن المايك مش متفعّل — الصوت الطالع هيبقى ساكت")
        return null
    }

    fun stop(reason: String) {
        if (!active.getAndSet(false)) return
        runCatching { readerJob?.cancel() }
        runCatching { guardJob?.cancel() }
        runCatching { mic?.stop() }
        runCatching { mic?.release() }
        runCatching { out?.stop() }
        runCatching { out?.release() }
        mic = null
        out = null
        runCatching { ws?.close(1000, reason.take(50)) }
        ws = null
        runCatching {
            audioManager?.isSpeakerphoneOn = false
            audioManager?.mode = android.media.AudioManager.MODE_NORMAL
        }
        audioManager = null
        appCtx?.let { Prefs.setLive(it, false) }
        VoiceRunner.setListening(false)
        TomaLog.line(
            "LIVE", "stop",
            "$reason | عمر=${(SystemClock.elapsedRealtime() - startedAt) / 1000}s"
        )
    }

    /** موديل Live المتاح للمفتاح، أو null. */
    private fun liveModel(ctx: Context, key: String): String? {
        // كاش بس: طلب القايمة من الشبكة على الـmain thread بيرمي NetworkOnMainThreadException
        val models = com.tamer.toma.data.Planner.cachedModels()
        // الموديل الصح هو اللي بيعلن bidiGenerateContent — مش أي اسم فيه live
        val hit = models.firstOrNull { it.bidi }
        TomaLog.line(
            "LIVE", "model",
            "${hit?.id ?: "none"} | live=${models.count { it.bidi }} | total=${models.size}"
        )
        if (hit != null) return hit.id
        // القايمة نفسها مش راجعة → بنجرب الافتراضي المعروف
        if (models.isEmpty()) {
            TomaLog.line("LIVE", "model", "مفيش كاش للموديلات — بجرب $DEFAULT_MODEL")
            // تحديث الكاش في الخلفية للأمر الجاي
            Thread { runCatching { com.tamer.toma.data.Planner.listModels(key) } }.start()
            return DEFAULT_MODEL
        }
        return null
    }

    // ---------- الصوت ----------

    private fun startMic(ctx: Context) {
        val minBuf = AudioRecord.getMinBufferSize(
            MIC_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = minBuf.coerceAtLeast(FRAME_BYTES * 8)
        val rec = runCatching {
            AudioRecord(
                micSource,
                MIC_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                bufSize
            )
        }.getOrNull()
        if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
            TomaLog.line("LIVE", "mic-fail", "مش قادر أفتح المايك")
            stop("المايك مش متاح")
            return
        }
        mic = rec
        runCatching { rec.startRecording() }
        TomaLog.line(
            "LIVE", "mic-start",
            "state=${runCatching { rec.recordingState }.getOrDefault(-1)} | buf=$bufSize | source=$micSource"
        )
        readerJob = scope.launch {
            val buf = ByteArray(3200) // ~100ms
            while (isActive && active.get()) {
                if (!ready) {
                    // لسه مستنيين setupComplete — مش بنبعت حاجة قبلها
                    delay(60)
                    continue
                }
                val n = runCatching { rec.read(buf, 0, buf.size) }.getOrDefault(-1)
                if (n <= 0) {
                    micBad += 1
                    val now = SystemClock.elapsedRealtime()
                    if (now - micBadLoggedAt > 1000) {
                        micBadLoggedAt = now
                        TomaLog.line(
                            "LIVE", "mic-read",
                            "n=$n | bad=$micBad | state=${runCatching { rec.recordingState }.getOrDefault(-1)} | " +
                                "fgs=${com.tamer.toma.voice.TomaVoiceService.isRunning()}"
                        )
                    }
                    if (micBad > 20) {
                        TomaLog.line("LIVE", "mic-reopen", "قراءات فاشلة كتير — بعيد فتح المايك")
                        micBad = 0
                        runCatching { rec.stop() }
                        runCatching { rec.release() }
                        mic = null
                        micSource = if (micSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                            MediaRecorder.AudioSource.MIC
                        else MediaRecorder.AudioSource.VOICE_RECOGNITION
                        TomaLog.line("LIVE", "mic-switch", "source=$micSource")
                        startMic(ctx)
                        return@launch
                    }
                    delay(50)
                    continue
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
                    var peak = 0
                    var i = 0
                    while (i + 1 < n) {
                        val v = ((buf[i].toInt() and 0xFF) or (buf[i + 1].toInt() shl 8)).toShort().toInt()
                        val a = if (v < 0) -v else v
                        if (a > peak) peak = a
                        i += 2
                    }
                    if (peak > micPeak) micPeak = peak
                    if (now - micLoggedAt >= 1000) {
                        TomaLog.line(
                            "LIVE", "mic",
                            "chunks=$micChunks | bytes=$micBytes | peak=$micPeak | ${now - micLoggedAt}ms"
                        )
                        micLoggedAt = now
                        micPeak = 0
                    }
                    val data = Base64.encodeToString(buf.copyOf(n), Base64.NO_WRAP)
                    send(
                        JSONObject().put(
                            "realtimeInput",
                            JSONObject().put(
                                "mediaChunks",
                                JSONArray().put(
                                    JSONObject()
                                        .put("mimeType", "audio/pcm;rate=$MIC_RATE")
                                        .put("data", data)
                                )
                            )
                        )
                    )
                    lastActivity = SystemClock.elapsedRealtime()
                } else {
                    delay(50)
                }
            }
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
            TomaLog.line("LIVE", "first-audio", "${firstAudioAt}ms من فتح الجلسة")
        }
        VoiceRunner.setPhase("speak")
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
                if (now - lastActivity > IDLE_CLOSE_MS) {
                    TomaLog.line("LIVE", "guard", "سكوت ${IDLE_CLOSE_MS / 1000}s — بقفل")
                    stop("سكوت")
                    break
                }
                if (ready && now - lastActivity > 15_000) {
                    // فريم صامت: بيخلّي الجلسة ما تقعدش ساكتة
                    val silence = ByteArray(3200)
                    send(
                        JSONObject().put(
                            "realtimeInput",
                            JSONObject().put(
                                "mediaChunks",
                                JSONArray().put(
                                    JSONObject()
                                        .put("mimeType", "audio/pcm;rate=$MIC_RATE")
                                        .put("data", Base64.encodeToString(silence, Base64.NO_WRAP))
                                )
                            )
                        )
                    )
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

    private class Listener(val model: String) : WebSocketListener() {

        override fun onOpen(webSocket: WebSocket, response: Response) {
            LiveSession.openAt = SystemClock.elapsedRealtime()
            TomaLog.line("LIVE", "open", "${LiveSession.openAt - LiveSession.startedAt}ms")
            val setup = JSONObject().put(
                "setup",
                JSONObject()
                    .put("model", "models/$model")
                    .put(
                        "generationConfig",
                        JSONObject()
                            .put("responseModalities", JSONArray().put("AUDIO"))
                            .put("thinkingConfig", JSONObject().put("thinkingLevel", "LOW"))
                    )
                    .put(
                        "systemInstruction",
                        JSONObject().put(
                            "parts",
                            JSONArray().put(JSONObject().put("text", LiveSession.SYSTEM))
                        )
                    )
                    .put(
                        "tools",
                        JSONArray().put(
                            JSONObject().put(
                                "functionDeclarations",
                                JSONArray().put(
                                    JSONObject()
                                        .put("name", "run")
                                        .put("description", "تنفيذ سطور أوامر على شاشة الموبايل. سطر واحد لكل خطوة.")
                                        .put(
                                            "parameters",
                                            JSONObject()
                                                .put("type", "OBJECT")
                                                .put(
                                                    "properties",
                                                    JSONObject().put(
                                                        "lines",
                                                        JSONObject().put("type", "STRING")
                                                            .put("description", "سطور الأوامر مفصولة بسطر جديد")
                                                    )
                                                )
                                                .put("required", JSONArray().put("lines"))
                                        )
                                )
                            )
                        )
                    )
                    .put(
                        "realtimeInputConfig",
                        JSONObject()
                            .put(
                                "automaticActivityDetection",
                                JSONObject()
                                    .put("disabled", false)
                                    .put("endOfSpeechSensitivity", "END_SENSITIVITY_LOW")
                                    .put("prefixPaddingMs", 300)
                                    .put("silenceDurationMs", 800)
                            )
                            .put("activityHandling", "START_OF_ACTIVITY_INTERRUPTS")
                    )
                    .put("inputAudioTranscription", JSONObject())
                    .put("outputAudioTranscription", JSONObject())
                    .put(
                        "contextWindowCompression",
                        JSONObject()
                            .put("triggerTokens", "25600")
                            .put("slidingWindow", JSONObject().put("targetTokens", "12800"))
                    )
                    .put("sessionResumption", JSONObject())
            )
            val frame = setup.toString()
            TomaLog.line("LIVE", "setup-json", frame.take(400))
            val sent = webSocket.send(frame)
            LiveSession.setupSent = sent
            TomaLog.line("LIVE", "setup", "sent=$sent | bytes=${frame.length} | keys=${setup.keys().asSequence().toList()}")
        }

        /** Gemini بيرد أحيانًا بفريم ثنائي؛ من غير ده السيرفر يبان ساكت. */
        override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) {
            onMessage(webSocket, bytes.utf8())
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            LiveSession.lastActivity = SystemClock.elapsedRealtime()
            frames += 1
            if (!firstFrameLogged) {
                firstFrameLogged = true
                TomaLog.line("LIVE", "first-frame", text.take(320))
            }
            val o = runCatching { JSONObject(text) }.getOrNull() ?: return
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
            TomaLog.line("LIVE", "frame", "#$frames | $kind | ${text.length}B")
            if (o.has("setupComplete")) {
                ready = true
                TomaLog.line("LIVE", "setup-complete", "${SystemClock.elapsedRealtime() - LiveSession.openAt}ms من الفتح")
            }
            // استئناف
            o.optJSONObject("sessionResumptionUpdate")?.let {
                if (it.optBoolean("resumable", false)) {
                    LiveSession.resumeHandle = it.optString("newHandle").orEmpty()
                    TomaLog.line("LIVE", "resume-handle", "len=${LiveSession.resumeHandle.length}")
                }
            }
            // صوت الرد
            val parts = o.optJSONObject("serverContent")?.optJSONObject("modelTurn")
                ?.optJSONArray("parts")
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val p = parts.optJSONObject(i) ?: continue
                    val inline = p.optJSONObject("inlineData") ?: continue
                    val b64 = inline.optString("data")
                    if (b64.isNotEmpty()) {
                        val pcm = runCatching { Base64.decode(b64, Base64.NO_WRAP) }.getOrNull()
                        if (pcm != null) {
                            TomaLog.line("LIVE", "audio-in", "bytes=${pcm.size} | ${inline.optString("mimeType")}")
                            LiveSession.play(pcm)
                        }
                    }
                }
            }
            // مقاطعة: هو اتكلم وإحنا بنتكلم
            if (o.optJSONObject("serverContent")?.optBoolean("interrupted") == true) {
                LiveSession.flushOut()
                TomaLog.line("LIVE", "barge-in", "وقف الصوت وسمع")
                VoiceRunner.setPhase("listen")
            }
            if (o.optJSONObject("serverContent")?.optBoolean("turnComplete") == true) {
                VoiceRunner.setPhase("listen")
            }
            // أداة
            val calls = o.optJSONObject("toolCall")?.optJSONArray("functionCalls")
            if (calls != null && calls.length() > 0) {
                val c = calls.optJSONObject(0) ?: return
                val id = c.optString("id")
                val lines = c.optJSONObject("args")?.optString("lines").orEmpty()
                TomaLog.line("LIVE", "tool", "id=$id | ${lines.take(80)}")
                if (LiveSession.firstActionAt == 0L) LiveSession.firstActionAt = SystemClock.elapsedRealtime() - LiveSession.openAt
                VoiceRunner.setPhase("act")
                val ctx = LiveSession.appCtx
                val result = if (ctx == null) "مفيش سياق" else LiveSession.runBlockingLines(ctx, lines)
                val resp = JSONObject().put(
                    "toolResponse",
                    JSONObject().put(
                        "functionResponses",
                        JSONArray().put(
                            JSONObject().put("id", id).put("name", "run")
                                .put("response", JSONObject().put("result", result))
                        )
                    )
                )
                webSocket.send(resp.toString())
                TomaLog.line("LIVE", "tool-done", "firstActionAt=${LiveSession.firstActionAt}ms | result=${result.take(60)}")
                VoiceRunner.setPhase("speak")
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            TomaLog.line(
                "LIVE", "fail",
                "${t.javaClass.simpleName}: ${(t.message ?: "").take(120)} | http=${response?.code} | " +
                    "url=$WS_BASE | model=models/${model}"
            )
            val ctx = LiveSession.appCtx
            // استئناف لو عندنا مقبض، وإلا جلسة جديدة، وإلا رجوع للوضع الحالي
            if (LiveSession.resumeHandle.isNotEmpty()) {
                TomaLog.line("LIVE", "resume-try", "handle=${LiveSession.resumeHandle.take(8)}…")
                val again = ctx?.let { LiveSession.reconnect(it) }
                if (again == null && ctx != null) {
                    TomaLog.line("LIVE", "resume-refused", "بنبدأ جلسة جديدة")
                    LiveSession.resumeHandle = ""
                    ctx.let { LiveSession.start(it) }
                }
            } else {
                TomaLog.line("LIVE", "fallback", "رجوع للوضع الحالي")
                VoiceRunner.sayNow(ctx ?: return, "الجلسة اتقطعت — رجعت للوضع العادي")
                LiveSession.stop("قطع الاتصال")
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            TomaLog.line("LIVE", "closing", "$code | ${reason.take(120)}")
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            TomaLog.line("LIVE", "closed", "$code | $reason")
            if (LiveSession.active.get()) LiveSession.stop("الاتصال اتقفل")
        }
    }

    private fun reconnect(ctx: Context): String? = start(ctx)

    private fun runBlockingLines(ctx: Context, lines: String): String =
        kotlinx.coroutines.runBlocking {
            AgentLoop.runLines(ctx, lines.split("\n").map { it.trim() }.filter { it.isNotEmpty() })
        }

    private val SYSTEM = """
        إنت تومة، مساعدة صوتية على موبايل تامر. بتتكلم مصري قصير، وبتنفّذ أوامر على الشاشة بأداة run.
        لما تحتاج تعمل حاجة على الموبايل نادي run بسطور، سطر واحد لكل خطوة:
        tap <رقم> <اسم> | long_press <رقم> <اسم> | type <رقم أو -> <نص> | enter | scroll <up|down>
        swipe <x1> <y1> <x2> <y2> | drag <x1> <y1> <x2> <y2> | back | home | recents
        open_app <باكدج> | open_link <لينك> | alarm <ساعة> <دقيقة> <اسم> | timer <ثواني> <اسم>
        reminder <نص> | call <رقم أو اسم> | sms <رقم> <نص> | toggle <wifi|bluetooth|brightness|torch>
        notify <عنوان> | <نص> | media <play|pause|next|prev> | done | fail <السبب>
        الأرقام لازم تكون من قايمة الشاشة اللي بترجعلك في نتيجة الأداة.
        متقولش إنك عملت حاجة قبل ما الأداة ترجّع إنها اتعملت.
    """.trimIndent()
}
