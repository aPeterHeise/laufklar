package de.laufklar.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.laufklar.app.community.CommunityScreen
import de.laufklar.app.community.ShareRunCard
import de.laufklar.app.community.SocialSchema
import kotlinx.coroutines.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.*

val Ink=Color(0xFF101512)
val Panel=Color(0xFF1D2620)
val Lime=Color(0xFFD8FA77)
val Muted=Color(0xFFA7B2A7)
val Cream=Color(0xFFF3F4E8)
val Peach=Color(0xFFFFB18B)
val ZoneColors=listOf(Color(0xFF6C786E),Color(0xFF82BAE1),Lime,Color(0xFFF7D676),Peach,Color(0xFFEB7D80))

class MainActivity:ComponentActivity(){
    private var communityIntent by mutableIntStateOf(0)
    override fun onStart(){super.onStart();Live.sensorOwnership.visible(true,this)}
    override fun onStop(){Live.sensorOwnership.visible(false,this);if(!Live.sensorOwnership.hasVisiblePreview)Live.sensor.stopScan();super.onStop()}
    override fun onDestroy(){Live.sensorOwnership.preview(false,this);Live.sensorOwnership.visible(false,this);super.onDestroy()}
    override fun onCreate(savedInstanceState:Bundle?){super.onCreate(savedInstanceState);enableEdgeToEdge(statusBarStyle=SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),navigationBarStyle=SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        val privacy=intent.action=="androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE"||intent.action==Intent.ACTION_VIEW_PERMISSION_USAGE
        if (savedInstanceState == null) handleCommunityIntent(intent)
        setContent{MaterialTheme(colorScheme=darkColorScheme(primary=Lime,onPrimary=Ink,background=Ink,surface=Panel,onSurface=Cream,onBackground=Cream,secondary=Peach,secondaryContainer=Color(0xFF33412A),onSecondaryContainer=Lime,primaryContainer=Color(0xFF33412A),onPrimaryContainer=Lime,outline=Muted.copy(alpha=.4f))){Laufklar(privacy, communityIntent)}}
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleCommunityIntent(intent)
    }

