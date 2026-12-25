package de.laufklar.app

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.launch
import kotlin.math.ceil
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
fun TreadmillControls(speed: Double, grade: Double?, enabled: Boolean, onSpeed: (Double) -> Unit,
                      onSpeedStep: (Int) -> Unit, onGrade: (Double) -> Unit) {
    CardBlock {
        BeltControl("Tempo", "km/h", speed, 0.0..25.0, enabled, onSpeedStep, onSpeed)
        HorizontalDivider(color = Muted.copy(alpha = .2f))
        BeltControl("Steigung", "%", grade, Grade.MIN_BELT..Grade.MAX_BELT, enabled, null, onGrade)
    }
}

@Composable
private fun BeltControl(label: String, unit: String, value: Double?, range: ClosedFloatingPointRange<Double>,
                        enabled: Boolean, speedStep: ((Int) -> Unit)?, onChange: (Double) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    fun step(by: Double) = ((value ?: 0.0) + by).coerceIn(range)
    Eyebrow(label)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        val editable = enabled && !editing
        if (speedStep != null) SpeedStep(-1, editable && (value ?: 0.0) > range.start, { speedStep(-1) })
        else OutlinedIconButton(onClick = { onChange(step(-.5)) }, enabled = editable && (value ?: 0.0) > range.start,
            modifier = Modifier.size(54.dp)) { Icon(Icons.Outlined.Remove, "Steigung um 0,5 Prozentpunkte senken") }
        TextButton(onClick = { input = value?.let(::beltNumber).orEmpty(); editing = true }, enabled = enabled,
            modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
            Text(value?.let { "${if (unit == "%" && it == 0.0) "0" else beltNumber(it)} $unit" } ?: "Eingeben",
                fontSize = 21.sp)
        }
        if (speedStep != null) SpeedStep(1, editable && (value ?: 0.0) < range.endInclusive, { speedStep(1) })
        else OutlinedIconButton(onClick = { onChange(step(.5)) }, enabled = editable && (value ?: 0.0) < range.endInclusive,
            modifier = Modifier.size(54.dp)) { Icon(Icons.Outlined.Add, "Steigung um 0,5 Prozentpunkte erhöhen") }
    }
    if (editing) {
        val entered = input.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it in range }
        AlertDialog(onDismissRequest = { editing = false }, title = { Text("$label am Laufband") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Field("$unit (${range.start.toInt()} bis ${range.endInclusive.toInt()})", input, { input = it })
                    if (input.isNotBlank() && entered == null) Text("Gib eine Zahl innerhalb des angezeigten Bereichs ein.", color = Peach)
                }
            },
            confirmButton = {
                TextButton(onClick = { entered?.let(onChange); editing = false }, enabled = entered != null && enabled) {
                    Text("Übernehmen")
                }
            }, dismissButton = { TextButton(onClick = { editing = false }) { Text("Abbrechen") } })
    }
}

@Composable
private fun SpeedStep(direction: Int, enabled: Boolean, change: () -> Unit) {
    val latest by rememberUpdatedState(change)
    val shape = RoundedCornerShape(14.dp)
    val label = if (direction > 0) "Tempo um 0,1 km/h erhöhen" else "Tempo um 0,1 km/h senken"
    Box(Modifier.size(72.dp, 76.dp).background(Ink, shape).border(1.dp, Muted.copy(alpha = .5f), shape)
        .semantics {
            role = Role.Button
            contentDescription = label
            if (enabled) onClick { latest(); true } else disabled()
        }
        .onKeyEvent { event ->
            if (enabled && event.type == KeyEventType.KeyUp &&
                (event.key == Key.Enter || event.key == Key.Spacebar || event.key == Key.DirectionCenter)) {
                latest()
                true
            } else false
        }
        .focusable(enabled)
        .pointerInput(enabled) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                awaitFirstDown().consume()
                var finished = false
                var wait = 450L
                var repeated = false
                while (!finished) {
                    withTimeoutOrNull(wait) {
                        val up = waitForUpOrCancellation()
                        if (up != null) {
                            up.consume()
                            if (!repeated) latest()
                        }
                        finished = true
                    }
                    if (!finished) {
                        latest()
                        repeated = true
                        wait = 160L
                    }
                }
            }
        }, contentAlignment = Alignment.Center) {
        Icon(if (direction > 0) Icons.Outlined.Add else Icons.Outlined.Remove, null, Modifier.size(32.dp),
            tint = if (enabled) Cream else Muted.copy(alpha = .45f))
    }
}

