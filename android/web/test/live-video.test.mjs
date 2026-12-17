import { test } from 'node:test';
import assert from 'node:assert/strict';
import { maintainLiveEdge } from '../src/live-video.js';
function video(currentTime, ranges) {
  return {currentTime,playbackRate:1,seeking:false,paused:false,
    buffered:{length:ranges.length,start:i=>ranges[i][0],end:i=>ranges[i][1]},
    play(){this.paused=false;return Promise.resolve();}};
}
test('a stale live playhead jumps near the newest frame and resumes',()=>{
  const v=video(1,[[0,2],[4,5]]);
  v.paused=true;
  maintainLiveEdge(v);
  assert.equal(v.currentTime,4.9);
  assert.equal(v.playbackRate,1);
  assert.equal(v.paused,false);
});
test('small delays catch up without unnecessary seeks',()=>{
  const v=video(4.7,[[4,5]]);
  maintainLiveEdge(v);
  assert.equal(v.currentTime,4.7);
  assert.equal(v.playbackRate,1.15);
  v.currentTime=4.9;
  maintainLiveEdge(v);
  assert.equal(v.playbackRate,1);
});
test('never seek before a buffered range or while a seek is pending',()=>{
  const v=video(1,[[4.95,5]]);
  maintainLiveEdge(v);
  assert.equal(v.currentTime,4.95);
  v.seeking=true;v.currentTime=1;
  maintainLiveEdge(v);
  assert.equal(v.currentTime,1);
  assert.doesNotThrow(()=>maintainLiveEdge(video(0,[])));
});
