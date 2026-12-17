package land.otter.reeler

import org.json.JSONObject
import kotlin.math.roundToInt

data class ScreenGesture(val x: Int,val y: Int,val toX: Int,val toY: Int,val duration: Int,val swipe: Boolean) {
    companion object {
        fun parse(j: JSONObject,width: Int,height: Int): ScreenGesture {
            fun coordinate(name:String,size:Int):Int {
                val fraction=j.getDouble(name)
                require(fraction.isFinite() && fraction in 0.0..1.0) { "Pointer outside phone screen" }
                return (fraction*(size-1)).roundToInt()
            }
            return ScreenGesture(coordinate("x",width),coordinate("y",height),
                coordinate("toX",width),coordinate("toY",height),
                j.optInt("duration",200).coerceIn(50,3000),j.optBoolean("swipe",false))
        }
    }
}
