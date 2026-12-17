package land.otter.reeler

import android.content.Context
import android.os.SystemClock
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** Core executor owns scheduling, state and quiescence. One worker owns
 * network/download/install I/O. A durable attempt marker prevents an
 * interrupted or rejected automatic update from restarting in a loop. */
internal class AppUpdater(
    context:Context,private val root:RootAccess,
    private val enqueue:(()->Unit)->Unit,private val changed:()->Unit,
    private val automatic:()->Boolean,private val blocker:(Boolean)->String?,
    private val suspendForInstall:()->Boolean,private val resumeAfterFailure:()->Unit,
    private val log:(String)->Unit
):AutoCloseable {
    private val worker=Executors.newSingleThreadExecutor()
    private val download=ReleaseDownload(context)
    private val journal=AtomicFile(File(context.filesDir,"update-attempt.json"))
    private var attemptedCode=0
    private var lastResult:String?=null
    private var release:ReleasePolicy.Release?=null
    @Volatile private var phase="IDLE"
    private var detail="Waiting to check for updates"
    private var nextCheck=0L
    private var lastCheck=0L
    private var manual=false
    private var waiting:String?=null
    private var downloaded=0L
    private var closed=false
    val installing get()=phase=="INSTALLING"
    private val working get()=phase in setOf("CHECKING","DOWNLOADING","INSTALLING")
    init{
        // A successful replacement is confirmed by the new running build,
        // not a shell result from the process that Android may terminate.
        runCatching {
            if(journal.baseFile.exists()||File(journal.baseFile.path+".bak").exists()){
                val saved=JSONObject(journal.readFully().toString(Charsets.UTF_8))
                attemptedCode=saved.getInt("code")
                val version=saved.getString("version")
                lastResult=if(BuildConfig.VERSION_CODE==attemptedCode)"Update to $version completed"
                    else if(BuildConfig.VERSION_CODE>attemptedCode)"Previous update superseded by "+BuildConfig.VERSION_NAME
                    else saved.optString("error").ifBlank { "Update to $version was interrupted; automatic retry disabled for this release" }
                if(BuildConfig.VERSION_CODE>=attemptedCode)journal.delete()
            }
        }.onFailure { lastResult="Could not read previous update status" }
        download.cleanup()
    }
    fun json()=JSONObject().put("phase",phase).put("detail",detail).put("automatic",automatic())
        .put("availableVersion",release?.version ?: JSONObject.NULL).put("availableCode",release?.code ?: JSONObject.NULL)
        .put("bytes",downloaded).put("totalBytes",release?.apk?.size ?: 0)
        .put("lastCheck",lastCheck).put("lastResult",lastResult ?: JSONObject.NULL)
        .put("waiting",waiting ?: JSONObject.NULL).put("requested",manual)
        .put("automaticBlocked",release?.code?.let { it==attemptedCode&&it>BuildConfig.VERSION_CODE } ?: false)
    fun checkNow(){
        check(!working){"Update operation in progress"}
        check(!manual){"Cancel the pending installation before checking again"}
        download.cleanup()
        waiting=null;release=null;downloaded=0
        phase="CHECKING";detail="Checking official Android releases";changed()
        worker.execute {
            val result=runCatching { download.latest() }
            enqueue {
                if(closed)return@enqueue
                lastCheck=System.currentTimeMillis()
                nextCheck=SystemClock.elapsedRealtime()+if(result.isSuccess)ReleasePolicy.CHECK_INTERVAL else ReleasePolicy.RETRY_INTERVAL
                result.onSuccess { candidate->
                    if(candidate.code>BuildConfig.VERSION_CODE){
                        release=candidate;phase="AVAILABLE";detail="Update ${candidate.version} available"
                    }else{phase="CURRENT";detail="Installed version is current"}
                }.onFailure { phase="ERROR";detail=it.message ?: "Update check failed" }
                changed()
            }
        }
    }
    fun requestInstall(){
        check(!working){"Update operation in progress"}
        check(release!=null&&phase in setOf("AVAILABLE","READY","ERROR")){"Check for an available update first"}
        manual=true;waiting=null
        if(phase!="READY")startDownload() else changed()
    }
    fun cancelPending(){
        check(!installing){"Installation has already started"}
        manual=false;waiting=null
        if(phase=="READY"){
            download.cleanup();downloaded=0
            phase="AVAILABLE";detail="Update ${release?.version} available"
        }
        changed()
    }
    private fun startDownload(){
        val candidate=release ?: return
        phase="DOWNLOADING";detail="Downloading ${candidate.version}";downloaded=0;changed()
        worker.execute {
            var reportAt=0L
            val result=runCatching {
                download.download(candidate){bytes->
                    val now=SystemClock.elapsedRealtime()
                    if(now-reportAt>=500){reportAt=now;enqueue { if(!closed&&phase=="DOWNLOADING"){downloaded=bytes;changed()} }}
                }
            }
            enqueue {
                if(closed)return@enqueue
                if(result.isSuccess){phase="READY";detail="Verified APK ready";downloaded=candidate.apk.size}
                else {phase="ERROR";detail=result.exceptionOrNull()?.message ?: "Update download failed";manual=false
                    nextCheck=SystemClock.elapsedRealtime()+ReleasePolicy.RETRY_INTERVAL}
                changed()
            }
        }
    }
    fun tick(){
        if(closed||working)return
        val now=SystemClock.elapsedRealtime()
        if(phase!="READY"&&now>=nextCheck){checkNow();return}
        val candidate=release ?: return
        val auto=automatic()&&candidate.code!=attemptedCode
        if(!manual&&!auto){if(waiting!=null){waiting=null;changed()};return}
        val reason=blocker(!manual)
        if(reason!=waiting){waiting=reason;changed()}
        if(reason!=null)return
        when(phase){
            "AVAILABLE" -> startDownload()
            "READY" -> install(candidate)
        }
    }
    private fun writeAttempt(candidate:ReleasePolicy.Release,error:String?=null){
        val record=JSONObject().put("code",candidate.code).put("version",candidate.version)
        if(error!=null)record.put("error",error)
        val out=journal.startWrite()
        try{out.write(record.toString().toByteArray(Charsets.UTF_8));journal.finishWrite(out)}
        catch(e:Exception){journal.failWrite(out);throw e}
    }
    private fun install(candidate:ReleasePolicy.Release){
        // Recheck quiescence synchronously on core immediately before
        // admitting installation; no settings or activity work can start.
        if(!suspendForInstall()){waiting="Waiting for appliance to become idle";changed();return}
        try{writeAttempt(candidate)}catch(e:Exception){
            phase="ERROR";detail="Could not save update attempt: "+e.message;manual=false
            resumeAfterFailure();changed();return
        }
        attemptedCode=candidate.code
        phase="INSTALLING";detail="Installing ${candidate.version}; Reeler will restart";waiting=null;manual=false
        log("Installing Reeler ${candidate.version}");changed()
        worker.execute {
            val result=runCatching { download.verify(candidate);root.installUpdate() }
            // Package replacement normally kills this process. If it survives,
            // report the result as unconfirmed, never as a successful upgrade.
            enqueue {
                if(closed)return@enqueue
                val reply=result.getOrNull()
                if(reply?.ok==true){
                    detail="Android accepted installation; awaiting replacement"
                    changed()
                    // A still-running old process is not evidence of success.
                    worker.execute {
                        try{Thread.sleep(15000)}catch(_:InterruptedException){return@execute}
                        enqueue { if(!closed&&installing)failed(candidate,"Android accepted installation but the old service is still running") }
                    }
                }else failed(candidate,reply?.message ?: result.exceptionOrNull()?.message ?: "APK installation failed")
            }
        }
    }
    private fun failed(candidate:ReleasePolicy.Release,message:String){
        detail=message;lastResult="Update to ${candidate.version} failed: $message"
        runCatching { writeAttempt(candidate,lastResult) }
        phase="ERROR";downloaded=0;download.cleanup()
        nextCheck=SystemClock.elapsedRealtime()+ReleasePolicy.RETRY_INTERVAL
        resumeAfterFailure();log(lastResult!!);changed()
    }
    override fun close(){closed=true;worker.shutdownNow()}
}
