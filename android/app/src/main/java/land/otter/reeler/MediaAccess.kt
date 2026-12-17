package land.otter.reeler

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.CompletableFuture
import kotlin.math.roundToInt

enum class Surface { OTHER, HOME, READY, BLOCKED, UNKNOWN, UNAVAILABLE }
data class MediaResult(val surface: Surface, val message: String, val dispatched: Boolean = false, val completed: Boolean = false)

/** Generic app-profile executor. No app-specific code or private media APIs. */
class MediaAccess : AccessibilityService() {
    companion object {
        @Volatile var connected: MediaAccess? = null
            private set
    }
    private val main = Handler(Looper.getMainLooper())
    override fun onServiceConnected() { super.onServiceConnected(); connected = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onDestroy() { if (connected === this) connected = null; super.onDestroy() }
    private fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val task = FutureTask(block); main.post(task)
        return try { task.get(3,TimeUnit.SECONDS) } finally { task.cancel(false) }
    }
    private data class Page(val surface: Surface,val nodes: List<AccessibilityNodeInfo> = emptyList(),val bounds: Rect = Rect())
    private fun labels(n: AccessibilityNodeInfo) =
        listOfNotNull(n.text?.toString(),n.contentDescription?.toString()).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    private fun matches(n: AccessibilityNodeInfo,target: String): Boolean {
        if(!n.isVisibleToUser || n.isPassword || target.isBlank()) return false
        if(target.startsWith("id:")) {
            val id = n.viewIdResourceName ?: return false
            return id == target.removePrefix("id:") || id.substringAfterLast('/') == target.removePrefix("id:")
        }
        return labels(n).any { it.equals(target,ignoreCase=true) }
    }
    private fun inspect(profile: ActivityProfile): Page {
        val active = rootInActiveWindow ?: return Page(Surface.UNKNOWN)
        val activeWindow=windows.firstOrNull { it.id==active.windowId }
        // An explicit teaching overlay can be the last touched window. Only
        // resolve through our own overlay to the focused application.
        val root=if(active.packageName?.toString()==packageName &&
            activeWindow?.type in setOf(AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY,AccessibilityWindowInfo.TYPE_SYSTEM))
            windows.firstOrNull { it.type==AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused }?.root ?: active
            else active
        val pkg = root.packageName?.toString()
        if(pkg != profile.packageId) return Page(if(pkg in setOf("com.android.permissioncontroller","com.google.android.permissioncontroller","com.android.systemui")) Surface.BLOCKED else Surface.OTHER)
        val nodes = ArrayList<AccessibilityNodeInfo>()
        val queue = ArrayDeque<AccessibilityNodeInfo>(); queue.add(root)
        while(queue.isNotEmpty() && nodes.size < 700) {
            val n = queue.removeFirst(); nodes.add(n)
            if(queue.size < 700) for(i in 0 until minOf(n.childCount,100)) n.getChild(i)?.let { if(queue.size < 700) queue.add(it) }
        }
        val blocked = nodes.any { n ->
            n.isPassword || labels(n).any { label ->
                val t=label.lowercase(java.util.Locale.ROOT)
                listOf("confirm your identity","verify it's you","verify it’s you","security challenge","suspicious activity",
                    "captcha","action blocked","sign in to continue","log in to continue","enter your password").any { t.contains(it) }
            }
        }
        val bounds = Rect().also { root.getBoundsInScreen(it) }
        val ready = profile.readyTarget.isBlank() || nodes.any { matches(it,profile.readyTarget) }
        return Page(if(blocked) Surface.BLOCKED else if(ready) Surface.READY else Surface.HOME,nodes,bounds)
    }
    private fun click(n: AccessibilityNodeInfo,profile: ActivityProfile): Boolean {
        var node: AccessibilityNodeInfo?=n
        repeat(4) {
            val current=node ?: return false
            if(current.packageName?.toString()!=profile.packageId || current.isPassword) return false
            if(current.isClickable && current.isEnabled) return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            node=current.parent
        }
        return false
    }
    fun probe(profile: ActivityProfile): MediaResult = onMain {
        val surface=inspect(profile).surface
        MediaResult(surface,when(surface) {
            Surface.READY -> "Ready"
            Surface.HOME -> "Ready-screen target not visible"
            Surface.BLOCKED -> "App needs human attention"
            Surface.OTHER -> "Selected app is not foreground"
            else -> "App screen unavailable"
        })
    }
    /** Human maintenance text entry, never part of a recorded activity.
     * Do not keep the text, expose it through state or use a shell command. */
    fun enterText(text:String,allowed:()->Boolean):Boolean = onMain {
        if(!allowed()) return@onMain false
        val node=rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return@onMain false
        if(!node.isEditable || !node.isEnabled || !node.isVisibleToUser) return@onMain false
        val args=Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,text) }
        allowed() && node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,args)
    }
    /** Derive a unique semantic target from the demonstrated point. If the
     * app does not expose a suitable control, teach a relative gesture. */
    private fun targetAt(page: Page,x:Int,y:Int,clickable:Boolean):String? {
        val matchesAt=page.nodes.filter { n ->
            if(!n.isVisibleToUser || n.isEditable || n.isPassword) false
            else if(clickable && !n.isClickable) false
            else Rect().also { n.getBoundsInScreen(it) }.contains(x,y)
        }.sortedBy { n ->
            val b=Rect().also { n.getBoundsInScreen(it) }
            b.width().toLong()*b.height()
        }
        for(n in matchesAt) {
            val id=listOfNotNull(n.viewIdResourceName?.let { "id:$it" })
            val text=labels(n).filter { it.length<=100 }
            // Prefer the demonstrated visible label for a click, so a changed
            // state such as Like -> Unlike is not accidentally toggled.
            val candidates=if(clickable) text+id else id+text
            for(t in candidates) {
                if(t.length in 1..180 && t.none { it.isISOControl() } && page.nodes.count { matches(it,t) }==1) return t
            }
        }
        return null
    }
    fun teachReady(profile:ActivityProfile,g:ScreenGesture):String = onMain {
        val page=inspect(profile)
        check(page.surface in setOf(Surface.READY,Surface.HOME)) { "Open the selected app and finish any human setup first" }
        targetAt(page,g.x,g.y,false) ?: error("This part of the screen has no unique UI control. Choose another, or use app-only readiness.")
    }
    /** Let the user prepare the target screen before testing a draft. */
    fun confirmOnPhone(profile:ActivityProfile,allowed:()->Boolean,label:String) {
        val result=CompletableFuture<Boolean>()
        val wm=getSystemService(WindowManager::class.java)
        val bar=onMain {
            val view=LinearLayout(this).apply {
                orientation=LinearLayout.HORIZONTAL
                addView(Button(this@MediaAccess).apply {
                    text=label
                    setOnClickListener {
                        if(allowed() && inspect(profile).surface in setOf(Surface.READY,Surface.HOME)) result.complete(true)
                        else Toast.makeText(this@MediaAccess,"Open the selected app first",Toast.LENGTH_SHORT).show()
                    }
                })
                addView(Button(this@MediaAccess).apply {
                    text="Cancel"
                    setOnClickListener { result.complete(false) }
                })
            }
            wm.addView(view,WindowManager.LayoutParams(-2,-2,WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT).apply { gravity=Gravity.TOP or Gravity.CENTER_HORIZONTAL })
            view
        }
        try {
            val deadline=android.os.SystemClock.elapsedRealtime()+30000
            while(allowed() && android.os.SystemClock.elapsedRealtime()<deadline) {
                try { check(result.get(200,TimeUnit.MILLISECONDS)) { "Test cancelled" };return }
                catch(_:java.util.concurrent.TimeoutException) {}
            }
            error("Test timed out or maintenance ended")
        } finally {
            onMain { runCatching { wm.removeViewImmediate(bar) } }
            Thread.sleep(150)
        }
    }
    /** Explicit one-shot teaching surface. No background touch monitoring,
     * no grabbing the touchscreen, and no recording of text or passwords. */
    fun capturePhysicalGesture(profile:ActivityProfile,allowed:()->Boolean,prepare:Boolean=false):ScreenGesture {
        val result=CompletableFuture<ScreenGesture>()
        val wm=getSystemService(WindowManager::class.java)
        var overlay:View?=null
        fun remove() { overlay?.let { runCatching { wm.removeViewImmediate(it) } };overlay=null }
        fun add(view:View,full:Boolean) {
            remove()
            val params=WindowManager.LayoutParams(if(full)-1 else -2,if(full)-1 else -2,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT).apply { gravity=Gravity.TOP or Gravity.CENTER_HORIZONTAL }
            wm.addView(view,params);overlay=view
        }
        fun arm() {
            check(allowed() && inspect(profile).surface in setOf(Surface.READY,Surface.HOME)) {
                "Open the selected app and finish any human setup first"
            }
            val surface=TextView(this).apply {
                text="Teach one tap or swipe"
                setTextColor(Color.WHITE); textSize=16f; gravity=Gravity.TOP or Gravity.CENTER_HORIZONTAL
                setBackgroundColor(0x18000000)
                setPadding(0,64,0,0)
            }
            var x=0f; var y=0f; var start=0L
            surface.setOnTouchListener { _,e->
                when(e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { x=e.rawX;y=e.rawY;start=e.eventTime }
                    MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL ->
                        result.completeExceptionally(IllegalStateException("Use one finger to teach a tap or swipe"))
                    MotionEvent.ACTION_UP -> {
                        val swipe=kotlin.math.hypot((e.rawX-x).toDouble(),(e.rawY-y).toDouble())>20.0
                        result.complete(ScreenGesture(x.roundToInt(),y.roundToInt(),
                            if(swipe)e.rawX.roundToInt() else x.roundToInt(),
                            if(swipe)e.rawY.roundToInt() else y.roundToInt(),
                            (e.eventTime-start).toInt().coerceIn(50,1200),swipe))
                    }
                }
                true
            }
            add(surface,true)
        }
        try {
            onMain {
                if(prepare) {
                    val bar=LinearLayout(this).apply {
                        orientation=LinearLayout.HORIZONTAL
                        addView(Button(this@MediaAccess).apply {
                            text="Record next touch"
                            setOnClickListener {
                                try { arm() }
                                catch(e:Exception) { Toast.makeText(this@MediaAccess,e.message?:"Open the selected app",Toast.LENGTH_SHORT).show() }
                            }
                        })
                        addView(Button(this@MediaAccess).apply {
                            text="Cancel"
                            setOnClickListener { result.completeExceptionally(IllegalStateException("Recording cancelled")) }
                        })
                    }
                    add(bar,false)
                } else arm()
            }
            val deadline=android.os.SystemClock.elapsedRealtime()+(if(prepare)45000 else 15000)
            while(allowed() && android.os.SystemClock.elapsedRealtime()<deadline) {
                try { return result.get(200,TimeUnit.MILLISECONDS) }
                catch(_:java.util.concurrent.TimeoutException) {}
            }
            error("No gesture recorded. Start teaching again and touch the phone.")
        } finally {
            onMain { remove() }
            Thread.sleep(150)
        }
    }
    fun teachGesture(profile:ActivityProfile,g:ScreenGesture,semantic:Boolean=true):ActionStep = onMain {
        val page=inspect(profile)
        check(page.surface in setOf(Surface.READY,Surface.HOME)) { "Open the selected app and finish any human setup before recording" }
        val b=page.bounds
        check(b.width()>50 && b.height()>50 && b.contains(g.x,g.y) && b.contains(g.toX,g.toY)) { "Demonstrate the gesture inside the selected app" }
        if(semantic && !g.swipe) targetAt(page,g.x,g.y,true)?.let { return@onMain ActionStep(StepKind.CLICK,it) }
        fun x(v:Int)=((v-b.left)*100f/b.width()).roundToInt().coerceIn(1,99)
        fun y(v:Int)=((v-b.top)*100f/b.height()).roundToInt().coerceIn(1,99)
        ActionStep(if(g.swipe) StepKind.SWIPE else StepKind.TAP,x=x(g.x),y=y(g.y),
            toX=x(g.toX),toY=y(g.toY),duration=g.duration)
    }
    private fun step(profile: ActivityProfile,s: ActionStep,root: RootAccess,allowed: ()->Boolean): Boolean {
        if(!allowed()) return false
        if(s.kind==StepKind.WAIT) {
            if(probe(profile).surface !in setOf(Surface.READY,Surface.HOME)) return false
            Thread.sleep(s.duration.toLong()); return allowed()
        }
        if(s.kind==StepKind.KEY) {
            return probe(profile).surface in setOf(Surface.READY,Surface.HOME) && allowed() && root.key(s.key).ok
        }
        if(s.kind==StepKind.CLICK) return onMain {
            if(!allowed()) return@onMain false
            val page=inspect(profile)
            if(page.surface !in setOf(Surface.READY,Surface.HOME)) return@onMain false
            val nodes=page.nodes.filter { matches(it,s.target) }
            nodes.size==1 && allowed() && click(nodes.single(),profile)
        }
        // Use exactly the same privileged touch path as remote maintenance.
        val points=onMain {
            if(!allowed()) return@onMain null
            val page=inspect(profile)
            if(page.surface !in setOf(Surface.READY,Surface.HOME)) return@onMain null
            val b=page.bounds
            if(b.width()<50 || b.height()<50) return@onMain null
            fun x(v:Int)=(b.left+b.width()*v/100f).roundToInt()
            fun y(v:Int)=(b.top+b.height()*v/100f).roundToInt()
            intArrayOf(x(s.x),y(s.y),x(s.toX),y(s.toY))
        } ?: return false
        if(!allowed())return false
        val r=if(s.kind==StepKind.SWIPE) root.swipe(points[0],points[1],points[2],points[3],s.duration)
            else root.tap(points[0],points[1])
        check(r.ok) { r.message }
        return allowed()
    }
    fun runSequence(profile: ActivityProfile,steps: List<ActionStep>,root: RootAccess,allowed: ()->Boolean): MediaResult {
        var dispatched=false
        for(s in steps) {
            if(!allowed()) return MediaResult(Surface.UNKNOWN,"Action cancelled",dispatched)
            if(!step(profile,s,root,allowed)) {
                val state=probe(profile)
                return MediaResult(state.surface,"Action stopped: ${state.message}. Check configured target or gesture.",dispatched)
            }
            if(s.kind!=StepKind.WAIT) dispatched=true
            if(s.kind==StepKind.CLICK || s.kind==StepKind.KEY) Thread.sleep(180)
        }
        val state=probe(profile)
        return MediaResult(state.surface,if(steps.isEmpty()) "No action assigned" else "Configured action completed",dispatched,completed=true)
    }
    fun perform(profile: ActivityProfile,control: Control,root: RootAccess,allowed: ()->Boolean): MediaResult {
        val state=probe(profile)
        if(state.surface!=Surface.READY) return state
        return runSequence(profile,profile.buttons[control].orEmpty(),root,allowed)
    }
}
