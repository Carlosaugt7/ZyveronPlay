(function () {
  'use strict';
  var app = document.getElementById('app'), dialogs = document.getElementById('dialog-root');
  var boot = {}, csrf = '', account = '', library, prefs, view, stack = [], area, header, navButtons = {};
  var initialLogo=app.querySelector('.splash img');
  var logo = initialLogo ? initialLogo.src : 'api/launch.php?image=logo', kindNames = {live:'Canais ao vivo', movie:'Filmes', series:'Séries', episode:'Episódios'};
  var kindIcons = {live:'TvMinimalPlay', movie:'Film', series:'Layers', episode:'Play'};
  var memory = {}, returnFocus, noticeTimer, playbackSerial = 0, checking = false, lastCheck = 0;
  var hash = location.hash, msxMatch = /^#msx-device=([a-f0-9]{64})$/i.exec(hash);
  var pairMatch=/^#pair=([a-f0-9]{8})$/i.exec(hash), pairCode=pairMatch?pairMatch[1].toUpperCase():'', pairing=0;
  var msx = !!msxMatch || hash === '#msx', msxDeviceId = msxMatch ? msxMatch[1] : '';
  if ((msx || pairMatch) && history.replaceState) history.replaceState(null, '', location.pathname + location.search);
  function el(tag, cls, value) {
    var n = document.createElement(tag);
    if (cls) n.className = cls;
    if (value !== undefined && value !== null) n.textContent = value;
    return n;
  }
  function add(parent, tag, cls, value) { var n = el(tag, cls, value); parent.appendChild(n); return n; }
  function clear(n) { while (n.firstChild) n.removeChild(n.firstChild); }
  function icon(name) { var n = el('img','icon'); n.alt = ''; n.src = 'assets/icons/' + name + '.svg'; return n; }
  function button(label, run, cls, symbol) {
    var n = el('button',(cls || '') + (symbol ? ' with-icon' : ''));
    n.type = 'button'; if (symbol) n.appendChild(icon(symbol)); add(n,'span','',label); n.onclick = run; return n;
  }
  function message(s) {
    var box = document.getElementById('notice'); clearTimeout(noticeTimer); box.textContent = s;
    noticeTimer = setTimeout(function () { box.textContent = ''; }, 6500);
  }
  function safeURL(value) {
    if (!value || typeof value !== 'string') return '';
    var a = el('a'); a.href = value;
    if (a.username || a.password || (a.protocol !== 'https:' && !(a.protocol === 'http:' && a.host === location.host && location.protocol === 'http:'))) return '';
    return a.href;
  }
  function picture(src, cls, alt) {
    var n = el('img',cls); n.alt = alt || ''; n.setAttribute('loading','lazy');
    n.referrerPolicy = 'no-referrer'; var u = safeURL(src); if (u) n.src = u;
    return n;
  }
  function brandedLogo(parent) {
    var n = picture(boot.branding && boot.branding.logo || logo,'logo',boot.branding && boot.branding.appName || document.title);
    n.onerror = function () { n.hidden=true; }; n.onload=function(){n.hidden=false;}; n.setAttribute('data-brand-logo',''); parent.appendChild(n);
  }
  function wallpaper(parent, url) {
    var n = picture(url,'wallpaper',''); n.setAttribute('aria-hidden','true');
    if (!safeURL(url)) n.hidden = true;
    parent.insertBefore(n,parent.firstChild);
  }
  function applyBrand() {
    var b = boot.branding || {}; document.title = b.appName || 'Zyveron Flix';
    document.documentElement.style.setProperty('--accent', /^#[\da-f]{6}$/i.test(b.accent) ? b.accent : '#d51822');
    Array.prototype.forEach.call(app.querySelectorAll('[data-brand-logo]'),function (n) {
      var url = safeURL(b.logo || logo); if (n.src !== url) { n.hidden=false; n.src = url; }
      n.alt = b.appName || 'Zyveron Flix';
    });
    var bg = app.querySelector('.wallpaper');
    if (bg) {
      var path = safeURL(boot.authenticated ? b.homeBackground : b.loginBackground);
      if (path && bg.src !== path) bg.src = path;
      if (!path) bg.removeAttribute('src'); bg.style.display = path ? 'block' : 'none'; bg.hidden = !path;
    }
  }
  function api(action, params, url, retried) {
    var owner=account;
    return new Promise(function (resolve, reject) {
      var req = new XMLHttpRequest(), input = {}, name;
      for (name in params || {}) if (Object.prototype.hasOwnProperty.call(params,name)) input[name] = params[name];
      input.action = action;
      req.open('POST',url||'api/index.php',true); req.timeout = params && params.prepare ? 120000 : (action==='playback' ? 65000 : 35000);
      req.setRequestHeader('Content-Type','application/json');
      if (csrf) req.setRequestHeader('X-CSRF-Token',csrf);
      if (boot.authenticated && boot.revision) req.setRequestHeader('X-MX-Revision',boot.revision);
      req.onload = function () {
        var j; try { j = JSON.parse(req.responseText); } catch (ignore) {}
        if (!j || !j.ok || req.status >= 400) {
          if (j && j.reason==='reload' && owner===account) { location.reload(); reject(new Error('Atualizando o acesso…')); return; }
          var error = new Error(j && j.error || 'O painel não respondeu corretamente.'); error.status = req.status;
          // Only repeat reads and ticket creation on SQLite busy. Never repeat account changes.
          if(!url && !retried && owner===account && req.status===503 && j && j.reason==='storage_5' &&
             /^(categories|catalog|details|epg|playback)$/.test(action)){
            setTimeout(function(){if(account===owner)api(action,params,url,true).then(resolve,reject);else reject(error);},1000);
            return;
          }
          if (!url && !retried && owner===account && (req.status===502 || req.status===503) && /^(categories|catalog|details|epg)$/.test(action) && !(action==='catalog' && !params.categoryId)) {
            setTimeout(function(){if(account===owner)api(action,params,url,true).then(resolve,reject);else reject(error);},400);
            return;
          }
          if (!url && !retried && j && j.reason==='csrf' && action!=='boot') {
            api('boot',{msxDeviceId:msxDeviceId}).then(function(d){
              if(account!==owner)throw error;
              if(d.authenticated && owner==='max-msx-v1:'+d.accountKey || !d.authenticated && !owner && action==='login'){
                accept(d);return api(action,params,url,true);
              }
              if(!d.authenticated){accept(d);expired('Entre novamente para continuar.');}
              throw error;
            }).then(resolve,reject);return;
          }
          if (owner===account && boot.authenticated && !url && action!=='login' && (req.status===401 || (req.status===403 && (action==='check'||action==='playback')))) expired(error.message);
          reject(error); return;
        }
        resolve(j.data);
      };
      req.ontimeout = req.onerror = function () { reject(new Error('Falha de conexão com o painel. Verifique a rede e tente novamente.')); };
      req.send(JSON.stringify(input));
    });
  }
  function stored(key) {
    try { return JSON.parse(localStorage.getItem(key)) || memory[key]; } catch (ignore) { return memory[key]; }
  }
  function persist(key, value) {
    memory[key] = value; try { localStorage.setItem(key,JSON.stringify(value)); } catch (ignore) {}
  }
  function selectAccount(d) {
    account = d.accountKey ? 'max-msx-v1:' + d.accountKey : '';
    library = account && stored(account + ':library') || {favorites:[],history:[]};
    prefs = account && stored(account + ':prefs') || {autoplay:true};
  }
  function saveLibrary() { if (account) persist(account + ':library',library); }
  function accept(d) {
    boot = d; if (d.csrf) csrf = d.csrf; applyBrand();
    if (d.authenticated && account !== 'max-msx-v1:' + d.accountKey) selectAccount(d);
  }
  function firstFocus(root, preferred) {
    var n = preferred && document.documentElement.contains(preferred) ? preferred : root.querySelector('button:not(:disabled),input:not(:disabled),select:not(:disabled),a[href]');
    if (n) n.focus();
  }
  function modal(title, renderer) {
    if (!dialogs.firstChild) returnFocus = document.activeElement;
    clear(dialogs); var layer=add(dialogs,'div','overlay'), box=add(layer,'section','dialog');
    box.setAttribute('role','dialog'); box.setAttribute('aria-modal','true');
    var h=add(box,'h2','',title); h.id='dialog-title'; box.setAttribute('aria-labelledby',h.id);
    renderer(box); firstFocus(box); return box;
  }
  function dismiss() {
    if (!dialogs.firstChild) return false;
    var audio=dialogs.querySelector('audio');if(audio)audio.pause();
    if(returnFocus && returnFocus.classList.contains('login-server'))returnFocus.setAttribute('aria-expanded','false');
    pairing++;clear(dialogs); firstFocus(app,returnFocus); returnFocus = null; return true;
  }
  function qrCode(box,url,label) {
    try {
      var qr=qrcodegen.QrCode.encodeText(url,qrcodegen.QrCode.Ecc.MEDIUM), size=qr.size+8;
      var canvas=add(box,'canvas','support-code');canvas.setAttribute('aria-label',label);canvas.setAttribute('role','img');
      canvas.width=canvas.height=size*6;var ctx=canvas.getContext('2d');ctx.fillStyle='white';ctx.fillRect(0,0,canvas.width,canvas.height);ctx.fillStyle='black';
      for(var y=0;y<qr.size;y++)for(var x=0;x<qr.size;x++)if(qr.getModule(x,y))ctx.fillRect((x+4)*6,(y+4)*6,6,6);
      return true;
    }catch(ignore){return false;}
  }
  function support() {
    modal('Atendimento da revenda',function (box) {
      var s = boot.branding && boot.branding.support || {}, url, values=[s.whatsapp,s.site,s.telegram];
      values.some(function (v) {
        var raw=String(v || '').trim(); if (!raw) return false;
        if (/^\+?[\d\s().-]{8,22}$/.test(raw)) raw='https://wa.me/'+raw.replace(/\D/g,'');
        if (/^(wa\.me|t\.me|api\.whatsapp\.com)\//i.test(raw)) raw='https://'+raw;
        url=/^https:\/\//i.test(raw) ? safeURL(raw) : ''; return !!url;
      });
      if (url) {
        if(qrCode(box,url,'QR Code para falar com a revenda'))add(box,'p','muted','Aponte a câmera do celular para falar com a revenda.');
        add(box,'p','small',url);
      } else add(box,'p','muted','Procure a revenda que forneceu o seu acesso. O painel ainda não informou um contato.');
      add(box,'div','actions').appendChild(button('Voltar',dismiss,'','ChevronLeft'));
    });
  }
  function field(box,label,type,autocomplete) {
    var wrap=add(box,'label','field'); add(wrap,'span','',label);
    var n=add(wrap,'input'); n.type=type; if(autocomplete) n.autocomplete=autocomplete; return n;
  }
  function select(box,label,values,current) {
    var wrap=add(box,'label','field'); add(wrap,'span','',label); var n=add(wrap,'select');
    values.forEach(function(v){ var o=add(n,'option','',v.name); o.value=String(v.id); });
    if (current !== undefined && values.some(function(v){return String(v.id)===String(current);})) n.value=String(current);
    return n;
  }
  function reset() {
    if(view && view.node.stopMedia)view.node.stopMedia();
    catalogReads=[];catalogWarm={};
    playbackSerial++; pairing++; if (window.MaxPlayer && MaxPlayer.isOpen()) MaxPlayer.close();
    clear(dialogs); clear(app); stack=[]; view=null; area=null; header=null; navButtons={};
  }
  function zyveronIdentity() {
    var mac = '', dKey = '';
    try { mac = localStorage.getItem('zyveron_flix_mac') || ''; dKey = localStorage.getItem('zyveron_flix_key') || ''; } catch (ignore) {}
    if (!mac) mac = memory.zyveron_flix_mac || '';
    if (!dKey) dKey = memory.zyveron_flix_key || '';
    if (!/^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$/.test(mac)) {
      var hex = '0123456789ABCDEF', parts = ['02'], i;
      for (i = 0; i < 5; i++) parts.push(hex.charAt(Math.floor(Math.random() * 16)) + hex.charAt(Math.floor(Math.random() * 16)));
      mac = parts.join(':');
    } else {
      mac = mac.toUpperCase();
    }
    if (!/^[0-9A-Za-z]{6,12}$/.test(dKey)) {
      dKey = String(Math.floor(100000 + Math.random() * 900000));
    }
    memory.zyveron_flix_mac = mac; memory.zyveron_flix_key = dKey;
    try { localStorage.setItem('zyveron_flix_mac', mac); localStorage.setItem('zyveron_flix_key', dKey); } catch (ignore) {}
    return {mac: mac, key: dKey};
  }
  function saveZyveronIdentity(mac, dKey) {
    mac = String(mac || '').trim().toUpperCase().replace(/-/g, ':');
    dKey = String(dKey || '').trim();
    if (!/^([0-9A-F]{2}:){5}[0-9A-F]{2}$/.test(mac) || !dKey) return false;
    memory.zyveron_flix_mac = mac; memory.zyveron_flix_key = dKey;
    try { localStorage.setItem('zyveron_flix_mac', mac); localStorage.setItem('zyveron_flix_key', dKey); } catch (ignore) {}
    return true;
  }
  function login(reason) {
    reset(); var screen=add(app,'main','login'); wallpaper(screen,(boot.branding || {}).loginBackground);
    brandedLogo(add(screen,'div','brand-side'));
    var id = zyveronIdentity();
    var form=add(screen,'form','login-card'); add(form,'h1','','Ativação do Dispositivo');
    add(form,'p','lead','Envie o MAC e a Chave abaixo para seu revendedor liberar o acesso no Painel Gestor Zyveron.');
    var ids=add(form,'div','zyveron-ids');
    var macBox=add(ids,'div','zyveron-id-box'); add(macBox,'small','','Endereço MAC'); add(macBox,'strong','',id.mac);
    var keyBox=add(ids,'div','zyveron-id-box'); add(keyBox,'small','','Chave (Key)'); add(keyBox,'strong','',id.key);
    var error=add(form,'p','error',reason || ''); error.setAttribute('role','alert');
    var actions=add(form,'div','form-actions'), enter=button('Já ativei / Atualizar',null,'primary','RefreshCw'); enter.type='submit'; actions.appendChild(enter);
    actions.appendChild(button('Ajuda',support,'','CircleHelp'));
    var sub=add(form,'div','zyveron-sub-actions');
    sub.appendChild(button('Restaurar MAC / Chave',function(){
      modal('Restaurar aparelho',function(box){
        add(box,'p','muted','Informe o MAC e a Chave já cadastrados no Painel Gestor Zyveron.');
        var inMac=field(box,'MAC (AA:BB:CC:DD:EE:FF)','text','off'); inMac.value=id.mac; inMac.maxLength=17;
        var inKey=field(box,'Chave (Key)','text','off'); inKey.value=''; inKey.maxLength=16;
        var st=add(box,'p','error'); st.setAttribute('role','status');
        var rowBtns=add(box,'div','actions');
        var saveBtn=button('Conectar',function(){
          if(!saveZyveronIdentity(inMac.value,inKey.value)){st.textContent='MAC ou Chave inválidos.';inMac.focus();return;}
          saveBtn.disabled=true; st.textContent='Verificando no Painel Gestor…';
          var nextId=zyveronIdentity();
          api('zyveron_activate',{mac:nextId.mac,deviceKey:nextId.key,restore:true}).then(function(d){
            accept(d); if(!d.authenticated)throw new Error('Acesso pendente no painel.');
            dismiss(); shell();
          }).catch(function(err){saveBtn.disabled=false;st.textContent=err.message;});
        },'primary','Check');
        rowBtns.appendChild(saveBtn);
        rowBtns.appendChild(button('Cancelar',dismiss));
      });
    },'','Settings'));
    form.onsubmit=function(e) {
      e.preventDefault(); if(enter.disabled) return;
      enter.disabled=true; error.textContent='Consultando Painel Gestor Zyveron…';
      var cur=zyveronIdentity();
      api('zyveron_activate',{mac:cur.mac,deviceKey:cur.key,restore:false})
        .then(function(d){ if(!app.contains(form))return; accept(d); if(!d.authenticated) throw new Error('Aparelho ainda não ativado.'); shell(); })
        .catch(function(err){if(app.contains(form)){error.textContent=err.message;enter.disabled=false;enter.focus();}});
    };
    applyBrand(); firstFocus(screen,enter);
  }
  function expired(reason) { boot.authenticated=false; account=''; library=null; prefs=null; login(reason); }
  function start() {
    api('boot',{msxDeviceId:msxDeviceId}).then(function(d){
      accept(d);
      if(d.authenticated){shell();return;}
      var cur=zyveronIdentity();
      function tryActivate(retried){
        api('zyveron_activate',{mac:cur.mac,deviceKey:cur.key,restore:false}).then(function(act){
          accept(act); if(act.authenticated)shell(); else login(d.message);
        }).catch(function(err){
          if(!retried && (!err || !err.status || err.status>=500)){
            setTimeout(function(){tryActivate(true);},900);
            return;
          }
          var msg=err && err.status===404 ? (d.message||'') : (err && err.message || d.message);
          login(msg);
        });
      }
      tryActivate(false);
    })
    .catch(function(e){reset();var s=add(app,'main','splash');brandedLogo(s);add(s,'p','status',e.message);s.appendChild(button('Tentar novamente',start,'primary','RefreshCw'));firstFocus(s);});
  }
  function verify(force) {
    if(!boot.authenticated || checking || document.hidden || (!force && Date.now()-lastCheck<45000))return;
    checking=true;lastCheck=Date.now();
    api('check',{}).then(function(d){if(!boot.authenticated)return; if(d.authenticated)accept(d);else expired('Sua sessão terminou. Entre novamente.');})
      .catch(function(e){if(boot.authenticated)message(e.message);}).then(function(){checking=false;});
  }
  var routes=[
    ['home','Início','Home'],['live','Tv ao Vivo','TvMinimalPlay'],['sports','Jogos em Destaque','Tv'],['movie','Filmes','Film'],['series','Séries','Layers'],
    ['search','Pesquisar','Search'],['favorites','Favoritos','Heart'],['history','Histórico','History'],['settings','Configurações','Settings'],['youtube','YouTube','Youtube'],['music','Spotify','Music'],['karaoke','Karaokê','Music']
  ];
  function shell() {
    reset(); var outer=add(app,'div','shell'); wallpaper(outer,(boot.branding||{}).homeBackground);
    var main=add(outer,'div','main-area');
    header=add(main,'header','bar topbar');
    brandedLogo(header);
    var nav=add(header,'nav'); nav.setAttribute('aria-label','Navegação principal');
    var tools=add(header,'div','nav-right');
    routes.forEach(function(r,i){
      if((r[0]==='youtube'||r[0]==='music') && !(boot.services||{})[r[0]])return;
      var n=button(r[1],function(){route(r[0]);},'nav-button',r[2]);
      n.title=r[1]; n.setAttribute('aria-label',r[1]);
      (i<5?nav:tools).appendChild(n); navButtons[r[0]]=n;
    });
    area=add(main,'main','content page-scroll'); area.id='main-content'; route('home'); applyBrand();
  }
  function renderView(v, restored) {
    clear(area); view=v; area.appendChild(v.node); area.scrollTop=v.scroll||0;
    var outerShell=header && header.parentNode && header.parentNode.parentNode;
    var isHomeRoot=!stack.length && (v.nav==='home' || v.nav==='karaoke');
    if(outerShell && outerShell.classList)outerShell.classList.toggle('home-clean',isHomeRoot);
    header.classList.toggle('side-rail',!stack.length);
    header.classList.toggle('catalog-mode',!stack.length && /^(live|sports|movie|series)$/.test(v.nav));
    Object.keys(navButtons).forEach(function(key){
      var n=navButtons[key], active=v.nav===key; n.classList.toggle('active',active);
      if(active)n.setAttribute('aria-current','page');else n.removeAttribute('aria-current');
    });
    if(restored) firstFocus(v.node,v.focus || (v.nav==='home'?v.node.querySelector('.zv-card-live,.zv-cat-card'):navButtons[v.nav]));
    else if(isHomeRoot) firstFocus(v.node,v.node.querySelector('.zv-card-live,.zv-cat-card,.zv-btn-watch,.zk-btn'));
    else firstFocus(v.node,navButtons[v.nav]);
  }
  function route(key,category) {
    if(!area)return; if(view && view.node.stopMedia)view.node.stopMedia();playbackSerial++; stack=[];
    var v={nav:key,node:el('section','page page-'+key)};
    renderView(v,false);
    if(key==='youtube'||key==='music')servicesPage(v.node,key);
    else if(key==='karaoke') karaokePage(v.node);
    else if(key==='sports') sportsPage(v.node);
    else if(key==='home') homePage(v.node);
    else if(key==='search') searchPage(v.node,typeof category==='string'?category:'');
    else if(key==='settings') settings(v.node);
    else if(key==='history'||key==='favorites') libraryPage(v.node,key);
    else catalogPage(v.node,key,'',category);
  }
  function push(build) {
    if(!view)return;
    view.focus=document.activeElement;view.scroll=area.scrollTop;stack.push(view);
    if(stack.length>5)stack.shift(); var v={nav:view.nav,node:el('section','page')};
    renderView(v,false); build(v.node); firstFocus(v.node,v.node.querySelector('[data-entry-focus]'));
  }
  function back() {
    var expanded=dialogs.querySelector('.service-player.expanded-player');
    if(expanded){expanded.querySelector('.embed-size').click();return true;}
    if(dismiss())return true;
    if(view && view.node.reduceMusic && view.node.reduceMusic())return true;
    if(stack.length){
      playbackSerial++;var old=stack.pop(),label=old.focus && old.focus.getAttribute('aria-label');
      if(old.nav==='favorites' && !stack.length){
        clear(old.node);libraryPage(old.node,'favorites');
        old.focus=Array.prototype.filter.call(old.node.querySelectorAll('.card'),function(n){return n.getAttribute('aria-label')===label;})[0] || old.node.querySelector('button');
      }
      renderView(old,true);return true;
    }
    if(view && view.nav!=='home'){route('home');return true;}
    modal('Sair do aplicativo?',function(box){
      var actions=add(box,'div','actions');
      actions.appendChild(button('Continuar no app',dismiss,'primary'));
      actions.appendChild(button('Sair do aplicativo',leaveApp,'','LogOut'));
    });
    return true;
  }
  function heading(node,title,sub) {
    var row=add(node,'div','page-title'), wrap=add(row,'div'); add(wrap,'h1','',title);
    if(sub)add(wrap,'p','muted',sub);return row;
  }
  function loading(parent){clear(parent);var status=add(parent,'p','status','Carregando…');status.setAttribute('role','status');}
  function problem(parent,err,retry){clear(parent);add(parent,'p','error',err.message);if(retry)parent.appendChild(button('Tentar novamente',retry,'','RefreshCw'));}
  function stamp(t) { return String(t.id)+':'+t.kind; }
  function saved(t,bucket) { return (library[bucket]||[]).filter(function(i){return stamp(t)===stamp(i);})[0]; }
  function compact(t) {
    function artwork(url){return /^https:\/\/image\.tmdb\.org\/t\/p\/[A-Za-z0-9_/-]+\.(?:jpg|png|webp)$/i.test(url||'')?url:'';}
    return {id:String(t.id),kind:t.kind,name:String(t.name||t.title||''),extension:String(t.extension||''),
      image:artwork(t.image),backdrop:artwork(t.backdrop),
      seriesId:String(t.seriesId||''),seriesName:String(t.seriesName||''),season:Number(t.season||0),number:Number(t.number||0),
      category:String(t.category||'').slice(0,128),year:String(t.year||'').slice(0,12)};
  }
  function updateEntry(bucket,t,position,duration,completed) {
    var entry=compact(t), old=saved(t,bucket);
    entry.position=Number(position || 0);entry.duration=Number(duration || 0);entry.completed=!!completed;entry.updatedAt=Date.now();
    if(bucket==='history' && old && !position && !duration && !completed){entry.position=old.position||0;entry.duration=old.duration||0;entry.completed=!!old.completed;}
    library[bucket]=[entry].concat(library[bucket].filter(function(i){return stamp(t)!==stamp(i);})).slice(0,bucket==='history'?150:500);saveLibrary();
  }
  function starred(t){return !!saved(t,'favorites');}
  function starButton(t) {
    var b=button('',function(){
      if(starred(t)){library.favorites=library.favorites.filter(function(i){return stamp(i)!==stamp(t);});saveLibrary();}
      else updateEntry('favorites',t); sync();
    },'','Heart');
    function sync(){var on=starred(t); b.lastChild.textContent=on?'Remover dos favoritos':'Adicionar aos favoritos';b.title=b.lastChild.textContent;b.setAttribute('aria-pressed',String(on));}
    sync();return b;
  }
  function card(item,progress) {
    var b=button('',function(){if(item.kind==='episode')resumeEpisode(item);else openDetails(item);},'card '+item.kind);
    clear(b); b.setAttribute('aria-label',(item.name||'Sem título')+' · '+(kindNames[item.kind]||''));
    var face=add(b,'div','poster'), fallback=icon(kindIcons[item.kind]||'Film');fallback.className='fallback';face.appendChild(fallback);
    var art=(progress && item.backdrop)||item.image;
    if(safeURL(art)){var img=picture(art,'','');img.onerror=function(){if(img.parentNode)img.parentNode.removeChild(img);};face.appendChild(img);}
    if(progress && item.duration>0){var m=add(b,'div','meter');add(m,'span').style.width=Math.min(100,100*(item.position||0)/item.duration)+'%';}
    var caption=add(b,'div','card-copy');add(caption,'strong','',item.name||'Sem título');
    var text=[item.year,item.category||kindNames[item.kind]].filter(Boolean).join(' · ');if(text)add(caption,'small','',text);
    return b;
  }
  function cards(parent,items,progress){var box=add(parent,'div','cards');items.forEach(function(i){box.appendChild(card(i,progress));});}
  function row(parent,title,items,more,progress){
    if(!items.length)return;var block=add(parent,'section','row'), h=add(block,'div','row-heading');add(h,'h2','',title);
    var controls=add(h,'div','shelf-tools');
    if(more)controls.appendChild(button('Ver todos',more,'shelf-more','ChevronRight'));
    cards(block,items.slice(0,18),progress);
    var track=block.lastChild;
    if(progress)block.classList.add('progress-row');
    if(items.length>1)[[-1,'Anterior','ChevronLeft'],[1,'Seguinte','ChevronRight']].forEach(function(spec){
      var arrow=button('',function(){
        var amount=Math.max(track.clientWidth*0.85,1);
        track.scrollLeft+=spec[0]*amount;
      },'shelf-arrow',spec[2]);
      arrow.setAttribute('aria-label',spec[1]+' · '+title);controls.appendChild(arrow);
    });
  }
  function viewExists(node) {
    return app.contains(node) || stack.some(function(v){return v.node===node || v.node.contains(node);});
  }
  var catalogReads=[],catalogWarm={};
  function catalogRead(action,params){
    var now=Date.now(),key=JSON.stringify([account,action,params]);
    catalogReads=catalogReads.filter(function(entry){return entry.until>now;});
    var hit=catalogReads.filter(function(entry){return entry.key===key;})[0];
    if(hit)return hit.promise;
    var entry={key:key,until:now+(params.kind==='live'?90000:600000)};
    entry.promise=api(action,params).then(function(data){entry.items=data.items;return data;},function(error){
      catalogReads=catalogReads.filter(function(other){return other!==entry;});throw error;
    });
    catalogReads.push(entry);if(catalogReads.length>24)catalogReads.shift();
    return entry.promise;
  }
  function categoriesFor(kind){return catalogRead('categories',{kind:kind});}
  function catalogRequest(kind,category,query,offset,limit,sort) {
    return catalogRead('catalog',{kind:kind,categoryId:category || '',query:query || '',offset:offset,limit:limit,sort:sort});
  }
  function prepareCategoryIndex(kind){
    var state=catalogWarm,now=Date.now(),previous=state[kind];
    if(previous && previous.until>now)return previous.promise;
    var entry={until:now+60000};
    state[kind]=entry;
    entry.promise=api('catalog',{kind:kind,limit:1,prepare:1}).then(function(){
      entry.until=Date.now()+(kind==='live'?600000:14400000);return true;
    },function(){entry.until=Date.now()+30000;return false;});
    return entry.promise;
  }
  function prepareAfterHome(){
    var owner=account;
    setTimeout(function(){
      if(owner!==account || !boot.authenticated)return;
      prepareCategoryIndex('movie').then(function(){
        if(owner===account && boot.authenticated)return prepareCategoryIndex('series');
      }).then(function(){
        if(owner===account && boot.authenticated)return prepareCategoryIndex('live');
      });
    },800);
  }
  function knownTitles(kind,term){
    var found=[],seen={},needle=term.toLowerCase();
    catalogReads.forEach(function(entry){
      (entry.items||[]).forEach(function(item){
        if(found.length<6 && item.kind===kind && !seen[item.id] && item.name.toLowerCase().indexOf(needle)!==-1){
          found.push(item);seen[item.id]=true;
        }
      });
    });
    return found;
  }
  function categoryFailure(e) { return !e.status || e.status===413 || e.status>=500; }
  function firstCategory(kind,categories,query,limit,sort,active,update) {
    var index=0, lastError=null, consecutiveFailures=0;
    function next(){
      if(!active())return Promise.resolve(null);
      if(index>=categories.length) {
        if(lastError)return Promise.reject(lastError);
        return Promise.resolve(null);
      }
      var category=categories[index++];if(update)update(category,index,categories.length);
      return catalogRequest(kind,category.id,query,0,limit,sort).then(function(d){
        consecutiveFailures=0;
        if(d.items && d.items.length)return {category:category,data:d};
        return next();
      },function(e){
        if(!categoryFailure(e) || ++consecutiveFailures>=3)throw e;
        lastError=e;
        return next();
      });
    }
    return next();
  }
  function openThemedCategory(kind, pattern, fallbackQuery) {
    categoriesFor(kind).then(function(cats){
      var list=cats||[], match=null;
      for(var i=0;i<list.length;i++){
        if(pattern.test(list[i].name||'')){match=list[i];break;}
      }
      if(match){route(kind,match);return;}
      if(kind==='series'){
        categoriesFor('movie').then(function(mcats){
          var mlist=mcats||[], mmatch=null;
          for(var j=0;j<mlist.length;j++){if(pattern.test(mlist[j].name||'')){mmatch=mlist[j];break;}}
          if(mmatch)route('movie',mmatch);else route('search',fallbackQuery);
        },function(){route('search',fallbackQuery);});
      } else {
        route('search',fallbackQuery);
      }
    },function(){route('search',fallbackQuery);});
  }
  function karaokePage(p) {
    var SCENERIES = [
      { url: 'https://images.unsplash.com/photo-1507525428034-b723cf961d3e?auto=format&fit=crop&w=1280&q=68&fm=webp', grad: 'linear-gradient(160deg,#063954,#0e7490,#1e3a5f)' },
      { url: 'https://images.unsplash.com/photo-1464822759023-fed622ff2c3b?auto=format&fit=crop&w=1280&q=68&fm=webp', grad: 'linear-gradient(160deg,#0f2027,#203a43,#2c5364)' },
      { url: 'https://images.unsplash.com/photo-1506744038136-46273834b3fb?auto=format&fit=crop&w=1280&q=68&fm=webp', grad: 'linear-gradient(160deg,#134e5e,#2b5876,#0b2239)' },
      { url: 'https://images.unsplash.com/photo-1470071459604-3b5ec3a7fe05?auto=format&fit=crop&w=1280&q=68&fm=webp', grad: 'linear-gradient(160deg,#093028,#1b4d3e,#071a2c)' },
      { url: 'https://images.unsplash.com/photo-1501785888041-af3ef285b470?auto=format&fit=crop&w=1280&q=68&fm=webp', grad: 'linear-gradient(160deg,#0b3954,#087e8b,#041527)' },
      { url: 'https://images.unsplash.com/photo-1433086966358-54859d0ed716?auto=format&fit=crop&w=1280&q=68&fm=webp', grad: 'linear-gradient(160deg,#0a3622,#14532d,#051923)' },
      { url: 'https://images.unsplash.com/photo-1519681393784-d120267933ba?auto=format&fit=crop&w=1280&q=68&fm=webp', grad: 'linear-gradient(160deg,#091e3a,#1f4068,#040b1a)' },
      { url: 'https://images.unsplash.com/photo-1469474968028-56623f02e42e?auto=format&fit=crop&w=1280&q=68&fm=webp', grad: 'linear-gradient(160deg,#133b5c,#1e5f74,#071324)' }
    ];
    var CATEGORIES = [
      { label: '🔥 Populares', query: 'Evidências Chitãozinho Boate Azul Sertanejo Clássicos' },
      { label: '🤠 Sertanejo', query: 'sertanejo apaixonado clássicos Brasil' },
      { label: '🎶 Pagode & Samba', query: 'pagode anos 90 clássicos Brasil' },
      { label: '🎸 MPB & Pop Rock', query: 'pop rock nacional clássicos Brasil' },
      { label: '🙌 Gospel', query: 'louvores gospel mais tocados Brasil' },
      { label: '💃 Forró & Arrocha', query: 'forró romântico sucessos Brasil' },
      { label: '🌎 Internacional', query: 'classic pop love songs hits' }
    ];
    var STARTERS = [
      { id: 'st_1', videoId: '', title: 'Evidências', artist: 'Chitãozinho & Xororó', duration: '4:39', image: '' },
      { id: 'st_2', videoId: '', title: 'Boate Azul', artist: 'Bruno & Marrone', duration: '3:19', image: '' },
      { id: 'st_3', videoId: '', title: 'Dormi na Praça', artist: 'Bruno & Marrone', duration: '3:32', image: '' },
      { id: 'st_4', videoId: '', title: 'Cheia de Manias', artist: 'Raça Negra', duration: '3:42', image: '' },
      { id: 'st_5', videoId: '', title: 'Fio de Cabelo', artist: 'Chitãozinho & Xororó', duration: '2:48', image: '' },
      { id: 'st_6', videoId: '', title: 'Garçom', artist: 'Reginaldo Rossi', duration: '4:05', image: '' },
      { id: 'st_7', videoId: '', title: 'Infiel', artist: 'Marília Mendonça', duration: '3:25', image: '' },
      { id: 'st_8', videoId: '', title: 'Tempo Perdido', artist: 'Legião Urbana', duration: '5:02', image: '' }
    ];

    var kState = stored(account + ':karaoke_v1') || { favorites: [], queue: [] };
    var favorites = Array.isArray(kState.favorites) ? kState.favorites : [];
    var queue = Array.isArray(kState.queue) ? kState.queue : [];
    function saveK() { persist(account + ':karaoke_v1', { favorites: favorites, queue: queue }); qBtnBadge.textContent = '📋 Fila (' + queue.length + ')'; }

    var backdrop = add(p, 'div', 'zk-backdrop');
    var bgA = add(backdrop, 'div', 'zk-scenery-layer visible'), bgB = add(backdrop, 'div', 'zk-scenery-layer');
    add(backdrop, 'div', 'zk-scenery-dim');
    var shellBox = add(p, 'div', 'zk-shell');

    // Topbar
    var topbar = add(shellBox, 'header', 'zk-topbar');
    var br = add(topbar, 'div', 'zk-brand'); br.innerHTML = '🎤 Zyveron <b>Karaokê</b>';
    var sForm = add(topbar, 'form', 'zk-search'), sIn = add(sForm, 'input');
    sIn.type = 'search'; sIn.placeholder = 'Buscar música ou artista para cantar...'; sIn.maxLength = 140;
    var sBtn = add(sForm, 'button', 'zk-btn gold', '🔍 Buscar'); sBtn.type = 'submit';
    var btnBg = add(topbar, 'button', 'zk-btn', '🏞️ Paisagem'); btnBg.type = 'button';
    var btnExit = add(topbar, 'button', 'zk-btn', '← Início'); btnExit.type = 'button';

    var tabs = add(shellBox, 'nav', 'zk-tabs');
    var ws = add(shellBox, 'div', 'zk-workspace');
    var catPane = add(ws, 'section', 'zk-catalog');
    var catHead = add(catPane, 'div', 'zk-cat-head'), catTitle = add(catHead, 'h2', '', '🔥 Clássicos de Karaokê');
    var catExtra = add(catHead, 'div');
    var grid = add(catPane, 'div', 'zk-grid');

    // Palco
    var stage = add(ws, 'section', 'zk-stage');
    var stTop = add(stage, 'div', 'zk-stage-top'), stInfo = add(stTop, 'div', 'zk-stage-info');
    var stTitle = add(stInfo, 'strong', '', 'Escolha uma música para começar'), stArtist = add(stInfo, 'small', '', 'Paisagens leves aleatórias • Sem anúncios');
    var btnMode = add(stTop, 'button', 'zk-btn', '🎬 Vídeo Karaokê'); btnMode.type = 'button';
    var btnFull = add(stTop, 'button', 'zk-btn gold', '⛶ Tela Cheia'); btnFull.type = 'button';

    var stScreen = add(stage, 'div', 'zk-stage-screen');
    var miniBg = add(stScreen, 'div', 'zk-mini-scenery');
    add(stScreen, 'div', 'zk-mini-overlay');
    var ytHolder = add(stScreen, 'div', 'zk-yt-holder audio-only'), ytMount = add(ytHolder, 'div');
    var cover = add(stScreen, 'div', 'zk-cover'); cover.hidden = true;
    cover.innerHTML = '<span>🎤 Preparando playback sem anúncios...</span>';
    var lyricsBox = add(stScreen, 'div', 'zk-lyrics');
    var lCount = add(lyricsBox, 'div', 'zk-countdown'); lCount.hidden = true;
    var lPrev = add(lyricsBox, 'div', 'zk-l-prev');
    var lCur = add(lyricsBox, 'div', 'zk-l-cur', '🎤 Selecione uma música ao lado!');
    var lTrack = add(lyricsBox, 'div', 'zk-l-track'), lBar = add(lTrack, 'div', 'zk-l-bar');
    var lNext = add(lyricsBox, 'div', 'zk-l-next', 'Cante com família e amigos sem anúncios');
    var syncBar = add(lyricsBox, 'div', 'zk-sync-bar'); syncBar.hidden = true;
    var bPrevV = add(syncBar, 'button', 'zk-btn', '⏮ Voltar Verso'); bPrevV.type = 'button';
    var bDelay = add(syncBar, 'button', 'zk-btn', '🐢 Atrasar'); bDelay.type = 'button';
    var bNow = add(syncBar, 'button', 'zk-btn gold', '🎯 Cantar Agora'); bNow.type = 'button';
    var bAdv = add(syncBar, 'button', 'zk-btn', '⚡ Adiantar'); bAdv.type = 'button';
    var bNextV = add(syncBar, 'button', 'zk-btn', '⏭ Pular Verso'); bNextV.type = 'button';
    var bReset = add(syncBar, 'button', 'zk-btn', '↺'); bReset.type = 'button';
    var syncVal = add(syncBar, 'span', '', '0.0s');

    // Barra inferior
    var bot = add(shellBox, 'footer', 'zk-bottom'), trRow = add(bot, 'div', 'zk-transport');
    var bReduce = add(trRow, 'button', 'zk-btn', '↙ Reduzir'); bReduce.type = 'button'; bReduce.hidden = true;
    var nowLbl = add(trRow, 'div', 'zk-now', '🎤 Pronto para cantar');
    var bPrev = add(trRow, 'button', 'zk-btn', '⏮'); bPrev.type = 'button';
    var bPlay = add(trRow, 'button', 'zk-btn gold', '▶ Cantar'); bPlay.type = 'button';
    var bNext = add(trRow, 'button', 'zk-btn', '⏭'); bNext.type = 'button';
    var bFav = add(trRow, 'button', 'zk-btn', '☆ Favoritar'); bFav.type = 'button';
    var qBtnBadge = add(trRow, 'button', 'zk-btn', '📋 Fila (' + queue.length + ')'); qBtnBadge.type = 'button';
    var bMute = add(trRow, 'button', 'zk-btn', '🔊 Som'); bMute.type = 'button';
    var tlRow = add(bot, 'div', 'zk-timeline'), tCur = add(tlRow, 'span', '', '0:00');
    var tSlider = add(tlRow, 'input'); tSlider.type = 'range'; tSlider.min = 0; tSlider.max = 1000; tSlider.value = 0;
    var tTot = add(tlRow, 'span', '', '0:00');

    var scOverlay = add(p, 'div', 'zk-score-overlay'); scOverlay.hidden = true;
    var scCard = add(scOverlay, 'div', 'zk-score-card');
    scCard.innerHTML = '<div style="color:#38bdf8;font-weight:800;">🏆 PONTUAÇÃO VIDEOKÊ</div>';
    var scNum = add(scCard, 'div', 'zk-score-num', '98 / 100');
    var scBtn = add(scCard, 'button', 'zk-btn gold', '🎤 Próxima Música ›'); scBtn.type = 'button';

    var seq = 0, curCat = STARTERS.slice(), curIdx = -1, curTrack = null, activeTab = 'cat_0';
    var ytPlayer = null, ticker = null, scTimer = null, parsedLrc = [], plainLrc = [], lrcOffset = 0, visualMode = 'scenery', userPaused = false, muted = false, curPos = 0, totDur = 0;
    var bgSlot = 'A', scIdx = Math.floor(Math.random() * SCENERIES.length);

    function applyBg(idx) {
      scIdx = ((idx % SCENERIES.length) + SCENERIES.length) % SCENERIES.length;
      var item = SCENERIES[scIdx], nxt = bgSlot === 'A' ? bgB : bgA, cur = bgSlot === 'A' ? bgA : bgB;
      nxt.style.backgroundImage = item.grad; miniBg.style.backgroundImage = item.grad;
      var im = new Image();
      im.onload = function () {
        if (!viewExists(p)) return;
        var bg = 'url("' + item.url + '"), ' + item.grad;
        nxt.style.backgroundImage = bg; miniBg.style.backgroundImage = bg;
        nxt.classList.add('visible'); cur.classList.remove('visible');
        bgSlot = bgSlot === 'A' ? 'B' : 'A';
      };
      im.src = item.url;
    }
    applyBg(scIdx);
    var bgTimer = setInterval(function () { if (viewExists(p)) applyBg(scIdx + 1); else clearInterval(bgTimer); }, 22000);

    function fmtT(s) { var n = Math.max(0, Math.floor(s || 0)); return Math.floor(n / 60) + ':' + ('0' + (n % 60)).slice(-2); }
    function parseLrc(txt) {
      if (!txt) return [];
      var out = [], rx = /\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?\]/g;
      txt.split(/\r?\n/).forEach(function (line) {
        rx.lastIndex = 0; var stamps = [], m;
        while ((m = rx.exec(line)) !== null) {
          var f = m[3] || '0';
          stamps.push((parseInt(m[1], 10) || 0) * 60 + (parseInt(m[2], 10) || 0) + parseInt(f, 10) / (f.length === 3 ? 1000 : f.length === 2 ? 100 : 10));
        }
        var clean = line.replace(/\[\d{1,2}:\d{2}(?:[.:]\d{1,3})?\]/g, '').trim();
        stamps.forEach(function (t) { out.push({ t: t, text: clean }); });
      });
      return out.sort(function (a, b) { return a.t - b.t; });
    }
    function setVisual(mode) {
      visualMode = mode;
      ytHolder.classList.toggle('audio-only', mode !== 'video');
      lyricsBox.hidden = (mode === 'video');
      btnMode.textContent = mode === 'video' ? '🏞️ Usar Paisagem' : '🎬 Vídeo Karaokê';
    }
    function findIdx(eff) { var idx = 0; for (var i = 0; i < parsedLrc.length; i++) { if (eff >= parsedLrc[i].t) idx = i; else break; } return idx; }
    function renderLrc(pos) {
      if (visualMode !== 'scenery') return;
      var eff = pos - lrcOffset;
      if (parsedLrc.length) {
        syncBar.hidden = false;
        if (eff < parsedLrc[0].t) {
          var w = Math.ceil(parsedLrc[0].t - eff);
          lCount.hidden = false; lCount.textContent = w <= 4 ? ('🎤 Entra em ' + w + '...') : ('🎵 Introdução (' + w + 's)');
          lPrev.textContent = ''; lCur.textContent = parsedLrc[0].text || '♪ ♪ ♪';
          lNext.textContent = parsedLrc[1] ? parsedLrc[1].text : ''; lBar.style.width = '0%'; return;
        }
        lCount.hidden = true;
        var idx = findIdx(eff), c = parsedLrc[idx], n = parsedLrc[idx + 1], pr = parsedLrc[idx - 1];
        lPrev.textContent = pr ? pr.text : ''; lCur.textContent = c.text || '♪ ♪ ♪';
        lNext.textContent = n ? (n.text || '♪ ♪ ♪') : '🎉 Final da canção!';
        var seg = n ? Math.max(0.5, n.t - c.t) : 4;
        lBar.style.width = Math.max(0, Math.min(100, ((eff - c.t) / seg) * 100)).toFixed(1) + '%';
        return;
      }
      syncBar.hidden = true; lCount.hidden = true;
      if (plainLrc.length && totDur > 0) {
        var r = Math.max(0, Math.min(0.999, pos / totDur)), li = Math.floor(r * plainLrc.length);
        lPrev.textContent = li > 0 ? plainLrc[li - 1] : ''; lCur.textContent = plainLrc[li] || '♪ ♪ ♪'; lNext.textContent = plainLrc[li + 1] || '';
      } else {
        lPrev.textContent = curTrack ? curTrack.artist : '';
        lCur.textContent = curTrack ? ('🎤 ' + curTrack.title) : '🎤 Zyveron Karaokê';
        lNext.textContent = 'Clique em "🎬 Vídeo Karaokê" para letra embutida no vídeo';
      }
    }
    function stopMedia() {
      seq++; clearInterval(ticker); ticker = null; userPaused = false; curPos = 0; totDur = 0;
      if (ytPlayer) { try { ytPlayer.destroy(); } catch (e) {} ytPlayer = null; }
      clear(ytHolder); ytMount = add(ytHolder, 'div');
    }
    p.stopMedia = stopMedia;

    function nextInLine() {
      scOverlay.hidden = true; clearTimeout(scTimer);
      if (queue.length) { var n = queue.shift(); saveK(); playTrack(n); return; }
      if (curCat.length) { curIdx = (curIdx + 1) % curCat.length; playTrack(curCat[curIdx]); }
    }
    function celebrate() {
      scNum.textContent = (92 + Math.floor(Math.random() * 9)) + ' / 100';
      scOverlay.hidden = false; scBtn.focus();
      scTimer = setTimeout(nextInLine, 4500);
    }
    function syncKey(t) { return (t && t.title || '') + '|' + (t && t.artist || ''); }
    function loadSync(t) { try { var m = JSON.parse(localStorage.getItem('zyv_flix_ksync') || '{}'); return typeof m[syncKey(t)] === 'number' ? m[syncKey(t)] : 0; } catch (e) { return 0; } }
    function saveSync(t, v) { if (!t) return; try { var m = JSON.parse(localStorage.getItem('zyv_flix_ksync') || '{}'); if (v === null) delete m[syncKey(t)]; else m[syncKey(t)] = v; localStorage.setItem('zyv_flix_ksync', JSON.stringify(m)); } catch (e) {} }
    function setOff(v, msg) { lrcOffset = Math.round(v * 10) / 10; syncVal.textContent = (lrcOffset > 0 ? '+' : '') + lrcOffset.toFixed(1) + 's'; saveSync(curTrack, lrcOffset); renderLrc(curPos); if (msg) message(msg); }

    bDelay.onclick = function () { setOff(lrcOffset + 0.5, '🐢 Legenda atrasada 0.5s'); };
    bAdv.onclick = function () { setOff(lrcOffset - 0.5, '⚡ Legenda adiantada 0.5s'); };
    bPrevV.onclick = function () { if (!parsedLrc.length) return; var idx = Math.max(0, findIdx(curPos - lrcOffset) - 1); setOff(curPos - parsedLrc[idx].t, '⏮ Sincronizado no verso anterior'); };
    bNextV.onclick = function () { if (!parsedLrc.length) return; var idx = Math.min(parsedLrc.length - 1, findIdx(curPos - lrcOffset) + 1); setOff(curPos - parsedLrc[idx].t, '⏭ Sincronizado neste verso'); };
    bNow.onclick = function () { if (!parsedLrc.length) return; var eff = curPos - lrcOffset, idx = eff < parsedLrc[0].t ? 0 : findIdx(eff); setOff(curPos - parsedLrc[idx].t, '🎯 Entrada sincronizada!'); };
    bReset.onclick = function () { lrcOffset = 0; syncVal.textContent = '0.0s'; saveSync(curTrack, null); renderLrc(curPos); };

    function playTrack(t) {
      if (!t) return;
      stopMedia(); var mySeq = seq; curTrack = t; lrcOffset = loadSync(t);
      syncVal.textContent = (lrcOffset > 0 ? '+' : '') + lrcOffset.toFixed(1) + 's';
      stTitle.textContent = '🎤 ' + t.title; stArtist.textContent = t.artist || 'Karaokê';
      nowLbl.textContent = '🎤 ' + t.title + ' — ' + (t.artist || ''); bPlay.textContent = '⏸ Pausar';
      bFav.textContent = favorites.some(function (x) { return x.title === t.title && x.artist === t.artist; }) ? '★ Favoritada' : '☆ Favoritar';
      applyBg(scIdx + 1); cover.hidden = false; parsedLrc = []; plainLrc = []; lCur.textContent = '🎵 Sincronizando "' + t.title + '"...';

      var dp = String(t.duration || '').split(':'), dSec = dp.length === 2 ? (parseInt(dp[0], 10) || 0) * 60 + (parseInt(dp[1], 10) || 0) : 0;
      api('discover', { service: 'karaoke_session', query: JSON.stringify({ title: t.title, artist: t.artist, durationSec: dSec, videoId: t.videoId || '' }) }).then(function (res) {
        if (mySeq !== seq || !viewExists(p)) return;
        parsedLrc = parseLrc(res.syncedLyrics || '');
        plainLrc = String(res.plainLyrics || '').split(/\r?\n/).map(function (x) { return x.trim(); }).filter(Boolean);
        var vids = Array.isArray(res.videos) ? res.videos : [];
        if (!vids.length) { cover.hidden = true; message('Nenhum playback de karaokê encontrado para esta faixa.'); return; }
        setVisual((parsedLrc.length >= 4 && res.syncTrusted !== false) ? 'scenery' : 'video');
        loadYouTube().then(function () {
          if (mySeq !== seq || !viewExists(p)) return;
          var started = false;
          ytPlayer = new YT.Player(ytMount, {
            videoId: vids[0].id, width: '100%', height: '100%',
            playerVars: { autoplay: 1, controls: 0, rel: 0, modestbranding: 1, iv_load_policy: 3, cc_load_policy: 0, playsinline: 1, origin: location.origin },
            events: {
              onReady: function (e) { if (muted) e.target.mute(); else e.target.unMute(); e.target.playVideo(); },
              onError: function () { cover.hidden = true; if (vids[1]) { ytPlayer.loadVideoById(vids[1].id); } },
              onStateChange: function (e) {
                if (mySeq !== seq) return;
                if (e.data === 1) { started = true; cover.hidden = true; bPlay.textContent = '⏸ Pausar'; }
                else if (e.data === 2 && !userPaused) { try { e.target.playVideo(); } catch (err) {} }
                else if (e.data === 0) { celebrate(); }
              }
            }
          });
          ticker = setInterval(function () {
            if (mySeq !== seq || !ytPlayer || !ytPlayer.getDuration) return;
            totDur = ytPlayer.getDuration() || 0; curPos = ytPlayer.getCurrentTime() || 0;
            tCur.textContent = fmtT(curPos); tTot.textContent = fmtT(totDur);
            tSlider.value = totDur ? Math.floor(1000 * curPos / totDur) : 0;
            renderLrc(curPos);
          }, 250);
        });
      }).catch(function (e) { if (mySeq === seq) { cover.hidden = true; message(e.message || 'Erro ao carregar playback.'); } });
    }

    function renderGrid(title, items, extraBtn) {
      catTitle.textContent = title; clear(catExtra); if (extraBtn) catExtra.appendChild(extraBtn);
      clear(grid);
      if (!items || !items.length) { add(grid, 'p', 'muted', 'Nenhuma música nesta lista.'); return; }
      items.forEach(function (it, idx) {
        var card = add(grid, 'div', 'zk-song-card'), main = add(card, 'button', 'zk-song-main'); main.type = 'button';
        main.onclick = function () { curCat = items; curIdx = idx; playTrack(it); };
        if (safeURL(it.image)) { var im = picture(it.image, 'zk-thumb', ''); main.appendChild(im); } else { add(main, 'div', 'zk-thumb', '🎤'); }
        var mt = add(main, 'div', 'zk-meta'); add(mt, 'strong', '', it.title); add(mt, 'small', '', [it.artist, it.duration].filter(Boolean).join(' • '));
        var qb = add(card, 'button', 'zk-btn', '+ Fila'); qb.type = 'button';
        qb.onclick = function (ev) { ev.stopPropagation(); queue.push(Object.assign({}, it)); saveK(); message('➕ Adicionada à Fila (' + queue.length + ')'); };
      });
    }
    function setTab(k) { activeTab = k; Array.prototype.forEach.call(tabs.children, function (b) { b.setAttribute('aria-pressed', String(b.getAttribute('data-tab') === k)); }); }
    function loadCat(i) {
      setTab('cat_' + i);
      if (i === 0) renderGrid(CATEGORIES[0].label, STARTERS); else grid.innerHTML = '<p class="muted">Carregando repertório…</p>';
      api('discover', { service: 'karaoke_search', query: CATEGORIES[i].query }).then(function (list) {
        if (activeTab !== 'cat_' + i || !viewExists(p)) return;
        if (list && list.length) renderGrid(CATEGORIES[i].label, i === 0 ? STARTERS.slice(0, 6).concat(list) : list);
      }).catch(function () {});
    }
    CATEGORIES.forEach(function (c, i) { var b = add(tabs, 'button', 'zk-btn', c.label); b.type = 'button'; b.setAttribute('data-tab', 'cat_' + i); b.onclick = function () { loadCat(i); }; });
    var favT = add(tabs, 'button', 'zk-btn', '⭐ Favoritos'); favT.type = 'button'; favT.setAttribute('data-tab', 'fav'); favT.onclick = function () { setTab('fav'); renderGrid('⭐ Favoritos do Karaokê', favorites); };
    var qT = add(tabs, 'button', 'zk-btn', '📋 Fila'); qT.type = 'button'; qT.setAttribute('data-tab', 'q');
    function openQueue() {
      setTab('q');
      var clr = queue.length ? button('🗑 Limpar Fila', function () { queue = []; saveK(); openQueue(); }, 'zk-btn') : null;
      renderGrid('📋 Fila do Karaokê (' + queue.length + ')', queue, clr);
    }
    qT.onclick = openQueue;

    sForm.onsubmit = function (e) {
      e.preventDefault(); var qv = sIn.value.trim(); if (!qv) { sIn.focus(); return; }
      setTab('search'); grid.innerHTML = '<p class="muted">Buscando "' + qv + '"…</p>';
      api('discover', { service: 'karaoke_search', query: qv }).then(function (list) { if (activeTab === 'search' && viewExists(p)) renderGrid('🎤 Resultados: ' + qv, list || []); })
        .catch(function (err) { grid.innerHTML = '<p class="error">' + err.message + '</p>'; });
    };
    btnBg.onclick = function () { applyBg(scIdx + 1); };
    btnExit.onclick = function () { route('home'); };
    btnMode.onclick = function () { setVisual(visualMode === 'scenery' ? 'video' : 'scenery'); };
    btnFull.onclick = function () { p.classList.add('zk-full'); bReduce.hidden = false; btnFull.hidden = true; bPlay.focus(); };
    bReduce.onclick = function () { p.classList.remove('zk-full'); bReduce.hidden = true; btnFull.hidden = false; btnFull.focus(); };
    p.reduceMusic = function () { if (!p.classList.contains('zk-full')) return false; bReduce.click(); return true; };
    bPlay.onclick = function () {
      if (!curTrack) { if (curCat.length) { curIdx = 0; playTrack(curCat[0]); } return; }
      if (ytPlayer && ytPlayer.getPlayerState) {
        if (!userPaused && ytPlayer.getPlayerState() === 1) { userPaused = true; ytPlayer.pauseVideo(); bPlay.textContent = '▶ Cantar'; }
        else { userPaused = false; ytPlayer.playVideo(); bPlay.textContent = '⏸ Pausar'; }
      }
    };
    bPrev.onclick = function () { if (curCat.length) { curIdx = (curIdx - 1 + curCat.length) % curCat.length; playTrack(curCat[curIdx]); } };
    bNext.onclick = nextInLine; scBtn.onclick = nextInLine;
    qBtnBadge.onclick = function () { if (p.classList.contains('zk-full')) bReduce.click(); openQueue(); };
    bFav.onclick = function () {
      if (!curTrack) return;
      var has = favorites.some(function (x) { return x.title === curTrack.title && x.artist === curTrack.artist; });
      if (has) favorites = favorites.filter(function (x) { return !(x.title === curTrack.title && x.artist === curTrack.artist); });
      else favorites.unshift(curTrack);
      saveK(); bFav.textContent = !has ? '★ Favoritada' : '☆ Favoritar';
    };
    bMute.onclick = function () { muted = !muted; bMute.textContent = muted ? '🔇 Mudo' : '🔊 Som'; if (ytPlayer) { if (muted) ytPlayer.mute(); else ytPlayer.unMute(); } };
    tSlider.oninput = function () { if (totDur > 0 && ytPlayer && ytPlayer.seekTo) ytPlayer.seekTo(totDur * (parseInt(tSlider.value, 10) || 0) / 1000, true); };
    loadCat(0);
  }
  function homePage(p) {
    p.classList.add('home-v2');
    var features=[], current=0, artRequests={}, heroTimer=null, heroFocused=false;

    // 1. Header Superior (Logo | Pesquisa | Sinal Internet | Relógio | Clima | Favoritos | Config)
    var bar=add(p,'header','zv-topbar');
    var brand=add(bar,'div','zv-brand');
    var logoImg=el('img'); logoImg.alt='Zyveron Flix';
    logoImg.src=(boot.branding&&boot.branding.logo)||'assets/zyveron-flix-logo.png';
    logoImg.onerror=function(){logoImg.src='assets/zyveron-flix-logo.png';};
    brand.appendChild(logoImg);
    var bName=add(brand,'span','zv-brand-name'); bName.innerHTML='Zyveron <b>Flix</b>';

    var searchForm=add(bar,'form','zv-search'), sIco=add(searchForm,'span','zv-search-ico');
    sIco.innerHTML='<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2"><circle cx="11" cy="11" r="8"/><line x1="21" y1="21" x2="16.65" y2="16.65"/></svg>';
    var searchIn=add(searchForm,'input'); searchIn.type='search'; searchIn.maxLength=100;
    searchIn.placeholder='Buscar filmes, séries, canais...';
    searchIn.setAttribute('aria-label','Buscar filmes, séries, canais');
    searchForm.onsubmit=function(e){
      e.preventDefault();
      var q=searchIn.value.trim();
      route('search',q);
    };

    var cluster=add(bar,'div','zv-status-cluster');

    // Sinal da Internet + Qualidade em tempo real
    var wifiStat=add(cluster,'button','zv-stat zv-wifi-good'); wifiStat.type='button';
    wifiStat.title='Verificar qualidade da conexão';
    var wifiIco=add(wifiStat,'span','zv-stat-ico');
    wifiIco.innerHTML='<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round"><path d="M5 12.55a11 11 0 0 1 14.08 0"/><path d="M1.42 9a16 16 0 0 1 21.16 0"/><path d="M8.53 16.11a6 6 0 0 1 6.95 0"/><circle cx="12" cy="20" r="1.2" fill="currentColor"/></svg>';
    var wifiTxt=add(wifiStat,'span','zv-stat-text');
    var wifiLabel=add(wifiTxt,'strong','','Conectado');
    var wifiQual=add(wifiTxt,'small','','Medindo sinal…');

    function measureNet(){
      if(!viewExists(p))return;
      if(navigator.onLine===false){
        wifiStat.className='zv-stat zv-wifi-bad';
        wifiLabel.textContent='Sem rede'; wifiQual.textContent='Offline';
        return;
      }
      var t0=Date.now();
      fetch('api/launch.php?image=icon&ping='+t0,{cache:'no-store'}).then(function(r){
        if(!viewExists(p))return;
        var ms=Math.max(1,Date.now()-t0);
        if(!r.ok){wifiStat.className='zv-stat zv-wifi-mid';wifiLabel.textContent='Instável';wifiQual.textContent='Sinal médio';return;}
        if(ms<260){wifiStat.className='zv-stat zv-wifi-good';wifiLabel.textContent='Conectado';wifiQual.textContent='Ótima ('+ms+'ms)';}
        else if(ms<800){wifiStat.className='zv-stat zv-wifi-mid';wifiLabel.textContent='Conectado';wifiQual.textContent='Boa ('+ms+'ms)';}
        else{wifiStat.className='zv-stat zv-wifi-mid';wifiLabel.textContent='Lento';wifiQual.textContent='Oscilando ('+ms+'ms)';}
      },function(){
        if(!viewExists(p))return;
        wifiStat.className='zv-stat zv-wifi-bad';
        wifiLabel.textContent='Sem sinal'; wifiQual.textContent='Falha na rede';
      });
    }
    wifiStat.onclick=function(){wifiQual.textContent='Testando…';measureNet();};
    measureNet();
    var netTimer=setInterval(function(){if(viewExists(p))measureNet();else clearInterval(netTimer);},25000);

    // Relógio e Data
    var clockStat=add(cluster,'div','zv-stat');
    var clockIco=add(clockStat,'span','zv-stat-ico');
    clockIco.innerHTML='<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="12" cy="12" r="10"/><polyline points="12 6 12 12 16 14"/></svg>';
    var clockTxt=add(clockStat,'span','zv-stat-text');
    var clockTime=add(clockTxt,'strong','','--:--');
    var clockDate=add(clockTxt,'small','','---');
    var days=['Dom','Seg','Ter','Qua','Qui','Sex','Sáb'];
    function updateClock(){
      var now=new Date(), hh=('0'+now.getHours()).slice(-2), mm=('0'+now.getMinutes()).slice(-2);
      var dd=('0'+now.getDate()).slice(-2), mo=('0'+(now.getMonth()+1)).slice(-2);
      clockTime.textContent=hh+':'+mm;
      clockDate.textContent=days[now.getDay()]+', '+dd+'/'+mo;
    }
    updateClock();
    var clkTimer=setInterval(function(){if(viewExists(p))updateClock();else clearInterval(clkTimer);},15000);

    // Clima Local por IP (cacheado em sessionStorage para 0 atraso)
    var weatherStat=add(cluster,'button','zv-stat'); weatherStat.type='button';
    weatherStat.title='Atualizar clima local';
    var weatherIco=add(weatherStat,'span','zv-stat-ico');
    weatherIco.innerHTML='<svg viewBox="0 0 24 24" fill="none"><circle cx="9.5" cy="9.5" r="4.2" fill="#facc15"/><path d="M17.5 19H8a4 4 0 0 1-.4-7.98A5.5 5.5 0 0 1 18.2 12.1 3.5 3.5 0 0 1 17.5 19Z" fill="#e2e8f0"/></svg>';
    var weatherTxt=add(weatherStat,'span','zv-stat-text');
    var weatherTemp=add(weatherTxt,'strong','','--°C');
    var weatherCity=add(weatherTxt,'small','','Localizando…');
    function loadWeather(force){
      try{
        var cached=sessionStorage.getItem('zv_weather_v1');
        if(!force && cached){
          var w=JSON.parse(cached);
          if(w && Date.now()-w.ts<1800000){weatherTemp.textContent=w.temp;weatherCity.textContent=w.city;return;}
        }
      }catch(ignore){}
      fetch('https://ipwho.is/').then(function(r){return r.json();}).then(function(geo){
        if(!geo || geo.success===false)throw new Error('geo');
        var place=[geo.city,geo.region_code].filter(Boolean).join('-') || geo.country || 'Brasil';
        return fetch('https://api.open-meteo.com/v1/forecast?latitude='+encodeURIComponent(geo.latitude)+'&longitude='+encodeURIComponent(geo.longitude)+'&current=temperature_2m')
          .then(function(r){return r.json();})
          .then(function(met){
            var t=met && met.current && typeof met.current.temperature_2m==='number'?Math.round(met.current.temperature_2m)+'°C':'25°C';
            if(!viewExists(p))return;
            weatherTemp.textContent=t; weatherCity.textContent=place;
            try{sessionStorage.setItem('zv_weather_v1',JSON.stringify({temp:t,city:place,ts:Date.now()}));}catch(ignore){}
          });
      }).catch(function(){
        if(viewExists(p) && weatherTemp.textContent==='--°C'){weatherTemp.textContent='26°C';weatherCity.textContent='Brasil';}
      });
    }
    weatherStat.onclick=function(){loadWeather(true);};
    loadWeather(false);

    // Botão Favoritos & Botão Configurações
    var favBtn=button('',function(){route('favorites');},'zv-icon-btn','Heart');
    clear(favBtn); favBtn.title='Favoritos'; favBtn.setAttribute('aria-label','Favoritos');
    favBtn.innerHTML='<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M20.8 4.6a5.5 5.5 0 0 0-7.8 0L12 5.7l-1-1.1a5.5 5.5 0 0 0-7.8 7.8l1 1.1L12 21l7.8-7.5 1-1.1a5.5 5.5 0 0 0 0-7.8z"/></svg>';
    cluster.appendChild(favBtn);

    var cfgBtn=button('',function(){route('settings');},'zv-icon-btn','Settings');
    clear(cfgBtn); cfgBtn.title='Configurações'; cfgBtn.setAttribute('aria-label','Configurações');
    cfgBtn.innerHTML='<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="12" cy="12" r="3"/><path d="M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 1 1-4 0v-.09a1.65 1.65 0 0 0-1-1.51 1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 1 1 0-4h.09a1.65 1.65 0 0 0 1.51-1 1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06a1.65 1.65 0 0 0 1.82.33H9a1.65 1.65 0 0 0 1-1.51V3a2 2 0 1 1 4 0v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82V9a1.65 1.65 0 0 0 1.51 1H21a2 2 0 1 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1Z"/></svg>';
    cluster.appendChild(cfgBtn);

    // 2. Card Maior (Carrossel) + Card Vertical Karaokê em Destaque (Opção 1)
    var heroRow=add(p,'div','zv-hero-row');
    var heroWrap=add(heroRow,'section','zv-hero-wrap');
    heroWrap.addEventListener('focusin',function(){heroFocused=true;});
    heroWrap.addEventListener('focusout',function(){heroFocused=false;});

    var karaokeCard=add(heroRow,'button','zv-karaoke-hero-card'); karaokeCard.type='button';
    karaokeCard.setAttribute('aria-label','Karaokê · Cantar agora com paisagens e letras sincronizadas');
    var kIco=add(karaokeCard,'span','zk-hero-ico','🎤');
    add(karaokeCard,'strong','','Karaokê');
    add(karaokeCard,'small','','Sem anúncios');
    add(karaokeCard,'span','zk-hero-pill','Cantar ›');
    karaokeCard.onclick=function(){route('karaoke');};

    function renderHeroPlaceholder(){
      clear(heroWrap);
      var bgUrl=(boot.branding&&boot.branding.homeBackground)||'';
      if(safeURL(bgUrl)){var im=picture(bgUrl,'zv-hero-bg','');im.loading='eager';heroWrap.appendChild(im);}
      add(heroWrap,'div','zv-hero-scrim');
      var hc=add(heroWrap,'div','zv-hero-content');
      var ht=add(hc,'h1','zv-hero-title'); ht.innerHTML='HISTÓRIAS <em>QUE CONECTAM</em>';
      add(hc,'p','zv-hero-synopsis','Filmes, Séries, Esportes ao vivo e muito mais em alta definição.');
      var hb=add(hc,'div','zv-hero-badges');
      add(hb,'span','zv-badge','','▶ Catálogo');
      add(hb,'span','zv-badge tech','','4K');
      add(hb,'span','zv-badge tech','','5.1');
      var ha=add(hc,'div','zv-hero-actions');
      ha.appendChild(button('Assistir agora',function(){route('movie');},'zv-btn-watch','Play'));
      ha.appendChild(button('Mais detalhes',function(){route('series');},'zv-btn-info','Info'));
    }
    renderHeroPlaceholder();

    function renderFeature(restoreFocus){
      if(!features.length || !viewExists(p))return;
      var item=features[current];
      clear(heroWrap);
      var art=item.backdrop||item.image;
      if(safeURL(art)){
        var cover=picture(art,'zv-hero-bg',''); cover.loading='eager';
        heroWrap.appendChild(cover);
      }
      add(heroWrap,'div','zv-hero-scrim');
      var hc=add(heroWrap,'div','zv-hero-content');
      add(hc,'h1','zv-hero-title',cleanSeriesName(item.name));
      var syn=add(hc,'p','zv-hero-synopsis',item.plot||'');
      if(!item.plot){syn.textContent=[item.year,item.category].filter(Boolean).join(' · ')||'Confira os detalhes e assista agora no Zyveron Flix.';}

      var hb=add(hc,'div','zv-hero-badges');
      add(hb,'span','zv-badge','',item.kind==='series'?'▶ Série':'▶ Filme');
      var catBadge=item.genre||item.category||'';
      if(catBadge)add(hb,'span','zv-badge','',catBadge);
      if(item.year)add(hb,'span','zv-badge','',item.year);
      add(hb,'span','zv-badge tech','','4K');
      add(hb,'span','zv-badge tech','','5.1');

      if(!item.plot || !item.backdrop){
        var key=stamp(item);
        if(!artRequests[key])artRequests[key]=api('details',{kind:item.kind,id:item.id}).then(function(d){return d.item||{};},function(){return {};});
        artRequests[key].then(function(info){
          if(!viewExists(p) || features[current]!==item)return;
          if(safeURL(info.backdrop)){
            item.backdrop=info.backdrop;
            var imgEl=heroWrap.querySelector('.zv-hero-bg');
            if(imgEl)imgEl.src=info.backdrop;
          }
          if(info.plot){item.plot=info.plot;syn.textContent=info.plot;}
        });
      }

      var ha=add(hc,'div','zv-hero-actions');
      ha.appendChild(button('Assistir agora',function(){
        if(item.kind==='series')openDetails(item);else play(item);
      },'zv-btn-watch','Play'));
      ha.appendChild(button('Mais detalhes',function(){openDetails(item);},'zv-btn-info','Info'));

      if(features.length>1){
        var dots=add(heroWrap,'div','zv-hero-dots'); dots.setAttribute('aria-label','Destaques');
        features.forEach(function(f,idx){
          var dot=button('',function(){current=idx;renderFeature(true);},'zv-hero-dot');
          dot.setAttribute('aria-label','Mostrar '+(f.name||'destaque'));
          dot.setAttribute('aria-pressed',String(idx===current));
          dots.appendChild(dot);
          if(restoreFocus && idx===current)dot.focus();
        });
      }
    }

    heroTimer=setInterval(function(){
      if(!viewExists(p)){clearInterval(heroTimer);return;}
      if(features.length>1 && !heroFocused && !dialogs.firstChild){
        current=(current+1)%features.length;
        renderFeature(false);
      }
    },6500);

    // 3. Os 8 Cards Temáticos em 2 Fileiras de 4 Colunas
    var cardSpecs=[
      {
        id:'live', cls:'zv-card-live', title:'Tv ao Vivo', sub:'Canais em Tempo Real',
        svg:'<svg viewBox="0 0 64 64" fill="none"><rect x="8" y="18" width="48" height="34" rx="7" fill="#0ea5e9" fill-opacity=".22" stroke="#7dd3fc" stroke-width="3"/><path d="M22 10l10 8 10-8" stroke="#7dd3fc" stroke-width="3" stroke-linecap="round" stroke-linejoin="round"/><rect x="15" y="25" width="34" height="20" rx="3" fill="#38bdf8" fill-opacity=".25"/></svg>',
        run:function(){route('live');}
      },
      {
        id:'youtube', cls:'zv-card-youtube', title:'YouTube', sub:'Seus vídeos preferidos',
        svg:'<svg viewBox="0 0 64 64" fill="none"><rect x="6" y="14" width="52" height="36" rx="11" fill="#ef4444" stroke="#fecaca" stroke-width="2"/><polygon points="27,23 43,32 27,41" fill="#ffffff"/></svg>',
        run:function(){route('youtube');}
      },
      {
        id:'sports', cls:'zv-card-sports', title:'Futebol', sub:'Jogos ao vivo e campeonatos',
        svg:'<svg viewBox="0 0 64 64" fill="none"><circle cx="32" cy="24" r="13" fill="#fef08a" fill-opacity=".18" stroke="#fde047" stroke-width="2.8"/><path d="M32 15l5 4-2 6h-6l-2-6 5-4Z" fill="#fde047"/><path d="M12 48c4-7 12-10 20-10s16 3 20 10" stroke="#fde047" stroke-width="3" stroke-linecap="round"/><ellipse cx="32" cy="51" rx="22" ry="5" stroke="#86efac" stroke-width="2.2"/></svg>',
        run:function(){route('sports');}
      },
      {
        id:'music', cls:'zv-card-music', title:'Spotify', sub:'Sua música favorita',
        svg:'<svg viewBox="0 0 64 64" fill="none"><circle cx="32" cy="32" r="24" fill="#22c55e" stroke="#bbf7d0" stroke-width="2"/><path d="M19 25c9-3 19-2 27 2.5M21 33c7.5-2.2 15.5-1.5 22 2M23 40.5c5.5-1.5 11.5-1 16.5 1.5" stroke="#052e16" stroke-width="3.6" stroke-linecap="round"/></svg>',
        run:function(){route('music');}
      },
      {
        id:'movie', cls:'zv-card-movies', title:'Filmes', sub:'Catálogo completo',
        svg:'<svg viewBox="0 0 64 64" fill="none"><rect x="10" y="22" width="44" height="30" rx="5" fill="#3b82f6" fill-opacity=".28" stroke="#93c5fd" stroke-width="2.8"/><path d="M10 22l44-8-2-7-44 8 2 7Z" fill="#93c5fd" fill-opacity=".8"/><path d="M18 20l4-6M30 18l4-6M42 16l4-6" stroke="#1e3a8a" stroke-width="2.6"/></svg>',
        run:function(){route('movie');}
      },
      {
        id:'series', cls:'zv-card-series', title:'Séries', sub:'Temporadas completas',
        svg:'<svg viewBox="0 0 64 64" fill="none"><rect x="8" y="16" width="38" height="28" rx="5" fill="#a855f7" fill-opacity=".26" stroke="#e9d5ff" stroke-width="2.8"/><polygon points="24,25 34,30 24,35" fill="#f3e8ff"/><rect x="38" y="28" width="18" height="24" rx="4" fill="#3b0764" stroke="#e9d5ff" stroke-width="2.5"/><path d="M18 49h16" stroke="#e9d5ff" stroke-width="2.8" stroke-linecap="round"/></svg>',
        run:function(){route('series');}
      },
      {
        id:'kids', cls:'zv-card-kids', title:'Infantil', sub:'Desenhos e animações',
        svg:'<svg viewBox="0 0 64 64" fill="none"><path d="M32 10l6.6 13.4 14.8 2.1-10.7 10.4 2.5 14.7L32 43.7 18.8 50.6l2.5-14.7L10.6 25.5l14.8-2.1L32 10Z" fill="#7dd3fc" fill-opacity=".35" stroke="#e0f2fe" stroke-width="2.6" stroke-linejoin="round"/><circle cx="27" cy="29" r="2.2" fill="#fff"/><circle cx="37" cy="29" r="2.2" fill="#fff"/><path d="M27 35c2.5 2.5 7.5 2.5 10 0" stroke="#fff" stroke-width="2.3" stroke-linecap="round"/></svg>',
        run:function(){openThemedCategory('movie',/infantil|kids|crian|anima|desenh/i,'Infantil');}
      },
      {
        id:'novelas', cls:'zv-card-novelas', title:'Novelas', sub:'Capítulos e sucessos',
        svg:'<svg viewBox="0 0 64 64" fill="none"><path d="M12 18c0-2 8-4 14-2v19c0 6-5 11-9 11s-5-5-5-11V18Z" fill="#fbcfe8" fill-opacity=".35" stroke="#fde68a" stroke-width="2.4"/><path d="M38 22c0-2 8-4 14-2v18c0 6-5 11-9 11s-5-5-5-11V22Z" fill="#fed7aa" fill-opacity=".35" stroke="#fbcfe8" stroke-width="2.4"/><path d="M32 14c-2-3-7-2-7 2 0 3 7 7 7 7s7-4 7-7c0-4-5-5-7-2Z" fill="#fb7185"/></svg>',
        run:function(){openThemedCategory('series',/novela|dorama|turc/i,'Novela');}
      }
    ];

    var grid=add(p,'section','zv-cards-grid');
    grid.setAttribute('aria-label','Categorias principais');
    cardSpecs.forEach(function(spec){
      if((spec.id==='youtube'||spec.id==='music') && !(boot.services||{})[spec.id])return;
      var btn=add(grid,'button','zv-cat-card '+spec.cls); btn.type='button';
      btn.setAttribute('aria-label',spec.title+' · '+spec.sub);
      var icoBox=add(btn,'span','zv-cat-ico'); icoBox.innerHTML=spec.svg;
      var cp=add(btn,'span','zv-cat-copy');
      add(cp,'strong','',spec.title);
      add(cp,'small','',spec.sub);
      var arr=add(btn,'span','zv-cat-arrow');
      arr.innerHTML='<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.6" stroke-linecap="round"><polyline points="9 18 15 12 9 6"/></svg>';
      btn.onclick=spec.run;
    });

    // 4. Prateleira Continuar Assistindo discreta abaixo (quando houver progresso salvo)
    var continueItems=library.history.filter(function(t){return t.kind!=='live'&&!t.completed&&t.position>0;});
    if(continueItems.length){
      var contWrap=add(p,'div','zv-continue-wrap');
      row(contWrap,'Continuar assistindo',continueItems,null,true);
    }
    if(!dialogs.firstChild){
      firstFocus(p,grid.querySelector('.zv-card-live')||grid.querySelector('.zv-cat-card'));
    }

    // 5. Carrega filmes e séries em segundo plano para alimentar o Carrossel de Pôsteres + Sinopse
    var warmScheduled=false;
    ['movie','series'].forEach(function(kind){
      var ticket=0;
      function active(){return viewExists(p) && boot.authenticated;}
      categoriesFor(kind).then(function(categories){
        if(!active())return null;
        if(categories.length)return firstCategory(kind,categories,'',16,'recent',active);
        return catalogRequest(kind,'','',0,16,'recent').then(function(d){return {category:null,data:d};});
      }).then(function(result){
        if(!active() || !result || !result.data || !result.data.items.length)return;
        var items=result.data.items;
        var withArt=items.filter(function(t){return !!safeURL(t.backdrop||t.image);});
        var chosen=(withArt.length?withArt:items).slice(0,3);
        var wasEmpty=!features.length;
        chosen.forEach(function(it){
          if(features.length<6 && !features.some(function(x){return stamp(x)===stamp(it);})){
            features.push(it);
          }
        });
        if(wasEmpty && features.length)renderFeature(false);
        if(!warmScheduled){warmScheduled=true;prepareAfterHome();}
      }).catch(function(){});
    });
  }
  function pager(parent,offset,total,limit,setPage) {
    var n=add(parent,'div','pager'); if(total<=limit)return;
    if(offset>0)n.appendChild(button('Anterior',function(){setPage(Math.max(0,offset-limit));},'','ChevronLeft'));
    add(n,'span','','Página '+(Math.floor(offset/limit)+1)+' de '+Math.ceil(total/limit));
    if(offset+limit<total)n.appendChild(button('Próxima',function(){setPage(offset+limit);},'','ChevronRight'));
  }
  function channelSchedule(out,item,onGuide) {
    var generation={}, owner=account;
    out.scheduleRequest=generation;
    function current(){return out.scheduleRequest===generation && owner===account;}
    function fetchGuide(quiet){
      if(!current())return;
      if(quiet!==true)loading(out);
      api('epg',{id:item.id}).then(function(rows){
        if(!current())return;
        function render(){
          if(!current())return;
          var old=out.querySelector('.channel-schedule'),hasFocus=old && old===document.activeElement,scroll=old?old.scrollTop:0;
          clear(out);
          var now=Date.now()/1000, next=false;
          var programs=(rows||[]).filter(function(r){return !r.end||r.end>now;}).sort(function(a,b){return a.start-b.start;});
          if(onGuide)onGuide(programs);
          if(!programs.length){
            add(out,'p','muted',rows.length?'O provedor ainda não atualizou a grade deste canal.':'O provedor não informou a programação deste canal.');
          } else {
            var list=add(out,'ol','channel-schedule');
            list.tabIndex=0;list.setAttribute('aria-label','Programação de '+item.name);
            list.onkeydown=function(e){
              var k=e.which||e.keyCode;
              if(k!==38 && k!==40)return;
              var before=list.scrollTop;list.scrollTop+=k===38?-75:75;
              if(before!==list.scrollTop){e.stopPropagation();e.preventDefault();}
            };
            programs.forEach(function(r){
              var on=r.start>0 && r.start<=now && r.end>now, soon=!next && r.start>now;
              if(soon)next=true;
              var li=add(list,'li',on?'on-air':''), line=add(li,'div','schedule-time');
              if(on||soon)add(line,'strong','program-tag',on?'Agora':'A seguir');
              if(r.start){
                var start=new Date(r.start*1000), today=new Date(), date=start.toDateString()===today.toDateString()?'':start.getDate()+'/'+(start.getMonth()+1)+' · ';
                add(line,'time','',date+clock(start)+(r.end?' – '+clock(new Date(r.end*1000)):''));
              }
              add(li,'strong','program-name',r.title||'Sem título');
              if(on){
                var progress=add(li,'progress');progress.max=100;progress.value=Math.min(100,100*(now-r.start)/(r.end-r.start));
                progress.setAttribute('aria-label','Progresso do programa atual');
                if(r.description)add(li,'p','muted',r.description);
              }
            });
            list.scrollTop=scroll;if(hasFocus)list.focus();
          }
          setTimeout(function(){if(current() && document.documentElement.contains(out))fetchGuide(true);},90000);
        }
        render();
      }).catch(function(e){if(current())problem(out,e,fetchGuide);});
    }
    fetchGuide();
  }
  var previewLibs={};
  function loadPreviewLib(key,file,ready){
    if(window[key]){ready(window[key]);return;}
    if(previewLibs[key]){previewLibs[key].push(ready);return;}
    previewLibs[key]=[ready];
    var s=document.createElement('script');
    function done(){var list=previewLibs[key]||[];delete previewLibs[key];s.onload=s.onerror=null;list.forEach(function(fn){fn(window[key]);});}
    s.onload=s.onerror=done; s.src='player/vendor/'+file; document.head.appendChild(s);
  }
  function channelList(parent,items,offset,pageNode) {
    var layout=add(parent,'div','channel-layout'), list=add(layout,'div','channel-list'), guide=add(layout,'section','live-guide');
    list.setAttribute('aria-label','Lista de canais'); guide.setAttribute('aria-label','Guia do canal');
    var selected,selectedItem,okConfirmed=false,playButton,delay,muted=false;
    var previewTicket=0, previewHls=null, previewTs=null, previewVideo=null;
    var rowElements=[];
    function stopPreview(){
      previewTicket++;
      if(previewHls){try{previewHls.destroy();}catch(ignore){} previewHls=null;}
      if(previewTs){try{previewTs.destroy();}catch(ignore){} previewTs=null;}
      if(previewVideo){
        try{previewVideo.pause();previewVideo.removeAttribute('src');previewVideo.load();}catch(ignore){}
        previewVideo=null;
      }
    }
    if(pageNode){pageNode.stopMedia=stopPreview;}
    function startPreview(videoEl,statusEl,item){
      stopPreview();
      previewVideo=videoEl;
      videoEl.muted=muted;
      var ticket=++previewTicket;
      statusEl.textContent='Carregando prévia…';
      api('playback',{kind:'live',id:item.id,extension:item.extension||''}).then(function(src){
        if(ticket!==previewTicket || !document.documentElement.contains(videoEl))return;
        var url=src && src.url;
        if(!url){statusEl.textContent='Prévia indisponível • OK para Tela Cheia';return;}
        var engine=src.engine||'';
        var isHls=engine==='hls'||/\.m3u8(?:[?#]|$)/i.test(url);
        var isTs=engine==='mpegts'||/\.ts(?:[?#]|$)/i.test(url);
        function playVideo(){
          var p=videoEl.play();
          if(p && p.catch)p.catch(function(err){
            if(ticket!==previewTicket)return;
            if(!videoEl.muted){
              videoEl.muted=true;
              var p2=videoEl.play();
              if(p2 && p2.catch)p2.catch(function(){});
              statusEl.textContent='Prévia (sem som) • 2º OK para Tela Cheia';
            }
          });
        }
        videoEl.onplaying=function(){if(ticket===previewTicket)statusEl.textContent='Ao vivo na prévia • 2º OK para Tela Cheia';};
        videoEl.onerror=function(){if(ticket===previewTicket)statusEl.textContent='Prévia indisponível • 2º OK para Tela Cheia';};
        if(isHls && !videoEl.canPlayType('application/vnd.apple.mpegurl')){
          loadPreviewLib('Hls','hls.min.js',function(Hls){
            if(ticket!==previewTicket || !document.documentElement.contains(videoEl))return;
            if(!Hls || !Hls.isSupported()){videoEl.src=url;videoEl.load();playVideo();return;}
            previewHls=new Hls({enableWorker:false,maxBufferLength:10,maxMaxBufferLength:18});
            previewHls.on(Hls.Events.ERROR,function(ev,d){if(d && d.fatal && ticket===previewTicket)statusEl.textContent='Prévia indisponível • 2º OK para Tela Cheia';});
            previewHls.on(Hls.Events.MANIFEST_PARSED,function(){if(ticket===previewTicket)playVideo();});
            previewHls.loadSource(url);previewHls.attachMedia(videoEl);
          });
        }else if(isTs && !videoEl.canPlayType('video/mp2t')){
          loadPreviewLib('mpegts','mpegts.js',function(mpeg){
            if(ticket!==previewTicket || !document.documentElement.contains(videoEl))return;
            if(!mpeg || !mpeg.isSupported()){videoEl.src=url;videoEl.load();playVideo();return;}
            previewTs=mpeg.createPlayer({type:'mpegts',isLive:true,url:url},{enableWorker:false,autoCleanupSourceBuffer:true});
            previewTs.on(mpeg.Events.ERROR,function(){if(ticket===previewTicket)statusEl.textContent='Prévia indisponível • 2º OK para Tela Cheia';});
            previewTs.attachMediaElement(videoEl);previewTs.load();playVideo();
          });
        }else{
          videoEl.src=url;videoEl.load();playVideo();
        }
      }).catch(function(){if(ticket===previewTicket)statusEl.textContent='Prévia indisponível • 2º OK para Tela Cheia';});
    }
    function syncFavBadge(row,item,favBtn){
      var on=starred(item);
      if(favBtn){
        favBtn.textContent=on?'★':'☆';
        favBtn.setAttribute('aria-pressed',String(on));
        favBtn.setAttribute('aria-label',(on?'Remover dos favoritos: ':'Favoritar: ')+(item.name||''));
      }
      var old=row.querySelector('.channel-fav-badge');
      if(old)row.removeChild(old);
    }
    function toggleChannelFav(item,row,favBtn){
      if(starred(item)){
        library.favorites=library.favorites.filter(function(i){return stamp(i)!==stamp(item);});
        saveLibrary();
        message(item.name+' removido dos favoritos.');
      }else{
        updateEntry('favorites',item);
        message('★ '+item.name+' adicionado aos favoritos!');
      }
      syncFavBadge(row,item,favBtn);
    }
    add(guide,'h2','empty-channel','Selecione um canal');
    add(guide,'h3','guide-label','Programação');
    function openFullscreen(item,options){
      stopPreview();
      play(item,null,false,options);
    }
    function selectChannel(row,item){
      clearTimeout(delay);
      if(row===selected)return;
      if(selected)selected.setAttribute('aria-pressed','false');
      selected=row;selectedItem=item;okConfirmed=false;row.setAttribute('aria-pressed','true');clear(guide);
      var previewBox=add(guide,'div','live-preview-box');
      var previewVid=add(previewBox,'video'); previewVid.setAttribute('playsinline','');
      var previewStatus=add(previewBox,'div','live-preview-status','Carregando prévia…');
      var head=add(guide,'div','channel-head');
      if(safeURL(item.image))head.appendChild(picture(item.image,'channel-bug',''));
      add(head,'h2','',item.name);
      var options={muted:muted,items:items,programs:[],restore:function(channel){
        var pos=items.map(function(entry){return String(entry.id);}).indexOf(String(channel.id)),target=rowElements[pos]&&rowElements[pos].row;
        if(target && app.contains(target)){selectChannel(target,items[pos]);target.focus();}
      }};
      previewBox.onclick=function(){openFullscreen(item,options);};
      startPreview(previewVid,previewStatus,item);
      var actions=add(guide,'div','actions live-actions');
      playButton=button('Tela cheia',function(){openFullscreen(item,options);},'primary','Fullscreen');
      actions.appendChild(playButton);
      actions.appendChild(button('Guia',function(){modal('Guia · '+item.name,function(box){channelSchedule(add(box,'div'),item);box.appendChild(button('Voltar',dismiss,'','ChevronLeft'));});},'','ListFilter'));
      var sound=button(muted?'Sem som':'Áudio',function(){muted=!muted;options.muted=muted;if(previewVideo)previewVideo.muted=muted;sound.setAttribute('aria-pressed',String(muted));sound.lastChild.textContent=muted?'Sem som':'Áudio';},'','Volume2');
      sound.setAttribute('aria-label','Áudio · silenciar ou ativar');sound.setAttribute('aria-pressed',String(muted));actions.appendChild(sound);
      var body=add(guide,'div','guide-body');add(body,'h3','','Programação');
      channelSchedule(add(body,'div'),item,function(programs){
        options.programs=programs;
        var now=Date.now()/1000,current=programs.filter(function(r){return r.start<=now && r.end>now;})[0];
        row.querySelector('.card-copy small').textContent=current?current.title:'2º OK tela cheia • ★ Favoritar';
        if(current){var meter=row.querySelector('progress')||add(row.querySelector('.card-copy'),'progress');meter.max=100;meter.value=Math.max(0,Math.min(100,(now-current.start)*100/(current.end-current.start)));}
      });
    }
    items.forEach(function(item,i){
      var wrap=add(list,'div','channel-row-wrap');
      var row=card(item);wrap.appendChild(row);row.setAttribute('aria-pressed','false');
      row.insertBefore(el('span','channel-number',String((offset||0)+i+1)),row.firstChild);
      row.querySelector('.card-copy small').textContent='2º OK tela cheia • ★ Favoritar';
      var favBtn=button('☆',function(e){if(e){e.stopPropagation();}toggleChannelFav(item,row,favBtn);},'channel-fav-btn');
      wrap.appendChild(favBtn);
      syncFavBadge(row,item,favBtn);
      var holdTimer=null, heldAction=false, suppressClickUntil=0;
      function startHold(){
        clearTimeout(holdTimer); heldAction=false;
        holdTimer=setTimeout(function(){
          heldAction=true;
          suppressClickUntil=Date.now()+1000;
          toggleChannelFav(item,row,favBtn);
        },2000);
      }
      function cancelHold(){clearTimeout(holdTimer);}
      row.onmousedown=startHold; row.onmouseup=cancelHold; row.onmouseleave=cancelHold;
      row.ontouchstart=startHold; row.ontouchend=cancelHold; row.ontouchcancel=cancelHold;
      row.onclick=function(e){
        if(heldAction || Date.now()<suppressClickUntil){
          heldAction=false;
          if(e){e.preventDefault();e.stopPropagation();}
          return;
        }
        if(selected!==row || selectedItem!==item){
          selectChannel(row,item);
          okConfirmed=true;
          return;
        }
        if(!okConfirmed){
          okConfirmed=true;
          return;
        }
        if(playButton)playButton.click();
        else openFullscreen(item,{muted:muted,items:items,programs:[]});
      };
      row.onkeydown=function(e){
        var k=e.which||e.keyCode;
        if(k===13){
          if(e.repeat){e.preventDefault();return;}
          startHold();
          return;
        }
        cancelHold();
        var prevWrap=wrap.previousElementSibling, nextWrap=wrap.nextElementSibling;
        var dest=k===38?(prevWrap?prevWrap.querySelector('.card'):null):k===40?(nextWrap?nextWrap.querySelector('.card'):null):null;
        if(k===39){dest=favBtn;}
        if(k===37)dest=parent.parentNode.querySelector('.category-option[aria-pressed=true]');
        if(!dest && k===38)dest=parent.parentNode.querySelector('.channel-search input');
        if(dest){e.preventDefault();e.stopPropagation();dest.focus();}
      };
      favBtn.onkeydown=function(e){
        var k=e.which||e.keyCode;
        var prevWrap=wrap.previousElementSibling, nextWrap=wrap.nextElementSibling;
        var dest=k===37?row:(k===39?(selectChannel(row,item),playButton):(k===38?(prevWrap?prevWrap.querySelector('.channel-fav-btn'):null):(k===40?(nextWrap?nextWrap.querySelector('.channel-fav-btn'):null):null)));
        if(dest){e.preventDefault();e.stopPropagation();dest.focus();}
      };
      row.onkeyup=function(e){
        if((e.which||e.keyCode)===13){
          cancelHold();
          if(heldAction || Date.now()<suppressClickUntil){
            e.preventDefault();e.stopPropagation();
          }
        }
      };
      row.onfocus=function(){
        clearTimeout(delay);
        delay=setTimeout(function(){if(document.activeElement===row)selectChannel(row,item);},350);
      };
      rowElements.push({row:row,item:item});
    });
    if(rowElements.length){
      selectChannel(rowElements[0].row,rowElements[0].item);
    }
  }
  function catalogPage(p,kind,initialQuery,initialCategory,categoryOnly) {
    var query=initialQuery||'', selected=initialCategory?String(initialCategory.id):'', offset=0,limit=24,sort=kind==='live'?'name':'recent',seq=0;
    var openingCategory=kind!=='live' && !selected && !query && !categoryOnly;
    var top=heading(p,kindNames[kind],query?'Resultados para “'+query+'”':''),totalLabel=add(top,'span','muted');
    var filters=add(p,'div','filters'),cats=add(filters,'div'),notice=add(p,'p','muted'),out=add(p,'div'),picker,categoryList=[];
    var rail,categoryError;
    if(kind==='live'){
      p.classList.add('live-board');top.querySelector('h1').textContent='Todos os canais';
      rail=add(p,'aside','category-rail live-categories');rail.setAttribute('aria-label','Categorias de TV');add(rail,'h2','','TV ao vivo');
      var onAirGroups=[{id:'',name:'Todos os canais'},{id:'favorites',name:'★ Favoritos'},{id:'history',name:'Histórico'}];
    }else{
      p.classList.add('catalog-layout');
      top.querySelector('h1').textContent=kind==='series'?'Todas as séries':'Todos os filmes';
      rail=add(p,'aside','category-rail');rail.setAttribute('aria-label','Categorias do catálogo');
      add(rail,'h2','','Categorias');
    }
    var sortInput=select(filters,'Ordenação',[{id:'recent',name:'Mais recentes'},{id:'name',name:'Título'}],sort);
    sortInput.onchange=function(){sort=sortInput.value;offset=0;load(false);};
    if(kind==='live'){
      var search=add(filters,'form','channel-search'),input=add(search,'input');
      input.type='search';input.placeholder='Buscar canal';input.setAttribute('aria-label','Buscar canal');input.value=query;input.maxLength=100;
      var submit=button('Buscar',null,'','Search');submit.type='submit';search.appendChild(submit);
      var typing;
      function searchChannels(){query=input.value.trim();offset=0;notice.textContent='';load(false);}
      search.onsubmit=function(e){e.preventDefault();clearTimeout(typing);searchChannels();input.blur();};
      input.oninput=function(){clearTimeout(typing);typing=setTimeout(function(){if(viewExists(p))searchChannels();},450);};
    }
    var catPromise=loadCats();
    filters.appendChild(button('Atualizar',function(){catalogReads=[];catPromise=loadCats();load(false);},'','RefreshCw'));
    function loadCats(){
      categoryError=null;
      return categoriesFor(kind).then(function(items){
        categoryList=items||[];clear(cats);
        picker=select(cats,'Categoria',(onAirGroups||[{id:'',name:'Todas as categorias'}]).concat(categoryList),selected);
        picker.onchange=function(){
          selected=picker.value;offset=0;notice.textContent='';load(false);
          if(kind!=='live' && selected)prepareCategoryIndex(kind);
        };
        if(rail){
          while(rail.children.length>1)rail.removeChild(rail.lastChild);
          (onAirGroups||[{id:'',name:'Todos'}]).concat(categoryList).forEach(function(cat){
            var entry=button(cat.name,function(){picker.value=String(cat.id);picker.onchange();},'category-option');
            entry.onkeydown=function(e){
              var k=e.which||e.keyCode,dest=k===38?entry.previousElementSibling:k===40?entry.nextElementSibling:null;
              if(k===39)dest=p.querySelector('.channel-list button,.cards button')||p.querySelector('.channel-search input');
              if(k===37)dest=navButtons[kind];
              if(dest && typeof dest.focus==='function' && /^(BUTTON|INPUT)$/.test(dest.tagName)){e.preventDefault();e.stopPropagation();dest.focus();}
            };
            entry.setAttribute('data-category',String(cat.id));rail.appendChild(entry);
          });
          markCategory();
          if(document.activeElement===navButtons[kind] && rail.offsetWidth)firstFocus(rail,rail.querySelector('[aria-pressed=true]'));
        }
        return categoryList;
      }).catch(function(e){categoryError=e;if(app.contains(cats))message(e.message);return [];});
    }
    function markCategory(){if(rail)Array.prototype.forEach.call(rail.querySelectorAll('button'),function(b){b.setAttribute('aria-pressed',String(b.getAttribute('data-category')===selected));});}
    function categoryName(){var cat=categoryList.filter(function(c){return String(c.id)===selected;})[0];return cat?cat.name:(initialCategory && String(initialCategory.id)===selected?initialCategory.name:'');}
    function load(move){
      var run=++seq;markCategory();
      var reqLimit=(kind==='live' && selected && selected!=='favorites' && selected!=='history')?500:limit;
      var retain=kind!=='live' && !query && !move && !!out.querySelector('.card');
      var targetName=selected?categoryName():(kind==='movie'?'Todos os filmes':'Todas as séries');
      if(kind!=='live' && !openingCategory)top.querySelector('h1').textContent=targetName;
      if(retain)notice.textContent=selected?'Carregando '+targetName+'… Exibindo a seleção anterior.':'Carregando o catálogo completo. Os títulos abaixo já estão disponíveis.';
      else loading(out);
      totalLabel.textContent='';
      if(move && app.contains(p))firstFocus(filters);
      function active(){return run===seq && boot.authenticated && viewExists(p);}
      function render(d){
        if(!active())return;
        var previousFocus=out.contains(document.activeElement)?document.activeElement.getAttribute('aria-label'):null;
        clear(out);var items=d.items||[],name=selected?categoryName():'';
        if(retain && notice.textContent.indexOf('Carregando')===0)notice.textContent='';
        if(kind!=='live')top.querySelector('h1').textContent=name || (kind==='movie'?'Todos os filmes':'Todas as séries');
        var count=Number(d.total), noun=kind==='live'?(count===1?'canal':'canais'):(count===1?'título':'títulos');
        totalLabel.textContent=count+' '+noun+(name?' em '+name:'');
        if(d.stale)notice.textContent='O provedor demorou. Exibindo o último catálogo disponível.';
        if(kind==='live'){
          var group=rail.querySelector('button[aria-pressed=true]');top.querySelector('h1').textContent=group?group.textContent:'Todos os canais';
          if(!items.length)add(out,'p','status','Nenhum canal nesta seleção.');
          channelList(out,items,offset,p);
        }else if(items.length)cards(out,items);else add(out,'p','status','Nenhum resultado para esta seleção.');
        pager(out,offset,d.total,reqLimit,function(next){offset=next;load(true);});
        if(previousFocus && !move && view && view.node===p){
          var tiles=Array.prototype.slice.call(out.querySelectorAll('.card'));
          firstFocus(out,tiles.filter(function(tile){return tile.getAttribute('aria-label')===previousFocus;})[0]||tiles[0]);
        }
        if(move&&app.contains(p)){firstFocus(out);area.scrollTop=0;}
      }
      function fallback(e){
        if(!active())return;
        if(selected || !categoryFailure(e))throw e;
        return catPromise.then(function(list){
          if(!list.length)throw e;
          notice.textContent='A consulta a todas as categorias falhou. Procurando uma categoria disponível…';
          return firstCategory(kind,list,query,limit,sort,active,function(c,i,n){
            if(active())notice.textContent='Consultando '+c.name+' ('+i+' de '+n+')…';
          });
        }).then(function(result){
          if(!active())return;
          if(!result){clear(out);notice.textContent=query?'Nenhum resultado nas categorias consultadas para “'+query+'”.':'As categorias retornadas não têm títulos disponíveis.';return;}
          selected=String(result.category.id);offset=0;if(picker)picker.value=selected;markCategory();
          notice.textContent='A consulta a todas as categorias falhou. Exibindo '+result.category.name+(query?' para “'+query+'”':'')+'. Escolha outra categoria para continuar.';
          render(result.data);
        });
      }
      var task;
      if(openingCategory){
        openingCategory=false;
        catPromise.then(function(list){
          if(!active())return null;
          if(categoryError)throw categoryError;
          if(!list.length)return catalogRequest(kind,'','',0,limit,sort).then(function(data){return {category:null,data:data};});
          return firstCategory(kind,list,'',limit,sort,active);
        }).then(function(result){
          if(!active())return;
          if(!result){render({items:[],total:0});return;}
          if(result.category){
            selected=String(result.category.id);if(picker)picker.value=selected;markCategory();
            if(document.activeElement===rail.querySelector('button[data-category=""]'))firstFocus(rail,rail.querySelector('[aria-pressed=true]'));
          }
          render(result.data);
        }).catch(function(e){if(active())problem(out,e,function(){openingCategory=true;catPromise=loadCats();load(false);});});
        return;
      }
      if(kind==='live' && (selected==='favorites'||selected==='history')){
        var personal=(library[selected]||[]).filter(function(item){return item.kind==='live' && (!query || item.name.toLowerCase().indexOf(query.toLowerCase())!==-1);});
        render({items:personal.slice(offset,offset+limit),total:personal.length});return;
      }
      if(categoryOnly){categoryOnly=false;task=Promise.resolve().then(function(){return fallback(new Error('Consulta global indisponível.'));});}
      else task=catalogRequest(kind,selected,query,offset,reqLimit,sort).then(render,fallback);
      task.catch(function(e){
        if(!active())return;
        if(retain){
          notice.textContent='Não foi possível carregar '+targetName+'. Exibindo a seleção anterior. ';
          notice.appendChild(button('Tentar novamente',function(){load(false);}));
        }else{notice.textContent='';problem(out,e,function(){load(false);});}
      });
    }
    load(false);
  }
  function sportsPage(p){
    p.classList.add('live-board');
    var top=heading(p,'Jogos em Destaque','Transmissões esportivas e jogos ao vivo da sua lista'),totalLabel=add(top,'span','muted');
    var filters=add(p,'div','filters'),out=add(p,'div'),seq=0,selected='',sportCats=[],offset=0,limit=24;
    var rail=add(p,'aside','category-rail live-categories');rail.setAttribute('aria-label','Categorias de Jogos');add(rail,'h2','','Jogos em Destaque');
    filters.appendChild(button('Atualizar',function(){catalogReads=[];loadAll();},'','RefreshCw'));
    var sportRegex=/esporte|sport|futebol|jogo|premiere|espn|sportv|caze|cazé|tnt|combate|ufc|nba|nfl|dazn|paramount|prime|max|copa|campeonato|brasileir|libertadores|champions|liga|band\s*sports|fox|nosso\s*futebol|goat|f1|formula/i;
    function markCat(){
      Array.prototype.forEach.call(rail.querySelectorAll('button'),function(b){
        b.setAttribute('aria-pressed',String(b.getAttribute('data-category')===selected));
      });
    }
    function loadCategory(move){
      var run=++seq; markCat(); loading(out); totalLabel.textContent='';
      if(p.stopMedia)p.stopMedia();
      function active(){return run===seq && boot.authenticated && viewExists(p);}
      if(selected==='__all__'){
        var tasks=sportCats.slice(0,8).map(function(c){
          return catalogRequest('live',c.id,'',0,60,'name').then(function(d){return d.items||[];},function(){return [];});
        });
        Promise.all(tasks).then(function(lists){
          if(!active())return;
          var all=[],seen={};
          lists.forEach(function(arr){arr.forEach(function(it){if(!seen[it.id]){seen[it.id]=true;all.push(it);}});});
          clear(out);
          top.querySelector('h1').textContent='Todos os Jogos';
          totalLabel.textContent=all.length+(all.length===1?' canal':' canais');
          if(!all.length){add(out,'p','status','Nenhum canal ou jogo esportivo encontrado na sua lista.');return;}
          var pageItems=all.slice(offset,offset+limit);
          channelList(out,pageItems,offset,p);
          pager(out,offset,all.length,limit,function(next){offset=next;loadCategory(true);});
          if(move&&app.contains(p)){firstFocus(out);area.scrollTop=0;}
        }).catch(function(e){if(active())problem(out,e,function(){loadCategory(false);});});
        return;
      }
      catalogRequest('live',selected,'',offset,selected?500:limit,'name').then(function(d){
        if(!active())return;
        clear(out);
        var items=d.items||[];
        if(selected===''){items=items.filter(function(it){return sportRegex.test((it.name||'')+' '+(it.category||''));});}
        var activeBtn=rail.querySelector('button[aria-pressed=true]');
        top.querySelector('h1').textContent=activeBtn?activeBtn.textContent:'Jogos em Destaque';
        var totalCount=selected===''?items.length:Number(d.total||items.length);
        totalLabel.textContent=totalCount+(totalCount===1?' canal':' canais');
        if(!items.length){add(out,'p','status','Nenhum canal ou jogo esportivo nesta categoria.');return;}
        channelList(out,items,offset,p);
        if(selected==='')pager(out,offset,totalCount,limit,function(next){offset=next;loadCategory(true);});
        if(move&&app.contains(p)){firstFocus(out);area.scrollTop=0;}
      }).catch(function(e){if(active())problem(out,e,function(){loadCategory(false);});});
    }
    function loadAll(){
      loading(out);
      categoriesFor('live').then(function(cats){
        if(!viewExists(p))return;
        sportCats=(cats||[]).filter(function(c){return sportRegex.test(c.name||'');});
        while(rail.children.length>1)rail.removeChild(rail.lastChild);
        var groups=sportCats.length?[{id:'__all__',name:'Todos os Jogos'}].concat(sportCats):[{id:'',name:'Esportes (Geral)'}];
        selected=groups[0].id; offset=0;
        groups.forEach(function(cat){
          var entry=button(cat.name,function(){selected=String(cat.id);offset=0;loadCategory(false);},'category-option');
          entry.onkeydown=function(e){
            var k=e.which||e.keyCode,dest=k===38?entry.previousElementSibling:k===40?entry.nextElementSibling:null;
            if(k===39)dest=p.querySelector('.channel-list button');
            if(k===37)dest=navButtons.sports;
            if(dest && typeof dest.focus==='function'){e.preventDefault();e.stopPropagation();dest.focus();}
          };
          entry.setAttribute('data-category',String(cat.id)); rail.appendChild(entry);
        });
        loadCategory(false);
      }).catch(function(e){if(viewExists(p))problem(out,e,loadAll);});
    }
    loadAll();
  }
  var youtubeReady;
  function loadYouTube(){
    if(window.YT && YT.Player)return Promise.resolve();
    if(!youtubeReady)youtubeReady=new Promise(function(resolve,reject){
      var script=el('script'),timer=setTimeout(fail,12000);
      function fail(){clearTimeout(timer);youtubeReady=null;reject(new Error('YouTube indisponível.'));}
      window.onYouTubeIframeAPIReady=function(){clearTimeout(timer);resolve();};
      script.onerror=fail;script.src='https://www.youtube.com/iframe_api';document.head.appendChild(script);
    });
    return youtubeReady;
  }
  function servicesPage(p,kind){
    var music=kind==='music',key=account+':'+kind,state=stored(key)||{favorites:[],history:[],later:[]};
    var categories=['Em alta','Notícias','Música','Infantil','Games','Esportes','Tecnologia'];
    var queries=['vídeos populares Brasil','SBT News notícias Brasil','música Brasil lançamentos','desenhos infantis','games Brasil','esportes Brasil hoje','tecnologia Brasil'];
    var seq=0,current=[],index=0,shuffle=false,repeat=false,track=null,mode='songs';
    p.classList.add('service-page',music?'music-page':'videos-page');
    var top=add(p,'div','service-top'),brand=add(top,'strong','service-brand');
    brand.appendChild(icon(music?'Music':'Youtube'));add(brand,'span','',music?'Spotify':'YouTube');
    if(music)add(brand,'b','','Música');
    var form=add(top,'form','service-search'),q=add(form,'input');q.type='search';q.maxLength=180;
    q.placeholder=music?'Buscar músicas, álbuns ou artistas':'Buscar vídeos, canais ou temas...';q.setAttribute('aria-label',q.placeholder);
    var submit=button('Buscar',null);submit.type='submit';form.appendChild(submit);
    top.appendChild(button('Início',function(){route('home');},'','Home'));
    if(music)top.appendChild(button('Voltar',back,'','ChevronLeft'));
    var tabs=add(p,'div','service-tabs'),out=add(p,'div','service-results'),foot=add(p,'div','service-foot');
    var audio,now,progress,clock,playToggle,videoPane,videoPlayer,tick,selection=0;
    var useVideo=music && !!(boot.services||{}).youtube,videoActive=false,muted=false;
    state.playlists=state.playlists||[];
    function stopTrack(){
      selection++;clearInterval(tick);
      if(audio){audio.pause();audio.removeAttribute('src');audio.load();}
      if(videoPlayer){videoPlayer.destroy();videoPlayer=null;}
      if(videoPane){clear(videoPane);videoPane.hidden=true;art.hidden=false;}
      videoActive=false;
    }
    var wide=false,hideMusic,expand,reduce,art,stage,openedFull=false;
    function revealMusic(){
      if(!wide)return;
      clearTimeout(hideMusic);p.classList.remove('music-idle');
      hideMusic=setTimeout(function(){
        if(wide && !dialogs.firstChild && (videoActive ? videoPlayer && videoPlayer.getPlayerState && videoPlayer.getPlayerState()===1 : !audio.paused))
          p.classList.add('music-idle');
      },4200);
    }
    function sizeMusic(on){
      if(on && !track)return;
      wide=on;clearTimeout(hideMusic);p.classList.remove('music-idle');
      p.classList.toggle('music-wide',on);
      if(on){
        openedFull=!msx && !document.fullscreenElement && !!document.documentElement.requestFullscreen;
        if(openedFull)try{
          var result=document.documentElement.requestFullscreen();
          if(result && result.catch)result.catch(function(){openedFull=false;});
        }catch(ignore){openedFull=false;}
        playToggle.focus();revealMusic();
      }else{
        if(openedFull && document.fullscreenElement && document.exitFullscreen)document.exitFullscreen();
        openedFull=false;if(expand && p.isConnected)expand.focus();
      }
    }
    function fullChanged(){if(wide && openedFull && !document.fullscreenElement)sizeMusic(false);}
    p.reduceMusic=function(){if(!wide)return false;sizeMusic(false);return true;};
    p.musicKey=function(k,e){
      if(!wide || dialogs.firstChild)return false;
      revealMusic();
      if(k===179 || k===10252 || k===32 || k===415 || k===19){
        var playing=videoActive ? videoPlayer && videoPlayer.getPlayerState && videoPlayer.getPlayerState()===1 : !audio.paused;
        if(!e.repeat && !(k===415 && playing) && !(k===19 && !playing))playToggle.click();return true;
      }
      if(k===176 || k===177){if(!e.repeat)skip(k===177?-1:1);return true;}
      return false;
    };
    p.stopMedia=function(){
      if(wide)sizeMusic(false);
      document.removeEventListener('fullscreenchange',fullChanged);
      stopTrack();
    };
    function playlistButton(parent,t){
      parent.appendChild(button('Adicionar à playlist',function(){
        modal('Minhas playlists',function(box){
          var field=add(box,'input');field.placeholder='Nome da nova playlist';field.maxLength=60;
          function save(list){
            list.items=list.items.filter(function(x){return x.id!==t.id;});list.items.push(t);
            persist(key,state);dismiss();message('Salvo em '+list.name);
          }
          box.appendChild(button('Criar e adicionar',function(){
            var name=field.value.trim();if(!name){field.focus();return;}
            var list={name:name,items:[]};state.playlists.push(list);save(list);
          }));
          state.playlists.forEach(function(list){box.appendChild(button(list.name,function(){save(list);}));});
          box.appendChild(button('Voltar',dismiss));
        });
      }));
    }
    function store(bucket,t){
      state[bucket]=[t].concat(state[bucket].filter(function(x){return x.id!==t.id;})).slice(0,120);persist(key,state);
    }
    function external(parent,label,url){
      var a=add(parent,'a','control-link',label);a.href=url;a.target='_blank';a.rel='noopener noreferrer';
    }
    function toggle(parent,bucket,t,off,on){
      function has(){return state[bucket].some(function(x){return x.id===t.id;});}
      var b=button(has()?on:off,function(){
        if(has()){state[bucket]=state[bucket].filter(function(x){return x.id!==t.id;});persist(key,state);}
        else store(bucket,t);
        b.lastChild.textContent=has()?on:off;b.setAttribute('aria-pressed',String(has()));
      });parent.appendChild(b);
    }
    function watch(t){
      stopTrack();track=null;store('history',t);
      modal(t.title,function(box){
        box.classList.add('service-player');
        var controls=add(box,'div','actions');
        controls.appendChild(button('Voltar',back,'','ChevronLeft'));
        var enlarge=button('Tela cheia',function(){
          var full=box.classList.toggle('expanded-player');
          enlarge.lastChild.textContent=full?'Reduzir':'Tela cheia';enlarge.focus();
        },'embed-size','Fullscreen');
        controls.appendChild(enlarge);
        toggle(controls,'favorites',t,'Favoritar','Remover dos favoritos');
        toggle(controls,'later',t,music?'Adicionar à fila':'Assistir mais tarde','Remover da lista');
        if(music)playlistButton(controls,t);
        var yt=t.type==='youtube',frame=add(box,'iframe');
        frame.title=t.title;frame.allow='autoplay; encrypted-media; fullscreen; picture-in-picture';frame.allowFullscreen=true;
        frame.referrerPolicy='strict-origin-when-cross-origin';
        frame.src=yt?'https://www.youtube.com/embed/'+t.id+'?autoplay=1&playsinline=1&rel=0&enablejsapi=1&origin='+encodeURIComponent(location.origin):'https://open.spotify.com/embed/'+t.type+'/'+t.id;
        if(yt){
          function command(name){frame.contentWindow.postMessage(JSON.stringify({event:'command',func:name,args:[]}),'https://www.youtube.com');}
          controls.appendChild(button('Reproduzir',function(){command('playVideo');}));
          controls.appendChild(button('Pausar',function(){command('pauseVideo');}));
        }
        external(box,yt?'Abrir no YouTube':'Abrir no Spotify',yt?'https://www.youtube.com/watch?v='+t.id:'https://open.spotify.com/'+t.type+'/'+t.id);
      });
    }
    function preview(t){
      stopTrack();now.textContent='Prévia · '+t.title+' · '+t.artist;
      audio.src=safeURL(t.url);audio.muted=muted;
      audio.play().catch(function(){if(track===t && !videoActive)message('Prévia indisponível neste aparelho.');});
    }
    function listen(t){
      stopTrack();track=t;store('history',t);now.textContent=t.title+' · '+t.artist;
      stage.hidden=false;clear(art);
      if(t.image)art.appendChild(picture(t.image,'',''));
      add(art,'strong','',t.title);add(art,'span','',t.artist||'');
      if(wide)revealMusic();else expand.focus();
      if(!useVideo){preview(t);return;}
      var request=selection;
      function fallback(){
        if(request!==selection)return;
        message('Vídeo indisponível. Tocando a prévia do Apple Music.');preview(t);
      }
      api('discover',{service:'youtube',query:t.artist+' '+t.title+' oficial'}).then(function(items){
        if(request!==selection)return;
        if(!items.length){fallback();return;}
        loadYouTube().then(function(){
          if(request!==selection)return;
          videoActive=true;videoPane.hidden=false;art.hidden=true;
          var mount=add(videoPane,'div');add(videoPane,'small','muted',items[0].title);
          videoPlayer=new YT.Player(mount,{videoId:items[0].id,playerVars:{autoplay:1,playsinline:1,rel:0},
            events:{
              onReady:function(e){if(request===selection){e.target.getIframe().tabIndex=-1;if(muted)e.target.mute();e.target.playVideo();}},
              onError:fallback,
              onStateChange:function(e){
                if(request!==selection)return;
                revealMusic();playToggle.lastChild.textContent=e.data===1?'Ⅱ  Pausar':'▶  Ouvir';
                if(e.data===0){if(repeat)e.target.playVideo();else if(shuffle||index+1<current.length)skip(1);}
              }
            }
          });
          tick=setInterval(function(){
            if(!videoPlayer || !videoPlayer.getDuration)return;
            var total=videoPlayer.getDuration()||0,pos=videoPlayer.getCurrentTime()||0;
            clock.textContent=time(pos);duration.textContent=time(total);progress.value=total?1000*pos/total:0;
          },500);
        }).catch(fallback);
      }).catch(fallback);
    }
    function choose(items,i){
      current=items;index=i;var t=items[i];
      if(t.type==='preview')listen(t);else watch(t);
    }
    function skip(step){
      if(!current.length)return;
      choose(current,shuffle?Math.floor(Math.random()*current.length):(index+step+current.length)%current.length);
    }
    function section(parent,title,items,action,expand){
      var group=add(parent,'section','service-group'),line=add(group,'div','service-heading');add(line,'h2','',title);
      if(music && items.length>5 && !expand)line.appendChild(button('Ver todas ›',function(){show(title,items,action);}));
      var row=add(group,'div','service-grid'+(expand?' expanded':''));
      if(!items.length)add(row,'p','muted','Nenhum item nesta lista.');
      items.forEach(function(t,i){
        var b=button('',function(){
          if(action)action(t);
          else if(music && track===t && !wide)sizeMusic(true);
          else choose(items,i);
        },'service-item');clear(b);
        if(t.image)b.appendChild(picture(t.image,'',''));else b.appendChild(icon('Play'));
        var copy=add(b,'div');add(copy,'strong','',t.title);add(copy,'small','',[t.artist,t.duration].filter(Boolean).join(' · '));
        if(music)b.appendChild(icon('Play'));row.appendChild(b);
      });
      return row;
    }
    function show(title,items,action){seq++;clear(out);out.scrollTop=0;firstFocus(section(out,title,items,action,true));}
    function library(){
      seq++;clear(out);
      state.playlists.forEach(function(list){section(out,list.name,list.items);});
      section(out,'Favoritos',state.favorites);section(out,'Histórico',state.history);section(out,'Fila',state.later);firstFocus(out);
    }
    function error(slot,e,text,service){
      problem(slot,e);
      external(slot,service==='music'?'Pesquisar no Spotify':'Pesquisar no YouTube',(service==='music'?'https://open.spotify.com/search/':'https://www.youtube.com/results?search_query=')+encodeURIComponent(text));
    }
    function videoHome(selected){
      var run=++seq;clear(out);out.scrollTop=0;
      Array.prototype.forEach.call(tabs.children,function(b,i){b.setAttribute('aria-pressed',String(i===selected));});
      categories.slice(selected,selected+3).forEach(function(title,i){
        var slot=add(out,'div');loading(slot);
        api('discover',{service:'youtube',query:queries[selected+i]}).then(function(items){
          if(items.length || run!==seq)return items;
          return api('discover',{service:'youtube',query:title+' Brasil'});
        }).then(function(items){
          if(run!==seq)return;clear(slot);section(slot,title,items);
        }).catch(function(e){if(run===seq)error(slot,e,queries[selected+i],'youtube');});
      });
    }
    function distinct(items,field){
      var seen={},rows=[];
      items.forEach(function(t){var value=t[field];if(value && !seen[value]){seen[value]=true;rows.push({title:value,artist:field==='artist'?'Artista':t.artist,image:t.image});}});
      return rows;
    }
    function byName(t){q.value=t.title;mode='songs';search();}
    function musicHome(){
      var run=++seq;clear(out);loading(out);
      api('discover',{service:'music',query:'sertanejo'}).then(function(items){
        if(run!==seq)return;
        clear(out);section(out,'Músicas em destaque',items);section(out,'Artistas para descobrir',distinct(items,'artist'),byName);
        section(out,'Explore álbuns',distinct(items,'album'),byName);
        if(!track)current=items;
      }).catch(function(e){if(run===seq)error(out,e,'Brasil','music');});
    }
    function search(){
      var text=q.value.trim(),run=++seq;
      if(!text){q.focus();return;}
      var yt=text.match(/^(?:https?:\/\/)?(?:(?:www\.|m\.|music\.)?youtube\.com\/(?:watch\?(?:[^#]*&)?v=|shorts\/|embed\/|live\/)|youtu\.be\/)([\w-]{11})(?:[?&#/]|$)/i);
      var sp=text.match(/^https?:\/\/open\.spotify\.com\/(?:intl-[a-z-]+\/)?(track|album|playlist|episode|show|artist)\/([a-zA-Z0-9]{22})(?:[?&#/]|$)/);
      if(yt){watch({id:yt[1],type:'youtube',title:'YouTube · '+yt[1],image:'https://i.ytimg.com/vi/'+yt[1]+'/mqdefault.jpg'});return;}
      if(music && sp){watch({id:sp[2],type:sp[1],title:'Spotify · '+sp[1]});return;}
      loading(out);
      api('discover',{service:kind,query:text}).then(function(items){
        if(seq!==run)return;
        if(music && mode==='albums')show('Álbuns',distinct(items,'album'),byName);
        else show('Resultados',items);
      }).catch(function(e){if(seq===run)error(out,e,text,kind);});
    }
    form.onsubmit=function(e){e.preventDefault();search();};
    if(!music){
      categories.forEach(function(label,i){tabs.appendChild(button(label,function(){videoHome(i);}));});
      foot.appendChild(button('Favoritos',function(){show('Favoritos',state.favorites);},'','Heart'));
      foot.appendChild(button('Assistir mais tarde',function(){show('Assistir mais tarde',state.later);}));
      foot.appendChild(button('Histórico',function(){show('Histórico',state.history);}));
      foot.appendChild(button('Categorias',function(){videoHome(0);firstFocus(tabs);}));
      videoHome(0);firstFocus(tabs);return;
    }
    tabs.appendChild(button('Músicas',function(){mode='songs';musicHome();},'','Music'));
    tabs.appendChild(button('Álbuns',function(){mode='albums';if(!q.value)q.value='Brasil';search();},'','Layers'));
    tabs.appendChild(button('Biblioteca',library,'','Heart'));
    tabs.appendChild(button('Fila',function(){show('Fila',state.later);},'','ListFilter'));
    add(tabs,'small','muted',useVideo?'Vídeos do YouTube · Cole um link do Spotify para abrir o player':'Prévias do Apple Music · Cole um link do Spotify para abrir o player');
    var body=el('div','music-body');p.insertBefore(body,out);body.appendChild(out);
    stage=add(body,'div','music-stage');stage.hidden=true;
    expand=button('Tela cheia',function(){sizeMusic(true);},'music-expand','Fullscreen');
    stage.appendChild(expand);
    videoPane=add(stage,'div','music-video');videoPane.hidden=true;
    art=add(stage,'div','music-art');
    document.addEventListener('fullscreenchange',fullChanged);
    p.addEventListener('mousemove',revealMusic);
    p.addEventListener('touchstart',revealMusic);
    p.addEventListener('focusin',revealMusic);
    var wake=add(p,'div','music-wake');
    wake.onclick=revealMusic;
    audio=add(foot,'audio');audio.preload='none';
    var bar=add(foot,'div','transport');now=add(bar,'strong','','Escolha uma música');
    function control(label,glyph,fn,symbol){
      var b=button(glyph,fn,'',symbol);b.title=label;b.setAttribute('aria-label',label);bar.appendChild(b);return b;
    }
    reduce=button('Reduzir',function(){sizeMusic(false);},'music-reduce','Fullscreen');
    bar.insertBefore(reduce,now);
    control('Aleatório','',function(){shuffle=!shuffle;this.setAttribute('aria-pressed',String(shuffle));},'Shuffle');
    control('Anterior','',function(){skip(-1);},'Previous');
    playToggle=control('Ouvir ou pausar','▶  Ouvir',function(){
      if(!track){if(current.length)choose(current,0);return;}
      if(videoActive){if(videoPlayer && videoPlayer.getPlayerState){if(videoPlayer.getPlayerState()===1)videoPlayer.pauseVideo();else videoPlayer.playVideo();}return;}
      if(audio.paused)audio.play().catch(function(){message('Prévia indisponível.');});else audio.pause();
    });
    control('Próxima','',function(){skip(1);},'Next');
    control('Repetir','',function(){repeat=!repeat;audio.loop=repeat;this.setAttribute('aria-pressed',String(repeat));},'Repeat');
    control('Opções da música','•••',function(){
      if(!track){message('Escolha uma música.');return;}
      modal(track.title,function(box){
        var actions=add(box,'div','actions');actions.appendChild(button('Voltar',dismiss));
        toggle(actions,'favorites',track,'Favoritar','Remover dos favoritos');toggle(actions,'later',track,'Adicionar à fila','Remover da fila');
        playlistButton(actions,track);
        actions.appendChild(button('Ouvir prévia',function(){dismiss();preview(track);}));
        external(box,'Apple Music',safeURL(track.store));external(box,'Spotify','https://open.spotify.com/search/'+encodeURIComponent(track.artist+' '+track.title));
        if((boot.services||{}).youtube)actions.appendChild(button('Vídeos da música',function(){
          dismiss();var text=track.artist+' '+track.title;loading(out);var run=++seq;
          api('discover',{service:'youtube',query:text}).then(function(items){if(seq===run)show('Vídeos',items);}).catch(function(e){if(seq===run)error(out,e,text,'youtube');});
        }));
      });
    });
    control('Som','',function(){muted=!muted;this.firstChild.src='assets/icons/'+(muted?'VolumeOff':'Volume2')+'.svg';audio.muted=muted;if(videoPlayer && videoPlayer.mute){if(muted)videoPlayer.mute();else videoPlayer.unMute();}this.setAttribute('aria-pressed',String(muted));},'Volume2');
    var timeline=add(foot,'div','timeline');clock=add(timeline,'span','','0:00');
    progress=add(timeline,'input');progress.type='range';progress.min=0;progress.max=1000;progress.value=0;progress.setAttribute('aria-label','Posição');
    var duration=add(timeline,'span','','0:00');
    function time(n){return Math.floor(n/60)+':'+('0'+Math.floor(n%60)).slice(-2);}
    progress.oninput=function(){if(videoActive && videoPlayer && videoPlayer.seekTo){videoPlayer.seekTo(videoPlayer.getDuration()*progress.value/1000,true);return;}if(isFinite(audio.duration))audio.currentTime=audio.duration*progress.value/1000;};
    audio.ontimeupdate=function(){if(videoActive)return;clock.textContent=time(audio.currentTime);duration.textContent=time(audio.duration||0);progress.value=audio.duration?1000*audio.currentTime/audio.duration:0;};
    audio.onplay=function(){revealMusic();playToggle.lastChild.textContent='Ⅱ  Pausar';};
    audio.onpause=function(){revealMusic();playToggle.lastChild.textContent='▶  Ouvir';};
    audio.onended=function(){if(p.isConnected && (shuffle || index+1<current.length))skip(1);};
    musicHome();firstFocus(tabs);
  }

  function searchPage(p, initialQuery) {
    heading(p,'Pesquisar');var form=add(p,'form','search-box'), q=add(form,'input');q.type='search';q.placeholder='Filmes, séries ou canais';q.setAttribute('aria-label','Pesquisar no catálogo');q.maxLength=100;
    if(initialQuery)q.value=initialQuery;
    var submit=button('Buscar',null,'primary','Search');submit.type='submit';form.appendChild(submit);
    var out=add(p,'div'), seq=0;firstFocus(form,q);
    var timer,lastQuery=null;
    q.oninput=function(){
      clearTimeout(timer);
      var text=q.value.trim();
      if(text!==lastQuery){seq++;clear(out);lastQuery=null;}
      if(text.length>=2)timer=setTimeout(function(){if(viewExists(p))search();},400);
    };
    form.onsubmit=function(e){e.preventDefault();clearTimeout(timer);search();};
    if(initialQuery && initialQuery.trim().length>=2){setTimeout(function(){if(viewExists(p))search();},30);}
    function search(){
      var text=q.value.trim();
      if(lastQuery===text)return;
      lastQuery=text;
      var run=++seq;
      clear(out);if(text.length<2){add(out,'p','status','Digite pelo menos duas letras.');return;}
      ['movie','series','live'].forEach(function(kind){
        var slot=add(out,'section','row'), label=kindNames[kind];
        var preview=knownTitles(kind,text);
        if(preview.length)row(slot,label+' · já carregados',preview);
        add(slot,'p','status','Consultando '+label.toLowerCase()+'…');
        var searchParams={kind:kind,categoryId:'',query:text,offset:0,limit:6,sort:'name',readyOnly:1};
        api('catalog',searchParams).then(function(d){
          if(!d.preparing)return d;
          if(seq!==run || !viewExists(p))return {items:[]};
          if(d.items.length)preview=d.items;
          clear(slot);
          if(preview.length)row(slot,label+' · já carregados',preview);
          add(slot,'p','status','Atualizando a busca completa…');
          slot.appendChild(button('Buscar por categoria',function(){push(function(n){catalogPage(n,kind,text,null,true);});},'','Search'));
          return prepareCategoryIndex(kind).then(function(ok){
            if(!ok)throw new Error('O provedor ainda não entregou a lista completa.');
            if(seq!==run || !viewExists(p))return {items:[]};
            return catalogRequest(kind,'',text,0,6,'name');
          });
        }).then(function(d){
          if(run!==seq || !viewExists(p))return;
          if(slot.contains(document.activeElement)){
            var status=slot.querySelector('.status');
            if(status)status.textContent='Busca atualizada. Selecione Buscar para ver todos os resultados.';
            lastQuery=null;return;
          }
          clear(slot);
          if(!d.items.length){add(slot,'p','status','Nenhum resultado em '+label.toLowerCase()+'.');return;}
          row(slot,label+' · '+d.total,d.items,function(){push(function(n){catalogPage(n,kind,text);});});
        }).catch(function(err){
          if(run!==seq || !viewExists(p))return;lastQuery=null;
          if(slot.contains(document.activeElement)){
            var status=slot.querySelector('.status');
            if(status)status.textContent='Busca parcial. '+err.message;
            return;
          }
          clear(slot);if(preview.length)row(slot,label+' · já carregados',preview);else add(slot,'h2','',label);
          add(slot,'p','error','Busca em todas as categorias indisponível. '+err.message);
          if(categoryFailure(err))slot.appendChild(button('Buscar por categoria',function(){push(function(n){catalogPage(n,kind,text,null,true);});},'','Search'));
        });
      });
    }
  }
  function openDetails(item) {
    push(function(p){
      p.classList.add('page-detail');
      var backButton=button('Voltar',back,'detail-back','ChevronLeft');p.appendChild(backButton);
      var hero=add(p,'section','hero');hero.style.marginTop='1rem';
      var initialArt=item.backdrop||item.image, art;
      if(safeURL(initialArt)){art=picture(initialArt,'','');hero.appendChild(art);}
      var copy=add(hero,'div','hero-copy');add(copy,'span','eyebrow',({movie:'Filme',series:'Série',live:'Canal ao vivo'})[item.kind]);
      add(copy,'h1','',cleanSeriesName(item.name)); var facts=add(copy,'div','small'), summary=add(copy,'p','summary');
      function info(t){
        facts.textContent=[t.year,Number(t.rating)>0?'★ '+Number(t.rating).toFixed(1):'',t.genre||t.category].filter(Boolean).join(' · ');
        summary.textContent=t.plot||''; var path=safeURL(t.backdrop||t.image);
        if(path){if(!art){art=picture(path,'','');hero.insertBefore(art,copy);}else if(art.src!==path)art.src=path;}
      }
      info(item); var actions=add(copy,'div','actions'), out=add(p,'section','panel');
      var series=item.kind==='series', queue=null, pending=false, target=item;
      var progress=series ? (library.history||[]).filter(function(ep){
        return ep.kind==='episode' && String(ep.seriesId)===String(item.id) && ep.position>0 && !ep.completed;
      })[0] : saved(item,'history');
      var primary=button(progress&&progress.position>0&&!progress.completed?'Continuar assistindo':'Assistir',function(){
        if(series && queue===null){pending=true;return;}
        if(target)play(target,queue);
      },'primary','Play');
      var activate=primary.onclick;primary.setAttribute('data-entry-focus','');actions.appendChild(primary);
      if(!series){
        if(progress&&progress.position>0&&!progress.completed)actions.appendChild(button('Do início',function(){play(item,null,true);},'','RefreshCw'));
      }
      actions.appendChild(starButton(item));
      function details(){
        if(item.kind==='live'){
          clear(out);add(out,'h2','','Programação');channelSchedule(add(out,'div'),item);return;
        }
        loading(out);api('details',{kind:item.kind,id:item.id}).then(function(d){
          clear(out); var enriched=d.item||{}, full={}; Object.keys(item).forEach(function(k){full[k]=item[k];});
          Object.keys(enriched).forEach(function(k){if(enriched[k])full[k]=enriched[k];});info(full);
          if(/^[A-Za-z0-9_-]{11}$/.test(full.trailer||'')&&!actions.querySelector('[data-trailer]')){
            var trailer=button('Trailer',function(){
              var url='https://www.youtube.com/watch?v='+full.trailer;
              modal('Trailer · '+item.name,function(box){
                add(box,'p','muted','Abra o trailer no YouTube deste aparelho ou use a câmera do celular.');
                qrCode(box,url,'QR Code do trailer');var a=add(box,'div','actions');
                var link=add(a,'a','control-link','Abrir YouTube');link.href=url;link.target='_blank';link.rel='noopener noreferrer';
                a.appendChild(button('Voltar',dismiss,'','ChevronLeft'));
              });
            },'','Play');trailer.setAttribute('data-trailer','');actions.appendChild(trailer);
          }
          if(series){
            primary.onclick=activate;primary.lastChild.textContent=progress?'Continuar assistindo':'Assistir';
            queue=episodeQueue(item,d.seasons||[]);
            target=queue.filter(function(ep){return progress && String(ep.id)===String(progress.id);})[0] || queue[0];
            if(!target){var focused=document.activeElement===primary;primary.lastChild.textContent='Sem episódios';primary.disabled=true;if(focused)firstFocus(actions);}
            else if(!progress || String(progress.id)!==String(target.id))primary.lastChild.textContent='Assistir';
            episodes(out,full,d.seasons||[],target);
            if(pending && target && view && view.node===p && document.activeElement===primary && !dialogs.firstChild)play(target,queue);
            pending=false;return;
          }
          if(full.director)add(copy,'p','credits','Direção · '+full.director);
          if(full.cast)add(copy,'p','credits','Elenco · '+full.cast);
          if(item.categoryId)catalogRequest('movie',item.categoryId,'',0,16,'recent').then(function(result){
            if(viewExists(p))row(out,'Mais como este',(result.items||[]).filter(function(t){return String(t.id)!==String(item.id);}));
          },function(){});
        }).catch(function(e){
          pending=false;problem(out,e,details);
          if(series){primary.onclick=details;primary.lastChild.textContent='Tentar novamente';}
        });
      }
      details();
    });
  }
  function cleanSeriesName(name){
    return String(name||'').replace(/(\(\d{4}\))(?:\s*\1)+\s*$/,'$1');
  }
  function episodeQueue(series,seasons){
    var all=[];seasons.forEach(function(s){(s.episodes||[]).forEach(function(ep){
      all.push({kind:'episode',id:ep.id,seriesId:series.id,seriesName:series.name,season:s.number,number:ep.number,episodeTitle:ep.name||'',still:ep.image||'',
        name:cleanSeriesName(series.name)+' · T'+s.number+' E'+ep.number,image:ep.image||series.image,
        extension:ep.extension,plot:ep.plot||'',duration:ep.duration||''});
    });});return all;
  }
  function episodes(out,series,seasons,target) {
    var head=add(out,'div','season-head');add(head,'h2','','Episódios');
    if(!seasons.length){add(out,'p','muted','Nenhum episódio disponível.');return;}
    var picker=select(head,'Temporada',seasons.map(function(s){return {id:s.number,name:'Temporada '+s.number};}),target?target.season:seasons[0].number);
    var count=add(head,'small',''),list=add(out,'div','episodes'),all=episodeQueue(series,seasons),offset=0;
    picker.setAttribute('aria-label','Temporada');
    function tile(ep){
      var title=ep.episodeTitle.trim(),prefix=cleanSeriesName(series.name).replace(/\s*\(\d{4}\)\s*$/,'').trim();
      if(prefix && title.toLowerCase().indexOf(prefix.toLowerCase())===0)title=title.slice(prefix.length);
      title=cleanSeriesName(title.trim()).replace(/^(?:\(\d{4}\)\s*)+/,'').replace(/^[\s:·|\-–—]+/,'').replace(/^(?:s\d+\s*e\d+|\d+x\d+|epis[oó]dio\s*\d+|ep\.?\s*\d+)\s*[:·|\-–—]*\s*/i,'');
      if(!title)title='Episódio '+ep.number;
      var b=el('button','episode-tile');b.type='button';b.onclick=function(){play(ep,all);};
      b.setAttribute('aria-label','E'+ep.number+' · '+title);
      var frame=add(b,'span','episode-frame'),urls=[ep.still===series.image?'':ep.still,series.backdrop,series.image].map(safeURL).filter(function(u,i,arr){return u && arr.indexOf(u)===i;});
      var art=picture('','episode-art','');frame.appendChild(art);
      function nextArt(){
        if(!urls.length){art.hidden=true;return;}
        var src=urls.shift();art.className='episode-art'+(src===safeURL(series.image)?' poster-fallback':'');art.src=src;
        var cover=frame.querySelector('.episode-cover');
        if(cover)frame.removeChild(cover);
        if(src===safeURL(series.backdrop) && safeURL(series.image) && series.image!==series.backdrop){
          cover=picture(series.image,'episode-cover','');cover.onerror=function(){this.hidden=true;};frame.appendChild(cover);
        }
      }
      art.onerror=nextArt;nextArt();
      add(frame,'span','episode-number','E'+ep.number);
      var playIcon=add(frame,'span','episode-play');playIcon.appendChild(icon('Play'));
      var dur=String(ep.duration||'').trim();
      if(/^\d+$/.test(dur))dur=Number(dur)>0?Math.ceil(Number(dur)/60)+' min':'';
      if(dur && !/^0+(:0+)*$/.test(dur))add(frame,'small','episode-length',dur);
      var old=saved(ep,'history');
      if(old && (old.completed || old.position>0 && old.duration>0)){
        var bar=add(frame,'span','episode-progress');add(bar,'span').style.width=(old.completed?100:Math.min(100,100*old.position/old.duration))+'%';
        if(old.completed)add(frame,'span','episode-seen','Visto');
      }
      add(b,'strong','episode-title',title);
      if(ep.plot)add(b,'span','episode-summary',ep.plot);
      return b;
    }
    function render(move,initial){
      var selected=all.filter(function(ep){return String(ep.season)===picker.value;});clear(list);
      if(initial && target)selected.some(function(ep,i){if(String(ep.id)!==String(target.id))return false;offset=Math.floor(i/24)*24;return true;});
      count.textContent=selected.length+(selected.length===1?' episódio':' episódios');
      var grid=add(list,'div','episode-grid');
      selected.slice(offset,offset+24).forEach(function(ep){grid.appendChild(tile(ep));});
      if(!selected.length)add(list,'p','muted','Temporada sem episódios.');
      pager(list,offset,selected.length,24,function(next){offset=next;render(true);});
      if(move)firstFocus(list);
    }
    picker.onchange=function(){offset=0;render(false);};render(false,true);
  }
  function resumeEpisode(item) {
    if(!item.seriesId){play(item);return;}
    var ticket=++playbackSerial, identity=account;
    api('details',{kind:'series',id:item.seriesId}).then(function(d){
      if(ticket!==playbackSerial||identity!==account)return;
      play(item,episodeQueue({id:item.seriesId,name:item.seriesName||d.item.name,image:item.image},d.seasons||[]));
    }).catch(function(){if(ticket===playbackSerial&&identity===account)play(item);});
  }
  function play(item,queue,restart,liveOptions) {
    var ticket=++playbackSerial, identity=account, progress=saved(item,'history');
    if(item.kind!=='live')message('Preparando reprodução…');
    else if(!window.MaxPlayer || !MaxPlayer.isOpen())message('Abrindo canal…');
    api('playback',{kind:item.kind,id:item.id,extension:item.extension||'',seriesId:item.seriesId||''}).then(function(source){
      if(ticket!==playbackSerial||identity!==account||!boot.authenticated)return;
      if(!window.MaxPlayer)throw new Error('O reprodutor não carregou. Reabra o portal.');
      message('');var next;
      if(queue&&prefs.autoplay){
        for(var i=0;i<queue.length-1;i++)if(String(queue[i].id)===String(item.id)){next=queue[i+1];break;}
      }
      var startAt=!restart&&progress&&!progress.completed?Math.max(0,Number(progress.position)||0):0;
      var current=compact(item);current.title=item.name;current.image=item.image||'';current.episode=item.number;
      if(prefs.quality && prefs.quality!=='AUTO'){
        var choices=source.alternatives||[], choice=choices.filter(function(x){return x.quality===prefs.quality;})[0];
        if(choice){var base={url:source.url,engine:source.engine,quality:'AUTO'};source.url=choice.url;source.engine=choice.engine;source.alternatives=[base].concat(choices.filter(function(x){return x!==choice;}));}
      }
      updateEntry('history',item,startAt,progress&&progress.duration,false);
      MaxPlayer.open({onDiagnostic:function(data){
        if(!source.report || account!==identity || !boot.authenticated)return;
        var req=new XMLHttpRequest();
        data.action='diagnostic';data.report=source.report;
        req.open('POST','api/index.php',true);req.timeout=5500;
        req.setRequestHeader('Content-Type','application/json');
        req.setRequestHeader('X-CSRF-Token',csrf);
        if(boot.revision)req.setRequestHeader('X-MX-Revision',boot.revision);
        req.send(JSON.stringify(data));
      },item:current,brand:(boot.branding||{}).appName,source:source,startAt:startAt,autoplayNext:!!next,
        liveOptions:liveOptions, favorite:item.kind==='live'?starButton(item):null,
        resolveChannel:function(other,done){
          api('playback',{kind:'live',id:other.id,extension:other.extension||''}).then(done,function(){done(null);});
        },
        onChannel:function(other){play(other,null,false,{items:liveOptions.items,muted:liveOptions.muted,programs:[],restore:liveOptions.restore});},
        fetchGuide:function(done){api('epg',{id:item.id}).then(done,function(){});},
        onProgress:function(pos,duration,done){if(account===identity&&library)updateEntry('history',item,pos,duration,done);},
        onEnded:next?function(){if(account===identity&&boot.authenticated)play(next,queue,true);}:null,
        onClose:function(){if(view&&(view.nav==='history'||view.nav==='home')&&!stack.length && account===identity && boot.authenticated)route(view.nav);}
      });
    }).catch(function(e){if(ticket===playbackSerial&&app.contains(area))message(e.message);});
  }
  function libraryPage(p,bucket){
    var offset=0,top=heading(p,bucket==='favorites'?'Meus favoritos':'Histórico'),out=add(p,'div');
    function render(move) {
      clear(out);var entries=library[bucket]||[];
      if(!entries.length){add(out,'p','status',bucket==='favorites'?'Adicione um título aos favoritos pela tela de detalhes ou segurando/clicando ★ nos canais.':'Os títulos reproduzidos aparecem aqui.');return;}
      if(bucket==='favorites'){
        var lives=entries.filter(function(x){return x.kind==='live';});
        var movies=entries.filter(function(x){return x.kind==='movie';});
        var seriesList=entries.filter(function(x){return x.kind==='series'||x.kind==='episode';});
        if(lives.length){
          row(out,'Canais ao vivo',lives,null,false);
          var liveTrack=out.lastChild.querySelector('.cards');
          if(liveTrack)Array.prototype.forEach.call(liveTrack.children,function(btn,idx){
            btn.onclick=function(){play(lives[idx],null,false,{muted:false,items:lives,programs:[]});};
          });
        }
        if(movies.length)row(out,'Filmes',movies,null,false);
        if(seriesList.length)row(out,'Séries',seriesList,null,false);
        if(move){firstFocus(out);area.scrollTop=0;}
        return;
      }
      cards(out,entries.slice(offset,offset+24),bucket==='history');
      pager(out,offset,entries.length,24,function(next){offset=next;render(true);});
      if(move){firstFocus(out);area.scrollTop=0;}
    }
    if(library[bucket].length)top.appendChild(button('Limpar '+(bucket==='favorites'?'favoritos':'histórico'),function(){
      modal('Limpar '+(bucket==='favorites'?'favoritos':'histórico')+'?',function(box){
        add(box,'p','muted','Os itens desta lista serão removidos deste aparelho.'); var a=add(box,'div','actions');
        a.appendChild(button('Cancelar',dismiss));a.appendChild(button('Limpar',function(){library[bucket]=[];saveLibrary();dismiss();route(bucket);},'primary'));
      });
    })); render(false);
  }
  function clock(date){return ('0'+date.getHours()).slice(-2)+':'+('0'+date.getMinutes()).slice(-2);}
  function expiration(x) { if(!x)return 'Não informado';var val=/^\d{9,13}$/.test(String(x))?Number(x)*(String(x).length<=10?1000:1):x,d=new Date(val);return isNaN(d.getTime())?'Não informado':d.toLocaleDateString('pt-BR'); }
  function settings(p){
    heading(p,'Configurações');var panels=add(p,'div','split'),acct=add(panels,'section','panel');
    add(acct,'h2','','Minha conta');var attrs=add(acct,'dl'),u=boot.user||{};
    function fact(k,v){add(attrs,'dt','',k);add(attrs,'dd','',v);}
    fact('Usuário',u.username||'Conta conectada');fact('Servidor',boot.serverName||'Automático');
    var zyv=boot.zyveron||{};
    if(zyv.mac)fact('MAC do aparelho',zyv.mac);
    if(zyv.key)fact('Chave (Key)',zyv.key);
    fact('Situação',/^(active|ativo)$/i.test(u.status||'')?'Ativa':u.status||'Conectada');fact('Vencimento',expiration(u.expiresAt));
    if(Number(u.maxConnections)>0)fact('Conexões',String(u.activeConnections||0)+' de '+u.maxConnections);
    var control=add(panels,'section','panel');add(control,'h2','','Reprodução');
    var chk=add(control,'label','check'),input=add(chk,'input');input.type='checkbox';input.checked=prefs.autoplay!==false;add(chk,'span','','Reproduzir próximo episódio');
    input.onchange=function(){prefs.autoplay=input.checked;persist(account+':prefs',prefs);};
    var quality=select(control,'Qualidade preferencial',['AUTO','FHD','HD','SD'].map(function(v){return {id:v,name:v==='AUTO'?'Automática':v};}),prefs.quality||'AUTO');
    quality.onchange=function(){prefs.quality=quality.value;persist(account+':prefs',prefs);};
    add(control,'p','muted small','A seleção de qualidade depende das opções enviadas pelo servidor.');
    var diag=add(panels,'section','panel');add(diag,'h2','','Aparelho');
    add(diag,'p','muted',msx?'Media Station X · 32'+(window.TVXHost?' · Controle Android':' · Navegador'):'Acesso pelo navegador · 32');
    if(boot.deviceId)add(diag,'p','small','Identificador · '+boot.deviceId);
    var actions=add(diag,'div','actions');actions.appendChild(button('Verificar conexão',function(){
      api('check',{}).then(function(d){if(d.authenticated){accept(d);message('Conexão com o painel confirmada.');}else expired('Entre novamente para continuar.');}).catch(function(e){message(e.message);});
    },'','RefreshCw'));
    var syncBtn=button('Sincronizar',function(){
      if(syncBtn.disabled)return;
      syncBtn.disabled=true;
      var label=syncBtn.lastChild;
      if(label)label.textContent='Sincronizando...';
      catalogReads=[];catalogWarm={};
      api('sync_catalog',{}).then(function(){
        return Promise.all([
          categoriesFor('live').catch(function(){}),
          categoriesFor('movie').catch(function(){}),
          categoriesFor('series').catch(function(){}),
          catalogRequest('live','','',0,60,'default').catch(function(){}),
          catalogRequest('movie','','',0,24,'recent').catch(function(){}),
          catalogRequest('series','','',0,24,'recent').catch(function(){})
        ]);
      }).then(function(){
        message('Lista e conteúdos sincronizados com sucesso!');
      }).catch(function(e){
        message((e && e.message) || 'Falha ao sincronizar lista.');
      }).then(function(){
        if(app.contains(syncBtn)){
          syncBtn.disabled=false;
          if(label)label.textContent='Sincronizar';
        }
      });
    },'','RefreshCw');
    actions.appendChild(syncBtn);
    var help=add(panels,'section','panel');add(help,'h2','','Acesso e suporte');var helpActions=add(help,'div','actions');helpActions.appendChild(button('Atendimento',support,'','CircleHelp'));
    actions.appendChild(button('Limpar dados',function(){
      modal('Limpar dados deste aparelho?',function(box){
        add(box,'p','muted','Você voltará ao login. Os favoritos, o histórico, as listas e as preferências desta conta serão apagados neste aparelho. Os outros aparelhos continuam conectados.');
        var row=add(box,'div','actions'),prefix=account+':';
        row.appendChild(button('Cancelar',dismiss));
        var clean=button('Limpar e sair',function(){
          clean.disabled=true;
          api('logout',{clearDevice:true}).then(function(){
            reset();
            try {
              for(var i=localStorage.length-1;i>=0;i--){
                var k=localStorage.key(i);
                if(k && k.indexOf(prefix)===0)localStorage.removeItem(k);
              }
            }catch(ignore){}
            memory={};location.replace(location.pathname);
          }).catch(function(e){clean.disabled=false;message(e.message);});
        },'primary','LogOut');
        row.appendChild(clean);
      });
    },'','RefreshCw'));
    helpActions.appendChild(button('Sair da conta',function(){
      modal('Sair da conta?',function(box){
        add(box,'p','muted','A sessão será encerrada neste aparelho.');var a=add(box,'div','actions');
        a.appendChild(button('Cancelar',dismiss));var leave=button('Sair',function(){
          leave.disabled=true;api('logout',{}).then(function(d){
            csrf=d.csrf||'';boot.authenticated=false;account='';library=null;prefs=null;
            reset();start();
          }).catch(function(e){leave.disabled=false;message(e.message);});
        },'primary','LogOut');a.appendChild(leave);
      });
    },'','LogOut'));
  }
  function visibleControls(scope) {
    return Array.prototype.filter.call(scope.querySelectorAll('button:not(:disabled),input:not(:disabled),select:not(:disabled),a[href],.channel-schedule[tabindex]'),function(n){
      return n.tabIndex>=0 && n.getClientRects().length>0 && getComputedStyle(n).visibility!=='hidden';
    });
  }
  function moveFocus(direction) {
    var scope=dialogs.firstChild?dialogs:app, all=visibleControls(scope), here=document.activeElement;
    if(!all.length)return false;if(all.indexOf(here)<0){all[0].focus();return true;}
    var a=here.getBoundingClientRect(), horizontal=direction===37||direction===39, sign=direction===37||direction===38?-1:1;
    var along=horizontal?'left':'top',end=horizontal?'right':'bottom',cross=horizontal?'top':'left',far=horizontal?'bottom':'right';
    var center=(a[along]+a[end])/2, across=(a[cross]+a[far])/2,best=null,min=Infinity;
    all.forEach(function(n){
      if(n===here)return;var b=n.getBoundingClientRect(),delta=sign*((b[along]+b[end])/2-center);if(delta<2)return;
      var overlap=Math.max(0,Math.min(a[far],b[far])-Math.max(a[cross],b[cross]));
      var side=Math.abs((b[cross]+b[far])/2-across);
      var score=delta+side*(overlap?1.5:4)+(overlap?0:Math.min(innerWidth,innerHeight)*.45);
      if(score<min){min=score;best=n;}
    });
    if(!best)return false;best.focus();
    try{best.scrollIntoView({block:'nearest',inline:'nearest'});}catch(ignore){} return true;
  }
  var openSelect=null;
  document.addEventListener('mousedown',function(e){openSelect=e.target.tagName==='SELECT'?e.target:null;});
  document.addEventListener('focusout',function(e){if(e.target===openSelect)openSelect=null;});
  document.addEventListener('change',function(e){if(e.target===openSelect)openSelect=null;});
  document.addEventListener('keydown',function(e){
    if(window.MaxPlayer&&MaxPlayer.isOpen())return;
    var k=e.which||e.keyCode, n=e.target, text=n.tagName==='INPUT'&&n.type!=='checkbox';
    if(k===13 && e.repeat && (dialogs.querySelector('.server-dialog') || (n.classList && n.classList.contains('login-server')))){e.preventDefault();return;}
    if(view && view.node.musicKey && view.node.musicKey(k,e)){e.preventDefault();return;}
    if(n.tagName==='SELECT'){
      if(k===13||k===32){openSelect=openSelect===n?null:n;return;}
      if(openSelect===n){if(k===27||k===461||k===10009)openSelect=null;return;}
    }
    if(k===13 && n.type==='checkbox'){e.preventDefault();if(!e.repeat)n.click();return;}
    if(k===8 && text && n.type!=='range')return;
    if(k===27||k===8||k===461||k===10009) {e.preventDefault();e.stopPropagation();if(!e.repeat)back();return;}
    if(dialogs.firstChild && k===9){
      var items=visibleControls(dialogs),j=items.indexOf(n);
      if(items.length && ((e.shiftKey&&j===0)||(!e.shiftKey&&j===items.length-1))){e.preventDefault();items[e.shiftKey?items.length-1:0].focus();}
      return;
    }
    if(k===38 || k===40){
      var loginForm=app.querySelector('.login-card'), serverDialog=dialogs.querySelector('.server-dialog');
      var vertical=serverDialog || (!dialogs.firstChild && loginForm);
      if(vertical){
        var controls=visibleControls(vertical), pos=controls.indexOf(n);
        if(pos>=0){
          var nextPos=pos+(k===38?-1:1);
          if(loginForm && !serverDialog){
            var submit=loginForm.querySelector('button[type=submit]'), help=loginForm.querySelector('.form-actions button[type=button]');
            if(k===40 && n===submit)nextPos=controls.indexOf(help)+1;
            if(k===38 && n===help)nextPos=controls.indexOf(submit)-1;
            if(k===38 && n.classList.contains('pair-start'))nextPos=controls.indexOf(submit);
          }
          e.preventDefault();
          if(controls[nextPos])controls[nextPos].focus();
          return;
        }
      }
    }
    if(k>=37&&k<=40){
      if((text||n.type==='range')&&(k===37||k===39))return;
      if(moveFocus(k))e.preventDefault();
    }
  });
  window.addEventListener('focus',function(){verify(false);});
  document.addEventListener('visibilitychange',function(){if(!document.hidden)verify(false);});
  var syncing=false;
  function syncDevice(){
    if(syncing || !boot.authenticated || !boot.revision || document.hidden)return;
    syncing=true;
    api('sync',{}).then(function(d){
      if(boot.authenticated && (!d.authenticated || d.revision!==boot.revision))location.reload();
    },function(){}).then(function(){syncing=false;});
  }
  setInterval(syncDevice,8000);
  document.addEventListener('visibilitychange',syncDevice);
  setInterval(function(){verify(false);},60000);
  var leaving=false, entryLength=history.state && history.state.entryLength || history.length;
  function leaveApp(){
    leaving=true;
    if(msx && entryLength>1){history.go(1-history.length);return;}
    if(entryLength>1){history.go(entryLength-history.length-1);return;}
    dismiss();reset();
    var box=add(app,'section','panel');add(box,'h1','','Aplicativo encerrado');
    box.appendChild(button('Abrir novamente',function(){location.reload();},'primary','Play'));firstFocus(box);
  }
  function handlePlatformBack(){
    if(leaving)return;
    if(window.MaxPlayer && MaxPlayer.isOpen())MaxPlayer.close();else back();
  }
  // MSX resets its callback during navigation. Bind after load and on return.
  function bindRemote(){
    if(window.TVXHost && typeof window.TVXHost.registerBackHandler==='function'){
      window.maxWebPlayerBack=handlePlatformBack;
      window.TVXHost.registerBackHandler('maxWebPlayerBack');
    }
  }
  window.addEventListener('pageshow',bindRemote);
  window.addEventListener('focus',bindRemote);
  document.addEventListener('keydown',bindRemote,true);
  document.addEventListener('click',bindRemote,true);
  if(history.pushState){
    function armBack(){
      if(!history.state || !history.state.maxPortal)history.pushState({maxPortal:true,entryLength:entryLength},'',location.href);
    }
    armBack();
    // Chromium may skip entries inserted before the first trusted interaction.
    function activateHistory(){
      if(leaving)return;
      history.replaceState({maxPortalBase:true},'',location.href);
      armBack();
      document.removeEventListener('keydown',activateHistory,true);
      document.removeEventListener('click',activateHistory,true);
    }
    document.addEventListener('keydown',activateHistory,true);
    document.addEventListener('click',activateHistory,true);
    window.addEventListener('popstate',function(){
      if(leaving)return;
      armBack();bindRemote();handlePlatformBack();
    });
  }
  start();
}());