private fun beltNumber(value: Double) = "%.1f".format(Locale.GERMANY, value)

fun Run.workoutLabel(): String = when {
    mode != RunMode.TREADMILL || workout != Workout.EASY -> workout.label
    else -> sessionPlan?.beltIntent?.label ?: "Laufbandlauf"
}

@Composable
fun TreadmillMetrics(run: Run, hr: Int?, speed: Double, history: List<Run>) {
    key(run.id) {
        val tabs = listOf("Übersicht", "Puls", "Vergleich")
        val pager = rememberPagerState(pageCount = { tabs.size })
        val scope = rememberCoroutineScope()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            tabs.forEachIndexed { index, label ->
                FilterChip(pager.currentPage == index, onClick = { scope.launch { pager.animateScrollToPage(index) } },
                    label = { Text(label) })
            }
        }
        HorizontalPager(pager, Modifier.fillMaxWidth().animateContentSize().testTag("treadmill-metrics"), verticalAlignment = Alignment.Top) { page ->
            val semantics = if (pager.currentPage == page) Modifier else Modifier.clearAndSetSemantics { hideFromAccessibility() }
            // Keep neighbours swipeable without reserving the tallest page's height.
            Column(Modifier.fillMaxWidth().then(semantics).layout { measurable, constraints ->
                val content = measurable.measure(constraints)
                layout(content.width, if (pager.currentPage == page) content.height else 0) {
                    content.placeRelative(0, 0)
                }
            }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (page == 0) {
                    Text("${Metrics.km(run.meters)} km", fontSize = 56.sp, fontWeight = FontWeight.SemiBold)
                    Text("Geschätzte Strecke", color = Muted)
                    Row(Modifier.fillMaxWidth()) {
                        Stat(beltNumber(speed), "Tempo · km/h")
                        Stat(Metrics.duration(run.activeSeconds), "aktive Zeit")
                        Stat(hr?.toString() ?: "—", "Puls · bpm", Peach)
                    }
                } else if (page == 1) {
                    PulseDial(hr, run.zoneBounds, run.meters)
                } else {
                    PersonalBenchmark(run, history, speed)
                }
            }
        }
    }
}

