package land.otter.reeler

import kotlin.math.*

/** Compare normalized aspect ratios, not display orientation. A camera stream
 * of a different ratio is normally center-cropped by the camera HAL. */
internal object PhotoCameraGeometry {
    data class Frame(val width:Int,val height:Int) {
        val pixels get()=width.toLong()*height
        val ratio get()=max(width,height).toDouble()/min(width,height)
    }
    fun choose(sizes:List<Frame>,sensor:Frame?):Frame {
        val valid=sizes.filter { it.width>0&&it.height>0&&it.pixels<=1920L*1080 }
        require(valid.isNotEmpty()) { "No supported camera size within processing limits" }
        val preferred=valid.filter { it.pixels<=1280L*720&&max(it.width,it.height)<=1280 }
        if(sensor==null||sensor.width<=0||sensor.height<=0)
            return preferred.maxByOrNull { it.pixels } ?: valid.minByOrNull { it.pixels }!!
        fun loss(f:Frame)=1.0-min(f.ratio,sensor.ratio)/max(f.ratio,sensor.ratio)
        val best=valid.minOf(::loss)
        // Within one percentage point of the widest possible sensor coverage,
        // use the old processing budget; exceed it only when necessary.
        val wide=valid.filter { loss(it)<=best+0.01 }
        return preferred.filter { it in wide }.maxByOrNull { it.pixels }
            ?: wide.minByOrNull { it.pixels }!!
    }
}
