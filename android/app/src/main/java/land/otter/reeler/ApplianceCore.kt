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
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Single owner of configuration, status and MRR lifecycle. */
class ApplianceCore internal constructor(private val context: Context, private val overlayChanged: (PhoneOverlay?) -> Unit) {
    private val executor = Executors.newSingleThreadScheduledExecutor()
    private val rootWorker = Executors.newSingleThreadExecutor()
    private val store = ConfigStore(File(context.filesDir, "config.json"))
    private val root = RootAccess(context)
    private val tracker = HealthTracker()
    private val events = ArrayDeque<JSONObject>()
    @Volatile private var config = Config()
    @Volatile private var configError: String? = null
    @Volatile private var rootOk = false
    private var rootStatus = "Checking root"
    private var rootBusy = false
    private val provisioning=ApplianceProvisioning(context,root)
    private var provisionBusy=false
    private var provisionErrors=emptyMap<ProvisionStep,String>()
    private var nextProvision=0L
    private var blePolicyReady=false
    private var battery = BatteryReading(null, false, false, null)
    private var devices = JSONArray()
    private val mrr = MrrClient(executor, ::publish, ::log, ::reportProblems, ::answer)
    private val photos=PhotoLibrary(File(context.filesDir,"photos"))
    private val sharing=PhotoSharing(photos,{config},{mrr.ready},mrr::sendConfirmed,::enqueue,::publish,::log)
    private val booth=PhotoBoothRuntime(context,root,photos,{config.server},{enqueue { publish() }},
        {enqueue { log("Photo Booth captured a photo");publish() }},mrr::audience)
    private val station = Station(context, executor, root, { config }, { rootOk && root.alive && configError == null },
        ::persistStation, ::stationChanged, ::stationEvent, mrr::send, booth,mrr::audience)
    private val updater=AppUpdater(context,root,::enqueue,::publish,{config.autoUpdate},
        ::updateBlocker,::suspendForUpdate,station::resumeAfterUpdateFailure,::log)
    private var lastOverlay:PhoneOverlay?=null
    private var lastOverlayAccess:MediaAccess?=null
    @Volatile private var snapshot = "{}"
    @Volatile private var closed = false

    fun start() {
        executor.execute {
            try { config = store.load() }
            catch (e: Exception) { configError = "Configuration could not be read. Existing file preserved."; log(configError!!) }
            station.initialize()
            poll()
            checkRoot()
            updater.tick()
        }
        executor.scheduleWithFixedDelay({
            try { poll() } catch (e: Exception) { log("Health check failed: ${e.message}"); publish() }
        }, 3, 3, TimeUnit.SECONDS)
        executor.scheduleWithFixedDelay({
            if(!updater.installing){
                try { station.tick();updateOverlay() } catch (e: Exception) { log("Station operation failed: ${e.message}"); publish() }
                try { sharing.tick() } catch(e:Exception) { log("Photo sharing operation failed");publish() }
            }
            try { updater.tick() } catch(e:Exception) { log("Update operation failed: ${e.message}");publish() }
        }, 500, 500, TimeUnit.MILLISECONDS)
    }

