package land.otter.reeler

import android.content.Context
import android.content.Intent
import android.graphics.Point
import android.view.WindowManager
import java.util.concurrent.CompletableFuture
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.PowerManager
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.atomic.AtomicBoolean

/** Core executor owns all state; workers do bounded I/O. Generation checks
 * prevent stale physical actions after maintenance or activity changes. */
class Station(
    private val context: Context, private val executor: ScheduledExecutorService,
    private val root: RootAccess, private val config: () -> Config, private val rootOk: () -> Boolean,
    private val persist: (Config) -> Unit, private val changed: () -> Unit,
    private val event: (String, Boolean) -> Unit
) {
    private val scanner = Executors.newSingleThreadExecutor()
    private val worker = Executors.newSingleThreadExecutor()
    private val driver = ControllerDriver(root)
    private val power = context.getSystemService(PowerManager::class.java)
    private val lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "reeler:controller").apply { setReferenceCounted(false) }
    private var tone: ToneGenerator? = null
    private var inventory = emptyList<ControllerDevice>()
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
    private var lastPhysical = 0L
    private var nextProbe = 0L
    private var lastLaunch = -10000L
    private var nextSleep = 0L
    private var retries = 0
    private val presses = PressGate()
    private val pending get() = presses.pending
    private var wasEnabled = false
    private var workerBusy = false
    @Volatile private var epoch = 0L
    @Volatile private var closed = false
    private var ready = false
    private var accepted = 0L
    private var dispatched = 0L
    private val missingSince = mutableMapOf<String, Long>()
    private val missingReported = mutableSetOf<String>()
    private var lastFailure: String? = null
    private fun now() = SystemClock.elapsedRealtime()
    private val emptyProfile = ActivityProfile("unconfigured","No activity","",false)
    private fun mode() = config().profiles.firstOrNull { it.id == config().activity } ?: emptyProfile
    private data class AppChoice(val packageId: String,val label: String)
    private var applications = emptyList<AppChoice>()
    private var nextAppScan = 0L
    private var startupPending = true
    private var setupStatus = ""
    private var setupProfile = ""
    private var video:RootAccess.VideoStream?=null
    @Suppress("DEPRECATION")
    private fun screenSize()=Point().also { context.getSystemService(WindowManager::class.java).defaultDisplay.getRealSize(it) }
    fun openVideo(fallback:Boolean=false):RootAccess.VideoStream {
        check(maintenance && rootOk()) { "Enter maintenance and grant root to use the phone screen" }
        check(power.isInteractive) { "Display asleep. Use Wake screen." }
        video?.close()
        val size=screenSize()
        return root.startVideo(size.x,size.y,fallback).also { video=it }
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
    private fun installed(m: ActivityProfile) = m.packageId.isNotEmpty() && applications.any { it.packageId == m.packageId }
    private fun available(m: ActivityProfile) = m.enabled && installed(m) && m.buttons.values.any { steps -> steps.any { it.kind!=StepKind.WAIT } }
    fun modes() = config().profiles.filter { it.enabled }.joinToString("; ") {
        "${config().command} ${it.id}: ${it.title}" + (if(available(it)) "" else " (setup required)")
    }.ifBlank { "No enabled activities." }
    fun title() = mode().title
    fun saveProfile(profile: ActivityProfile,previousId: String) {
        check(maintenance && !setupBusy()) { "Enter maintenance and finish the current setup operation first" }
        val old=config()
        check(previousId.isEmpty() || old.profiles.any { it.id == previousId }) { "Activity no longer exists" }
        check(old.profiles.none { it.id == profile.id && it.id != previousId }) { "Chat command already in use" }
        check(previousId.isNotEmpty() || old.profiles.size < 24) { "At most 24 activities" }
        check(profile.packageId.isEmpty() || profile.packageId != context.packageName) { "Reeler itself cannot be an external activity" }
        check(!profile.enabled || profile.buttons.values.any { steps -> steps.any { it.kind!=StepKind.WAIT } }) { "Teach at least one physical button before enabling" }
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
    fun setup(id: String, operation: String) {
        check(maintenance && rootOk()) { "Enter maintenance and grant root first" }
        check(!workerBusy) { "Another activity operation is in progress" }
        refreshApps()
        val profile=config().profiles.firstOrNull { it.id==id } ?: error("Activity not found")
        check(installed(profile)) { "Choose an installed app first" }
        val service=MediaAccess.connected
        if(operation!="openApp") check(service!=null) { "Media accessibility service is not connected" }
        setupProfile=id; setupStatus="Working…"
        job({ allowed ->
            when(operation) {
                "openApp" -> {
                    if(!power.isInteractive && allowed()) root.screen(true)
                    val result=if(allowed()) root.launch(profile) else RootAccess.Result(false,"Cancelled")
                    MediaResult(Surface.UNKNOWN,if(result.ok) "Launch requested; check the phone screen" else result.message)
                }
                "checkActivity" -> service!!.probe(profile)
                "testStartup" -> service!!.runSequence(profile,profile.startup,root,allowed)
                else -> error("Unknown setup operation")
            }
        },{ result -> setupStatus=result.message })
        changed()
    }
    /**
     * Interactive desktop and teaching use the same worker and lifecycle
     * generation as normal activity actions. Only a human in maintenance
     * can access this endpoint; MRR never reaches it.
     */
    fun desktop(j:JSONObject,result:CompletableFuture<JSONObject>) {
        check(maintenance && rootOk()) { "Enter maintenance and grant root to use the phone screen" }
        check(!workerBusy) { "Phone is busy with another operation" }
        check(learning==null && testUntil<=now()) { "Finish controller learning or testing first" }
        val operation=j.getString("operation")
        val localTeach=operation in setOf("teachPhysical","readyPhysical","testAction") && j.optBoolean("localEditor",false)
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
        val token=epoch
        workerBusy=true
        worker.execute {
            val allowed={ !closed && epoch==token }
            val response=runCatching {
                check(allowed()) { "Maintenance ended" }
                if(localTeach) {
                    val app=selected ?: error("Choose an app")
                    val service=MediaAccess.connected ?: error("Media accessibility service is not connected")
                    if(!power.isInteractive) { val wake=root.screen(true);check(wake.ok){wake.message};Thread.sleep(400) }
                    if(service.probe(app).surface !in setOf(Surface.READY,Surface.HOME)) {
                        val launch=root.launch(app);check(launch.ok){launch.message};Thread.sleep(400)
                    }
                }
                when(operation) {
                    "wake" -> {
                        val r=root.screen(true); check(r.ok) { r.message }; JSONObject().put("message","Display wake requested")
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
                    "testAction" -> {
                        val service=MediaAccess.connected ?: error("Media accessibility service is not connected")
                        val app=selected ?: error("Choose an app")
                        val steps=ActionStep.sequence(j.getJSONArray("steps"))
                        check(steps.isNotEmpty()) { "Add an action first" }
                        if(localTeach)service.confirmOnPhone(app,allowed,"Run test")
                        val run=service.runSequence(app,steps,root,allowed)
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
                workerBusy=false
                if(returnError!=null)event("Could not return to editor: "+returnError,false)
                if(epoch!=token) result.completeExceptionally(IllegalStateException("Maintenance ended"))
                else response.onSuccess { value ->
                    result.complete(value)
                }.onFailure { error -> result.completeExceptionally(error) }
                changed()
            }
        }
    }
    private fun enabled() = initialized && config().armed && !maintenance && rootOk() &&
        config().bindings.size == Control.entries.size && MediaAccess.connected != null && available(mode())
    private fun cancel() {
        epoch++; video?.close(); video=null; presses.reset(); ready = false; nextProbe = 0L; retries = 0
        lastLaunch = -10000L; startupPending = true
    }
    fun initialize() {
        initialized = true; maintenance = !config().armed || !config().profiles.any { it.id==config().activity && it.enabled }; lastPhysical = now(); refreshApps(); changed()
    }
    fun configurationChanged() { changed() }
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
        check(MediaAccess.connected != null) { "Media accessibility service is not connected. Check root again." }
        refreshApps()
        check(available(mode())) { "Select an enabled activity with an installed app and at least one taught button first" }
        if (!config().armed) persist(config().copy(armed = true))
        learning = null; testUntil = 0; releaseCaptures(); cancel()
        maintenance = false; lastFailure = null; lastPhysical = now()
        status = "Preparing ${mode().title}"; event("Resumed ${mode().title}", false); changed()
    }
    fun select(id: String): String {
        check(!maintenance || !setupBusy()) { "Finish the current phone setup operation first" }
        val next = config().profiles.firstOrNull { it.id==id } ?: error("Activity not found")
        refreshApps()
        check(available(next)) { "Activity is disabled, missing its app or has no taught buttons" }
        if (config().activity != id) { persist(config().copy(activity = id)); cancel(); lastFailure = null }
        status = if (maintenance) "${next.title} selected for resume" else "Preparing ${next.title}"
        changed()
        return if (maintenance) status else "${next.title} selected. ${if (power.isInteractive) "Preparing activity." else "Will open on the next physical press."}"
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
                result.onSuccess { inventory = it; inventoryKnown = true; inventoryError = null }
                    .onFailure { inventoryError = it.message ?: "Controller inventory unavailable"; inventoryKnown = false; inventory = emptyList() }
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
            testUntil > t || enabled() -> config().bindings.values.map { it.device }.toSet()
            else -> emptySet()
        }
        val devices = inventory.associateBy { it.id }
        for (id in captures.filter { (id, slot) ->
            id !in desired || devices[id]?.path != slot.device.path || (!slot.ready && t - slot.start > 6000)
        }.keys.toList()) {
            captures.remove(id)?.capture?.close(); retryAfter[id] = t + 1000
        }
        for (id in desired) {
            val device = devices[id] ?: continue
            if (id in captures || t < (retryAfter[id] ?: 0L)) continue
            val token = ++captureToken
            val slot = Slot(device, token, t); captures[id] = slot
            val queued = AtomicBoolean()
            try {
                slot.capture = driver.capture(device,
                    ready = { enqueue { captures[id]?.takeIf { it.token == token }?.ready = true; changed() } },
                    press = { code ->
                        if (queued.compareAndSet(false, true)) enqueue {
                            try { if (captures[id]?.token == token) physical(id, code) }
                            finally { queued.set(false) }
                        }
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
        val keepAwake = enabled() || learning != null || testUntil > t
        if (keepAwake && !lock.isHeld) lock.acquire()
        if (!keepAwake && lock.isHeld) lock.release()
    }
    private fun physical(id: String, code: InputCode) {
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
        if (!enabled()) return
        lastPhysical = t
        if (!presses.offer(control, t)) { changed(); return }
        accepted++
        val sound = mode().sounds[control] ?: "default"
        if (config().feedback && sound != "none") runCatching {
            if (tone == null) tone = ToneGenerator(AudioManager.STREAM_MUSIC, 45)
            tone?.startTone(if (sound == "ack" || (sound == "default" && control == Control.LIKE)) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_BEEP, 100)
        }
        nextProbe = 0; changed()
    }
    private fun health(t: Long) {
        val assigned = config().bindings.values.map { it.device }.toSet()
        missingSince.keys.retainAll(assigned); missingReported.retainAll(assigned)
        if (!inventoryKnown) return
        val online = inventory.map { it.id }.toSet()
        for (id in assigned) {
            val name = config().bindings.values.first { it.device == id }.name
            if (id !in online) {
                val since = missingSince.getOrPut(id) { t }
                if (t - since >= 6000 && missingReported.add(id)) event("Controller disconnected: $name", true)
            } else {
                missingSince.remove(id)
                if (missingReported.remove(id)) event("Controller connected: $name", true)
            }
        }
    }
    fun problems(): List<String> =
        config().bindings.values.filter { it.device in missingReported }.map { "Controller disconnected: ${it.name}" }.distinct() + listOfNotNull(lastFailure)
    private fun failure(message: String) {
        status = message
        if (lastFailure != message) { lastFailure = message; event(message, true) }
        changed()
    }
    private fun job(work: (() -> Boolean) -> MediaResult, complete: (MediaResult) -> Unit) {
        if (workerBusy) return
        workerBusy = true; val token = epoch
        worker.execute {
            val allowed = { !closed && epoch == token }
            val result = runCatching { if (allowed()) work(allowed) else MediaResult(Surface.UNKNOWN, "Cancelled") }
                .getOrElse { MediaResult(Surface.UNKNOWN, it.message ?: "Activity operation failed") }
            enqueue { workerBusy = false; if (token == epoch) complete(result); changed() }
        }
    }
    fun tick() {
        if (closed || !initialized) return
        val t = now(); scan(t)
        video?.takeIf { it.active }?.let { stream ->
            val size=screenSize()
            if(!maintenance || !rootOk() || !power.isInteractive || size.x!=stream.width || size.y!=stream.height) stream.close()
        }
        if(t >= nextAppScan) { refreshApps(); changed() }
        if (learning?.let { t >= it.until } == true) { learning = null; learnStatus = "Learning timed out"; releaseCaptures(); changed() }
        if (testUntil != 0L && t >= testUntil) { testUntil = 0; releaseCaptures(); learnStatus = "Test ended"; changed() }
        reconcile(t); health(t)
        val active = enabled()
        if (!active && wasEnabled) cancel()
        wasEnabled = active
        if (!active) {
            if (!maintenance && config().armed) {
                val reason = when {
                    !rootOk() -> "Waiting for root"
                    MediaAccess.connected == null -> "Waiting for media accessibility service"
                    !available(mode()) -> "Select an enabled activity with an installed app"
                    else -> "Controller mapping incomplete"
                }
                if (status != reason) { status = reason; ready = false; changed() }
                if (pending != null) cancel()
            }
            return
        }
        if (presses.expire(t)) failure("Physical action expired before the activity was ready")
        if (workerBusy) return
        if (!power.isInteractive) {
            ready = false
            if (pending == null) { if (status != "Asleep") { status = "Asleep"; changed() }; return }
            if (t < nextProbe) return
            nextProbe = t + 1200; status = "Waking display"
            job({ allowed ->
                val result = if (allowed()) root.screen(true) else RootAccess.Result(false, "Cancelled")
                MediaResult(Surface.UNKNOWN, if (result.ok) "Waking display" else "Wake failed: ${result.message}")
            }, { status = it.message })
            return
        }
        if (pending == null && t - lastPhysical >= config().idleSeconds * 1000L) {
            if (t < nextSleep) return
            nextSleep = t + 5000; ready = false
            job({ allowed ->
                val result = if (allowed()) root.screen(false) else RootAccess.Result(false, "Cancelled")
                MediaResult(Surface.UNKNOWN, if (result.ok) "Turning display off" else "Sleep failed: ${result.message}")
            }, { if (it.message.startsWith("Sleep failed")) failure(it.message) else status = it.message })
            return
        }
        if (t < nextProbe) return
        nextProbe = t + if (pending == null) 2000 else 500
        val m = mode(); val service = MediaAccess.connected ?: return
        val request = if (ready) presses.take(t) else null
        if (request != null) {
            // Consume before dispatch. Never replay an uncertain result.
            job({ allowed -> service.perform(m, request.control, root, allowed) }, { result ->
                ready = result.surface == Surface.READY; status = result.message
                if (result.dispatched) dispatched++
                if (result.surface == Surface.BLOCKED) { pause("Media app needs human attention"); failure("Media app needs human attention") }
            })
            return
        }
        val navigate = retries < 3 && t - lastLaunch >= 5000
        val needsStartup=startupPending
        job({ allowed ->
            val probe = service.probe(m)
            if (probe.surface == Surface.OTHER && navigate && allowed()) {
                val launch = root.launch(m)
                MediaResult(Surface.OTHER, if (launch.ok) "Opening ${m.title}" else "App launch failed: ${launch.message}")
            } else if (navigate && needsStartup && allowed() && m.startup.isNotEmpty() &&
                (probe.surface == Surface.HOME || (probe.surface == Surface.READY && m.readyTarget.isBlank()))) {
                val result=service.runSequence(m,m.startup,root,allowed)
                result.copy(message = "Startup: ${result.message}")
            } else probe
        }, { result ->
            ready = result.surface == Surface.READY; status = result.message
            val startupRan = result.message.startsWith("Startup:")
            if (result.surface == Surface.OTHER) startupPending=true
            if (startupRan) {
                startupPending=false
                if (!result.completed) {
                    pause("Startup navigation failed")
                    failure(result.message)
                    return@job
                }
            }
            if (ready && m.readyTarget.isNotBlank()) {
                // A verified ready screen can be recovered once if it is later lost.
                startupPending=true
            } else if (ready && m.startup.isEmpty()) startupPending=false
            else if (ready && startupPending && m.startup.isNotEmpty()) ready=false
            if (ready) { lastFailure = null; retries = 0 }
            if (result.message.startsWith("Opening ") || result.message.startsWith("App launch failed") || result.message.startsWith("Startup:")) { lastLaunch = now(); retries++ }
            if (result.surface == Surface.BLOCKED) { pause("Media app needs human attention"); failure("Media app needs human attention") }
            else if (retries >= 3 && !ready && now() - lastLaunch > 5000) {
                pause("Media activity could not be restored"); failure("Media activity could not be restored; use maintenance to recover")
            } else if (result.surface in setOf(Surface.UNKNOWN,Surface.HOME) && pending == null && now() - lastPhysical > 15000) {
                failure("Activity screen not ready; check the configured ready-screen target in maintenance")
            }
        })
    }
    fun stats() = "$accepted accepted physical presses; $dispatched media actions requested since service start."
    fun json(): JSONObject {
        val m = mode(); val online = inventory.map { it.id }.toSet()
        return JSONObject().put("maintenance", maintenance).put("armed", config().armed)
            .put("activity", m.id).put("title", m.title).put("status", status).put("ready", ready)
            .put("accessibility", MediaAccess.connected != null)
            .put("available", JSONArray(config().profiles.map {
                it.json().put("installed",installed(it)).put("available",available(it))
                    .put("appLabel",applications.firstOrNull { a -> a.packageId==it.packageId }?.label ?: "")
            }))
            .put("apps",JSONArray(applications.map { JSONObject().put("packageId",it.packageId).put("label",it.label) }))
            .put("setupProfile",setupProfile).put("setupStatus",setupStatus).put("setupBusy",setupBusy() && maintenance)
            .put("controllers", JSONArray(inventory.map { it.json().put("captured", captures[it.id]?.ready == true) }))
            .put("controllerError", inventoryError ?: JSONObject.NULL)
            .put("bindings", JSONArray(Control.entries.map { control ->
                val b = config().bindings[control]
                JSONObject().put("control", control.name).put("label", control.label)
                    .put("binding", b?.json() ?: JSONObject.NULL).put("connected", b != null && b.device in online)
                    .put("captured", b != null && captures[b.device]?.ready == true)
            }))
            .put("learning", learning?.control?.name ?: JSONObject.NULL).put("testing", testUntil > now())
            .put("learnStatus", learnStatus).put("lastTest", lastTest ?: JSONObject.NULL).put("stats", stats())
    }
    fun close() {
        closed = true; cancel(); releaseCaptures()
        if (lock.isHeld) lock.release()
        tone?.release(); scanner.shutdownNow(); worker.shutdownNow()
    }
}
