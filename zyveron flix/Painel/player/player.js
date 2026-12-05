/* MAX WebPlayer • reprodução direta. ES5 para os navegadores embarcados. */
(function () {
  'use strict';
  var active, libraries = {};
  function element(tag, parent, label) {
    var el = document.createElement(tag);
    if (label) el.textContent = label;
    parent.appendChild(el);
    return el;
  }
  function time(value) {
    var s = Math.floor(isFinite(value) ? Math.max(0, value) : 0);
    function pad(n) { return n < 10 ? '0' + n : String(n); }
    return (s >= 3600 ? Math.floor(s / 3600) + ':' : '') + pad(Math.floor(s / 60) % 60) + ':' + pad(s % 60);
  }
  function library(key, file, ready) {
    if (window[key]) { ready(window[key]); return; }
    if (libraries[key]) { libraries[key].push(ready); return; }
    libraries[key] = [ready];
    var script = document.createElement('script');
    function done() {
      var listeners = libraries[key] || [];
      delete libraries[key];
      script.onload = script.onerror = null;
      listeners.forEach(function (fn) { fn(window[key]); });
    }
    script.onload = script.onerror = done;
    script.src = 'player/vendor/' + file;
    document.head.appendChild(script);
  }
  function open(opts) {
    if (active) active.close();
    var previousFocus = document.activeElement;
    var layer = element('section', document.body);
    layer.className = 'max-playback';
    layer.setAttribute('role', 'dialog');
    layer.setAttribute('aria-modal', 'true');
    layer.setAttribute('aria-label', opts.item.title || opts.item.name || 'Player');
    var video = element('video', layer);
    layer.classList.add('awaiting-frame');
    video.setAttribute('playsinline', '');
    var busy = element('img', layer);
    busy.className='mp-loading'; busy.alt=''; busy.hidden=true;
    busy.onerror=function(){busy.hidden=true;};
    busy.src='player/loading.gif';
    var status = element('div', layer);
    status.className = 'mp-status';
    status.setAttribute('role', 'status');
    var bar = element('div', layer);
    bar.className = 'mp-bar';
    var heading=element('div',layer);heading.className='mp-heading';
    if(opts.brand)element('b',heading,opts.brand);
    element('h2',heading,opts.item.title || opts.item.name);
    if(opts.item.year)element('small',heading,String(opts.item.year));
    var pausedMark=element('div',layer);pausedMark.className='mp-paused-mark';pausedMark.hidden=true;
    pausedMark.setAttribute('aria-hidden','true');
    element('strong', bar, opts.item.title || opts.item.name || 'Player');
    var kindLabel={live:'Canal ao vivo',movie:'Filme',episode:'Episódio'};
    var type=element('div',bar,kindLabel[opts.item.kind] || '');type.className='mp-kind';
    bar.insertBefore(type,bar.firstChild);
    var clock = element('span', bar);
    var progress = element('progress', bar);
    progress.max = 100;
    progress.value = 0;
    progress.setAttribute('aria-label', 'Progresso');
    var buttons = element('div', bar);
    buttons.className='mp-buttons';
    var live = opts.item.kind === 'live';
    progress.hidden = live;
    var failureMessage='', hls, ts, timeout, retryTimer, hideTimer, watchdog, countdown, nextLeft, disposed = false;
    var generation = 0, attempts = 0, index = 0, resume = Number(opts.startAt) || 0;
    var failed = false, retrying = false, completed = false, lastSaved = -1, lastTime = -1, stalls = 0;
    var source = opts.source || {};
    var seen = Object.create(null), startedFrame = false, stableFrom = 0;
    var sources = [source].concat(source.alternatives || []).filter(function (s) {
      var url = s && (s.url || s);
      if (typeof url !== 'string' || seen[url]) return false;
      seen[url] = true; return true;
    });
    // webOS may stop after the first shortened HTTP range. Prefer continuous delivery
    // there and preserve the ordinary bounded route as an independent retry.
    if(!live && /web0s|webos|netcast/i.test(navigator.userAgent)){
      for(var k=1;k<sources.length;k++){
        if(/[?&]via=relay(?:&|$)/.test(sources[k].url||'')){
          sources.unshift(sources.splice(k,1)[0]);break;
        }
      }
    }
    var reportSeq=0, attemptNumber=0, attemptStart=0, firstPosition=-1, progressReported=false;
    function report(event,why){
      if(!source.report || !opts.onDiagnostic)return;
      var error=video.error?video.error.code:0;
      try{opts.onDiagnostic({seq:++reportSeq,event:event,attempt:attemptNumber,format:(sources[index]||{}).quality||'outro',
        ms:Date.now()-attemptStart,pos:Math.floor(video.currentTime||0),width:video.videoWidth,height:video.videoHeight,
        duration:isFinite(video.duration)?Math.floor(video.duration):0,media:error,network:video.networkState,ready:video.readyState,why:why||['none','aborted','network','decode','unsupported'][error]||'none'});}catch(ignore){}
    }
    var movieError=0, timedOut=false;
    function explainMovie(){
      var token=generation, first=sources[0]||{}, link=document.createElement('a');
      link.href=first.url||'';
      if(movieError===3)say('A TV não conseguiu decodificar este vídeo (M3). Tente outra versão do filme.');
      else if(timedOut)say('O vídeo demorou demais para carregar. Tente novamente (M1).');
      else if(movieError===2)say('A transferência do vídeo foi interrompida. Tente novamente (M2).');
      else say('Nenhuma versão do vídeo abriu neste aparelho (M4). Tente novamente.');
      if(link.protocol!==location.protocol || link.host!==location.host || !/\/api\/relay\.php$/.test(link.pathname))return;
      var req=new XMLHttpRequest();
      req.open('GET',link.href+'&diagnostic=1',true);req.timeout=4500;
      req.onload=function(){
        if(token!==generation || !failed || disposed)return;
        if(req.status===410){say('O acesso ao vídeo expirou. Volte aos detalhes e abra de novo (410).');return;}
        var result;try{result=JSON.parse(req.responseText).result;}catch(ignore){return;}
        var m=/^(origem|entrega)-(\d+)-(\d+)$/.exec(result||'');
        if(!m)return;
        var code=Number(m[2]), reason=Number(m[3]);
        var msg=code===404?'O provedor não encontrou o arquivo do filme.':
          code===401||code===403?'O provedor recusou o acesso ao vídeo.':
          code===429?'O provedor pediu para aguardar antes de tentar novamente.':
          code===416?'O servidor recusou a posição do vídeo. Tente assistir do início.':
          reason===28?'O servidor do vídeo demorou para responder.':
          reason===60?'Não foi possível validar o certificado do servidor de vídeo.':
          'Falha ao receber o vídeo do provedor.';
        say(msg+' ('+m[1]+' '+(code?'HTTP '+code:'conexão '+reason)+')');
      };
      req.send();
    }
    var stopMp4=null;
    if(!live && window.MediaSource && /web0s|webos|netcast/i.test(navigator.userAgent)){
      var mp4=sources.filter(function(s){return s.quality==='MP4' && /\/api\/relay\.php\?t=/.test(s.url);})[0];
      // A native webOS player may finish after the first HTTP range of a feature film.
      // MSE reads the full MP4 timeline and requests each subsequent range.
      if(mp4)sources.splice(opts.item.kind==='movie'?0:1,0,{url:mp4.url+'&via=relay&mode=mse',engine:'mp4-mse',quality:'MSE'});
    }
    var nextProgressAt=30;
    var backups = [], backupIndex = 0, stationName;
    var api = { close: close };
    active = api;

    function button(label, action) {
      var b = element('button', buttons, label);
      b.type = 'button';
      b.onclick = action;
      return b;
    }
    var back = button('Voltar', function () { close(); });
    var toggle = button('Reproduzir', function () {
      if (failed) { movieError=0; timedOut=false; index = 0; attempts = 0; connect(); }
      else if (video.paused) play();
      else video.pause();
    });
    var rewind = button('−10 s', function () { seek(-10); });
    var forward = button('+30 s', function () { seek(30); });
    rewind.hidden = forward.hidden = live;
    var audio = button('Áudio', function () { cycle('audio'); });
    var subtitles = button('Legendas', function () { cycle('text'); });
    var quality = button('Qualidade', function () {
      if (hls && hls.levels.length > 1) {
        var level = hls.currentLevel < 0 || hls.autoLevelEnabled ? 0 : hls.currentLevel + 1;
        hls.currentLevel = level >= hls.levels.length ? -1 : level;
        tracks();
      }
    });
    var screen = button('Tela cheia', function () {
      var fullscreen = layer.requestFullscreen || layer.webkitRequestFullscreen;
      try {
        if (document.fullscreenElement === layer || document.webkitFullscreenElement === layer) {
          (document.exitFullscreen || document.webkitExitFullscreen).call(document);
        } else if (fullscreen) {
          var result = fullscreen.call(layer);
          if (result && result.catch) result.catch(function () {});
        }
      } catch (ignore) {}
    });
    screen.hidden = !(layer.requestFullscreen || layer.webkitRequestFullscreen);
    back.className='mp-back';toggle.className='mp-toggle';rewind.className='mp-rewind';forward.className='mp-forward';
    audio.className='mp-audio';quality.className='mp-quality';screen.className='mp-screen';subtitles.className='mp-subs';
    if(live){
      layer.classList.add('mp-live');
      var liveData=opts.liveOptions||{items:[],programs:[]};
      video.muted=!!liveData.muted;
      var station=element('div',bar);station.className='mp-station';
      bar.insertBefore(station,bar.firstChild);
      if(opts.item.image){var badge=element('img',station);badge.src=opts.item.image;badge.alt='';badge.onerror=function(){badge.hidden=true;};}
      var info=element('div',station);stationName=element('strong',info,opts.item.name);
      var lineup=element('div',info);lineup.className='mp-lineup';
      function showSchedule(rows){
        if(disposed)return;
        var now=Date.now()/1000,current,next;
        (rows||[]).forEach(function(r){if(r.start<=now && r.end>now)current=r;else if(r.start>now && (!next||r.start<next.start))next=r;});
        lineup.textContent='';
        element('b',lineup,'AO VIVO');element('span',lineup,current?current.title:'Programação indisponível');
        element('b',lineup,'A SEGUIR');element('span',lineup,next?next.title:'Programação indisponível');
      }
      showSchedule(liveData.programs);if(opts.fetchGuide)opts.fetchGuide(showSchedule);
      var stations=liveData.items||[],pos=stations.map(function(s){return String(s.id);}).indexOf(String(opts.item.id));
      function change(channel){if(channel && opts.onChannel)opts.onChannel(channel);}
      if(pos>0)button('Canal anterior',function(){change(stations[pos-1]);}).className='mp-prev-station';
      if(pos>=0 && pos+1<stations.length)button('Próximo canal',function(){change(stations[pos+1]);}).className='mp-next-station';
      function stationGroup(s){return s.name.toUpperCase().replace(/\b(?:FHD|HD|SD|4K|H265|HEVC)\b/g,'').replace(/[^0-9A-ZÀ-Ú]/g,'');}
      var levels={};
      stations.forEach(function(s){var tier=/\b(FHD|HD|SD|4K)\b/i.exec(s.name);
        if(tier && stationGroup(s)===stationGroup(opts.item))levels[tier[1].toUpperCase()]=s;
      });
      // Keep regional names and alternate feeds distinct. Resolve only on failure.
      backups=stations.filter(function(s){
        return stationGroup(opts.item) && stationGroup(s)===stationGroup(opts.item) && String(s.id)!==String(opts.item.id);
      }).slice(0,4);
      if(Object.keys(levels).length>1)Object.keys(levels).forEach(function(tier){
        var b=button(tier,function(){change(levels[tier]);});b.disabled=String(levels[tier].id)===String(opts.item.id);
      });
      if(opts.favorite){opts.favorite.classList.add('mp-favorite');buttons.appendChild(opts.favorite);}
      var mute=button(video.muted?'Ativar som':'Silenciar',function(){video.muted=!video.muted;liveData.muted=video.muted;mute.textContent=video.muted?'Ativar som':'Silenciar';mute.setAttribute('aria-pressed',String(video.muted));reveal();});mute.className='mp-mute';
      mute.setAttribute('aria-pressed',String(video.muted));
    }
    function reveal() {
      bar.className = 'mp-bar';
      heading.hidden=false;
      if(live)Array.prototype.forEach.call(buttons.children,function(b){b.title=b.textContent;});
      pausedMark.hidden=!(video.paused && video.readyState>=2 && !failed && !status.textContent && !completed);
      clearTimeout(hideTimer);
      if (!video.paused && !status.textContent) {
        hideTimer = setTimeout(function () { bar.className = 'mp-bar mp-folded'; heading.hidden=true; }, 4200);
      }
    }
    function say(msg) {
      var loadingMedia=/^(Abrindo|Carregando|Reconectando)/.test(msg);
      layer.classList.toggle('mp-buffering',loadingMedia);
      if(failed && source.report && msg)msg+=' · Código '+source.report;
      status.textContent=live && loadingMedia?'Carregando canal…':msg;
      busy.hidden=!(/^(Abrindo|Carregando|Reconectando)/.test(msg)) || busy.complete && !busy.naturalWidth;
      reveal();
    }
    function seek(delta) {
      if (!live && isFinite(video.duration)) {
        video.currentTime = Math.min(Math.max(0, video.currentTime + delta), Math.max(0, video.duration - 0.25));
      }
      reveal();
    }
    function play() {
      var token = generation;
      var p = video.play();
      if (p && p.catch) p.catch(function (e) {
        if (disposed || token !== generation) return;
        if (e.name === 'NotSupportedError') {
          if(!live && index===0 && video.error)movieError=video.error.code;
          fail();return;
        }
        if (e.name !== 'NotAllowedError') return;
        clearTimeout(timeout);
        video.onprogress=null;say('Pressione Reproduzir para iniciar.');
        toggle.focus();
      });
    }
    function list(type) {
      if (hls) return type === 'audio' ? hls.audioTracks : hls.subtitleTracks;
      return (type === 'audio' ? video.audioTracks : video.textTracks) || [];
    }
    function selected(type) {
      if (hls) return type === 'audio' ? hls.audioTrack : hls.subtitleTrack;
      var items = list(type);
      for (var i = 0; i < items.length; i++) {
        if (type === 'audio' ? items[i].enabled : items[i].mode === 'showing') return i;
      }
      return -1;
    }
    function trackName(track, fallback) {
      return track && (track.label || track.name || track.language || track.lang) || fallback;
    }
    function tracks() {
      audio.hidden = !list('audio').length;
      subtitles.hidden = !list('text').length;
      quality.hidden = !hls || !hls.levels || hls.levels.length < 2;
      audio.textContent = 'Áudio · ' + trackName(list('audio')[selected('audio')], 'Padrão');
      subtitles.textContent = 'Legendas · ' + trackName(list('text')[selected('text')], 'Desligadas');
      if (!quality.hidden) {
        var level = hls.levels[hls.currentLevel];
        quality.textContent = 'Qualidade · ' + (hls.autoLevelEnabled || !level ? 'Auto' : (level.height || '?') + 'p');
      }
    }
    function cycle(type) {
      var items = list(type), next = selected(type) + 1;
      if (next >= items.length) next = type === 'audio' ? 0 : -1;
      if (hls) { if (type === 'audio') hls.audioTrack = next; else hls.subtitleTrack = next; }
      else for (var i = 0; i < items.length; i++) {
        if (type === 'audio') items[i].enabled = i === next;
        else items[i].mode = i === next ? 'showing' : 'disabled';
      }
      tracks();
    }
    function save(end) {
      if (opts.onProgress && video.readyState >= 1 && !live && isFinite(video.duration)) {
        opts.onProgress(video.currentTime, video.duration, end);
      }
    }
    function detach() {
      if(stopMp4){stopMp4();stopMp4=null;}
      clearTimeout(timeout);
      clearTimeout(retryTimer);
      video.onerror = video.onprogress = null;
      if (hls) { hls.destroy(); hls = null; }
      if (ts) { ts.destroy(); ts = null; }
      video.pause();
      video.removeAttribute('src');
      video.load();
    }
    function fail(why) {
      if (retrying || failed || disposed || completed) return;
      report(why==='timeout'?'timeout':why==='stall'?'stalled':'error',typeof why==='string'?why:'');
      clearTimeout(timeout);
      if (!live && video.currentTime > 0) resume = video.currentTime;
      // Exhaust distinct routes before one last reconnect to the preferred source.
      if (!attempts && index+1>=sources.length && backupIndex<backups.length && opts.resolveChannel) {
        var other=backups[backupIndex++], request=++generation;
        retrying=true; detach(); say('Tentando outra qualidade…');
        function receive(result) {
          if (disposed || generation!==request || !retrying) return;
          clearTimeout(timeout); retrying=false;
          if (result) [result].concat(result.alternatives||[]).forEach(function(s){
            if (s && s.url && !seen[s.url]) {
              seen[s.url]=true;
              sources.push({url:s.url,engine:s.engine,station:other.name});
            }
          });
          fail();
        }
        timeout=setTimeout(function(){receive(null);},10000);
        opts.resolveChannel(other,receive);
        return;
      }
      if (!attempts && sources.length) {
        if (index + 1 < sources.length) index++;
        else { index = 0; attempts++; }
        retrying = true;
        generation++;
        detach();
        say('Tentando outra opção…');
        retryTimer = setTimeout(connect, attempts ? 750 : 100);
      } else {
        failed = true;
        generation++;
        detach();
        say(failureMessage || (live ? 'Não foi possível abrir a transmissão deste canal. Tente novamente ou escolha outro canal.' : 'O vídeo não abriu. Verifique a conexão e o formato da transmissão.'));
        report('failed');
        if(!live)explainMovie();
        toggle.className='mp-retry';toggle.textContent = 'Tentar novamente';
        toggle.focus();
      }
    }
    function connect() {
      if (disposed) return;
      startedFrame = false;
      layer.classList.add('awaiting-frame');
      var token = ++generation;
      detach();
      toggle.className='mp-toggle';retrying = failed = false; failureMessage=''; stalls = 0; lastTime = -1;
      attemptNumber++;attemptStart=Date.now();firstPosition=-1;progressReported=false;
      report('open');
      var current = sources[index], url = current && (current.url || current);
      if (typeof url !== 'string' || !/^https:\/\//i.test(url) &&
          !(location.protocol === 'http:' && /^http:\/\/(localhost|127\.0\.0\.1)(:\d+)?\//i.test(url))) {
        failureMessage = 'Este conteúdo precisa de um endereço HTTPS válido no provedor.';
        fail(); return;
      }
      if (stationName) stationName.textContent=current.station || opts.item.name;
      var engine = current.engine || current.format || '';
      var playlist = engine === 'hls' || /\.m3u8(?:[?#]|$)/i.test(url);
      var transport = engine === 'mpegts' || /\.ts(?:[?#]|$)/i.test(url);
      function stillOpen() { return !disposed && token === generation; }
      function nativeVideo() { video.src = url; video.load(); play(); }
      say(index || attempts ? 'Tentando outra opção…' : 'Abrindo transmissão…');
      // Do not discard a movie that is still receiving its index and initial bytes.
      // Bound the extension so a broken stream can still advance to the next source.
      var started=Date.now();
      function expired(){if(stillOpen()){if(index===0)timedOut=true;fail('timeout');}}
      timeout = setTimeout(expired, live ? 15000 : 24000);
      if(!live)video.onprogress=function(){
        if(!stillOpen() || retrying || failed || !layer.classList.contains('awaiting-frame'))return;
        var left=90000-(Date.now()-started);
        if(left>0){clearTimeout(timeout);timeout=setTimeout(expired,Math.min(24000,left));}
      };
      video.onerror = function () {
        if(!stillOpen())return;
        if(!live && index===0 && video.error)movieError=video.error.code;
        fail();
      };
      if(engine==='mp4-mse'){
        library('MP4Box','mp4box.min.js',function(box){
          if(!stillOpen())return;
          if(!box){fail('mse');return;}
          library('MxMp4','mp4-tv.js?v=45',function(start){
            if(!stillOpen())return;
            if(!start){fail('mse');return;}
            try{
              stopMp4=start(video,url,resume,play,function(){if(stillOpen() && video.onprogress)video.onprogress();},
                function(){if(stillOpen())fail('mse');},function(reason){if(stillOpen())report('stage',reason);});
            }catch(e){fail('mse');}
          });
        });
      } else if (playlist && !video.canPlayType('application/vnd.apple.mpegurl')) {
        library('Hls', 'hls.min.js', function (Hls) {
          if (!stillOpen()) return;
          if (!Hls || !Hls.isSupported()) { nativeVideo(); return; }
          hls = new Hls({enableWorker:false, maxBufferLength:20, maxMaxBufferLength:40, backBufferLength:25});
          hls.on(Hls.Events.ERROR, function (event, data) { if (stillOpen() && data.fatal) fail(); });
          hls.on(Hls.Events.MANIFEST_PARSED, function () { if (stillOpen()) { tracks(); play(); } });
          [Hls.Events.LEVEL_SWITCHED,Hls.Events.AUDIO_TRACK_SWITCHED,Hls.Events.SUBTITLE_TRACK_SWITCH].forEach(function (e) { hls.on(e, tracks); });
          hls.loadSource(url); hls.attachMedia(video);
        });
      } else if (transport && !video.canPlayType('video/mp2t')) {
        library('mpegts', 'mpegts.js', function (mpeg) {
          if (!stillOpen()) return;
          if (!mpeg || !mpeg.isSupported()) { nativeVideo(); return; }
          ts = mpeg.createPlayer({type:'mpegts', isLive:live, url:url}, {enableWorker:false, autoCleanupSourceBuffer:true});
          ts.on(mpeg.Events.ERROR, function (type, detail, info) {
            if (!stillOpen()) return;
            if (info && (info.code===404 || info.code===410)) failureMessage='Esta transmissão está indisponível no provedor.';
            else if (type===mpeg.ErrorTypes.NETWORK_ERROR) failureMessage='Falha ao receber a transmissão do servidor.';
            else if (detail===mpeg.ErrorDetails.MEDIA_CODEC_UNSUPPORTED) failureMessage='Este aparelho não suporta o formato deste canal.';
            fail();
          });
          ts.attachMediaElement(video); ts.load(); play();
        });
      } else nativeVideo();
    }
    video.onloadedmetadata = function () {
      if(!disposed && !failed && !retrying)report('metadata');
      if (!live && resume > 0 && isFinite(video.duration)) {
        video.currentTime = Math.min(resume, Math.max(0, video.duration - 1));
      }
      tracks();
    };
    video.onplaying = function () { if (disposed || failed || retrying || video.readyState < 2) return;
      if (!startedFrame) {stableFrom=video.currentTime;firstPosition=video.currentTime;report('playing');}
      startedFrame = true;
      
      layer.classList.remove('awaiting-frame');clearTimeout(timeout); toggle.className='mp-toggle mp-pause'; toggle.textContent = 'Pausar'; say(''); };
    video.onpause = function () { if (!failed) {toggle.className='mp-toggle';toggle.textContent = 'Reproduzir';} reveal(); };
    video.onwaiting = function () { if (!retrying && !failed) say('Carregando…'); };
    video.ontimeupdate = function () {
      var t = video.currentTime;
      if(!progressReported && startedFrame && firstPosition>=0 && t>=firstPosition+3 && video.videoWidth>0){
        progressReported=true;report('progress');
      }
      if (!live && startedFrame && !video.paused && t>=nextProgressAt) {
        nextProgressAt=t+120;
        report('progress');
      }
      clock.textContent = live ? 'AO VIVO' : time(t) + ' / ' + time(video.duration);
      if (isFinite(video.duration) && video.duration > 0) progress.value = 100 * t / video.duration;
      if (Math.abs(t - lastSaved) >= 8) { save(false); lastSaved = t; }
    };
    video.onended = function () {
      if (disposed || retrying || failed || !video.ended) return;
      if (live || !startedFrame) { fail(); return; }
      if (isFinite(video.duration) && video.currentTime+2<video.duration) {
        report('stage','early-end');
        fail('early-end');
        return;
      }
      report('ended');
      completed = true; save(true);
      if (typeof opts.onEnded === 'function' && opts.autoplayNext !== false) {
        nextLeft = 5;
        say('Próximo episódio em 5 s. Voltar para cancelar.');
        countdown = setInterval(function () {
          if (--nextLeft <= 0) { close(); opts.onEnded(); }
          else say('Próximo episódio em ' + nextLeft + ' s. Voltar para cancelar.');
        }, 1000);
      } else close();
    };
    function key(e) {
      var k = e.keyCode || e.which;
      if (active !== api) return;
      var hidden = bar.className.indexOf('mp-folded') >= 0;
      reveal();
      if ([8,27,461,10009,413].indexOf(k) >= 0) close();
      else if (k === 179 || k === 10252 || k === 32) toggle.click();
      else if (k === 415) play();
      else if (k === 19) video.pause();
      else if (k === 412 || k === 417) seek(k === 412 ? -10 : 30);
      else if ([9,37,38,39,40].indexOf(k) >= 0) {
        var list = Array.prototype.filter.call(buttons.children, function (b) { return !b.hidden && !b.disabled; });
        var i = list.indexOf(document.activeElement);
        var step = k === 37 || k === 38 || (k === 9 && e.shiftKey) ? -1 : 1;
        list[(i + step + list.length) % list.length].focus();
      } else if (k === 13) { if (!hidden && buttons.contains(document.activeElement)) document.activeElement.click(); }
      else return;
      e.preventDefault(); e.stopImmediatePropagation();
    }
    function close() {
      if (disposed) return;
      if(!completed && !failed)report('closed');
      disposed = true; generation++; active = null;
      save(completed);
      clearInterval(watchdog); clearInterval(countdown);
      video.onended = video.onpause = video.onplaying = video.onwaiting = video.ontimeupdate = video.onloadedmetadata = null;
      detach(); clearTimeout(hideTimer);
      window.removeEventListener('keydown', key, true);
      window.removeEventListener('pagehide', close);
      if (layer.parentNode) layer.parentNode.removeChild(layer);
      if (opts.onClose) opts.onClose();
      if (previousFocus && document.documentElement.contains(previousFocus)) previousFocus.focus();
      if(live && opts.liveOptions && opts.liveOptions.restore)opts.liveOptions.restore(opts.item);
    }
    window.addEventListener('keydown', key, true);
    window.addEventListener('pagehide', close);
    layer.onmousemove = reveal;
    video.onclick = reveal;
    watchdog = setInterval(function () {
      if (layer.classList.contains('awaiting-frame') || video.paused || completed || failed || retrying || video.seeking) { stalls = 0; return; }
      stalls = Math.abs(video.currentTime - lastTime) < 0.05 ? stalls + 1 : 0;
      // Reset the recovery budget only after sustained playback.
      if ((attempts || index) && video.currentTime > stableFrom + 15) {
        sources.unshift(sources.splice(index, 1)[0]); index = attempts = 0;
      }
      lastTime = video.currentTime;
      if (stalls >= 4) fail('stall');
    }, 4000);
    tracks(); toggle.focus(); connect();
  }
  window.MaxPlayer = {open:open, isOpen:function () { return !!active; }, close:function () { if (active) active.close(); }};
}());
