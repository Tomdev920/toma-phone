package com.tamer.toma.access

/**
 * حسابات فقاعة الأوفرلاي — كود نقي من غير أي حاجة من أندرويد، عشان يتختبر على الـJVM.
 */
object BubbleMath {

    /**
     * مكان الفقاعة جوه حدود الشاشة.
     * لو الإحداثيات المحفوظة سالبة (يعني عمرها ما اتحفظت) بنستخدم المكان الافتراضي،
     * وبعدها بنقصّها على المساحة الظاهرة: من فوق تحت شريط الحالة، ومن تحت فوق شريط التنقل.
     * الإحداثيات دي بـgravity=TOP|START، فالمدى بيبدأ من ٠ وينتهي عند عرض الشاشة ناقص الفقاعة.
     */
    fun clamp(
        savedX: Int,
        savedY: Int,
        screenW: Int,
        screenH: Int,
        size: Int,
        sizeH: Int,
        topInset: Int,
        bottomInset: Int,
        defaultX: Int,
        defaultY: Int,
    ): Pair<Int, Int> {
        val maxX = (screenW - size).coerceAtLeast(0)
        val minY = topInset.coerceAtLeast(0)
        val maxY = (screenH - bottomInset - sizeH).coerceAtLeast(minY)
        val x = if (savedX >= 0) savedX else defaultX
        val y = if (savedY >= 0) savedY else defaultY
        return x.coerceIn(0, maxX) to y.coerceIn(minY, maxY)
    }

    /**
     * مكان الفقاعة لما نيجي نعرضها عند نقطة معيّنة (مركز فقاعة الشاشة الرئيسية):
     * بنحوّل المركز لأعلى-شمال، وبنقصّه على المساحة الظاهرة.
     */
    fun clampCenter(
        centerX: Int,
        centerY: Int,
        screenW: Int,
        screenH: Int,
        size: Int,
        sizeH: Int,
        topInset: Int,
        bottomInset: Int,
    ): Pair<Int, Int> {
        val maxX = (screenW - size).coerceAtLeast(0)
        val minY = topInset.coerceAtLeast(0)
        val maxY = (screenH - bottomInset - sizeH).coerceAtLeast(minY)
        val x = (centerX - size / 2).coerceIn(0, maxX)
        val y = (centerY - sizeH / 2).coerceIn(minY, maxY)
        return x to y
    }
}
