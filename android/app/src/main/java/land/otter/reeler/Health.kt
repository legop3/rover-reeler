package land.otter.reeler

data class BatteryReading(val percent: Int?, val plugged: Boolean, val charging: Boolean, val temperature: Double?)
enum class BatteryBand { NORMAL, LOW, CRITICAL }

/** Keep diagnostics complete; only the delivery policy filters chat messages. */
data class HealthChange(val message:String,val power:Boolean=false,val plugMessage:String?=null) {
    fun chatMessage(config:Config):String?=if(!config.alerts)null else if(!power)message else when(config.powerAnnouncements){
        PowerAnnouncements.ALL -> message
        PowerAnnouncements.PLUGGED_IN -> plugMessage
        PowerAnnouncements.OFF -> null
    }
}

/** A single transition detector, independent of MRR connectivity. */
class HealthTracker {
    private var previous: BatteryReading? = null
    private var band = BatteryBand.NORMAL
    private var hot = false
    fun update(next: BatteryReading, config: Config): List<HealthChange> {
        val out = mutableListOf<HealthChange>()
        val old = previous
        val percent = next.percent
        if (old != null && old.plugged != next.plugged) {
            out += HealthChange(if(next.plugged)"External power connected." else "External power disconnected.",power=true,
                plugMessage=if(next.plugged)if(next.charging)"Charging started." else "External power connected." else null)
        }
        if (old != null && old.charging != next.charging) {
            out += HealthChange(if(next.charging)"Charging started." else "Charging stopped.",power=true)
        }
        if (percent != null) {
            val newBand = when {
                percent <= config.criticalBattery -> BatteryBand.CRITICAL
                band == BatteryBand.CRITICAL && percent < config.criticalBattery + 3 -> BatteryBand.CRITICAL
                percent <= config.lowBattery -> BatteryBand.LOW
                band != BatteryBand.NORMAL && percent < config.lowBattery + 3 -> BatteryBand.LOW
                else -> BatteryBand.NORMAL
            }
            if (old != null && band != newBand) {
                out += HealthChange(when (newBand) {
                    BatteryBand.CRITICAL -> "Battery critical ($percent%)."
                    BatteryBand.LOW -> "Battery low ($percent%)."
                    BatteryBand.NORMAL -> "Battery recovered ($percent%)."
                })
            }
            band = newBand
        }
        next.temperature?.let { temperature ->
            val newHot = temperature >= config.hotBattery || (hot && temperature >= config.hotBattery - 2)
            if (old != null && hot != newHot) {
                out += HealthChange(if (newHot) "Battery temperature high (${"%.1f".format(java.util.Locale.ROOT, temperature)} °C)." else "Battery temperature recovered.")
            }
            hot = newHot
        }
        previous = next
        return out
    }
    fun problems(): List<String> {
        val reading = previous ?: return emptyList()
        val result = mutableListOf<String>()
        if (band != BatteryBand.NORMAL) result += "Battery ${band.name.lowercase(java.util.Locale.ROOT)} (${reading.percent ?: "unknown"}%)."
        if (hot) result += "Battery temperature high (${reading.temperature} °C)."
        return result
    }
}

fun publicCommand(text: String, name: String, activities: Set<String> = emptySet()): String? {
    val words = text.trim().lowercase(java.util.Locale.ROOT).split(Regex("\\s+"))
    if (words.firstOrNull() != name || words.size > 2) return null
    val command = words.getOrElse(1) { "help" }
    return command.takeIf { it in (setOf("help", "status", "modes", "stats", "beacon") + activities) }
}
