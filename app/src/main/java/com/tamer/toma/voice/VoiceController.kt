package com.tamer.toma.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import com.tamer.toma.data.TomaLog
import java.util.Locale

/**
 * الكلام: SpeechRecognizer (على الجهاز، عربي مصري) للسمع، وTextToSpeech للرد.
 * مفيش أي اتصال صوتي بالموديل — النص اللي بيتسمع بيدخل نفس مسار الأمر المكتوب.
 */
object VoiceController {

    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var arabicTts = false
    @Volatile private var speaking = false

    fun isSpeaking(): Boolean = speaking

    fun stopSpeaking() {
        speaking = false
        runCatching { tts?.stop() }
    }

    fun speechAvailable(ctx: Context): Boolean =
        runCatching { SpeechRecognizer.isRecognitionAvailable(ctx) }.getOrDefault(false)

    /** بيتنادى مرة واحدة من الشاشة (لازم يكون على الـmain thread). */
    fun ensureInit(ctx: Context) {
        val app = ctx.applicationContext
        if (recognizer == null) {
            recognizer = runCatching { SpeechRecognizer.createSpeechRecognizer(ctx.applicationContext) }
                .getOrNull()
            TomaLog.line("VOICE", "stt-init", "available=${speechAvailable(ctx)}")
        }
        if (tts == null) {
            tts = runCatching {
                TextToSpeech(app) { status ->
                    ttsReady = status == TextToSpeech.SUCCESS
                    if (!ttsReady) {
                        TomaLog.line("VOICE", "tts-init", "failed=$status")
                    } else {
                        runCatching {
                            val r = tts?.setLanguage(Locale("ar", "EG"))
                            arabicTts = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
                            if (!arabicTts) {
                                tts?.setLanguage(Locale.getDefault())
                                TomaLog.line("VOICE", "tts-lang", "ar-EG مش مدعوم — بستخدم ${Locale.getDefault()}")
                            } else {
                                TomaLog.line("VOICE", "tts-lang", "ar-EG")
                            }
                        }.onFailure {
                            TomaLog.line("VOICE", "tts-init-crash", (it.message ?: "").take(100))
                        }
                    }
                }
            }.getOrNull()
        }
    }

    private inline fun safe(tag: String, crossinline body: () -> Unit) {
        runCatching { body() }.onFailure {
            TomaLog.line("VOICE", "$tag-crash", (it.message ?: it.javaClass.simpleName).take(120))
        }
    }

    fun startListening(
        ctx: Context,
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onError: (String) -> Unit,
        onSpeechStart: (() -> Unit)? = null,
        onAmp: ((Float) -> Unit)? = null
    ) {
        val app = ctx.applicationContext
        ensureInit(app)
        val r = recognizer
        if (r == null) {
            onError("التعرّف على الكلام مش متاح على الجهاز")
            return
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-EG")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ar-EG")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            // السكوت في آخر الجملة: نستنى أطول بدل ما يقطع آخر كلمة
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 3000L)
        }
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = safe("ready") {
                TomaLog.line("VOICE", "ready", "بسمع")
            }

            override fun onBeginningOfSpeech() = safe("speech-start") {
                onSpeechStart?.invoke()
            }
            override fun onRmsChanged(rmsdB: Float) = safe("rms") {
                onAmp?.invoke(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
            }
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit

            override fun onError(error: Int) = safe("stt-error") {
                val why = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH -> "مسمعتش كلام واضح"
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "مفيش كلام"
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "مشكلة شبكة في التعرّف"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "إذن المايك مش متفعّل"
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "المستمع مشغول — جرّب تاني"
                    else -> "خطأ تعرّف ($error)"
                }
                // 5 = ERROR_CLIENT: إحنا اللي قفلنا المستمع، مش فشل حقيقي
                if (error == SpeechRecognizer.ERROR_CLIENT) {
                    TomaLog.line("VOICE", "stt-cancel", "$error | إحنا قافلينه")
                    return@safe
                }
                TomaLog.line("VOICE", "stt-error", "$error | $why")
                onError(why)
            }

            override fun onResults(results: Bundle?) = safe("results") {
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty().trim()
                TomaLog.line("VOICE", "heard", text.take(120))
                if (text.isEmpty()) onError("مسمعتش حاجة") else onFinal(text)
            }

            override fun onPartialResults(partialResults: Bundle?) = safe("partial") {
                val text = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty().trim()
                if (text.isNotEmpty()) onPartial(text)
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        // جلسة قديمة مفتوحة بتخلي الجديدة تفشل بـRECOGNIZER_BUSY
        runCatching { r.cancel() }
        runCatching { r.startListening(intent) }.onFailure {
            TomaLog.line("VOICE", "stt-start-fail", it.message ?: "")
            onError("مقدرتش أبدأ السماع: ${it.message ?: ""}")
        }
    }

    fun stopListening() {
        runCatching { recognizer?.stopListening() }
        runCatching { recognizer?.cancel() }
    }

    fun speak(text: String, onDone: (() -> Unit)? = null) {
        if (!ttsReady || text.isBlank()) {
            onDone?.invoke()
            return
        }
        runCatching {
            tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    speaking = true
                }

                override fun onDone(utteranceId: String?) {
                    speaking = false
                    onDone?.invoke()
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    speaking = false
                    onDone?.invoke()
                }
            })
            speaking = true
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "toma-${System.currentTimeMillis()}")
        }.onFailure {
            speaking = false
            TomaLog.line("VOICE", "speak-failed", (it.message ?: "").take(80))
            onDone?.invoke()
        }
    }

    fun shutdown() {
        speaking = false
        runCatching { recognizer?.destroy() }
        recognizer = null
        runCatching { tts?.shutdown() }
        tts = null
        ttsReady = false
    }
}
