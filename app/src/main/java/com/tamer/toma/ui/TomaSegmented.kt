package com.tamer.toma.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * السلايدر الفخم المشترك: تراك غامق وكبسولة بيضا بتتزحلق بسبرينج لمكان الاختيار.
 * مستخدم في الشاشة الرئيسية (وضع التحكم) وفي الإعدادات (اللغة، الصوت، يرد على النداء).
 *
 * الكبسولة في نطاق LTR صريح: ٠ = الحافة الشمال، وعرض الخانة = الحافة اليمين.
 * والصف بتاع النصوص في RTL، فالعنصر الأول بيظهر على اليمين — عشان كده
 * مكان الكبسولة = (آخر عنصر − الاختيار) × عرض الخانة. ده اللي كان بيكسر الشريط قبل كده:
 * الـBox كان بيحط الأبناء عند بداية RTL (اليمين) وبعدين الكود كان بيزوّد نص العرض فوقهم.
 */
@Composable
fun TomaSegmented(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    fontFamily: FontFamily? = null,
    track: Color = TomaDesign.Glass,
    capsule: Color = Color.White,
    labelOn: Color = Color.Black,
    labelOff: Color = TomaDesign.Soft,
) {
    val n = options.size.coerceAtLeast(1)
    val index = selected.coerceIn(0, n - 1)
    // العنصر الأول (٠) على اليمين في RTL وعلى الشمال في LTR.
    // الكبسولة بتتحسب بإحداثيات LTR (٠ = شمال)، فالخانة = (آخر − الاختيار) في RTL، والاختيار في LTR.
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val slot = SegMath.slot(index, n, rtl).toFloat()
    val slide by animateFloatAsState(
        targetValue = slot,
        animationSpec = spring(
            dampingRatio = 0.82f,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "segmented"
    )
    // العرض والموضع بيتقاسوا من عرض التراك بالبكسل: مفيش ضرب نسبة متحركة في عرض،
    // ومفيش اعتماد على maxWidth — فالكبسولة صح من أول رسم حتى قبل أي أنيميشن.
    var trackPx by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current

    Box(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(50))
            .background(track)
            .padding(6.dp)
            .onSizeChanged { trackPx = it.width }
    ) {
        val (leftPx, cell) = SegMath.capsule(trackPx, n, index, rtl)
        if (cell > 0) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Box(
                    Modifier
                        .offset { IntOffset((leftPx + (cell * (slide - slot))).roundToInt(), 0) }
                        .width(with(density) { cell.toDp() })
                        .height(46.dp)
                        .clip(RoundedCornerShape(50))
                        .background(capsule)
                )
            }
        }
        Row(Modifier.fillMaxWidth()) {
            options.forEachIndexed { i, label ->
                SegmentItem(
                    label = label,
                    active = i == index,
                    fontFamily = fontFamily,
                    labelOn = labelOn,
                    labelOff = labelOff,
                    modifier = Modifier.weight(1f)
                ) { onSelect(i) }
            }
        }
    }
}

@Composable
private fun SegmentItem(
    label: String,
    active: Boolean,
    fontFamily: FontFamily?,
    labelOn: Color,
    labelOff: Color,
    modifier: Modifier,
    onTap: () -> Unit,
) {
    val color by animateColorAsState(
        targetValue = if (active) labelOn else labelOff,
        animationSpec = spring(dampingRatio = 1f, stiffness = Spring.StiffnessMediumLow),
        label = "segmentText"
    )
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier
            .height(46.dp)
            .clip(RoundedCornerShape(50))
            .clickable(interactionSource = interaction, indication = null, onClick = onTap),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = color,
            fontSize = 15.sp,
            fontFamily = fontFamily
        )
    }
}
