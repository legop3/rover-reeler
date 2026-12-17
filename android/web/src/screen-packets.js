// scrcpy v3.3.4 media socket: 64-bit flags/PTS (microseconds), 32-bit
// packet length, then exactly one MediaCodec output buffer. HTTP chunk
// boundaries are unrelated. Bound memory even if the stream is corrupt.
export class ScreenPacketReader {
  constructor(consume){this.consume=consume;this.header=new Uint8Array(12);this.used=0;this.body=null;this.offset=0;}
  push(chunk){
    let i=0;
    while(i<chunk.length){
      if(!this.body){
        const n=Math.min(12-this.used,chunk.length-i);
        this.header.set(chunk.subarray(i,i+n),this.used);this.used+=n;i+=n;
        if(this.used!==12)continue;
        const view=new DataView(this.header.buffer),high=view.getUint32(0);
        this.config=!!(high&0x80000000);this.key=!!(high&0x40000000);
        this.pts=(high&0x3fffffff)*4294967296+view.getUint32(4);
        const size=view.getUint32(8);
        if(size<1||size>4*1024*1024||!Number.isSafeInteger(this.pts))throw Error('Invalid screen packet');
        this.body=new Uint8Array(size);this.offset=0;
      }
      const n=Math.min(this.body.length-this.offset,chunk.length-i);
      this.body.set(chunk.subarray(i,i+n),this.offset);this.offset+=n;i+=n;
      if(this.offset===this.body.length){
        const packet={bytes:this.body,config:this.config,key:this.key,pts:this.pts};
        this.body=null;this.used=0;this.offset=0;
        this.consume(packet);
      }
    }
  }
}
function concat(a,b){
  const out=new Uint8Array(a.length+b.length);out.set(a);out.set(b,a.length);return out;
}
/** Feed complete access units so the muxer need not wait for the next NAL.
 * Preserve actual frame spacing, but compress long idle gaps for live use. */
export function screenMuxer(feed){
  let config=new Uint8Array(0),previous=null;
  return new ScreenPacketReader(packet=>{
    if(packet.config){
      if(config.length+packet.bytes.length>65536)throw Error('Invalid screen codec configuration');
      config=concat(config,packet.bytes);return;
    }
    const duration=previous==null?33:Math.max(1,Math.min(100,Math.round((packet.pts-previous)/1000)));
    previous=packet.pts;
    const data=config.length?concat(config,packet.bytes):packet.bytes;
    config=new Uint8Array(0);
    feed({video:data,duration,isLastVideoFrameComplete:true});
  });
}