    private fun enqueue(block:()->Unit) { if(!closed)runCatching { executor.execute { if(!closed)block() } } }
    private fun updateBlocker(automatic:Boolean):String?=when {
        configError!=null -> "Configuration needs recovery"
        !rootOk||!root.alive||rootBusy||provisionBusy -> "Waiting for root and Android setup"
        !battery.plugged&&(battery.percent ?: 0)<20 -> "Connect power or charge the battery above 20%"
        !booth.canCapture() -> "Waiting for photo saving"
        sharing.active -> "Waiting for photo sharing"
        photos.hasVolatilePhotos() -> "Temporary photos need to be saved or shared before restarting"
        else -> station.updateBlocker(automatic)
    }
    private fun suspendForUpdate():Boolean {
        if(updateBlocker(false)!=null||!station.suspendForUpdate())return false
        // The camera session is now invalidated; a shutter already in
        // progress must finish before installing.
        if(!booth.canCapture()||photos.hasVolatilePhotos()){
            station.resumeAfterUpdateFailure();return false
        }
        return true
    }
    fun state(): String = snapshot
    fun configBackup():String=JSONObject().put("backupVersion",1).put("config",JSONObject(snapshot).getJSONObject("config")).toString(2)
    internal fun photoSource(id:String)=photos.source(id)
    fun photoPage(offset:Int)=photos.json(offset).toString()
    fun save(raw: String): String {
        val requested = Config.parse(JSONObject(raw))
        return executor.submit<String> {
            check(!updater.installing) { "Reeler update in progress" }
            check(configError == null) { "Existing configuration needs recovery before it can be changed" }
            val next = requested.copy(bindings = config.bindings, activity = config.activity, armed = config.armed, profiles = config.profiles, autoUpdate=config.autoUpdate)
            store.save(next)
            config = next
            station.configurationChanged()
            if(next.overlay)repairPermissions(force=true)
            log("Configuration saved")
            tracker.update(battery, config)
            mrr.configure(config, rootOk)
            updateOverlay()
            publish()
            snapshot
        }.get(8, TimeUnit.SECONDS)
    }

    private fun persistStation(next: Config) {
        check(configError == null) { "Existing configuration needs recovery" }
        store.save(next); config = next
        mrr.configure(config, rootOk && root.alive)
    }
    private fun stationEvent(message: String, alert: Boolean) {
        log(message)
        if (alert && config.alerts && mrr.ready) mrr.send(message)
    }
    private fun stationChanged() { updateOverlay(); publish() }
    fun enterMaintenance() { executor.execute { if(!updater.installing&&!station.maintenance)station.pause() } }
    fun resumeFromOverlay() { executor.execute {
        if(!updater.installing)runCatching { station.resume() }.onFailure { log(it.message ?: "Could not resume"); publish() }
    } }
    fun operate(raw: String): String {
        val j = JSONObject(raw)
        return executor.submit<String> {
            check(configError == null) { "Existing configuration needs recovery" }
            check(!updater.installing) { "Reeler update in progress" }
            when (j.getString("operation")) {
                "checkUpdate" -> updater.checkNow()
                "installUpdate" -> { check(rootOk&&root.alive){"Grant root before installing an update"};updater.requestInstall() }
                "cancelUpdate" -> updater.cancelPending()
                "autoUpdate" -> { persistStation(config.copy(autoUpdate=j.getBoolean("enabled")));updater.tick() }
                "maintenance" -> station.pause()
                "resume" -> station.resume()
                "select" -> station.select(j.getString("activity"))
                "saveProfile" -> station.saveProfile(ActivityProfile.parse(j.getJSONObject("profile")),j.optString("previousId",""))
                "deleteProfile" -> station.deleteProfile(j.getString("activity"))
                "openApp", "checkActivity", "testStartup" -> station.setup(j.getString("activity"),j.getString("operation"))
                "learn" -> station.learn(Control.valueOf(j.getString("control")), j.getString("device"))
                "cancelLearn" -> station.cancelLearn()
                "clear" -> station.clear(Control.valueOf(j.getString("control")))
                "test" -> station.test()
                "restoreConfig" -> {
                    check(station.canRestoreConfig()) { "Enter maintenance and finish setup before restoring" }
                    val backup=j.getJSONObject("backup")
                    require(backup.getInt("backupVersion")==1) { "Unsupported backup version" }
                    val data=backup.getJSONObject("config")
                    require(listOf("server","nickname","command","profiles","bindings","profileSchema").all(data::has)) { "Incomplete configuration backup" }
                    val restored=Config.parse(data).copy(armed=false)
                    persistStation(restored)
                    station.configurationChanged()
                    tracker.update(battery,config)
                    repairPermissions(force=true)
                    log("Configuration restored in maintenance")
                }
                "beacon" -> check(station.beacon().startsWith("Beacon started")) { "Beacon unavailable or cooling down" }
                "retryPhoto" -> sharing.retry(j.getString("id"))
                "deletePhoto" -> photos.delete(j.getString("id"))
                else -> throw IllegalArgumentException("Unknown station operation")
            }
            publish(); snapshot
        }.get(8, TimeUnit.SECONDS)
    }

