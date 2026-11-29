package de.laufklar.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.*
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.max

object Live {
    val run=MutableStateFlow<Run?>(null)
    val paused=MutableStateFlow(false)
    val autoPaused=MutableStateFlow(false)
    val cooldownSeconds=MutableStateFlow<Int?>(null)
    val message=MutableStateFlow("Bereit für deinen nächsten Lauf")
    val gps=MutableStateFlow("GPS bereit")
    val bpm=MutableStateFlow<Pair<Int,Long>?>(null)
    val beltSpeed=MutableStateFlow(0.0)
    val beltGrade=MutableStateFlow<Double?>(null)
    val saving=MutableStateFlow(false)
    val reviewing=MutableStateFlow(false)
    val audioStatus=MutableStateFlow("Offline-Stimme wird vorbereitet")
    lateinit var sensor:HeartRateSensor
    lateinit var sensorOwnership:SensorOwnership
    fun initialize(context:android.content.Context){
        sensor=HeartRateSensor(context,sample={bpm.value=it to SystemClock.elapsedRealtime();RunService.instance?.pulse(it)},signalLost={bpm.value=null})
        sensorOwnership=SensorOwnership(connect={sensor.connect(it)},release={sensor.close()})
    }
}
class AudioCoach(context:android.content.Context) {
    private val manager=context.getSystemService(AudioManager::class.java)
    private val attributes=AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus=AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attributes).setOnAudioFocusChangeListener{}.build()
    private var ready=false
    private var initializationFailed = false
    private val handler=Handler(Looper.getMainLooper())
    private val pending=SpeechQueue()
    private var activeId:String?=null
    private var activeCue:SpeechCue?=null
    private var sequence=0L
    private var closed=false
    private var hasFocus=false
    private var tts:TextToSpeech?=null
    private val retry=Runnable{playNext()}
    init{
        tts=TextToSpeech(context){status->
            handler.post{
            if(closed)return@post
            val engine=tts
            if(status==TextToSpeech.SUCCESS&&engine!=null){
                val voice=engine.voices?.firstOrNull{it.locale.language=="de"&&!it.isNetworkConnectionRequired&&!it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)}
                if(voice!=null&&!closed){engine.voice=voice;engine.setAudioAttributes(attributes);engine.setSpeechRate(1.08f);ready=true;Live.audioStatus.value="Deutsche Offline-Stimme bereit";playNext()}
                else { initializationFailed = true; pending.clear(); Live.audioStatus.value="Deutsche Offline-Stimme fehlt. In Android › Sprachausgabe installieren." }
            }else { initializationFailed = true; pending.clear(); Live.audioStatus.value="Sprachausgabe nicht verfügbar" }
            }
        }
        tts?.setOnUtteranceProgressListener(object:UtteranceProgressListener(){
            override fun onStart(id:String?){}
            override fun onDone(id:String?){completed(id, true)}
            @Deprecated("Android callback") override fun onError(id:String?){completed(id)}
            override fun onError(id:String?,errorCode:Int){completed(id)}
            override fun onStop(id:String?,interrupted:Boolean){completed(id)}
        })
    }
    fun speak(text: String) = enqueue(SpeechCue(text))

    fun enqueue(cue: SpeechCue, next: Boolean = false, interrupt: Boolean = false) {
        if (closed || initializationFailed) { cue.onComplete?.invoke(false); return }
        if (interrupt && activeCue?.key != "effort") {
            activeCue?.onComplete?.invoke(false)
            activeId = null
            activeCue = null
            tts?.stop()
        }
        pending.add(cue, next)
        playNext()
    }

    suspend fun speakUntilDone(text: String): Boolean {
        val done = CompletableDeferred<Boolean>()
        enqueue(SpeechCue(text, key = "summary", onComplete = { done.complete(it) }))
        return withTimeoutOrNull(45_000) { done.await() } ?: false
    }
    fun movementStatus(text:String,paused:Boolean){
        if(closed)return
        removeMovementStatus()
        val runId=Live.run.value?.id?:return
        pending.add(SpeechCue(text,key="movement",validUntil=SystemClock.elapsedRealtime()+5_000,relevant={
            Live.run.value?.let{it.id==runId&&it.ended==null}==true&&!Live.reviewing.value&&
                if(paused)Live.paused.value&&Live.autoPaused.value else !Live.paused.value
        }),next=true)
        playNext()
    }
    private fun removeMovementStatus(){
        pending.remove("movement")
        // Only obsolete status speech is cancelled; ordinary coach cues stay queued.
        if(activeCue?.key=="movement"){activeId=null;activeCue=null;tts?.stop()}
    }
    fun clearMovementStatus(){removeMovementStatus();playNext()}
    private fun playNext(){
        if(!ready||closed||activeId!=null)return
        val cue=pending.poll(SystemClock.elapsedRealtime())?:run{releaseFocus();return}
        if(!hasFocus){
            hasFocus=manager.requestAudioFocus(focus)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if(!hasFocus){pending.add(cue,next=true);handler.removeCallbacks(retry);handler.postDelayed(retry,1000);return}
        }
        val text=cue.text.replace(Regex("(\\d{1,2}):(\\d{2})")){"${it.groupValues[1]} Minuten ${it.groupValues[2]} Sekunden pro Kilometer"}
        val id="coach-${++sequence}";activeId=id;activeCue=cue
        if(tts?.speak(text,TextToSpeech.QUEUE_ADD,null,id)!=TextToSpeech.SUCCESS)completed(id)
    }
    private fun completed(id: String?, success: Boolean = false) {
        handler.post {
            if (id != null && id == activeId) {
                val cue = activeCue
                activeId = null
                activeCue = null
                cue?.onComplete?.invoke(success)
                playNext()
            }
        }
    }
    private fun releaseFocus(){if(hasFocus){manager.abandonAudioFocusRequest(focus);hasFocus=false}}
    fun stop(){pending.clear();activeId=null;activeCue?.onComplete?.invoke(false);activeCue=null;handler.removeCallbacks(retry);tts?.stop();releaseFocus()}
    fun close(){closed=true;stop();tts?.shutdown()}
}
class RunService:Service(),LocationListener {
    companion object {
        var instance:RunService?=null;private set
        const val START="start";const val PAUSE="pause";const val RESUME="resume";const val FINISH="finish"
        const val REVIEW="review";const val CANCEL_REVIEW="cancel_review";const val DISCARD="discard"
        const val SKIP_MISSION = "skip_mission"
        const val STOP_SUMMARY = "stop_summary"
        const val CONFIRMED_MINUTES = "confirmed_minutes"
        const val OPEN_PATH = "open_path"
        const val STOP_COOLDOWN="stop_cooldown"
        const val FINISH_METERS="finish_meters"
        const val CHANNEL="running_status"
    }
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private lateinit var audio:AudioCoach
    private lateinit var profile:Profile
    private lateinit var locations:LocationManager
    private var timer:Job?=null
    private var checkpointJob:Job?=null
    private var wake:PowerManager.WakeLock?=null
    private var lastTick=0L
    private var startTick=0L
    private var startWall=0L
    private var pauseWall:Long?=null
    private var reviewEnd:Long?=null
    private var reviewWasPaused=false
    private var reviewWasAutoPaused=false
    private var segment=0
    private var previousPoint:TrackPoint?=null
    private var previousFix:TrackPoint?=null
    private var lastLocationNanos=0L
    private val autoPause=AutoPauseDetector()
    private var lastCheckpoint=0L
    private lateinit var coach: SessionCoach
    private var finalAudio: Job? = null
    private var pauseExplanation: String? = null
    private var profileWatcher: Job? = null
    private var finishing=false
    private var stopCooldown=false
    override fun onBind(intent:Intent?)=null
    override fun onCreate(){super.onCreate();instance=this;locations=getSystemService(LocationManager::class.java);audio=AudioCoach(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL,"Aktive Laufaufzeichnung",NotificationManager.IMPORTANCE_DEFAULT).apply{
            description="Statussymbol während eines aktiven oder pausierten Laufs"
            setSound(null,null);enableVibration(false);setShowBadge(false)
        })
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        when(intent?.action){
            START->start(intent);PAUSE->pause();RESUME->resume();REVIEW->review();CANCEL_REVIEW->cancelReview();DISCARD->finish(discard=true)
            FINISH->finish(correctedMeters=if(intent.hasExtra(FINISH_METERS))intent.getDoubleExtra(FINISH_METERS,Double.NaN)else null)
            STOP_COOLDOWN->stopCooldown=true
            STOP_SUMMARY -> audio.stop()
            SKIP_MISSION -> Live.run.value?.takeIf { it.ended == null && !Live.paused.value }?.let {
                coach.skip(it)?.let { event ->
                    Live.run.value = coach.snapshot(it)
                    announce(event)
                }
            }
        }
        return START_NOT_STICKY
    }
    private fun notification():Notification {
        val open=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val action=if(Live.paused.value)RESUME else PAUSE
        val pause=PendingIntent.getService(this,1,Intent(this,RunService::class.java).setAction(action),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val r=Live.run.value
        val cooldown=Live.cooldownSeconds.value
        return Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_stat_running).setContentTitle(if(cooldown!=null)"Cooldown wird gemessen"else if(r?.ended!=null||Live.reviewing.value)"Lauf abschließen"else if(Live.autoPaused.value)"Lauf automatisch pausiert"else if(Live.paused.value)"Lauf pausiert" else "Laufklar zeichnet auf")
            .setContentText(cooldown?.let{"Noch $it Sekunden · Pulsverbindung bleibt aktiv"}?:r?.let{"${Metrics.km(it.meters)} km · ${Metrics.duration(it.activeSeconds)}"}?:"Lauf wird vorbereitet")
            .setContentIntent(open).setOngoing(true).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_SERVICE).setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(Notification.Action.Builder(null,if(r?.ended!=null)"Cooldown ansehen"else if(Live.reviewing.value)"Lauf prüfen"else if(Live.paused.value)"Fortsetzen" else "Pause",if(Live.reviewing.value||r?.ended!=null)open else pause).build()).build()
    }
    @SuppressLint("WakelockTimeout")
    private fun start(intent:Intent){
        if(Live.run.value!=null)return
        finalAudio?.cancel()
        finalAudio = null
        audio.stop()
        val mode=RunMode.valueOf(intent.getStringExtra("mode")?:RunMode.OUTDOOR.name)
        var type=if(mode==RunMode.OUTDOOR)ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        if(checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)==PackageManager.PERMISSION_GRANTED) type=type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        try{startForeground(71,notification(),type)}catch(e:Exception){Live.message.value="Aufzeichnung konnte nicht starten. Standort-/Bluetooth-Berechtigung prüfen.";stopSelf();return}
        profile=repo().profile.value
        if (profileWatcher == null) profileWatcher = scope.launch {
            repo().profile.collect { if (!it.audio) audio.stop() }
        }
        var workout=Workout.valueOf(intent.getStringExtra("workout")?:Workout.EASY.name)
        val readiness=runCatching { Readiness.valueOf(intent.getStringExtra("readiness")?:"READY") }.getOrDefault(Readiness.READY)
        val plan=AdaptiveTrainer.plan(profile,repo().runs.value,mode,readiness)
        if(workout !in plan.available())workout=Workout.EASY
        startTick=SystemClock.elapsedRealtime();lastTick=startTick;startWall=System.currentTimeMillis();lastCheckpoint=0
        Live.sensor.rememberDevice(profile.sensorAddress,profile.sensorName)
        Live.sensorOwnership.device(profile.sensorAddress);Live.sensorOwnership.recording(true)
        val confirmed = intent.getIntExtra(CONFIRMED_MINUTES, 0).takeIf { it in 21..120 }
        val history = repo().runs.value
        var session = MissionPlanner.create(profile, history, mode, readiness, workout, confirmed,
            intent.getBooleanExtra(OPEN_PATH, false), startWall)
        if (workout == Workout.INTERVALS && !session.intense) {
            workout = Workout.EASY
            session = MissionPlanner.create(profile, history, mode, readiness, workout, null, false, startWall)
        }
        coach = SessionCoach(session, history, profile)
        val phases = buildList {
            add(Phase("Ankommen", session.warmup))
            if (session.intense) {
                session.missions.first().phases(session.extraRepetitions).forEach { phase ->
                    add(Phase(if (phase.fast) "Tempo" else "Locker", phase.seconds, phase.fast))
                }
            }
            add(Phase(if (session.intense) "Auslaufen" else "Deine Runde", 0))
        }
        Live.run.value = Run(
            started = startWall, mode = mode, workout = workout, zoneBounds = profile.bounds,
            estimatedZones = session.source != TargetSource.USER_CALIBRATED_THRESHOLD,
            phases = phases, targetPace = session.tempoPace ?: session.quietPace ?: plan.targetPace,
            coachReason = session.title, readiness = readiness.name, openEnded = true,
            plannedSeconds = session.seconds ?: if (workout == Workout.LONG) plan.longMinutes * 60 else null,
            sessionPlan = session
        )
        pauseWall = null
        pauseExplanation = null
        previousPoint = null
        segment = 0
        reviewEnd = null
        Live.paused.value=false;Live.autoPaused.value=false;Live.cooldownSeconds.value=null;Live.saving.value=false;Live.reviewing.value=false;Live.beltSpeed.value=0.0;Live.beltGrade.value=null;finishing=false;stopCooldown=false;autoPause.reset();previousFix=null;lastLocationNanos=0
        wake=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"laufklar:run").apply{acquire((6*60*60+120)*1000L)}
        if(mode==RunMode.OUTDOOR)startGps()
        startTimer()
    }
    private fun startTimer(){
        timer=scope.launch{
            while(isActive){
                tick()
                if(SystemClock.elapsedRealtime()-lastCheckpoint>=5000){
                    try{Live.run.value?.let{repo().checkpoint(it,reviewEnd?:wall())};lastCheckpoint=SystemClock.elapsedRealtime()}
                    catch(e:CancellationException){throw e}
                    catch(e:Exception){Live.message.value="Speichern fehlgeschlagen. Aufzeichnung pausiert; Speicherplatz prüfen.";pause()}
                    getSystemService(NotificationManager::class.java).notify(71,notification())
                }
                if(SystemClock.elapsedRealtime()-startTick>6*60*60*1000L){finish();break}
                delay(1000)
            }
        }
    }
    private fun wall()=startWall+(SystemClock.elapsedRealtime()-startTick)
    fun timeNow()=wall()
    private fun tick(coaching: Boolean = true){
        val now=SystemClock.elapsedRealtime();val dt=(now-lastTick)/1000.0;lastTick=now
        if(Live.paused.value||finishing||Live.run.value?.ended!=null)return
        val old=Live.run.value?:return
        var r=old.copy(activeSeconds=old.activeSeconds+dt)
        if(r.mode==RunMode.TREADMILL){
            val speed=Live.beltSpeed.value/3.6
            val time = wall()
            val meters = r.meters + dt * speed
            val sample = Motion(time, r.activeSeconds, meters, speed.takeIf { it > 0 }, Live.beltGrade.value)
            r = r.copy(meters = meters, motion = if (time > (r.motion.lastOrNull()?.time ?: 0)) r.motion + sample else r.motion)
        }
        val cue = if (coaching) coach.update(r, wall()) else null
        Live.run.value = coach.snapshot(r)
        cue?.let(::announce)
    }
    private fun announce(event: CoachEvent) {
        Live.message.value = event.text
        if (!repo().profile.value.audio) return
        val run = Live.run.value ?: return
        val state = run.missionAttempts.lastOrNull()
        val urgent = event.kind == CueKind.EFFORT
        val skipping = event.kind == CueKind.SKIP
        val beltCue = event.kind == CueKind.GUIDANCE && run.mode == RunMode.TREADMILL
        val speed = Live.beltSpeed.value
        val grade = Live.beltGrade.value
        val hadPulse = Metrics.freshHr(run.pulses, wall()) != null
        val priority = urgent || skipping || event.kind == CueKind.PHASE || event.kind == CueKind.TASK
        val key = when {
            urgent -> "effort"
            event.kind == CueKind.DISTANCE || event.kind == CueKind.PROGRESS -> "distance"
            event.kind == CueKind.PHASE -> "phase"
            event.kind == CueKind.GUIDANCE -> "guidance"
            skipping -> "skip"
            else -> null
        }
        val lifetime = when {
            event.kind == CueKind.PHASE || state?.let { it.id.intense && !it.state.terminal } == true -> 5_000L
            priority -> 12_000L
            else -> 20_000L
        }
        audio.enqueue(SpeechCue(event.text, key, SystemClock.elapsedRealtime() + lifetime,
            relevant = {
                val live = Live.run.value
                val latest = live?.missionAttempts?.lastOrNull()
                val samePhase = state?.startedAt == latest?.startedAt && state?.phase == latest?.phase && state?.state == latest?.state
                val relevantBeltCue = !beltCue || speed == Live.beltSpeed.value && grade == Live.beltGrade.value &&
                    (live?.let { Metrics.freshHr(it.pulses, wall()) != null } == hadPulse)
                live?.id == run.id && live.ended == null && !Live.paused.value &&
                    repo().profile.value.audio && (urgent || samePhase && relevantBeltCue)
            }), next = priority, interrupt = urgent || skipping)
    }

    private fun activeAtReception(run: Run): Double =
        run.activeSeconds + ((SystemClock.elapsedRealtime() - lastTick) / 1000.0).coerceAtLeast(0.0)

    @SuppressLint("MissingPermission")
    private fun startGps(){
        if(checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED){Live.gps.value="Präziser Standort fehlt";return}
        try{Live.gps.value=if(locations.isProviderEnabled(LocationManager.GPS_PROVIDER))"Warte auf gutes GPS …" else "GPS ausgeschaltet · in Android aktivieren"
            locations.requestLocationUpdates(LocationManager.GPS_PROVIDER,1000,0f,this,Looper.getMainLooper())
        }catch(e:Exception){Live.gps.value="GPS konnte nicht gestartet werden"}
    }
    override fun onLocationChanged(locations:List<Location>){
        // A buffered stop followed by movement must not replay a pause on delivery.
        locations.maxByOrNull{it.elapsedRealtimeNanos}?.let(::onLocationChanged)
    }
    override fun onLocationChanged(location:Location){
        if(finishing||Live.reviewing.value||Live.run.value?.ended!=null)return
        var r=Live.run.value?:return
        if(r.mode!=RunMode.OUTDOOR)return
        if(location.elapsedRealtimeNanos<=lastLocationNanos)return
        val age=(SystemClock.elapsedRealtimeNanos()-location.elapsedRealtimeNanos)/1e9
        if(age !in 0.0..5.0||!location.hasAccuracy()){autoPause.reset();return}
        lastLocationNanos=location.elapsedRealtimeNanos
        val altitude = location.altitude.takeIf { location.hasAltitude() && it.isFinite() }
        val verticalAccuracy = location.verticalAccuracyMeters.toDouble().takeIf { location.hasVerticalAccuracy() && it.isFinite() }
        val fix=TrackPoint(wall(),r.activeSeconds,location.latitude,location.longitude,location.accuracy.toDouble(),segment,altitude,verticalAccuracy)
        if(!Metrics.acceptedGps(previousFix,fix)){autoPause.reset();Live.gps.value="GPS ungenau · Punkt verworfen";return}
        previousFix=fix
        val measuredSpeed=location.speed.toDouble().takeIf{location.hasSpeed()&&location.hasSpeedAccuracy()&&location.speedAccuracyMetersPerSecond in 0f..1f&&location.accuracy<=15f&&it in 0.0..9.0}
        if(profile.autoPause&&(!Live.paused.value||Live.autoPaused.value)){
            when(autoPause.sample(measuredSpeed,location.elapsedRealtimeNanos/1_000_000,Live.autoPaused.value,SystemClock.elapsedRealtime())){
                AutoPauseDetector.Action.PAUSE->pause(automatic=true)
                AutoPauseDetector.Action.RESUME->resume(automatic=true)
                null->Unit
            }
        }
        Live.gps.value="GPS ±${location.accuracy.toInt()} m"
        if(Live.paused.value)return
        r=Live.run.value?:return
        val p=fix.copy(elapsed=activeAtReception(r),segment=segment)
        if(!Metrics.acceptedGps(previousPoint,p))return
        val previous=previousPoint
        var distance=0.0
        var point=p
        if(previous!=null&&previous.segment==segment){
            val dt=(p.time-previous.time)/1000.0
            if(dt>15){segment++;point=p.copy(segment=segment)}
            else{
                val movement=Metrics.distance(previous,p)
                // Ignore tiny stationary jitter without discarding the anchor for slow walking.
                if(movement<max(3.0, minOf(p.accuracy,previous.accuracy)*.25)){Live.gps.value="GPS ±${location.accuracy.toInt()} m";return}
                distance=movement
            }
        }
        previousPoint=point
        val speed=measuredSpeed ?: if(distance>0&&previous!=null) distance/((point.time-previous.time)/1000.0) else null
        val grade = if (distance > 0) Grade.outdoor(r.points, point) else null
        Live.run.value=r.copy(meters=r.meters+distance,points=r.points+point,motion=r.motion+Motion(point.time,point.elapsed,r.meters+distance,speed,grade))
        Live.gps.value="GPS ±${location.accuracy.toInt()} m"
    }
    override fun onProviderDisabled(provider:String){Live.gps.value="GPS ausgeschaltet · Strecke wird nicht ergänzt";segment++;previousPoint=null;previousFix=null;autoPause.reset()}
    override fun onProviderEnabled(provider:String){Live.gps.value="Warte auf GPS …"}
    fun pulse(bpm:Int){
        val r=Live.run.value?:return
        val now=wall()
        val cooldown=r.cooldown
        if(cooldown?.state==CooldownState.MEASURING){
            if(now-cooldown.started in 0..Cooldown.DURATION_MS&&cooldown.pulses.lastOrNull()?.let{now-it.time<800}!=true)
                Live.run.value=r.copy(cooldown=cooldown.copy(pulses=cooldown.pulses+CooldownPulse(now,bpm)))
            return
        }
        if(Live.paused.value||finishing||r.ended!=null)return
        if(r.pulses.lastOrNull()?.let{now-it.time<800}==true)return
        Live.run.value=r.copy(pulses=r.pulses+Pulse(now,activeAtReception(r),bpm))
    }
    fun stopSummaryAudio() {
        if (Live.run.value == null) audio.stop()
    }

    fun recoveryMethod(method: RecoveryMethod) {
        val run = Live.run.value ?: return
        val cooldown = run.cooldown?.takeIf { it.state == CooldownState.MEASURING } ?: return
        Live.run.value = run.copy(cooldown = cooldown.copy(recovery = method))
    }

    fun speed(kmh: Double) {
        if (!kmh.isFinite() || kmh !in 0.0..25.0 || kmh == Live.beltSpeed.value || !canEditBelt()) return
        tick(coaching = false)
        Live.beltSpeed.value = kmh
        coach.beltSettingsChanged(Live.run.value!!, changedGrade = false)
    }

    fun grade(percent: Double) {
        if (!percent.isFinite() || percent !in Grade.MIN_BELT..Grade.MAX_BELT || percent == Live.beltGrade.value || !canEditBelt()) return
        val change = Live.beltGrade.value?.let { kotlin.math.abs(it - percent) >= .25 } ?: true
        tick(coaching = false)
        Live.beltGrade.value = percent
        val run = Live.run.value!!
        coach.beltSettingsChanged(run, changedGrade = change)?.let { event ->
            Live.run.value = coach.snapshot(run)
            announce(event)
        }
    }

    private fun canEditBelt() = !finishing && !Live.reviewing.value &&
        Live.run.value?.let { it.mode == RunMode.TREADMILL && it.ended == null } == true
    private fun pause(automatic:Boolean=false){
        if(Live.run.value==null||finishing||Live.run.value?.ended!=null)return
        if(Live.paused.value){
            if(!automatic){Live.autoPaused.value=false;autoPause.reset();audio.stop();Live.message.value="Pausiert · Zeit und Strecke stehen";getSystemService(NotificationManager::class.java).notify(71,notification())}
            return
        }
        tick();Live.paused.value=true;Live.autoPaused.value=automatic;autoPause.reset();pauseWall=wall();segment++;previousPoint=null
        val recording = Live.run.value!!
        pauseExplanation = coach.pause(recording)?.text
        Live.run.value = coach.snapshot(recording)
        if (!automatic || pauseExplanation != null) audio.stop()
        Live.message.value=if(automatic)"Automatisch pausiert. Bei Bewegung geht es weiter."else "Pausiert · Zeit und Strecke stehen"
        if(automatic&&repo().profile.value.audio)audio.movementStatus("Automatisch pausiert.",paused=true)
        val snapshot=Live.run.value!!;val time=wall()
        checkpointJob?.cancel();checkpointJob=scope.launch{runCatching{repo().checkpoint(snapshot,time)}}
        getSystemService(NotificationManager::class.java).notify(71,notification())
    }
    private fun resume(automatic:Boolean=false){
        if(Live.run.value==null||!Live.paused.value||finishing||Live.reviewing.value||Live.run.value?.ended!=null)return
        Live.reviewing.value=false;reviewEnd=null;Live.sensorOwnership.recording(true)
        val r=Live.run.value!!;val now=wall()
        pauseWall?.takeIf{it<now}?.let{Live.run.value=r.copy(pauses=r.pauses+PauseSpan(it,now))}
        pauseWall=null;lastTick=SystemClock.elapsedRealtime();Live.paused.value=false;Live.autoPaused.value=false;autoPause.reset()
        Live.message.value=if(automatic)"Lauf automatisch fortgesetzt. Locker anlaufen."else "Weiter geht’s. Locker anlaufen."
        coach.resume(Live.run.value!!)
        val explanation = pauseExplanation
        pauseExplanation = null
        if (automatic && repo().profile.value.audio) {
            audio.movementStatus("Lauf fortgesetzt." + if (explanation == null) "" else " $explanation", paused = false)
        } else {
            audio.clearMovementStatus()
            if (explanation != null) {
                Live.message.value = explanation
                if (repo().profile.value.audio) audio.speak(explanation)
            }
        }
        if(r.mode==RunMode.OUTDOOR)startGps()
        getSystemService(NotificationManager::class.java).notify(71,notification())
    }
    private fun review(){
        if(Live.run.value==null||finishing||Live.reviewing.value||Live.run.value?.ended!=null)return
        reviewWasPaused=Live.paused.value;reviewWasAutoPaused=Live.autoPaused.value;pause();reviewEnd=wall();Live.reviewing.value=true
        getSystemService(NotificationManager::class.java).notify(71,notification())
    }
    private fun cancelReview(){
        if(!Live.reviewing.value||finishing)return
        Live.reviewing.value=false;reviewEnd=null
        if(!reviewWasPaused)resume()else {Live.autoPaused.value=reviewWasAutoPaused;autoPause.reset();if(reviewWasAutoPaused)Live.message.value="Automatisch pausiert. Bei Bewegung geht es weiter.";getSystemService(NotificationManager::class.java).notify(71,notification())}
    }
    private fun finish(correctedMeters:Double?=null,discard:Boolean=false){
        if(finishing||Live.run.value==null)return
        if(correctedMeters!=null&&(Live.run.value!!.mode!=RunMode.TREADMILL||!correctedMeters.isFinite()||correctedMeters !in 10.0..200000.0)){
            Live.message.value="Bitte eine Laufbanddistanz zwischen 0,01 und 200 km eingeben.";return
        }
        tick();finishing=true;Live.saving.value=true;timer?.cancel();locations.removeUpdates(this);audio.stop();autoPause.reset()
        val old=if(Live.run.value!!.ended==null)coach.finish(Live.run.value!!)else Live.run.value!!;val end=(old.ended?:reviewEnd?:wall()).coerceAtLeast(old.started+1)
        val rest=repo().profile.value.restingHr
        val currentBpm=Live.bpm.value?.takeIf{SystemClock.elapsedRealtime()-it.second in 0..5_000}?.first
        val cooldown=old.cooldown?:if(!discard&&old.ended==null&&currentBpm!=null&&(rest==null||currentBpm>rest))Cooldown(wall(),currentBpm,rest)else null
        val run=old.copy(ended=end,correctedMeters=correctedMeters?:old.correctedMeters,cooldown=cooldown,
            exportStatus=if(old.ended==null&&repo().profile.value.healthExport)"Ausstehend: Automatische Übergabe nach dem Cooldown"else old.exportStatus,
            pauses=if(old.ended!=null)old.pauses else old.pauses+listOfNotNull(pauseWall?.takeIf{it<end}?.let{PauseSpan(it,end)}))
        Live.run.value=run;Live.paused.value=true;Live.autoPaused.value=false;Live.reviewing.value=false;stopCooldown=false
        if(discard||cooldown?.state!=CooldownState.MEASURING)Live.sensorOwnership.recording(false)
        scope.launch{
            try{
                timer?.join();checkpointJob?.cancelAndJoin()
                if(discard){repo().discardCheckpoint(run.id);repo().delete(run)}else{
                    // Persist the completed run immediately; recovery samples never extend its time or distance.
                    repo().save(run,true)
                    if(cooldown?.state==CooldownState.MEASURING){
                        Live.saving.value=false
                        Live.message.value="Lauf gespeichert. Dein Puls wird noch 60 Sekunden für den Cooldown gemessen."
                        if(repo().profile.value.audio)audio.speak("Lauf gespeichert. Ich messe deinen Cooldown für sechzig Sekunden weiter.")
                        var lastSaved=wall()
                        while(!stopCooldown&&wall()-cooldown.started<Cooldown.DURATION_MS){
                            val remaining=((Cooldown.DURATION_MS-(wall()-cooldown.started)+999)/1000).toInt().coerceIn(0,60)
                            if(Live.cooldownSeconds.value!=remaining){Live.cooldownSeconds.value=remaining;getSystemService(NotificationManager::class.java).notify(71,notification())}
                            if(wall()-lastSaved>=5_000){repo().save(Live.run.value!!);lastSaved=wall()}
                            delay(250)
                        }
                        val latest=Live.run.value!!
                        val complete=wall()-cooldown.started>=Cooldown.DURATION_MS
                        Live.run.value=latest.copy(cooldown=latest.cooldown!!.copy(
                            ended=if(complete)cooldown.started+Cooldown.DURATION_MS else wall(),
                            state=if(complete)CooldownState.COMPLETE else CooldownState.INTERRUPTED),revision=latest.revision+1)
                    }
                    Live.cooldownSeconds.value=null;Live.saving.value=true;Live.sensorOwnership.recording(false)
                    val saved = Live.run.value!!
                    val history = repo().runs.value
                    val summary = withContext(Dispatchers.Default) { SummaryBuilder.build(saved, history) }
                    val wantsAudio = repo().profile.value.audio
                    val completed = saved.copy(summary = summary.copy(
                        speech = if (wantsAudio) SummarySpeech.ATTEMPTED else SummarySpeech.AVAILABLE))
                    repo().save(completed, true)
                    if (repo().profile.value.healthExport) {
                        if (wantsAudio) {
                            repo().scope.launch { HealthExporter(applicationContext).export(completed) }
                        } else {
                            // Keep the established save/export transition when no speech is pending.
                            HealthExporter(applicationContext).export(completed)
                        }
                    }
                    Live.run.value = null
                    Live.paused.value = false
                    Live.autoPaused.value = false
                    Live.reviewing.value = false
                    Live.beltSpeed.value = 0.0
                    Live.beltGrade.value = null
                    Live.saving.value = false
                    Live.message.value = "Lauf gespeichert"
                    if (wantsAudio) {
                        val repository = repo()
                        audio.stop()
                        finalAudio = scope.launch {
                            val played = audio.speakUntilDone(summary.audio)
                            if (played) runCatching { repository.markSummaryPlayed(completed.id, summary.id) }
                            ensureActive()
                            audio.stop()
                            if (Live.run.value == null) {
                                stopForeground(STOP_FOREGROUND_REMOVE)
                                stopSelf()
                            }
                        }
                        return@launch
                    }
                }
                Live.run.value=null;Live.paused.value=false;Live.autoPaused.value=false;Live.reviewing.value=false;Live.cooldownSeconds.value=null;Live.beltSpeed.value=0.0
                Live.beltGrade.value = null
                Live.message.value=if(discard)"Lauf nicht gespeichert"else "Lauf gespeichert"
                stopForeground(STOP_FOREGROUND_REMOVE);stopSelf()
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                val latest=Live.run.value
                if(latest?.cooldown?.state==CooldownState.MEASURING)Live.run.value=latest.copy(
                    cooldown=latest.cooldown.copy(state=CooldownState.INTERRUPTED,ended=wall()),revision=latest.revision+1)
                finishing=false;Live.cooldownSeconds.value=null;Live.sensorOwnership.recording(false)
                Live.message.value="Abschließen fehlgeschlagen. Die Aufzeichnung bleibt geöffnet; bitte erneut speichern."
                getSystemService(NotificationManager::class.java).notify(71,notification())
            }
            finally{Live.saving.value=false}
        }
    }
    override fun onDestroy(){Live.sensorOwnership.recording(false);timer?.cancel();checkpointJob?.cancel();scope.cancel();locations.removeUpdates(this);audio.close();Live.cooldownSeconds.value=null;if(wake?.isHeld==true)wake?.release();instance=null;super.onDestroy()}
}
