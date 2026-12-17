import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ScreenPacketReader,screenMuxer } from '../src/screen-packets.js';
function packet(bytes,pts=0,flags=0n){
  const header=Buffer.alloc(12);
  header.writeBigUInt64BE(BigInt(pts)|flags);
  header.writeUInt32BE(bytes.length,8);
  return Buffer.concat([header,Buffer.from(bytes)]);
}
test('packet framing works for every split point and preserves PTS and flags',()=>{
  const data=Buffer.concat([packet([1,2],0,1n<<63n),packet([3,4,5],50000,1n<<62n),packet([6],83333)]);
  for(let split=1;split<data.length;split++){
    const got=[],parser=new ScreenPacketReader(p=>got.push({...p,bytes:[...p.bytes]}));
    parser.push(data.subarray(0,split));parser.push(data.subarray(split));
    assert.deepEqual(got,[{bytes:[1,2],config:true,key:false,pts:0},{bytes:[3,4,5],config:false,key:true,pts:50000},{bytes:[6],config:false,key:false,pts:83333}]);
  }
});
test('complete frame delivery includes codec configuration and source timing',()=>{
  const got=[],parser=screenMuxer(p=>got.push({...p,video:[...p.video]}));
  parser.push(Buffer.concat([packet([1,2],0,1n<<63n),packet([3],1000,1n<<62n),packet([4],41000),packet([5],10000000)]));
  assert.deepEqual(got,[
    {video:[1,2,3],duration:33,isLastVideoFrameComplete:true},
    {video:[4],duration:40,isLastVideoFrameComplete:true},
    {video:[5],duration:100,isLastVideoFrameComplete:true}
  ]);
});
test('malformed frame size is bounded before allocation',()=>{
  const header=Buffer.alloc(12);header.writeUInt32BE(0xffffffff,8);
  assert.throws(()=>new ScreenPacketReader(()=>{}).push(header),/Invalid screen packet/);
});
