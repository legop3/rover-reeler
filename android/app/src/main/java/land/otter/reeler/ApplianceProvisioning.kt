package land.otter.reeler

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject

/** Reads the actual app-side state, not command exit status. Core owns the
 * retry schedule; rootWorker runs the fixed broker operations off-core.
 * No extra root process, no Android permission dialog. */
@SuppressLint("MissingPermission")
internal class ApplianceProvisioning(private val context:Context,private val root:RootAccess) {
    private val pm=context.packageManager
    private val hasBle=pm.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)
    private val hasCamera=pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
    private val blePolicy=BlePolicyVerification()
    private val supportsBlePolicy=hasBle&&Build.VERSION.SDK_INT>=31
    fun repairDue(now:Long)=supportsBlePolicy&&blePolicy.due(now)
    fun required(overlay:Boolean)=ProvisionPolicy.required(Build.VERSION.SDK_INT,hasBle,hasCamera,overlay)
    fun satisfied(step:ProvisionStep):Boolean = runCatching {
        step.permission?.let { return@runCatching context.checkSelfPermission(it)==PackageManager.PERMISSION_GRANTED }
        when(step){
            ProvisionStep.OVERLAY -> Settings.canDrawOverlays(context)
            // Actual service connection matters, not just a secure setting.
            ProvisionStep.ACCESSIBILITY -> MediaAccess.connected!=null
            ProvisionStep.LOCATION -> context.getSystemService(LocationManager::class.java).isLocationEnabled
            ProvisionStep.BLUETOOTH -> context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled==true
            ProvisionStep.BLE_SCAN_POLICY -> blePolicy.verified
            ProvisionStep.BATTERY -> context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
            else -> false
        }
    }.getOrDefault(false)
    fun missing(overlay:Boolean)=ProvisionPolicy.missing(required(overlay),::satisfied)
    fun repair(overlay:Boolean):Map<ProvisionStep,RootAccess.Result> {
        val results=linkedMapOf<ProvisionStep,RootAccess.Result>()
        for(step in required(overlay)){
            if(!root.alive||Thread.currentThread().isInterrupted)break
            if(step==ProvisionStep.BLE_SCAN_POLICY){
                if(blePolicy.due(SystemClock.elapsedRealtime())){
                    val result=root.provision(step)
                    blePolicy.record(SystemClock.elapsedRealtime(),result.ok)
                    results[step]=result
                }
            }else if(!satisfied(step))results[step]=root.provision(step)
        }
        return results
    }
    fun json(overlay:Boolean,busy:Boolean,errors:Map<ProvisionStep,String>):JSONObject {
        val missing=missing(overlay)
        return JSONObject().put("busy",busy).put("ready",missing.isEmpty())
            .put("checks",JSONArray(required(overlay).map { step->
                JSONObject().put("label",step.label).put("ready",step !in missing)
                    .put("detail",if(step in missing)errors[step] ?: if(busy)"Checking Android state" else "Not confirmed by Android yet" else if(step==ProvisionStep.BLE_SCAN_POLICY)"Settings read back; actual reception must be verified" else JSONObject.NULL)
            }))
    }
}
