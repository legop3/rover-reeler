package land.otter.reeler

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** The Activity only owns camera/display resources while foreground. The
 * runtime owns a generation-scoped session; Station owns the lifecycle. */
internal class PhotoBoothRuntime(
    private val context:Context,private val root:RootAccess,private val library:PhotoLibrary,
    private val server:()->String,private val changed:()->Unit,private val captured:()->Unit,private val audience:()->Audience
):ActivityRuntime,AutoCloseable {
    data class Session(val profile:ActivityProfile,val preview:Boolean,val server:String)
    companion object {
        @Volatile var current:PhotoBoothRuntime?=null
            private set
    }
    private val main=Handler(Looper.getMainLooper())
    private val io=Executors.newSingleThreadExecutor()
    private val saving=AtomicBoolean()
    @Volatile private var session:Session?=null
    @Volatile private var view:PhotoBoothActivity?=null
    @Volatile private var frameReady=false
    @Volatile private var error:String?=null
    @Volatile private var lastCapture:String?=null
    @Volatile private var closed=false
    init { current=this }
    fun permissionGranted()=context.checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED
    private var cameraInventory:Map<String,String> = emptyMap()
    private var nextCameraScan=0L
    @Synchronized fun cameraId(facing:String):String? {
        val now=android.os.SystemClock.elapsedRealtime()
        if(now>=nextCameraScan){
            cameraInventory=runCatching {
                val manager=context.getSystemService(CameraManager::class.java)
                manager.cameraIdList.mapNotNull { id->
                    when(manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)){
                        CameraCharacteristics.LENS_FACING_FRONT->"front" to id
                        CameraCharacteristics.LENS_FACING_BACK->"back" to id
                        else->null
                    }
                }.distinctBy { it.first }.toMap()
            }.getOrDefault(emptyMap())
            nextCameraScan=now+10000
        }
        return cameraInventory[facing]
    }
    fun hasCamera(facing:String)=cameraId(facing)!=null
    fun json()=JSONObject().put("front",hasCamera("front")).put("back",hasCamera("back"))
        .put("permission",permissionGranted()).put("error",error ?: JSONObject.NULL).put("lastCapture",lastCapture ?: JSONObject.NULL)
    fun session()=session
    fun isCurrent(s:Session)=!closed&&session===s
    fun attach(activity:PhotoBoothActivity,s:Session):Boolean {
        if(!isCurrent(s))return false
        view=activity;frameReady=false;error=null;changed();return true
    }
    fun detach(activity:PhotoBoothActivity) {
        if(view===activity){view=null;frameReady=false;changed()}
    }
    fun ready(activity:PhotoBoothActivity,s:Session) {
        if(view===activity&&isCurrent(s)&&!frameReady){frameReady=true;changed()}
    }
    fun failed(activity:PhotoBoothActivity,s:Session,message:String) {
        if(view===activity&&isCurrent(s)){frameReady=false;error=message;changed()}
    }
    override fun launch(profile:ActivityProfile,preview:Boolean,allowed:()->Boolean):RootAccess.Result {
        if(closed||!allowed())return RootAccess.Result(false,"Photo Booth is closed or cancelled")
        if(!hasCamera(profile.photo.camera))return RootAccess.Result(false,"Selected camera is unavailable")
        if(!permissionGranted())return RootAccess.Result(false,"Waiting for automatic camera setup. Check Overview.")
        if(!allowed())return RootAccess.Result(false,"Cancelled")
        val next=Session(profile,preview,server())
        session=next;frameReady=false;error=null
        if(!allowed()){if(session===next)deactivate();return RootAccess.Result(false,"Cancelled")}
        val result=root.launchBooth()
        if((!result.ok||!allowed())&&session===next)deactivate()
        return result
    }
    override fun probe(profile:ActivityProfile):MediaResult {
        val s=session
        if(s==null||s.profile!=profile||view==null)return MediaResult(Surface.OTHER,"Photo Booth is not foreground")
        error?.let { return MediaResult(Surface.BLOCKED,it) }
        return if(frameReady)MediaResult(Surface.READY,"Photo Booth ready",completed=true)
        else MediaResult(Surface.HOME,"Starting camera")
    }
    override fun navigate(profile:ActivityProfile,steps:List<ActionStep>,allowed:()->Boolean)=probe(profile)
    override fun perform(profile:ActivityProfile,control:Control,allowed:()->Boolean):MediaResult {
        val s=session ?: return MediaResult(Surface.OTHER,"Photo Booth is not open")
        val task=FutureTask {
            val activity=view
            if(!allowed()||!isCurrent(s)||s.preview||s.profile!=profile||activity==null||!frameReady)
                MediaResult(Surface.OTHER,"Photo Booth is not ready",notStarted=true)
            else activity.control(control)
        }
        main.post(task)
        return try { task.get(3,TimeUnit.SECONDS) } finally { task.cancel(false) }
    }
    fun canCapture()=!saving.get()
    val countdownActive get()=view?.captureInProgress==true
    /** Capture is a deliberate physical-button operation. Once the shutter
     * fires the photo is preserved even if the activity subsequently exits. */
    @Synchronized fun save(s:Session,frames:List<Bitmap>,callback:(String)->Unit) {
        if(!isCurrent(s)||s.preview||!saving.compareAndSet(false,true)){callback("Photo capture unavailable");return}
        val contextAtCapture=audience()
        val capturedAt=System.currentTimeMillis()
        try {
            io.execute {
                val result=runCatching {
                    val bitmap=PhotoStrip.compose(frames,s.profile.photo,contextAtCapture,s.server,capturedAt)
                    try { library.capture(s.profile,s.server){ bitmap.compress(Bitmap.CompressFormat.JPEG,s.profile.photo.quality,it) } }
                    finally { if(frames.none { it===bitmap })bitmap.recycle() }
                }
                val record=result.getOrNull()
                if(record!=null)captured()
                val status=when {
                    record?.storage==PhotoStorage.MEMORY -> "Local save failed; uploading photo"
                    record!=null -> "Photo saved"
                    else -> result.exceptionOrNull()?.message ?: "Photo could not be saved"
                }
                lastCapture=status
                saving.set(false);changed()
                main.post { callback(status) }
            }
        }catch(e:Exception){saving.set(false);lastCapture="Photo could not be saved";changed();callback("Photo could not be saved")}
    }
    @Synchronized override fun deactivate(){
        val old=session;session=null;frameReady=false;error=null
        val activity=view;view=null
        if(old!=null&&activity!=null)main.post { activity.stopSession(old) }
    }
    override fun close(){
        closed=true;deactivate();if(current===this)current=null
        io.shutdown()
    }
}
