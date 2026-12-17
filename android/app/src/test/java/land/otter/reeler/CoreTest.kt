package land.otter.reeler

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class CoreTest {
    @Test fun configRoundTrip() {
        val config = Config(server = "https://example.org", nickname = "Photo station", command = "camera")
        assertEquals(config, Config.parse(config.json()))
    }
    @Test fun learnedBindingsPersistAndRejectDuplicateInputs() {
        val first = Binding("0123456789abcdef", "Controller", InputCode(1, 30, 1))
        val second = Binding("0123456789abcdef", "Controller", InputCode(3, 16, -1))
        val profile=ActivityProfile("video","Video","org.example.video",buttons=mapOf(Control.NEXT to listOf(ActionStep(StepKind.TAP))))
        val config = Config(activity = profile.id, armed = true, idleSeconds = 180,
            bindings = mapOf(Control.NEXT to first, Control.LIKE to second),profiles=listOf(profile))
        assertEquals(config, Config.parse(config.json()))
        assertEquals(Config(), Config.parse(JSONObject()))
        val duplicate = config.copy(bindings = mapOf(Control.NEXT to first, Control.LIKE to first))
        try { Config.parse(duplicate.json()); fail("Duplicate physical input accepted") }
        catch (_: IllegalArgumentException) {}
        try { InputCode(3, 0, 1); fail("Unsupported axis accepted") }
        catch (_: IllegalArgumentException) {}
    }
    @Test fun arbitraryProfilesPersistAndCommandsAreExact() {
        val profile = ActivityProfile("arcade","Arcade","org.example.arcade", readyTarget="id:game",
            startup=listOf(ActionStep(StepKind.CLICK,"Play")),
            buttons=mapOf(Control.NEXT to listOf(ActionStep(StepKind.KEY,key=21),ActionStep(StepKind.WAIT,duration=300))),
            sounds=mapOf(Control.NEXT to "none"))
        val config=Config(activity=profile.id,profiles=listOf(profile))
        assertEquals(config,Config.parse(config.json()))
        assertEquals("arcade",publicCommand("reeler Arcade","reeler",setOf("arcade")))
        assertNull(publicCommand("reeler arcade","reeler"))
        assertEquals(emptyList<ActivityProfile>(),Config.parse(Config(activity="",profiles=emptyList()).json()).profiles)
        assertTrue(Config.parse(JSONObject()).profiles.isEmpty())
        try { ActivityProfile("reboot","Bad","org.example.app"); fail("Reserved command accepted") }
        catch (_: IllegalArgumentException) {}
    }
    @Test fun untouchedLegacyDefaultsRemovedButOwnerProfilesSurvive() {
        val examples=ActivityProfile.legacyExamples()
        val edited=examples.first().copy(title="My edited activity")
        val custom=ActivityProfile("arcade","Arcade","org.example.arcade",buttons=mapOf(Control.NEXT to listOf(ActionStep(StepKind.SWIPE))))
        val old=Config(server="https://example.org",activity=examples.last().id,armed=true,
            profiles=listOf(edited,examples.last(),custom),bindings=mapOf(Control.NEXT to Binding("0123456789abcdef","Controller",InputCode(1,30,1))))
        val migrated=Config.parse(old.json().apply { remove("profileSchema") })
        assertEquals(listOf(edited,custom),migrated.profiles)
        assertEquals(old.bindings,migrated.bindings)
        assertEquals(old.server,migrated.server)
        assertFalse(migrated.armed)
        assertEquals(migrated,Config.parse(migrated.json()))
        assertTrue(Config.parse(JSONObject()).profiles.isEmpty())
    }
    @Test fun visualGesturesScaleAndRejectInvalidPoints() {
        val gesture=ScreenGesture.parse(JSONObject().put("x",0.5).put("y",0.25).put("toX",0.5).put("toY",0.75)
            .put("swipe",true).put("duration",300),1080,2400)
        assertEquals(540,gesture.x)
        assertEquals(600,gesture.y)
        assertEquals(1799,gesture.toY)
        assertTrue(gesture.swipe)
        val invalid=JSONObject().put("x",1.1).put("y",0.2).put("toX",0.2).put("toY",0.3)
        try { ScreenGesture.parse(invalid,1080,2400);fail("Out of screen gesture accepted") } catch(_:IllegalArgumentException){}
    }
    @Test fun semanticSelectorsMatchByIdentityRatherThanPosition() {
        val like=ElementIdentity("app:id/action","","Like","Button",listOf("id:video"))
        val share=like.copy(description="Share")
        val selector=ElementSelector.choose(listOf(like,share),0)!!
        assertEquals(1,selector.resolve(listOf(share,like)))
        assertNull(selector.resolve(listOf(share,like.copy(description="Unlike"))))
        val countLabel=like.copy(text="21")
        assertEquals(0,ElementSelector.choose(listOf(countLabel),0)!!.resolve(listOf(countLabel.copy(text="22"))))
        val byId=ElementSelector.byResource(listOf(like),0)!!
        assertEquals(0,byId.resolve(listOf(like.copy(description="Unlike"))))
        assertNull(ElementSelector.byResource(listOf(like,share),0))
        assertEquals(selector,ElementSelector.decode(selector.encode()))
        val step=ActionStep(StepKind.CLICK,selector.encode())
        assertEquals(step,ActionStep.parse(step.json()))
    }
    @Test fun semanticSelectorsDistinguishRepeatedControlsByScopeOrOccurrence() {
        val a=ElementIdentity("app:id/button","Open","","Button",listOf("id:first"))
        val b=a.copy(context=listOf("id:second"))
        val scoped=ElementSelector.choose(listOf(a,b),1)!!
        assertEquals(0,scoped.resolve(listOf(b,a)))
        val duplicate=ElementSelector.choose(listOf(a,a),1)!!
        assertEquals(1,duplicate.resolve(listOf(a,a)))
        assertNull(duplicate.resolve(listOf(a)))
        assertNull(duplicate.resolve(listOf(a,a,a)))
    }
    @Test fun rejectsInvalidConfig() {
        for (bad in listOf(
            JSONObject().put("server", "file:///tmp/test"),
            JSONObject().put("server", "https://user:pass@example.org"),
            JSONObject().put("criticalBattery", 30).put("lowBattery", 20),
            JSONObject().put("command", "reeler reboot"),
            JSONObject().put("powerAnnouncements","INVALID")
        )) {
            try { Config.parse(bad); fail("Invalid configuration accepted") } catch (_: IllegalArgumentException) {}
        }
    }
    @Test fun batteryThresholdsDoNotFlood() {
        val tracker = HealthTracker()
        fun level(p: Int) = tracker.update(BatteryReading(p, false, false, 30.0), Config()).map { it.message }
        assertTrue(level(50).isEmpty())
        assertEquals(listOf("Battery low (20%)."), level(20))
        assertTrue(level(21).isEmpty())
        assertEquals(listOf("Battery critical (5%)."), level(5))
        assertTrue(level(7).isEmpty())
        assertEquals(listOf("Battery low (8%)."), level(8))
        assertEquals(listOf("Battery recovered (23%)."), level(23))
        assertTrue(tracker.problems().isEmpty())
    }
    @Test fun powerAnnouncementsAreIndependentFromHealthAndPreserveLogs(){
        for(mode in PowerAnnouncements.entries){
            val tracker=HealthTracker();val config=Config(powerAnnouncements=mode)
            assertEquals(config,Config.parse(config.json()))
            assertTrue(tracker.update(BatteryReading(50,false,false,30.0),config).isEmpty())
            val plugged=tracker.update(BatteryReading(50,true,true,30.0),config)
            assertEquals(listOf("External power connected.","Charging started."),plugged.map { it.message })
            assertEquals(when(mode){
                PowerAnnouncements.ALL->listOf("External power connected.","Charging started.")
                PowerAnnouncements.PLUGGED_IN->listOf("Charging started.")
                PowerAnnouncements.OFF->emptyList()
            },plugged.mapNotNull { it.chatMessage(config) })
            val unplug=tracker.update(BatteryReading(19,false,false,46.0),config)
            val messages=unplug.mapNotNull { it.chatMessage(config) }
            assertTrue(messages.contains("Battery low (19%)."))
            assertTrue(messages.any { it.startsWith("Battery temperature high") })
            assertEquals(mode==PowerAnnouncements.ALL,messages.contains("External power disconnected."))
            assertTrue(unplug.mapNotNull { it.chatMessage(config.copy(alerts=false)) }.isEmpty())
            val full=tracker.update(BatteryReading(100,true,false,30.0),config)
            assertEquals(mode!=PowerAnnouncements.OFF,full.mapNotNull { it.chatMessage(config) }.contains("External power connected."))
            val starts=tracker.update(BatteryReading(99,true,true,30.0),config)
            assertEquals(mode==PowerAnnouncements.ALL,starts.mapNotNull { it.chatMessage(config) }.contains("Charging started."))
        }
        assertEquals(PowerAnnouncements.ALL,Config.parse(JSONObject()).powerAnnouncements)
    }
    @Test fun reportsExistingProblemOnReconnect() {
        val tracker = HealthTracker()
        assertTrue(tracker.update(BatteryReading(3, false, false, 47.0), Config()).isEmpty())
        assertEquals(2, tracker.problems().size)
    }
    @Test fun publicCommandsAreExactAndNonAdministrative() {
        assertEquals("status", publicCommand(" REELER   Status ", "reeler"))
        assertEquals("help", publicCommand("reeler", "reeler"))
        assertEquals("youtube", publicCommand("reeler youtube", "reeler", setOf("youtube")))
        assertEquals("stats", publicCommand("reeler stats", "reeler"))
        for (text in listOf("reeler reboot", "reeler next", "hello reeler", "reelers status", "reeler status now", "!reeler status"))
            assertNull(publicCommand(text, "reeler"))
    }
    @Test fun selectorFastPathPreservesExactOccurrenceAndRejectsChangedGroup(){
        val selector=ElementSelector(id="app:id/control",occurrence=1,count=2)
        val nodes=listOf(ElementIdentity(id="app:id/control"),ElementIdentity(id="other"),
            ElementIdentity(id="app:id/control"))
        assertEquals(selector.resolve(nodes),selector.resolveMatching(nodes.size){selector.matches(nodes[it])})
        assertEquals(2,selector.resolveMatching(3){it!=1})
        assertNull(selector.resolveMatching(3){true})
        assertNull(selector.resolveMatching(3){it==0})
    }

}
