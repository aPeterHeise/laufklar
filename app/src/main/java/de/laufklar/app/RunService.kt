package de.laufklar.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.*
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.max

object Live {
    internal val activeRun = ActiveRunTransitions()
    val message=MutableStateFlow("Bereit für deinen nächsten Lauf")
    val startError=MutableStateFlow<String?>(null)
    val cadence = MutableStateFlow<Int?>(null)
    val gps=MutableStateFlow("GPS bereit")
    val bpm=MutableStateFlow<Pair<Int,Long>?>(null)
    val beltSpeed=MutableStateFlow(0.0)
    val beltGrade=MutableStateFlow<Double?>(null)
    val audioStatus=MutableStateFlow("Offline-Stimme wird vorbereitet")
    lateinit var sensor:HeartRateSensor
    lateinit var sensorOwnership:SensorOwnership
    fun initialize(context:android.content.Context){
        sensor=HeartRateSensor(context,sample={bpm.value=it to SystemClock.elapsedRealtime();RunService.instance?.pulse(it)},signalLost={bpm.value=null})
        sensorOwnership=SensorOwnership(connect={sensor.connect(it)},release={sensor.close()})
    }
}
class AudioCoach private constructor(
    context: android.content.Context, private val pending: LiveAudioScheduler,
    private var voiceSettings: OfflineVoiceSettings, private val live: Boolean
) {
    constructor(context: android.content.Context, settings: OfflineVoiceSettings = OfflineVoiceSettings()) :
        this(context, LiveAudioScheduler(SystemClock::elapsedRealtime), settings, false)

    internal constructor(context: android.content.Context, settings: OfflineVoiceSettings, state: () -> LiveSpeechState?) :
        this(context, LiveAudioScheduler(SystemClock::elapsedRealtime, state), settings, true)

    private val voices = MutableStateFlow<List<Voice>>(emptyList())
    val offlineVoices = voices.asStateFlow()
    private val status = MutableStateFlow("Offline-Stimme wird vorbereitet")
    val voiceStatus = status.asStateFlow()
    private var initialized = false

    private fun reportStatus(message: String) {
        status.value = message
        if (live) Live.audioStatus.value = message
    }
    private val manager=context.getSystemService(AudioManager::class.java)
    private val attributes=AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val focus=AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attributes).setOnAudioFocusChangeListener{}.build()
    private var ready=false
    private var initializationFailed = false
    private val handler=Handler(Looper.getMainLooper())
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
                if (closed) return@post
                val engine = tts
                if (status != TextToSpeech.SUCCESS || engine == null) {
                    initializationFailed = true
                    pending.clear()
                    reportStatus("Sprachausgabe nicht verfügbar")
                    return@post
                }
                initialized = true
                engine.setAudioAttributes(attributes)
                val preferred = engine.defaultVoice?.name
                voices.value = engine.voices.orEmpty().filter {
                    it.locale.language == Locale.GERMAN.language && !it.isNetworkConnectionRequired &&
                        TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()
                }.sortedWith(compareByDescending<Voice> { it.quality }
                    .thenByDescending { it.name == preferred }
                    .thenByDescending { it.locale.country == Locale.GERMANY.country }
                    .thenBy { it.latency }
                    .thenBy { it.name })
                applyVoice(engine)
                playNext()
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
    private fun applyVoice(engine: TextToSpeech) {
        val installed = voices.value
        val selected = installed.firstOrNull { it.name == voiceSettings.name }
        val candidates = listOfNotNull(selected) + installed.filterNot { it == selected }
        val active = candidates.firstOrNull { engine.setVoice(it) == TextToSpeech.SUCCESS }
        ready = active != null
        initializationFailed = !ready
        if (active == null) {
            pending.clear()
            reportStatus("In Androids Sprachausgabe eine deutsche Offline-Stimme installieren.")
            return
        }
        engine.setSpeechRate(voiceSettings.ratePercent / 100f)
        reportStatus(if (voiceSettings.name != null && active.name != voiceSettings.name)
            "Gewählte Stimme ist gerade nicht verfügbar. Automatische Offline-Stimme bereit."
            else "Deutsche Offline-Stimme bereit")
    }

    fun configure(settings: OfflineVoiceSettings) {
        if (voiceSettings == settings) return
        voiceSettings = settings
        if (initialized && !closed) tts?.let(::applyVoice)
    }

    fun preview(settings: OfflineVoiceSettings, text: String) {
        stop()
        configure(settings)
        speak(text)
    }

    fun speak(text: String) = enqueue(SpeechCue(text))

    internal fun coach(event: CoachEvent) {
        if (closed || initializationFailed) return
        if (pending.coach(event, activeCue?.key ?: activeId)) cancelActive()
        playNext()
    }

    private fun enqueue(cue: SpeechCue) {
        if (closed || initializationFailed) { cue.onComplete?.invoke(false); return }
        pending.enqueue(cue)
        playNext()
    }

    suspend fun speakUntilDone(text: String): Boolean {
        val done = CompletableDeferred<Boolean>()
        enqueue(SpeechCue(text, key = "summary", onComplete = { done.complete(it) }))
        return withTimeoutOrNull(45_000) { done.await() } ?: false
    }

    fun movementStatus(text: String, paused: Boolean) {
        if (closed || initializationFailed) return
        pending.movement(text, paused)
        if (activeCue?.key == "movement") cancelActive()
        playNext()
    }

    fun clearMovementStatus() {
        pending.clearMovement()
        if (activeCue?.key == "movement") cancelActive()
        playNext()
    }

    private fun cancelActive() {
        activeCue?.onComplete?.invoke(false)
        activeId = null
        activeCue = null
        tts?.stop()
    }

    private fun playNext(){
        if(!ready||closed||activeId!=null)return
        val cue=pending.next()?:run{releaseFocus();return}
        if(!hasFocus){
            hasFocus=manager.requestAudioFocus(focus)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if(!hasFocus){pending.retry(cue);handler.removeCallbacks(retry);handler.postDelayed(retry,1000);return}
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
    fun stop(){pending.clear();cancelActive();handler.removeCallbacks(retry);releaseFocus()}
    fun close(){closed=true;stop();tts?.shutdown()}
}
class RunService:Service(),LocationListener {
    companion object {
        var instance:RunService?=null;private set
        const val START="start";const val PAUSE="pause";const val RESUME="resume";const val FINISH="finish"
        const val REVIEW="review";const val CANCEL_REVIEW="cancel_review";const val DISCARD="discard"
        const val SKIP_MISSION = "skip_mission"
        const val START_BELT_OFFER = "start_belt_offer"
        const val BELT_OFFER_MISSION = "belt_offer_mission"
        const val BELT_OFFER_PACE = "belt_offer_pace"
        const val BELT_INTENT = "belt_intent"
        const val STOP_SUMMARY = "stop_summary"
        const val CONFIRMED_MINUTES = "confirmed_minutes"
        const val OPEN_PATH = "open_path"
        const val TEMPO_CONFIRMATION = "tempo_confirmation"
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
    private var gradeOrigin: GradeOrigin? = null
    private var lastTick=0L
    private var startTick=0L
    private var startWall=0L
    private var segment=0
    private var previousPoint:TrackPoint?=null
    private var previousFix:TrackPoint?=null
    private var lastLocationNanos=0L
    private var phoneCadence: PhoneCadence? = null
    private val autoPause=AutoPauseDetector()
    private var lastCheckpoint=0L
    private lateinit var coach: SessionCoach
    private var finalAudio: Job? = null
    private var pauseExplanation: String? = null
    private var profileWatcher: Job? = null
    private val transitions get() = Live.activeRun
    private val recording get() = transitions.snapshot

    override fun onBind(intent:Intent?)=null
    override fun onCreate(){super.onCreate();instance=this;locations=getSystemService(LocationManager::class.java);audio=AudioCoach(this, repo().profile.value.offlineVoice, ::speechState)
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL,"Aktive Laufaufzeichnung",NotificationManager.IMPORTANCE_DEFAULT).apply{
            description="Statussymbol während eines aktiven oder pausierten Laufs"
            setSound(null,null);enableVibration(false);setShowBadge(false)
        })
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        when(intent?.action){
            START->start(intent);PAUSE->pause();RESUME->resume();REVIEW->review();CANCEL_REVIEW->cancelReview();DISCARD->finish(discard=true)
            FINISH->finish(correctedMeters=if(intent.hasExtra(FINISH_METERS))intent.getDoubleExtra(FINISH_METERS,Double.NaN)else null)
            STOP_COOLDOWN->transitions.stopCooldown()
            STOP_SUMMARY -> audio.stop()
            START_BELT_OFFER -> recording.run?.takeIf { recording.recording }?.let { run ->
                val mission = MissionId.entries.firstOrNull { it.name == intent.getStringExtra(BELT_OFFER_MISSION) }
                if (mission != null) {
                    val offer = BeltOffer(mission, intent.getDoubleExtra(BELT_OFFER_PACE, Double.NaN))
                    val event = coach.startBeltOffer(run, wall(), offer)
                    transitions.updateRun(coach.snapshot(run))
                    event?.let(::announce)
                }
            }
            SKIP_MISSION -> recording.run?.takeIf { recording.recording }?.let {
                coach.skip(it)?.let { event ->
                    transitions.updateRun(coach.snapshot(it))
                    announce(event)
                }
            }
        }
        return START_NOT_STICKY
    }
    private fun notification(): Notification {
        val snapshot = recording
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val control = snapshot.control
        val title = when (val phase = snapshot.phase) {
            is RunPhase.CoolingDown -> "Cooldown wird gemessen"
            is RunPhase.Paused -> if (phase.automatic) "Lauf automatisch pausiert" else "Lauf pausiert"
            is RunPhase.Reviewing, is RunPhase.Saving, is RunPhase.SaveFailed -> "Lauf abschließen"
            else -> "Laufklar zeichnet auf"
        }
        val builder = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_stat_running)
            .setContentTitle(title)
            .setContentText(snapshot.coolingDown?.let { "Noch ${it.remaining} Sekunden · Pulsverbindung bleibt aktiv" }
                ?: snapshot.run?.let { "${Metrics.km(it.meters)} km · ${Metrics.duration(it.activeSeconds)}" }
                ?: "Lauf wird vorbereitet")
            .setContentIntent(open).setOngoing(true).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        when (control) {
            RunControl.PAUSE, RunControl.RESUME -> {
                val action = if (control == RunControl.PAUSE) PAUSE else RESUME
                val request = if (control == RunControl.PAUSE) 1 else 2
                val movement = PendingIntent.getService(this, request, Intent(this, RunService::class.java).setAction(action),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                builder.addAction(Notification.Action.Builder(null, if (control == RunControl.PAUSE) "Pause" else "Fortsetzen", movement).build())
            }
            RunControl.OPEN_REVIEW -> builder.addAction(Notification.Action.Builder(null, "Lauf prüfen", open).build())
            RunControl.OPEN_COMPLETION -> builder.addAction(Notification.Action.Builder(null,
                if (snapshot.coolingDown != null) "Cooldown ansehen" else "Lauf ansehen", open).build())
            RunControl.NONE -> Unit
        }
        return builder.build()
    }

    @SuppressLint("WakelockTimeout")
    private fun start(intent:Intent){
        if(recording.run!=null)return
        finalAudio?.cancel()
        finalAudio = null
        audio.stop()
        val mode=RunMode.valueOf(intent.getStringExtra("mode")?:RunMode.OUTDOOR.name)
        var type=if(mode==RunMode.OUTDOOR)ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        if(checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)==PackageManager.PERMISSION_GRANTED) type=type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        try{startForeground(71,notification(),type)}catch(e:Exception){Live.message.value="Aufzeichnung konnte nicht starten. Standort-/Bluetooth-Berechtigung prüfen.";stopSelf();return}
        profile=repo().profile.value
        if (profileWatcher == null) profileWatcher = scope.launch {
            repo().profile.collect {
                audio.configure(it.offlineVoice)
                if (!it.audio) audio.stop()
            }
        }
        val workout=Workout.valueOf(intent.getStringExtra("workout")?:Workout.EASY.name)
        val readiness=runCatching { Readiness.valueOf(intent.getStringExtra("readiness")?:"READY") }.getOrDefault(Readiness.READY)
        startTick=SystemClock.elapsedRealtime();lastTick=startTick;startWall=System.currentTimeMillis();lastCheckpoint=0
        val history = repo().runs.value
        val intentOnBelt = if (mode == RunMode.TREADMILL) {
            val requested = BeltIntent.entries.firstOrNull { it.name == intent.getStringExtra(BELT_INTENT) }
            if (workout == Workout.EASY && requested == BeltIntent.FOUNDATION) requested else BeltIntent.forWorkout(workout)
        } else null
        val planning = WorkoutPlanning(profile, history, mode, readiness, startWall, intentOnBelt)
        val session = planning.confirmStart(workout, intent.getIntExtra(CONFIRMED_MINUTES, 0),
            intent.getBooleanExtra(OPEN_PATH, false), intent.getStringExtra(TEMPO_CONFIRMATION))
        if (session == null) {
            Live.startError.value = "Der Trainingsvorschlag hat sich geändert. Bitte wähle die Einheit erneut."
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        Live.sensor.rememberDevice(profile.sensorAddress,profile.sensorName)
        Live.sensorOwnership.device(profile.sensorAddress);Live.sensorOwnership.recording(true)
        coach = SessionCoach(session, history, profile)
        val plan = planning.day
        Live.beltSpeed.value = 0.0
        Live.beltGrade.value = if (mode == RunMode.TREADMILL) 0.0 else null
        gradeOrigin = if (mode == RunMode.TREADMILL) GradeOrigin.START_VALUE else null
        transitions.start(Run(
            started = startWall, mode = mode, workout = workout, zoneBounds = profile.bounds,
            estimatedZones = session.source != TargetSource.USER_CALIBRATED_THRESHOLD,
            phases = session.recordingPhases(), targetPace = session.tempoPace ?: session.quietPace ?: plan.targetPace,
            coachReason = session.title, readiness = readiness.name, openEnded = true,
            plannedSeconds = session.seconds ?: if (workout == Workout.LONG) plan.longMinutes * 60 else null,
            sessionPlan = session
        ))
        pauseExplanation = null
        previousPoint = null
        segment = 0
        autoPause.reset()
        previousFix = null
        lastLocationNanos = 0
        wake=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"laufklar:run").apply{acquire((6*60*60+120)*1000L)}
        if (mode == RunMode.OUTDOOR) startOutdoorSensors()
        startTimer()
    }
    private fun startTimer(){
        timer=scope.launch{
            while(isActive){
                tick()
                if(SystemClock.elapsedRealtime()-lastCheckpoint>=5000){
                    try{recording.let { snapshot -> snapshot.run?.let { repo().checkpoint(it, snapshot.checkpointCutoff ?: wall()) } };lastCheckpoint=SystemClock.elapsedRealtime()}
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
        if (!recording.recording) return
        val old = recording.run ?: return
        var r=old.copy(activeSeconds=old.activeSeconds+dt)
        if(r.mode==RunMode.TREADMILL){
            val speed=Live.beltSpeed.value/3.6
            val time = wall()
            val meters = r.meters + dt * speed
            val sample = Motion(time, r.activeSeconds, meters, speed.takeIf { it > 0 }, Live.beltGrade.value, gradeOrigin)
            r = r.copy(meters = meters, motion = if (time > (r.motion.lastOrNull()?.time ?: 0)) r.motion + sample else r.motion)
        }
        if (r.mode == RunMode.OUTDOOR) Live.cadence.value = phoneCadence?.stepsPerMinute(now)
        val cue = if (coaching) coach.update(r, wall()) else null
        transitions.updateRun(coach.snapshot(r))
        cue?.let(::announce)
    }
    private fun announce(event: CoachEvent) {
        Live.message.value = event.text
        audio.coach(event)
    }

    private fun speechState(): LiveSpeechState? {
        val snapshot = recording
        val run = snapshot.run ?: return null
        val bpm = Metrics.freshHr(run.pulses, wall())
        return LiveSpeechState(run, !snapshot.recording, snapshot.autoPaused, snapshot.reviewing,
            Live.beltSpeed.value, Live.beltGrade.value, bpm, repo().profile.value.audio)
    }

    private fun activeAtReception(run: Run): Double =
        run.activeSeconds + ((SystemClock.elapsedRealtime() - lastTick) / 1000.0).coerceAtLeast(0.0)

    private fun startOutdoorSensors() {
        phoneCadence = getSystemService(SensorManager::class.java)?.let { PhoneCadence(it) }?.takeIf { it.start() }
        startGps()
    }

    private fun stopCadence() {
        phoneCadence?.stop()
        phoneCadence = null
        Live.cadence.value = null
    }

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
        if (!recording.acceptsLocation) return
        var r = recording.run ?: return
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
        if(profile.autoPause && (recording.recording || recording.autoPaused)){
            when(autoPause.sample(measuredSpeed,location.elapsedRealtimeNanos/1_000_000,recording.autoPaused,SystemClock.elapsedRealtime())){
                AutoPauseDetector.Action.PAUSE->pause(automatic=true)
                AutoPauseDetector.Action.RESUME->resume(automatic=true)
                null->Unit
            }
        }
        Live.gps.value="GPS ±${location.accuracy.toInt()} m"
        if (!recording.recording) return
        r = recording.run ?: return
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
        transitions.updateRun(r.copy(meters=r.meters+distance,points=r.points+point,motion=r.motion+Motion(point.time,point.elapsed,r.meters+distance,speed,grade)))
        Live.gps.value="GPS ±${location.accuracy.toInt()} m"
    }
    override fun onProviderDisabled(provider:String){Live.gps.value="GPS ausgeschaltet · Strecke wird nicht ergänzt";segment++;previousPoint=null;previousFix=null;autoPause.reset()}
    override fun onProviderEnabled(provider:String){Live.gps.value="Warte auf GPS …"}
    fun pulse(bpm:Int){
        val r=recording.run?:return
        val now=wall()
        val cooldown=r.cooldown
        if(cooldown?.state==CooldownState.MEASURING){
            if(now-cooldown.started in 0..Cooldown.DURATION_MS&&cooldown.pulses.lastOrNull()?.let{now-it.time<800}!=true)
                transitions.updateRun(r.copy(cooldown=cooldown.copy(pulses=cooldown.pulses+CooldownPulse(now,bpm))))
            return
        }
        if (!recording.recording) return
        if(r.pulses.lastOrNull()?.let{now-it.time<800}==true)return
        transitions.updateRun(r.copy(pulses=r.pulses+Pulse(now,activeAtReception(r),bpm)))
    }
    fun stopSummaryAudio() {
        if (recording.run == null) audio.stop()
    }

    fun recoveryMethod(method: RecoveryMethod) {
        val run = recording.run ?: return
        val cooldown = run.cooldown?.takeIf { it.state == CooldownState.MEASURING } ?: return
        transitions.updateRun(run.copy(cooldown = cooldown.copy(recovery = method)))
    }

    fun adjustSpeed(steps: Int) = speed((Live.beltSpeed.value + steps / 10.0).coerceIn(0.0, 25.0))

    fun speed(kmh: Double) {
        if (!kmh.isFinite() || kmh !in 0.0..25.0 || !recording.canEditBelt) return
        val rounded = Math.round(kmh * 10) / 10.0
        if (rounded == Live.beltSpeed.value) return
        tick(coaching = false)
        Live.beltSpeed.value = rounded
        coach.beltSettingsChanged(checkNotNull(recording.run), changedGrade = false)
    }

    fun grade(percent: Double) {
        if (!percent.isFinite() || percent !in Grade.MIN_BELT..Grade.MAX_BELT || percent == Live.beltGrade.value && gradeOrigin == GradeOrigin.MANUAL || !recording.canEditBelt) return
        val change = percent != Live.beltGrade.value
        tick(coaching = false)
        Live.beltGrade.value = percent
        gradeOrigin = GradeOrigin.MANUAL
        val run = checkNotNull(recording.run)
        coach.beltSettingsChanged(run, changedGrade = change)?.let { event ->
            transitions.updateRun(coach.snapshot(run))
            announce(event)
        }
    }

    private fun pause(automatic: Boolean = false) {
        val change = transitions.pause(automatic, ::wall) { tick() } ?: return
        applyPause(change, automatic)
    }

    private fun applyPause(change: PauseChange, automatic: Boolean) {
        autoPause.reset()
        if (change == PauseChange.PAUSED) {
            stopCadence()
            segment++
            previousPoint = null
            val run = checkNotNull(recording.run)
            pauseExplanation = coach.pause(run)?.text
            transitions.updateRun(coach.snapshot(run))
        }
        if (!automatic || pauseExplanation != null) audio.stop()
        Live.message.value = if (automatic) "Automatisch pausiert. Bei Bewegung geht es weiter." else "Pausiert · Zeit und Strecke stehen"
        if (automatic && repo().profile.value.audio) audio.movementStatus("Automatisch pausiert.", paused = true)
        if (change == PauseChange.PAUSED) {
            val snapshot = recording
            val run = checkNotNull(snapshot.run)
            val time = snapshot.checkpointCutoff ?: wall()
            checkpointJob?.cancel()
            checkpointJob = scope.launch { runCatching { repo().checkpoint(run, time) } }
        }
        getSystemService(NotificationManager::class.java).notify(71, notification())
    }

    private fun resume(automatic: Boolean = false) {
        if (transitions.resume(automatic, wall())) applyResume(automatic)
    }

    private fun applyResume(automatic: Boolean) {
        val run = checkNotNull(recording.run)
        Live.sensorOwnership.recording(true)
        lastTick = SystemClock.elapsedRealtime()
        autoPause.reset()
        Live.message.value = if (automatic) "Lauf automatisch fortgesetzt. Locker anlaufen." else "Weiter geht’s. Locker anlaufen."
        coach.resume(run)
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
        if (run.mode == RunMode.OUTDOOR) startOutdoorSensors()
        getSystemService(NotificationManager::class.java).notify(71, notification())
    }

    private fun review() {
        val change = transitions.review(::wall) { tick() } ?: return
        applyPause(change, automatic = false)
    }

    private fun cancelReview() {
        when (transitions.cancelReview(wall())) {
            ReviewCancellation.RESUMED -> applyResume(automatic = false)
            ReviewCancellation.RESTORED_PAUSE -> {
                autoPause.reset()
                if (recording.autoPaused) Live.message.value = "Automatisch pausiert. Bei Bewegung geht es weiter."
                getSystemService(NotificationManager::class.java).notify(71, notification())
            }
            null -> Unit
        }
    }

    private fun finish(correctedMeters: Double? = null, discard: Boolean = false) {
        val existing = recording.run ?: return
        if (correctedMeters != null && (existing.mode != RunMode.TREADMILL || !correctedMeters.isFinite() || correctedMeters !in 10.0..200000.0)) {
            Live.message.value = "Bitte eine Laufbanddistanz zwischen 0,01 und 200 km eingeben."
            return
        }
        val run = transitions.beginFinish(discard, ::wall, { tick() }) { active, timing ->
            val settings = repo().profile.value
            val currentBpm = Live.bpm.value?.takeIf { SystemClock.elapsedRealtime() - it.second in 0..5_000 }?.first
            if (discard) active else RunCompletion.finishRecording(
                if (active.ended == null) coach.finish(active) else active,
                timing.cutoff, timing.pausedSince, wall(), correctedMeters, currentBpm, settings.restingHr, settings.healthExport
            )
        } ?: return
        timer?.cancel()
        stopCadence()
        locations.removeUpdates(this)
        audio.stop()
        autoPause.reset()
        if (discard || run.cooldown?.state != CooldownState.MEASURING) Live.sensorOwnership.recording(false)
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.notify(71, notification())
        scope.launch{
            try{
                timer?.join();checkpointJob?.cancelAndJoin()
                if(discard){repo().discardCheckpoint(run.id);repo().delete(run)}else{
                    val staged = repo().stageCompletion(run, clearCheckpoint = true)
                    // The sensor can append samples while the first vault write is in flight.
                    if (staged !== run) transitions.updateRun(staged)
                    val cooldown = staged.cooldown
                    if(cooldown?.state==CooldownState.MEASURING){
                        fun remaining() = ((Cooldown.DURATION_MS - (wall() - cooldown.started) + 999) / 1000).toInt().coerceIn(0, 60)
                        transitions.startCooldown(remaining())
                        notifications.notify(71, notification())
                        Live.message.value="Lauf gespeichert. Dein Puls wird noch 60 Sekunden für den Cooldown gemessen."
                        if(repo().profile.value.audio)audio.speak("Lauf gespeichert. Ich messe deinen Cooldown für sechzig Sekunden weiter.")
                        var lastSaved=wall()
                        while (recording.coolingDown?.stopRequested == false && wall() - cooldown.started < Cooldown.DURATION_MS) {
                            if (transitions.updateCooldown(remaining())) notifications.notify(71, notification())
                            if (wall() - lastSaved >= 5_000) {
                                repo().stageCompletion(checkNotNull(recording.run))
                                lastSaved = wall()
                            }
                            delay(250)
                        }
                        transitions.endCooldown(RunCompletion.endCooldown(checkNotNull(recording.run), wall()))
                        notifications.notify(71, notification())
                    }
                    Live.sensorOwnership.recording(false)
                    val completion = repo().finishCompletion(checkNotNull(recording.run), repo().profile.value.audio)
                    val completed = completion.run
                    val summary = completion.automaticSpeech
                    if (repo().profile.value.healthExport) {
                        if (summary != null) {
                            repo().scope.launch { HealthExporter(applicationContext).export(completed) }
                        } else {
                            // Keep the established save/export transition when no speech is pending.
                            HealthExporter(applicationContext).export(completed)
                        }
                    }
                    if (summary != null) {
                        clearRecording()
                        Live.message.value = "Lauf gespeichert"
                        val repository = repo()
                        audio.stop()
                        finalAudio = scope.launch {
                            val played = repository.profile.value.audio && audio.speakUntilDone(summary.audio)
                            if (played) runCatching { repository.markSummaryPlayed(completed.id, summary.id) }
                            ensureActive()
                            audio.stop()
                            if (recording.run == null) {
                                stopForeground(STOP_FOREGROUND_REMOVE)
                                stopSelf()
                            }
                        }
                        return@launch
                    }
                }
                clearRecording()
                Live.message.value=if(discard)"Lauf nicht gespeichert" else "Lauf gespeichert"
                stopForeground(STOP_FOREGROUND_REMOVE);stopSelf()
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                recording.run?.let {
                    transitions.failFinish(RunCompletion.endCooldown(it, wall(), interrupted = true))
                    Live.sensorOwnership.recording(false)
                    Live.message.value = if (discard) "Verwerfen fehlgeschlagen. Bitte versuche es erneut."
                    else "Abschließen fehlgeschlagen. Die Aufzeichnung bleibt geöffnet; bitte erneut speichern."
                    notifications.notify(71, notification())
                }
            }
        }
    }
    private fun clearRecording() {
        transitions.clear()
        Live.beltSpeed.value = 0.0
        Live.beltGrade.value = null
    }

    override fun onDestroy(){stopCadence();Live.sensorOwnership.recording(false);timer?.cancel();checkpointJob?.cancel();scope.cancel();locations.removeUpdates(this);audio.close();if(wake?.isHeld==true)wake?.release();instance=null;super.onDestroy()}
}
