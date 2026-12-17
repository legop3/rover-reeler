package land.otter.reeler

import java.util.concurrent.TimeUnit

/** Only fixed, internal operations are allowed. There is no web-to-shell bridge. */
class RootAccess(private val packageName: String) {
    data class Result(val ok: Boolean, val message: String)
    private fun execute(command: String, seconds: Long = 30): Result {
        var process: Process? = null
        return try {
            val child = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
            process = child
            if (!child.waitFor(seconds, TimeUnit.SECONDS)) {
                child.destroyForcibly()
                Result(false, "Root request timed out. Check your root manager.")
            } else {
                // These fixed commands have small outputs. Never pass user data as a command.
                val output = child.inputStream.bufferedReader().use { it.readText().trim() }.take(400)
                Result(child.exitValue() == 0, output)
            }
        } catch (e: Exception) {
            Result(false, e.message ?: "Root is unavailable")
        } finally { process?.destroy() }
    }
    fun check(): Result {
        val result = execute("id -u")
        return if (result.ok && result.message == "0") Result(true, "Root granted")
        else Result(false, result.message.ifBlank { "Root access denied" })
    }
    fun allowOverlay(): Result {
        require(packageName.matches(Regex("[a-zA-Z0-9_.]+")))
        return execute("cmd appops set $packageName SYSTEM_ALERT_WINDOW allow", 10)
    }
}