@Composable
internal fun PersonalBenchmark(run: Run, history: List<Run>, speedKmh: Double = 0.0) {
    val field = remember(run.id, history) { BeltBenchmark(run, history) }
    val result = field.compare(run, speedKmh)
    val lead = if (run.ended == null) field.leadMeters(run) else null
    val beats = remember(run.id, run.activeSeconds, run.distance, run.pulses.size) { run.metersPerHundredBeats() }
    val priorBeats = remember(field) { field.last?.metersPerHundredBeats() }
    var details by remember { mutableStateOf(false) }
    CardBlock {
        Eyebrow(when {
            result.points == null -> "Wertung ab 10 Minuten und 1 km"
            result.rank == null -> "Persönlicher Vergleich"
            else -> "Platz ${result.rank} von ${result.total}"
        }, Lime)
        if (result.points == null) {
            Text("${Metrics.km(run.distance)} km · ${Metrics.duration(run.activeSeconds)} aktiv", fontSize = 21.sp)
            if (run.ended == null) LinearProgressIndicator(
                progress = { minOf(run.activeSeconds / 600, run.distance / 1000).toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(), color = Lime, trackColor = Ink)
        } else {
            Text("${result.points} Punkte", fontSize = 32.sp, fontWeight = FontWeight.SemiBold)
            if (result.goals.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    result.goals.forEachIndexed { index, goal ->
                        val gap = goal.points - result.points
                        val remaining = goal.meters?.let { "ca. $it m" } ?: if (gap == 1) "1 Punkt" else "$gap Punkte"
                        Text("Noch $remaining bis Platz ${goal.rank}",
                            color = if (index == 0) Lime else Cream,
                            fontSize = if (index == 0) 20.sp else 16.sp,
                            fontWeight = FontWeight.SemiBold)
                        if (index == 0) LinearProgressIndicator(
                            progress = { result.points.toFloat() / goal.points },
                            modifier = Modifier.fillMaxWidth(), color = Lime, trackColor = Ink)
                    }
                    val pace = if (result.goals.first().meters != null) "Bei ${beltNumber(speedKmh)} km/h · " else ""
                    Text("${pace}Bestmarke ${result.bestPoints} Punkte", color = Muted, fontSize = 14.sp)
                }
            } else if (result.bestPoints == null) Text("Dein erster gewerteter Laufbandlauf")
            else {
                val gap = result.points - result.bestPoints
                LinearProgressIndicator(progress = { (result.points.toFloat() / result.bestPoints).coerceAtMost(1f) },
                    modifier = Modifier.fillMaxWidth(), color = Lime, trackColor = Ink)
                Text(when {
                    gap > 0 -> "Neue Bestmarke · +$gap Punkte"
                    gap == 0 -> "Bestmarke erreicht"
                    else -> "Noch ${-gap} Punkte bis zur Bestmarke (${result.bestPoints})"
                }, color = Muted, fontSize = 14.sp)
            }
        }
        if (lead != null) {
            Text(when {
                lead > 0 -> "$lead m voraus"
                lead < 0 -> "${-lead} m zurück"
                else -> "Gleichauf"
            } + " nach ${Metrics.duration(run.activeSeconds)} · ${Metrics.km(run.distance)} km", fontWeight = FontWeight.SemiBold)
        }
        field.last?.let { last ->
            val delta = if (result.points != null && result.previousPoints != null)
                result.points - result.previousPoints else null
            val change = when {
                delta == null -> ""
                delta == 0 -> " · Gleichstand"
                delta > 0 -> " · heute +$delta"
                else -> " · heute −${-delta}"
            }
            Text("Zuletzt · ${Metrics.km(last.distance)} km" +
                (result.previousPoints?.let { " · $it Punkte" } ?: "") + change, color = Muted, fontSize = 14.sp)
        }
        if (beats != null) Text("$beats m pro 100 Herzschläge" +
            (priorBeats?.let { " · zuletzt $it m" } ?: ""), color = Lime, fontSize = 14.sp)
        else Text("Für Meter pro 100 Herzschläge fehlen noch Pulswerte.", color = Muted, fontSize = 13.sp)
        TextButton(onClick = { details = !details }) {
            Text(if (details) "Erklärung schließen" else "Wie zählen die Punkte?")
        }
        if (details) Text("Bei 10 km/h zählt jeder Kilometer 100 Punkte. Das Durchschnittstempo verändert sie um höchstens 20 %. " +
            "Jeder Lauf ab 10 aktiven Minuten und 1 km zählt. Bei Gleichstand teilst du dir den Platz. " +
            "Die Restmeter gelten bei gleichbleibendem Bandtempo. Puls und Steigung ändern den Rang nicht. " +
            "Die Meter pro 100 Herzschläge schätzen wir aus dem zeitgewichteten Puls bei mindestens 80 % Messabdeckung. Vergleiche möglichst ähnliche Steigungen.",
            color = Muted, fontSize = 13.sp)
    }
}

