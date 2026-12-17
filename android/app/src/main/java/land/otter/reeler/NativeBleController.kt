package land.otter.reeler

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.ParcelUuid
import android.os.SystemClock
import org.json.JSONObject
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.atomic.AtomicInteger

internal object NativeBlePermissions {
    fun required():List<String> = ProvisionPolicy.blePermissions(Build.VERSION.SDK_INT).mapNotNull { it.permission }
    fun missing(context:Context)=required().filter { context.checkSelfPermission(it)!=PackageManager.PERMISSION_GRANTED }
}

/** All mutable radio/session state belongs to Station's core executor.
 * Android callbacks only enqueue bounded messages. A single filtered scanner
 * and one legacy nonconnectable advertising set serve all controllers. */
@SuppressLint("MissingPermission")
internal class NativeBleController(
    private val context:Context,
    private val executor:ScheduledExecutorService,
    private val targets:()->Set<String>,
    private val phoneFlags:()->Int,
    private val generation:()->Long,
    private val physical:(String,InputCode,Long)->Unit,
    private val changed:()->Unit,
    private val displayChanged:()->Unit={}
):AutoCloseable {
    private data class Seen(val sequence:BleSequence=BleSequence(),var last:Long=0,var rssi:Int=0,
        var build:Int?=null,var uptime:Int?=null,var presses:Long=0,var lastSeq:Int?=null,
        var gapMs:Long?=null,var deliveryMs:Long?=null)
    private val seen=LinkedHashMap<String,Seen>()
    private val uuid=ParcelUuid.fromString(BleProtocol.UUID)
    private val pendingCallbacks=AtomicInteger()
    @Volatile private var closed=false
    private var scanner:BluetoothLeScanner?=null
    @Volatile private var scanCallback:ScanCallback?=null
    private var scanStartedAt=0L
    private var lastTargetReport=0L
    private var nextScanRecovery=0L
    private var scanRestarts=0L
    private var advertiser:BluetoothLeAdvertiser?=null
    private var advCallback:AdvertisingSetCallback?=null
    private var advertising:AdvertisingSet?=null
    private var advBusy=false
    private var advDeadline=0L
    private var nextScan=0L
    private var nextAdv=0L
    private var eventsAllowedAt=0L
    private var lastAdvAt=0L
    private var statusCounter=0
    private var roundRobin=0
    private var lastFlags=-1
    private var lastTargets=emptySet<String>()
    private var lastOnline=emptySet<String>()
    private var lastError:String?=null
    private var scanStatus="Waiting for Bluetooth"
    private var txStatus="Idle"
    private data class Receipt(val id:String,val boot:Long,val seq:Int,val expires:Long)
    private var receipt:Receipt?=null
    private var receiptSent:Receipt?=null
    private var receiverRegistered=false
    private val stateReceiver=object:BroadcastReceiver(){
        override fun onReceive(context:Context?,intent:Intent?) { enqueue { displayChanged();tick() } }
    }
    fun start(){
        if(receiverRegistered||closed)return
        val filter=IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON);addAction(Intent.ACTION_SCREEN_OFF)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        receiverRegistered=runCatching {
            if(Build.VERSION.SDK_INT>=33)context.registerReceiver(stateReceiver,filter,Context.RECEIVER_EXPORTED)
            else context.registerReceiver(stateReceiver,filter)
        }.isSuccess
        tick()
    }
    private var received=0L
    private var repeats=0L
    private var stale=0L
    private var ackCount=0L
    private fun now()=SystemClock.elapsedRealtime()
    private fun enqueue(block:()->Unit){
        if(!closed)runCatching { executor.execute { if(!closed)block() } }
    }
    private fun adapter():BluetoothAdapter?=context.getSystemService(BluetoothManager::class.java)?.adapter
    private fun onlineIds(t:Long)=if(scanCallback==null)emptySet() else seen.filterValues { t-it.last<BleProtocol.ONLINE_MS }.keys.toSet()
    fun online(id:String)=scanCallback!=null&&seen[id]?.let { now()-it.last<BleProtocol.ONLINE_MS }==true
    fun devices(t:Long=now()):List<ControllerDevice> = onlineIds(t).sorted().map { id ->
        ControllerDevice(id,id,"Reeler Controller "+id.takeLast(6))
    }
    fun diagnostics(id:String):JSONObject?=seen[id]?.let { s ->
        JSONObject().put("rssi",s.rssi).put("lastSeenMs",(now()-s.last).coerceAtLeast(0))
            .put("firmware",s.build?.let { "1.0.0-dev.$it" } ?: JSONObject.NULL)
            .put("uptimeMinutes",s.uptime ?: JSONObject.NULL).put("boot",s.sequence.boot)
            .put("receivedPresses",s.presses).put("reportGapMs",s.gapMs ?: JSONObject.NULL)
            .put("deliveryMs",s.deliveryMs ?: JSONObject.NULL)
    }
    fun json()=JSONObject().put("scan",scanStatus).put("advertising",txStatus)
        .put("error",lastError ?: JSONObject.NULL).put("permissions",NativeBlePermissions.missing(context).isEmpty())
        .put("received",received).put("duplicates",repeats).put("stale",stale).put("acknowledged",ackCount)
        .put("scanRestarts",scanRestarts).put("lastTargetReportMs",if(lastTargetReport==0L)JSONObject.NULL else (now()-lastTargetReport).coerceAtLeast(0))
    /** Policy changes need a fresh scan registration, not a radio restart.
     * Allow the Bluetooth service to consume the updated configuration. */
    fun policyChanged(){
        if(closed)return
        stopScan();nextScan=now()+1000;scanStatus="Applying continuous scan settings";changed()
    }
    private fun stopScan(){
        val callback=scanCallback;scanCallback=null
        if(callback!=null)runCatching { scanner?.stopScan(callback) }
        scanner=null
    }
    private fun stopAdvertise(){
        val callback=advCallback;advCallback=null
        if(callback!=null)runCatching { advertiser?.stopAdvertisingSet(callback) }
        advertiser=null;advertising=null;advBusy=false;receiptSent=null
    }
    private fun resetRadio(reason:String,t:Long){
        if(scanStatus==reason&&txStatus=="Unavailable"&&scanCallback==null&&advCallback==null)return
        stopScan();stopAdvertise();receipt=null;lastOnline=emptySet()
        nextScan=t+1000;nextAdv=t+1000
        scanStatus=reason;txStatus="Unavailable";changed()
    }
    fun tick(t:Long=now()){
        if(closed)return
        if(!context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)){
            resetRadio("This phone has no BLE radio",t);return
        }
        val missing=NativeBlePermissions.missing(context)
        if(missing.isNotEmpty()){
            resetRadio("Waiting for automatic Bluetooth permission setup",t);return
        }
        if(Build.VERSION.SDK_INT<31&&context.getSystemService(LocationManager::class.java)?.isLocationEnabled==false){
            resetRadio("Waiting for automatic Location setup",t);return
        }
        val a=runCatching { adapter() }.getOrNull()
        if(a==null){resetRadio("Bluetooth unavailable",t);return}
        if(!runCatching { a.isEnabled }.getOrDefault(false)){resetRadio("Waiting for automatic Bluetooth activation",t);return}
        val known=targets()
        // Recover a silently stalled filtered scanner at bounded intervals.
        // Do not restart the radio on every screen transition or button.
        if(scanCallback!=null&&known.isNotEmpty()&&t>=nextScanRecovery&&t-maxOf(scanStartedAt,lastTargetReport)>=12000){
            stopScan();scanRestarts++;nextScanRecovery=t+30000;nextScan=t
            scanStatus="Recovering BLE scan";changed()
        }
        if(scanCallback==null&&t>=nextScan)startScan(a,t)
        // Retain receive history for mapped controllers even when offline.
        // Unknown devices age out; bound the discovery table.
        seen.entries.removeAll { (id,s)->id !in known&&t-s.last>30000 }
        val online=onlineIds(t)
        if(online!=lastOnline){lastOnline=online;changed()}
        if(advBusy&&t>=advDeadline)advertiseFailed("Bluetooth advertising callback timed out",t)
        refreshStatus(t,a)
    }
    private fun startScan(a:BluetoothAdapter,t:Long){
        nextScan=t+5000
        val sc=runCatching { a.bluetoothLeScanner }.getOrNull()
        if(sc==null){scanStatus="BLE scanner unavailable";changed();return}
        val callback=object:ScanCallback(){
            override fun onScanResult(callbackType:Int,result:ScanResult){accept(this,result)}
            override fun onBatchScanResults(results:MutableList<ScanResult>){results.forEach { accept(this,it) }}
            override fun onScanFailed(errorCode:Int){
                enqueue {
                    if(scanCallback!==this)return@enqueue
                    stopScan();stopAdvertise();scanStatus="BLE scan failed ($errorCode); retrying";txStatus="Unavailable";nextScan=now()+5000;changed()
                }
            }
        }
        scanner=sc;scanCallback=callback
        val started=runCatching {
            val filter=ScanFilter.Builder().setServiceData(uuid,byteArrayOf(0x10),byteArrayOf(0xf0.toByte())).build()
            val settings=ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES).setReportDelay(0).build()
            sc.startScan(listOf(filter),settings,callback)
        }
        if(started.isFailure){stopScan();scanStatus="BLE scan could not start: "+started.exceptionOrNull()?.message}
        else {scanStatus="Listening";scanStartedAt=t;eventsAllowedAt=t;lastError=null}
        changed()
    }
    private fun accept(callback:ScanCallback,result:ScanResult){
        if(scanCallback!==callback||closed)return
        val packet=result.scanRecord?.getServiceData(uuid)?.let(BleProtocol::decode) ?: return
        if(packet.kind !in BleProtocol.HEARTBEAT..BleProtocol.UPTIME)return
        val timestamp=result.timestampNanos/1000000L
        val arrival=now()
        // Drop stale/batched reports before even entering the core executor.
        if(timestamp>arrival+50||arrival-timestamp>BleProtocol.ONLINE_MS)return
        if(packet.button!=null&&arrival-timestamp>BleProtocol.EVENT_MS)return
        val epoch=generation()
        if(pendingCallbacks.incrementAndGet()>32){pendingCallbacks.decrementAndGet();return}
        try{
            executor.execute {
                try{
                    if(!closed&&scanCallback===callback)receive(packet,result.rssi,timestamp,epoch)
                }finally{pendingCallbacks.decrementAndGet()}
            }
        }catch(_:java.util.concurrent.RejectedExecutionException){pendingCallbacks.decrementAndGet()}
    }
    private fun receive(p:BleProtocol.Packet,rssi:Int,t:Long,epoch:Long){
        val current=now()
        val registered=p.id in targets()
        if(registered)lastTargetReport=maxOf(lastTargetReport,t)
        var s=seen[p.id]
        val discovered=s==null
        if(s==null){
            if(seen.size>=64){
                val evict=seen.entries.filter { it.key !in targets() }.minByOrNull { it.value.last }?.key ?: return
                seen.remove(evict)
            }
            s=Seen();seen[p.id]=s
        }
        val oldBoot=s.sequence.boot
        val result=s.sequence.observe(p)
        if(!result.current)return
        val newBoot=oldBoot!=p.boot
        val returned=current-s.last>=BleProtocol.ONLINE_MS
        if(s.last>0&&t>s.last)s.gapMs=t-s.last
        s.deliveryMs=(current-t).coerceAtLeast(0)
        s.last=maxOf(s.last,t);s.rssi=rssi
        if(newBoot){s.build=null;s.uptime=null;s.lastSeq=null}
        if(p.kind==BleProtocol.BUILD)s.build=p.seq
        if(p.kind==BleProtocol.UPTIME)s.uptime=p.seq
        if(p.button!=null){
            if(result.press){
                received++;s.presses++;s.lastSeq=p.seq
                // Acknowledge receipt even if Station rejects a busy press.
                // Never make an ACK a prerequisite for accepting physical input.
                if(registered&&current-t<=BleProtocol.EVENT_MS){
                    receipt=Receipt(p.id,p.boot,p.seq,current+BleProtocol.EVENT_MS)
                    if(current>=eventsAllowedAt&&epoch==generation())physical(p.id,InputCode(4,p.button!!,1),t)
                    else stale++
                    refreshStatus(current,runCatching { adapter() }.getOrNull())
                }
            }else repeats++
        }
        if(discovered||returned||newBoot){lastOnline=onlineIds(current);changed()}
    }
    private fun refreshStatus(t:Long,a:BluetoothAdapter?){
        val ids=targets().filter { online(it)&&seen[it]?.sequence?.boot!=0L }.sorted()
        val flags=phoneFlags()
        val ack=receipt?.takeIf { t<it.expires&&it.id in ids&&seen[it.id]?.sequence?.boot==it.boot }
        if(ack==null)receipt=null
        if(ids.isEmpty()){
            if(advCallback!=null)stopAdvertise()
            if(txStatus!="Idle"&&scanCallback!=null){txStatus="Idle";changed()}
            return
        }
        if(a==null||scanCallback==null)return
        if(advBusy||t<nextAdv)return
        val force=flags!=lastFlags||ids.toSet()!=lastTargets||ack!=receiptSent
        if(!force&&t-lastAdvAt<350)return
        val id=ack?.id ?: ids[(roundRobin++ and Int.MAX_VALUE)%ids.size]
        val boot=seen[id]!!.sequence.boot
        val sequence=ack?.seq ?: (++statusCounter and 0xffff)
        val packet=BleProtocol.Packet(BleProtocol.STATUS or flags or (if(ack!=null)BleProtocol.ACK else 0),id,boot,sequence)
        val data=AdvertiseData.Builder().addServiceData(uuid,BleProtocol.encode(packet)).build()
        lastFlags=flags;lastTargets=ids.toSet();lastAdvAt=t;receiptSent=ack
        val set=advertising
        if(set!=null){
            advBusy=true;advDeadline=t+2000
            runCatching { set.setAdvertisingData(data) }.onFailure { advertiseFailed("Status update failed: "+it.message,t) }
            return
        }
        if(advCallback!=null)return
        val ad=runCatching { a.bluetoothLeAdvertiser }.getOrNull()
        if(ad==null){advertiseFailed("Phone does not expose BLE advertising; buttons still work",t);return}
        val callback=object:AdvertisingSetCallback(){
            override fun onAdvertisingSetStarted(set:AdvertisingSet?,txPower:Int,status:Int){
                enqueue {
                    if(advCallback!==this){runCatching { ad.stopAdvertisingSet(this) };return@enqueue}
                    advBusy=false
                    if(status==ADVERTISE_SUCCESS&&set!=null){advertising=set;txStatus="Broadcasting";lastError=null;if(receiptSent!=null)ackCount++;changed();refreshStatus(now(),a)}
                    else advertiseFailed("BLE status advertising failed ($status); buttons still work",now())
                }
            }
            override fun onAdvertisingDataSet(set:AdvertisingSet?,status:Int){
                enqueue {
                    if(advCallback!==this||advertising!==set)return@enqueue
                    advBusy=false
                    if(status!=ADVERTISE_SUCCESS)advertiseFailed("BLE status update failed ($status)",now())
                    else {if(receiptSent!=null)ackCount++;refreshStatus(now(),a)}
                }
            }
            override fun onAdvertisingSetStopped(set:AdvertisingSet?){
                enqueue { if(advCallback===this)advertiseFailed("BLE status advertising stopped",now()) }
            }
        }
        advertiser=ad;advCallback=callback;advBusy=true;advDeadline=t+3000
        val parameters=AdvertisingSetParameters.Builder().setLegacyMode(true).setConnectable(false)
            .setScannable(false).setInterval(AdvertisingSetParameters.INTERVAL_LOW).setTxPowerLevel(AdvertisingSetParameters.TX_POWER_MEDIUM).build()
        runCatching { ad.startAdvertisingSet(parameters,data,null,null,null,callback) }
            .onFailure { advertiseFailed("BLE status advertising unavailable: "+it.message,t) }
    }
    private fun advertiseFailed(message:String,t:Long){
        stopAdvertise();nextAdv=t+5000;txStatus="Retrying";lastError=message;changed()
    }
    override fun close(){
        closed=true;stopScan();stopAdvertise();seen.clear()
        if(receiverRegistered){runCatching { context.unregisterReceiver(stateReceiver) };receiverRegistered=false}
    }
}
