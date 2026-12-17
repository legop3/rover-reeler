package land.otter.reeler

import kotlin.math.*

/** Pure pixel transforms: the exact rendered frame is used for preview and
 * the captured JPEG. Input arrays are not modified. */
internal object PhotoEffects {
    private fun rgb(r:Int,g:Int,b:Int)=0xff000000.toInt() or (r.coerceIn(0,255) shl 16) or (g.coerceIn(0,255) shl 8) or b.coerceIn(0,255)
    private fun red(c:Int)=(c ushr 16) and 255
    private fun green(c:Int)=(c ushr 8) and 255
    private fun blue(c:Int)=c and 255
    private fun luma(c:Int)=(77*red(c)+150*green(c)+29*blue(c)) shr 8
    fun render(input:IntArray,width:Int,height:Int,effect:PhotoEffect):IntArray = IntArray(input.size).also { renderInto(input,it,width,height,effect) }
    fun renderInto(input:IntArray,output:IntArray,width:Int,height:Int,effect:PhotoEffect) {
        require(width>0&&height>0&&input.size==width*height&&output.size==input.size&&input!==output)
        if(effect==PhotoEffect.NORMAL||effect==PhotoEffect.FRAME){input.copyInto(output);return}
        val cx=(width-1)*0.5;val cy=(height-1)*0.5
        val block=(min(width,height)/36).coerceAtLeast(4)
        for(y in 0 until height)for(x in 0 until width){
            val i=y*width+x;val c=input[i];val r=red(c);val g=green(c);val b=blue(c)
            output[i]=when(effect){
                PhotoEffect.MONO -> luma(c).let { rgb(it,it,it) }
                PhotoEffect.SEPIA -> rgb((393*r+769*g+189*b)/1000,(349*r+686*g+168*b)/1000,(272*r+534*g+131*b)/1000)
                PhotoEffect.PIXEL -> input[((y/block)*block+block/2).coerceAtMost(height-1)*width+((x/block)*block+block/2).coerceAtMost(width-1)]
                PhotoEffect.FISHEYE -> {
                    val nx=(x-cx)/max(cx,1.0);val ny=(y-cy)/max(cy,1.0)
                    val factor=0.58+0.42*(nx*nx+ny*ny)/2
                    val sx=(cx+(x-cx)*factor).roundToInt().coerceIn(0,width-1)
                    val sy=(cy+(y-cy)*factor).roundToInt().coerceIn(0,height-1)
                    input[sy*width+sx]
                }
                PhotoEffect.THERMAL -> {
                    val v=luma(c)
                    rgb((v-64)*4,(v-128)*4,if(v<128)min(v*4,255) else (192-v)*4)
                }
                PhotoEffect.CARTOON -> {
                    val edge=abs(luma(c)-luma(input[y*width+min(x+1,width-1)]))+abs(luma(c)-luma(input[min(y+1,height-1)*width+x]))
                    if(edge>60)rgb(22,22,22) else rgb((r/48)*48+24,(g/48)*48+24,(b/48)*48+24)
                }
                else -> c
            }
        }
    }
}
