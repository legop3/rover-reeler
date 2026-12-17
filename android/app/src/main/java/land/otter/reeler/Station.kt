package land.otter.reeler

import android.content.Context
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
    private val driver = ControllerDriver(context)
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
    private fun mode() = ActivityMode.from(config().activity)
    private fun installed(m: ActivityMode) = context.packageManager.getLaunchIntentForPackage(m.packageId) != null
    private fun enabled() = initialized && config().armed && !maintenance && rootOk() &&
        config().bindings.size == Control.entries.size && MediaAccess.connected != null && installed(mode())
    private fun cancel() {
        epoch++; presses.reset(); ready = false; nextProbe = 0L; retries = 0
        lastLaunch = -10000L
    }
    fun initialize() {
        initialized = true; maintenance = !config().armed; lastPhysical = now(); changed()
    }
    fun configurationChanged() { changed() }
    fun pause(reason: String = "Maintenance") {
        maintenance = true; learning = null; testUntil = 0
        cancel(); releaseCaptures(); status = reason
        event(reason, false); changed()
    }
    fun resume() {
        check(rootOk()) { "Root is required" }
        check(config().bindings.size == Control.entries.size) { "Learn all three physical controls first" }
        check(MediaAccess.connected != null) { "Media accessibility service is not connected. Check root again." }
        check(installed(mode())) { "${mode().title} app is not installed" }
        if (!config().armed) persist(config().copy(armed = true))
        learning = null; testUntil = 0; releaseCaptures(); cancel()
        maintenance = false; lastFailure = null; lastPhysical = now()
        status = "Preparing ${mode().title}"; event("Resumed ${mode().title}", false); changed()
    }
    fun select(id: String): String {
        val next = ActivityMode.from(id)
        check(installed(next)) { "${next.title} app is not installed" }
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
        if (config().feedback) runCatching {
            if (tone == null) tone = ToneGenerator(AudioManager.STREAM_MUSIC, 45)
            tone?.startTone(if (control == Control.LIKE) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_BEEP, 100)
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
                    !installed(mode()) -> "${mode().title} app is missing"
                    else -> "Controller mapping incomplete"
                }
                if (status != reason) { status = reason; ready = false; changed() }
                if (pending != null) cancel()
            }
            return
        }
        if (presses.expire(t)) failure("Physical action expired before the media surface was ready")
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
            job({ allowed -> service.perform(m, request.control, allowed) }, { result ->
                ready = result.surface == Surface.READY; status = result.message
                if (result.dispatched) dispatched++
                if (result.surface == Surface.BLOCKED) { pause("Media app needs human attention"); failure("Media app needs human attention") }
            })
            return
        }
        val navigate = retries < 3 && t - lastLaunch >= 5000
        job({ allowed ->
            val probe = service.probe(m, navigate, allowed)
            if (probe.surface == Surface.OTHER && navigate && allowed()) {
                val launch = root.launch(m)
                MediaResult(Surface.OTHER, if (launch.ok) "Opening ${m.title}" else "App launch failed: ${launch.message}")
            } else probe
        }, { result ->
            ready = result.surface == Surface.READY; status = result.message
            if (ready) { lastFailure = null; retries = 0 }
            if (result.message.startsWith("Opening ") || result.message.startsWith("App launch failed")) { lastLaunch = now(); retries++ }
            if (result.surface == Surface.BLOCKED) { pause("Media app needs human attention"); failure("Media app needs human attention") }
            else if (retries >= 3 && !ready && now() - lastLaunch > 5000) {
                pause("Media activity could not be restored"); failure("Media activity could not be restored; use maintenance to recover")
            } else if (result.surface == Surface.UNKNOWN && pending == null && now() - lastPhysical > 15000) {
                failure("Short-video surface not recognized; check the app in maintenance")
            }
        })
    }
    fun stats() = "$accepted accepted physical presses; $dispatched media actions requested since service start."
    fun json(): JSONObject {
        val m = mode(); val online = inventory.map { it.id }.toSet()
        return JSONObject().put("maintenance", maintenance).put("armed", config().armed)
            .put("activity", m.id).put("title", m.title).put("status", status).put("ready", ready)
            .put("accessibility", MediaAccess.connected != null)
            .put("available", JSONArray(ActivityMode.entries.map { JSONObject().put("id", it.id).put("title", it.title).put("installed", installed(it)) }))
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
