package land.otter.reeler

/** A bounded, single-use physical request. No action queue or automatic repeat. */
class PressGate {
    data class Request(val control: Control, val expires: Long, val accepted:Long=expires-20000L)
    private val edges = mutableMapOf<Control, Long>()
    private var lastDispatch = -1000L
    var pending: Request? = null
        private set
    fun offer(control: Control, now: Long): Boolean {
        if (now - (edges[control] ?: -1000L) < 180L) return false
        edges[control] = now
        if (pending != null || now - lastDispatch < 350L) return false
        pending = Request(control, now + 20000L)
        return true
    }
    /** Preparation has bounded launch and target waits. Extend only the
     * original physical request, never create another or extend indefinitely. */
    fun allowPreparation(now:Long) {
        val request=pending ?: return
        if(now<request.expires)pending=request.copy(expires=request.accepted+60000L)
    }
    fun expire(now: Long): Boolean {
        if (pending?.let { now >= it.expires } != true) return false
        pending = null
        return true
    }
    fun take(now: Long): Request? {
        if (expire(now)) return null
        val value = pending ?: return null
        pending = null
        lastDispatch = now
        return value
    }
    /** Only restore a request when the runtime explicitly says that no
     * action started. Never replace a newer pending physical request. */
    fun restore(request:Request,now:Long):Boolean {
        if(pending!=null||now>=request.expires)return false
        pending=request;return true
    }
    fun reset() { pending = null; edges.clear(); lastDispatch = -1000L }
}