    private fun handleCommunityIntent(intent: Intent) {
        if (intent.action != Intent.ACTION_VIEW) return
        val url = intent.data ?: return
        if (url.toString().substringBefore('?') == SocialSchema.redirect) {
            community().completeLogin(url.toString())
            communityIntent++
        } else if (url.scheme == "https" && url.host == "laufklar.apps.pheise.de" && url.path == "/einladung") {
            community().openInvite(url.getQueryParameter("handle"))
            communityIntent++
        }
    }
}
@Composable fun Laufklar(initialPrivacy:Boolean, communityIntent: Int = 0){
    val context=LocalContext.current;val repo=remember{context.repo()};val scope=rememberCoroutineScope()
    val profile by repo.profile.collectAsStateWithLifecycle();val runs by repo.runs.collectAsStateWithLifecycle();val ready by repo.ready.collectAsStateWithLifecycle();val storageError by repo.error.collectAsStateWithLifecycle()
    val live by Live.activeRun.state.collectAsStateWithLifecycle()
    val active=live.run
    var tab by rememberSaveable{mutableIntStateOf(0)};var detailId by rememberSaveable{mutableStateOf<String?>(null)}
    var privacy by rememberSaveable{mutableStateOf(initialPrivacy)};var sensorDialog by remember{mutableStateOf(false)}
    var notice by remember{mutableStateOf<String?>(null)};var requested by remember{mutableStateOf<(() -> Unit)?>(null)}
    var previousActive by remember{mutableStateOf<String?>(null)}
    LaunchedEffect(communityIntent) {
        if (communityIntent > 0) {
            detailId = null
            privacy = false
            tab = 4
        }
    }
    LaunchedEffect(ready,profile.sensorAddress,profile.sensorName){if(ready){
        Live.sensor.rememberDevice(profile.sensorAddress,profile.sensorName)
        Live.sensorOwnership.device(profile.sensorAddress)
    }}
    LaunchedEffect(ready,profile.healthExport){if(ready&&profile.healthExport)HealthExporter(context).exportPending()}
    LaunchedEffect(Unit) {
        Live.startError.collect { error ->
            if (error != null) {
                notice = error
                Live.startError.value = null
            }
        }
    }
    val previewWanted=ready&&((tab==0&&active==null&&previousActive==null&&detailId==null&&!privacy)||sensorDialog)
    DisposableEffect(previewWanted,context){
        Live.sensorOwnership.preview(previewWanted,context)
        onDispose{Live.sensorOwnership.preview(false,context)}
    }
    val permissions=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){grants->
        val callback=requested;requested=null
        callback?.invoke()
        if(grants.values.any{!it})notice="Nicht alle Freigaben erteilt. Die betroffenen Funktionen bleiben eingeschränkt."
    }
    fun request(perms:Array<String>,then:()->Unit){if(perms.all{context.checkSelfPermission(it)==PackageManager.PERMISSION_GRANTED})then()else{requested=then;permissions.launch(perms)}}
    val healthPermissions=rememberLauncherForActivityResult(PermissionController.createRequestPermissionResultContract()){granted->
        scope.launch{if(granted.containsAll(HealthExporter.basePermissions)){repo.setProfile(repo.profile.value.copy(healthExport=true));HealthExporter(context).exportPending();notice="Health Connect verbunden. Neue Läufe werden nach dem Cooldown automatisch gespeichert."}else notice="Health Connect: Schreibfreigaben fehlen. Läufe bleiben in Laufklar."}
    }
    fun healthConnect(){if(HealthExporter(context).available()) healthPermissions.launch(HealthExporter.basePermissions + if(repo.profile.value.shareRoute)setOf(HealthExporter.routePermission)else emptySet()) else notice="Health Connect ist auf diesem Gerät nicht verfügbar."}
    LaunchedEffect(active?.id,runs.size){if(active!=null)previousActive=active!!.id else if(previousActive!=null){detailId=previousActive;previousActive=null}}
    fun connectSensor(){request(arrayOf(Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT)){sensorDialog=true;Live.sensorOwnership.reconnect();Live.sensor.scan()}}
    fun start(mode:RunMode,workout:Workout,readiness:Readiness,minutes:Int=0,openPath:Boolean=false,tempoConfirmation:String?=null,beltIntent:BeltIntent?=null){
        if(storageError!=null){notice=storageError;return}
        val perms=buildList{add(Manifest.permission.POST_NOTIFICATIONS);if(mode==RunMode.OUTDOOR){add(Manifest.permission.ACCESS_FINE_LOCATION);add(Manifest.permission.ACCESS_COARSE_LOCATION)};if(profile.sensorAddress!=null){add(Manifest.permission.BLUETOOTH_CONNECT);add(Manifest.permission.BLUETOOTH_SCAN)}}.toTypedArray()
        request(perms){
            if(mode==RunMode.OUTDOOR&&context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED)notice="Für Outdoor-Aufzeichnung bitte präzisen Standort erlauben. Laufband ist ohne GPS möglich."
            else runCatching{context.startForegroundService(Intent(context,RunService::class.java).setAction(RunService.START).putExtra("mode",mode.name).putExtra("workout",workout.name).putExtra("readiness",readiness.name).putExtra(RunService.CONFIRMED_MINUTES,minutes).putExtra(RunService.OPEN_PATH,openPath).putExtra(RunService.TEMPO_CONFIRMATION,tempoConfirmation).putExtra(RunService.BELT_INTENT,beltIntent?.name))}.onFailure{notice="Lauf konnte nicht starten: ${it.message}"}
        }
    }
    Scaffold(containerColor=Ink,bottomBar={if(active==null&&detailId==null&&!privacy)NavigationBar(containerColor=Ink,tonalElevation=0.dp){
        listOf("Laufen" to Icons.Outlined.DirectionsRun,"Verlauf" to Icons.Outlined.Route,"Entwicklung" to Icons.Outlined.Insights,"Profil" to Icons.Outlined.Tune,"Community" to Icons.Outlined.Group).forEachIndexed{i,(label,icon)->NavigationBarItem(selected=tab==i,onClick={tab=i},icon={Icon(icon,label)},label={Text(label,fontSize=11.sp)},colors=NavigationBarItemDefaults.colors(indicatorColor=Lime,selectedIconColor=Ink,selectedTextColor=Lime,unselectedIconColor=Muted,unselectedTextColor=Muted))}
    }}){padding->
        Box(Modifier.fillMaxSize().padding(padding)){
            when{
                !ready->Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){CircularProgressIndicator()}
                privacy->PrivacyScreen{privacy=false}
                active!=null->ActiveScreen(live,profile,runs,onConnect=::connectSensor)
                detailId!=null->{val r=runs.find{it.id==detailId};if(r==null)LaunchedEffect(detailId){detailId=null}else DetailScreen(r,profile,onBack={detailId=null},onNotice={notice=it},onCommunity={detailId=null;tab=4})}
                tab==0->Home(profile,runs,onStart={m,w,r->start(m,w,r)},onConnect=::connectSensor,onProfile={tab=3},onTempoStart={m,w,r,min,path,token->start(m,w,r,min,path,token)},onBeltStart={w,r,intent,min,token->start(RunMode.TREADMILL,w,r,min,false,token,intent)})
                tab==1->History(runs){detailId=it.id}
                tab==2->ProgressScreen(runs,profile)
                tab==4->CommunityScreen(context.community())
                else->ProfileScreen(profile,onSave={p->scope.launch{runCatching{repo.setProfile(p)}.onSuccess{notice="Profil gespeichert"}.onFailure{notice="Profil konnte nicht gespeichert werden"}}},onConnect=::connectSensor,onHealth=::healthConnect,onPrivacy={privacy=true})
            }
            storageError?.let{Text(it,color=Peach,modifier=Modifier.align(Alignment.BottomCenter).background(Ink).padding(16.dp))}
        }
    }
    if(notice!=null)AlertDialog(onDismissRequest={notice=null},title={Text("Laufklar")},text={Text(notice!!)},confirmButton={TextButton(onClick={notice=null}){Text("Verstanden")}})
    if(sensorDialog)SensorDialog(onDismiss={sensorDialog=false},onSelect={d->
        scope.launch{repo.setProfile(repo.profile.value.copy(sensorAddress=d.address,sensorName=d.name));Live.sensor.rememberDevice(d.address,d.name);Live.sensorOwnership.choose(d.address)}
    })
}
@Composable fun Page(content:@Composable ColumnScope.()->Unit){Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=24.dp).padding(top=18.dp,bottom=28.dp),verticalArrangement=Arrangement.spacedBy(20.dp),content=content)}
@Composable fun Eyebrow(text:String,color:Color=Muted){Text(text.uppercase(Locale.GERMANY),color=color,fontSize=11.sp,letterSpacing=2.sp,fontWeight=FontWeight.Bold)}
@Composable fun Heading(title:String,subtitle:String?=null){Column(verticalArrangement=Arrangement.spacedBy(8.dp)){Eyebrow("Laufklar  /  Dein Lauf zählt");Text(title,fontSize=34.sp,lineHeight=38.sp,fontWeight=FontWeight.SemiBold,letterSpacing=(-1).sp);subtitle?.let{Text(it,color=Muted,lineHeight=23.sp)}}}
@Composable fun CardBlock(modifier:Modifier=Modifier,color:Color=Panel,content:@Composable ColumnScope.()->Unit){Column(modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(color).padding(20.dp),verticalArrangement=Arrangement.spacedBy(14.dp),content=content)}
@Composable fun Metric(value:String,label:String,color:Color=Cream,large:Boolean=false){Column{Text(value,fontSize=if(large)44.sp else 28.sp,fontWeight=FontWeight.Medium,color=color,letterSpacing=(-1).sp);Text(label,fontSize=12.sp,color=Muted)}}
@Composable fun RowScope.Stat(value:String,label:String,color:Color=Cream){Box(Modifier.weight(1f)){Metric(value,label,color)}}
@Composable fun FullButton(text:String,icon:ImageVector?=null,enabled:Boolean=true,onClick:()->Unit){Button(onClick,enabled=enabled,modifier=Modifier.fillMaxWidth().heightIn(min=56.dp),shape=RoundedCornerShape(18.dp)){icon?.let{Icon(it,null);Spacer(Modifier.width(8.dp))};Text(text,fontWeight=FontWeight.Bold,fontSize=16.sp)}}
@Composable fun Toggle(title:String,description:String?=null,checked:Boolean,onChange:(Boolean)->Unit){Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)){Column(Modifier.weight(1f)){Text(title,fontWeight=FontWeight.Medium);description?.let{Text(it,color=Muted,fontSize=12.sp,lineHeight=18.sp)}};Switch(checked,onChange)}}
fun localDate(time:Long)=Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate()
fun dateText(time:Long)=Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("EEE, d. MMM · HH:mm",Locale.GERMANY))
fun weekRuns(runs:List<Run>,offset:Int=0):List<Run>{val end=LocalDate.now().minusDays(offset*7L).plusDays(1);val start=end.minusDays(7);return runs.filter{val d=localDate(it.started);!d.isBefore(start)&&d.isBefore(end)}}
@Composable fun Home(profile:Profile,runs:List<Run>,onStart:(RunMode,Workout,Readiness)->Unit,onConnect:()->Unit,onProfile:()->Unit,onTempoStart:((RunMode,Workout,Readiness,Int,Boolean,String)->Unit)?=null,
    onBeltStart:((Workout,Readiness,BeltIntent,Int,String?)->Unit)?=null){
    var mode by rememberSaveable{mutableStateOf(RunMode.OUTDOOR)};var workout by rememberSaveable{mutableStateOf(Workout.EASY)}
    var outdoorReadiness by rememberSaveable { mutableStateOf(Readiness.READY) }
    var beltReadiness by rememberSaveable { mutableStateOf(Readiness.READY) }
    var beltIntent by rememberSaveable { mutableStateOf(BeltIntent.FREE) }
    val treadmill = mode == RunMode.TREADMILL
    val readiness = if (treadmill) beltReadiness else outdoorReadiness
    val selectedWorkout = if (treadmill) beltIntent.workout else workout
    fun selectReadiness(value: Readiness) {
        if (treadmill) beltReadiness = value else outdoorReadiness = value
    }
    val recent=weekRuns(runs)
    val planning = remember(profile, runs, mode, readiness, beltIntent) {
        WorkoutPlanning(profile, runs, mode, readiness, System.currentTimeMillis(), beltIntent.takeIf { treadmill })
    }
    val plan = planning.day
    val learning = planning.learning
    val target = planning.target
    var confirmTempo by rememberSaveable { mutableStateOf(false) }
    var confirmedMinutes by rememberSaveable { mutableStateOf("30") }
    var openPath by rememberSaveable { mutableStateOf(false) }
    val startMinutes=confirmedMinutes.toIntOrNull()?.takeIf { it in WorkoutPlanning.tempoMinutes }
    val preview=remember(planning,selectedWorkout,startMinutes,openPath) {
        planning.preview(selectedWorkout, startMinutes, openPath)
    }
    val tempoConfirmation = preview.tempoConfirmation
    val tempoDuration = preview.seconds?.let { "${it / 60}′ geplant" } ?: "Dauer wählen"
    val badges=remember(runs){SummaryBuilder.badges(runs)}
    val points=remember(runs){runs.sumOf { run -> run.missionAttempts.count { it.state==MissionState.SUCCEEDED } }}
    LaunchedEffect(plan){workout=plan.suggested}
    Column(Modifier.fillMaxSize()){
    Box(Modifier.weight(1f)){Page{
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){Eyebrow("LAUFKLAR",Lime);Icon(Icons.Outlined.GraphicEq,null,tint=Lime)}
        Text("Ruhig starten.\nStärker werden.",fontSize=38.sp,lineHeight=42.sp,fontWeight=FontWeight.SemiBold,letterSpacing=(-1.4).sp)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)){
            CardBlock(Modifier.weight(1f)){Eyebrow("Letzte 7 Tage");Metric(Metrics.km(recent.sumOf{it.distance}),"Kilometer",Lime);Text("${recent.size} Läufe",color=Muted,fontSize=12.sp)}
            CardBlock(Modifier.weight(1f).clickable(onClick=onProfile)){Eyebrow("Dein Ziel");Metric(Metrics.duration(profile.goalKm*profile.goalPace),"${Metrics.km(profile.goalKm*1000)} km · ${Metrics.pace(profile.goalPace.toDouble())} /km");Text("Dauerhaft dein Ziel",color=Muted,fontSize=12.sp)}
        }
        Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
            Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){RunMode.entries.forEach{m->FilterChip(selected=mode==m,onClick={mode=m},label={Text(m.label)},leadingIcon={Icon(if(m==RunMode.OUTDOOR)Icons.Outlined.Park else Icons.Outlined.FitnessCenter,null,Modifier.size(17.dp))})}}
            CardBlock{
                Eyebrow("Dein Trainer · ${plan.focus.label}",Lime)
                Text(learning.description(mode),color=Muted,fontSize=13.sp,lineHeight=20.sp)
                learning.latest?.let { Text("Letzte Referenz: ${dateText(it)}",fontSize=12.sp,color=Muted) }
                target?.let { Text("${it.low}–${it.high} bpm · ${it.source.label}",fontSize=14.sp,color=Lime) }
                if(points>0) Text("$points Missionspunkte · Rhythmus, Belastung steuern und Tempo aufbauen",fontSize=12.sp,color=Lime)
                badges.forEach { Text(it,color=Lime,fontSize=12.sp) }
                if(plan.restRecommended || readiness!=Readiness.READY) Text(plan.reason,color=Muted,fontSize=13.sp,lineHeight=20.sp)
                Text("Wie fühlst du dich heute?",fontWeight=FontWeight.SemiBold)
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){Readiness.entries.take(2).forEach{r->FilterChip(selected=readiness==r,onClick={selectReadiness(r)},label={Text(r.label,fontSize=12.sp)})}}
            }
            Eyebrow(if(plan.restRecommended)"Heute ist Erholung empfohlen" else "Heute laufen")
            if (treadmill) {
                val goal = Metrics.km(profile.goalKm * 1000).trimEnd('0').trimEnd(',')
                BeltIntent.entries.forEach { intent ->
                    val selected = beltIntent == intent
                    val title = if (intent == BeltIntent.TEMPO) "Tempo für $goal km üben" else intent.label
                    val description = when (intent) {
                        BeltIntent.FREE -> "Du bestimmst Tempo und Dauer. Mit freiwilligen Aufgaben und Live-Vergleich."
                        BeltIntent.FOUNDATION -> "Eine kurze Aufgabe für deine Grundlagenausdauer."
                        BeltIntent.TEMPO -> if (intent.workout in planning.available) "Kontrolliert zügige Abschnitte mit Erholung." else planning.tempoAdvice
                    }
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                        .background(if (selected) Lime.copy(alpha = .1f) else Panel)
                        .clickable { beltIntent = intent }.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected, onClick = { beltIntent = intent })
                        Column {
                            Text(title, fontWeight = FontWeight.SemiBold)
                            Text(description, color = Muted, fontSize = 12.sp)
                        }
                    }
                }
                Text("Mit ruhigen Läufen übst du, Belastung länger zu halten. Für dein Zeitziel kannst du zusätzlich kontrolliert zügige Abschnitte wählen.",
                    color = Muted, fontSize = 13.sp)
                if (beltIntent == BeltIntent.FOUNDATION) preview.missions.firstOrNull()?.let { mission ->
                    CardBlock {
                        Text(mission.title, color = Lime)
                        Text(mission.beltPurpose())
                        val duration = when {
                            mission.seconds > 0 -> "${mission.seconds / 60} Minuten Aufgabe · danach frei"
                            else -> "1 km Aufgabe · danach frei"
                        }
                        Text("5 Minuten ankommen · $duration", color = Muted, fontSize = 13.sp)
                    }
                }
            } else {
            Text("Dein Coach begleitet die Runde mit kleinen Aufgaben und passenden Vergleichen. Du entscheidest, wann du fertig bist.",color=Muted,fontSize=13.sp,lineHeight=20.sp)
            planning.available.forEach{w->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(if(workout==w)Lime.copy(alpha=.10f)else Panel).clickable{workout=w}.padding(16.dp),verticalAlignment=Alignment.CenterVertically){
                    RadioButton(selected=workout==w,onClick={workout=w});Spacer(Modifier.width(8.dp));Column(Modifier.weight(1f)){if(w==plan.suggested&&!plan.restRecommended)Text("Heute empfohlen",color=Lime,fontSize=10.sp);Text(w.label,fontWeight=FontWeight.SemiBold);Text(workoutSubtitle(w,plan),color=Muted,fontSize=12.sp)}
                    Text(if(w==Workout.INTERVALS) "Planen" else plan.durationLabel(w),color=if(workout==w)Lime else Muted,fontSize=20.sp)
                }
            }
            CardBlock {
                Text(preview.title,fontWeight=FontWeight.SemiBold,color=Lime)
                Text(if(workout==Workout.INTERVALS && !preview.intense) "Wähle eine Dauer für die Tempoaufgabe."
                    else "${preview.warmup/60} Minuten ankommen, dann ${preview.missions.firstOrNull()?.title?.lowercase().orEmpty()}.",color=Muted,fontSize=13.sp)
                if(workout==Workout.LONG) Text(workoutExplanation(workout,plan),color=Muted,fontSize=13.sp)
                if (workout == Workout.EASY) Text("Bei gleichmäßigem Tempo können zwei weitere Aufgaben folgen. Überspringen beendet die Aufgaben für heute.", color = Muted, fontSize = 12.sp)
                else if (workout != Workout.INTERVALS && preview.missions.size > 1) Text("Wenn Zeit bleibt, mit Reserve ins Ziel.", color = Muted, fontSize = 12.sp)
            }
            }
        }
        SensorCard(onConnect)
        if(mode==RunMode.TREADMILL)CardBlock{
            Text("Dein Laufband gibt das Tempo vor",fontWeight=FontWeight.SemiBold)
            Text("Trag dein Bandtempo ein und passe die Steigung bei Bedarf an. Am Ende kannst du die Distanz korrigieren.",color=Muted,fontSize=13.sp)
        }
        if(profile.estimated)Text("Pulszonen sind noch geschätzt. Mit ${profile.age} Jahren sagt eine Formel nicht, wo deine persönliche Zone 2 liegt. Gemessene Grenzen kannst du im Profil hinterlegen.",color=Muted,fontSize=12.sp,lineHeight=19.sp)
        TextButton(onClick=onProfile){Text("Pulszonen & Audio einstellen")}
        if (!treadmill) Toggle("Gesundheitlich angeschlagen",if(readiness==Readiness.UNWELL)"Bei Krankheit oder Beschwerden solltest du nicht laufen. Eine Aufzeichnung bleibt möglich; ohne Vergleich mit erholten Läufen." else null,
            readiness==Readiness.UNWELL,{selectReadiness(if(it)Readiness.UNWELL else Readiness.READY)})
    }}
    Column(Modifier.fillMaxWidth().background(Ink).padding(horizontal=24.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        Text("${if(treadmill && selectedWorkout == Workout.EASY) beltIntent.label else selectedWorkout.label} · ${if(selectedWorkout==Workout.INTERVALS) tempoDuration else plan.durationLabel(selectedWorkout)}",fontSize=12.sp,color=Muted,modifier=Modifier.align(Alignment.CenterHorizontally))
        FullButton("${mode.label} starten",Icons.Outlined.PlayArrow,
            enabled = selectedWorkout != Workout.INTERVALS || selectedWorkout in planning.available){
            when {
                selectedWorkout == Workout.INTERVALS && (onTempoStart != null || onBeltStart != null) -> confirmTempo = true
                treadmill && onBeltStart != null -> onBeltStart(selectedWorkout, readiness, beltIntent, 0, null)
                else -> onStart(mode, selectedWorkout, readiness)
            }
        }
    }
    }
    if(confirmTempo) AlertDialog(
        onDismissRequest={confirmTempo=false},
        title={Text("Tempoeinheit planen")},
        text={Column(verticalArrangement=Arrangement.spacedBy(12.dp)){
            Field("Geplante Minuten · ${WorkoutPlanning.tempoMinutes.first}–${WorkoutPlanning.tempoMinutes.last}",confirmedMinutes,{confirmedMinutes=it})
            if(mode==RunMode.OUTDOOR) Toggle("Freier, übersichtlicher Abschnitt", "Damit sind kurze Steigerungen wählbar.", openPath, {openPath=it})
            if (treadmill && preview.intense) {
                val mission = preview.missions.single()
                val phases = mission.phases(preview.extraRepetitions)
                val target = BeltSpeed.text(preview.tempoPace?.toDouble())
                Text("${mission.title} · 5 Minuten ankommen")
                Text(phases.joinToString(" · ") { "${it.seconds} s ${if (it.fast) "zügig" else "locker"}" })
                target?.let { Text("Zügig bei etwa $it auf ebener Einstellung. Danach mindestens fünf Minuten locker auslaufen.") }
            } else Text(if(preview.intense) "${preview.missions.first().title} nach dem Aufwärmen. Danach mindestens fünf Minuten ruhig."
                else "Für eine Tempoaufgabe fehlen Zeit oder geeignete Referenzdaten.")
        }},
        confirmButton={TextButton(enabled=tempoConfirmation!=null && startMinutes!=null,onClick={
            confirmTempo=false
            if (treadmill && onBeltStart != null) onBeltStart(selectedWorkout, readiness, BeltIntent.TEMPO, startMinutes!!, tempoConfirmation)
            else onTempoStart?.invoke(mode, selectedWorkout, readiness, startMinutes!!, openPath, tempoConfirmation!!)
        }){Text("Tempoeinheit starten")}},
        dismissButton={TextButton(onClick={confirmTempo=false}){Text("Zurück")}}
    )
}
fun workoutSubtitle(w:Workout,p:DailyPlan)=when(w){Workout.EASY->"Deine Strecke · bis zu drei ruhige Aufgaben";Workout.BASELINE->"Vergleichslauf · wird dieselbe Pace leichter?";Workout.LONG->"Runde verlängern · Dauer als Orientierung";Workout.INTERVALS->"Schnelle und lockere Abschnitte im Wechsel"}
fun workoutExplanation(w:Workout,p:DailyPlan)=when(w){
    Workout.EASY->"Locker ankommen, bis zu drei ruhige Aufgaben und Zeit dazwischen."
    Workout.BASELINE->"10 Minuten aufwärmen, 20 Minuten gleichmäßig locker laufen, 5 Minuten auslaufen. Wähle eine flache Strecke oder dasselbe Laufband mit gleicher Steigung. Alle 2–4 Wochen wiederholen: Unter „Entwicklung“ siehst du, ob du bei ähnlichem Puls schneller wirst. Laufe dabei so, dass du ganze Sätze sprechen kannst."
    Workout.LONG->"Etwa ${p.longMinutes} Minuten als Vorschlag, passend zu deinen bisherigen Läufen. Plane dafür eine Erweiterung deiner Runde. Du entscheidest über das Ende; Zeit und Strecke laufen weiter, auch wenn der Vorschlag erreicht ist. Heute zählt Umfang, nicht Tempo."
    Workout.INTERVALS->"10 Minuten aufwärmen, dann ${p.repetitions} zügige Abschnitte à ${Metrics.duration(p.workSeconds.toDouble())} Minuten mit jeweils 2 Minuten lockerer Erholung; am Ende 10 Minuten auslaufen. Orientierung: ${Metrics.pace(p.targetPace.toDouble())} min/km. Puls und Belastungsgefühl gehen vor Tempo. Der Coach sagt jeden Wechsel an."
}
@Composable fun SensorCard(onConnect:()->Unit){
    val status by Live.sensor.status.collectAsStateWithLifecycle();val bpm by Live.bpm.collectAsStateWithLifecycle();var now by remember{mutableLongStateOf(SystemClock.elapsedRealtime())}
    LaunchedEffect(Unit){while(true){now=SystemClock.elapsedRealtime();delay(1000)}}
    // The one-second UI tick may precede a newly received Bluetooth sample.
    val fresh=bpm?.takeIf{maxOf(now,SystemClock.elapsedRealtime())-it.second in 0..10_000}
    val connected by Live.sensor.connected.collectAsStateWithLifecycle()
    val displayStatus=if(connected&&fresh==null)"Verbunden · warte auf frischen Puls" else status
    CardBlock{Row(verticalAlignment=Alignment.CenterVertically){Icon(Icons.Outlined.FavoriteBorder,null,tint=Peach);Spacer(Modifier.width(12.dp));Column(Modifier.weight(1f)){Text("Fitbit Air",fontWeight=FontWeight.SemiBold);Text(displayStatus,color=Muted,fontSize=12.sp)}
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            val live=fresh!=null&&connected
            Box(Modifier.size(9.dp).background(if(live)Color(0xFF62D98B)else Muted.copy(alpha=.35f),CircleShape).semantics{contentDescription=if(live)"Live-Puls aktiv" else "Kein aktueller Live-Puls"})
            Text(fresh?.first?.toString()?:"—",fontSize=28.sp,color=Peach)
        }
    };OutlinedButton(onClick=onConnect,modifier=Modifier.fillMaxWidth()){Text("Pulssensor verbinden")}}
}
@Composable fun SensorDialog(onDismiss:()->Unit,onSelect:(SensorDevice)->Unit){
    val devices by Live.sensor.devices.collectAsStateWithLifecycle();val status by Live.sensor.status.collectAsStateWithLifecycle()
    val saved by Live.sensor.savedDevice.collectAsStateWithLifecycle();val scanStatus by Live.sensor.scanStatus.collectAsStateWithLifecycle()
    DisposableEffect(Unit){onDispose{Live.sensor.stopScan()}}
    AlertDialog(onDismissRequest=onDismiss,title={Text("Fitbit Air verbinden")},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text("In Google Health: Verbindungen → Fitbit Air → Herzfrequenz teilen → Starten. Anschließend hier auswählen und die Android-Pairingabfrage bestätigen.")
        Text(status,color=Lime)
        saved?.let{d->
            Text("Gespeichert: ${d.name}",fontWeight=FontWeight.SemiBold)
            OutlinedButton(onClick={onSelect(d)},modifier=Modifier.fillMaxWidth()){Text("Gespeicherten Sensor verbinden")}
            Text("Dieser Sensor bleibt auswählbar, auch wenn er gerade nicht in der Suche erscheint.",fontSize=12.sp,color=Muted)
            TextButton(onClick={Live.sensorOwnership.disconnect()}){Text("Sensor freigeben")}
        }
        if(scanStatus.isNotBlank())Text(scanStatus,fontSize=12.sp,color=Muted)
        devices.filter{it.address!=saved?.address}.forEach{d->OutlinedButton(onClick={onSelect(d)},modifier=Modifier.fillMaxWidth()){Text("${d.name} · ${d.address.takeLast(5)}")}}
        Text("Auf der Laufstartseite verbindet sich dein gespeicherter Sensor automatisch. Nach dem Lauf und außerhalb der App ohne Aufzeichnung wird die Verbindung freigegeben. Veraltete Pulswerte steuern das Coaching nicht.",fontSize=12.sp,color=Muted)
    }},confirmButton={TextButton(onClick=onDismiss){Text("Fertig")}},dismissButton={TextButton(onClick={Live.sensor.scan()}){Text("Erneut suchen")}})
}
@Composable internal fun ActiveScreen(snapshot:ActiveRunSnapshot,profile:Profile,history:List<Run> = emptyList(),onConnect:()->Unit){
    val run=snapshot.run ?: return
    if(snapshot.control==RunControl.OPEN_COMPLETION){CooldownScreen(run,snapshot);return}
    val context=LocalContext.current
    val paused=!snapshot.recording
    val resume=snapshot.control==RunControl.RESUME
    val canControl=snapshot.control==RunControl.PAUSE || resume
    val message by Live.message.collectAsStateWithLifecycle();val gps by Live.gps.collectAsStateWithLifecycle();val speed by Live.beltSpeed.collectAsStateWithLifecycle();val audio by Live.audioStatus.collectAsStateWithLifecycle()
    val grade by Live.beltGrade.collectAsStateWithLifecycle()
    var now by remember{mutableLongStateOf(System.currentTimeMillis())};LaunchedEffect(Unit){while(true){now=RunService.instance?.timeNow()?:System.currentTimeMillis();delay(1000)}}
    val hr=Metrics.freshHr(run.pulses,maxOf(now,RunService.instance?.timeNow()?:System.currentTimeMillis()))
    val treadmill = run.mode == RunMode.TREADMILL
    val session = run.sessionPlan
    val attempt = run.missionAttempts.lastOrNull()
    val active = attempt?.takeIf { it.state == MissionState.ACTIVE }
    val (phase, previous) = when {
        session == null -> {
            val phases = run.phases.ifEmpty { Training.fallback(run.workout) }
            val index = Training.phaseAt(phases, run.activeSeconds)
            phases.getOrNull(index) to phases.take(index).sumOf { it.duration }.toDouble()
        }
        run.activeSeconds < session.warmup -> Phase("Ankommen", session.warmup) to 0.0
        active?.id?.intense == true -> {
            val phases = active.id.phases(session.extraRepetitions)
            val step = phases.getOrNull(active.phase)
            step?.let { Phase(if (it.fast) "Tempo" else "Locker", it.seconds, it.fast) } to
                ((active.startedAt ?: run.activeSeconds) + phases.take(active.phase.coerceAtLeast(0)).sumOf { it.seconds })
        }
        else -> Phase(if (session.intense && attempt?.state?.terminal == true) "Locker auslaufen" else "Deine Runde", 0) to 0.0
    }
    fun command(action:String){context.startService(Intent(context,RunService::class.java).setAction(action))}
    Page{
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Eyebrow(if(snapshot.autoPaused)"AUTO-PAUSE" else if(paused)"PAUSE" else "LIVE · ${run.mode.label}",Lime);Text(run.workoutLabel(),color=Muted,fontSize=12.sp)}
        if (treadmill) {
            TreadmillMetrics(run, hr, speed, history)
            TreadmillTaskCard(run, paused, onSkip = { command(RunService.SKIP_MISSION) },
                onStart = { offer ->
                    context.startService(Intent(context, RunService::class.java).setAction(RunService.START_BELT_OFFER)
                        .putExtra(RunService.BELT_OFFER_MISSION, offer.mission.name)
                        .putExtra(RunService.BELT_OFFER_PACE, offer.pace))
                })
        } else {
            val cadence by Live.cadence.collectAsStateWithLifecycle()
            Column {
                Text(Metrics.km(run.meters),fontSize=84.sp,fontWeight=FontWeight.Medium,letterSpacing=(-4).sp)
                Text("Kilometer",color=Muted)
            }
            Row(Modifier.fillMaxWidth()) {
                Stat(Metrics.pace(if (paused) null else Metrics.outdoorPace(run)), "min/km · 20 s")
                Stat(Metrics.duration(run.activeSeconds), "aktive Zeit")
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Metric(hr?.toString() ?: "—", "Puls · bpm", Peach)
                    Metric(cadence?.takeUnless { paused }?.toString() ?: "—", "Schritte/min", Lime)
                }
            }
        }
        if (!treadmill) CardBlock{
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Eyebrow(phase?.name?:"Training abgeschlossen",Lime);Text(phase?.let{if(it.duration==0)"Offen" else Metrics.duration((previous+it.duration-run.activeSeconds).coerceAtLeast(0.0))}?:"✓",color=Lime)}
            if(phase!=null&&phase.duration>0)LinearProgressIndicator(progress={((run.activeSeconds-previous)/phase.duration).toFloat().coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth(),color=Lime,trackColor=Ink)
            Text(message,fontSize=18.sp,lineHeight=26.sp)
            if(hr==null)Text("Kein frischer, stabiler Puls · keine Aufforderung zur Temposteigerung",color=Peach,fontSize=12.sp)
            else Text("${pulseZoneLabel(hr, run.zoneBounds)} · ${session?.source?.label ?: if(profile.estimated)"geschätzte Grenzen" else "deine Grenzen"}",color=Muted,fontSize=12.sp)
        }
        if(treadmill){
            TreadmillControls(speed, grade, enabled = snapshot.canEditBelt,
                onSpeed = { RunService.instance?.speed(it) }, onSpeedStep = { RunService.instance?.adjustSpeed(it) }, onGrade = { RunService.instance?.grade(it) })
        }else{
            val hill = run.motion.lastOrNull()?.takeIf { run.activeSeconds - it.elapsed < 10 }?.grade
            Text(if (hill == null) gps else "$gps · Gelände ${"%+.0f".format(Locale.GERMANY, hill)} %",color=Muted,fontSize=12.sp)
            if(run.points.isNotEmpty()){
                RouteMap(run.points,profile.onlineMaps,Modifier.fillMaxWidth().height(210.dp).clip(RoundedCornerShape(20.dp)),followPosition=true,pulses=run.pulses,zoneBounds=run.zoneBounds)
                RouteZoneLegend()
            }
        }
        session?.takeUnless { treadmill }?.let { session ->
            CardBlock {
                Eyebrow(session.title,Lime)
                Text(attempt?.id?.title ?: session.missions.first().title,fontWeight=FontWeight.SemiBold)
                Text(attempt?.state?.label ?: if(run.activeSeconds<session.warmup) "Locker ankommen" else "Warte auf einen durchgehenden Abschnitt",color=Muted,fontSize=13.sp)
                if (attempt?.state == MissionState.ACTIVE) {
                    val distanceBased = attempt.id == MissionId.M01 || attempt.id == MissionId.M05
                    val done = if (distanceBased) run.meters - (attempt.startedMeters ?: run.meters)
                        else run.activeSeconds - (attempt.startedAt ?: run.activeSeconds)
                    val total = if (distanceBased) if (attempt.id == MissionId.M01) 1000 else 600
                        else if (attempt.id.intense) attempt.id.phases(session.extraRepetitions).sumOf { it.seconds } else attempt.id.seconds
                    LinearProgressIndicator(progress={ (done/total).toFloat().coerceIn(0f,1f) },modifier=Modifier.fillMaxWidth())
                }
                if (!treadmill) session.pulseTarget?.let { Text("${it.low}–${it.high} bpm · ${it.source.label}",color=Muted,fontSize=12.sp) }
                if(!paused && (attempt == null || !attempt.state.terminal))
                    TextButton(onClick={command(RunService.SKIP_MISSION)}){Text("Aufgabe überspringen")}
            }
        }
        if(snapshot.autoPaused)TextButton(onClick={command(RunService.PAUSE)}){Text("Pausiert bleiben · manuelle Pause")}
        Row(horizontalArrangement=Arrangement.spacedBy(12.dp)){
            OutlinedButton(onClick={command(if(resume)RunService.RESUME else RunService.PAUSE)},enabled=canControl,modifier=Modifier.weight(1f).height(56.dp)){Icon(if(resume)Icons.Outlined.PlayArrow else Icons.Outlined.Pause,null);Text(if(resume)"Weiter" else "Pause")}
            Button(onClick={command(RunService.REVIEW)},enabled=canControl,modifier=Modifier.weight(1f).height(56.dp)){Text("Beenden")}
        }
        Text(if(profile.audio)audio else "Audio ausgeschaltet",color=Muted,fontSize=12.sp)
        TextButton(onClick=onConnect){Text("Pulsverbindung prüfen")}
    }
    if(snapshot.control==RunControl.OPEN_REVIEW)FinishRunDialog(run,message,onSave={meters->
        context.startService(Intent(context,RunService::class.java).setAction(RunService.FINISH).apply{meters?.let{putExtra(RunService.FINISH_METERS,it)}})
    },onDiscard={command(RunService.DISCARD)},onContinue={command(RunService.CANCEL_REVIEW)})
}
@Composable fun FinishRunDialog(run:Run,message:String,onSave:(Double?)->Unit,onDiscard:()->Unit,onContinue:()->Unit){
    var distance by rememberSaveable(run.id){mutableStateOf("")}
    val treadmill=run.mode==RunMode.TREADMILL
    val km=distance.trim().replace(',','.').toDoubleOrNull()
    val valid=distance.isBlank()||(km!=null&&km.isFinite()&&km in .01..200.0)
    AlertDialog(onDismissRequest=onContinue,title={Text("Lauf beenden?")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Text("${Metrics.km(run.meters)} km${if(treadmill)" geschätzt" else ""} · ${Metrics.duration(run.activeSeconds)} aktive Zeit")
            Text("Die Aufzeichnung ist während dieser Auswahl pausiert.",color=Muted)
            Text("Nach dem Speichern messen wir bei erhöhtem Live-Puls noch 60 Sekunden deinen Cooldown. Laufzeit und Strecke bleiben dabei unverändert.",color=Muted,fontSize=12.sp)
            if(treadmill){
                Text("Welche Strecke zeigt dein Laufband? Leer lassen, um die Schätzung aus Tempo und aktiver Zeit zu übernehmen.")
                OutlinedTextField(distance,{distance=it},label={Text("Enddistanz am Laufband · km")},isError=!valid,singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),modifier=Modifier.fillMaxWidth())
                if(!valid)Text("Bitte 0,01 bis 200 km eingeben.",color=Peach)
            }
            Text("Nicht speichern verwirft diesen Lauf auch für den Verlauf und Health Connect.",fontSize=12.sp,color=Muted)
            if(message.startsWith("Abschließen fehlgeschlagen"))Text(message,color=Peach)
        }
    },confirmButton={Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(4.dp)){
        Button(onClick={onSave(if(treadmill&&distance.isNotBlank())km!!*1000 else null)},enabled=valid,modifier=Modifier.fillMaxWidth()){
            Text(if(treadmill&&distance.isBlank())"Schätzung speichern" else "Lauf speichern")
        }
        TextButton(onClick=onDiscard,modifier=Modifier.fillMaxWidth()){Text("Nicht speichern",color=Peach)}
        TextButton(onClick=onContinue,modifier=Modifier.fillMaxWidth()){Text("Zurück zum Lauf")}
    }})
}
@Composable internal fun CooldownScreen(run:Run,snapshot:ActiveRunSnapshot){
    val context=LocalContext.current
    val cooldown=snapshot.coolingDown
    val remaining=cooldown?.remaining
    val message by Live.message.collectAsStateWithLifecycle()
    val liveBpm by Live.bpm.collectAsStateWithLifecycle()
    var now by remember{mutableLongStateOf(SystemClock.elapsedRealtime())}
    LaunchedEffect(Unit){while(true){now=SystemClock.elapsedRealtime();delay(1000)}}
    val bpm=liveBpm?.takeIf{maxOf(now,SystemClock.elapsedRealtime())-it.second in 0..10_000}?.first
    Page{
        Heading(if(remaining!=null)"Dein Cooldown." else "Lauf abschließen.","${Metrics.km(run.distance)} km · ${Metrics.duration(run.activeSeconds)} aktive Zeit")
        if(remaining!=null){
            CardBlock{
                Eyebrow("Lauf gespeichert",Lime)
                Row(Modifier.fillMaxWidth()){Stat("${remaining}s","noch messen",Lime);Stat(bpm?.toString()?:"—","Puls · bpm",Peach)}
                LinearProgressIndicator(progress={1f-remaining/60f},modifier=Modifier.fillMaxWidth(),color=Lime,trackColor=Ink)
                Text("Die Messung läuft auch bei ausgeschaltetem Bildschirm weiter. Lass den Pulssensor verbunden.",color=Muted)
                if(bpm==null)Text("Warte auf frischen Puls. Ohne Endwert gibt es keinen Score.",color=Peach,fontSize=12.sp)
            }
            OutlinedButton(onClick={context.startService(Intent(context,RunService::class.java).setAction(RunService.STOP_COOLDOWN))},enabled=!cooldown.stopRequested,modifier=Modifier.fillMaxWidth()){
                Text("Cooldown vorzeitig beenden")
            }
        }else{
            if(snapshot.saving){CircularProgressIndicator(color=Lime);Text("Lauf wird abgeschlossen …",color=Muted)}
            else {
                val discard=(snapshot.phase as RunPhase.SaveFailed).discard
                Text(message,color=Peach)
                FullButton(if(discard)"Verwerfen erneut versuchen" else "Speichern erneut versuchen"){
                    val action=if(discard)RunService.DISCARD else RunService.FINISH
                    context.startService(Intent(context,RunService::class.java).setAction(action))
                }
            }
        }
        run.cooldown?.let{ cooldown ->
            CooldownResult(cooldown)
            if(remaining!=null) Text("Wie erholst du dich gerade?",fontSize=12.sp,color=Muted)
            if(remaining!=null) Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                listOf(RecoveryMethod.WALKING_SELF_REPORTED,RecoveryMethod.STANDING_SELF_REPORTED).forEach { method ->
                    FilterChip(selected=cooldown.recovery==method,onClick={RunService.instance?.recoveryMethod(method)},label={Text(method.label)})
                }
            }
        }
    }
}
@Composable fun CooldownResult(cooldown:Cooldown){
    CardBlock{
        Eyebrow("Cooldown · 60 Sekunden ab Speichern",Lime)
        Row(Modifier.fillMaxWidth()){
            Stat(cooldown.startBpm.toString(),"Puls am Start",Peach)
            Stat(cooldown.endBpm?.toString()?:"—","Puls nach 60 s",Peach)
        }
        when(cooldown.state){
            CooldownState.MEASURING->Text("Messung läuft …",color=Muted)
            CooldownState.INTERRUPTED->Text("Messung vorzeitig beendet oder unterbrochen. Kein 60-Sekunden-Score.",color=Muted)
            CooldownState.COMPLETE->{
                val drop=cooldown.dropBpm
                if(drop==null)Text("Zu wenige frische Pulswerte am Ende der Minute. Kein verlässlicher Score.",color=Muted)
                else Text(if(drop>=0)"Pulsabfall: $drop bpm" else "Pulsanstieg: ${-drop} bpm",fontSize=20.sp)
                cooldown.score?.let{Metric("$it / 100","persönlicher Cooldown-Score",Lime)}
                cooldown.restingRangeSeconds?.let{Text("Ruhepuls + 10 bpm für mindestens 3 Sekunden erreicht: nach $it Sekunden.",color=Muted,fontSize=12.sp)}
            }
        }
        Text(if(cooldown.restingHr==null)"Für einen persönlichen Score hinterlege deinen gemessenen Ruhepuls im Profil. Der Pulsabfall wird auch ohne Ruhepuls gespeichert."
            else "Ruhepuls: ${cooldown.restingHr} bpm. Der Score zeigt, wie viel Prozent des Abstands zum Ruhepuls in 60 Sekunden abgebaut wurden (0–100). Ein persönlicher Vergleichswert, keine medizinische Bewertung.",color=Muted,fontSize=12.sp)
    }
}
@Composable fun History(runs:List<Run>,onOpen:(Run)->Unit){Page{
    Heading("Deine Läufe.","Aufzeichnungen bleiben auf deinem Telefon.")
    if(runs.isEmpty())EmptyState(Icons.Outlined.Route,"Hier beginnt deine Geschichte","Nach deinem ersten Lauf findest du hier Strecke, Puls, Karte und deine Notizen.")
    else runs.groupBy{localDate(it.started).with(java.time.DayOfWeek.MONDAY)}.forEach{(week,items)->
        Eyebrow("Woche ab ${week.format(DateTimeFormatter.ofPattern("dd.MM."))} · ${Metrics.km(items.sumOf{it.distance})} km")
        items.forEach{r->RunRow(r){onOpen(r)}}
    }
}}
@Composable fun RunRow(run:Run,onOpen:()->Unit){CardBlock(Modifier.clickable(onClick=onOpen)){
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Eyebrow(run.mode.label);Icon(Icons.Outlined.NorthEast,null,tint=Lime,modifier=Modifier.size(18.dp))}
    Text(run.workoutLabel(),fontSize=19.sp,fontWeight=FontWeight.SemiBold);Text(dateText(run.started),color=Muted,fontSize=12.sp)
    Row(Modifier.fillMaxWidth()){Stat(Metrics.km(run.distance),"km",Lime);Stat(Metrics.pace(run.pace),"min/km");Stat(run.averageHr?.toString()?:"—","Ø bpm")}
    run.cooldown?.score?.let{Text("Cooldown $it / 100 · Pulsabfall ${run.cooldown.dropBpm} bpm",color=Muted,fontSize=12.sp)}
}}
@Composable fun EmptyState(icon:ImageVector,title:String,body:String){CardBlock{Icon(icon,null,tint=Lime,modifier=Modifier.size(36.dp));Text(title,fontSize=22.sp,fontWeight=FontWeight.SemiBold);Text(body,color=Muted,lineHeight=23.sp)}}
@Composable fun Field(label:String,value:String,onChange:(String)->Unit,numeric:Boolean=true){OutlinedTextField(value,onChange,label={Text(label)},modifier=Modifier.fillMaxWidth(),singleLine=true,shape=RoundedCornerShape(14.dp),keyboardOptions=KeyboardOptions(keyboardType=if(numeric)KeyboardType.Decimal else KeyboardType.Text))}

