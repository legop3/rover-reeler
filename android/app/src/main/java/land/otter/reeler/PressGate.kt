package land.otter.reeler

/** Ordered, bounded physical edges. A gesture is never interrupted by the
 * next press, but receiving presses does not wait for action completion.
 * Short-lived ordinary requests prevent a long backlog from acting later.
 * The first press during preparation has its own bounded wake deadline. */
class PressGate {
    companion object {
        const val MAX_PENDING=4
        const val LIVE_TTL=3000L
        const val PREPARE_TTL=60000L
        const val DEBOUNCE=60L
    }
    data class Request(val control:Control,val expires:Long,val accepted:Long,val preparing:Boolean)
    private val edges=mutableMapOf<Control,Long>()
    private val requests=ArrayDeque<Request>()
    val pending:Request? get()=requests.firstOrNull()
    val size:Int get()=requests.size
    var rejected=0L
        private set
    var expired=0L
        private set
    fun offer(control:Control,now:Long,preparing:Boolean=false):Boolean {
        expire(now)
        if(now-(edges[control] ?: Long.MIN_VALUE/2)<DEBOUNCE){rejected++;return false}
        edges[control]=now
        if(requests.size>=MAX_PENDING){rejected++;return false}
        val wake=preparing&&requests.isEmpty()
        requests.addLast(Request(control,now+if(wake)PREPARE_TTL else LIVE_TTL,now,wake))
        return true
    }
    fun expire(now:Long):Boolean {
        val before=requests.size
        requests.removeAll { now>=it.expires }
        expired+=(before-requests.size)
        return before!=requests.size
    }
    fun take(now:Long):Request? {
        expire(now)
        return requests.removeFirstOrNull()
    }
    /** Only an explicitly unstarted request may return to the queue. Preserve
     * its original deadline and ordering, never replay uncertain dispatches. */
    fun restore(request:Request,now:Long):Boolean {
        expire(now)
        if(now>=request.expires||requests.size>=MAX_PENDING||request in requests)return false
        requests.addFirst(request);return true
    }
    fun reset(){requests.clear();edges.clear()}
}
