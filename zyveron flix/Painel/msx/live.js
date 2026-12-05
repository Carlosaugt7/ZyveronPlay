/* Player do MSX para aparelhos que precisam de Media Source para MPEG-TS. */
(function () {
    'use strict';
    if (window===window.parent) return;
    var sdk=TVXVideoPlugin, video=document.querySelector('video'), engine, request;
    var disposed=false, started=false, failed=false;
    function error(message) {
        if(disposed || failed)return;
        failed=true;sdk.stopLoading();sdk.error(message);
    }
    function api(body,csrf,next) {
        request=new XMLHttpRequest();request.open('POST','../api/index.php',true);
        request.timeout=65000;request.setRequestHeader('Content-Type','application/json');
        if(csrf)request.setRequestHeader('X-CSRF-Token',csrf);
        request.onload=function(){
            if(disposed)return;
            var data;try{data=JSON.parse(request.responseText);}catch(ignore){}
            if(data && data.ok){next(data.data);return;}
            error(data && data.error || 'Falha ao preparar o canal.');
        };
        request.onerror=request.ontimeout=function(){error('O servidor de canais não respondeu.');};
        request.send(JSON.stringify(body));
    }
    function loadEngine(name,ready){
        var s=document.createElement('script');
        s.onload=function(){if(!disposed)ready();};s.onerror=function(){error('O decodificador não carregou.');};
        s.src='../player/vendor/'+name;document.head.appendChild(s);
    }
    function attach(src){
        if(!src || !/^https:\/\//i.test(src.url)){error('Endereço de mídia indisponível.');return;}
        if(src.engine==='mpegts' && !video.canPlayType('video/mp2t')){
            loadEngine('mpegts.js',function(){
                if(!window.mpegts || !mpegts.isSupported()){error('O aparelho não suporta este canal em MPEG-TS.');return;}
                engine=mpegts.createPlayer({type:'mpegts',isLive:true,url:src.url},{enableWorker:false,autoCleanupSourceBuffer:true});
                engine.on(mpegts.Events.ERROR,function(){error('O servidor interrompeu o canal.');});
                engine.attachMediaElement(video);engine.load();
            });
        }else if(src.engine==='hls' && !video.canPlayType('application/vnd.apple.mpegurl')){
            loadEngine('hls.min.js',function(){
                if(!window.Hls || !Hls.isSupported()){error('O aparelho não suporta HLS.');return;}
                engine=new Hls({enableWorker:false,maxBufferLength:18});
                engine.on(Hls.Events.ERROR,function(evt,d){if(d.fatal)error('Falha ao receber HLS.');});
                engine.loadSource(src.url);engine.attachMedia(video);
            });
        } else {video.src=src.url;video.load();}
    }
    function dispose(){
        if(disposed)return;disposed=true;
        if(request)request.abort();
        video.onerror=video.onwaiting=video.onplaying=video.onpause=video.oncanplay=null;
        if(engine)engine.destroy();
        video.pause();video.removeAttribute('src');video.load();
    }
    function play(){
        var result=video.play();if(result && result.catch)result.catch(function(e){if(e.name!=='AbortError')error('Pressione OK para reabrir o canal.');});
    }
    function ready(){
        var id=location.hash.slice(1);
        if(!/^[0-9]+$/.test(id)){error('Canal inválido.');return;}
        video.oncanplay=function(){if(!started && !failed){started=true;sdk.applyVolume();sdk.stopLoading();sdk.startPlayback(true);}};
        video.onwaiting=function(){if(!failed)sdk.startLoading();};
        video.onplaying=function(){sdk.stopLoading();sdk.setState(TVXVideoState.PLAYING);};
        video.onpause=function(){if(started && !disposed)sdk.setState(TVXVideoState.PAUSED);};
        video.onerror=function(){error('O aparelho não conseguiu abrir o canal.');};
        sdk.startLoading();
        api({action:'boot'},'',function(b){
            if(!b.authenticated){error('Entre novamente no Media Station X.');return;}
            api({action:'playback',kind:'live',id:id,extension:'ts'},b.csrf,attach);
        });
    }
    TVXPluginTools.onReady(function(){
        sdk.setupPlayer({ready:ready,dispose:dispose,play:play,pause:function(){video.pause();},stop:function(){video.pause();},
            getDuration:function(){return 0;},getPosition:function(){return video.currentTime||0;},getSpeed:function(){return 1;},
            setVolume:function(v){video.volume=Math.max(0,Math.min(1,v/100));},getVolume:function(){return video.volume*100;},
            setMuted:function(v){video.muted=!!v;},isMuted:function(){return video.muted;},
            getUpdateData:function(){return {duration:0,position:video.currentTime||0,speed:1};}});
        sdk.init();
    });
    window.addEventListener('pagehide',dispose);
}());
