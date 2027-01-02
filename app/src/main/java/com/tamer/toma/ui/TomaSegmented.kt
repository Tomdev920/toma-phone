package com.tamer.toma.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * السلايدر الفخم المشترك: تراك غامق وكبسولة بيضا بتتزحلق بسبرينج لمكان الاختيار.
 *
 * مفيش CompositionLocalProvider هنا خالص. التراك RTL زي الصف بتاع النصوص،
 * فالـBox بيحط الكبسولة عند بداية RTL (اليمين). عشان كده الكبسولة بتتحرك **بالسالب**
 * بـabsoluteOffset: العنصر ٠ عند اليمين، وكل عنصر بعده بيدفع الكبسولة خانة لليسار.
 * (ده كان سبب العيب: الأساس كان اليمين والكود كان بيزوّد offset موجب فوقه.)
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
    tag: String = "seg",
) {
    val n = options.size.coerceAtLeast(1)
    val index = selected.coerceIn(0, n - 1)
    val slide by animateFloatAsState(
        targetValue = index.toFloat(),
        animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow),
        label = "segmented"
    )

    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(50))
            .background(track)
            .padding(6.dp)
    ) {
        val slotWidth = maxWidth / n
        Box(
            Modifier
                .absoluteOffset(x = -(slotWidth * slide))
                .width(slotWidth)
                .height(46.dp)
                .clip(RoundedCornerShape(50))
                .background(capsule)
                .testTag("$tag-capsule")
        )
        Row(Modifier.fillMaxWidth()) {
            options.forEachIndexed { i, label ->
                SegmentItem(
                    label = label,
                    active = i == index,
                    fontFamily = fontFamily,
                    labelOn = labelOn,
                    labelOff = labelOff,
                    modifier = Modifier.weight(1f),
                    tag = "$tag-label-$i"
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
    tag: String,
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
            .clickable(interactionSource = interaction, indication = null, onClick = onTap)
            .testTag(tag),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = color, fontSize = 15.sp, fontFamily = fontFamily)
    }
}
