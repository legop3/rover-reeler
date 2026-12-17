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

internal data class Audience(val drivers:Int=0,val users:Int=0,val rovers:Int=0,val objective:String="",val timezone:String="",val connected:Boolean=false){
    fun json()=JSONObject().put("drivers",drivers).put("users",users).put("rovers",rovers).put("objective",objective).put("timezone",timezone).put("connected",connected)
    companion object {
        fun from(node:com.fasterxml.jackson.databind.JsonNode?):Audience{
            if(node==null||!node.isObject)return Audience()
            val roster=node.path("roster").filter { it.path("id").isTextual }
            val ids=roster.map { it.path("id").asText() }.toSet()
            val users=node.path("users").filter { it.isObject }
            val drivers=users.filter { it.path("role").asText()!="spectator"&&it.path("roverId").asText() in ids }.size
            val objective=node.path("globalObjective").let { if(it.isTextual)it.asText() else it.path("text").asText("") }
            return Audience(drivers,users.size,roster.size,objective.filterNot(Char::isISOControl).take(100),node.path("timezone").asText(""),true)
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
    fun due(now:Long,s:AttentionSettings,audience:Audience)=s.attract&&now>=nextAttract&&(!s.audienceOnly||(audience.connected&&audience.drivers>0))
    fun defer(now:Long,s:AttentionSettings){nextAttract=now+s.intervalSeconds*1000L}
    fun stop():AttentionRun?=run.also { run=null }
}
