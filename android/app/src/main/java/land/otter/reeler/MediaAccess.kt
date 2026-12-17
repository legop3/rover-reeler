package land.otter.reeler

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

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
        val root = rootInActiveWindow ?: return Page(Surface.UNKNOWN)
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
    // Explicit owner-only inspection of UI controls in the selected foreground app.
    // No content collection, password fields, or background app inspection.
    fun targets(profile: ActivityProfile): JSONArray = onMain {
        val page=inspect(profile)
        if(page.surface !in setOf(Surface.READY,Surface.HOME)) return@onMain JSONArray()
        val choices=page.nodes.filter { it.isVisibleToUser && !it.isPassword && !it.isEditable }
            .filter { it.isClickable || it.viewIdResourceName != null }
            .mapNotNull { n ->
                val id=n.viewIdResourceName
                val label=labels(n).firstOrNull()?.take(100)
                val target=id?.let { "id:$it" } ?: label ?: return@mapNotNull null
                if(target.length>180 || target.any { it.isISOControl() }) null
                else JSONObject().put("target",target).put("label",label ?: id?.substringAfterLast('/') ?: target)
            }.distinctBy { it.getString("target") }.take(80)
        JSONArray(choices)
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
        val done=CountDownLatch(1); val success=AtomicBoolean()
        val started=onMain {
            if(!allowed()) return@onMain false
            val page=inspect(profile)
            if(page.surface !in setOf(Surface.READY,Surface.HOME)) return@onMain false
            if(s.kind==StepKind.CLICK) {
                val nodes=page.nodes.filter { matches(it,s.target) }
                // Ambiguous labels must be refined by the owner, not guessed.
                return@onMain nodes.size==1 && allowed() && click(nodes.single(),profile)
            }
            val b=page.bounds
            if(b.width()<50 || b.height()<50) return@onMain false
            fun x(v:Int)=b.left+b.width()*v/100f
            fun y(v:Int)=b.top+b.height()*v/100f
            val path=Path().apply {
                moveTo(x(s.x),y(s.y))
                if(s.kind==StepKind.SWIPE) lineTo(x(s.toX),y(s.toY))
            }
            val duration=if(s.kind==StepKind.TAP) 60L else s.duration.toLong()
            val gesture=GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path,0,duration)).build()
            allowed() && dispatchGesture(gesture,object: GestureResultCallback() {
                override fun onCompleted(description: GestureDescription?) { success.set(true); done.countDown() }
                override fun onCancelled(description: GestureDescription?) { done.countDown() }
            },main)
        }
        return started && (s.kind==StepKind.CLICK || (done.await(s.duration+2000L,TimeUnit.MILLISECONDS) && success.get() && allowed()))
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