    // Starting an encoder can take seconds on older phones. It is a
    // bounded HTTP operation, not a task on the serialized appliance core.
    fun openVideo(fallback:Boolean=false):RootAccess.VideoStream {
        check(!closed&&!updater.installing&&configError==null) { "Phone screen unavailable during update or configuration recovery" }
        return station.openVideo(fallback)
    }
    fun desktop(raw:String,localEditor:Boolean=false):String {
        val j=JSONObject(raw).put("localEditor",localEditor)
        val result=CompletableFuture<JSONObject>()
        executor.execute {
            try { check(!updater.installing&&configError==null) { "Phone unavailable during update or configuration recovery" }; station.desktop(j,result) }
            catch(e:Exception) { result.completeExceptionally(e) }
        }
        val timeout=when {
            j.optString("operation")=="testStartup" -> 60L
            localEditor && j.optString("operation") in setOf("teachPhysical","readyPhysical","testAction") -> 90L
            else -> 30L
        }
        return result.get(timeout,TimeUnit.SECONDS).toString()
    }

    fun retryRoot() { executor.execute { checkRoot() } }
    private fun checkRoot() {
        if (closed || rootBusy || provisionBusy || updater.installing) return
        rootBusy = true
        rootStatus = "Checking root"
        publish()
        rootWorker.execute {
            val result = root.check()
            if (!closed) executor.execute {
                rootBusy = false
                rootOk = result.ok
                rootStatus = result.message
                log(if (rootOk) "Root access granted" else "Root access unavailable")
                nextProvision=0
                if(rootOk)repairPermissions(force=true)
                mrr.configure(config, rootOk)
                updateOverlay()
                publish()
            }
        }
    }

    /** Repair on startup/update and recover missing state with a bounded
     * interval. Never open a new su session during health polling. */
    private fun repairPermissions(force:Boolean=false) {
        if(closed||updater.installing||!rootOk||!root.alive||rootBusy||provisionBusy)return
        val now=SystemClock.elapsedRealtime()
        if(!force&&now<nextProvision)return
        val overlay=config.overlay
        val missing=provisioning.missing(overlay)
        if(missing.isEmpty()&&!provisioning.repairDue(now)){provisionErrors=emptyMap();nextProvision=now+30000;return}
        provisionBusy=true
        publish()
        rootWorker.execute {
            val results=runCatching { provisioning.repair(overlay) }
            enqueue {
                provisionBusy=false
                results.getOrNull()?.get(ProvisionStep.BLE_SCAN_POLICY)?.let { result ->
                    // Old timeout messages were scheduled when the scan registered.
                    // Re-register once after first successful setup or policy repair.
                    if(result.ok&&(!blePolicyReady||result.message=="Configured"))station.blePolicyChanged()
                    blePolicyReady=result.ok
                }
                val errors=results.getOrNull().orEmpty().filterValues { !it.ok }.mapValues { it.value.message }
                for((step,detail) in errors)if(provisionErrors[step]!=detail)log("${step.label}: $detail")
                results.exceptionOrNull()?.let { log("Android setup failed: "+it.message) }
                provisionErrors=errors
                // Accessibility and Bluetooth may finish asynchronously.
                nextProvision=SystemClock.elapsedRealtime()+30000
                updateOverlay();publish()
            }
        }
    }