@Composable
fun TreadmillTaskCard(run: Run, paused: Boolean, onSkip: () -> Unit, onStart: (BeltOffer) -> Unit) {
    val session = run.sessionPlan
    val attempt = run.missionAttempts.lastOrNull()
    val active = attempt?.takeIf { it.state == MissionState.ACTIVE }
    val warmup = session != null && !run.beltWarmupDismissed && run.activeSeconds < session.warmup
    val waiting = attempt?.let { it.state == MissionState.PLANNED || it.state == MissionState.OFFERED } == true
    val offer = run.beltOffer
    val skipLabel = when {
        warmup && session.beltIntent == BeltIntent.FREE -> "Ankommen ausblenden"
        offer != null && session?.beltIntent == BeltIntent.FREE -> "Überspringen"
        else -> "Frei weiterlaufen"
    }
    var showOffer by androidx.compose.runtime.saveable.rememberSaveable(run.id) { mutableStateOf(false) }
    LaunchedEffect(offer == null) { if (offer == null) showOffer = false }

    CardBlock {
        when {
            warmup -> {
                TimeRemaining("Ankommen", session.warmup - run.activeSeconds, session.warmup)
                Text(if (session.beltIntent == BeltIntent.FREE) "Nach dem Aufwärmen kannst du eine kurze Aufgabe wählen." else "Beginne in deinem eigenen Rhythmus.")
            }
            active != null -> {
                Text(active.id.beltPurpose(), color = Muted, fontSize = 13.sp)
                val elapsed = run.activeSeconds - (active.startedAt ?: run.activeSeconds)
                val phases = active.id.phases(session?.extraRepetitions ?: 0)
                val phase = phases.getOrNull(active.phase)
                val meters = when (active.id) { MissionId.M01 -> 1000; MissionId.M05 -> 600; else -> null }
                when {
                    phase != null -> {
                        val before = phases.take(active.phase).sumOf { it.seconds }
                        TimeRemaining(if (phase.fast) "Zügig" else "Locker", before + phase.seconds - elapsed, phase.seconds)
                        Text("${active.id.title} · Abschnitt ${active.phase + 1} von ${phases.size}")
                        Text("Gesamt noch ${Metrics.duration((phases.sumOf { it.seconds } - elapsed).coerceAtLeast(0.0))}", color = Muted)
                        if (phase.fast) BeltSpeed.text(session?.tempoPace?.toDouble()?.times(Grade.loadFactor(run.motion.lastOrNull()?.grade ?: 0.0)))
                            ?.let { Text("Ziel etwa $it") }
                    }
                    meters != null -> {
                        val remaining = (meters - (run.meters - (active.startedMeters ?: run.meters))).coerceAtLeast(0.0)
                        Eyebrow("${active.id.title} · noch ${ceil(remaining).toInt()} m", Lime)
                        RemainingBar(remaining, meters)
                    }
                    else -> {
                        val duration = active.id.fixedSeconds(run)
                        TimeRemaining(active.id.title, duration - elapsed, duration)
                    }
                }
                when {
                    active.id == MissionId.M03 -> session?.pulseTarget?.let { Text("Pulsziel für diese Aufgabe · bis ${it.high} bpm") }
                    !active.id.intense -> BeltSpeed.text(active.pace)?.let { Text("Ziel etwa $it") }
                }
            }
            waiting -> {
                Eyebrow("Aufgabe vorgesehen", Lime)
                Text(attempt.id.title)
                Text(attempt.id.beltPurpose())
                Text("Wir warten auf einen gleichmäßigen Abschnitt mit verwertbaren Messwerten.", color = Muted)
            }
            else -> {
                val cooldown = (session?.intense == true || run.workout == Workout.BASELINE) &&
                    attempt?.startedAt != null && attempt.state != MissionState.ABORTED
                Eyebrow(when {
                    offer != null -> "Freiwillig · 3 Minuten"
                    cooldown -> "Locker auslaufen"
                    else -> "Freies Laufen"
                }, Lime)
                if (offer == null) {
                    if (session?.beltIntent == BeltIntent.FREE && run.meters == 0.0)
                        Text("Trag dein Bandtempo ein, damit Aufgaben und Vergleiche möglich sind.")
                    else Text("Du bestimmst Tempo und Dauer.")
                }
                if (attempt?.state?.terminal == true && attempt.result.isNotBlank()) {
                    Text(attempt.result, color = Muted)
                }
            }
        }
        if (!paused && (warmup || waiting || active != null || offer != null)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (offer != null) Button(onClick = { showOffer = true }, contentPadding = PaddingValues(horizontal = 12.dp)) {
                    Text(if (session?.beltIntent == BeltIntent.FREE) offer.mission.title else "Noch eine Aufgabe")
                }
                TextButton(onClick = onSkip) { Text(skipLabel) }
            }
        }
    }
    if (showOffer && offer != null && !paused) AlertDialog(
        onDismissRequest = { showOffer = false },
        title = { Text(offer.mission.title) },
        text = {
            val goal = if (offer.mission == MissionId.M03) "Drei Minuten mit einem Pulsziel von bis zu ${session?.pulseTarget?.high} bpm."
                else "Drei Minuten bei ungefähr ${BeltSpeed.text(offer.pace)}."
            Text("${offer.mission.beltPurpose()} $goal")
        },
        confirmButton = { Button(onClick = { showOffer = false; onStart(offer) }) { Text("Starten") } },
        dismissButton = { TextButton(onClick = { showOffer = false; onSkip() }) { Text(skipLabel) } }
    )
}

