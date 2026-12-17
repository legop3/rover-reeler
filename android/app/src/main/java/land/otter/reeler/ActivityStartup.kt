package land.otter.reeler

/** One preparation workflow for a saved activity, an unsaved startup test,
 * and ordinary appliance recovery. Only failures before navigation can retry.
 * An uncertain or partially completed action sequence is never replayed. */
internal data class Preparation(val result:MediaResult,val retryable:Boolean=false) {
    val ready get()=result.completed && result.surface==Surface.READY
}
internal class ActivityStartup(
    private val interactive:()->Boolean,
    private val wake:()->RootAccess.Result,
    private val launch:(ActivityProfile)->RootAccess.Result,
    private val probe:(ActivityProfile)->MediaResult,
    private val navigate:(ActivityProfile,List<ActionStep>,()->Boolean)->MediaResult,
    private val now:()->Long,
    private val wait:(Long)->Unit
) {
    fun prepare(profile:ActivityProfile,needsStartup:Boolean,explicitTest:Boolean,allowed:()->Boolean):Preparation =
        prepare(profile,needsStartup,explicitTest,false,allowed)
    fun prepare(profile:ActivityProfile,needsStartup:Boolean,explicitTest:Boolean,forceWake:Boolean,allowed:()->Boolean):Preparation {
        fun cancelled()=Preparation(MediaResult(Surface.UNKNOWN,"Startup cancelled"))
        fun problem(surface:Surface,message:String,retryable:Boolean=false)=Preparation(MediaResult(surface,message),retryable)
        fun awaitState(timeout:Long,stopOnBlocked:Boolean=true,predicate:(Surface)->Boolean):MediaResult {
            val deadline=now()+timeout
            var state=MediaResult(Surface.UNKNOWN,"Waiting for app screen")
            while(allowed()){
                state=probe(profile)
                if(predicate(state.surface)||(stopOnBlocked&&state.surface==Surface.BLOCKED)||now()>=deadline)return state
                wait(150)
            }
            return state
        }
        if(!allowed())return cancelled()
        val waking=forceWake||!interactive()
        if(waking){
            val result=wake()
            if(!result.ok)return problem(Surface.UNKNOWN,"Could not wake display: ${result.message}",true)
            val deadline=now()+3000
            while(allowed()&&!interactive()&&now()<deadline)wait(100)
            if(!allowed())return cancelled()
            if(!interactive())return problem(Surface.UNKNOWN,"Display did not wake",true)
        }
        var state=probe(profile)
        // Wake can precede the first accessibility window update. Give an
        // unavailable window a bounded chance to appear before launching.
        if(waking&&state.surface in setOf(Surface.UNKNOWN,Surface.BLOCKED))state=awaitState(2000,stopOnBlocked=false){it in setOf(Surface.READY,Surface.HOME,Surface.OTHER)}
        if(!allowed())return cancelled()
        if(state.surface==Surface.BLOCKED)return problem(Surface.BLOCKED,"App needs human attention")
        val mustLaunch=explicitTest||state.surface !in setOf(Surface.READY,Surface.HOME)
        if(mustLaunch){
            if(!allowed())return cancelled()
            val result=launch(profile)
            if(!result.ok)return problem(Surface.OTHER,"Could not open ${profile.title}: ${result.message}",true)
            state=awaitState(8000){it==Surface.READY||it==Surface.HOME}
            if(!allowed())return cancelled()
            if(state.surface==Surface.BLOCKED)return problem(Surface.BLOCKED,"App needs human attention")
            if(state.surface !in setOf(Surface.READY,Surface.HOME))
                return problem(state.surface,"${profile.title} did not become visible: ${state.message}",true)
        }
        val shouldNavigate=profile.startup.isNotEmpty() &&
            (explicitTest || state.surface==Surface.HOME || (profile.readyTarget.isBlank() && (needsStartup||mustLaunch)))
        if(shouldNavigate){
            if(!allowed())return cancelled()
            val result=try { navigate(profile,profile.startup,allowed) }
                catch(e:Exception){return problem(Surface.UNKNOWN,"Startup action failed: ${e.message ?: "Unknown error"}")}
            if(!allowed())return cancelled()
            if(!result.completed)return Preparation(result.copy(message="Startup failed: ${result.message}",completed=false))
        }
        state=awaitState(if(profile.kind==ActivityKind.PHOTO_BOOTH)8000 else 4000){it==Surface.READY}
        if(!allowed())return cancelled()
        if(state.surface!=Surface.READY)return problem(state.surface,
            if(state.surface==Surface.BLOCKED)"App needs human attention" else "${profile.title} opened, but the configured ready screen was not found. Check startup navigation and readiness.",retryable=!shouldNavigate&&state.surface!=Surface.BLOCKED)
        return Preparation(MediaResult(Surface.READY,"${profile.title} ready",completed=true))
    }
}
