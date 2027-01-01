package com.tamer.toma.input

import android.inputmethodservice.InputMethodService
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.tamer.toma.data.TomaLog

/**
 * InputMethod صغير: بيتفعّل زي أي كيبورد، ومابيعرضش كيبورد خالص.
 * لما يكون مفعّل، تومة بتكتب عن طريقه بـInputConnection بدل ACTION_SET_TEXT —
 * ده بيشتغل في الخانات اللي بترفض ACTION_SET_TEXT (WebView، حقول كومبوز).
 * تفعيله مرة واحدة من إعدادات أندرويد (زي أي كيبورد).
 */
class TomaIme : InputMethodService() {

    companion object {
        @Volatile private var instance: TomaIme? = null
        fun isReady(): Boolean = instance?.currentInputConnection != null

        /**
         * بيكتب بالـInputMethod في خانة **ماسكة التركيز** بس.
         * لو الخانة مش ماسكة التركيز بنرجّع false ونكمّل بـACTION_SET_TEXT،
         * عشان ما نكتبش في خانة غير اللي الموديل اختارها.
         */
        /** الكيبورد بتاعنا متفعّل فعلًا؟ (بنقرا القايمة، مش بنستنى حاجة) */
        fun isEnabled(ctx: android.content.Context): Boolean {
            val enabled = android.provider.Settings.Secure.getString(
                ctx.contentResolver, android.provider.Settings.Secure.ENABLED_INPUT_METHODS
            ).orEmpty()
            val id = "${ctx.packageName}/${TomaIme::class.java.name}"
            return enabled.contains(id)
        }

        fun commit(ctx: android.content.Context, node: AccessibilityNodeInfo, text: String): Boolean {
            val ime = instance ?: return false
            if (!isReady()) return false
            if (!isEnabled(ctx)) return false
            if (!node.isEditable) return false
            val focused = runCatching { node.isFocused }.getOrDefault(false)
            if (!focused) return false
            return ime.type(text)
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

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        instance = this
    }

    /**
     * بيكتب في الخانة اللي ماسكة التركيز. بيرجّع false لو الكيبورد مش مفعّل
     * أو مفيش InputConnection — وساعتها التطبيق بيرجع لـACTION_SET_TEXT.
     */
    fun type(text: String): Boolean {
        val ic: InputConnection = currentInputConnection ?: return false
        return runCatching {
            ic.commitText(text, 1)
            true
        }.getOrDefault(false)
    }

    /** بيفوكس العنصر اللي إحنا عايزينه الأول، وبعدها بيكتب. */
    fun typeIntoNode(node: AccessibilityNodeInfo, text: String): Boolean {
        if (!node.isEditable) return false
        return type(text)
    }
}
