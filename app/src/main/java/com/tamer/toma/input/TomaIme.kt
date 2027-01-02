package com.tamer.toma.input

import android.inputmethodservice.InputMethodService
import android.view.View
import android.view.inputmethod.ExtractedTextRequest
import com.tamer.toma.data.TomaLog

/**
 * InputMethod صغير: بيتفعّل زي أي كيبورد، ومابيعرضش كيبورد خالص.
 * لما يكون مفعّل ومختار، تومة بتكتب عن طريقه بـInputConnection بدل ACTION_SET_TEXT —
 * وده الطريق الوحيد اللي بيشتغل في خانات WebView وCompose اللي بترفض ACTION_SET_TEXT
 * (زي خانة «مراسلة...» في هونستا، اللي بترجّع true وبتفضل فاضية).
 *
 * كل كتابة ليها قراءة قبل وبعد: مفيش «تم» من غير ما نشوف النص في الخانة.
 */
class TomaIme : InputMethodService() {

    companion object {
        @Volatile private var instance: TomaIme? = null
        @Volatile private var lastLoggedState: String = ""

        fun isReady(): Boolean = instance?.currentInputConnection != null

        fun imeId(ctx: android.content.Context): String =
            "${ctx.packageName}/${TomaIme::class.java.name}"

        /** الكيبورد بتاعنا متفعّل في إعدادات أندرويد؟ */
        fun isEnabled(ctx: android.content.Context): Boolean = runCatching {
            val enabled = android.provider.Settings.Secure.getString(
                ctx.contentResolver, android.provider.Settings.Secure.ENABLED_INPUT_METHODS
            ).orEmpty()
            enabled.contains(imeId(ctx))
        }.getOrDefault(false)

        /** الكيبورد بتاعنا هو المختار دلوقتي (اللي بيظهر لما خانة تتلمس)؟ */
        fun isSelected(ctx: android.content.Context): Boolean = runCatching {
            val cur = android.provider.Settings.Secure.getString(
                ctx.contentResolver, android.provider.Settings.Secure.DEFAULT_INPUT_METHOD
            ).orEmpty()
            cur == imeId(ctx)
        }.getOrDefault(false)

        fun state(ctx: android.content.Context): String =
            "enabled=${isEnabled(ctx)} | selected=${isSelected(ctx)} | conn=${isReady()}"

        /**
         * محاولة تخليه المختار لو هو متفعّل بس مش مختار.
         * بيرجّع الحالة بعده — والحالة هي الحكم، مش نجاح النداء.
         * بيتسجّل بس لما الحالة تتغيّر، عشان اللوج ما يتزحمش.
         */
        fun prepare(ctx: android.content.Context): String {
            val before = state(ctx)
            if (isEnabled(ctx) && !isSelected(ctx)) {
                runCatching {
                    val imm = ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                    imm?.setInputMethod(null, imeId(ctx))
                }.onFailure { TomaLog.line("IME", "select-failed", (it.message ?: it.javaClass.simpleName).take(80)) }
                Thread.sleep(180)
            }
            val after = state(ctx)
            if (after != lastLoggedState) {
                lastLoggedState = after
                TomaLog.line("IME", "state", "before=$before | after=$after")
            }
            return after
        }

        /**
         * كتابة في الخانة اللي ماسكة التركيز عن طريق الـInputConnection،
         * بقراءة قبل وبعد، ومحاولة تانية بعد ١٠٠ملي بس لو الخانة فضلت فاضية
         * (عشان ما نكتبش النص مرتين).
         */
        fun typeVerified(text: String): TypeResult {
            val ime = instance ?: return TypeResult(TypeOutcome.CommitOutcomeUnknown, "no-ime")
            val ic = ime.currentInputConnection
                ?: return TypeResult(TypeOutcome.CommitOutcomeUnknown, "no-connection")
            fun read(): String? = runCatching {
                ic.getExtractedText(ExtractedTextRequest(), 0)?.text?.toString()
            }.getOrNull()

            var sawReadable = read() != null
            var committed = false
            var last = ""
            for (attempt in 1..2) {
                committed = runCatching { ic.commitText(text, 1) }.getOrDefault(false) || committed
                Thread.sleep(100)
                if (ime.currentInputConnection !== ic) {
                    return TypeResult(TypeOutcome.InputSessionChanged, "ime-$attempt-session")
                }
                val after = read()
                if (after != null) {
                    sawReadable = true
                    last = after
                    if (after.contains(text)) return TypeResult(TypeOutcome.Verified, "ime-$attempt", after.take(60))
                }
                // المحاولة التانية بس لو الخانة لسه فاضية — مش هنكرّر النص على نص موجود
                if (attempt == 1 && last.isNotBlank()) break
            }
            return when {
                !sawReadable -> TypeResult(TypeOutcome.CommitOutcomeUnknown, "ime-notext")
                committed -> TypeResult(TypeOutcome.AcceptedUnverified, "ime-nomatch", last.take(60))
                else -> TypeResult(TypeOutcome.Rejected, "ime-rejected", last.take(60))
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        TomaLog.line("IME", "on", "الكيبورد بتاع تومة اشتغل")
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onCreateInputView(): View? = null

    override fun onStartInput(attribute: android.view.inputmethod.EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        instance = this
    }
}
