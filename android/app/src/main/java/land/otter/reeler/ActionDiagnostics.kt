package land.otter.reeler

/** Preserve the executor's reason independently of the latest screen state. */
internal object ActionDiagnostics {
    fun surfaceReason(surface:Surface):String=when(surface){
        Surface.HOME -> "Ready-screen target is not visible"
        Surface.BLOCKED -> "App requires human attention"
        Surface.OTHER -> "Selected app is not foreground"
        Surface.UNKNOWN -> "App screen could not be inspected"
        Surface.UNAVAILABLE -> "Media accessibility is unavailable"
        Surface.READY -> "Action could not start"
    }
    fun step(index:Int,action:ActionStep,reason:String):String {
        val label=when(action.kind){
            StepKind.CLICK -> {
                val target=runCatching { ElementSelector.decode(action.target)?.label() }.getOrNull() ?: action.target
                "Click '${target.take(100)}'"
            }
            StepKind.TAP -> "Tap"
            StepKind.SWIPE -> "Swipe"
            StepKind.KEY -> "Key ${action.key}"
            StepKind.WAIT -> "Wait"
        }
        return "Step ${index+1} ($label): $reason"
    }
}

/** One public notice per sustained recovery episode. No notice for a single
 * failed input, even when a later readiness probe still reports READY. */
internal class RecoveryNotice(private val delayMs:Long=5000L) {
    private var since:Long?=null
    private var notified=false
    fun failed(now:Long,alreadyAnnounced:Boolean=false):Boolean {
        val first=since ?: now.also { since=it }
        if(alreadyAnnounced)notified=true
        if(notified||now-first<delayMs)return false
        notified=true
        return true
    }
    fun reset(){since=null;notified=false}
}
