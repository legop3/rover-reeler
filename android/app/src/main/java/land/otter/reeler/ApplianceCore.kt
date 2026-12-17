package land.otter.reeler

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import android.hardware.input.InputManager
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Single owner of configuration, status and MRR lifecycle. */
class ApplianceCore(private val context: Context, private val overlayChanged: (Boolean) -> Unit) {
    private val executor = Executors.newSingleThreadScheduledExecutor()
    private val rootWorker = Executors.newSingleThreadExecutor()
    private val store = ConfigStore(File(context.filesDir, "config.json"))
    private val root = RootAccess(context.packageName)
    private val tracker = HealthTracker()
    private val events = ArrayDeque<JSONObject>()
    private var config = Config()
    private var configError: String? = null
    private var rootOk = false
    private var rootStatus = "Checking root"
    private var rootBusy = false
    private var battery = BatteryReading(null, false, false, null)
    private var devices = JSONArray()
    private val mrr = MrrClient(executor, ::publish, ::log, ::reportProblems, ::answer)
    @Volatile private var snapshot = "{}"
    @Volatile private var closed = false

    fun start() {
        executor.execute {
            try { config = store.load() }
            catch (e: Exception) { configError = "Configuration could not be read. Existing file preserved."; log(configError!!) }
            poll()
            checkRoot()
        }
        executor.scheduleWithFixedDelay({
            try { poll() } catch (e: Exception) { log("Health check failed: ${e.message}"); publish() }
        }, 3, 3, TimeUnit.SECONDS)
    }

    fun state(): String = snapshot
    fun save(raw: String): String {
        val next = Config.parse(JSONObject(raw))
        return executor.submit<String> {
            check(configError == null) { "Existing configuration needs recovery before it can be changed" }
            store.save(next)
            config = next
            log("Configuration saved")
            tracker.update(battery, config)
            mrr.configure(config, rootOk)
            updateOverlay()
            publish()
            snapshot
        }.get(8, TimeUnit.SECONDS)
    }

    fun retryRoot() { executor.execute { checkRoot() } }
    private fun checkRoot() {
        if (closed || rootBusy) return
        rootBusy = true
        rootStatus = "Checking root"
        publish()
        rootWorker.execute {
            val result = root.check()
            val overlayResult = if (result.ok && !Settings.canDrawOverlays(context)) root.allowOverlay() else null
            if (!closed) executor.execute {
                rootBusy = false
                rootOk = result.ok
                rootStatus = result.message
                log(if (rootOk) "Root access granted" else "Root access unavailable")
                if (overlayResult != null && !Settings.canDrawOverlays(context)) log("Overlay access unavailable: ${overlayResult.message}")
                mrr.configure(config, rootOk)
                updateOverlay()
                publish()
            }
        }
    }

    private fun updateOverlay() = overlayChanged(rootOk && config.overlay && Settings.canDrawOverlays(context))
    private fun poll() {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (intent != null) {
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val temp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            battery = BatteryReading(
                if (level >= 0 && scale > 0) (level * 100 / scale).coerceIn(0, 100) else null,
                intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0,
                status == BatteryManager.BATTERY_STATUS_CHARGING,
                temp.takeUnless { it == Int.MIN_VALUE }?.div(10.0)
            )
            val changes = tracker.update(battery, config)
            changes.forEach { log(it) }
            if (config.alerts && changes.isNotEmpty() && mrr.ready) mrr.send(changes.joinToString(" "))
        }
        val manager = context.getSystemService(InputManager::class.java)
        devices = JSONArray().apply {
            for (id in manager.inputDeviceIds) {
                // A device can disconnect between enumeration and lookup.
                val device = manager.getInputDevice(id) ?: continue
                if (device.isVirtual) continue
                put(JSONObject().put("name", device.name).put("descriptor", device.descriptor)
                    .put("external", device.isExternal).put("sources", device.sources))
            }
        }
        publish()
    }
    private fun reportProblems() {
        if (config.alerts) tracker.problems().takeIf { it.isNotEmpty() }?.let { mrr.send(it.joinToString(" ")) }
    }
    private fun answer(command: String): String = when (command) {
        "status" -> "Setup build; no activity active. Battery ${battery.percent?.let { "$it%" } ?: "unknown"}, " +
            (if (battery.charging) "charging" else if (battery.plugged) "external power connected" else "on battery") +
            ". Physical controller not configured."
        "modes" -> "No activities are installed in this development build."
        else -> "${config.command} status: device health; ${config.command} modes: available activities."
    }
    private fun log(message: String) {
        events.addFirst(JSONObject().put("time", System.currentTimeMillis()).put("message", message.take(300)))
        while (events.size > 100) events.removeLast()
    }
    private fun publish() {
        snapshot = JSONObject().apply {
            put("config", config.json())
            put("configError", configError ?: JSONObject.NULL)
            put("root", rootOk); put("rootStatus", rootStatus)
            put("overlayAvailable", Settings.canDrawOverlays(context))
            put("mrr", mrr.state); put("mrrReady", mrr.ready); put("serverMode", mrr.mode ?: JSONObject.NULL)
            put("activity", "Setup"); put("battery", battery.percent ?: JSONObject.NULL)
            put("charging", battery.charging); put("plugged", battery.plugged); put("temperature", battery.temperature ?: JSONObject.NULL)
            put("screenOn", context.getSystemService(PowerManager::class.java).isInteractive)
            put("uptime", SystemClock.elapsedRealtime() / 1000)
            put("devices", devices); put("events", JSONArray(events.toList()))
            put("addresses", JSONArray(localAddresses().filter { it != "127.0.0.1" }))
        }.toString()
    }
    fun close() {
        closed = true
        rootWorker.shutdownNow()
        executor.execute { mrr.close() }
        executor.shutdown()
    }
}

fun localAddresses(): Set<String> = try {
    NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp }
        .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>()
        .map { it.hostAddress ?: "" }.filter { it.isNotBlank() }.toSet() + "127.0.0.1"
} catch (_: Exception) { setOf("127.0.0.1") }