@Composable
private fun TimeRemaining(title: String, remaining: Double, total: Int) {
    Eyebrow("$title · noch ${Metrics.duration(ceil(remaining.coerceAtLeast(0.0)))}", Lime)
    RemainingBar(remaining, total)
}

@Composable
private fun RemainingBar(remaining: Double, total: Int) {
    LinearProgressIndicator(progress = { (remaining / total).toFloat().coerceIn(0f, 1f) },
        modifier = Modifier.fillMaxWidth(), color = Lime, trackColor = Ink)
}

@Composable
private fun PulseDial(hr: Int?, bounds: List<Int>, meters: Double) {
    val minimum = bounds.first() - 10
    val maximum = bounds.last() + 5
    val zone = hr?.let { Metrics.zone(it, bounds) }
    val colors = listOf(Color.White, Color.White, Color(0xFF66DE92), Color(0xFFFFDB61),
        Color(0xFFFFA74D), Color(0xFFFF5659))
    val range = when (zone) {
        null -> "Warte auf ein aktuelles Signal"
        0 -> "Unter Zone 1 · unter ${bounds.first()} bpm"
        5 -> "Zone 5 · ab ${bounds[4]} bpm"
        else -> "Zone $zone · ${bounds[zone - 1]}–${bounds[zone] - 1} bpm"
    }
    val distance = Metrics.km(meters)
    fun angle(bpm: Int) = 180f + 180f * (bpm.coerceIn(minimum, maximum) - minimum) / (maximum - minimum)

    CardBlock {
        Box(Modifier.fillMaxWidth().aspectRatio(1.85f), contentAlignment = Alignment.BottomCenter) {
            Canvas(Modifier.fillMaxSize()) {
                val stroke = 11.dp.toPx()
                val radius = minOf(size.width * .43f, size.height * .83f)
                val center = Offset(size.width / 2, size.height - stroke / 2)
                val topLeft = center - Offset(radius, radius)
                val diameter = Size(radius * 2, radius * 2)
                for (band in 1..5) {
                    val start = angle(if (band == 1) minimum else bounds[band - 1])
                    val end = angle(if (band == 5) maximum else bounds[band])
                    drawArc(colors[band], start + .6f, (end - start - 1.2f).coerceAtLeast(.5f),
                        false, topLeft, diameter, style = Stroke(stroke))
                }
                if (hr != null) {
                    val radians = Math.toRadians(angle(hr).toDouble())
                    val direction = Offset(cos(radians).toFloat(), sin(radians).toFloat())
                    val inner = center + direction * (radius - stroke * 1.5f)
                    val outer = center + direction * (radius + stroke * .75f)
                    drawLine(Ink, inner, outer, 8.dp.toPx(), StrokeCap.Round)
                    drawLine(Color.White, inner, outer, 4.dp.toPx(), StrokeCap.Round)
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(hr?.toString() ?: "—", fontSize = 47.sp, lineHeight = 52.sp, fontWeight = FontWeight.SemiBold)
                Text(if (hr == null) "Kein frischer Puls" else "bpm", fontSize = 12.sp, color = Muted)
            }
        }
        Text("$distance km", fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.align(Alignment.CenterHorizontally)
                .background(Ink, RoundedCornerShape(8.dp)).padding(horizontal = 16.dp, vertical = 4.dp)
                .clearAndSetSemantics { contentDescription = "$distance geschätzte Kilometer" })
        Text(range, color = zone?.let { colors[it] } ?: Muted, fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold, modifier = Modifier.align(Alignment.CenterHorizontally))
        if (zone != null) Text(zonePurpose(zone), color = Muted, fontSize = 13.sp,
            modifier = Modifier.align(Alignment.CenterHorizontally))
    }
}

fun pulseZoneLabel(hr: Int, bounds: List<Int>): String = when (val zone = Metrics.zone(hr, bounds)) {
    0 -> "Unter Zone 1"
    else -> "Zone $zone"
}

@Composable
fun BeltSummaryCards(summary: RunSummary, history: List<Run>) {
    fun signed(value: Int) = if (value >= 0) "+$value" else "−${-value}"
    val previous = summary.lastRound
    CardBlock {
        Eyebrow(if (previous?.mode == RunMode.TREADMILL) "Letzter Laufbandlauf" else "Letzter gespeicherter Lauf", Lime)
        if (previous == null) Text("Dein erster Laufbandlauf ist gespeichert.")
        else {
            Text(dateText(previous.date))
            val distance = signed((summary.distance - previous.distance).roundToInt())
            val difference = (summary.activeSeconds - previous.active).roundToInt()
            val duration = (if (difference < 0) "−" else "+") + Metrics.duration(kotlin.math.abs(difference).toDouble())
            Text("Strecke · ${Metrics.km(previous.distance)} → ${Metrics.km(summary.distance)} km · $distance m")
            Text("Aktive Zeit · ${Metrics.duration(previous.active)} → ${Metrics.duration(summary.activeSeconds)} · $duration")
        }
    }
    CardBlock {
        Eyebrow("Pulseffizienz", Lime)
        val match = summary.beltComparison
        if (match == null) {
            Text("Vergleich noch offen", fontWeight = FontWeight.SemiBold)
            Text(summary.beltReason?.label ?: summary.comparisonReason, color = Muted)
        } else {
            val pulse = when {
                kotlin.math.abs(match.delta) <= 3 -> "Ähnlicher Puls"
                match.delta < 0 -> "Heute ${-match.delta} bpm niedriger"
                else -> "Heute ${match.delta} bpm höher"
            }
            val title = when (match.kind) {
                BeltMatch.EXACT -> "Index ${match.index} · $pulse"
                BeltMatch.SHORT -> "Beobachtung bei gleichem Bandtempo"
                BeltMatch.SIMILAR -> "Beobachtung bei ähnlichem Bandtempo"
            }
            Text(title, fontWeight = FontWeight.SemiBold)
            Text("${match.previousHr.roundToInt()} → ${match.currentHr.roundToInt()} bpm · Vergleich vom ${dateText(match.date)}")
            Text("${match.minutes} Minuten pro Lauf" + if (match.index != null) " · Vergleichslauf = 100" else "", color = Muted)
            if (match.explanation != BeltComparisonReason.NONE) Text(match.explanation.label, color = Muted)
            if (history.none { it.id == match.referenceId }) Text("Gespeicherter Vergleich. Der Referenzlauf fehlt im Verlauf.", color = Muted)
            var showPairs by remember { mutableStateOf(match.pairs.size == 1) }
            if (match.pairs.size > 1) {
                val speeds = match.pairs.map { it.current.speedTenths }.sorted()
                val grades = match.pairs.mapNotNull { it.current.section.stableGrade }.sorted()
                Text("${BeltSpeed.display(speeds.first())}–${BeltSpeed.display(speeds.last())} km/h · ${grades.first()}–${grades.last()} %")
                TextButton(onClick = { showPairs = !showPairs }) { Text(if (showPairs) "Abschnitte ausblenden" else "Abschnitte zeigen") }
            }
            if (showPairs) match.pairs.forEach { pair ->
                fun details(window: BeltWindow): String {
                    val section = window.section
                    val grade = section.stableGrade?.let { "${beltNumber(it)} % ${window.origin?.label.orEmpty()}" } ?: "Steigung unbekannt"
                    return "${Metrics.duration(section.from)}–${Metrics.duration(section.until)} · ${BeltSpeed.display(window.speedTenths)} km/h · $grade · ${section.hr?.roundToInt()} bpm · ${(section.coverage * 100).roundToInt()} % Pulsabdeckung"
                }
                Text("Heute · ${details(pair.current)}", color = Muted, fontSize = 12.sp)
                Text("Vergleichslauf · ${details(pair.previous)}", color = Muted, fontSize = 12.sp)
            }
        }
        summary.beltTrend?.let { trend ->
            Text("Pulsverlauf bei gleicher Bandbelastung", fontWeight = FontWeight.SemiBold)
            Text("${BeltSpeed.display(trend.speedTenths)} km/h · ${beltNumber(trend.grade)} % Steigung", color = Muted)
            trend.points.forEach { Text("${dateText(it.date)} · ${it.bpm.roundToInt()} bpm", fontSize = 13.sp) }
        }
    }
}
