/* MP4 under Media Source Extensions. Fetch the index before feeding fragmented
   samples to the TV. Keep only a short playback window and one request in flight. */
(function(){
  'use strict';
  window.MxMp4=function(video,url,start,play,progress,fail,stage){
    var ms=new MediaSource(),object=URL.createObjectURL(ms),file=MP4Box.createFile(true);
    var stopped=false,req=null,timer=null,tracks=[],offset=0,total=0,ready=false,done=false;
    var seekTimer=null,target=start||0,pending=null,retries=0,reads=0,epoch=0,previous=-1,repeats=0;
    function stop(){
      if(stopped)return;stopped=true;epoch++;clearTimeout(timer);clearTimeout(seekTimer);
      if(req)req.abort();
      video.removeEventListener('seeking',seek);
      ms.removeEventListener('sourceopen',open);
      tracks.forEach(function(t){t.q=[];t.sb.onupdateend=t.sb.onerror=null;});
      file.stop();file.onSegment=file.onReady=file.onError=null;
      URL.revokeObjectURL(object);
    }
    function bad(reason){if(!stopped){stage(reason);stop();fail();}}
    function schedule(delay){if(stopped)return;clearTimeout(timer);timer=setTimeout(pump,delay||0);}
    function ahead(){
      var t=video.currentTime||target,b=video.buffered;
      for(var i=0;i<b.length;i++)if(b.start(i)<=t+.35 && b.end(i)>t)return b.end(i)-t;
      return 0;
    }
    function seek(){
      if(stopped||!ready||ahead()>0||Math.abs(video.currentTime-target)<.5)return;
      clearTimeout(seekTimer);seekTimer=setTimeout(function(){if(video.seeking)bad("seek");},35000);
      pending=video.currentTime;epoch++;if(req){req.abort();req=null;}
      tracks.forEach(function(t){t.q=[];t.clear=true;});schedule();
    }
    function reposition(time){
      target=Math.max(0,Math.min(time,ms.duration-.1));
      file.stop();
      // Drop incomplete fragments from the old timeline before selecting a keyframe.
      file.fragmentedTracks.forEach(function(t){t.segmentStream=null;});
      tracks.forEach(function(t){t.last=false;});
      var point=file.seek(target,true);
      offset=file.seek(Math.max(0,point.time),true).offset;
      file.fragmentedTracks.forEach(function(t){
        var track=file.getTrackById(t.id);
        if(track)track.lastValidSample=track.nextSample;
      });
      previous=-1;repeats=0;done=false;file.start();
    }
    function pump(){
      if(stopped||ms.readyState==='closed')return;
      try{
        var busy=false;
        tracks.forEach(function(t){
          var sb=t.sb;
          if(sb.updating){busy=true;return;}
          if(t.clear){
            t.clear=false;
            if(sb.buffered.length){sb.remove(0,Math.max(ms.duration,sb.buffered.end(sb.buffered.length-1))+.1);busy=true;return;}
          }
          if(pending!==null)return;
          var cut=video.currentTime-24;
          if(cut>0 && sb.buffered.length && sb.buffered.start(0)<cut-8){sb.remove(0,cut);busy=true;return;}
          if(t.q.length){sb.appendBuffer(t.q.shift());busy=true;}
        });
        if(busy||req)return;
        if(pending!==null){var pos=pending;pending=null;reposition(pos);schedule();return;}
        if(done){if(ms.readyState==='open')ms.endOfStream();return;}
        if(ready && ahead()>24){schedule(800);return;}
        if(total && offset>=total){if(!ready){bad('index');return;}done=true;file.flush();schedule();return;}
        if(!isFinite(offset)||offset<0||(!ready && reads>20)){bad('index');return;}
        read(offset);
      }catch(e){bad('buffer');}
    }
    function read(from){
      var size=ready?1048576:(from===0?65536:4194304),token=epoch,x=req=new XMLHttpRequest();
      x.open('GET',url,true);x.responseType='arraybuffer';x.timeout=22000;
      x.setRequestHeader('Range','bytes='+from+'-'+(from+size-1));
      function retry(){
        if(stopped||token!==epoch||x!==req)return;
        req=null;if(++retries<=1)schedule(350);else bad('range');
      }
      x.onerror=x.ontimeout=retry;
      x.onload=function(){
        if(stopped||token!==epoch||x!==req)return;
        var m=/^bytes (\d+)-(\d+)\/(\d+)$/i.exec(x.getResponseHeader('Content-Range')||'');
        if(x.status!==206||!m||+m[1]!==from||!x.response||x.response.byteLength!==+m[2]-from+1){retry();return;}
        req=null;retries=0;reads++;total=+m[3];progress();
        try{
          var data=x.response;data.fileStart=from;
          var wasReady=ready,next=file.appendBuffer(data);
          if(stopped)return;
          if(!wasReady && ready){reposition(target);}
          else offset=typeof next==='number'?next:from+data.byteLength;
          if(offset===previous){if(++repeats>2){bad('index');return;}}else repeats=0;
          previous=offset;schedule();
        }catch(e){bad('index');}
      };
      x.send();
    }
    file.onError=function(){bad('index');};
    file.onReady=function(info){
      if(stopped||ready)return;
      try{
        var v=info.videoTracks[0],a=info.audioTracks[0];
        if(!v||!info.duration||!info.timescale){bad('index');return;}
        ms.duration=info.duration/info.timescale;
        [v,a].forEach(function(track){
          if(!track)return;
          var mime=(track===v?'video':'audio')+'/mp4; codecs="'+track.codec+'"';
          if(!MediaSource.isTypeSupported(mime))throw Error('codec');
          var t={sb:ms.addSourceBuffer(mime),q:[]};
          tracks.push(t);t.sb.onupdateend=function(){schedule();};t.sb.onerror=function(){bad('buffer');};
          file.setSegmentOptions(track.id,t,{nbSamples:track===v?48:90,rapAlignement:false});
        });
        file.initializeSegmentation().forEach(function(init){init.user.q.push(init.buffer);});
        ready=true;stage('indexed');
      }catch(e){bad('codec');}
    };
    file.onSegment=function(id,t,buf,n,last){
      if(stopped)return;
      t.q.push(buf);file.releaseUsedSamples(id,n);
      if(last)t.last=true;
      if(tracks.every(function(x){return x.last;}))done=true;
      schedule();
    };
    function open(){ms.removeEventListener('sourceopen',open);schedule();}
    ms.addEventListener('sourceopen',open);
    video.addEventListener('seeking',seek);
    video.src=object;video.load();play();
    return stop;
  };
}());
