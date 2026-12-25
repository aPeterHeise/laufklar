package de.laufklar.app

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test

class OutdoorDisplayTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private fun sample(start: Long, meters: Double, seconds: Int, bpm: Int?) = Run(
        started = start, ended = start + seconds * 1000L, mode = RunMode.OUTDOOR, workout = Workout.EASY,
        meters = meters, activeSeconds = seconds.toDouble(), zoneBounds = Profile().bounds,
        pulses = if (bpm == null) emptyList() else (0..seconds).map { Pulse(start + it * 1000L, it.toDouble(), bpm) }
    )

    @Test fun oneChartNavigatesBetweenOutdoorAndTreadmillRuns() {
        val now = System.currentTimeMillis()
        val runs = (0..7).map { i ->
            sample(now - (8 - i) * 172800000L, listOf(3000, 3200, 4050, 3600, 3800, 4700, 4250, 5000)[i].toDouble(),
                listOf(1200, 1300, 1480, 1280, 1390, 1710, 1580, 1800)[i],
                listOf(125, 134, 139, null, 132, 138, 126, 125)[i]).copy(
                mode = if (i == 1 || i == 4) RunMode.TREADMILL else RunMode.OUTDOOR)
        } + sample(now, 2100.0, 900, 140).copy(mode = RunMode.TREADMILL)
        compose.activityRule.scenario.onActivity {
            it.setContent {
                MaterialTheme(colorScheme = darkColorScheme(primary = Lime, surface = Ink, onSurface = Cream)) {
                    Surface { ProgressScreen(runs, Profile()) }
                }
            }
        }
        compose.onNodeWithText("Laufband · 9 von 9").assertIsDisplayed()
        compose.onNodeWithText("2,10 km").assertIsDisplayed()
        compose.onNodeWithText("15:00").assertIsDisplayed()
        compose.onNodeWithText("100 m").assertIsDisplayed()
        compose.onNodeWithContentDescription("Vorheriger Lauf").performClick()
        compose.onNodeWithText("Draußen · 8 von 9").assertIsDisplayed()
        compose.onNodeWithText("5,00 km").assertIsDisplayed()
        compose.onNodeWithText("133 m").assertIsDisplayed()
        compose.onNodeWithTag("run-trend").performTouchInput { click(Offset(1f, center.y)) }
        compose.onNodeWithText("3,00 km").assertIsDisplayed()
        compose.onNodeWithText("20:00").assertIsDisplayed()
        compose.onNodeWithText("120 m").assertIsDisplayed()
        compose.onNodeWithContentDescription("Nächster Lauf").performClick()
        compose.onNodeWithText("3,20 km").assertIsDisplayed()
        compose.onNodeWithText("Laufband · 2 von 9").assertIsDisplayed()
        compose.onNodeWithText("Laufband").assertHasNoClickAction()
        compose.onNodeWithText("Draußen").assertHasNoClickAction()
    }

    @Test fun outdoorCadenceAppearsBelowPulse() {
        val now = System.currentTimeMillis()
        val run = sample(now - 900000, 2700.0, 900, 143).copy(ended = null,
            motion = (880..900).map { Motion(now + (it - 900) * 1000L, it.toDouble(), it * 3.0, 3.0) })
        val before = Live.cadence.value
        try {
            compose.activityRule.scenario.onActivity {
                Live.cadence.value = 172
                it.setContent {
                    MaterialTheme(colorScheme = darkColorScheme(primary = Lime, surface = Ink, onSurface = Cream)) {
                        Surface { ActiveScreen(ActiveRunSnapshot(run, RunPhase.Recording), Profile()) {} }
                    }
                }
            }
            compose.onNodeWithText("5:33").assertIsDisplayed()
            compose.onNodeWithText("min/km · 20 s").assertIsDisplayed()
            compose.onNodeWithText("Schritte/min").assertIsDisplayed()
            val pulse = compose.onNodeWithText("143").fetchSemanticsNode().boundsInRoot
            val cadence = compose.onNodeWithText("172").fetchSemanticsNode().boundsInRoot
            check(cadence.top > pulse.bottom && cadence.left == pulse.left)
        } finally {
            Live.cadence.value = before
        }
    }
}
