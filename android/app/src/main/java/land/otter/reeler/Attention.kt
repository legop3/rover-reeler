package land.otter.reeler

import org.json.JSONObject

data class AttentionSettings(
    val beacon:Boolean=true,val beaconSeconds:Int=30,val screen:Boolean=true,val torch:Boolean=true,val beep:Boolean=true,
    val attract:Boolean=false,val intervalSeconds:Int=300,val attractSeconds:Int=15,val audienceOnly:Boolean=true,val attractSound:Boolean=false
){
    init {
        require(beaconSeconds in 5..30&&intervalSeconds in 60..86400&&attractSeconds in 5..30) { "Invalid beacon or attract timing" }
        require(!beacon||screen||torch||beep) { "Enable at least one beacon signal" }
    }
    fun json()=JSONObject().put("beacon",beacon).put("beaconSeconds",beaconSeconds).put("screen",screen).put("torch",torch).put("beep",beep)
        .put("attract",attract).put("intervalSeconds",intervalSeconds).put("attractSeconds",attractSeconds).put("audienceOnly",audienceOnly).put("attractSound",attractSound)
    companion object {
        fun parse(j:JSONObject?)=if(j==null)AttentionSettings() else AttentionSettings(j.optBoolean("beacon",true),j.optInt("beaconSeconds",30),
            j.optBoolean("screen",true),j.optBoolean("torch",true),j.optBoolean("beep",true),
            j.optBoolean("attract",false),j.optInt("intervalSeconds",300),j.optInt("attractSeconds",15),j.optBoolean("audienceOnly",true),j.optBoolean("attractSound",false))
    }
}

internal data class AudienceRover(val id:String,val name:String,val color:String,val docked:Boolean)
internal data class AudienceDriver(val socketId:String,val nickname:String,val roverId:String)
internal data class Audience(val drivers:Int=0,val users:Int=0,val rovers:Int=0,val objective:String="",val timezone:String="",val connected:Boolean=false,
    val activeRovers:List<AudienceRover> = emptyList(),val driverAssignments:List<AudienceDriver> = emptyList()){
    val undockedDrivers get()=driverAssignments.count { d->activeRovers.any { it.id==d.roverId&&!it.docked } }
    fun requester(socketId:String):String? {
        if(socketId.isBlank())return null
        val driver=driverAssignments.firstOrNull { it.socketId==socketId } ?: return null
        val rover=activeRovers.firstOrNull { it.id==driver.roverId } ?: return null
        return "${driver.nickname} (${rover.name})"
    }
    fun json()=JSONObject().put("drivers",drivers).put("users",users).put("rovers",rovers).put("objective",objective).put("timezone",timezone).put("connected",connected).put("undockedDrivers",undockedDrivers).put("activeRovers",org.json.JSONArray(activeRovers.map { JSONObject().put("name",it.name).put("color",it.color).put("docked",it.docked) }))
    companion object {
        fun from(node:com.fasterxml.jackson.databind.JsonNode?):Audience{
            if(node==null||!node.isObject)return Audience()
            val roster=node.path("roster").filter { it.path("id").isTextual }
            val ids=roster.map { it.path("id").asText() }.toSet()
            val users=node.path("users").filter { it.isObject }
            fun clean(s:String)=s.filterNot(Char::isISOControl).take(60).trim()
            val assignments=users.filter { it.path("role").asText()!="spectator"&&it.path("roverId").asText() in ids }.map {
                AudienceDriver(it.path("socketId").asText(""),clean(it.path("nickname").asText("")).ifBlank { "Driver" },it.path("roverId").asText())
            }
            val driven=assignments.map { it.roverId }.toSet()
            val active=roster.filter { it.path("id").asText() in driven }.map {
                val id=it.path("id").asText()
                AudienceRover(id,clean(it.path("name").asText(id)),it.path("color").asText("").take(20),
                    it.path("roverState").path("docked").asBoolean(false)||it.path("roverState").path("battery").path("charging").asBoolean(false))
            }
            val objective=node.path("globalObjective").let { if(it.isTextual)it.asText() else it.path("text").asText("") }
            return Audience(assignments.size,users.size,roster.size,objective.filterNot(Char::isISOControl).take(100),node.path("timezone").asText(""),true,active,assignments)
        }
    }
}
internal enum class AttentionKind { BEACON, ATTRACT }
internal data class AttentionRun(val kind:AttentionKind,val start:Long,val end:Long,val wasAsleep:Boolean,val settings:AttentionSettings){
    fun expired(now:Long)=now>=end
}
internal class AttentionCycle {
    var run:AttentionRun?=null
        private set
    private var nextBeacon=0L
    private var nextAttract=0L
    fun start(kind:AttentionKind,now:Long,asleep:Boolean,s:AttentionSettings):Boolean{
        if(run!=null)return false
        if(kind==AttentionKind.BEACON&&(!s.beacon||now<nextBeacon))return false
        if(kind==AttentionKind.ATTRACT&&(!s.attract||!asleep||now<nextAttract))return false
        val duration=if(kind==AttentionKind.BEACON)s.beaconSeconds else s.attractSeconds
        run=AttentionRun(kind,now,now+duration*1000L,asleep,s)
        if(kind==AttentionKind.BEACON)nextBeacon=now+duration*1000L+30000
        nextAttract=now+s.intervalSeconds*1000L
        return true
    }
    fun due(now:Long,s:AttentionSettings,audience:Audience)=s.attract&&now>=nextAttract&&(!s.audienceOnly||(audience.connected&&audience.undockedDrivers>0))
    fun defer(now:Long,s:AttentionSettings){nextAttract=now+s.intervalSeconds*1000L}
    fun stop():AttentionRun?=run.also { run=null }
}
