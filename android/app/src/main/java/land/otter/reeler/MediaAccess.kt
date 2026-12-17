package land.otter.reeler

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

enum class ActivityMode(val id: String, val title: String, val packageId: String) {
    INSTAGRAM("instagram", "Instagram Reels", "com.instagram.android"),
    YOUTUBE("youtube", "YouTube Shorts", "com.google.android.youtube");
    companion object { fun from(id: String) = entries.first { it.id == id } }
}
enum class Surface { OTHER, HOME, READY, BLOCKED, UNKNOWN, UNAVAILABLE }
data class MediaResult(val surface: Surface, val message: String, val dispatched: Boolean = false)

/** Inspect only the current selected media app, never retain its content, and
 * dispatch only one deliberate physical action on a verified short-video surface. */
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
        val task = FutureTask(block)
        main.post(task)
        return try { task.get(3, TimeUnit.SECONDS) } finally { task.cancel(false) }
    }
    private data class Page(val surface: Surface, val nodes: List<AccessibilityNodeInfo> = emptyList(),
                            val bounds: Rect = Rect())
    private fun labels(node: AccessibilityNodeInfo) =
        listOfNotNull(node.text?.toString(), node.contentDescription?.toString())
            .map { it.trim().lowercase(java.util.Locale.ROOT) }.filter { it.isNotEmpty() }.distinct()
    private fun nodeText(node: AccessibilityNodeInfo): String = labels(node).joinToString(" ")
    private fun id(node: AccessibilityNodeInfo) = node.viewIdResourceName?.substringAfterLast('/') ?: ""
    private fun inspect(mode: ActivityMode): Page {
        val root = rootInActiveWindow ?: return Page(Surface.UNKNOWN)
        val pkg = root.packageName?.toString()
        if (pkg != mode.packageId) return Page(if (pkg == "com.android.permissioncontroller" ||
            pkg == "com.google.android.permissioncontroller" || pkg == "com.android.systemui") Surface.BLOCKED else Surface.OTHER)
        val nodes = ArrayList<AccessibilityNodeInfo>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty() && nodes.size < 700) {
            val node = queue.removeFirst()
            nodes.add(node)
            if (queue.size < 700) for (i in 0 until minOf(node.childCount, 100)) {
                node.getChild(i)?.let { if (queue.size < 700) queue.add(it) }
            }
        }
        val blocked = nodes.any { n ->
            val t = nodeText(n)
            listOf("confirm your identity", "verify it's you", "verify it’s you", "security challenge",
                "suspicious activity", "captcha", "try again later", "action blocked",
                "sign in to continue", "log in to continue", "enter your password").any { t.contains(it) }
                || id(n) in setOf("login_button", "challenge_container", "password")
        }
        val bounds = Rect().also { root.getBoundsInScreen(it) }
        if (blocked) return Page(Surface.BLOCKED, nodes, bounds)
        val ready = when (mode) {
            ActivityMode.INSTAGRAM -> nodes.any { id(it).startsWith("clips_viewer") || id(it).startsWith("clips_video") } ||
                (nodes.any { id(it) == "clips_tab" && it.isSelected } && nodes.any { likeCandidate(it, mode) })
            ActivityMode.YOUTUBE -> nodes.any { id(it).startsWith("reel_watch") || id(it).startsWith("reel_player") ||
                id(it) == "reel_recycler" || id(it) == "reel_like_button" }
        }
        return Page(if (ready) Surface.READY else if (nodes.any { tab(it, mode) }) Surface.HOME else Surface.UNKNOWN, nodes, bounds)
    }
    private fun tab(n: AccessibilityNodeInfo, mode: ActivityMode): Boolean {
        if (!n.isVisibleToUser) return false
        val text = labels(n)
        return when (mode) {
            ActivityMode.INSTAGRAM -> id(n) == "clips_tab" || text.any { it in setOf("reels", "reels tab") }
            ActivityMode.YOUTUBE -> id(n) == "shorts_tab" || text.any { it in setOf("shorts", "shorts tab") }
        }
    }
    private fun likeCandidate(n: AccessibilityNodeInfo, mode: ActivityMode): Boolean {
        if (!n.isVisibleToUser) return false
        val text = labels(n)
        return (mode == ActivityMode.INSTAGRAM && id(n) == "like_button") ||
            (mode == ActivityMode.YOUTUBE && id(n) == "reel_like_button") ||
            text.any { it in setOf("like", "like video", "like this video", "unlike", "remove like", "liked") ||
                it.startsWith("like this video,") || it.startsWith("unlike,") || it.startsWith("remove like,") }
    }
    private fun click(node: AccessibilityNodeInfo, mode: ActivityMode): Boolean {
        var n: AccessibilityNodeInfo? = node
        repeat(4) {
            val current = n ?: return false
            if (current.packageName?.toString() != mode.packageId) return false
            if (current.isClickable && current.isEnabled) return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            n = current.parent
        }
        return false
    }
    fun probe(mode: ActivityMode, navigate: Boolean, allowed: () -> Boolean): MediaResult = onMain {
        if (!allowed()) return@onMain MediaResult(Surface.UNKNOWN, "Transition cancelled")
        val page = inspect(mode)
        when (page.surface) {
            Surface.READY -> MediaResult(Surface.READY, "Ready")
            Surface.HOME -> {
                val selected = page.nodes.firstOrNull { tab(it, mode) }
                if (navigate && selected != null && allowed() && click(selected, mode))
                    MediaResult(Surface.HOME, "Opening ${mode.title}")
                else MediaResult(Surface.HOME, "Waiting for short-video surface")
            }
            Surface.BLOCKED -> MediaResult(Surface.BLOCKED, "Phone needs human attention")
            Surface.OTHER -> MediaResult(Surface.OTHER, "Media app is not foreground")
            else -> MediaResult(page.surface, "Short-video surface not recognized")
        }
    }
    fun perform(mode: ActivityMode, control: Control, allowed: () -> Boolean): MediaResult = onMain {
        if (!allowed()) return@onMain MediaResult(Surface.UNKNOWN, "Action cancelled")
        val page = inspect(mode)
        if (page.surface != Surface.READY) return@onMain MediaResult(page.surface, "Media surface not ready")
        if (control == Control.LIKE) {
            val candidates = page.nodes.filter { likeCandidate(it, mode) }
            // Never toggle an already-liked item or click an ambiguous/unlabelled control.
            val button = candidates.firstOrNull { n ->
                val text = labels(n)
                !n.isSelected && !n.isChecked &&
                    text.none { it.startsWith("unlike") || it.startsWith("remove like") || it == "liked" } &&
                    text.any { it in setOf("like", "like video", "like this video") || it.startsWith("like this video,") }
            }
            if (button == null) return@onMain MediaResult(Surface.READY, "Like unavailable or already selected")
            val sent = allowed() && click(button, mode)
            return@onMain MediaResult(Surface.READY, if (sent) "Like requested" else "Like action not accepted", sent)
        }
        val b = page.bounds
        if (b.width() < 100 || b.height() < 200) return@onMain MediaResult(Surface.UNKNOWN, "Invalid media viewport")
        val x = b.left + b.width() * 0.42f
        val upper = b.top + b.height() * 0.30f
        val lower = b.top + b.height() * 0.75f
        val next = control == Control.NEXT
        val path = Path().apply { moveTo(x, if (next) lower else upper); lineTo(x, if (next) upper else lower) }
        val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 180)).build()
        val sent = allowed() && dispatchGesture(gesture, null, null)
        MediaResult(Surface.READY, if (sent) "Navigation requested" else "Navigation not accepted", sent)
    }
}
