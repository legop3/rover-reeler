package land.otter.reeler

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class CoreTest {
    @Test fun configRoundTrip() {
        val config = Config(server = "https://example.org", nickname = "Photo station", command = "camera")
        assertEquals(config, Config.parse(config.json()))
    }
    @Test fun rejectsInvalidConfig() {
        for (bad in listOf(
            JSONObject().put("server", "file:///tmp/test"),
            JSONObject().put("server", "https://user:pass@example.org"),
            JSONObject().put("criticalBattery", 30).put("lowBattery", 20),
            JSONObject().put("command", "reeler reboot")
        )) {
            try { Config.parse(bad); fail("Invalid configuration accepted") } catch (_: IllegalArgumentException) {}
        }
    }
    @Test fun batteryThresholdsDoNotFlood() {
        val tracker = HealthTracker()
        fun level(p: Int) = tracker.update(BatteryReading(p, false, false, 30.0), Config())
        assertTrue(level(50).isEmpty())
        assertEquals(listOf("Battery low (20%)."), level(20))
        assertTrue(level(21).isEmpty())
        assertEquals(listOf("Battery critical (5%)."), level(5))
        assertTrue(level(7).isEmpty())
        assertEquals(listOf("Battery low (8%)."), level(8))
        assertEquals(listOf("Battery recovered (23%)."), level(23))
        assertTrue(tracker.problems().isEmpty())
    }
    @Test fun reportsExistingProblemOnReconnect() {
        val tracker = HealthTracker()
        assertTrue(tracker.update(BatteryReading(3, false, false, 47.0), Config()).isEmpty())
        assertEquals(2, tracker.problems().size)
    }
    @Test fun publicCommandsAreExactAndNonAdministrative() {
        assertEquals("status", publicCommand(" REELER   Status ", "reeler"))
        assertEquals("help", publicCommand("reeler", "reeler"))
        for (text in listOf("reeler reboot", "reeler next", "hello reeler", "reelers status", "reeler status now", "!reeler status"))
            assertNull(publicCommand(text, "reeler"))
    }
}
