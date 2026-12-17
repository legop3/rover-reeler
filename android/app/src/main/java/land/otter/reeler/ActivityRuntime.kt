package land.otter.reeler

/** Runtime behavior only. Station remains the sole owner of selection,
 * readiness, power, input admission and cancellation for every activity. */
internal interface ActivityRuntime {
    fun launch(profile:ActivityProfile,preview:Boolean=false,allowed:()->Boolean={true}):RootAccess.Result
    fun probe(profile:ActivityProfile):MediaResult
    fun navigate(profile:ActivityProfile,steps:List<ActionStep>,allowed:()->Boolean):MediaResult
    fun perform(profile:ActivityProfile,control:Control,allowed:()->Boolean):MediaResult
    fun deactivate() {}
}
internal class ExternalActivityRuntime(private val root:RootAccess):ActivityRuntime {
    private fun service()=MediaAccess.connected ?: error("Media accessibility service is disconnected")
    override fun launch(profile:ActivityProfile,preview:Boolean,allowed:()->Boolean)=if(allowed())root.launch(profile) else RootAccess.Result(false,"Cancelled")
    override fun probe(profile:ActivityProfile)=service().probe(profile)
    override fun navigate(profile:ActivityProfile,steps:List<ActionStep>,allowed:()->Boolean)=
        service().runSequence(profile,steps,root,allowed,waitForStartupTargets=true)
    override fun perform(profile:ActivityProfile,control:Control,allowed:()->Boolean)=service().perform(profile,control,root,allowed)
}
