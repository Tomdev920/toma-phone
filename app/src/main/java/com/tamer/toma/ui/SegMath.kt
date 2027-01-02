package com.tamer.toma.ui

/**
 * حساب مكان وعرض كبسولة السلايدر — كود نقي بيتختبر على الـJVM.
 * العرض والموضع بيتقاسوا من عرض التراك الحقيقي بالبكسل، مفيش أي ضرب لنسبة متحركة في عرض.
 */
object SegMath {

    /** خانة العنصر في إحداثيات LTR: ٠ = شمال. في RTL العنصر الأول بيقع على اليمين. */
    fun slot(index: Int, n: Int, rtl: Boolean): Int {
        val count = n.coerceAtLeast(1)
        val i = index.coerceIn(0, count - 1)
        return if (rtl) count - 1 - i else i
    }

    /** (يسار الكبسولة، عرضها) بالبكسل من عرض التراك. */
    fun capsule(trackPx: Int, n: Int, index: Int, rtl: Boolean): Pair<Int, Int> {
        val count = n.coerceAtLeast(1)
        val cell = trackPx / count
        return cell * slot(index, count, rtl) to cell
    }
}
