package land.otter.reeler

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import org.json.JSONArray
import org.json.JSONObject
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Build
import android.util.TypedValue
import android.util.Log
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
data class MediaResult(val surface: Surface, val message: String, val dispatched: Boolean = false, val completed: Boolean = false, val notStarted:Boolean=false)

/** Generic app-profile executor. No app-specific code or private media APIs. */
class MediaAccess : AccessibilityService() {
    companion object {
        @Volatile var connected: MediaAccess? = null
            private set
    }
    private val main = Handler(Looper.getMainLooper())
    private val blockedLabels=listOf("confirm your identity","verify it's you","verify it’s you","security challenge","suspicious activity",
        "captcha","action blocked","sign in to continue","log in to continue","enter your password")
    override fun onServiceConnected() { super.onServiceConnected(); connected = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) { /* Inspect the current tree at selection and execution time. */ }
    override fun onInterrupt() {}
    override fun onUnbind(intent:android.content.Intent?):Boolean {
        showPhonePresentation(null)
        if(connected===this)connected=null
        return super.onUnbind(intent)
    }
    override fun onDestroy() {
        showPhonePresentation(null)
        if(connected===this)connected=null
        super.onDestroy()
    }
    private var phonePresentation:TextView?=null
    internal fun setBeaconPulse(on:Boolean){
        phonePresentation?.apply {
            setBackgroundColor(if(on)Color.WHITE else Color.BLACK)
            setTextColor(if(on)Color.BLACK else Color.WHITE)
        }
    }
    /** A trusted accessibility overlay permits touch-through even when fully
     * opaque on Android 12+. Unlike an activity, it does not replace the
     * foreground app or its accessibility tree. No extra service or timers. */
    internal fun showPhonePresentation(message:String?):Boolean {
        check(Looper.myLooper()==Looper.getMainLooper())
        val wm=getSystemService(WindowManager::class.java)
        if(message==null){
            phonePresentation?.let { runCatching { wm.removeViewImmediate(it) } }
            phonePresentation=null
            return false
        }
        phonePresentation?.let {
            if(it.text.toString()!=message){
                it.maxLines=message.count { ch->ch=='\n' }+1
                it.text=message
            }
            return true
        }
        val view=TextView(this).apply {
            text=message
            gravity=Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.BLACK)
            setTypeface(Typeface.DEFAULT,Typeface.BOLD)
            val padding=(8*resources.displayMetrics.density).toInt()
            setPadding(padding,padding,padding,padding)
            includeFontPadding=false
            maxLines=message.count { it=='\n' }+1
            // The actual window, not a normal UI font-size cap, sets the
            // upper bound. TextView fits the largest size without adding
            // lines beyond the intentional breaks or clipping the message.
            addOnLayoutChangeListener { _,left,top,right,bottom,oldLeft,oldTop,oldRight,oldBottom ->
                val width=right-left
                val height=bottom-top
                if(width>0&&height>0&&(width!=oldRight-oldLeft||height!=oldBottom-oldTop)){
                    setAutoSizeTextTypeUniformWithConfiguration(1,maxOf(2,width,height),1,TypedValue.COMPLEX_UNIT_PX)
                }
            }
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            systemUiVisibility=View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
        val params=WindowManager.LayoutParams(-1,-1,WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.OPAQUE).apply {
            gravity=Gravity.CENTER
            layoutInDisplayCutoutMode=WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            if(Build.VERSION.SDK_INT>=30)setFitInsetsTypes(0)
        }
        return try { wm.addView(view,params);phonePresentation=view;true }
        catch(e:Exception){Log.e("Reeler","Could not show full-screen appliance presentation",e);false}
    }
    private fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val task = FutureTask(block); main.post(task)
        return try { task.get(3,TimeUnit.SECONDS) } finally { task.cancel(false) }
    }
    private class Page(var surface: Surface,val nodes: List<AccessibilityNodeInfo> = emptyList(),val bounds: Rect = Rect(),val parents:List<Int> = emptyList()) {
        var identityCache:Pair<List<AccessibilityNodeInfo>,List<ElementIdentity>>?=null
    }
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
        val activeWindow=if(active.packageName?.toString()==packageName)windows.firstOrNull { it.id==active.windowId } else null
        // An explicit teaching overlay can be the last touched window. Only
        // resolve through our own overlay to the focused application.
        val root=if(active.packageName?.toString()==packageName &&
            activeWindow?.type in setOf(AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY,AccessibilityWindowInfo.TYPE_SYSTEM))
            windows.firstOrNull { it.type==AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused }?.root ?: active
            else active
        val pkg = root.packageName?.toString()
        if(pkg != profile.packageId) return Page(if(pkg in setOf("com.android.permissioncontroller","com.google.android.permissioncontroller","com.android.systemui")) Surface.BLOCKED else Surface.OTHER)
        val nodes = ArrayList<AccessibilityNodeInfo>()
        val parents=ArrayList<Int>()
        nodes.add(root);parents.add(-1)
        // Keep the hierarchy from this snapshot; querying node.parent for
        // hundreds of nodes individually adds binder round trips.
        var index=0
        while(index<nodes.size && nodes.size<700) {
            val n=nodes[index]
            for(i in 0 until minOf(n.childCount,100)) {
                if(nodes.size>=700)break
                n.getChild(i)?.let { nodes.add(it);parents.add(index) }
            }
            index++
        }
        val blocked = nodes.any { n ->
            n.isPassword || labels(n).any { label ->
                val t=label.lowercase(java.util.Locale.ROOT)
                blockedLabels.any { t.contains(it) }
            }
        }
        val bounds = Rect().also { root.getBoundsInScreen(it) }
        val page=Page(Surface.HOME,nodes,bounds,parents)
        val ready = !blocked && (profile.readyTarget.isBlank() || resolve(page,profile.readyTarget)!=null)
        page.surface=if(blocked) Surface.BLOCKED else if(ready) Surface.READY else Surface.HOME
        return page
    }
    /** Null means Android accepted the semantic click, not that the app
     * performed a particular business action such as a like. */
    private fun clickFailure(n:AccessibilityNodeInfo,profile:ActivityProfile):String? {
        var node:AccessibilityNodeInfo?=n
        repeat(12) {
            val current=node ?: return "No clickable element or parent"
            if(current.packageName?.toString()!=profile.packageId||current.isPassword||current.isEditable)
                return "Target cannot be clicked by a recorded action"
            if(!current.isEnabled)return "Target is disabled"
            if(current.isClickable||current.actionList.any { it.id==AccessibilityNodeInfo.ACTION_CLICK })
                return if(current.performAction(AccessibilityNodeInfo.ACTION_CLICK))null else "Android rejected the click"
            node=current.parent
        }
        return "No clickable element or parent"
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
    private fun safe(value:CharSequence?) = value?.toString()?.trim()?.takeIf { it.length<=180 && it.none(Char::isISOControl) }.orEmpty()
    private fun usable(n:AccessibilityNodeInfo)=n.isVisibleToUser && !n.isPassword && !n.isEditable && n.isEnabled
    private fun identities(page:Page):Pair<List<AccessibilityNodeInfo>,List<ElementIdentity>> {
        page.identityCache?.let { return it }
        val all=page.nodes.map { node->
            if(node.isPassword || node.isEditable)ElementIdentity()
            else ElementIdentity(safe(node.viewIdResourceName),safe(node.text),safe(node.contentDescription),safe(node.className))
        }
        val visible=page.nodes.indices.filter { usable(page.nodes[it]) }
        val result=visible.map { page.nodes[it] } to visible.map { index->
            var parent=page.parents[index]
            val scope=ArrayList<String>()
            repeat(5) {
                if(parent>=0) {
                    val p=all[parent]
                    listOf("id" to p.id,"description" to p.description,"text" to p.text)
                        .filter { (_,v)->v.isNotEmpty() && v.length<=165 }.forEach { (k,v)->scope.add("$k:$v") }
                    parent=page.parents[parent]
                }
            }
            all[index].copy(context=scope)
        }
        page.identityCache=result
        return result
    }
    private fun clickable(n:AccessibilityNodeInfo,profile:ActivityProfile):Boolean {
        var node:AccessibilityNodeInfo?=n
        repeat(12) {
            val current=node ?: return false
            if(current.packageName?.toString()!=profile.packageId || !usable(current))return false
            if(current.isClickable || current.actionList.any { it.id==AccessibilityNodeInfo.ACTION_CLICK })return true
            node=current.parent
        }
        return false
    }
    private fun resolve(page:Page,target:String):AccessibilityNodeInfo? {
        val selector=ElementSelector.decode(target)
        if(selector==null)return page.nodes.filter { matches(it,target) }.singleOrNull()
        // In routine input, inspect only selector fields that matter and
        // ancestor context only for matching candidates. Teaching still builds
        // the full identity inventory. No node is cached across snapshots.
        page.identityCache?.let { (visible,identities)->return selector.resolve(identities)?.let { visible[it] } }
        return selector.resolveMatching(page.nodes.size){index->
            val n=page.nodes[index]
            if(selector.id.isNotEmpty()&&safe(n.viewIdResourceName)!=selector.id)return@resolveMatching false
            if(selector.text.isNotEmpty()&&safe(n.text)!=selector.text)return@resolveMatching false
            if(selector.description.isNotEmpty()&&safe(n.contentDescription)!=selector.description)return@resolveMatching false
            if(selector.role.isNotEmpty()&&safe(n.className)!=selector.role)return@resolveMatching false
            if(!usable(n))return@resolveMatching false
            if(selector.scope.isEmpty())return@resolveMatching true
            val field=selector.scope.substringBefore(':')
            val expected=selector.scope.substringAfter(':',"")
            if(expected.isEmpty()||expected.length>165)return@resolveMatching false
            var parent=page.parents[index]
            repeat(5){
                if(parent<0)return@resolveMatching false
                val ancestor=page.nodes[parent]
                if(!ancestor.isPassword&&!ancestor.isEditable){
                    val value=when(field){
                        "id"->safe(ancestor.viewIdResourceName)
                        "text"->safe(ancestor.text)
                        "description"->safe(ancestor.contentDescription)
                        else->""
                    }
                    if(value==expected)return@resolveMatching true
                }
                parent=page.parents[parent]
            }
            false
        }?.let { page.nodes[it] }
    }
    private data class Choice(val node:AccessibilityNodeInfo,val selector:ElementSelector,val bounds:Rect,val resourceSelector:ElementSelector?)
    private fun choices(page:Page,profile:ActivityProfile,x:Int,y:Int,requireClick:Boolean):List<Choice> {
        val (nodes,identities)=identities(page)
        return nodes.indices.mapNotNull { index->
            val n=nodes[index]
            val bounds=Rect().also { n.getBoundsInScreen(it) }
            if(!bounds.contains(x,y) || (requireClick && !clickable(n,profile)))return@mapNotNull null
            val selector=ElementSelector.choose(identities,index) ?: return@mapNotNull null
            Choice(n,selector,bounds,ElementSelector.byResource(identities,index))
        }.sortedBy { it.bounds.width().toLong()*it.bounds.height() }.distinctBy { it.selector }.take(10)
    }
    /** The remote picker shows the actual accessible elements under the
     * pointer, including labels inside clickable parents. Selecting never taps. */
    fun inspectElements(profile:ActivityProfile,g:ScreenGesture,width:Int,height:Int,ready:Boolean):JSONArray = onMain {
        val page=inspect(profile)
        check(page.surface in setOf(Surface.READY,Surface.HOME)) { "Open the selected app and finish any human setup first" }
        JSONArray(choices(page,profile,g.x,g.y,!ready).map { c->
            val b=c.bounds
            JSONObject().put("target",c.selector.encode()).put("label",c.selector.label())
                .put("description",c.selector.description).put("text",c.selector.text).put("id",c.selector.id)
                .put("resourceTarget",c.resourceSelector?.encode() ?: JSONObject.NULL)
                .put("role",c.selector.role.substringAfterLast('.'))
                .put("scope",c.selector.scope).put("occurrence",c.selector.occurrence+1).put("count",c.selector.count)
                .put("x",b.left.toDouble()/width).put("y",b.top.toDouble()/height)
                .put("width",b.width().toDouble()/width).put("height",b.height().toDouble()/height)
        })
    }
    fun teachReady(profile:ActivityProfile,g:ScreenGesture):String = onMain {
        val page=inspect(profile)
        check(page.surface in setOf(Surface.READY,Surface.HOME)) { "Open the selected app and finish any human setup first" }
        choices(page,profile,g.x,g.y,false).firstOrNull()?.selector?.encode()
            ?: error("No identifiable UI element here. Choose another control.")
    }
    /** Android's direct gesture API avoids starting an input subprocess for
     * every touch. All caller paths share the same bounded completion check. */
    private fun beginTouch(g:ScreenGesture,allowed:()->Boolean):CompletableFuture<Boolean>? {
        if(!allowed()||connected!==this)return null
        val result=CompletableFuture<Boolean>()
        val path=Path().apply { moveTo(g.x.toFloat(),g.y.toFloat());if(g.swipe)lineTo(g.toX.toFloat(),g.toY.toFloat()) }
        val gesture=GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path,0,
            if(g.swipe)g.duration.toLong() else 45L)).build()
        val accepted=dispatchGesture(gesture,object:GestureResultCallback() {
            override fun onCompleted(gestureDescription:GestureDescription) { result.complete(true) }
            override fun onCancelled(gestureDescription:GestureDescription) { result.complete(false) }
        },main)
        return if(accepted)result else null
    }
    private fun awaitTouch(result:CompletableFuture<Boolean>?,duration:Int,allowed:()->Boolean):Boolean =
        result!=null&&result.get(duration.toLong()+1500,TimeUnit.MILLISECONDS)&&allowed()
    fun dispatchTouch(g:ScreenGesture,allowed:()->Boolean):Boolean =
        awaitTouch(onMain { beginTouch(g,allowed) },g.duration,allowed)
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
        if(semantic && !g.swipe) {
            val target=choices(page,profile,g.x,g.y,true).firstOrNull()?.selector?.encode()
                ?: error("No selectable UI element here. Choose an element or explicitly record a position tap.")
            return@onMain ActionStep(StepKind.CLICK,target)
        }
        fun x(v:Int)=((v-b.left)*100f/b.width()).roundToInt().coerceIn(1,99)
        fun y(v:Int)=((v-b.top)*100f/b.height()).roundToInt().coerceIn(1,99)
        ActionStep(if(g.swipe) StepKind.SWIPE else StepKind.TAP,x=x(g.x),y=y(g.y),
            toX=x(g.toX),toY=y(g.toY),duration=g.duration)
    }
    private data class StepPlan(val surface:Surface,val failure:String?=null,
        val touch:CompletableFuture<Boolean>?=null,val preflightRejected:Boolean=false,val dispatched:Boolean=false)
    /** Resolve readiness and the current step against ONE fresh snapshot.
     * Semantic clicks execute on the same main-thread turn as resolution.
     * No hierarchy or node is reused across separate physical presses. */
    private fun step(profile:ActivityProfile,s:ActionStep,root:RootAccess,allowed:()->Boolean,requireReady:Boolean):StepPlan {
        if(!allowed())return StepPlan(Surface.UNKNOWN,"Action cancelled")
        val plan=onMain {
            if(!allowed())return@onMain StepPlan(Surface.UNKNOWN,"Action cancelled")
            val page=inspect(profile)
            if(requireReady&&page.surface!=Surface.READY)
                return@onMain StepPlan(page.surface,ActionDiagnostics.surfaceReason(page.surface),preflightRejected=true)
            if(page.surface !in setOf(Surface.READY,Surface.HOME))
                return@onMain StepPlan(page.surface,ActionDiagnostics.surfaceReason(page.surface))
            when(s.kind){
                StepKind.CLICK -> {
                    val node=resolve(page,s.target)
                    val reason=when {
                        !allowed() -> "Action cancelled"
                        node==null -> "Target missing, hidden or not uniquely identifiable"
                        else -> clickFailure(node,profile)
                    }
                    StepPlan(page.surface,reason,dispatched=reason==null)
                }
                StepKind.TAP,StepKind.SWIPE -> {
                    val b=page.bounds
                    if(b.width()<50||b.height()<50)return@onMain StepPlan(page.surface,"App window bounds are too small")
                    fun x(v:Int)=(b.left+b.width()*v/100f).roundToInt()
                    fun y(v:Int)=(b.top+b.height()*v/100f).roundToInt()
                    val touch=beginTouch(ScreenGesture(x(s.x),y(s.y),x(s.toX),y(s.toY),s.duration,s.kind==StepKind.SWIPE),allowed)
                    StepPlan(page.surface,if(touch==null)if(allowed())"Android did not accept the gesture" else "Action cancelled" else null,
                        touch,dispatched=touch!=null)
                }
                else -> StepPlan(page.surface)
            }
        }
        if(plan.failure!=null)return plan
        if(!allowed())return plan.copy(failure="Action cancelled")
        return when(s.kind){
            StepKind.WAIT -> {
                val deadline=android.os.SystemClock.elapsedRealtime()+s.duration
                while(allowed()&&android.os.SystemClock.elapsedRealtime()<deadline)
                    Thread.sleep((deadline-android.os.SystemClock.elapsedRealtime()).coerceIn(1,50))
                plan.copy(failure=if(allowed())null else "Action cancelled")
            }
            StepKind.KEY -> {
                val result=root.key(s.key)
                plan.copy(failure=if(result.ok)null else result.message,dispatched=result.ok)
            }
            StepKind.TAP,StepKind.SWIPE -> {
                val reason=try {
                    val completed=plan.touch?.get(s.duration.toLong()+1500,TimeUnit.MILLISECONDS)==true
                    when {
                        !allowed() -> "Action cancelled"
                        !completed -> "Android cancelled the gesture"
                        else -> null
                    }
                }catch(_:java.util.concurrent.TimeoutException){"Timed out waiting for Android gesture completion"}
                plan.copy(failure=reason)
            }
            StepKind.CLICK -> plan
        }
    }
    /** Startup screens can load asynchronously. Wait for a semantic target,
     * but never retry a click that might already have been executed. */
    private fun awaitStartupTarget(profile:ActivityProfile,target:String,allowed:()->Boolean):Boolean {
        val deadline=android.os.SystemClock.elapsedRealtime()+3000L
        while(allowed()){
            val found=onMain {
                val page=inspect(profile)
                when {
                    page.surface==Surface.BLOCKED -> -1
                    page.surface in setOf(Surface.READY,Surface.HOME) && resolve(page,target)!=null -> 1
                    else -> 0
                }
            }
            if(found!=0)return found==1
            if(android.os.SystemClock.elapsedRealtime()>=deadline)return false
            Thread.sleep(150)
        }
        return false
    }
    fun runSequence(profile: ActivityProfile,steps: List<ActionStep>,root: RootAccess,allowed: ()->Boolean,waitForStartupTargets:Boolean=false,physical:Boolean=false): MediaResult {
        var dispatched=false
        var lastSurface=Surface.UNKNOWN
        for((index,s) in steps.withIndex()) {
            if(!allowed()) return MediaResult(Surface.UNKNOWN,"Action cancelled",dispatched)
            if(waitForStartupTargets && s.kind==StepKind.CLICK && !awaitStartupTarget(profile,s.target,allowed)) {
                val surface=runCatching { probe(profile).surface }.getOrDefault(Surface.UNKNOWN)
                return MediaResult(surface,ActionDiagnostics.step(index,s,if(!allowed())"Action cancelled" else "Startup target did not become available"),dispatched)
            }
            val result=try { step(profile,s,root,allowed,physical&&index==0) }
                catch(e:Exception){
                    val reason=if(e is java.util.concurrent.TimeoutException)"Timed out inspecting or executing the action" else e.message ?: e.javaClass.simpleName
                    StepPlan(Surface.UNKNOWN,reason)
                }
            lastSurface=result.surface
            dispatched=dispatched||result.dispatched
            if(result.failure!=null){
                // Readiness can guide recovery, but cannot explain the failure.
                val surface=if(result.preflightRejected||!allowed())result.surface
                    else runCatching { probe(profile).surface }.getOrDefault(result.surface)
                return MediaResult(surface,ActionDiagnostics.step(index,s,result.failure),dispatched,notStarted=result.preflightRejected)
            }
            if(index<steps.lastIndex && (s.kind==StepKind.CLICK || s.kind==StepKind.KEY)) Thread.sleep(120)
        }
        // The physical path needs no redundant post-action scan. The
        // station probes when idle and the next press validates afresh.
        val surface=if(physical&&steps.isNotEmpty())lastSurface else probe(profile).surface
        return MediaResult(surface,if(steps.isEmpty()) "No action assigned" else "Configured action completed",dispatched,completed=true)
    }
    fun perform(profile: ActivityProfile,control: Control,root: RootAccess,allowed: ()->Boolean): MediaResult =
        runSequence(profile,ActionStep.interactive(profile.buttons[control].orEmpty()),root,allowed,physical=true)
}
