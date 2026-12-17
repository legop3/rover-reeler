package land.otter.reeler

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.*
import android.hardware.camera2.*
import android.media.Image
import android.media.ImageReader
import android.media.MediaActionSound
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.TextView
import java.util.concurrent.atomic.AtomicBoolean

/** Fullscreen native attraction. No touch or chat action takes a picture.
 * Camera2 feeds a bounded YUV frame reader; only the newest frame is rendered.
 * Camera, countdown, and view are released when the activity leaves foreground. */
class PhotoBoothActivity:Activity() {
    private val main=Handler(Looper.getMainLooper())
    private var host:PhotoBoothRuntime?=null
    private var session:PhotoBoothRuntime.Session?=null
    private lateinit var imageView:ImageView
    private lateinit var message:TextView
    private var cameraReady=false
    private var promptIndex=0
    private val idlePrompt=object:Runnable {
        override fun run(){
            if(!resumed||!cameraReady||busy)return
            val prompts=if(session?.preview==true)listOf("Setup\npreview") else listOf("Right:\nTake photo","Left / side:\nEffects",effect.label)
            message.text=prompts[promptIndex%prompts.size]
            promptIndex++
            main.postDelayed(this,4000)
        }
    }
    private fun showIdle(text:String){
        main.removeCallbacks(idlePrompt)
        message.text=text
        main.postDelayed(idlePrompt,4000)
    }
    @Volatile private var generation=0
    @Volatile private var resumed=false
    @Volatile private var effect=PhotoEffect.NORMAL
    @Volatile private var latest:Bitmap?=null
    private var effectIndex=0
    @Volatile private var busy=false
    internal val captureInProgress get()=busy
    private var frozen=false
    private var cameraThread:HandlerThread?=null
    private var reader:ImageReader?=null
    private var camera:CameraDevice?=null
    private var captureSession:CameraCaptureSession?=null
    private var sound:MediaActionSound?=null
    private var countdownTone:ToneGenerator?=null

