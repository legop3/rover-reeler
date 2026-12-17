package land.otter.reeler

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

/** Captures are transient, only on explicit maintenance requests. Preserve
 * native display dimensions while reducing the preview's transfer size. */
data class DesktopFrame(val id: Long, val width: Int, val height: Int, val image: String) {
    fun json()=JSONObject().put("frame",id).put("width",width).put("height",height).put("image",image)
    companion object {
        fun capture(root: RootAccess,id: Long): DesktopFrame {
            val png=root.screenshot()
            val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
            BitmapFactory.decodeByteArray(png,0,png.size,bounds)
            val w=bounds.outWidth; val h=bounds.outHeight
            check(w in 50..8192 && h in 50..8192 && w.toLong()*h<=24_000_000L) { "Android did not return a valid screen image" }
            val opts=BitmapFactory.Options().apply {
                inSampleSize=if(maxOf(w,h)>1800) 2 else 1
                inPreferredConfig=Bitmap.Config.RGB_565
            }
            val bitmap=BitmapFactory.decodeByteArray(png,0,png.size,opts) ?: error("Could not decode screen image")
            try {
                val bytes=ByteArrayOutputStream()
                check(bitmap.compress(Bitmap.CompressFormat.JPEG,75,bytes)) { "Could not encode screen image" }
                return DesktopFrame(id,w,h,Base64.encodeToString(bytes.toByteArray(),Base64.NO_WRAP))
            } finally { bitmap.recycle() }
        }
    }
}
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
