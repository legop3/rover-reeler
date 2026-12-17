package land.otter.reeler

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/** Main-thread renderer. The monotonic run deadline is authoritative even if
 * the core stalls. At most two synchronized flashes per second. */
internal class AttentionSignals(context:Context,private val screen:(Boolean)->Unit){
    private val handler=Handler(Looper.getMainLooper())
    private val camera=context.getSystemService(CameraManager::class.java)
    private var run:AttentionRun?=null
    private var torchId:String?=null
    private var torchOn=false
    private var tone:ToneGenerator?=null
    private var phase=false
    private val pulse=object:Runnable{
        override fun run(){
            val current=run ?: return
            if(current.expired(SystemClock.elapsedRealtime())){update(null);return}
            phase=!phase
            if(current.kind==AttentionKind.BEACON){
                if(current.settings.screen)screen(phase)
                if(current.settings.torch){
                    if(torchId==null)torchId=runCatching { camera.cameraIdList.firstOrNull { camera.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE)==true } }.getOrNull()
                    torchId?.let { id->if(runCatching { camera.setTorchMode(id,phase) }.isSuccess)torchOn=phase }
                }
            }
            val beep=if(current.kind==AttentionKind.BEACON)current.settings.beep else current.settings.attractSound
            if(beep&&phase)runCatching {
                if(tone==null)tone=ToneGenerator(AudioManager.STREAM_MUSIC,70)
                tone?.startTone(ToneGenerator.TONE_PROP_BEEP,100)
            }
            handler.postDelayed(this,if(current.kind==AttentionKind.BEACON)250L else 1500L)
        }
    }
    fun update(next:AttentionRun?){
        if(next==run)return
        handler.removeCallbacks(pulse)
        screen(false)
        if(torchOn)torchId?.let { runCatching { camera.setTorchMode(it,false) } }
        torchOn=false;torchId=null
        tone?.release();tone=null;phase=false
        run=next
        if(next!=null)handler.post(pulse)
    }
}
