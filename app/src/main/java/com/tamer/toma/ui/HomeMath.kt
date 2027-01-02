package com.tamer.toma.ui

/**
 * حسابات شريط الوضعين — كود نقي عشان يتختبر.
 * العنصر الأول في RTL على اليمين، فالشريط الأبيض بيروح يمين لما «تحكّم كامل» مختار.
 */
object HomeMath {
    val MODE_LABELS = listOf("تحكّم كامل", "يسألني أولًا")

    fun modeSlot(fullControl: Boolean): Int = if (fullControl) 0 else 1

    /** نسبة موضع الشريط الأبيض من عرض الشريط: ١ = أقصى اليمين (العنصر الأول)، ٠ = أقصى الشمال. */
    fun pillFraction(slot: Int): Float = if (slot == 0) 1f else 0f
}
