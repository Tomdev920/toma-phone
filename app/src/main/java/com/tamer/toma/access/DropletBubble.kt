package com.tamer.toma.access

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.unit.dp
import kotlin.math.*

// كل حالة: سرعة التموّج، قوته، حركة الأعمدة، النبض، عمق اللون
enum class BubbleState(val wobble: Float, val wobbleAmp: Float,
                       val bars: Float, val pulse: Float,
                       val deep: Float) {
    IDLE(.7f, .5f, .22f, .25f, 0f),
    LISTENING(1.6f, 1f, 1f, 1f, .1f),
    THINKING(4.2f, 1.5f, .55f, .35f, .55f),
    SPEAKING(2.2f, 1.1f, .85f, .85f, .15f),
    EXECUTING(2.8f, .9f, .5f, .4f, .3f),
    DONE(1f, .6f, .5f, .5f, 0f),
    ERROR(.25f, .25f, .06f, .05f, .2f)
}

@Composable
fun DropletBubble(state: BubbleState, voiceAmp: Float,
                  flipped: Boolean, // true لما تلزق في الحافة الشمال
                  modifier: Modifier = Modifier) {
    var time by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(state) {
        var last = withFrameNanos { it }
        while (true) withFrameNanos { now ->
            time += (now - last) / 1e9f * state.wobble
            last = now
        }
    }
    Canvas(modifier.size(width = 84.dp, height = 64.dp)) {
        val flip = if (flipped) -1f else 1f
        // النبض: القطرة بتتمدد عرضيًا وتنكمش طوليًا زي الجيلي
        val squash = voiceAmp * state.pulse * .055f *
            sin(time * 6f) + voiceAmp * state.pulse * .02f
        val rx = size.width * .42f * (1f + squash)
        val ry = size.height * .46f * (1f - squash * .7f)
        val c = center
        val tailA = -.85f // زاوية الطرف: فوق على اليمين

        // ٧٢ نقطة حوالين الجسم، بتتموّج بموجتين + نتوء الطرف
        val pts = (0 until 72).map { i ->
            val th = i / 72f * 2f * PI.toFloat()
            val mod = 1f + state.wobbleAmp * .045f *
                sin(3f * th + time) + state.wobbleAmp * .03f *
                sin(2f * th - time * .7f + 1.3f)
            var x = cos(th) * rx * mod
            var y = sin(th) * ry * mod
            val d = atan2(sin(th - tailA), cos(th - tailA))
            val bump = exp(-d * d / (2f * .24f * .24f)) * rx * .34f
            x += cos(tailA) * bump
            y += sin(tailA) * bump
            Offset(c.x + x * flip, c.y + y)
        }
        // توصيل النقط بمنحنيات ناعمة (نقط المنتصف)
        val path = Path().apply {
            val m0 = (pts.last() + pts.first()) / 2f
            moveTo(m0.x, m0.y)
            for (i in pts.indices) {
                val p = pts[i]
                val next = pts[(i + 1) % pts.size]
                val m = (p + next) / 2f
                quadraticBezierTo(p.x, p.y, m.x, m.y)
            }
            close()
        }
        // جسم القطرة: تدرّج برتقالي لامع
        drawPath(path, Brush.linearGradient(
            listOf(Color(0xFFFFC078), Color(0xFFFF8A3D),
                   Color(0xFFF96D0D), Color(0xFFE85D0C)),
            start = Offset(c.x - rx, c.y - ry),
            end = Offset(c.x + rx, c.y + ry)))
        if (state.deep > 0f) // التفكير بيغمّق اللون
            drawPath(path, Color(0xFFA03C00)
                .copy(alpha = state.deep * .18f))
        clipPath(path) {
            // لمعة السائل فوق على الشمال
            drawCircle(Brush.radialGradient(
                listOf(Color.White.copy(alpha = .55f),
                       Color.Transparent),
                Offset(c.x - rx * .38f, c.y - ry * .48f),
                rx * .75f), rx * .75f,
                Offset(c.x - rx * .38f, c.y - ry * .48f))
            // الأعمدة البيضاء الخمسة
            val bw = rx * .085f
            val gap = rx * .1f
            for (i in 0..4) {
                val lvl = .18f + state.bars * (.25f + .75f *
                    abs(sin(time * 2.2f + i * 1.1f) *
                        sin(time * .9f + i))) * (.35f + voiceAmp)
                val h = (lvl * ry * 1.15f).coerceAtMost(ry * 1.3f)
                val bx = c.x + (i - 2) * (bw + gap) * flip - bw / 2f
                drawRoundRect(Color.White,
                    topLeft = Offset(bx, c.y - h / 2f),
                    size = Size(bw, h),
                    cornerRadius = CornerRadius(bw / 2f))
            }
        }
        // حافة فاتحة حوالين الجسم
        drawPath(path, Color(0xFFFFDCBE).copy(alpha = .6f),
            style = androidx.compose.ui.graphics.drawscope
                .Stroke(1.5f))
    }
}