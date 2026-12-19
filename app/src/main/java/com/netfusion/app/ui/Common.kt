package com.netfusion.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

val Bg = Color(0xFF080D12)
val Panel = Color(0xFF111A22)
val Raised = Color(0xFF17232D)
val Green = Color(0xFF39E6A3)
val Blue = Color(0xFF48B8FF)
val Amber = Color(0xFFFFB74D)
val Red = Color(0xFFFF6B6B)
val Muted = Color(0xFF91A2B1)
val White = Color(0xFFF3F7FA)
val Line = Color(0xFF1E2A34)
val Outline = Color(0xFF2C3B47)

val LocalPersian = staticCompositionLocalOf { false }

@Composable
fun tr(en: String, fa: String) = if (LocalPersian.current) fa else en

/** A dash means "not measured". Never substitute a number. */
fun num(v: Double?, decimals: Int = 1) =
    if (v == null || v.isNaN()) "N/A" else String.format(Locale.US, "%.${decimals}f", v)

fun bytes(v: Long) = when {
    v >= 1_000_000_000 -> num(v / 1e9, 2) + " GB"
    v >= 1_000_000 -> num(v / 1e6) + " MB"
    else -> num(v / 1e3, 0) + " KB"
}

@Composable
fun Card(
    modifier: Modifier = Modifier, highlight: Boolean = false, onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(18.dp)
    Surface(
        color = Panel, shape = shape,
        border = BorderStroke(1.dp, if (highlight) Green.copy(alpha = .55f) else Line),
        modifier = modifier.fillMaxWidth().then(if (onClick != null) Modifier.clip(shape).clickable(onClick = onClick) else Modifier)
    ) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content) }
}

@Composable
fun Title(text: String) = Text(text, color = White, fontSize = 15.sp, fontWeight = FontWeight.Bold)

@Composable
fun Note(text: String) = Text(text, color = Muted, fontSize = 12.sp, lineHeight = 18.sp)

/** Small caption that groups the cards below it. */
@Composable
fun Section(text: String) =
    Text(text.uppercase(Locale.ROOT), color = Muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp,
        modifier = Modifier.padding(top = 6.dp, start = 4.dp))

@Composable
fun Pill(text: String, color: Color) = Surface(
    color = color.copy(alpha = .14f), shape = RoundedCornerShape(50), border = BorderStroke(1.dp, color.copy(alpha = .35f))
) {
    Text(text, color = color, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp))
}

@Composable
fun BrandMark(size: Dp = 40.dp) {
    Box(
        Modifier.size(size).clip(RoundedCornerShape(size * .28f)).background(Brush.linearGradient(listOf(Green, Blue))),
        contentAlignment = Alignment.Center
    ) { Icon(Icons.Default.Bolt, contentDescription = null, tint = Bg, modifier = Modifier.size(size * .62f)) }
}

@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) =
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 48.dp), shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Green, contentColor = Bg, disabledContainerColor = Raised, disabledContentColor = Muted
        )
    ) { Text(text, fontWeight = FontWeight.SemiBold) }

@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) =
    OutlinedButton(
        onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 44.dp), shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, if (enabled) Outline else Line),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = White, disabledContentColor = Muted)
    ) { Text(text) }

@Composable
fun Metric(label: String, value: String, unit: String, modifier: Modifier = Modifier, color: Color = White) {
    Card(modifier) {
        Text(label, color = Muted, fontSize = 10.sp, letterSpacing = .5.sp)
        Text(value, color = color, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
        Text(unit, color = Muted, fontSize = 10.sp)
    }
}

/** A compact tile for use inside a card. */
@Composable
fun Stat(label: String, value: String, modifier: Modifier = Modifier, color: Color = White) {
    Surface(color = Raised, shape = RoundedCornerShape(12.dp), modifier = modifier) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, color = Muted, fontSize = 10.sp, maxLines = 1)
            Text(value, color = color, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

/** Horizontal usage bar. A missing measurement (fraction == null) shows N/A and an empty bar. */
@Composable
fun Gauge(label: String, value: String, fraction: Float?) {
    val f = (fraction ?: 0f).coerceIn(0f, 1f)
    val color = when { f > .9f -> Red; f > .75f -> Amber; else -> Green }
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, color = Muted, fontSize = 12.sp)
            Text(value, color = White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
        Box(Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp)).background(Line)) {
            Box(Modifier.fillMaxWidth(f).fillMaxHeight().clip(RoundedCornerShape(4.dp)).background(color))
        }
    }
}

@Composable
fun Info(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = Muted, fontSize = 13.sp)
        Spacer(Modifier.width(12.dp))
        Text(value, color = White, fontSize = 13.sp)
    }
}

/** Points are (time, value). Gaps stay gaps: failed measurements are not interpolated. */
@Composable
fun Chart(points: List<Pair<Long, Double?>>, windowMs: Long, color: Color) {
    val max = points.mapNotNull { it.second }.maxOrNull()
    val now = points.lastOrNull()?.second
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("max ${num(max)}", color = Muted, fontSize = 10.sp)
        Text("${tr("now", "اکنون")} ${num(now)}", color = color, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
    }
    Canvas(Modifier.fillMaxWidth().height(90.dp)) {
        for (i in 0..2) {
            val y = size.height * i / 2f
            drawLine(Line, Offset(0f, y), Offset(size.width, y), 1f)
        }
        val end = points.lastOrNull()?.first ?: return@Canvas
        val top = (max ?: 1.0).coerceAtLeast(0.001)
        val run = mutableListOf<Offset>()

        fun flush() {
            if (run.size == 1) drawCircle(color, 3.5f, run[0])
            if (run.size >= 2) {
                val area = Path().apply {
                    moveTo(run.first().x, size.height)
                    run.forEach { lineTo(it.x, it.y) }
                    lineTo(run.last().x, size.height)
                    close()
                }
                drawPath(area, Brush.verticalGradient(listOf(color.copy(alpha = .30f), Color.Transparent)))
                val line = Path().apply {
                    moveTo(run[0].x, run[0].y)
                    run.drop(1).forEach { lineTo(it.x, it.y) }
                }
                drawPath(line, color, style = Stroke(width = 4f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            run.clear()
        }

        points.forEach { (t, v) ->
            if (v == null) flush()
            else run.add(Offset(size.width * (1f - (end - t).toFloat() / windowMs), (size.height * (1 - v / top)).toFloat()))
        }
        flush()
    }
}
