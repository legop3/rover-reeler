package land.otter.reeler

import org.json.JSONObject

enum class Control(val label: String) {
    NEXT("Front left"), LIKE("Front right"), PREVIOUS("Side")
}
data class InputCode(val type: Int, val code: Int, val direction: Int) {
    init {
        require((type == 1 && code in 1..767 && direction == 1) ||
            (type == 3 && code in 16..23 && direction in listOf(-1, 1)) ||
            (type == 4 && code in 1..3 && direction == 1))
    }
    fun label() = if (type == 1 || type == 4) "Button $code" else "Direction $code / $direction"
}
data class Binding(val device: String, val name: String, val input: InputCode) {
    init { require(BleProtocol.validId(device) && name.length in 1..255 && (BleProtocol.isNative(device)==(input.type==4))) }
    fun json() = JSONObject().put("device", device).put("name", name)
        .put("type", input.type).put("code", input.code).put("direction", input.direction)
    companion object {
        fun parse(j: JSONObject) = Binding(j.getString("device"), j.getString("name"),
            InputCode(j.getInt("type"), j.getInt("code"), j.getInt("direction")))
    }
}
data class ControllerDevice(val id: String, val path: String, val name: String) {
    val native get()=BleProtocol.isNative(id)
    fun json() = JSONObject().put("id", id).put("name", name).put("transport",if(native)"BLE" else "HID")
}

/** Typed controller operations share the single privileged root session. */
class ControllerDriver(private val root: RootAccess) {
    fun inventory(): List<ControllerDevice> {
        val reply = root.request("list")
        check(reply.code == 0) { "Controller inventory failed" }
        val devices = reply.rows.mapNotNull { line ->
            val x = line.split('\t', limit = 3)
            if (x.size == 3 && x[0].matches(Regex("[0-9a-f]{16}")) &&
                x[1].matches(Regex("/dev/input/event[0-9]{1,5}")) && x[2].isNotBlank())
                ControllerDevice(x[0],x[1],x[2].take(255)) else null
        }
        return devices.groupBy { it.id }.values.filter { it.size == 1 }.map { it.first() }
    }
    fun capture(device: ControllerDevice, ready: () -> Unit, press: (InputCode) -> Unit,
                stopped: () -> Unit): Capture = Capture(root,root.grab(device,ready,press,stopped))
    class Capture(private val root: RootAccess, private val token: Int) : AutoCloseable {
        override fun close() = root.release(token)
    }
}
