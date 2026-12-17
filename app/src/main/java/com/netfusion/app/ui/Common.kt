package com.netfusion.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

val Bg = Color(0xFF080D12)
val Panel = Color(0xFF111A22)
val Green = Color(0xFF39E6A3)
val Blue = Color(0xFF48B8FF)
val Amber = Color(0xFFFFB74D)
val Muted = Color(0xFF91A2B1)
val White = Color(0xFFF3F7FA)
val Line = Color(0xFF1E2A34)

val LocalPersian = staticCompositionLocalOf { false }

@Composable
fun tr(en: String, fa: String) = if (LocalPersian.current) fa else en

/** A dash means "not measured". Never substitute a number. */
fun num(v: Double?, decimals: Int = 1) = if (v == null) "N/A" else String.format(Locale.US, "%.${decimals}f", v)

fun bytes(v: Long) = when {
    v >= 1_000_000_000 -> num(v / 1e9, 2) + " GB"
    v >= 1_000_000 -> num(v / 1e6) + " MB"
    else -> num(v / 1e3, 0) + " KB"
}

@Composable
fun Card(modifier: Modifier = Modifier, highlight: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        color = Panel, shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, if (highlight) Green.copy(alpha = .6f) else Line),
        modifier = modifier.fillMaxWidth()
    ) { Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp), content = content) }
}

@Composable
fun Title(text: String) = Text(text, color = White, fontSize = 14.sp, fontWeight = FontWeight.Bold)

@Composable
fun Note(text: String) = Text(text, color = Muted, fontSize = 11.sp, lineHeight = 17.sp)

@Composable
fun Metric(label: String, value: String, unit: String, modifier: Modifier = Modifier, color: Color = White) {
    Card(modifier) {
        Text(label, color = Muted, fontSize = 10.sp)
        Text(value, color = color, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        Text(unit, color = Muted, fontSize = 10.sp)
    }
}

@Composable
fun Info(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = Muted, fontSize = 12.sp)
        Spacer(Modifier.width(12.dp))
        Text(value, color = White, fontSize = 12.sp)
    }
}

/** Points are (time, value). Gaps stay gaps: failed measurements are not interpolated. */
@Composable
fun Chart(points: List<Pair<Long, Double?>>, windowMs: Long, color: Color) {
    val max = points.mapNotNull { it.second }.maxOrNull()
    Text("max ${num(max)}", color = Muted, fontSize = 9.sp)
    Canvas(Modifier.fillMaxWidth().height(80.dp)) {
        drawLine(Line, Offset(0f, size.height), Offset(size.width, size.height), 2f)
        val end = points.lastOrNull()?.first ?: return@Canvas
        val top = (max ?: 1.0).coerceAtLeast(0.001)
        var previous: Offset? = null
        points.forEach { (t, v) ->
            val point = v?.let {
                Offset(
                    size.width * (1f - (end - t).toFloat() / windowMs),
                    (size.height * (1 - it / top)).toFloat()
                )
            }
            val last = previous
            if (point != null) {
                if (last != null) drawLine(color, last, point, 4f) else drawCircle(color, 3f, point)
            }
            previous = point
        }
    }
}
