package land.otter.reeler

import android.content.Context
import android.content.Intent
import android.graphics.Point
import android.view.WindowManager
import java.util.concurrent.CompletableFuture
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.PowerManager
import android.app.KeyguardManager
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Core executor owns all state; workers do bounded I/O. Generation checks
 * prevent stale physical actions after maintenance or activity changes. */
internal class Station(
    private val context: Context, private val executor: ScheduledExecutorService,
    private val root: RootAccess, private val config: () -> Config, private val rootOk: () -> Boolean,
    private val persist: (Config) -> Unit, private val changed: () -> Unit,
    private val event: (String, Boolean) -> Unit,
    private val announce: (String) -> Unit,
    private val booth:PhotoBoothRuntime,
    private val audience:()->Audience
) {
    private val scanner = Executors.newSingleThreadExecutor()
    private val worker = Executors.newSingleThreadExecutor()
    private val desktopWorker = Executors.newSingleThreadExecutor()
    private var desktopBusy=false
    private val driver = ControllerDriver(root)
    private val externalRuntime=ExternalActivityRuntime(root)
    private fun runtime(profile:ActivityProfile):ActivityRuntime=when(profile.kind){
        ActivityKind.EXTERNAL->externalRuntime
        ActivityKind.PHOTO_BOOTH->booth
    }
    private val power = context.getSystemService(PowerManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "reeler:controller").apply { setReferenceCounted(false) }
    private var tone: ToneGenerator? = null
    private var hidInventory = emptyList<ControllerDevice>()
    private val inventory get()=hidInventory+ble.devices()
    private var inventoryKnown = false
    private var inventoryError: String? = null
    private var scanning = false
    private var nextScan = 0L
    private data class Slot(val device: ControllerDevice, val token: Long, val start: Long,
                            var capture: ControllerDriver.Capture? = null, var ready: Boolean = false)
    private val captures = mutableMapOf<String, Slot>()
    private var captureToken = 0L
    private val retryAfter = mutableMapOf<String, Long>()
    private data class Learning(val control: Control, val device: String, val until: Long)
    private var learning: Learning? = null
    private var testUntil = 0L
    private var lastTest: String? = null
    private var learnStatus = "Choose a dedicated controller and learn three buttons."
    private var status = "Configure the controller to begin"
    var maintenance = true
        private set
    private var initialized = false
    private val cycle=DisplayCycle()
    @Volatile private var displayIntent=0L
    private val displayCommandLock=Any()
    private var remoteUntil=0L
    private var nextProbe = 0L
    private var nextSleep = 0L
    private val presses = PressGate()
    private val pending get() = presses.pending
    private var wasEnabled = false
    private var workerBusy = false
    @Volatile private var epoch = 0L
    @Volatile private var closed = false
    @Volatile private var updateSuspended=false
    private val ready get()=cycle.ready
    private var accepted = 0L
    private var dispatched = 0L
    private val inputOverflow=AtomicLong()
    private var lastAction:JSONObject?=null
    private fun bleTargets()=(config().bindings.values.map { it.device }+listOfNotNull(learning?.device)).filter(BleProtocol::isNative).toSet()
    private val ble=NativeBleController(context,executor,::bleTargets,{ (if(power.isInteractive)BleProtocol.AWAKE else 0) or
        (if(maintenance)BleProtocol.MAINTENANCE else 0) or (if(ready&&enabled())BleProtocol.READY else 0) },{epoch},::physical,changed,{observeDisplay(now())})
    private fun controlActive(id:String)=if(BleProtocol.isNative(id))ble.online(id)&&(controllerEnabled()||testUntil>now()||learning?.device==id) else captures[id]?.ready==true
    private val missingSince = mutableMapOf<String, Long>()
    private val missingReported = mutableSetOf<String>()
    private var lastFailure: String? = null
    private val actionFailures=mutableMapOf<Control,String>()
    private val recoveryNotice=RecoveryNotice()
    private fun now() = SystemClock.elapsedRealtime()
    private val emptyProfile = ActivityProfile("unconfigured","No activity","",false)
    private fun mode() = config().profiles.firstOrNull { it.id == config().activity } ?: emptyProfile
    private data class AppChoice(val packageId: String,val label: String)
    private var applications = emptyList<AppChoice>()
    private var nextAppScan = 0L
    private var startupPending = true
    private var chatRequested: String? = null
    private var setupStatus = ""
    private var setupProfile = ""
    @Volatile private var video:RootAccess.VideoStream?=null
    @Suppress("DEPRECATION")
    private fun screenSize()=Point().also { context.getSystemService(WindowManager::class.java).defaultDisplay.getRealSize(it) }
    @Synchronized fun openVideo(fallback:Boolean=false):RootAccess.VideoStream {
        check(!closed&&!updateSuspended&&rootOk()) { "Phone screen unavailable during update or without root" }
        check(power.isInteractive) { "Display asleep. Use Wake screen." }
        video?.close()
        val size=screenSize()
        return root.startVideo(size.x,size.y,fallback).also {
            if(closed||updateSuspended||!rootOk()||!power.isInteractive){it.close();error("Phone screen became unavailable")}
            video=it
        }
    }
    private fun setupBusy()=workerBusy
    private fun refreshApps() {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val pm = context.packageManager
        applications = pm.queryIntentActivities(intent,0)
            .filter { it.activityInfo.packageName != context.packageName && it.activityInfo.enabled && it.activityInfo.applicationInfo.enabled }
            .map { AppChoice(it.activityInfo.packageName,it.loadLabel(pm).toString()) }
            .distinctBy { it.packageId }.sortedBy { it.label.lowercase(java.util.Locale.ROOT) }
        nextAppScan = now()+10000
    }
    private fun installed(m: ActivityProfile) = if(m.kind==ActivityKind.PHOTO_BOOTH)booth.hasCamera(m.photo.camera) else m.packageId.isNotEmpty() && applications.any { it.packageId == m.packageId }
    private fun hasActions(m:ActivityProfile)=m.kind==ActivityKind.PHOTO_BOOTH || m.buttons.values.any { steps->steps.any { it.kind!=StepKind.WAIT } }
    private fun available(m: ActivityProfile) = availabilityReason(m)==null
    private fun availabilityReason(m:ActivityProfile):String?=when {
        !m.enabled -> "Disabled by the operator"
        !installed(m) -> if(m.kind==ActivityKind.PHOTO_BOOTH)"Selected camera unavailable" else "App not installed"
        m.kind==ActivityKind.PHOTO_BOOTH && !booth.permissionGranted() -> "Waiting for automatic camera permission setup"
        !hasActions(m) -> "No button actions configured"
        else -> null
    }
    private fun activities()=config().profiles.map { ChatActivity(it,available(it),availabilityReason(it).orEmpty()) }
    private fun blocker():String?=when {
        !rootOk() -> "Root unavailable; operator must check root"
        mode().kind==ActivityKind.EXTERNAL && MediaAccess.connected==null -> "Accessibility service disconnected; waiting for automatic setup"
        config().bindings.size!=Control.entries.size -> "Controller setup incomplete"
        else -> availabilityReason(mode())
    }
    fun modes()=ChatPresentation.modes(config().command,activities(),mode().id)
    private fun activeControls()=config().bindings.values.count { controlActive(it.device) }
    fun chatStatus():String {
        val m=mode()
        val state=when {
            maintenance -> "Paused for maintenance. Operator must press Resume appliance."+ (lastFailure?.let { " Last problem: $it" } ?: "")
            blocker()!=null -> "Unavailable: ${blocker()}"
            !power.isInteractive -> "Asleep. Press a physical button to wake."
            ready && activeControls()==3 -> "Ready. Use the physical buttons."
            ready -> "App ready, but not all physical controls are active."
            else -> status
        }
        return "${m.title}: $state (${activeControls()}/3 physical controls active)"
    }
    fun chatHelp()=ChatPresentation.help(config().command,activities(),config().attention.beacon)
    private fun finishChatRequest(message:String):Boolean {
        if(chatRequested!=mode().id)return false
        chatRequested=null;announce(message);return true
    }
    fun title() = mode().title
    private val attention=AttentionCycle()
    val attentionActive get()=attention.run!=null
    fun canRestoreConfig()=maintenance&&!setupBusy()&&!desktopBusy&&video?.active!=true&&booth.canCapture()
    private fun idleMillis()=(mode().idleSeconds.takeIf { it>0 } ?: config().idleSeconds)*1000L
    private fun remoteViewing(t:Long)=desktopBusy||video?.active==true||t<remoteUntil
    private fun displayHeld(t:Long)=remoteViewing(t)||!booth.canCapture()||booth.countdownActive
    fun phoneOverlay():PhoneOverlay {
        val t=now();val c=config()
        val remote=remoteViewing(t)
        val run=attention.run
        if(run!=null&&power.isInteractive&&!keyguard.isKeyguardLocked&&!remote){
            val message=if(run.kind==AttentionKind.BEACON)if(run.settings.screen)"HERE!" else null else {
                val a=audience()
                val prompts=buildList {
                    add("Drive\nover!")
                    add("Press a\nbutton")
                    add("Chat:\n${c.command}")
                    c.profiles.filter { it.enabled }.forEach { add(it.title) }
                    if(a.connected&&a.undockedDrivers>0)add("${a.undockedDrivers}\ndriving")
                    if(a.objective.isNotBlank())add(a.objective)
                }
                prompts[((t-run.start)/3000L%prompts.size).toInt()]
            }
            return PhoneOverlay(false,message,run)
        }
        val presentation=if(updateSuspended||!controllerEnabled()||keyguard.isKeyguardLocked)null else
            cycle.presentation(t,idleMillis(),power.isInteractive,displayHeld(t)||pending!=null,remote,c.command)
        return PhoneOverlay(maintenance,presentation)
    }
    private fun startAttention(kind:AttentionKind,t:Long):Boolean {
        if(!enabled()||workerBusy||remoteViewing(t)||pending!=null||!booth.canCapture()||booth.countdownActive||MediaAccess.connected==null)return false
        val s=config().attention
        if(!attention.start(kind,t,!power.isInteractive,s))return false
        if(mode().kind==ActivityKind.PHOTO_BOOTH){booth.deactivate();startupPending=true;cycle.preparing()}
        presses.reset();displayIntent++
        if(!power.isInteractive||keyguard.isKeyguardLocked){
            cycle.wake(t)
            job({allowed->val result=wakeForActivity(allowed,true);MediaResult(Surface.UNKNOWN,result.message,completed=result.ok)},
                {result->if(result.completed)cycle.preparing() else {attention.stop();cycle.failed(now(),true);event("Attention wake failed: ${result.message}",false)}})
        }
        changed()
        return true
    }
    fun beacon():String=if(startAttention(AttentionKind.BEACON,now()))"Beacon started for ${config().attention.beaconSeconds} seconds." else "Beacon unavailable or cooling down."
    private fun finishAttention(t:Long,interacted:Boolean){
        val run=attention.stop() ?: return
        if(!interacted&&run.wasAsleep)cycle.expireIdle(t,idleMillis()) else cycle.touch(t)
        nextProbe=0
        attention.defer(t,config().attention)
        changed()
    }
    fun saveProfile(profile: ActivityProfile,previousId: String) {
        check(maintenance && !setupBusy()) { "Enter maintenance and finish the current setup operation first" }
        val old=config()
        check(previousId.isEmpty() || old.profiles.any { it.id == previousId }) { "Activity no longer exists" }
        check(old.profiles.none { it.id == profile.id && it.id != previousId }) { "Chat command already in use" }
        check(profile.id!="beacon"||previousId=="beacon") { "Beacon is a built-in chat command" }
        check(previousId.isNotEmpty() || old.profiles.size < 24) { "At most 24 activities" }
        check(profile.packageId.isEmpty() || profile.packageId != context.packageName) { "Reeler itself cannot be an external activity" }
        check(!profile.enabled || hasActions(profile)) { "Teach at least one physical button before enabling" }
        val profiles = if(previousId.isEmpty()) old.profiles + profile else old.profiles.map { if(it.id == previousId) profile else it }
        val selected = if(old.activity == previousId || old.activity.isEmpty()) profile.id else old.activity
        persist(old.copy(profiles=profiles,activity=selected,armed=old.armed && profiles.any { it.id==selected && it.enabled }))
        cancel(); setupStatus="Activity saved"; setupProfile=profile.id; changed()
    }
    fun deleteProfile(id: String) {
        check(maintenance && !setupBusy()) { "Enter maintenance and finish the current setup operation first" }
        val old=config()
        check(old.profiles.any { it.id==id }) { "Activity no longer exists" }
        val profiles=old.profiles.filterNot { it.id==id }
        persist(old.copy(profiles=profiles,activity=if(old.activity==id) profiles.firstOrNull()?.id.orEmpty() else old.activity,
            armed=old.armed && old.activity!=id))
        cancel(); setupStatus="Activity removed"; setupProfile=""; changed()
    }
    private fun wakeForActivity(allowed:()->Boolean,force:Boolean=false):RootAccess.Result {
        if(!allowed())return RootAccess.Result(false,"Cancelled")
        val result=synchronized(displayCommandLock){
            if(!allowed())RootAccess.Result(false,"Cancelled")
            else if(power.isInteractive&&!force)RootAccess.Result(true,"Already awake") else root.screen(true)
        }
        if(!result.ok)return result
        val deadline=now()+3000
        while(allowed()&&!power.isInteractive&&now()<deadline)Thread.sleep(100)
        if(!allowed()||!power.isInteractive)return RootAccess.Result(false,"Display did not wake")
        if(keyguard.isKeyguardLocked){
            if(keyguard.isDeviceSecure)return RootAccess.Result(false,"Unlock the phone manually; a secure screen lock is enabled")
            val dismiss=root.dismissKeyguard()
            if(!dismiss.ok)return dismiss
            val unlockDeadline=now()+3000
            while(allowed()&&keyguard.isKeyguardLocked&&now()<unlockDeadline)Thread.sleep(100)
            if(keyguard.isKeyguardLocked)return RootAccess.Result(false,"The lock screen is still visible; check the phone")
        }
        // Android's interactive flag may change before its accessibility
        // window and display have resumed. Do not probe during that transition.
        Thread.sleep(350)
        return RootAccess.Result(allowed(),if(allowed())"Awake" else "Cancelled")
    }
    private fun prepare(profile:ActivityProfile,needsStartup:Boolean,explicitTest:Boolean,allowed:()->Boolean,forceWake:Boolean=false):Preparation {
        val runtime=runtime(profile)
        return ActivityStartup({power.isInteractive&&!keyguard.isKeyguardLocked},{wakeForActivity(allowed,forceWake)},
            { p->runtime.launch(p,explicitTest,allowed) },runtime::probe,runtime::navigate,::now,{Thread.sleep(it)})
            .prepare(profile,needsStartup,explicitTest,forceWake,allowed)
    }
    fun setup(id: String, operation: String) {
        check(maintenance && rootOk()) { "Enter maintenance and grant root first" }
        check(!workerBusy) { "Another activity operation is in progress" }
        refreshApps()
        val profile=config().profiles.firstOrNull { it.id==id } ?: error("Activity not found")
        check(installed(profile)) { "Choose an installed app or available camera first" }
        val activityRuntime=runtime(profile)
        if(profile.kind==ActivityKind.EXTERNAL && operation!="openApp")check(MediaAccess.connected!=null) { "Media accessibility service is not connected" }
        setupProfile=id; setupStatus="Working…"
        job({ allowed ->
            when(operation) {
                "openApp" -> {
                    if(!power.isInteractive && allowed()) root.screen(true)
                    val result=if(allowed()) activityRuntime.launch(profile,true,allowed) else RootAccess.Result(false,"Cancelled")
                    MediaResult(Surface.UNKNOWN,if(result.ok) "Launch requested; check the phone screen" else result.message)
                }
                "checkActivity" -> activityRuntime.probe(profile)
                "testStartup" -> prepare(profile,true,true,allowed).result
                else -> error("Unknown setup operation")
            }
        },{ result -> setupStatus=result.message })
        changed()
    }
    /** Interactive Android desktop is independent of the appliance activity.
     * Teaching, profile setup and action tests still require maintenance. */
    fun desktop(j:JSONObject,result:CompletableFuture<JSONObject>) {
        check(rootOk()) { "Grant root to use the phone screen" }
        val operation=j.getString("operation")
        val direct=operation in setOf("gesture","desktopKey","wake","text")
        if(direct)check(!desktopBusy) { "Another remote input is in progress" }
        else {
            check(maintenance) { "Enter maintenance to teach or test activity actions" }
            check(!workerBusy) { "Phone is busy with another operation" }
            check(learning==null && testUntil<=now()) { "Finish controller learning or testing first" }
        }
        val localTeach=operation in setOf("teachPhysical","readyPhysical","testAction","testStartup") && j.optBoolean("localEditor",false)
        val packageId=j.optString("packageId","")
        val selected=if(packageId.isNotBlank() && operation !in setOf("gesture","desktopKey","wake","text")) {
            if(now()>=nextAppScan || applications.none { it.packageId==packageId })refreshApps()
            val app=applications.firstOrNull { it.packageId==packageId } ?: error("Select an installed app")
            ActivityProfile("teaching",app.label.take(60).ifBlank { app.packageId.take(60) },app.packageId)
        } else null
        val gesture=if(operation in setOf("gesture","teach","readyTarget","inspectElements")) {
            val stream=video
            check(stream!=null && stream.active && j.optInt("stream",-1)==stream.token) { "Phone video disconnected. Wait for the preview to reconnect." }
            val size=screenSize()
            check(size.x==stream.width && size.y==stream.height) {
                stream.close()
                "Display orientation changed. Wait for the preview to reconnect."
            }
            ScreenGesture.parse(j,stream.width,stream.height)
        } else null
        if(direct)remoteInteraction(now(),operation=="wake")
        val token=epoch
        if(direct)desktopBusy=true else workerBusy=true
        (if(direct)desktopWorker else worker).execute {
            val allowed={ !closed && (if(direct)root.alive else epoch==token) }
            val response=runCatching {
                check(allowed()) { "Maintenance ended" }
                if(localTeach && operation!="testStartup") {
                    val app=selected ?: error("Choose an app")
                    val service=MediaAccess.connected ?: error("Media accessibility service is not connected")
                    if(!power.isInteractive) { val wake=root.screen(true);check(wake.ok){wake.message};Thread.sleep(400) }
                    if(service.probe(app).surface !in setOf(Surface.READY,Surface.HOME)) {
                        val launch=root.launch(app);check(launch.ok){launch.message};Thread.sleep(400)
                    }
                }
                when(operation) {
                    "wake" -> {
                        val awake=wakeForActivity(allowed,true);check(awake.ok){awake.message}; JSONObject().put("message","Display wake requested")
                    }
                    "openApp" -> {
                        val app=selected ?: error("Choose an installed app first")
                        if(!power.isInteractive) { val wake=root.screen(true); check(wake.ok){wake.message}; Thread.sleep(400) }
                        check(allowed()) { "Maintenance ended" }
                        val r=root.launch(app); check(r.ok) { r.message }
                        val service=MediaAccess.connected
                        if(service!=null){
                            var visible=false
                            for(i in 0 until 10){
                                if(!allowed()) error("Maintenance ended")
                                if(service.probe(app).surface in setOf(Surface.READY,Surface.HOME)) { visible=true; break }
                                Thread.sleep(200)
                            }
                            // Human login or permission prompts may legitimately be present.
                            JSONObject().put("message",if(visible) "App opened" else "Launch requested; check the phone screen")
                        } else JSONObject().put("message","Launch requested; check the phone screen")
                    }
                    "desktopKey" -> {
                        val code=j.getInt("key")
                        require(code in setOf(3,4,187))
                        val r=root.desktopKey(code); check(r.ok){r.message}
                        JSONObject().put("message","Navigation sent")
                    }
                    "text" -> {
                        val service=MediaAccess.connected ?: error("Media accessibility service is not connected")
                        val text=j.getString("text")
                        require(text.length in 1..512 && text.none { it.isISOControl() }) { "Enter up to 512 characters" }
                        check(service.enterText(text,allowed)) { "Tap an editable text field on the phone first" }
                        JSONObject().put("message","Text entered")
                    }
                    "teachKey" -> {
                        val service=MediaAccess.connected ?: error("Media accessibility service is not connected")
                        val app=selected ?: error("Choose an app")
                        val step=ActionStep(StepKind.KEY,key=j.getInt("key"))
                        val run=service.runSequence(app,listOf(step),root,allowed)
                        check(run.completed && run.dispatched) { run.message }
                        JSONObject().put("step",step.json()).put("message","Key demonstrated")
                    }
                    "gesture" -> {
                        val g=gesture ?: error("Missing gesture")
                        val service=MediaAccess.connected
                        if(service!=null)check(service.dispatchTouch(g,allowed)) { "Android did not complete the gesture" }
                        else {
                            val r=if(g.swipe) root.swipe(g.x,g.y,g.toX,g.toY,g.duration) else root.tap(g.x,g.y)
                            check(r.ok){r.message}
                        }
                        JSONObject().put("message",if(g.swipe) "Swipe sent" else "Tap sent")
                    }
                    "inspectElements" -> {
                        val service=MediaAccess.connected ?: error("Enable Rover Reeler in Android Accessibility settings to select elements")
                        val app=selected ?: error("Choose an app")
                        val g=gesture ?: error("Missing point")
                        val size=screenSize()
                        val elements=service.inspectElements(app,g,size.x,size.y,j.optBoolean("ready",false))
                        JSONObject().put("elements",elements).put("message",if(elements.length()==0) "No accessible element here. Try another control or choose a position tap." else "Choose the element to record")
                    }
                    "readyTarget","readyPhysical" -> {
                        val service=MediaAccess.connected ?: error("Media accessibility service is not connected")
                        val app=selected ?: error("Choose an app")
                        val point=if(operation=="readyPhysical")service.capturePhysicalGesture(app,allowed,localTeach) else gesture ?: error("Missing point")
                        check(!point.swipe) { "Tap one distinctive control to identify the ready screen" }
                        val target=service.teachReady(app,point)
                        JSONObject().put("target",target).put("message","Ready screen learned")
                    }
                    "testStartup" -> {
                        val service=MediaAccess.connected ?: error("Media accessibility service is not connected")
                        val app=(selected ?: error("Choose an app")).copy(
                            readyTarget=j.optString("readyTarget"),startup=ActionStep.sequence(j.optJSONArray("steps")))
                        val result=prepare(app,true,true,allowed)
                        check(result.ready) { result.result.message }
                        if(localTeach)Thread.sleep(1600)
                        JSONObject().put("message","Startup successful: "+result.result.message)
                    }
                    "testAction" -> {
                        val service=MediaAccess.connected ?: error("Media accessibility service is not connected")
                        val app=selected ?: error("Choose an app")
                        val steps=ActionStep.sequence(j.getJSONArray("steps"))
                        check(steps.isNotEmpty()) { "Add an action first" }
                        if(localTeach)service.confirmOnPhone(app,allowed,"Run test")
                        val run=service.runSequence(app,ActionStep.interactive(steps),root,allowed)
                        if(localTeach)Thread.sleep(1600)
                        check(run.completed && run.dispatched) { run.message }
                        JSONObject().put("message","Test action completed")
                    }
                    "teach", "teachPhysical" -> {
                        val service=MediaAccess.connected ?: error("Media accessibility service is not connected")
                        val app=selected ?: error("Choose an app")
                        val demonstrated=if(operation=="teachPhysical") service.capturePhysicalGesture(app,allowed,localTeach)
                            else gesture ?: error("Missing gesture")
                        val step=service.teachGesture(app,demonstrated,j.optBoolean("semantic",true))
                        val run=service.runSequence(app,listOf(step),root,allowed)
                        check(run.completed && run.dispatched) { run.message }
                        JSONObject().put("step",step.json()).put("message","Action demonstrated")
                    }
                    else -> error("Unknown screen operation")
                }.also { check(allowed()) { "Maintenance ended" } }
            }
            val returnError=if(localTeach && allowed()) root.returnToEditor().let { if(it.ok)null else it.message } else null
            enqueue {
                if(direct){desktopBusy=false;remoteInteraction(now(),false)} else workerBusy=false
                if(returnError!=null)event("Could not return to editor: "+returnError,false)
                if(!direct&&epoch!=token) result.completeExceptionally(IllegalStateException("Maintenance ended"))
                else response.onSuccess { value ->
                    result.complete(value)
                }.onFailure { error -> result.completeExceptionally(error) }
                changed()
            }
        }
    }
    private fun controllerEnabled() = initialized && !updateSuspended && config().armed && !maintenance && rootOk() &&
        config().bindings.size == Control.entries.size
    private fun enabled() = controllerEnabled() && (mode().kind!=ActivityKind.EXTERNAL || MediaAccess.connected != null) && available(mode())
    private fun remoteInteraction(t:Long,wake:Boolean){
        finishAttention(t,true)
        cycle.touch(t);remoteUntil=t+2000;displayIntent++
        if(wake&&!maintenance&&(!power.isInteractive||keyguard.isKeyguardLocked||cycle.phase==DisplayCycle.Phase.SLEEPING)){
            cycle.wake(t);presses.reset();nextProbe=0;startupPending=true
        }
    }
    private fun observeDisplay(t:Long){
        if(cycle.observe(t,power.isInteractive)){
            epoch++;presses.reset();runtime(mode()).deactivate();startupPending=true;nextProbe=0
            status="Asleep";recoveryNotice.reset();attention.stop();attention.defer(t,config().attention)
        }
    }
    private fun cancel() {
        epoch++; displayIntent++; booth.deactivate(); presses.reset(); nextProbe = 0L
        cycle.reset(now(),maintenance,power.isInteractive); startupPending = true; chatRequested=null
        recoveryNotice.reset();actionFailures.clear();attention.stop();attention.defer(now(),config().attention)
    }
    fun initialize() {
        initialized = true; maintenance = !config().armed || !config().profiles.any { it.id==config().activity && it.enabled }; cycle.reset(now(),maintenance,power.isInteractive); refreshApps(); ble.start(); changed()
    }
    fun configurationChanged() { if(attentionActive)finishAttention(now(),true);attention.defer(now(),config().attention);changed() }
    fun updateBlocker(automatic:Boolean):String?=when {
        updateSuspended -> "Update already in progress"
        attentionActive -> "Waiting for beacon or attract mode"
        workerBusy||desktopBusy||scanning||pending!=null||learning!=null||testUntil>now() -> "Waiting for current controller or phone operation"
        video?.active==true -> "Close the live phone screen before updating"
        automatic&&power.isInteractive -> "Waiting for the phone to sleep"
        !maintenance&&power.isInteractive -> "Enter maintenance or wait for the phone to sleep"
        else -> null
    }
    /** Keep persisted armed/selected state intact across package replacement. */
    @Synchronized fun suspendForUpdate():Boolean {
        if(updateBlocker(false)!=null)return false
        updateSuspended=true;cancel();releaseCaptures()
        if(lock.isHeld)lock.release()
        status="Installing Reeler update"
        return true
    }
    fun resumeAfterUpdateFailure(){
        updateSuspended=false;cycle.reset(now(),maintenance,power.isInteractive)
        status=if(maintenance)"Paused for maintenance" else "Waiting for physical input"
        changed()
    }
    fun pause(reason: String = "Maintenance") {
        maintenance = true; learning = null; testUntil = 0
        cancel(); releaseCaptures(); status = reason
        if(config().armed) runCatching { persist(config().copy(armed=false)) }.onFailure { event("Could not save maintenance state: "+it.message,false) }
        event(reason, false); changed()
    }
    fun resume() {
        check(!setupBusy()) { "Finish the current phone operation before resuming" }
        check(rootOk()) { "Root is required" }
        check(config().bindings.size == Control.entries.size) { "Learn all three physical controls first" }
        check(mode().kind!=ActivityKind.EXTERNAL || MediaAccess.connected != null) { "Media accessibility service is not connected. Check automatic setup in Overview." }
        refreshApps()
        check(available(mode())) { availabilityReason(mode()) ?: "Select an enabled activity first" }
        if (!config().armed) persist(config().copy(armed = true))
        learning = null; testUntil = 0; releaseCaptures(); cancel()
        maintenance = false; cycle.reset(now(),false,power.isInteractive,wake=true); lastFailure = null
        status = "Preparing ${mode().title}"; event("Resumed ${mode().title}", false); changed()
    }
    fun select(id: String,publicRequest:Boolean=false): String {
        check(!maintenance || !setupBusy()) { "The operator is configuring an activity. Try again after maintenance." }
        val next = config().profiles.firstOrNull { it.id==id } ?: error("Activity not found")
        refreshApps()
        availabilityReason(next)?.let { error("${next.title} unavailable: $it") }
        val already=config().activity==id
        if(!already){
            persist(config().copy(activity=id));cancel();lastFailure=null
            status=if(maintenance)"Paused for maintenance" else "Preparing ${next.title}"
        }
        val blocked=if(maintenance)null else blocker()
        if(publicRequest && !maintenance && blocked==null && (!already||!ready||!power.isInteractive))chatRequested=id
        changed()
        return ChatPresentation.selected(next.title,maintenance,power.isInteractive,ready,already,blocked,activeControls())
    }
    fun learn(control: Control, id: String) {
        check(rootOk() && maintenance) { "Enter maintenance before learning controls" }
        check(inventory.any { it.id == id }) { "Select a connected external controller" }
        releaseCaptures(); testUntil = 0
        learning = Learning(control, id, now() + 30000)
        learnStatus = "Press ${control.label.lowercase()} on the selected controller"
        retryAfter.remove(id); changed()
    }
    fun cancelLearn() {
        learning = null; testUntil = 0; releaseCaptures(); learnStatus = "Learning or test ended"; changed()
    }
    fun clear(control: Control) {
        check(maintenance) { "Enter maintenance first" }
        cancelLearn(); persist(config().copy(bindings = config().bindings - control)); changed()
    }
    fun test() {
        check(rootOk() && maintenance && config().bindings.isNotEmpty()) { "Learn controls in maintenance first" }
        learning = null; testUntil = now() + 30000; lastTest = null; releaseCaptures()
        learnStatus = "Test mode: press learned buttons. No media actions."; changed()
    }
    private fun enqueue(block: () -> Unit) {
        if (!closed) runCatching { executor.execute { if (!closed) block() } }
    }
    private fun scan(t: Long) {
        if (!rootOk() || scanning || t < nextScan) return
        nextScan = t + 3000; scanning = true
        scanner.execute {
            val result = runCatching { driver.inventory() }
            enqueue {
                scanning = false
                result.onSuccess { hidInventory = it; inventoryKnown = true; inventoryError = null }
                    .onFailure { inventoryError = it.message ?: "Controller inventory unavailable"; inventoryKnown = false; hidInventory = emptyList() }
                changed()
            }
        }
    }
    private fun releaseCaptures() {
        val old = captures.values.toList(); captures.clear(); old.forEach { it.capture?.close() }
    }
    private fun reconcile(t: Long) {
        val desired = when {
            !rootOk() -> emptySet()
            learning != null -> setOf(learning!!.device)
            testUntil > t || controllerEnabled() -> config().bindings.values.map { it.device }.toSet()
            else -> emptySet()
        }
        val devices = hidInventory.associateBy { it.id }
        for (id in captures.filter { (id, slot) ->
            id !in desired || devices[id]?.path != slot.device.path || (!slot.ready && t - slot.start > 6000)
        }.keys.toList()) {
            captures.remove(id)?.capture?.close(); retryAfter[id] = t + 1000
        }
        for (id in desired) {
            if(BleProtocol.isNative(id))continue
            val device = devices[id] ?: continue
            if (id in captures || t < (retryAfter[id] ?: 0L)) continue
            val token = ++captureToken
            val slot = Slot(device, token, t); captures[id] = slot
            val queued = AtomicInteger()
            try {
                slot.capture = driver.capture(device,
                    ready = { enqueue { captures[id]?.takeIf { it.token == token }?.ready = true; changed() } },
                    press = { code ->
                        // Keep the root-reader callback nonblocking, but don't
                        // discard legitimate edges merely because another
                        // callback is already waiting on the core executor.
                        val received=now();val inputEpoch=epoch
                        if(queued.incrementAndGet()<=2)enqueue {
                            try { if(captures[id]?.token==token&&inputEpoch==epoch)physical(id,code,received) }
                            finally { queued.decrementAndGet() }
                        } else {queued.decrementAndGet();inputOverflow.incrementAndGet()}
                    },
                    stopped = { enqueue {
                        if (captures[id]?.token == token) {
                            captures.remove(id); retryAfter[id] = now() + 3000; changed()
                        }
                    } })
            } catch (e: Exception) {
                captures.remove(id); retryAfter[id] = t + 3000
                inventoryError = e.message ?: "Controller interception failed"
            }
        }
        retryAfter.keys.retainAll(desired)
        val keepAwake = controllerEnabled() || learning != null || testUntil > t || desktopBusy || video?.active==true
        if (keepAwake && !lock.isHeld) lock.acquire()
        if (!keepAwake && lock.isHeld) lock.release()
    }
    private fun physical(id: String, code: InputCode, received:Long) {
        if(updateSuspended)return
        val t = now()
        val l = learning
        if (l != null && l.device == id && t < l.until) {
            if (config().bindings.any { (control, b) -> control != l.control && b.device == id && b.input == code }) {
                learnStatus = "That input is already assigned. Press a different button."; changed(); return
            }
            val name = inventory.firstOrNull { it.id == id }?.name ?: return
            try {
                persist(config().copy(bindings = config().bindings + (l.control to Binding(id, name, code))))
                learnStatus = "${l.control.label} learned on $name"
            } catch (e: Exception) { learnStatus = "Could not save mapping: ${e.message}" }
            learning = null; releaseCaptures(); changed(); return
        }
        val control = config().bindings.entries.firstOrNull { (_, b) -> b.device == id && b.input == code }?.key ?: return
        if (testUntil > t) { lastTest = "${control.label} pressed"; changed(); return }
        if (!controllerEnabled()) return
        observeDisplay(t)
        if(t-received>=PressGate.LIVE_TTL){inputOverflow.incrementAndGet();return}
        if(attentionActive){finishAttention(t,true);if(!power.isInteractive)cycle.wake(t);advanceActivity();return}
        when(cycle.input(t,received,power.isInteractive,keyguard.isKeyguardLocked)){
            DisplayCycle.Input.WAKE -> {
                displayIntent++;presses.reset();nextProbe=0;startupPending=true
                lastAction=JSONObject().put("control",control.label).put("state","Wake only").put("message","Waking phone; press again when ready").put("time",System.currentTimeMillis())
                status="Waking and preparing activity";advanceActivity();changed();return
            }
            DisplayCycle.Input.WAIT -> { changed();return }
            DisplayCycle.Input.ACTION -> if(!enabled()||!presses.offer(control,received))return
        }
        accepted++
        lastAction=JSONObject().put("control",control.label).put("state","Waiting").put("message","Preparing or executing activity").put("time",System.currentTimeMillis())
        // Dispatch immediately from the physical event, not the periodic
        // health tick. The worker completion also drains pending requests.
        if(!workerBusy){nextProbe=0;advanceActivity()}
        val sound = mode().sounds[control] ?: "default"
        if (config().feedback && sound != "none") runCatching {
            if (tone == null) tone = ToneGenerator(AudioManager.STREAM_MUSIC, 45)
            tone?.startTone(if (sound == "ack" || (sound == "default" && control == Control.LIKE)) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_BEEP, 100)
        }
        changed()
    }
    private fun health(t: Long) {
        val assigned = config().bindings.values.map { it.device }.toSet()
        missingSince.keys.retainAll(assigned); missingReported.retainAll(assigned)
        val online = inventory.map { it.id }.toSet()
        for (id in assigned) {
            if(!BleProtocol.isNative(id)&&!inventoryKnown)continue
            val name = config().bindings.values.first { it.device == id }.name
            if (id !in online) {
                val since = missingSince.getOrPut(id) { t }
                if (t - since >= 6000 && missingReported.add(id)) event("Controller disconnected: $name", !BleProtocol.isNative(id))
            } else {
                missingSince.remove(id)
                if (missingReported.remove(id)) event("Controller connected: $name", !BleProtocol.isNative(id))
            }
        }
    }
    fun problems(): List<String> =
        config().bindings.values.filter { it.device in missingReported }.map { "Controller disconnected: ${it.name}" }.distinct() + listOfNotNull(lastFailure)
    private fun failure(message: String,alert:Boolean=true) {
        status = message
        if (lastFailure != message) { lastFailure = message; event(message, alert) }
        changed()
    }
    private fun <T> workerJob(work: (() -> Boolean) -> T,failed:(Throwable)->T,complete:(T)->Unit) {
        if(workerBusy)return
        workerBusy=true;val token=epoch
        worker.execute {
            val allowed={ !closed && epoch==token }
            val result=runCatching { check(allowed()) { "Cancelled" };work(allowed) }.getOrElse(failed)
            enqueue {
                workerBusy=false
                if(token==epoch)complete(result)
                if((pending!=null||cycle.wantsWake)&&controllerEnabled())advanceActivity()
                changed()
            }
        }
    }
    private fun job(work: (() -> Boolean) -> MediaResult, complete: (MediaResult) -> Unit) =
        workerJob(work,{ MediaResult(Surface.UNKNOWN,it.message ?: "Activity operation failed") },complete)
    fun blePolicyChanged(){ if(!closed)ble.policyChanged() }
    fun tick() {
        if (closed || !initialized || updateSuspended) return
        val t = now(); observeDisplay(t); ble.tick(t); scan(t)
        video?.takeIf { it.active }?.let { stream ->
            val size=screenSize()
            if(!rootOk() || !power.isInteractive || size.x!=stream.width || size.y!=stream.height) stream.close()
        }
        if(t >= nextAppScan) { refreshApps(); changed() }
        if (learning?.let { t >= it.until } == true) { learning = null; learnStatus = "Learning timed out"; releaseCaptures(); changed() }
        if (testUntil != 0L && t >= testUntil) { testUntil = 0; releaseCaptures(); learnStatus = "Test ended"; changed() }
        reconcile(t); health(t)
        val active = enabled()
        if (!active && wasEnabled) {
            epoch++;presses.reset();runtime(mode()).deactivate();startupPending=true
            if(power.isInteractive&&!cycle.wantsWake)cycle.failed(t,true)
        }
        wasEnabled = active
        if (!active) {
            if (!maintenance && config().armed) {
                val reason = when {
                    !rootOk() -> "Waiting for root"
                    mode().kind==ActivityKind.EXTERNAL && MediaAccess.connected == null -> "Waiting for media accessibility service"
                    !available(mode()) -> availabilityReason(mode()) ?: "Select an enabled activity"
                    else -> "Controller mapping incomplete"
                }
                if (status != reason) { status = reason; changed() }
                if (pending != null) presses.reset()
            }
            if(controllerEnabled())advanceActivity()
            return
        }
        advanceActivity()
    }
    /** Only the core executor calls this. Health ticks handle idle/recovery;
     * input edges and worker completion drive the latency-critical path. */
    private fun advanceActivity() {
        if(closed||!controllerEnabled()||workerBusy||desktopBusy)return
        val t=now()
        observeDisplay(t)
        if(presses.expire(t)){
            lastAction=JSONObject().put("state","Expired").put("control","Queued input")
                .put("message","A queued press became too old to execute").put("time",System.currentTimeMillis())
            changed()
        }
        val awake=power.isInteractive
        if(attentionActive){
            if(attention.run?.expired(t)==true||!enabled()||remoteViewing(t))finishAttention(t,false)
            else return
        }
        if(!awake&&!cycle.wantsWake&&attention.due(t,config().attention,audience())){
            if(startAttention(AttentionKind.ATTRACT,t))return
        }
        val held=displayHeld(t)
        if(held)cycle.touch(t)
        if(!awake&&!cycle.wantsWake){
            if(status!="Asleep"){status="Asleep";changed()}
            return
        }
        if(cycle.shouldSleep(t,idleMillis(),awake,held)&&pending==null){
            if(t<nextSleep)return
            nextSleep=t+5000;attention.defer(t,config().attention);cycle.sleeping();presses.reset();runtime(mode()).deactivate();startupPending=true
            recoveryNotice.reset()
            val intent=displayIntent
            job({ allowed ->
                val result=synchronized(displayCommandLock){if(allowed()&&intent==displayIntent)root.screen(false) else RootAccess.Result(false,"Cancelled")}
                MediaResult(Surface.UNKNOWN,if(result.ok)"Turning display off" else "Sleep failed: ${result.message}")
            },{ result->
                if(intent==displayIntent){
                    if(!power.isInteractive){cycle.asleep();status="Asleep"}
                    else if(result.message.startsWith("Sleep failed")){cycle.preparing();failure(result.message,alert=false)}
                    else {cycle.preparing();status=result.message}
                }
            })
            return
        }
        if(!enabled()){
            if(cycle.wantsWake&&t>=cycle.retryAt){
                job({allowed->val r=wakeForActivity(allowed,true);MediaResult(Surface.UNKNOWN,r.message,completed=r.ok)},
                    {result->if(result.completed)cycle.preparing() else cycle.failed(now(),true);status=result.message})
            }
            return
        }
        // Remote input gets a short exclusive window. Viewing alone holds
        // the display but does not disable the physical controller.
        if(t<remoteUntil&&pending==null)return
        if(t<nextProbe&&!(ready&&pending!=null))return
        if(t<cycle.retryAt)return
        nextProbe=t+if(pending==null)2000 else 0
        val m=mode();val activityRuntime=runtime(m)
        val request=if(ready&&awake&&!keyguard.isKeyguardLocked)presses.take(t) else null
        if(request!=null){
            val started=now()
            job({allowed->activityRuntime.perform(m,request.control,allowed)},{result->
                if(result.surface==Surface.READY){cycle.prepared(now());recoveryNotice.reset()}
                else {presses.reset();startupPending=true;cycle.failed(now(),result.surface!=Surface.BLOCKED)}
                status=if(result.surface==Surface.READY)"Ready: ${m.title}" else "Restoring ${m.title}"
                if(result.dispatched)dispatched++
                lastAction=JSONObject().put("control",request.control.label).put("state",if(result.completed)"Completed" else "Failed")
                    .put("message",result.message).put("time",System.currentTimeMillis())
                    .put("queueMs",started-request.accepted).put("executionMs",now()-started)
                nextProbe=if(pending!=null)0 else now()+350
                if(!result.completed){
                    val detail="${m.title}, ${request.control.label}: ${result.message}"
                    if(actionFailures.put(request.control,detail)!=detail)event(detail,false)
                }else actionFailures.remove(request.control)
                if(ready)lastFailure=null
            })
            return
        }
        val wasReady=ready
        val mustWake=cycle.wantsWake
        val probeOnly=cycle.blocked
        val needsStartup=startupPending
        workerJob({allowed->
            val probe=if(!mustWake&&power.isInteractive&&!keyguard.isKeyguardLocked)activityRuntime.probe(m) else MediaResult(Surface.UNKNOWN,"Display asleep or locked")
            if((wasReady||probeOnly)&&probe.surface==Surface.READY)Preparation(probe.copy(completed=true))
            else if(probeOnly)Preparation(probe)
            else prepare(m,needsStartup||wasReady,false,allowed,mustWake)
        },{Preparation(MediaResult(Surface.UNKNOWN,it.message ?: "Activity preparation failed"),retryable=true)}) { result->
            status=result.result.message
            if(result.ready){
                val newlyReady=!ready;cycle.prepared(now());startupPending=false;lastFailure=null;recoveryNotice.reset()
                if(newlyReady)cycle.touch(now())
                if(pending!=null)nextProbe=0
                finishChatRequest(ChatPresentation.readyMessage(m.title,activeControls()))
            }else{
                presses.reset();startupPending=true;cycle.failed(now(),result.retryable&&!probeOnly)
                val reason=result.result.message
                val announced=if(!result.retryable&&!probeOnly)finishChatRequest("Could not start ${m.title}: $reason. Operator assistance may be needed.") else false
                failure(reason,alert=false)
                if(recoveryNotice.failed(now(),announced))event("${m.title} is unavailable. Operator assistance may be needed.",true)
            }
        }
    }
    fun stats() = "${mode().title} selected. Since Reeler started: $accepted accepted physical button presses; $dispatched action requests sent to apps; ${presses.rejected} rejected edges, ${presses.expired} expired queued presses, ${inputOverflow.get()} input backlog drops. These are not confirmed likes or other app outcomes."
    fun json(): JSONObject {
        val m = mode(); val online = inventory.map { it.id }.toSet()
        return JSONObject().put("maintenance", maintenance).put("armed", config().armed)
            .put("activity", m.id).put("title", m.title).put("status", status).put("ready", ready)
            .put("lifecycle",cycle.phase.name)
            .put("accessibility", MediaAccess.connected != null)
            .put("pendingControl",pending?.control?.label ?: JSONObject.NULL).put("pendingCount",presses.size).put("lastAction",lastAction ?: JSONObject.NULL)
            .put("inputRejected",presses.rejected).put("inputExpired",presses.expired).put("inputOverflow",inputOverflow.get())
            .put("canResume",!updateSuspended&&rootOk()&&config().bindings.size==Control.entries.size&&available(m)&&(m.kind!=ActivityKind.EXTERNAL||MediaAccess.connected!=null))
            .put("photoBooth",booth.json())
            .put("available", JSONArray(config().profiles.map {
                it.json().put("installed",installed(it)).put("available",available(it))
                    .put("appLabel",if(it.kind==ActivityKind.PHOTO_BOOTH)"Native Photo Booth" else applications.firstOrNull { a -> a.packageId==it.packageId }?.label ?: "")
                    .put("unavailableReason",availabilityReason(it).orEmpty())
            }))
            .put("apps",JSONArray(applications.map { JSONObject().put("packageId",it.packageId).put("label",it.label) }))
            .put("setupProfile",setupProfile).put("setupStatus",setupStatus).put("setupBusy",setupBusy() && maintenance)
            .put("controllers", JSONArray(inventory.map { d -> d.json().put("captured",controlActive(d.id)).apply { if(d.native)put("diagnostics",ble.diagnostics(d.id)) } }))
            .put("nativeBle",ble.json())
            .put("controllerError", inventoryError ?: JSONObject.NULL)
            .put("bindings", JSONArray(Control.entries.map { control ->
                val b = config().bindings[control]
                JSONObject().put("control", control.name).put("label", control.label)
                    .put("binding", b?.json() ?: JSONObject.NULL).put("connected", b != null && b.device in online)
                    .put("captured", b != null && controlActive(b.device))
            }))
            .put("learning", learning?.control?.name ?: JSONObject.NULL).put("testing", testUntil > now())
            .put("learnStatus", learnStatus).put("lastTest", lastTest ?: JSONObject.NULL).put("stats", stats())
    }
    fun close() {
        closed = true; cancel(); video?.close(); video=null; releaseCaptures(); ble.close(); booth.close()
        if (lock.isHeld) lock.release()
        tone?.release(); scanner.shutdownNow(); worker.shutdownNow(); desktopWorker.shutdownNow()
    }
}
