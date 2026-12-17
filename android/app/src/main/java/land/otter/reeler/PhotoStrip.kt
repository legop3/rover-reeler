package land.otter.reeler

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal object PhotoStrip {
    data class Layout(val columns:Int,val rows:Int)
    fun layout(count:Int,grid:Boolean):Layout {
        require(count in 1..4)
        val cols=if(grid&&count>1)2 else 1
        return Layout(cols,(count+cols-1)/cols)
    }
    /** Compose on the existing photo I/O worker, preserving every frame's
     * full aspect ratio and bounding the output to the input frame budget. */
    fun compose(frames:List<Bitmap>,settings:PhotoSettings,audience:Audience,server:String,capturedAt:Long):Bitmap {
        require(frames.size==settings.stripCount)
        if(frames.size==1&&!settings.timestamp&&!settings.sessionBranding)return frames.first()
        val layout=layout(frames.size,settings.stripGrid)
        val w=frames.first().width;val h=frames.first().height
        val scale=kotlin.math.min(1.0,kotlin.math.sqrt(2073600.0/(w.toDouble()*h*layout.columns*layout.rows)))
        val cw=(w*scale).toInt().coerceAtLeast(1);val ch=(h*scale).toInt().coerceAtLeast(1)
        val gap=(cw/40).coerceAtLeast(4)
        val lines=buildList {
            if(settings.sessionBranding){
                val name=runCatching { java.net.URI(server).host }.getOrNull()
                if(!name.isNullOrBlank())add(name)
                if(audience.connected&&audience.activeRovers.isNotEmpty())
                    add("Driving: "+audience.activeRovers.joinToString(", ") { it.name })
            }
            if(settings.timestamp){
                val format=SimpleDateFormat("yyyy-MM-dd HH:mm",Locale.ROOT)
                if(audience.connected&&audience.timezone in java.util.TimeZone.getAvailableIDs())format.timeZone=java.util.TimeZone.getTimeZone(audience.timezone)
                add(format.format(Date(capturedAt)))
            }
        }
        val lineHeight=maxOf(28,cw/12)
        val footer=lineHeight*lines.size
        val out=Bitmap.createBitmap(cw*layout.columns+gap*(layout.columns+1),ch*layout.rows+gap*(layout.rows+1)+footer,Bitmap.Config.ARGB_8888)
        val canvas=Canvas(out);canvas.drawColor(Color.WHITE)
        val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        frames.forEachIndexed { i,frame ->
            val x=gap+(i%layout.columns)*(cw+gap);val y=gap+(i/layout.columns)*(ch+gap)
            val factor=minOf(cw.toDouble()/frame.width,ch.toDouble()/frame.height)
            val fw=(frame.width*factor).toInt().coerceAtLeast(1);val fh=(frame.height*factor).toInt().coerceAtLeast(1)
            val left=x+(cw-fw)/2;val top=y+(ch-fh)/2
            canvas.drawBitmap(frame,null,Rect(left,top,left+fw,top+fh),paint)
        }
        if(lines.isNotEmpty()){
            // A visible active-rover list is context, never an attribution.
            if(settings.sessionBranding&&audience.activeRovers.isNotEmpty()){
                val colors=audience.activeRovers.mapNotNull { runCatching { Color.parseColor(it.color) }.getOrNull() }
                colors.forEachIndexed { i,color->
                    paint.color=color
                    canvas.drawRect(out.width*i/colors.size.toFloat(),out.height-footer.toFloat(),
                        out.width*(i+1)/colors.size.toFloat(),out.height-footer+3f,paint)
                }
            }
            paint.color=Color.BLACK;paint.textAlign=Paint.Align.CENTER
            lines.forEachIndexed { i,line->
                paint.textSize=lineHeight*0.48f
                if(paint.measureText(line)>out.width*0.94f)paint.textSize*=out.width*0.94f/paint.measureText(line)
                canvas.drawText(line,out.width/2f,out.height-footer+lineHeight*(i+0.7f),paint)
            }
        }
        return out
    }
}
