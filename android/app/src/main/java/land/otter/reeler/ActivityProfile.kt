package land.otter.reeler

import org.json.JSONArray
import org.json.JSONObject

val navigationKeys = setOf(4,19,20,21,22,23,62,66,85,86,87,88,126,127)
val reservedActivityCommands = setOf("help","status","modes","stats","reboot","shutdown","next","like","previous",
    "maintenance","resume","config","settings","test","shell","start","stop","admin","reset","update","delete")
enum class StepKind { CLICK, TAP, SWIPE, KEY, WAIT }
data class ActionStep(val kind: StepKind, val target: String = "", val x: Int = 50, val y: Int = 75,
                      val toX: Int = 50, val toY: Int = 25, val duration: Int = 200, val key: Int = 66) {
    init {
        validateTarget(target)
        require(kind != StepKind.CLICK || target.isNotBlank()) { "Select a UI element" }
        require(listOf(x,y,toX,toY).all { it in 1..99 }) { "Coordinates must be 1 to 99 percent" }
        require(duration in 50..3000) { "Duration must be 50 to 3000 milliseconds" }
        require(key in navigationKeys) { "Unsupported navigation key" }
    }
    fun json() = JSONObject().put("kind",kind.name).put("target",target).put("x",x).put("y",y)
        .put("toX",toX).put("toY",toY).put("duration",duration).put("key",key)
    companion object {
        const val FAST_SWIPE_MS=140
        /** A single swipe is an interactive flick, not a replay of the
         * teaching operator's finger dwell time. Preserve intentional
         * multi-step timing and startup navigation. */
        fun interactive(steps:List<ActionStep>):List<ActionStep> =
            if(steps.size==1&&steps[0].kind==StepKind.SWIPE)listOf(steps[0].copy(duration=steps[0].duration.coerceAtMost(FAST_SWIPE_MS))) else steps
        fun parse(j: JSONObject) = ActionStep(StepKind.valueOf(j.getString("kind")),j.optString("target","").trim(),
            j.optInt("x",50),j.optInt("y",75),j.optInt("toX",50),j.optInt("toY",25),j.optInt("duration",200),j.optInt("key",66))
        fun sequence(a: JSONArray?): List<ActionStep> {
            if(a == null) return emptyList()
            require(a.length() <= 5) { "Use at most five steps per action" }
            val steps = (0 until a.length()).map { parse(a.getJSONObject(it)) }
            require(steps.sumOf { if(it.kind == StepKind.WAIT || it.kind == StepKind.SWIPE) it.duration else 250 } <= 5000) {
                "Action sequences must finish within five seconds of configured delays"
            }
            return steps
        }
    }
}
data class ActivityProfile(
    val id: String, val title: String, val packageId: String, val enabled: Boolean = true,
    val readyTarget: String = "", val startup: List<ActionStep> = emptyList(),
    val buttons: Map<Control,List<ActionStep>> = emptyMap(),
    val sounds: Map<Control,String> = emptyMap(),
    val kind:ActivityKind=ActivityKind.EXTERNAL,
    val photo:PhotoSettings=PhotoSettings(),
    val idleSeconds:Int=0
) {
    init {
        require(id.matches(Regex("[a-z0-9][a-z0-9_-]{0,23}")) && id !in reservedActivityCommands) { "Use a unique recreational command (1 to 24 letters, digits, underscores or hyphens)" }
        require(title.length in 1..60 && title.none { it.isISOControl() }) { "Enter an activity name" }
        require(packageId.length <= 200 && (packageId.isEmpty() || packageId.matches(Regex("[a-zA-Z0-9_]+(\\.[a-zA-Z0-9_]+)+")))) { "Invalid app package" }
        require(kind==ActivityKind.EXTERNAL || (packageId.isEmpty() && readyTarget.isEmpty() && startup.isEmpty() && buttons.isEmpty())) { "Native activities use built-in actions, not app selectors" }
        require(idleSeconds==0||idleSeconds in 15..86400) { "Activity idle timeout must be inherited or 15 to 86400 seconds" }
        validateTarget(readyTarget)
        require(startup.size <= 5) { "Too many startup steps" }
        require(buttons.values.all { it.size <= 5 }) { "Too many button steps" }
        require(sounds.values.all { it in setOf("default","none","beep","ack") }) { "Unknown sound" }
    }
    fun json() = JSONObject().put("id",id).put("title",title).put("packageId",packageId).put("enabled",enabled)
        .put("kind",kind.name).put("idleSeconds",idleSeconds).apply { if(kind==ActivityKind.PHOTO_BOOTH)put("photo",photo.json()) }
        .put("readyTarget",readyTarget).put("startup",JSONArray(startup.map { it.json() }))
        .put("buttons",JSONObject().apply { buttons.forEach { (control,steps) -> put(control.name,JSONArray(steps.map { it.json() })) } })
        .put("sounds",JSONObject().apply { sounds.forEach { (control,sound) -> put(control.name,sound) } })
    companion object {
        fun parse(j: JSONObject): ActivityProfile {
            val raw = j.optJSONObject("buttons") ?: JSONObject()
            val sound = j.optJSONObject("sounds") ?: JSONObject()
            return ActivityProfile(j.getString("id").trim().lowercase(java.util.Locale.ROOT),j.getString("title").trim(),
                j.optString("packageId",""),j.optBoolean("enabled",true),j.optString("readyTarget","").trim(),
                ActionStep.sequence(j.optJSONArray("startup")),
                Control.entries.associateWith { ActionStep.sequence(raw.optJSONArray(it.name)) }.filterValues { it.isNotEmpty() },
                Control.entries.associateWith { sound.optString(it.name,"default") }.filterValues { it != "default" },
                ActivityKind.valueOf(j.optString("kind","EXTERNAL")),PhotoSettings.parse(j.optJSONObject("photo")),j.optInt("idleSeconds",0))
        }
        // Previous release's exact factory entries, used only to remove untouched defaults on upgrade.
        internal fun legacyExamples(): List<ActivityProfile> {
            val buttons = mapOf(Control.NEXT to listOf(ActionStep(StepKind.SWIPE)),
                Control.LIKE to listOf(ActionStep(StepKind.CLICK,"Like")),
                Control.PREVIOUS to listOf(ActionStep(StepKind.SWIPE,y=25,toY=75)))
            return listOf(
                ActivityProfile("instagram","Instagram Reels","com.instagram.android",readyTarget="id:like_button",
                    startup=listOf(ActionStep(StepKind.CLICK,"id:clips_tab")),buttons=buttons),
                ActivityProfile("youtube","YouTube Shorts","com.google.android.youtube",readyTarget="id:reel_like_button",
                    startup=listOf(ActionStep(StepKind.CLICK,"Shorts")),buttons=buttons)
            )
        }
        fun parseList(raw: JSONArray?, migrate: Boolean = false): List<ActivityProfile> {
            if(raw == null) return emptyList()
            require(raw.length() <= 24) { "At most 24 activities" }
            val profiles = (0 until raw.length()).map { parse(raw.getJSONObject(it)) }
            require(profiles.map { it.id }.distinct().size == profiles.size) { "Activity commands must be unique" }
            return if(migrate) profiles.filterNot { it in legacyExamples() } else profiles
        }
    }
}
