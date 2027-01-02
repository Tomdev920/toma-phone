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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tamer.toma.data.TomaLog
import kotlin.math.roundToInt

/**
 * السلايدر الفخم المشترك: تراك غامق وكبسولة بيضا بتتزحلق بسبرينج لمكان الاختيار.
 *
 * مفيش أي حساب اتجاه هنا خالص: كل خانة بتقول مكانها وعرضها المقاسين فعليًا
 * (positionInRoot ناقص أصل التراك)، والكبسولة بتتحط على المستطيل المقاس للخانة المختارة.
 * فالنتيجة صح على أول فريم ومن غير أنيميشن، وصح بعد أي تغيير لغة بيغيّر عرض النصوص،
 * ومستحيل تتقلب لأن مفيش (n-1-i) ولا ضرب في maxWidth ولا اعتماد على LayoutDirection.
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
    val slotRects = remember { mutableStateMapOf<Int, Rect>() }
    var trackOrigin = remember { Offset.Zero }
    val density = LocalDensity.current

    val rect = slotRects[index] ?: Rect.Zero
    val left by animateFloatAsState(rect.left, spring(0.85f, Spring.StiffnessMediumLow), label = "segLeft")
    val top by animateFloatAsState(rect.top, spring(0.85f, Spring.StiffnessMediumLow), label = "segTop")
    val width by animateFloatAsState(rect.width, spring(0.85f, Spring.StiffnessMediumLow), label = "segW")
    val height by animateFloatAsState(rect.height, spring(0.85f, Spring.StiffnessMediumLow), label = "segH")

    Box(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(50))
            .background(track)
            .padding(6.dp)
            .onGloballyPositioned { trackOrigin = it.positionInRoot() }
    ) {
        if (rect.width > 0f) {
            Box(
                Modifier
                    .offset { IntOffset(left.roundToInt(), top.roundToInt()) }
                    .width(with(density) { width.toDp() })
                    .height(with(density) { height.toDp() })
                    .clip(RoundedCornerShape(50))
                    .background(capsule)
            )
        }
        Row(Modifier.fillMaxWidth()) {
            options.forEachIndexed { i, label ->
                SegmentItem(
                    label = label,
                    active = i == index,
                    fontFamily = fontFamily,
                    labelOn = labelOn,
                    labelOff = labelOff,
                    modifier = Modifier
                        .weight(1f)
                        .onGloballyPositioned { coords ->
                            val o = coords.positionInRoot()
                            val r = Rect(
                                (o.x - trackOrigin.x),
                                (o.y - trackOrigin.y),
                                (o.x - trackOrigin.x) + coords.size.width,
                                (o.y - trackOrigin.y) + coords.size.height
                            )
                            if (slotRects[i] != r) {
                                slotRects[i] = r
                                if (i == index) {
                                    TomaLog.line(
                                        "SEG", "rect",
                                        "n=$n | sel=$index | l=${r.left.roundToInt()} " +
                                            "| w=${r.width.roundToInt()} | h=${r.height.roundToInt()}"
                                    )
                                }
                            }
                        }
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
        Text(label, color = color, fontSize = 15.sp, fontFamily = fontFamily)
    }
}
