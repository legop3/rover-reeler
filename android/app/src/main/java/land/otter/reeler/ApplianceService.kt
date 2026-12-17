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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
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
    private var presentationOwner:MediaAccess?=null
    private var destroyed = false
    private var maintenance = true
    private val signals by lazy { AttentionSignals(this) { on -> presentationOwner?.setBeaconPulse(on) } }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("appliance", "Rover Reeler", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, notification("Appliance monitoring and controls"))
        val appliance = ApplianceCore(this) { state -> handler.post { if(!destroyed){
            maintenance=state?.maintenance ?: true
            val presented=setPresentation(state?.message)
            signals.update(state?.attention)
            setOverlay(state!=null&&!presented)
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
    private fun setPresentation(message:String?):Boolean {
        val owner=MediaAccess.connected
        if(presentationOwner!==owner) {
            presentationOwner?.showPhonePresentation(null)
            presentationOwner=owner
        }
        // Never fall back to an opaque untrusted window: Android would block
        // gestures intended for the activity behind it. The notification and
        // remote web interface still provide maintenance access.
        return owner?.showPhonePresentation(message)==true
    }
    override fun onDestroy() {
        destroyed = true
        setOverlay(false)
        signals.update(null)
        setPresentation(null)
        server?.stop()
        core?.close()
        super.onDestroy()
    }
}