@Composable fun DetailScreen(run:Run,profile:Profile,onBack:()->Unit,onNotice:(String)->Unit,onCommunity:(()->Unit)?=null){
    val context=LocalContext.current;val scope=rememberCoroutineScope();val repo=context.repo()
    var edit by remember{mutableStateOf(false)};var remove by remember{mutableStateOf(false)};var busy by remember{mutableStateOf(false)}
    var km by remember(run.id){mutableStateOf(if(run.distance>0)"%.2f".format(Locale.GERMANY,run.distance/1000)else "")}
    var unusual by remember(run.id){ mutableStateOf(run.unusualConditions) }
    var confirmedStrides by remember(run.id) {
        mutableStateOf(run.missionAttempts.any { it.id==MissionId.M08 && it.state==MissionState.SUCCEEDED })
    }
    var note by remember(run.id){mutableStateOf(run.note)};var error by remember{mutableStateOf<String?>(null)}
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")){uri->if(uri!=null)scope.launch{runCatching{withContext(Dispatchers.IO){context.contentResolver.openOutputStream(uri)?.use{it.write(Codec.run(run).toString(2).toByteArray())}?:error("Datei nicht geöffnet")}}.onSuccess{onNotice("JSON-Datei exportiert. Diese Datei enthält unverschlüsselte Laufdaten.")}.onFailure{onNotice("Export fehlgeschlagen")}}}
    val gpx=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gpx+xml")){uri->if(uri!=null)scope.launch{runCatching{withContext(Dispatchers.IO){context.contentResolver.openOutputStream(uri)?.use{it.write(gpx(run).toByteArray())}?:error("Datei nicht geöffnet")}}.onSuccess{onNotice("GPS-Track exportiert")}.onFailure{onNotice("GPX-Export fehlgeschlagen")}}}
    Page{
        TextButton(onClick=onBack,contentPadding=PaddingValues(0.dp)){Icon(Icons.Outlined.ArrowBack,null);Spacer(Modifier.width(6.dp));Text("Alle Läufe")}
        Heading(run.workoutLabel(),dateText(run.started))
        if(run.recovered)Text("Unterbrochene Aufzeichnung gerettet. Werte reichen bis zum letzten Sicherungspunkt.",color=Peach)
        Row(Modifier.fillMaxWidth()){Stat(Metrics.km(run.distance),"Kilometer",Lime);Stat(Metrics.duration(run.activeSeconds),"aktive Zeit");Stat(Metrics.pace(run.pace),"Ø min/km")}
        if(run.mode==RunMode.TREADMILL)Text(if(run.correctedMeters==null)"Distanz aus eingegebenem Laufbandtempo geschätzt · Endwert bitte prüfen" else "Distanz manuell vom Laufband übernommen",color=Muted,fontSize=12.sp)
        if(run.points.isNotEmpty()){
            RouteMap(run.points,profile.onlineMaps,Modifier.fillMaxWidth().height(280.dp).clip(RoundedCornerShape(24.dp)),pulses=run.pulses,zoneBounds=run.zoneBounds)
            RouteZoneLegend()
            Text("© OpenStreetMap-Mitwirkende · Pausen und GPS-Lücken sind getrennte Abschnitte",color=Muted,fontSize=11.sp)
        }
        CardBlock{
            Eyebrow("Dein Pulsverlauf")
            Row(Modifier.fillMaxWidth()){Stat(run.averageHr?.toString()?:"—","Ø bpm",Peach);Stat(run.pulses.maxOfOrNull{it.bpm}?.toString()?:"—","höchster Messwert")}
            if(run.pulses.size>1)PulseChart(run)else Text("Kein Puls aufgezeichnet. Vor dem nächsten Lauf Fitbit Air verbinden.",color=Muted)
            val zones=Metrics.zoneSeconds(run);val known=zones.sum()
            if(known>0){
                Row(Modifier.fillMaxWidth().height(12.dp).clip(RoundedCornerShape(6.dp))){zones.forEachIndexed{i,v->if(v>0)Box(Modifier.weight(v.toFloat()).fillMaxHeight().background(ZoneColors[i]))}}
                zones.forEachIndexed{i,v->if(v>0)Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text(if(i==0)"Unter Zone 1" else "Zone $i",color=ZoneColors[i],fontSize=12.sp);Text("${Metrics.duration(v)} · ${(v/known*100).roundToInt()} %",fontSize=12.sp)}}
                Text("Pulsabdeckung: ${(known/run.activeSeconds*100).coerceIn(0.0,100.0).roundToInt()} % der aktiven Zeit. Lücken zählen nicht als Zone 1.",color=Muted,fontSize=11.sp)
            }
            if(run.estimatedZones)Text("Zonen beruhen auf einer Altersformel, nicht auf einem Leistungstest.",color=Muted,fontSize=11.sp)
        }
        run.cooldown?.let{CooldownResult(it)}
        CardBlock{
            Eyebrow("Trainer-Notiz")
            Text(run.coachReason.ifBlank{"Freier Lauf"},color=Muted,fontSize=13.sp)
            Text("Tagesform: ${Readiness.entries.firstOrNull{it.name==run.readiness}?.label?:"Unbekannt"}",color=Muted,fontSize=12.sp)
            if(run.coachMission.isNotBlank())Text(run.coachMission,color=Lime,fontSize=14.sp)
            if(run.coachOutcome.isNotBlank())Text(run.coachOutcome,color=Muted,fontSize=13.sp)
            Text(if(run.openEnded)if (run.mode == RunMode.TREADMILL) "Offener Lauf · du bestimmst das Ende" else "Offene Runde · du bestimmst das Ende" else "${(run.plannedSeconds?:run.phases.sumOf{it.duration})/60} Minuten geplant",color=Muted,fontSize=12.sp)
            run.coachEvents.filter{it.kind in setOf(CueKind.EFFORT,CueKind.RECOVERY,CueKind.PROGRESS)}.takeLast(3).forEach{
                Text("${Metrics.duration(it.elapsed)} · ${it.text}",color=Muted,fontSize=12.sp)
            }
        }
        run.summary?.let { summary -> RunSummaryCard(run, summary, profile) }
        if (onCommunity != null) ShareRunCard(run, context.community(), onCommunity)
        CardBlock{
            Eyebrow("Laufdetails")
            if(run.note.isNotBlank())Text(run.note,color=Muted)
            OutlinedButton(onClick={edit=true},modifier=Modifier.fillMaxWidth()){
                Text(if(run.mode==RunMode.TREADMILL)"Distanz & Notiz bearbeiten" else "Notiz bearbeiten")
            }
        }
        CardBlock{
            Eyebrow("Health Connect");Text(run.exportStatus,color=Muted,fontSize=13.sp)
            if(run.exportedRevision in 1 until run.revision)Text("Änderungen noch nicht geteilt",color=Peach,fontSize=12.sp)
            if(run.exportedRevision<run.revision)FullButton(if(busy)"Wird geteilt …" else if(profile.healthExport)"Übertragung erneut versuchen" else "In Health Connect speichern",enabled=!busy){busy=true;scope.launch{try{onNotice(HealthExporter(context).export(run))}finally{busy=false}}}
            Text("Andere Apps erhalten Zugriff nur mit deiner Freigabe in Health Connect.",color=Muted,fontSize=12.sp)
        }
        Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){OutlinedButton(onClick={export.launch("laufklar-${localDate(run.started)}.json")},modifier=Modifier.weight(1f)){Text("JSON exportieren")};if(run.points.isNotEmpty())OutlinedButton(onClick={gpx.launch("laufklar-${localDate(run.started)}.gpx")},modifier=Modifier.weight(1f)){Text("GPX exportieren")}}
        TextButton(onClick={remove=true}){Text("Lauf lokal löschen",color=Peach)}
    }
    if(edit)AlertDialog(onDismissRequest={edit=false},title={Text("Lauf ergänzen")},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)){
        if(run.mode==RunMode.TREADMILL)Field("Enddistanz am Laufband · km",km,{km=it})
        if(run.missionAttempts.any { it.id==MissionId.M08 && it.measuredFraction==1.0 &&
                    it.state in listOf(MissionState.PARTIAL,MissionState.SUCCEEDED) }) {
            Toggle("Steigerungen ausgeführt","Bestätigt deine Ausführung zusätzlich zu den Bewegungsdaten.",confirmedStrides,{confirmedStrides=it})
        }
        Toggle("Ungewöhnliche Bedingungen","Zum Beispiel starke Wärme, Wind oder ungewohntes Gelände.",unusual,{unusual=it})
        Field("Notiz: Wetter, Steigung, Tagesform …",note,{note=it},false);error?.let{Text(it,color=Peach)}
    }},confirmButton={TextButton(onClick={
        val distance=km.replace(',','.').toDoubleOrNull()
        when{run.mode==RunMode.TREADMILL&&(distance==null||!distance.isFinite()||distance !in .01..200.0)->error="Bitte 0,01 bis 200 km eingeben."
            else->scope.launch {
                val edits = RunEdits(if (run.mode == RunMode.TREADMILL) distance!! * 1000 else null,
                    note, unusual, confirmedStrides)
                val refreshed = try {
                    repo.editRun(run.id, edits)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    error = "Die Änderungen konnten nicht gespeichert werden."
                    return@launch
                }
                edit = false
                if (refreshed != null && repo.profile.value.healthExport) onNotice(HealthExporter(context).export(refreshed))
            }
        }
    }){Text("Speichern")}},dismissButton={TextButton(onClick={edit=false}){Text("Abbrechen")}})
    if(remove)AlertDialog(onDismissRequest={remove=false},title={Text("Lauf lokal löschen?")},text={Text("Die lokale Aufzeichnung wird entfernt. Community-Freigaben kannst du unter Community → Meine Freigaben zurückziehen. Health-Connect-Einträge und exportierte Dateien verwaltest du in den jeweiligen Apps.")},confirmButton={TextButton(onClick={scope.launch{repo.delete(run);remove=false;onBack()}}){Text("Lokal löschen",color=Peach)}},dismissButton={TextButton(onClick={remove=false}){Text("Behalten")}})
}
fun gpx(run:Run):String=buildString{
    append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><gpx version=\"1.1\" creator=\"Laufklar\" xmlns=\"http://www.topografix.com/GPX/1/1\"><trk><name>Laufklar</name>")
    run.points.groupBy{it.segment}.values.forEach{part->append("<trkseg>");part.forEach{append("<trkpt lat=\"${it.lat}\" lon=\"${it.lon}\"><time>${Instant.ofEpochMilli(it.time)}</time></trkpt>")};append("</trkseg>")};append("</trk></gpx>")
}
@Composable fun PulseChart(run:Run){
    val minHr=(run.pulses.minOf{it.bpm}-10).coerceAtLeast(30);val maxHr=run.pulses.maxOf{it.bpm}+10
    Canvas(Modifier.fillMaxWidth().height(120.dp)){
        repeat(3){n->val y=size.height*n/2;drawLine(Muted.copy(alpha=.12f),Offset(0f,y),Offset(size.width,y))}
        val path=Path();var previous:Pulse?=null
        run.pulses.forEach{p->val x=(p.elapsed/run.activeSeconds.coerceAtLeast(1.0)*size.width).toFloat();val y=size.height*(1-(p.bpm-minHr).toFloat()/(maxHr-minHr));if(previous==null||p.time-previous!!.time>10_000)path.moveTo(x,y)else path.lineTo(x,y);previous=p}
        drawPath(path,Peach,style=Stroke(width=2.dp.toPx()))
        fun mark(seconds: Double, color: Color) {
            val x=(seconds/run.activeSeconds.coerceAtLeast(1.0)*size.width).toFloat().coerceIn(0f,size.width)
            drawLine(color,Offset(x,0f),Offset(x,size.height),strokeWidth=1.dp.toPx())
        }
        run.sessionPlan?.let { mark(it.warmup.toDouble(),Muted.copy(alpha=.6f)) }
        run.missionAttempts.forEach { attempt ->
            attempt.startedAt?.let { mark(it,Lime.copy(alpha=.6f)) }
            attempt.endedAt?.let { mark(it,Lime.copy(alpha=.6f)) }
        }
        run.pauses.forEach { pause -> run.pulses.lastOrNull { it.time<=pause.from }?.let { mark(it.elapsed,Muted) } }
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("Skala $minHr–$maxHr bpm",color=Muted,fontSize=11.sp);Text("${Metrics.duration(run.activeSeconds)} min",color=Muted,fontSize=11.sp)}
    if(run.sessionPlan!=null) Text("Graue Marken: Aufwärmende und Pausen · grüne Marken: Aufgaben · Cooldown separat",color=Muted,fontSize=11.sp)
}


