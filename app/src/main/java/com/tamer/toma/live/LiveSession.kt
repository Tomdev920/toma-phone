package com.tamer.toma.live

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Base64
import com.tamer.toma.core.Prefs
import com.tamer.toma.core.TomaLog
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
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * الطبقة الأولى: الصوت والجلسة، ومفيش أي حاجة تانية.
 *
 * قواعد ثابتة:
 * - ريكوردر واحد، ومالك واحد.
 * - مفيش بوابة طاقة ولا أي رقم مطلق. كل فريم الريكوردر بيرجّعه بيتبعت،
 *   والسيرفر هو اللي بيقرر بداية ونهاية الكلام.
 * - مفيش تبديل مصدر في نص الجلسة.
 * - كتم الميديا وأخذ تركيز الصوت قبل ما المايك يفتح.
 * - إعادة اتصال بلا نهاية مع تباعد.
 */
object LiveSession {

    private const val WS =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    private const val MIC_RATE = 16_000
    private const val OUT_RATE = 24_000
    private const val FRAME = 3200

    private val http = OkHttpClient.Builder()
        .pingInterval(6, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var ws: WebSocket? = null
    private var mic: AudioRecord? = null
    private var out: AudioTrack? = null
    private var micJob: Job? = null
    private var am: AudioManager? = null
    private var focus: AudioFocusRequest? = null
    private var savedVol = -1
    private var mediaMuted = false

    @Volatile private var active = false
    @Volatile private var ready = false
    @Volatile private var appCtx: Context? = null
    @Volatile private var sent = 0L
    @Volatile private var firstFrameLogged = false
    @Volatile private var speaking = false
    @Volatile private var lastActivity = 0L
    @Volatile private var startedAt = 0L
    @Volatile var lastPeak = 0
    @Volatile var frames = 0L

    fun isActive() = active

    fun start(ctx: Context): String? {
        val app = ctx.applicationContext
        if (active) return null
        val key = Prefs.geminiKey(app)
        if (key.isEmpty()) return "مفيش مفتاح"
        appCtx = app
        active = true
        ready = false
        sent = 0L
        frames = 0L
        firstFrameLogged = false
        startedAt = SystemClock.elapsedRealtime()
        lastActivity = startedAt

        am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am?.mode = AudioManager.MODE_IN_COMMUNICATION
        am?.isSpeakerphoneOn = true
        TomaLog.line("AUDIO", "mode", "in_communication | speaker=true")
        muteMedia()

        openSocket(app, Prefs.model(app))
        startGuard()
        return null
    }

    fun stop(reason: String) {
        if (!active) return
        active = false
        ready = false
        runCatching { micJob?.cancel() }
        runCatching { mic?.stop() }
        runCatching { mic?.release() }
        mic = null
        runCatching { out?.stop() }
        runCatching { out?.release() }
        out = null
        runCatching { ws?.close(1000, reason.take(40)) }
        ws = null
        restoreMedia()
        runCatching { am?.isSpeakerphoneOn = false }
        runCatching { am?.mode = AudioManager.MODE_NORMAL }
        am = null
        TomaLog.line("LIVE", "stop", "$reason | ${(SystemClock.elapsedRealtime() - startedAt) / 1000}s")
    }

    // ---------- الميديا ----------

    private fun muteMedia() {
        val a = am ?: return
        runCatching {
            if (mediaMuted) return
            mediaMuted = true
            savedVol = a.getStreamVolume(AudioManager.STREAM_MUSIC)
            a.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .build()
            focus = req
            val got = a.requestAudioFocus(req)
            TomaLog.line("AUDIO", "focus", "granted=${got == AudioManager.AUDIOFOCUS_REQUEST_GRANTED} | mediaMuted")
        }.onFailure { TomaLog.line("AUDIO", "focus-fail", it.javaClass.simpleName) }
    }

    private fun restoreMedia() {
        val a = am
        runCatching {
            if (!mediaMuted) return
            mediaMuted = false
            a?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
            if (savedVol > 0) a?.setStreamVolume(AudioManager.STREAM_MUSIC, savedVol, 0)
            focus?.let { a?.abandonAudioFocusRequest(it) }
            focus = null
            TomaLog.line("AUDIO", "focus", "released | vol=$savedVol")
        }
    }

    // ---------- الشبكة ----------

    private fun openSocket(app: Context, model: String) {
        val key = Prefs.geminiKey(app)
        val old = ws
        ws = null
        ready = false
        runCatching { old?.cancel() }
        val req = Request.Builder().url("$WS?key=$key").build()
        ws = http.newWebSocket(req, Listener(model))
        TomaLog.line("LIVE", "open", "model=$model")
    }

    private class Listener(val model: String) : WebSocketListener() {

        override fun onOpen(webSocket: WebSocket, response: Response) {
            val speech = JSONObject()
                .put("voice_config", JSONObject().put("prebuilt_voice_config", JSONObject().put("voice_name", "Leda")))
                .put("language_code", "ar-EG")
            val setup = JSONObject().put(
                "setup",
                JSONObject()
                    .put("model", "models/$model")
                    .put(
                        "generationConfig",
                        JSONObject()
                            .put("responseModalities", JSONArray().put("AUDIO"))
                            .put("speechConfig", speech)
                            .put("thinkingConfig", JSONObject().put("thinkingLevel", "MINIMAL"))
                    )
                    .put(
                        "systemInstruction",
                        JSONObject()
                            .put("parts", JSONArray().put(JSONObject().put("text", PROMPT)))
                            .put("role", "user")
                    )
                    .put("inputAudioTranscription", JSONObject())
                    .put("outputAudioTranscription", JSONObject())
                    .put("contextWindowCompression", JSONObject().put("sliding_window", JSONObject()))
            )
            val frame = setup.toString()
            TomaLog.line("LIVE", "setup", "bytes=${frame.length}")
            webSocket.send(frame)
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = onMessage(webSocket, bytes.utf8())

        override fun onMessage(webSocket: WebSocket, text: String) {
            lastActivity = SystemClock.elapsedRealtime()
            frames += 1
            val o = runCatching { JSONObject(text) }.getOrNull() ?: return
            if (o.has("error")) {
                TomaLog.line("LIVE", "server-error", o.optJSONObject("error")?.optString("message").orEmpty().take(160))
            }
            if (o.has("setupComplete")) {
                ready = true
                TomaLog.line("LIVE", "setup-complete", "${SystemClock.elapsedRealtime() - startedAt}ms")
                openMic()
            }
            val sc = o.optJSONObject("serverContent") ?: return
            sc.optJSONObject("inputTranscription")?.optString("text")?.takeIf { it.isNotBlank() }?.let {
                TomaLog.line("LIVE", "heard", it.take(120))
            }
            sc.optJSONObject("outputTranscription")?.optString("text")?.takeIf { it.isNotBlank() }?.let {
                TomaLog.line("LIVE", "said", it.take(120))
            }
            if (sc.optBoolean("interrupted")) {
                speaking = false
                runCatching { out?.pause() }
                runCatching { out?.flush() }
                runCatching { out?.play() }
                TomaLog.line("LIVE", "barge-in", "server")
            }
            if (sc.optBoolean("turnComplete")) speaking = false
            val parts = sc.optJSONObject("modelTurn")?.optJSONArray("parts") ?: return
            for (i in 0 until parts.length()) {
                val p = parts.optJSONObject(i) ?: continue
                val inline = p.optJSONObject("inlineData") ?: continue
                val b64 = inline.optString("data")
                if (b64.isEmpty()) continue
                val pcm = runCatching { Base64.decode(b64, Base64.NO_WRAP) }.getOrNull() ?: continue
                play(pcm)
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            TomaLog.line(
                "LIVE", "fail",
                "${t.javaClass.simpleName}: ${(t.message ?: "").take(100)} | http=${response?.code}"
            )
            if (active) reopen("${t.javaClass.simpleName}")
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            TomaLog.line("LIVE", "closed", "$code | ${reason.take(80)}")
            if (active) reopen("closed $code")
        }
    }

    /** إعادة اتصال بلا نهاية: ١، ٢، ٤، ٨، ١٥ ثانية. */
    private fun reopen(reason: String) {
        scope.launch {
            var attempt = 0
            while (active) {
                attempt += 1
                val wait = minOf(15_000L, 1000L shl ((attempt - 1).coerceAtMost(4)))
                TomaLog.line("LIVE", "reconnect", "attempt=$attempt | wait=${wait}ms | $reason")
                delay(wait)
                val app = appCtx ?: return@launch
                openSocket(app, Prefs.model(app))
                val t0 = SystemClock.elapsedRealtime()
                while (SystemClock.elapsedRealtime() - t0 < 8000 && active && !ready) delay(100)
                if (ready) {
                    TomaLog.line("LIVE", "reconnected", "attempts=$attempt | ${SystemClock.elapsedRealtime() - t0}ms")
                    if (mic == null) openMic()
                    return@launch
                }
            }
        }
    }

    // ---------- المايك ----------

    private fun openMic() {
        val app = appCtx ?: return
        // ريكوردر واحد بس
        mic?.let {
            TomaLog.line("MIC", "stale-released", "state=${runCatching { it.recordingState }.getOrDefault(-1)}")
            runCatching { it.stop() }
            runCatching { it.release() }
            mic = null
        }
        micJob?.cancel()
        muteMedia()
        val minBuf = AudioRecord.getMinBufferSize(
            MIC_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = maxOf(minBuf * 2, FRAME * 4)
        val rec = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MIC_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize
            )
        }.getOrNull()
        if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
            TomaLog.line("MIC", "unavailable", "state=${rec?.state ?: -1}")
            return
        }
        runCatching { rec.startRecording() }
        mic = rec
        TomaLog.line(
            "MIC", "open",
            "source=VOICE_COMMUNICATION | state=${rec.state} | recording=${rec.recordingState} | buf=$bufSize | recorders=1"
        )
        micJob = scope.launch {
            val buf = ByteArray(FRAME)
            while (isActive && active) {
                if (!ready) {
                    delay(50)
                    continue
                }
                val n = runCatching { rec.read(buf, 0, buf.size) }.getOrDefault(-1)
                if (n <= 0) {
                    TomaLog.line("MIC", "read", "n=$n | state=${runCatching { rec.recordingState }.getOrDefault(-1)}")
                    delay(30)
                    continue
                }
                var peak = 0
                var i = 0
                while (i + 1 < n) {
                    val v = ((buf[i].toInt() and 0xFF) or (buf[i + 1].toInt() shl 8)).toShort().toInt()
                    val a = if (v < 0) -v else v
                    if (a > peak) peak = a
                    i += 2
                }
                lastPeak = peak
                // مفيش بوابة: كل فريم بيتبعت. القمة للمعلومة بس.
                send(
                    JSONObject().put(
                        "realtimeInput",
                        JSONObject().put(
                            "audio",
                            JSONObject()
                                .put("mimeType", "audio/pcm;rate=$MIC_RATE")
                                .put("data", Base64.encodeToString(buf.copyOf(n), Base64.NO_WRAP))
                        )
                    )
                )
                sent += 1
                if (!firstFrameLogged) {
                    firstFrameLogged = true
                    TomaLog.line("LIVE", "audio-first", "raw=$peak | bytes=$n | ${SystemClock.elapsedRealtime() - startedAt}ms")
                }
                if (sent % 50L == 0L) {
                    TomaLog.line("AUDIO", "frames", "sent=$sent | peak=$peak | ready=$ready")
                }
                lastActivity = SystemClock.elapsedRealtime()
            }
        }
    }

    // ---------- الصوت الراجع ----------

    private fun play(pcm: ByteArray) {
        val t = out ?: run {
            val minBuf = AudioTrack.getMinBufferSize(
                OUT_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            val tr = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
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
                    .setBufferSizeInBytes(maxOf(minBuf * 2, 8192))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            }.getOrNull() ?: return
            runCatching { tr.play() }
            out = tr
            TomaLog.line("AUDIO", "play", "created | state=${tr.state} | playState=${tr.playState}")
            tr
        }
        speaking = true
        val wrote = runCatching { t.write(pcm, 0, pcm.size) }.getOrDefault(-1)
        if (wrote <= 0) TomaLog.line("AUDIO", "play-write", "wrote=$wrote | playState=${t.playState}")
    }

    private fun send(o: JSONObject): Boolean {
        if (!ready) return false
        return runCatching { ws?.send(o.toString()) }.getOrNull() == true
    }

    private fun startGuard() {
        scope.launch {
            while (isActive && active) {
                delay(5000)
                if (SystemClock.elapsedRealtime() - lastActivity > 120_000) {
                    TomaLog.line("LIVE", "idle", "دقيقتين سكوت — بقفل")
                    stop("سكوت")
                    break
                }
            }
        }
    }

    private const val PROMPT = "إنت تومة، مساعدة صوتية على موبايل تامر. بتتكلم مصري قصير وواضح."
}
