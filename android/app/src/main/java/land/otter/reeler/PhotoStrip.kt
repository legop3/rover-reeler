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
    fun compose(frames:List<Bitmap>,settings:PhotoSettings):Bitmap {
        require(frames.size==settings.stripCount)
        if(frames.size==1&&!settings.timestamp)return frames.first()
        val layout=layout(frames.size,settings.stripGrid)
        val w=frames.first().width;val h=frames.first().height
        val scale=kotlin.math.min(1.0,kotlin.math.sqrt(2073600.0/(w.toDouble()*h*layout.columns*layout.rows)))
        val cw=(w*scale).toInt().coerceAtLeast(1);val ch=(h*scale).toInt().coerceAtLeast(1)
        val gap=(cw/40).coerceAtLeast(4)
        val footer=if(settings.timestamp)maxOf(28,cw/12) else 0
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
        if(settings.timestamp){
            paint.color=Color.BLACK;paint.textAlign=Paint.Align.CENTER;paint.textSize=footer*0.48f
            canvas.drawText(SimpleDateFormat("yyyy-MM-dd HH:mm",Locale.ROOT).format(Date()),out.width/2f,out.height-footer*0.3f,paint)
        }
        return out
    }
}
