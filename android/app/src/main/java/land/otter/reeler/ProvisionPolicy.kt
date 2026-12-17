package land.otter.reeler

/** Only the appliance's declared permissions and dedicated hardware features.
 * The enum maps one-to-one to fixed operations in the existing root broker. */
internal enum class ProvisionStep(val command:String,val label:String,val permission:String?=null) {
    OVERLAY("overlay","Overlay"),
    ACCESSIBILITY("accessibility","Accessibility"),
    CAMERA("cameraaccess","Camera","android.permission.CAMERA"),
    SCAN("permission scan","Bluetooth scanning","android.permission.BLUETOOTH_SCAN"),
    CONNECT("permission connect","Bluetooth connection access","android.permission.BLUETOOTH_CONNECT"),
    ADVERTISE("permission advertise","Bluetooth advertising","android.permission.BLUETOOTH_ADVERTISE"),
    COARSE("permission coarse","Approximate location","android.permission.ACCESS_COARSE_LOCATION"),
    FINE("permission fine","Location","android.permission.ACCESS_FINE_LOCATION"),
    BACKGROUND("permission background","Background location","android.permission.ACCESS_BACKGROUND_LOCATION"),
    NOTIFICATIONS("permission notifications","Notifications","android.permission.POST_NOTIFICATIONS"),
    LOCATION("locationenable","Location services"),
    BLUETOOTH("bluetoothenable","Bluetooth radio"),
    BLE_SCAN_POLICY("blescanpolicy","Continuous BLE scan settings"),
    BATTERY("batteryexempt","Battery optimization exemption")
}

internal object ProvisionPolicy {
    fun blePermissions(sdk:Int):List<ProvisionStep> = if(sdk>=31)
        listOf(ProvisionStep.SCAN,ProvisionStep.CONNECT,ProvisionStep.ADVERTISE)
    else listOf(ProvisionStep.COARSE,ProvisionStep.FINE)+if(sdk>=29)listOf(ProvisionStep.BACKGROUND) else emptyList()
    /** Permissions precede radio activation, foreground location precedes
     * background location. No location permission or location switch on 31+. */
    fun required(sdk:Int,ble:Boolean,camera:Boolean,overlay:Boolean):List<ProvisionStep> = buildList {
        add(ProvisionStep.ACCESSIBILITY)
        if(overlay)add(ProvisionStep.OVERLAY)
        if(camera)add(ProvisionStep.CAMERA)
        if(ble){
            addAll(blePermissions(sdk))
            if(sdk<31)add(ProvisionStep.LOCATION)
            // DeviceConfig-based timeout control is not available on legacy Android.
            if(sdk>=31)add(ProvisionStep.BLE_SCAN_POLICY)
            add(ProvisionStep.BLUETOOTH)
        }
        if(sdk>=33)add(ProvisionStep.NOTIFICATIONS)
        add(ProvisionStep.BATTERY)
    }
    fun missing(required:List<ProvisionStep>,satisfied:(ProvisionStep)->Boolean)=required.filterNot(satisfied)
}

/** Readback is evidence of persisted settings, not of actual radio duty cycle.
 * Refresh periodically without rewriting matching values. */
internal class BlePolicyVerification {
    @Volatile private var nextCheck=0L
    @Volatile var verified=false
        private set
    fun due(now:Long)=now>=nextCheck
    fun record(now:Long,ok:Boolean){
        verified=ok
        nextCheck=now+if(ok)300000L else 30000L
    }
}
