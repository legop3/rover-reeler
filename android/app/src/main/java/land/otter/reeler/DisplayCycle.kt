package land.otter.reeler

/** One monotonic lifecycle for physical input, remote wake and idle sleep.
 * Wake/preparation is not a queued activity action. Recovery never disarms
 * the saved appliance configuration. All methods belong to the core. */
internal class DisplayCycle {
    enum class Phase { ASLEEP, WAKING, PREPARING, READY, RECOVERING, BLOCKED, SLEEPING, MAINTENANCE }
    enum class Input { WAKE, ACTION, WAIT }
    var phase=Phase.MAINTENANCE
        private set
    var lastInteraction=0L
        private set
    var readySince=0L
        private set
    var retryAt=0L
        private set
    private var failures=0
    private var interactive=false
    val ready get()=phase==Phase.READY
    val wantsWake get()=phase==Phase.WAKING
    val blocked get()=phase==Phase.BLOCKED
    fun reset(now:Long,maintenance:Boolean,awake:Boolean,wake:Boolean=false){
        interactive=awake;lastInteraction=now;readySince=0;retryAt=0;failures=0
        phase=when {
            maintenance -> Phase.MAINTENANCE
            awake -> Phase.PREPARING
            wake -> Phase.WAKING
            else -> Phase.ASLEEP
        }
    }
    fun touch(now:Long){lastInteraction=maxOf(lastInteraction,now)}
    fun wake(now:Long){
        touch(now);retryAt=0;failures=0;readySince=0
        phase=Phase.WAKING
    }
    /** Returns true when screen-off must invalidate outstanding actions.
     * A wake intent arriving during our sleep command survives the transition. */
    fun observe(now:Long,awake:Boolean):Boolean {
        if(awake==interactive)return false
        interactive=awake
        if(phase==Phase.MAINTENANCE)return false
        if(!awake){
            if(wantsWake)return false
            asleep();return true
        }
        touch(now)
        if(!ready&& !blocked)phase=Phase.PREPARING
        return false
    }
    fun input(now:Long,received:Long,awake:Boolean,locked:Boolean):Input {
        if(received>now||now-received>=PressGate.LIVE_TTL)return Input.WAIT
        touch(now)
        if(!awake||locked||phase==Phase.SLEEPING||phase==Phase.ASLEEP){
            if(!wantsWake)wake(now)
            return Input.WAKE
        }
        return if(ready&&received>=readySince)Input.ACTION else Input.WAIT
    }
    fun shouldSleep(now:Long,idle:Long,awake:Boolean,held:Boolean)=
        awake&&!held&&!wantsWake&&phase!=Phase.SLEEPING&&phase!=Phase.MAINTENANCE&&now-lastInteraction>=idle
    fun sleeping(){phase=Phase.SLEEPING;readySince=0}
    fun asleep(){phase=Phase.ASLEEP;readySince=0;retryAt=0;failures=0}
    fun preparing(){phase=Phase.PREPARING;readySince=0}
    fun prepared(now:Long){
        if(!ready)readySince=now
        phase=Phase.READY;retryAt=0;failures=0
    }
    fun failed(now:Long,retryable:Boolean){
        readySince=0;failures=(failures+1).coerceAtMost(5)
        retryAt=now+if(retryable)minOf(30000L,1500L*(1L shl (failures-1))) else 3000L
        phase=if(retryable)Phase.RECOVERING else Phase.BLOCKED
    }
}
