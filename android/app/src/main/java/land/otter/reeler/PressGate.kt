package land.otter.reeler

/** A bounded, single-use physical request. No action queue or automatic repeat. */
class PressGate {
    data class Request(val control: Control, val expires: Long)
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
    fun reset() { pending = null; edges.clear(); lastDispatch = -1000L }
}
