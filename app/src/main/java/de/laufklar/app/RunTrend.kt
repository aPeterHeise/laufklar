package de.laufklar.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

internal data class TrendPoint(val start: Long, val mode: RunMode, val meters: Double, val seconds: Double, val efficiency: Int?)

internal fun runTrend(runs: List<Run>): List<TrendPoint> = runs
    .filter { it.ended != null && !it.recovered && it.activeSeconds.isFinite() &&
        it.activeSeconds > 0 && it.distance.isFinite() && it.distance > 0 }
    .sortedBy { it.started }.takeLast(12)
    .map { TrendPoint(it.started, it.mode, it.distance, it.activeSeconds, it.metersPerHundredBeats()) }

@Composable
internal fun RunTrend(runs: List<Run>) {
    val points = remember(runs) { runTrend(runs) }
    CardBlock {
        Eyebrow("Lauf für Lauf", Lime)
        if (points.isEmpty()) {
            Text("Nach deinem ersten Lauf mit Distanz siehst du hier Strecke, aktive Zeit und Pulseffizienz.", color = Muted)
            return@CardBlock
        }
        var index by remember(points) { mutableIntStateOf(points.lastIndex) }
        val current = points[index]
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            RunMode.entries.filter { mode -> points.any { it.mode == mode } }.forEach { mode ->
                val selected = current.mode == mode
                val color = if (selected) Cream else Muted
                Row(Modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Canvas(Modifier.size(10.dp)) { runMarker(mode, center, color, 4.dp.toPx()) }
                    Text(mode.label, color = color, fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            IconButton({ index-- }, enabled = index > 0) { Icon(Icons.Outlined.ChevronLeft, "Vorheriger Lauf") }
            Text(dateText(current.start), fontWeight = FontWeight.SemiBold)
            IconButton({ index++ }, enabled = index < points.lastIndex) { Icon(Icons.Outlined.ChevronRight, "Nächster Lauf") }
        }
        val blue = Color(0xFF92C9F0)
        val rows = remember(points) {
            listOf(Lime to points.map { it.meters }, blue to points.map { it.seconds },
                Peach to points.map { it.efficiency?.toDouble() })
        }
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.widthIn(min = 88.dp).fillMaxHeight()) {
                TrendValue("Distanz", Metrics.km(current.meters) + " km", Lime)
                TrendValue("Aktive Zeit", Metrics.duration(current.seconds), blue)
                TrendValue("Effizienz", current.efficiency?.let { "$it m" } ?: "—", Peach)
            }
            Canvas(Modifier.weight(1f).fillMaxHeight().testTag("run-trend").pointerInput(points) {
                detectTapGestures { tap ->
                    val inset = 6.dp.toPx()
                    val ratio = ((tap.x - inset) / (size.width - 2 * inset).coerceAtLeast(1f)).coerceIn(0f, 1f)
                    index = (ratio * points.lastIndex).roundToInt()
                }
            }) {
                val inset = 6.dp.toPx()
                fun x(i: Int) = if (points.size == 1) size.width / 2 else
                    inset + i * (size.width - 2 * inset) / points.lastIndex
                val lane = size.height / rows.size
                drawLine(Cream.copy(alpha = .4f), Offset(x(index), 0f), Offset(x(index), size.height), 1.dp.toPx())
                rows.forEachIndexed { row, (color, values) ->
                    val mid = (row + .5f) * lane
                    drawLine(Muted.copy(alpha = .16f), Offset(0f, mid), Offset(size.width, mid), 1.dp.toPx())
                    val known = values.filterNotNull()
                    val max = known.maxOrNull() ?: return@forEachIndexed
                    val min = known.min()
                    // Use separate scales, with a minimum span to avoid amplifying tiny changes.
                    val span = maxOf(max - min, max * .10, 1.0)
                    fun position(i: Int, value: Double) =
                        Offset(x(i), mid - ((value - (max + min) / 2) / span * lane * .68).toFloat())
                    var previous: Offset? = null
                    values.forEachIndexed { i, value ->
                        val point = value?.let { position(i, it) }
                        if (point != null) {
                            previous?.let { drawLine(color, it, point, 1.75.dp.toPx(), StrokeCap.Round) }
                            runMarker(points[i].mode, point, color, 3.dp.toPx())
                        }
                        previous = point
                    }
                    values[index]?.let {
                        val point = position(index, it)
                        runMarker(current.mode, point, Panel, 6.dp.toPx())
                        runMarker(current.mode, point, color, 4.5.dp.toPx())
                    }
                }
            }
        }
        if (points.size > 1) {
            val format = DateTimeFormatter.ofPattern("dd.MM.")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(localDate(points.first().start).format(format), color = Muted, fontSize = 12.sp)
                Text("${current.mode.label} · ${index + 1} von ${points.size}", color = Muted, fontSize = 12.sp)
                Text(localDate(points.last().start).format(format), color = Muted, fontSize = 12.sp)
            }
        }
        Text("Effizienz in Metern pro 100 Herzschläge. Je weiter du damit kommst, desto höher der Wert. Jede Kurve hat eine eigene Skala.",
            color = Muted, fontSize = 12.sp, lineHeight = 17.sp)
        if (current.efficiency == null) Text("Dafür brauchen wir mindestens eine Minute mit 80 % Pulsabdeckung.",
            color = Peach, fontSize = 12.sp)
    }
}

private fun DrawScope.runMarker(mode: RunMode, point: Offset, color: Color, radius: Float) {
    when (mode) {
        RunMode.OUTDOOR -> drawCircle(color, radius, point)
        RunMode.TREADMILL -> drawRect(color, point - Offset(radius, radius), Size(2 * radius, 2 * radius))
    }
}

@Composable
private fun ColumnScope.TrendValue(label: String, value: String, color: Color) {
    Column(Modifier.weight(1f).heightIn(min = 68.dp), verticalArrangement = Arrangement.Center) {
        Text(label, color = Muted, fontSize = 12.sp)
        Text(value, color = color, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
    }
}
