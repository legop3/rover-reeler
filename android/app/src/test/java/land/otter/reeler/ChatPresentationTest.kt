package land.otter.reeler

import org.junit.Assert.*
import org.junit.Test

class ChatPresentationTest {
    private val profile=ActivityProfile("arcade","Arcade","org.example.arcade",
        buttons=mapOf(Control.NEXT to listOf(ActionStep(StepKind.SWIPE)),Control.LIKE to listOf(ActionStep(StepKind.CLICK,"Play"))))
    @Test fun helpIncludesActualConfiguredCommandsAndControls() {
        val help=ChatPresentation.help("station",profile,"Arcade: Ready",listOf(ChatActivity(profile,true)))
        assertTrue(help.contains("station arcade - Arcade (selected)"))
        assertTrue(help.contains("Front left: Swipe up"))
        assertTrue(help.contains("Front right: Click Play"))
        assertTrue(help.contains("Side: Not assigned"))
        assertTrue(help.contains("drive up"))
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
