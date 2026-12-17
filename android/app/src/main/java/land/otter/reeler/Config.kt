package land.otter.reeler

import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.net.URI

enum class PowerAnnouncements { ALL, PLUGGED_IN, OFF }

data class Config(
    val server: String = "",
    val nickname: String = "Reeler",
    val command: String = "reeler",
    val alerts: Boolean = true,
    val lowBattery: Int = 20,
    val criticalBattery: Int = 5,
    val hotBattery: Int = 45,
    val overlay: Boolean = true,
    val activity: String = "",
    val armed: Boolean = false,
    val idleSeconds: Int = 120,
    val feedback: Boolean = true,
    val bindings: Map<Control, Binding> = emptyMap(),
    val profiles: List<ActivityProfile> = emptyList(),
    val autoUpdate:Boolean = false,
    val powerAnnouncements:PowerAnnouncements = PowerAnnouncements.ALL,
    val attention:AttentionSettings=AttentionSettings()
) {
    fun json() = JSONObject().apply {
        put("server", server); put("nickname", nickname); put("command", command)
        put("alerts", alerts); put("powerAnnouncements",powerAnnouncements.name); put("lowBattery", lowBattery); put("criticalBattery", criticalBattery)
        put("hotBattery", hotBattery); put("overlay", overlay)
        put("attention",attention.json())
        put("profileSchema", 2)
        put("profiles", org.json.JSONArray(profiles.map { it.json() }))
        put("activity", activity); put("armed", armed); put("idleSeconds", idleSeconds); put("feedback", feedback); put("autoUpdate",autoUpdate)
        put("bindings", JSONObject().apply { bindings.forEach { (control, binding) -> put(control.name, binding.json()) } })
    }
    companion object {
        fun parse(j: JSONObject): Config {
            val server = j.optString("server", "").trim()
            if (server.isNotEmpty()) {
                val uri = try { URI(server) } catch (_: Exception) { throw IllegalArgumentException("Invalid MRR server URL") }
                require(uri.scheme in listOf("http", "https") && uri.host != null && uri.userInfo == null &&
                    uri.query == null && uri.fragment == null && (uri.path.isNullOrEmpty() || uri.path == "/")) {
                    "Enter the MRR server origin, including http:// or https://"
                }
            }
            val nickname = j.optString("nickname", "Reeler").trim()
            val command = j.optString("command", "reeler").trim().lowercase(java.util.Locale.ROOT)
            require(nickname.length in 1..32 && nickname.none { it.isISOControl() }) { "Nickname must be 1 to 32 characters" }
            require(command.matches(Regex("[a-z0-9][a-z0-9_-]{0,23}"))) { "Command name must be 1 to 24 letters, numbers, underscores or hyphens" }
            val low = j.optInt("lowBattery", 20)
            val critical = j.optInt("criticalBattery", 5)
            val hot = j.optInt("hotBattery", 45)
            require(critical in 1..30 && low in 2..80 && critical < low) { "Critical battery threshold must be below the low threshold" }
            require(hot in 35..60) { "Battery temperature threshold must be 35 to 60 °C" }
            val profiles = ActivityProfile.parseList(j.optJSONArray("profiles"), j.optInt("profileSchema",1)<2)
            val savedActivity=j.optString("activity","")
            val activity = savedActivity.takeIf { id -> profiles.any { it.id == id } } ?: profiles.firstOrNull()?.id.orEmpty()
            val idle = j.optInt("idleSeconds", 120)
            require(idle in 15..86400) { "Idle timeout must be 15 to 86400 seconds" }
            val bindings = mutableMapOf<Control, Binding>()
            j.optJSONObject("bindings")?.let { raw ->
                for (control in Control.entries) raw.optJSONObject(control.name)?.let { bindings[control] = Binding.parse(it) }
            }
            require(bindings.values.map { it.device to it.input }.distinct().size == bindings.size) { "Each physical control must be unique" }
            return Config(server, nickname, command, j.optBoolean("alerts", true), low, critical, hot,
                j.optBoolean("overlay", true), activity, j.optBoolean("armed", false) && savedActivity==activity && activity.isNotEmpty(), idle,
                j.optBoolean("feedback", true), bindings.toMap(), profiles,j.optBoolean("autoUpdate",false),PowerAnnouncements.valueOf(j.optString("powerAnnouncements","ALL")),AttentionSettings.parse(j.optJSONObject("attention")))
        }
    }
}

/** Backups are complete documents, unlike the ordinary settings patch.
 * Reject truncation or malformed types before the atomic replacement. */
internal object ConfigBackup {
    fun export(config:JSONObject)=JSONObject().put("backupVersion",1).put("config",config)
    fun restore(backup:JSONObject):Config {
        require(backup.optInt("backupVersion",-1)==1) { "Unsupported backup version" }
        val data=backup.getJSONObject("config")
        val strings=listOf("server","nickname","command","activity","powerAnnouncements")
        val booleans=listOf("alerts","overlay","armed","feedback","autoUpdate")
        val numbers=listOf("lowBattery","criticalBattery","hotBattery","idleSeconds","profileSchema")
        require(strings.all { data.opt(it) is String }&&booleans.all { data.opt(it) is Boolean }&&
            numbers.all { data.opt(it) is Number }&&data.optJSONArray("profiles")!=null&&data.optJSONObject("bindings")!=null) { "Incomplete or invalid configuration backup" }
        require(data.getInt("profileSchema")==2) { "Unsupported activity profile schema" }
        val bindings=data.getJSONObject("bindings")
        require(bindings.keys().asSequence().all { key->Control.entries.any { it.name==key }&&bindings.optJSONObject(key)!=null }) { "Invalid controller bindings" }
        val parsed=Config.parse(data)
        require(data.getString("activity").isEmpty()||parsed.activity==data.getString("activity")) { "Backup selected activity is missing" }
        // Restoring to another phone must never arm physical input until the
        // operator has confirmed the actual hardware and permissions.
        return parsed.copy(armed=false)
    }
}

class ConfigStore(file: File) {
    private val atomic = AtomicFile(file)
    fun load(): Config {
        if (!atomic.baseFile.exists() && !File(atomic.baseFile.path + ".bak").exists()) return Config()
        return Config.parse(JSONObject(atomic.readFully().toString(Charsets.UTF_8)))
    }
    fun save(config: Config) {
        val stream = atomic.startWrite()
        try {
            stream.write(config.json().toString(2).toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (e: Exception) {
            atomic.failWrite(stream)
            throw e
        }
    }
}
