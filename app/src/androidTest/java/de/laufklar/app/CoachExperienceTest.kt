package de.laufklar.app

import android.content.Intent
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CoachExperienceTest {
    @get:Rule val compose=createAndroidComposeRule<MainActivity>()
    private fun ready(){compose.waitUntil(10_000){compose.activity.repo().ready.value}}
    private fun command(action:String){compose.runOnUiThread{compose.activity.startService(Intent(compose.activity,RunService::class.java).setAction(action))}}

    @Test fun normalRoundStaysOpenAfterThirtyMinutes(){
        ready()
        val plan=AdaptiveTrainer.plan(Profile(),emptyList())
        val run=Run(started=System.currentTimeMillis()-1800_000,mode=RunMode.TREADMILL,workout=Workout.EASY,
            activeSeconds=1800.0,meters=4000.0,zoneBounds=Profile().bounds,phases=plan.phases(Workout.EASY),openEnded=true)
        compose.activityRule.scenario.onActivity{it.setContent{MaterialTheme{ActiveScreen(ActiveRunSnapshot(run, RunPhase.Recording),Profile()){}}}}
        compose.onNodeWithText("FREIES LAUFEN").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("TRAINING ABGESCHLOSSEN").assertDoesNotExist()
    }

    @Test fun freeTreadmillDialShowsProfileZoneAndDistanceWithoutATrainingTarget() {
        ready()
        val profile = Profile(customBounds = listOf(90, 110, 125, 140, 155, 170))
        val now = System.currentTimeMillis()
        val target = PulseTarget(111, 121, TargetSource.OBSERVED_EASY)
        val plan = WorkoutPlanning(profile, emptyList(), RunMode.TREADMILL, Readiness.READY, now, BeltIntent.FREE)
            .preview(Workout.EASY, null, false).copy(pulseTarget = target,
                learning = LearningSnapshot(runIds = listOf("a", "b", "c"), target = target))
        val run = Run(started = now - 900_000, mode = RunMode.TREADMILL, workout = Workout.EASY,
            activeSeconds = 900.0, meters = 2800.0, zoneBounds = profile.bounds, sessionPlan = plan,
            pulses = listOf(Pulse(now - 2000, 898.0, 137), Pulse(now - 1000, 899.0, 137), Pulse(now, 900.0, 137)))
        compose.activityRule.scenario.onActivity {
            it.setContent { MaterialTheme { ActiveScreen(ActiveRunSnapshot(run, RunPhase.Recording), profile) {} } }
        }
        val pager = compose.onNodeWithTag("treadmill-metrics")
        val compact = pager.fetchSemanticsNode().boundsInRoot.height
        pager.performTouchInput { swipeLeft() }
        compose.onNodeWithText("Puls").assertIsSelected()
        assertTrue(pager.fetchSemanticsNode().boundsInRoot.height > compact)
        compose.onNodeWithText("137").assertIsDisplayed()
        compose.onNodeWithText("Zone 3 · 125–139 bpm").assertIsDisplayed()
        compose.onNodeWithText("Zone 2 · ", substring = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("2,80 geschätzte Kilometer").assertIsDisplayed()
        pager.performTouchInput { swipeLeft() }
        compose.onNodeWithText("Vergleich").assertIsSelected()
        compose.onNodeWithText("296 Punkte").assertIsDisplayed()
        compose.onNodeWithText("Dein erster gewerteter Laufbandlauf").assertIsDisplayed()
        pager.performTouchInput { swipeRight() }
        pager.performTouchInput { swipeRight() }
        compose.onNodeWithText("Übersicht").assertIsSelected()
        assertEquals(compact, pager.fetchSemanticsNode().boundsInRoot.height, 1f)
        compose.onNodeWithText("FREIES LAUFEN").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Du bestimmst Tempo und Dauer.").assertIsDisplayed()
        compose.onNodeWithText("111–121", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Zone 4 · Tempo").assertDoesNotExist()
    }

    @Test fun liveComparisonShowsSameTimeLeadAndLetsMeChooseTheFreeTask() {
        ready()
        val now = System.currentTimeMillis()
        val profile = Profile(customBounds = listOf(90, 110, 125, 140, 155, 170))
        fun trace(start: Long, speed: Double) = Run(started = start, ended = start + 1200_000,
            mode = RunMode.TREADMILL, workout = Workout.EASY, activeSeconds = 1200.0,
            meters = 1200 * speed, zoneBounds = profile.bounds,
            motion = (0..1200).map { Motion(start + it * 1000L, it.toDouble(), it * speed, speed, 0.0) },
            pulses = (0..1200).map { Pulse(start + it * 1000L, it.toDouble(), 135) })
        val history = listOf(trace(now - 86_400_000, 2.4), trace(now - 172_800_000, 3.0),
            trace(now - 259_200_000, 2.6))
        val session = WorkoutPlanning(profile, history, RunMode.TREADMILL, Readiness.READY, now, BeltIntent.FREE)
            .preview(Workout.EASY, null, false)
        val run = trace(now - 1200_000, 2.5).copy(ended = null, sessionPlan = session,
            beltOffer = BeltOffer(MissionId.M02, 400.0))
        compose.activityRule.scenario.onActivity {
            it.setContent { MaterialTheme { ActiveScreen(ActiveRunSnapshot(run, RunPhase.Recording), profile, history) {} } }
        }
        compose.onNodeWithText("Vergleich").performClick()
        compose.onNodeWithText("PLATZ 3 VON 4").assertIsDisplayed()
        compose.onNodeWithText("Noch 17 Punkte bis Platz 2").assertIsDisplayed()
        val oldSpeed = Live.beltSpeed.value
        try {
            compose.runOnUiThread { Live.beltSpeed.value = 9.0 }
            compose.onNodeWithText("Noch ca. 179 m bis Platz 2").assertIsDisplayed()
            compose.onNodeWithText("Noch ca. 938 m bis Platz 1").assertIsDisplayed()
        } finally {
            compose.runOnUiThread { Live.beltSpeed.value = oldSpeed }
        }
        compose.onNodeWithText("120 m voraus", substring = true).assertIsDisplayed()
        compose.onNodeWithText("111 m pro 100 Herzschläge", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Überspringen").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Rhythmus halten").performScrollTo().performClick()
        compose.onNodeWithText("Starten").assertIsDisplayed()
        compose.onNodeWithText("Drei Minuten bei ungefähr 9,0 km/h.", substring = true).assertIsDisplayed()
    }

    @Test fun treadmillControlsAndPulseDialStayAvailableAfterSkippingTheOfferedMission() {
        ready()
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("pm grant de.laufklar.app android.permission.POST_NOTIFICATIONS").close()
        try {
            compose.runOnUiThread {
                compose.activity.startForegroundService(Intent(compose.activity, RunService::class.java)
                    .setAction(RunService.START).putExtra("mode", RunMode.TREADMILL.name)
                    .putExtra(RunService.BELT_INTENT, BeltIntent.FOUNDATION.name))
            }
            compose.waitUntil(10_000) { Live.activeRun.snapshot.run?.missionAttempts?.isNotEmpty() == true }
            compose.onNodeWithTag("treadmill-metrics").performTouchInput { swipeLeft() }
            compose.onNodeWithText("Puls").assertIsSelected()
            compose.onNodeWithText("Kein frischer Puls").assertExists()
            compose.onNodeWithTag("treadmill-metrics").performTouchInput { swipeRight() }
            compose.onNodeWithText("Übersicht").assertIsSelected()
            compose.onNodeWithText("Puls").performClick()
            repeat(3) {
                compose.runOnUiThread { RunService.instance?.pulse(118) }
                SystemClock.sleep(850)
            }
            compose.onNodeWithText("118").assertIsDisplayed()
            assertEquals(0.0, Live.beltGrade.value!!, .001)
            compose.onNodeWithContentDescription("Tempo um 0,1 km/h erhöhen").performScrollTo().performClick()
            compose.onNodeWithText("0 % übernehmen").assertDoesNotExist()
            compose.onNodeWithContentDescription("Steigung um 0,5 Prozentpunkte erhöhen").performScrollTo().performClick()
            compose.waitUntil(10_000) { Live.activeRun.snapshot.run?.motion?.lastOrNull()?.grade == .5 }
            assertEquals(.1, Live.beltSpeed.value, .001)
            compose.onNodeWithText("Frei weiterlaufen").performScrollTo().performClick()
            compose.waitUntil(10_000) { Live.activeRun.snapshot.run?.missionAttempts?.singleOrNull()?.state == MissionState.ABORTED }
            compose.onNodeWithText("Frei weiterlaufen").assertDoesNotExist()
            compose.onNodeWithText("Puls").assertExists()
        } finally {
            if (Live.activeRun.snapshot.run != null) command(RunService.DISCARD)
            compose.waitUntil(10_000) { Live.activeRun.snapshot.run == null && RunService.instance == null }
        }
    }

    @Test fun cooldownKeepsSensorOwnershipAndPersistsWithoutExtendingRun(){
        ready();val repo=compose.activity.repo();val original=repo.profile.value;val originalBpm=Live.bpm.value
        var runId:String?=null
        try{
            runBlocking{repo.setProfile(Profile(audio=false,healthExport=false,restingHr=60))}
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("pm grant de.laufklar.app android.permission.POST_NOTIFICATIONS").close()
            compose.runOnUiThread{compose.activity.startForegroundService(Intent(compose.activity,RunService::class.java).setAction(RunService.START).putExtra("mode",RunMode.TREADMILL.name))}
            compose.waitUntil(10_000){Live.activeRun.snapshot.run!=null}
            runId=Live.activeRun.snapshot.run!!.id
            compose.waitUntil(10_000){Live.activeRun.snapshot.run!!.activeSeconds>=1}
            compose.runOnUiThread{Live.bpm.value=160 to SystemClock.elapsedRealtime()}
            command(RunService.FINISH)
            compose.waitUntil(10_000){Live.activeRun.snapshot.coolingDown!=null}
            val finished=Live.activeRun.snapshot.run!!
            assertNotNull(finished.ended);assertTrue(repo.runs.value.any{it.id==runId})
            command(RunService.FINISH)
            compose.activityRule.scenario.recreate()
            compose.waitUntil(10_000){Live.activeRun.snapshot.coolingDown!=null}
            compose.onNodeWithText("Dein Cooldown.").assertIsDisplayed()
            val until=SystemClock.elapsedRealtime()+65_000
            while(Live.activeRun.snapshot.coolingDown!=null&&SystemClock.elapsedRealtime()<until){
                compose.runOnUiThread{Live.bpm.value=120 to SystemClock.elapsedRealtime();RunService.instance?.pulse(120)}
                SystemClock.sleep(1_000)
            }
            compose.waitUntil(10_000){Live.activeRun.snapshot.run==null}
            val saved=repo.runs.value.single{it.id==runId}
            assertEquals(finished.ended,saved.ended);assertEquals(finished.activeSeconds,saved.activeSeconds,.01)
            assertEquals(CooldownState.COMPLETE,saved.cooldown!!.state);assertEquals(40,saved.cooldown.score)
            assertTrue(saved.pulses.none{it.time>saved.ended!!})
            assertTrue(saved.cooldown.pulses.size>=50)
            assertEquals(saved,Codec.run(Codec.run(saved)))
            assertEquals(40,saved.summary?.cooldownDrop)
            assertNotNull(saved.summary?.id)
            assertEquals(SummarySpeech.AVAILABLE,saved.summary?.speech)
            assertFalse(saved.summary!!.audio.contains("40 Schläge"))
            compose.onNodeWithText("Zusammenfassung anhören").performScrollTo().assertIsDisplayed()
        }finally{
            if(Live.activeRun.snapshot.coolingDown!=null){command(RunService.STOP_COOLDOWN);compose.waitUntil(10_000){Live.activeRun.snapshot.run==null}}
            if(Live.activeRun.snapshot.run!=null){command(RunService.DISCARD);compose.waitUntil(10_000){Live.activeRun.snapshot.run==null}}
            runBlocking{repo.runs.value.find{it.id==runId}?.let{repo.delete(it)};repo.setProfile(original)}
            Live.bpm.value=originalBpm
        }
    }
}
