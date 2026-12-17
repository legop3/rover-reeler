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
    fun allowMediaAccess(): Result {
        require(packageName.matches(Regex("[a-zA-Z0-9_.]+")))
        val service = "$packageName/$packageName.MediaAccess"
        // Keep other enabled accessibility services intact. No global security changes.
        return execute("old=\$(settings get secure enabled_accessibility_services); " +
            "case \":\$old:\" in *:\'$service\':*|*:\'$packageName/.MediaAccess\':*) ;; *) " +
            "if [ -z \"\$old\" ] || [ \"\$old\" = null ]; then old='$service'; " +
            "else old=\"\$old:$service\"; fi; " +
            "settings put secure enabled_accessibility_services \"\$old\" || exit 1;; esac; " +
            "settings put secure accessibility_enabled 1", 10)
    }
    fun screen(on: Boolean): Result = execute("input keyevent " + if (on) "224" else "223", 5)
    fun launch(mode: ActivityMode): Result =
        execute("am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p ${mode.packageId}", 8)
    fun allowOverlay(): Result {
        require(packageName.matches(Regex("[a-zA-Z0-9_.]+")))
        return execute("cmd appops set $packageName SYSTEM_ALERT_WINDOW allow", 10)
    }
}
