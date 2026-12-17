package land.otter.reeler

import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.net.URI

data class Config(
    val server: String = "",
    val nickname: String = "Reeler",
    val command: String = "reeler",
    val alerts: Boolean = true,
    val lowBattery: Int = 20,
    val criticalBattery: Int = 5,
    val hotBattery: Int = 45,
    val overlay: Boolean = true
) {
    fun json() = JSONObject().apply {
        put("server", server); put("nickname", nickname); put("command", command)
        put("alerts", alerts); put("lowBattery", lowBattery); put("criticalBattery", criticalBattery)
        put("hotBattery", hotBattery); put("overlay", overlay)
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
            return Config(server, nickname, command, j.optBoolean("alerts", true), low, critical, hot, j.optBoolean("overlay", true))
        }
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
