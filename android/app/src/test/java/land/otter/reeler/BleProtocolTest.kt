package land.otter.reeler

import org.junit.Assert.*
import org.junit.Test

class BleProtocolTest {
    private val id="ble-010203040506"
    private fun packet(kind:Int,seq:Int,boot:Long=0x12345678)=BleProtocol.Packet(kind,id,boot,seq)
    @Test fun firmwareWireVectorMatches(){
        val p=packet(0x12,0xabcd)
        val bytes=byteArrayOf(0x12,1,2,3,4,5,6,0x78,0x56,0x34,0x12,0xcd.toByte(),0xab.toByte())
        assertArrayEquals(bytes,BleProtocol.encode(p))
        assertEquals(p,BleProtocol.decode(bytes))
        assertNull(BleProtocol.decode(bytes.copyOf(12)))
        assertNull(BleProtocol.decode(bytes.copyOf().apply { this[0]=0x30 }))
        assertEquals(2,BleProtocol.decode(bytes)?.button)
        val status=packet(0x29,0xabcd)
        assertEquals(status,BleProtocol.decode(BleProtocol.encode(status)))
    }
    @Test fun sequenceSuppressesRepeatsAndAcceptsNewBootWithoutReconnect(){
        val d=BleSequence()
        assertTrue(d.observe(packet(0x11,65535)).press)
        repeat(5){assertFalse(d.observe(packet(0x11,65535)).press)}
        assertTrue(d.observe(packet(0x12,0)).press)
        assertFalse(d.observe(packet(0x11,65535)).press)
        assertFalse(d.observe(packet(0x10,2)).press)
        assertFalse(d.observe(packet(0x13,2)).press)
        assertTrue(d.observe(packet(0x13,3)).press)
        assertTrue(d.observe(packet(0x11,1,42)).press)
        assertFalse(d.observe(packet(0x12,4)).current)
        assertTrue(d.observe(packet(0x12,2,42)).press)
    }
    @Test fun diagnosticsDoNotConsumeButtonSequences(){
        val d=BleSequence()
        assertFalse(d.observe(packet(BleProtocol.BUILD,100)).press)
        assertTrue(d.observe(packet(0x11,1)).press)
        assertFalse(d.observe(packet(BleProtocol.UPTIME,500)).press)
        assertTrue(d.observe(packet(0x12,2)).press)
        assertFalse(d.observe(packet(0x29,3)).current)
    }
    @Test fun nativeMappingsPersistWithoutChangingHidBindings(){
        val original=Binding("0123456789abcdef","Keyboard",InputCode(1,30,1))
        val native=Binding(id,"Reeler Controller",InputCode(4,2,1))
        val config=Config(bindings=mapOf(Control.NEXT to original,Control.LIKE to native))
        assertEquals(config.bindings,Config.parse(config.json()).bindings)
        try{Binding(id,"Invalid",InputCode(1,2,1));fail("Invalid transport mapping")}catch(_:IllegalArgumentException){}
    }
}
