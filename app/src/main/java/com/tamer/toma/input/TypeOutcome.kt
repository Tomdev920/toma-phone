package com.tamer.toma.input

/**
 * نتيجة محاولة كتابة واحدة — مصنّفة، مش boolean.
 * الفرق المهم: «اتأكدت إن النص دخل الخانة» حاجة، و«الكتابة اتبعتت بس مش قادر أقرا الخانة»
 * حاجة تانية، و«مش عارف» حاجة تالتة. اللي مش متأكد منه مينفعش يتحسب نجاح في الكلام.
 */
enum class TypeOutcome {
    /** قرينا الخانة بعد الكتابة ولقينا النص جواها. */
    Verified,

    /** الكتابة اتبعتت والاتصال شغال، بس الخانة مش بتورّي نص نقراه. */
    AcceptedUnverified,

    /** مفيش اتصال بالكيبورد أو مفيش نص نقراه خالص — مش عارفين حصل إيه. */
    CommitOutcomeUnknown,

    /** اتصال الكيبورد اتغيّر في نص الكتابة — وقفنا عشان ما نكتبش في خانة تانية. */
    InputSessionChanged,

    /** مفيش أي طريقة كتابة نجحت. */
    Rejected
}

data class TypeResult(val outcome: TypeOutcome, val how: String, val got: String = "") {
    /** النجاح اللي ينفع نبني عليه: متأكد، أو اتبعت ومش قادرين نقرا. */
    val ok: Boolean get() = outcome == TypeOutcome.Verified || outcome == TypeOutcome.AcceptedUnverified
    val word: String get() = when (outcome) {
        TypeOutcome.Verified -> "verified"
        TypeOutcome.AcceptedUnverified -> "accepted-unverified"
        TypeOutcome.CommitOutcomeUnknown -> "unknown"
        TypeOutcome.InputSessionChanged -> "session-changed"
        TypeOutcome.Rejected -> "rejected"
    }
}