@Composable
private fun RunSummaryCard(run: Run, summary: RunSummary, profile: Profile) {
    val context = LocalContext.current
    val speech = remember(context, profile.offlineVoice) { AudioCoach(context, profile.offlineVoice) }
    DisposableEffect(speech) { onDispose { speech.close() } }
    LaunchedEffect(speech, profile.audio) {
        if (!profile.audio) {
            speech.stop()
            RunService.instance?.stopSummaryAudio()
        }
    }
    val runs by context.repo().runs.collectAsStateWithLifecycle()
    val reference = summary.comparison?.let { result -> runs.any { it.id == result.referenceId } } == true
    CardBlock {
        Eyebrow("Dein Lauf im Rückblick",Lime)
        Text("${Metrics.km(summary.distance)} km · ${Metrics.duration(summary.activeSeconds)} aktiv · ${Metrics.duration(summary.totalSeconds)} gesamt")
        val average = if (run.mode == RunMode.TREADMILL) BeltSpeed.text(run.pace) else "${Metrics.pace(run.pace)} min/km"
        average?.let { Text("Ø $it", color = Muted, fontSize = 13.sp) }
        run.missionAttempts.filter { it.state.terminal }.forEach { attempt ->
            Text("${attempt.id.title} · ${attempt.state.label}",color=if(attempt.state==MissionState.SUCCEEDED)Lime else Cream)
            Text(attempt.result,color=Muted,fontSize=13.sp)
        }
        if (run.mode != RunMode.TREADMILL) summary.comparison?.let { comparison ->
            Text("Vergleich vom ${dateText(comparison.referenceDate)}",fontWeight=FontWeight.SemiBold)
            Text(comparison.text(),color=Muted,fontSize=13.sp)
            Text("Pace ${Metrics.pace(comparison.previousPace)} → ${Metrics.pace(comparison.pace)} min/km · Puls ${comparison.previousHr.roundToInt()} → ${comparison.hr.roundToInt()} bpm",fontSize=13.sp)
            Text("Vorherige Runde: ${Metrics.km(comparison.referenceDistance)} km · ${Metrics.duration(comparison.referenceActiveSeconds)} aktiv · ${Metrics.duration(comparison.referenceTotalSeconds)} gesamt" +
                if(comparison.sameFullRoute) " · gleiche Runde" else " · Vergleich nur auf den passenden Abschnitten",
                color=Muted,fontSize=12.sp)
            if(!reference) Text("Gespeicherter Vergleich. Der Referenzlauf ist nicht mehr im Verlauf.",color=Muted,fontSize=12.sp)
            else if(runs.any { it.id==comparison.referenceId && it.revision!=comparison.referenceRevision }) Text("Historischer Vergleich. Die Referenz wurde seither bearbeitet.",color=Muted,fontSize=12.sp)
            else if(summary.favorableRuns>=2) Text("Wiederholt günstige Werte gegenüber drei passenden Läufen.",color=Lime,fontSize=12.sp)
        } ?: Text(summary.comparisonReason,color=Muted,fontSize=13.sp)
        if(run.mode != RunMode.TREADMILL && summary.lastRound != null && summary.lastRound.id != summary.comparison?.referenceId) {
            val last = summary.lastRound
            Text("Letzter Lauf vom ${dateText(last.date)} · ${Metrics.km(last.distance)} km · ${Metrics.duration(last.active)} aktiv · ${Metrics.duration(last.total)} gesamt",
                fontSize=12.sp,color=Muted)
        }
        if (run.mode == RunMode.TREADMILL) {
            PersonalBenchmark(run, runs)
            BeltSummaryCards(summary, runs)
        }
        summary.cooldownDrop?.let { drop ->
            Text("Pulsänderung nach 60 Sekunden: ${if(drop>0) "−$drop" else "+${-drop}"} bpm · ${summary.recovery.label}",color=Muted,fontSize=13.sp)
        }
        summary.cooldownComparison?.let { prior ->
            Text("Pulsabfall bei gleicher Erholungsart zuletzt ${prior.dropBpm} bpm am ${dateText(prior.date)}.",fontSize=12.sp,color=Muted)
        }
        Text(summary.next)
        if(summary.speech==SummarySpeech.ATTEMPTED && RunService.instance!=null) TextButton(onClick={RunService.instance?.stopSummaryAudio()}){Text("Ansage stoppen")}
        OutlinedButton(onClick={
            RunService.instance?.stopSummaryAudio()
            speech.stop()
            speech.speak(summary.audio)
        }){Text("Zusammenfassung anhören")}
    }
}
