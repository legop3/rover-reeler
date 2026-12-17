package land.otter.reeler

/** A real-time physical input latch, not an action backlog. The first wake
 * request is retained for preparation. At most one normal edge can wait
 * briefly for the current gesture to finish; it must not execute late. */
class PressGate {
    companion object {
        const val MAX_PENDING=1
        const val LIVE_TTL=180L
        const val PREPARE_TTL=60000L
        const val DEBOUNCE=60L
    }
    data class Request(val control:Control,val expires:Long,val accepted:Long,val preparing:Boolean)
    private val edges=mutableMapOf<Control,Long>()
    var pending:Request?=null
        private set
    val size:Int get()=if(pending==null)0 else 1
    var rejected=0L
        private set
    var expired=0L
        private set
    fun offer(control:Control,now:Long,preparing:Boolean=false):Boolean {
        expire(now)
        if(now-(edges[control] ?: Long.MIN_VALUE/2)<DEBOUNCE){rejected++;return false}
        edges[control]=now
        if(pending!=null){rejected++;return false}
        pending=Request(control,now+if(preparing)PREPARE_TTL else LIVE_TTL,now,preparing)
        return true
    }
    fun expire(now:Long):Boolean {
        if(pending?.let { now>=it.expires }!=true)return false
        pending=null;expired++;return true
    }
    fun take(now:Long):Request? {
        expire(now)
        return pending.also { pending=null }
    }
    /** Restore only an unstarted edge. No extra lifetime for stale live
     * input and never replace a newer accepted physical request. */
    fun restore(request:Request,now:Long):Boolean {
        expire(now)
        if(pending!=null||now>=request.expires)return false
        pending=request;return true
    }
    fun reset(){pending=null;edges.clear()}
}
