package land.otter.reeler

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.util.Log

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) {
            context.startForegroundService(Intent(context, ApplianceService::class.java))
        }
    }
}

class ApplianceService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var core: ApplianceCore? = null
    private var server: AdminServer? = null
    private var overlay: Button? = null
    private var presentation:LinearLayout?=null
    private var presentationTexts:List<TextView> = emptyList()
    private var destroyed = false
    private var maintenance = true
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("appliance", "Rover Reeler", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, notification("Appliance monitoring and controls"))
        val appliance = ApplianceCore(this) { state -> handler.post { if(!destroyed){
            maintenance=state?.maintenance ?: true
            setOverlay(state!=null)
            setPresentation(state)
        } } }
        core = appliance
        try {
            server = AdminServer(this, appliance).also { it.start(5000, false) }
            appliance.start()
        } catch (e: Exception) {
            Log.e("Reeler", "Could not start configuration website", e)
            manager.notify(1, notification("Web server failed: ${e.message}"))
            stopSelf()
        }
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "land.otter.reeler.MAINTENANCE") core?.enterMaintenance()
        return START_STICKY
    }
    private fun notification(text: String): Notification =
        Notification.Builder(this, "appliance")
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentTitle("Rover Reeler").setContentText(text)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setOngoing(true).build()
    private fun setOverlay(visible: Boolean) {
        val wm = getSystemService(WindowManager::class.java)
        if (!visible) {
            overlay?.let { runCatching { wm.removeView(it) } }
            overlay = null
            return
        }
        if (overlay != null) {
            overlay?.text = if (maintenance) "▶" else "⚙"
            overlay?.contentDescription = if (maintenance) "Resume Rover Reeler" else "Enter Rover Reeler maintenance"
            val params = overlay?.layoutParams as? WindowManager.LayoutParams
            if (params != null) {
                val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    (if (!maintenance) WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON else 0)
                if (params.flags != flags) { params.flags = flags; runCatching { wm.updateViewLayout(overlay, params) } }
            }
            return
        }
        val button = Button(this).apply {
            text = if (maintenance) "▶" else "⚙"
            contentDescription = if (maintenance) "Resume Rover Reeler" else "Enter Rover Reeler maintenance"
            textSize = 15f
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            setPadding(0, 0, 0, 0)
            setOnClickListener {
                if (maintenance) core?.resumeFromOverlay()
                else {
                    core?.enterMaintenance()
                    startActivity(Intent(this@ApplianceService, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                }
            }
        }
        val size = (40 * resources.displayMetrics.density).toInt()
        val params = WindowManager.LayoutParams(size, size, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                (if (!maintenance) WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON else 0), PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.END
            y = (32 * resources.displayMetrics.density).toInt()
        }
        try { wm.addView(button, params); overlay = button }
        catch (e: Exception) { Log.e("Reeler", "Could not show settings overlay", e) }
    }
    private fun dp(n:Int)=(n*resources.displayMetrics.density).toInt()
    /** A passive window, never an activity or a touch target. It does not take
     * focus, hold the display on, or interfere with the underlying app's
     * startup navigation. Android 12+ permits touches through sufficiently
     * translucent application overlay windows. Keep its opacity below 0.8. */
    private fun setPresentation(state:PhoneOverlay?) {
        val content=state?.presentation
        val wm=getSystemService(WindowManager::class.java)
        if(content==null||state==null){
            presentation?.let { runCatching { wm.removeView(it) } }
            presentation=null;presentationTexts=emptyList()
            return
        }
        val lines=listOf("ROVER REELER  •  "+state.nickname,content.heading,state.activity,content.detail,
            "MRR chat: ${state.command} help  ·  ${state.command} modes")
        if(presentation==null){
            val card=LinearLayout(this).apply {
                orientation=LinearLayout.VERTICAL
                gravity=Gravity.CENTER
                setPadding(dp(18),dp(16),dp(18),dp(16))
                background=GradientDrawable().apply {
                    setColor(Color.rgb(13,22,33));cornerRadius=dp(18).toFloat()
                    setStroke(dp(1),Color.rgb(94,173,213))
                }
                importantForAccessibility=android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
            val texts=lines.mapIndexed { i,line ->
                TextView(this).apply {
                    text=line;gravity=Gravity.CENTER
                    textSize=when(i){0->12f;1->26f;2->19f;else->15f}
                    setTextColor(if(i==0||i==4)Color.rgb(170,220,245) else Color.WHITE)
                    if(i==1||i==2)setTypeface(typeface,Typeface.BOLD)
                    setPadding(0,dp(if(i==1||i==4)8 else 3),0,dp(3))
                    maxLines=if(i==1)2 else 3
                    card.addView(this,LinearLayout.LayoutParams(-1,-2))
                }
            }
            val width=(resources.displayMetrics.widthPixels-dp(32)).coerceAtMost(dp(420)).coerceAtLeast(dp(180))
            val params=WindowManager.LayoutParams(width,-2,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT).apply {
                gravity=Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL;y=dp(40);alpha=0.75f
            }
            try { wm.addView(card,params);presentation=card;presentationTexts=texts }
            catch(e:Exception){Log.e("Reeler","Could not show appliance presentation",e)}
        }else presentationTexts.zip(lines).forEach { (view,line)->if(view.text!=line)view.text=line }
    }
    override fun onDestroy() {
        destroyed = true
        setOverlay(false)
        setPresentation(null)
        server?.stop()
        core?.close()
        super.onDestroy()
    }
}