    private fun updateOverlay() {
        val next=if(rootOk&&root.alive&&!updater.installing&&(config.overlay&&Settings.canDrawOverlays(context)||station.attentionActive))station.phoneOverlay() else null
        val access=MediaAccess.connected
        if(next!=lastOverlay||access!==lastOverlayAccess){lastOverlay=next;lastOverlayAccess=access;overlayChanged(next)}
    }
    private fun poll() {
        if(rootOk && !root.alive) { rootOk=false; rootStatus="Root session disconnected; check root to reconnect"; log(rootStatus); mrr.configure(config,false); updateOverlay() }
        repairPermissions()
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
            changes.forEach { log(it.message) }
            val messages=changes.mapNotNull { it.chatMessage(config) }
            if (messages.isNotEmpty() && mrr.ready) mrr.send(messages.joinToString(" "))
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
        if (config.alerts) (tracker.problems() + station.problems()).takeIf { it.isNotEmpty() }?.let { mrr.send(it.joinToString(" ")) }
    }
    private fun answer(command: String): String = when (command) {
        "status" -> station.chatStatus()+"\n" +
            "Battery ${battery.percent?.let { "$it%" } ?: "unknown"}, " +
            (if (battery.charging) "charging" else if (battery.plugged) "external power connected" else "on battery") +
            ". " + station.problems().joinToString(" ")
        "modes" -> station.modes()
        "stats" -> station.stats()+"\nPhoto library: ${photos.all().size} saved, ${photos.all().count { it.state==PhotoState.SHARED }} shared."
        "help" -> station.chatHelp()
        "beacon" -> if(updater.installing)"Reeler is installing an update" else if(config.profiles.any { it.id=="beacon" })runCatching { station.select(command,publicRequest=true) }.getOrElse { it.message ?: "Activity unavailable" } else station.beacon()
        else -> if(updater.installing)"Reeler is installing an update" else runCatching { station.select(command,publicRequest=true) }.getOrElse { it.message ?: "Activity unavailable" }
    }
    private fun log(message: String) {
        events.addFirst(JSONObject().put("time", System.currentTimeMillis()).put("message", message.take(300)))
        while (events.size > 100) events.removeLast()
    }
    private fun publish() {
        updateOverlay()
        snapshot = JSONObject().apply {
            put("build",JSONObject().put("versionName",BuildConfig.VERSION_NAME).put("versionCode",BuildConfig.VERSION_CODE).put("revision",BuildConfig.REVISION))
            put("config", config.json())
            put("update",updater.json())
            put("configError", configError ?: JSONObject.NULL)
            put("root", rootOk); put("rootStatus", rootStatus)
            put("overlayAvailable", Settings.canDrawOverlays(context))
            put("provisioning",provisioning.json(config.overlay,rootBusy||provisionBusy,provisionErrors))
            put("mrr", mrr.state); put("mrrReady", mrr.ready); put("serverMode", mrr.mode ?: JSONObject.NULL);put("audience",mrr.audience().json())
            put("activity", station.title()); put("station", station.json()); put("battery", battery.percent ?: JSONObject.NULL)
            put("charging", battery.charging); put("plugged", battery.plugged); put("temperature", battery.temperature ?: JSONObject.NULL)
            put("screenOn", context.getSystemService(PowerManager::class.java).isInteractive)
            put("uptime", SystemClock.elapsedRealtime() / 1000)
            put("devices", devices); put("events", JSONArray(events.toList()))
            put("addresses", JSONArray(localAddresses().filter { it != "127.0.0.1" }))
            put("photos",photos.json())
        }.toString()
    }
    fun close() {
        closed = true
        rootWorker.shutdownNow()
        executor.execute { updater.close();sharing.close();station.close(); mrr.close(); root.close() }
        executor.shutdown()
    }
}

fun localAddresses(): Set<String> = try {
    NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp }
        .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>()
        .map { it.hostAddress ?: "" }.filter { it.isNotBlank() }.toSet() + "127.0.0.1"
} catch (_: Exception) { setOf("127.0.0.1") }
