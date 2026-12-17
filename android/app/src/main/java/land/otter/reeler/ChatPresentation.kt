package land.otter.reeler

/** Chat is recreational, never an administrative or synthetic-input surface. */
internal data class ChatActivity(val profile:ActivityProfile,val available:Boolean,val reason:String="")
internal object ChatPresentation {
    private fun describe(step:ActionStep):String=when(step.kind){
        StepKind.CLICK -> "Click "+(runCatching { ElementSelector.decode(step.target)?.label() }.getOrNull()
            ?: step.target.removePrefix("id:").substringAfterLast('/')).take(70)
        StepKind.TAP -> "Tap"
        StepKind.SWIPE -> if(kotlin.math.abs(step.toY-step.y)>=kotlin.math.abs(step.toX-step.x))
            if(step.toY<step.y)"Swipe up" else "Swipe down"
            else if(step.toX<step.x)"Swipe left" else "Swipe right"
        StepKind.WAIT -> "Wait"
        StepKind.KEY -> when(step.key){4->"Back";19->"Up";20->"Down";21->"Left";22->"Right";23,66->"Select";62->"Space";85->"Play/pause";87->"Next track";88->"Previous track";126->"Play";127->"Pause";else->"Media key"}
    }
    fun controls(profile:ActivityProfile):String=Control.entries.joinToString(" · "){control->
        val description=if(profile.kind==ActivityKind.PHOTO_BOOTH)when(control){
            Control.NEXT->"Next effect";Control.LIKE->"Take photo";Control.PREVIOUS->"Previous effect"
        } else profile.buttons[control].orEmpty().joinToString(" → ",transform=::describe).ifBlank { "Not assigned" }
        "${control.label}: $description"
    }
    fun modes(prefix:String,activities:List<ChatActivity>,selected:String):String {
        if(activities.none { it.profile.enabled })return "No activities are enabled. Ask the station operator to configure one."
        return "Activities (send the full command):\n"+activities.filter { it.profile.enabled }.joinToString("\n"){a->
            val p=a.profile
            "${prefix} ${p.id} - ${p.title}"+(if(p.id==selected)" (selected)" else "")+
                (if(!a.available)" [Unavailable: ${a.reason}]" else "")
        }
    }
    // Help is a command directory, not a live diagnostic report. Status,
    // modes and selection responses retain their operational information.
    fun help(prefix:String,activities:List<ChatActivity>,beacon:Boolean=false):String = buildList {
        add("Reeler")
        add("Drive up to the phone and use the buttons.")
        add("")
        activities.filter { it.profile.enabled }.forEach { a ->
            add("$prefix ${a.profile.id} - ${a.profile.title}")
        }
        add("$prefix status - Availability")
        add("$prefix stats - Statistics")
        if(beacon&&activities.none { it.profile.id=="beacon" })add("$prefix beacon - Find Reeler")
    }.joinToString("\n")
    fun readyMessage(title:String,activeControls:Int):String = if(activeControls==3)
        "$title is ready. Drive up and use the physical buttons."
        else "$title is open, but only $activeControls/3 physical controls are active. The operator may need to check the controller."
    fun selected(title:String,maintenance:Boolean,awake:Boolean,ready:Boolean,alreadySelected:Boolean,blocker:String?,activeControls:Int=3):String=when{
        maintenance -> "$title selected, but the station is paused for maintenance. Ask the operator to press Resume appliance in Reeler. Chat cannot resume maintenance."
        blocker!=null -> "$title selected, but unavailable: $blocker"
        !awake -> "$title selected. The phone is asleep; drive up and press a physical button to wake it."
        alreadySelected&&ready&&activeControls==3 -> "$title is already open and ready. Drive up and use the physical buttons."
        alreadySelected&&ready -> readyMessage(title,activeControls)
        alreadySelected -> "$title is selected; the station is preparing the activity."
        else -> "Switching to $title. I will announce when it is ready."
    }
}
