package land.otter.reeler

/** Wire format shared with firmware/main/protocol.h. No Android dependency. */
internal object BleProtocol {
    const val UUID="9f1a4b80-7e13-4d6e-a243-3b7e5c9a2101"
    const val SIZE=13
    const val HEARTBEAT=0x10
    const val BUILD=0x14
    const val UPTIME=0x15
    const val STATUS=0x20
    const val AWAKE=1
    const val MAINTENANCE=2
    const val READY=4
    const val ACK=8
    const val ONLINE_MS=4000L
    const val EVENT_MS=250L
    private const val HEX="0123456789abcdef"
    fun isNative(id:String)=id.matches(Regex("ble-[0-9a-f]{12}"))
    fun validId(id:String)=isNative(id)||id.matches(Regex("[0-9a-f]{16}"))
    data class Packet(val kind:Int,val id:String,val boot:Long,val seq:Int){
        val button:Int? get()=(kind-HEARTBEAT).takeIf { it in 1..3 }
        init {
            require(isNative(id)&&boot in 1..0xffffffffL&&seq in 0..65535)
            require(kind in HEARTBEAT..UPTIME||kind in STATUS..0x2f)
        }
    }
    fun decode(bytes:ByteArray):Packet? {
        if(bytes.size!=SIZE)return null
        val kind=bytes[0].toInt() and 255
        if(kind !in HEARTBEAT..UPTIME&&kind !in STATUS..0x2f)return null
        val id=buildString {
            append("ble-")
            for(i in 1..6){val b=bytes[i].toInt() and 255;append(HEX[b ushr 4]);append(HEX[b and 15])}
        }
        var boot=0L
        for(i in 0..3)boot=boot or ((bytes[7+i].toLong() and 255) shl (8*i))
        if(boot==0L)return null
        return Packet(kind,id,boot,(bytes[11].toInt() and 255) or ((bytes[12].toInt() and 255) shl 8))
    }
    fun encode(p:Packet)=ByteArray(SIZE).apply {
        this[0]=p.kind.toByte()
        for(i in 0..5)this[i+1]=p.id.substring(4+i*2,6+i*2).toInt(16).toByte()
        for(i in 0..3)this[7+i]=(p.boot ushr (8*i)).toByte()
        this[11]=p.seq.toByte();this[12]=(p.seq ushr 8).toByte()
    }
    fun newer(seq:Int,previous:Int)=((seq-previous) and 0xffff) in 1..32767
}

/** A per-controller receive high-water mark. Heartbeats consume missed
 * sequences; repeats never produce an action. Remember retired sessions so
 * a delayed packet from a pre-reset controller cannot resurrect its press. */
internal class BleSequence {
    var boot=0L
        private set
    private var high:Int?=null
    private val retired=ArrayDeque<Long>()
    data class Result(val current:Boolean,val press:Boolean)
    fun observe(p:BleProtocol.Packet):Result {
        if(p.kind !in BleProtocol.HEARTBEAT..BleProtocol.UPTIME)return Result(false,false)
        if(p.boot!=boot){
            if(p.boot in retired)return Result(false,false)
            if(boot!=0L){retired.addLast(boot);if(retired.size>8)retired.removeFirst()}
            boot=p.boot;high=null
        }
        if(p.kind>0x13)return Result(true,false)
        val previous=high
        if(previous!=null&&!BleProtocol.newer(p.seq,previous))return Result(true,false)
        high=p.seq
        return Result(true,p.button!=null)
    }
}
