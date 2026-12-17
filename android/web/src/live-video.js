/** Keep a live display close to the newest decoded segment. Never seek into
 * a gap or retain a long VOD-style queue. The buffered distance is not an
 * end-to-end capture latency measurement. */
export function maintainLiveEdge(video) {
  if(!video.buffered.length || video.seeking)return;
  const index=video.buffered.length-1;
  const end=video.buffered.end(index),lag=end-video.currentTime;
  if(lag>0.45){
    video.currentTime=Math.max(video.buffered.start(index),end-0.10);
    video.playbackRate=1;
  } else video.playbackRate=lag>0.23?1.15:1;
  if(video.paused)video.play().catch(()=>{});
}
