package land.otter.reeler

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class Control(val label: String) {
    NEXT("Front left"), LIKE("Front right"), PREVIOUS("Side")
}
data class InputCode(val type: Int, val code: Int, val direction: Int) {
    init {
        require((type == 1 && code in 1..767 && direction == 1) ||
            (type == 3 && code in 16..23 && direction in listOf(-1, 1)))
    }
    fun label() = if (type == 1) "Button $code" else "Direction $code / $direction"
}
data class Binding(val device: String, val name: String, val input: InputCode) {
    init { require(device.matches(Regex("[0-9a-f]{16}")) && name.length in 1..255) }
    fun json() = JSONObject().put("device", device).put("name", name)
        .put("type", input.type).put("code", input.code).put("direction", input.direction)
    companion object {
        fun parse(j: JSONObject) = Binding(j.getString("device"), j.getString("name"),
            InputCode(j.getInt("type"), j.getInt("code"), j.getInt("direction")))
    }
}
data class ControllerDevice(val id: String, val path: String, val name: String) {
    fun json() = JSONObject().put("id", id).put("name", name)
}

/** A root helper owns each explicitly chosen device grab. A closed pipe releases it.
 * Only new physical press edges are sent; unselected devices are never captured. */
class ControllerDriver(context: Context) {
    private val helper = File(context.applicationInfo.nativeLibraryDir, "libreeler_input.so")
    private fun command(vararg args: String): Process {
        check(helper.canExecute()) { "Native controller helper unavailable" }
        require(!helper.absolutePath.contains("'"))
        require(args.all { it.matches(Regex("[a-zA-Z0-9_./-]+")) })
        return ProcessBuilder("su", "-c", "exec '${helper.absolutePath}' " + args.joinToString(" "))
            .redirectErrorStream(true).start()
    }
    fun inventory(): List<ControllerDevice> {
        val p = command("list")
        try {
            p.outputStream.close()
            // The bounded native inventory is smaller than a pipe buffer on normal devices.
            val out = java.util.concurrent.FutureTask { p.inputStream.bufferedReader().use { it.readLines() } }
            Thread(out, "reeler-inventory").apply { isDaemon = true }.start()
            check(p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0) { "Controller inventory failed" }
            val devices = out.get(1, TimeUnit.SECONDS).mapNotNull { line ->
                val x = line.split('\t', limit = 3)
                if (x.size == 3 && x[0].matches(Regex("[0-9a-f]{16}")) &&
                    x[1].matches(Regex("/dev/input/event[0-9]{1,5}")) && x[2].isNotBlank())
                    ControllerDevice(x[0], x[1], x[2].take(255)) else null
            }
            // Identical devices without a unique physical identifier are ambiguous.
            return devices.groupBy { it.id }.values.filter { it.size == 1 }.map { it.first() }
        } finally { p.destroyForcibly() }
    }
    fun capture(device: ControllerDevice, ready: () -> Unit, press: (InputCode) -> Unit,
                stopped: () -> Unit): Capture {
        val p = command("capture", device.path, device.id)
        return Capture(p, ready, press, stopped)
    }
    class Capture(private val process: Process, ready: () -> Unit, press: (InputCode) -> Unit,
                  stopped: () -> Unit) : AutoCloseable {
        private val closed = AtomicBoolean()
        init {
            Thread({
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            if (!closed.get()) {
                                if (line == "READY") ready()
                                else if (line.startsWith("P ")) {
                                    val parts = line.split(' ')
                                    val code = runCatching {
                                        InputCode(parts[1].toInt(), parts[2].toInt(), parts[3].toInt())
                                    }.getOrNull()
                                    if (code != null) press(code)
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                    // The owner observes loss of the session, including unplug and root denial.
                } finally { close(); stopped() }
            }, "reeler-controller").apply { isDaemon = true }.start()
        }
        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            runCatching { process.outputStream.close() }
            process.destroy()
        }
    }
}
