package de.laufklar.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
fun TreadmillControls(speed: Double, grade: Double?, enabled: Boolean, onSpeed: (Double) -> Unit, onGrade: (Double) -> Unit) {
    CardBlock {
        BeltControl("Tempo", "km/h", speed, 0.0..25.0, enabled, 64, onSpeed)
        HorizontalDivider(color = Muted.copy(alpha = .2f))
        BeltControl("Steigung", "%", grade, Grade.MIN_BELT..Grade.MAX_BELT, enabled, 54, onGrade)
    }
}

@Composable
private fun BeltControl(label: String, unit: String, value: Double?, range: ClosedFloatingPointRange<Double>,
                        enabled: Boolean, stepSize: Int, onChange: (Double) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    fun step(by: Double) = (((value ?: 0.0) + by).coerceIn(range) * 10).roundToInt() / 10.0
    Eyebrow(label)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        OutlinedIconButton(
            onClick = { onChange(step(-.5)) }, enabled = enabled && (value == null || value > range.start),
            modifier = Modifier.size(stepSize.dp)
        ) { Icon(Icons.Outlined.Remove, "$label minus 0,5 $unit", Modifier.size(28.dp)) }
        TextButton(onClick = { input = value?.let(::beltNumber).orEmpty(); editing = true }, enabled = enabled,
            modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
            Text(value?.let { "${beltNumber(it)} $unit" } ?: "Eingeben", fontSize = if (value == null) 17.sp else 26.sp)
        }
        OutlinedIconButton(
            onClick = { onChange(step(.5)) }, enabled = enabled && (value == null || value < range.endInclusive),
            modifier = Modifier.size(stepSize.dp)
        ) { Icon(Icons.Outlined.Add, "$label plus 0,5 $unit", Modifier.size(28.dp)) }
    }
    if (value == null) TextButton(onClick = { onChange(0.0) }, enabled = enabled) { Text("0 % übernehmen") }
    if (editing) {
        val entered = input.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it in range }
        AlertDialog(onDismissRequest = { editing = false }, title = { Text("$label am Laufband") },
            text = { Field("$unit (${range.start.toInt()} bis ${range.endInclusive.toInt()})", input, { input = it }) },
            confirmButton = {
                TextButton(onClick = { entered?.let(onChange); editing = false }, enabled = entered != null && enabled) {
                    Text("Übernehmen")
                }
            }, dismissButton = { TextButton(onClick = { editing = false }) { Text("Abbrechen") } })
    }
}

private fun beltNumber(value: Double) = "%.1f".format(Locale.GERMANY, value)

@Composable
fun PulseDial(hr: Int?, target: PulseTarget, bounds: List<Int>) {
    val minimum = minOf(bounds.first() - 10, target.low - 8)
    val maximum = maxOf(bounds.last() + 5, target.high + 8)
    fun angle(bpm: Int) = 180f + 180f * (bpm.coerceIn(minimum, maximum) - minimum) / (maximum - minimum)

    CardBlock {
        Box(Modifier.fillMaxWidth().aspectRatio(1.85f), contentAlignment = Alignment.BottomCenter) {
            Canvas(Modifier.fillMaxSize()) {
                val stroke = 11.dp.toPx()
                val radius = minOf(size.width * .43f, size.height * .83f)
                val center = Offset(size.width / 2, size.height - stroke / 2)
                val topLeft = center - Offset(radius, radius)
                val diameter = Size(radius * 2, radius * 2)
                drawArc(Muted.copy(alpha = .22f), 180f, 180f, false, topLeft, diameter, style = Stroke(stroke))
                drawArc(Peach, angle(bounds[3]), angle(bounds[4]) - angle(bounds[3]), false,
                    topLeft, diameter, style = Stroke(stroke))
                drawArc(Lime, angle(target.low), angle(target.high + 1) - angle(target.low), false,
                    topLeft, diameter, style = Stroke(stroke))
                if (hr != null) {
                    val radians = Math.toRadians(angle(hr).toDouble())
                    val direction = Offset(cos(radians).toFloat(), sin(radians).toFloat())
                    drawLine(Cream, center + direction * (radius * .68f), center + direction * (radius + stroke / 2),
                        strokeWidth = 4.dp.toPx(), cap = StrokeCap.Round)
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(hr?.toString() ?: "—", fontSize = 47.sp, lineHeight = 52.sp, fontWeight = FontWeight.SemiBold)
                Text(if (hr == null) "Kein frischer Puls" else "bpm · ${pulseZoneLabel(hr, bounds)}", fontSize = 12.sp, color = Muted)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
            Text("${target.low}–${target.high} · locker", color = Lime, fontSize = 13.sp)
            Text("Zone 4 · Tempo", color = Peach, fontSize = 13.sp)
        }
        Text(target.source.label, fontSize = 12.sp, color = Muted, modifier = Modifier.align(Alignment.CenterHorizontally))
    }
}

fun pulseZoneLabel(hr: Int, bounds: List<Int>): String = when (val zone = Metrics.zone(hr, bounds)) {
    0 -> "Unter Zone 1"
    else -> "Zone $zone"
}
