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
        compose.onNodeWithText("Puls").performClick()
        compose.onNodeWithText("137").assertIsDisplayed()
        compose.onNodeWithText("bpm · Zone 3").assertIsDisplayed()
        compose.onNodeWithText("Zone 2 · 110–124 bpm").assertIsDisplayed()
        compose.onNodeWithContentDescription("2,80 geschätzte Kilometer").assertIsDisplayed()
        compose.onNodeWithText("FREIES LAUFEN").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Du bestimmst Tempo und Dauer.").assertIsDisplayed()
        compose.onNodeWithText("111–121", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Zone 4 · Tempo").assertDoesNotExist()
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
            compose.onNodeWithText("Zone 2 · ", substring = true).assertExists()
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
            assertTrue(saved.summary!!.audio.contains("40 Schläge"))
            compose.onNodeWithText("Zusammenfassung anhören").performScrollTo().assertIsDisplayed()
        }finally{
            if(Live.activeRun.snapshot.coolingDown!=null){command(RunService.STOP_COOLDOWN);compose.waitUntil(10_000){Live.activeRun.snapshot.run==null}}
            if(Live.activeRun.snapshot.run!=null){command(RunService.DISCARD);compose.waitUntil(10_000){Live.activeRun.snapshot.run==null}}
            runBlocking{repo.runs.value.find{it.id==runId}?.let{repo.delete(it)};repo.setProfile(original)}
            Live.bpm.value=originalBpm
        }
    }
}
