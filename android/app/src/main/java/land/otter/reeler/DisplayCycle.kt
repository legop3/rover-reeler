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
    private fun sleepEligible(awake:Boolean,held:Boolean)=
        awake&&!held&&!wantsWake&&phase!=Phase.SLEEPING&&phase!=Phase.MAINTENANCE
    fun shouldSleep(now:Long,idle:Long,awake:Boolean,held:Boolean)=
        sleepEligible(awake,held)&&now-lastInteraction>=idle
    /** The countdown is a projection of the real idle deadline, never a timer
     * that can independently turn off or wake the screen. */
    fun presentation(now:Long,idle:Long,awake:Boolean,held:Boolean,remote:Boolean):PhonePresentation? {
        if(!awake||remote||phase==Phase.MAINTENANCE||phase==Phase.ASLEEP)return null
        if(phase==Phase.SLEEPING)return PhonePresentation("Going to sleep","Press any physical button to wake")
        if(sleepEligible(awake,held)&&phase!=Phase.PREPARING){
            val remaining=((idle-(now-lastInteraction)).coerceAtLeast(0)+999)/1000
            if(remaining<=8)return PhonePresentation("Sleeping in ${remaining.coerceAtLeast(1)}s","Press a physical button to keep playing")
        }
        return when(phase){
            Phase.WAKING,Phase.PREPARING -> PhonePresentation("Getting ready","Wait until this message disappears, then use the physical buttons")
            Phase.RECOVERING -> PhonePresentation("Restoring activity","Reeler is trying to get the activity ready")
            Phase.BLOCKED -> PhonePresentation("Activity needs attention","Ask the station operator for help")
            else -> null
        }
    }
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

internal data class PhonePresentation(val heading:String,val detail:String)
internal data class PhoneOverlay(val maintenance:Boolean,val presentation:PhonePresentation?,val nickname:String,val activity:String,val command:String)