    override fun onCreate(state:Bundle?) {
        super.onCreate(state)
        window.decorView.systemUiVisibility=View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        // Separate the live image from text. Never crop or paint instructions
        // over the subject just to make the phone's aspect ratio fit.
        val container=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        imageView=ImageView(this).apply { scaleType=ImageView.ScaleType.FIT_CENTER }
        container.addView(imageView,LinearLayout.LayoutParams(-1,0,0.68f))
        message=TextView(this).apply {
            setTextColor(Color.WHITE);gravity=Gravity.CENTER
            setTypeface(Typeface.DEFAULT,Typeface.BOLD)
            includeFontPadding=false
            val pad=(8*resources.displayMetrics.density).toInt()
            setPadding(pad,pad,pad,pad)
            // Fit the largest lettering the actual status region allows.
            addOnLayoutChangeListener { _,l,t,r,b,ol,ot,orr,ob ->
                if(r>l&&b>t&&(r-l!=orr-ol||b-t!=ob-ot))
                    setAutoSizeTextTypeUniformWithConfiguration(1,maxOf(r-l,b-t),1,TypedValue.COMPLEX_UNIT_PX)
            }
        }
        container.addView(message,LinearLayout.LayoutParams(-1,0,0.32f))
        setContentView(container)
    }
    override fun onResume(){super.onResume();resumed=true;attach()}
    override fun onNewIntent(intent:Intent){super.onNewIntent(intent);if(resumed)attach()}
    override fun onPause(){resumed=false;stopCamera();host?.detach(this);session=null;super.onPause()}
    override fun onDestroy(){stopCamera();sound?.release();sound=null;super.onDestroy()}
    override fun onWindowFocusChanged(hasFocus:Boolean){
        super.onWindowFocusChanged(hasFocus)
        if(hasFocus)window.decorView.systemUiVisibility=5894 or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }
    internal fun stopSession(s:PhotoBoothRuntime.Session){
        if(session===s){stopCamera();host?.detach(this);session=null;finish()}
    }
    private fun attach(){
        val runtime=PhotoBoothRuntime.current
        val next=runtime?.session()
        if(runtime==null||next==null){finish();return}
        if(host===runtime&&session===next&&cameraThread!=null)return
        stopCamera();host?.detach(this)
        host=runtime;session=next
        if(!runtime.attach(this,next)){finish();return}
        effectIndex=0;effect=next.profile.photo.effects.first()
        promptIndex=0
        message.text="Starting\ncamera"
        if(!runtime.permissionGranted()){fail("Camera permission is missing");return}
        val id=runtime.cameraId(next.profile.photo.camera)
        if(id==null){fail("Selected camera unavailable");return}
        startCamera(id,next)
    }
    private fun fail(text:String) {
        val s=session ?: return
        main.removeCallbacks(idlePrompt);cameraReady=false
        message.text=text;host?.failed(this,s,text)
    }
    @SuppressLint("MissingPermission")
    private fun startCamera(id:String,s:PhotoBoothRuntime.Session){
        val manager=getSystemService(CameraManager::class.java)
        val gen=++generation
        val thread=HandlerThread("reeler-photo-camera").apply{start()}
        cameraThread=thread;val handler=Handler(thread.looper)
        val displayPending=AtomicBoolean()
        val front=s.profile.photo.camera=="front"
        try{
            val info=manager.getCameraCharacteristics(id)
            val sizes=info.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(ImageFormat.YUV_420_888)
                ?: error("Camera does not expose YUV frames")
            val active=info.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            val size=PhotoCameraGeometry.choose(sizes.map { PhotoCameraGeometry.Frame(it.width,it.height) },
                active?.let { PhotoCameraGeometry.Frame(it.width(),it.height()) })
            val sensor=info.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
            val stream=ImageReader.newInstance(size.width,size.height,ImageFormat.YUV_420_888,3)
            reader=stream
            var last=0L
            val renderer=FrameRenderer(size.width,size.height)
            stream.setOnImageAvailableListener({ source->
                val frame=runCatching{source.acquireLatestImage()}.getOrNull()
                if(frame!=null)frame.use {
                    if(generation!=gen||!resumed||SystemClock.elapsedRealtime()-last<66||!displayPending.compareAndSet(false,true))return@use
                    last=SystemClock.elapsedRealtime()
                    try{
                        val rotation=when(windowManager.defaultDisplay.rotation){android.view.Surface.ROTATION_90->90;android.view.Surface.ROTATION_180->180;android.view.Surface.ROTATION_270->270;else->0}
                        val degrees=if(front)(sensor+rotation)%360 else (sensor-rotation+360)%360
                        val frameEffect=effect
                        val bitmap=renderer.render(it,frameEffect,degrees,front,s.profile.photo.branding)
                        main.post {
                            displayPending.set(false)
                            if(generation!=gen||!resumed||session!==s||host?.isCurrent(s)!=true||effect!=frameEffect)return@post
                            latest=bitmap
                            if(!frozen)imageView.setImageBitmap(bitmap)
                            if(!cameraReady){cameraReady=true;showIdle(if(s.preview)"Setup\npreview" else "Right:\nTake photo")}
                            host?.ready(this,s)
                        }
                    }catch(e:Exception){displayPending.set(false);main.post{if(generation==gen)fail("Camera frame failed: "+(e.message ?: "Unknown error"))}}
                }
            },handler)
            manager.openCamera(id,object:CameraDevice.StateCallback(){
                override fun onOpened(device:CameraDevice){
                    main.post {
                        if(generation!=gen||!resumed){device.close();return@post}
                        camera=device
                        try {
                            device.createCaptureSession(listOf(stream.surface),object:CameraCaptureSession.StateCallback(){
                                override fun onConfigured(c:CameraCaptureSession){
                                    main.post {
                                        if(generation!=gen||!resumed){c.close();return@post}
                                        captureSession=c
                                        try {
                                            val request=device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                                addTarget(stream.surface)
                                                set(CaptureRequest.CONTROL_MODE,CaptureRequest.CONTROL_MODE_AUTO)
                                                val keys=info.availableCaptureRequestKeys.orEmpty()
                                                if(active!=null&&CaptureRequest.SCALER_CROP_REGION in keys)
                                                    set(CaptureRequest.SCALER_CROP_REGION,active)
                                                if(Build.VERSION.SDK_INT>=30&&CaptureRequest.CONTROL_ZOOM_RATIO in keys&&
                                                    info.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.contains(1f)==true)
                                                    set(CaptureRequest.CONTROL_ZOOM_RATIO,1f)
                                                if(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE in keys&&
                                                    info.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)?.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)==true)
                                                    set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
                                            }.build()
                                            c.setRepeatingRequest(request,null,handler)
                                        }catch(e:Exception){fail("Camera preview failed: "+e.message)}
                                    }
                                }
                                override fun onConfigureFailed(c:CameraCaptureSession){c.close();main.post{if(generation==gen)fail("Camera configuration failed")}}
                            },main)
                        }catch(e:Exception){fail("Camera preview failed: "+e.message)}
                    }
                }
                override fun onDisconnected(device:CameraDevice){device.close();main.post{if(generation==gen)fail("Camera disconnected")}}
                override fun onError(device:CameraDevice,code:Int){device.close();main.post{if(generation==gen)fail("Camera error ($code)")}}
            },main)
        }catch(e:Exception){fail("Could not open camera: "+e.message);stopCamera()}
    }
    /** Reuse large conversion buffers on the camera thread. Only the final
     * immutable-to-callers bitmap is allocated per displayed frame. */
    private class FrameRenderer(private val w:Int,private val h:Int) {
        private val pixels=IntArray(w*h)
        private val filtered=IntArray(w*h)
        private val raw=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
        fun render(frame:Image,e:PhotoEffect,rotation:Int,mirror:Boolean,branding:String):Bitmap {
        val planes=frame.planes
        val y=planes[0].buffer;val u=planes[1].buffer;val v=planes[2].buffer
        val yo=y.position();val uo=u.position();val vo=v.position()
        val ys=planes[0].rowStride;val us=planes[1].rowStride;val vs=planes[2].rowStride
        val yp=planes[0].pixelStride;val up=planes[1].pixelStride;val vp=planes[2].pixelStride
        for(row in 0 until h)for(col in 0 until w){
            val l=((y.get(yo+row*ys+col*yp).toInt() and 255)-16).coerceAtLeast(0)
            val cb=(u.get(uo+row/2*us+col/2*up).toInt() and 255)-128
            val cr=(v.get(vo+row/2*vs+col/2*vp).toInt() and 255)-128
            val r=((298*l+409*cr+128) shr 8).coerceIn(0,255)
            val g=((298*l-100*cb-208*cr+128) shr 8).coerceIn(0,255)
            val b=((298*l+516*cb+128) shr 8).coerceIn(0,255)
            pixels[row*w+col]=0xff000000.toInt() or (r shl 16) or (g shl 8) or b
        }
        PhotoEffects.renderInto(pixels,filtered,w,h,e)
        raw.setPixels(filtered,0,w,0,0,w,h)
        val transform=Matrix().apply { postRotate(rotation.toFloat());if(mirror)postScale(-1f,1f) }
        val bounds=RectF(0f,0f,w.toFloat(),h.toFloat())
        transform.mapRect(bounds);transform.postTranslate(-bounds.left,-bounds.top)
        val output=Bitmap.createBitmap(kotlin.math.round(bounds.width()).toInt().coerceAtLeast(1),
            kotlin.math.round(bounds.height()).toInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888)
        val canvas=Canvas(output);val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(raw,transform,paint)
        val scale=minOf(output.width,output.height).toFloat()
        if(e==PhotoEffect.FRAME){
            paint.style=Paint.Style.STROKE;paint.strokeWidth=scale*0.07f;paint.color=0xffff64ae.toInt()
            canvas.drawRect(0f,0f,output.width.toFloat(),output.height.toFloat(),paint)
            paint.strokeWidth=scale*0.025f;paint.color=0xffffdc64.toInt()
            canvas.drawRect(scale*0.045f,scale*0.045f,output.width-scale*0.045f,output.height-scale*0.045f,paint)
            paint.style=Paint.Style.FILL
            for(i in 0..7){
                paint.color=if(i%2==0)0xff6ce3ff.toInt() else 0xffffdc64.toInt()
                canvas.drawCircle(scale*0.09f+i*(output.width-scale*0.18f)/7,scale*0.09f,scale*0.018f,paint)
            }
        }
        if(branding.isNotEmpty()){
            paint.style=Paint.Style.FILL;paint.color=0xcc000000.toInt()
            canvas.drawRect(0f,output.height-scale*0.13f,output.width.toFloat(),output.height.toFloat(),paint)
            paint.color=Color.WHITE;paint.textAlign=Paint.Align.CENTER;paint.textSize=scale*0.065f;paint.typeface=Typeface.DEFAULT_BOLD
            while(paint.measureText(branding)>output.width*0.9f&&paint.textSize>8)paint.textSize*=0.9f
            canvas.drawText(branding,output.width/2f,output.height-scale*0.045f,paint)
        }
        return output
        }
    }
    internal fun control(control:Control):MediaResult {
        val s=session ?: return MediaResult(Surface.OTHER,"Photo Booth is closed")
        val runtime=host ?: return MediaResult(Surface.OTHER,"Photo Booth is closed")
        if(!runtime.isCurrent(s)||!resumed||s.preview)return MediaResult(Surface.OTHER,"Photo Booth is not active")
        if(busy)return MediaResult(Surface.READY,"Photo in progress",completed=true)
        if(control!=Control.LIKE){
            val effects=s.profile.photo.effects
            effectIndex=(effectIndex+if(control==Control.NEXT)1 else effects.size-1)%effects.size
            effect=effects[effectIndex];latest=null
            showIdle(effect.label)
            return MediaResult(Surface.READY,effect.label,dispatched=true,completed=true)
        }
        if(!runtime.canCapture())return MediaResult(Surface.READY,"Previous photo is still saving",completed=true)
        if(latest==null)return MediaResult(Surface.READY,"Wait for the camera frame",completed=true)
        main.removeCallbacks(idlePrompt)
        busy=true;val gen=generation
        val frames=mutableListOf<Bitmap>()
        val settings=s.profile.photo
        fun count(n:Int){
            if(generation!=gen||!resumed||!runtime.isCurrent(s))return
            if(n>0){
                message.text=n.toString()
                if(s.profile.photo.countdownSound)runCatching {
                    if(countdownTone==null)countdownTone=ToneGenerator(AudioManager.STREAM_MUSIC,70)
                    countdownTone?.startTone(if(n==1)ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_BEEP,if(n==1)180 else 100)
                }
                main.postDelayed({count(n-1)},1000);return
            }
            val bitmap=latest
            if(bitmap==null){busy=false;showIdle("No camera\nframe");return}
            frames.add(bitmap)
            frozen=true;imageView.setImageBitmap(bitmap)
            if(s.profile.photo.shutter)runCatching {
                if(sound==null)sound=MediaActionSound().apply{load(MediaActionSound.SHUTTER_CLICK)}
                sound?.play(MediaActionSound.SHUTTER_CLICK)
            }
            if(frames.size<settings.stripCount){
                message.text="Photo ${frames.size}\nof ${settings.stripCount}"
                main.postDelayed({
                    if(generation==gen&&resumed&&runtime.isCurrent(s)){
                        frozen=false;count(settings.stripInterval)
                    }
                },700)
                return
            }
            message.text="Saving\nphoto"
            runtime.save(s,frames.toList()){status->
                if(generation==gen&&resumed){
                    message.text=status
                    main.postDelayed({if(generation==gen&&resumed){busy=false;frozen=false;showIdle("Right:\nTake photo");latest?.let(imageView::setImageBitmap)}},1800)
                }
            }
        }
        count(s.profile.photo.countdown)
        return MediaResult(Surface.READY,"Photo countdown started",dispatched=true,completed=true)
    }
    private fun stopCamera(){
        generation++;busy=false;frozen=false;latest=null;cameraReady=false
        main.removeCallbacks(idlePrompt)
        countdownTone?.release();countdownTone=null
        if(::imageView.isInitialized)imageView.setImageDrawable(null)
        runCatching{captureSession?.close()};captureSession=null
        runCatching{camera?.close()};camera=null
        runCatching{reader?.close()};reader=null
        cameraThread?.quitSafely();cameraThread=null
    }
}
