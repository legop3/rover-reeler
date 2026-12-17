package land.otter.reeler

import org.junit.Assert.*
import org.junit.Test

class ChatPresentationTest {
    private val profile=ActivityProfile("arcade","Arcade","org.example.arcade",
        buttons=mapOf(Control.NEXT to listOf(ActionStep(StepKind.SWIPE)),Control.LIKE to listOf(ActionStep(StepKind.CLICK,"Play"))))
    @Test fun helpIsOnlyTheConciseCommandDirectory() {
        val photo=ActivityProfile("photo","Photo Booth","",kind=ActivityKind.PHOTO_BOOTH)
        val disabled=profile.copy(id="disabled",enabled=false)
        val help=ChatPresentation.help("station",listOf(ChatActivity(profile,false,"App not installed"),
            ChatActivity(photo,true),ChatActivity(disabled,true)))
        assertEquals("Reeler\nDrive up to the phone and use the buttons.\n\n"+
            "station arcade - Arcade\nstation photo - Photo Booth\n"+
            "station status - Availability\nstation stats - Statistics",help)
        assertEquals("Reeler\nDrive up to the phone and use the buttons.\n\n"+
            "station status - Availability\nstation stats - Statistics",ChatPresentation.help("station",emptyList()))
    }
    @Test fun physicalControlDescriptionsRemainAvailableSeparately() {
        val controls=ChatPresentation.controls(profile)
        assertTrue(controls.contains("Front left: Swipe up"))
        assertTrue(controls.contains("Front right: Click Play"))
        assertTrue(controls.contains("Side: Not assigned"))
    }
    @Test fun selectionExplainsMaintenanceSleepAndAlreadyReady() {
        assertTrue(ChatPresentation.selected("Arcade",true,true,false,true,null).contains("Resume appliance"))
        assertTrue(ChatPresentation.selected("Arcade",false,false,false,false,null).contains("physical button"))
        assertTrue(ChatPresentation.selected("Arcade",false,true,true,true,null).contains("already open and ready"))
        assertTrue(ChatPresentation.selected("Arcade",false,true,true,true,null,0).contains("0/3 physical controls"))
        assertFalse(ChatPresentation.readyMessage("Arcade",0).contains("Drive up"))
        assertTrue(ChatPresentation.selected("Arcade",false,true,false,false,null).contains("announce when"))
    }
    @Test fun unavailableActivitiesAreExplicit() {
        val modes=ChatPresentation.modes("station",listOf(ChatActivity(profile,false,"App not installed")),"other")
        assertTrue(modes.contains("Unavailable: App not installed"))
        assertTrue(ChatPresentation.selected("Arcade",false,true,false,false,"Root unavailable").contains("Root unavailable"))
    }
}
