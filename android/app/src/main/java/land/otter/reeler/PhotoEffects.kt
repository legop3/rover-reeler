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
    private fun edge(input:IntArray,w:Int,h:Int,x:Int,y:Int):Int {
        val l=luma(input[y*w+x])
        return abs(l-luma(input[y*w+min(x+1,w-1)]))+abs(l-luma(input[min(y+1,h-1)*w+x]))
    }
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
                    val edge=edge(input,width,height,x,y)
                    if(edge>60)rgb(22,22,22) else rgb((r/48)*48+24,(g/48)*48+24,(b/48)*48+24)
                }
                PhotoEffect.NEGATIVE -> rgb(255-r,255-g,255-b)
                PhotoEffect.POP_ART -> {
                    val l=luma(c)
                    when {
                        l<64 -> rgb(37,16,91)
                        l<128 -> rgb(233,44,117)
                        l<192 -> rgb(26,215,220)
                        else -> rgb(255,240,102)
                    }
                }
                PhotoEffect.SKETCH -> {
                    val v=(255-edge(input,width,height,x,y)*3-(255-luma(c))/5).coerceIn(0,255)
                    rgb(v,v,v)
                }
                PhotoEffect.NEON -> {
                    val e=edge(input,width,height,x,y).coerceAtMost(100)
                    rgb(e*r/40,e*g/40,e*b/40)
                }
                PhotoEffect.NIGHT_VISION -> {
                    val l=luma(c)
                    rgb(l/6,l*5/4,l/3)
                }
                PhotoEffect.COOL -> rgb(r*3/4,g*9/10+12,b*6/5+30)
                PhotoEffect.WARM -> rgb(r*11/10+22,g*21/20+8,b*3/4)
                PhotoEffect.MIRROR -> input[y*width+min(x,width-1-x)]
                PhotoEffect.VIGNETTE -> {
                    val nx=(x-cx)/max(cx,1.0);val ny=(y-cy)/max(cy,1.0)
                    val factor=(1.0-0.40*(nx*nx+ny*ny)).coerceAtLeast(0.2)
                    rgb((r*factor).toInt(),(g*factor).toInt(),(b*factor).toInt())
                }
                PhotoEffect.DUOTONE -> {
                    val l=luma(c)
                    rgb(22+l*233/255,12+l*160/255,65+l*100/255)
                }
                else -> c
            }
        }
    }
}
