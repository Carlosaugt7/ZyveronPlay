/* Media Station X interaction handler. All visible controls belong to MSX. */
(function () {
    'use strict';
    if (window.parent === window) { return; }
    window.addEventListener('message', function (event) {
        if (event.source !== window.parent) { event.stopImmediatePropagation(); }
    }, true);
    var plugin = TVXInteractionPlugin;
    var csrf = '';
    var profile = null;
    var form = {username: '', password: '', code: '', serverId: '', query: ''};
    var labels = {username: 'Usuário', password: 'Senha', code: 'Revenda', query: 'Pesquisar'};
    var kinds = {live: 'TV ao vivo', movie: 'Filmes', series: 'Séries'};
    var editing = 'username';
    var remember = false;
    var keyboardMode = 0;
    var searchKind = 'movie';
    var changedCode = false;
    var busy = false;
    var deviceHash = '';
    var pageSize = 24;

    function clean(value) {
        return String(value == null ? '' : value).replace(/[{}<>|\[\]\x00-\x1f]/g, ' ').slice(0, 180);
    }
    function absolute(path) {
        var anchor = document.createElement('a');
        anchor.href = path;
        return anchor.href;
    }
    function secureURL(value) {
        return typeof value === 'string' && /^https:\/\//i.test(value) && !/[\s<>|\[\]{}]/.test(value);
    }
    function launchWeb() {
        plugin.executeAction('link:' + absolute('../') + (deviceHash ? '#msx-device=' + deviceHash : '#msx'));
    }
    function identify(done) {
        if (typeof done !== 'function') { done = function () {}; }
        if (deviceHash || !plugin.requestDeviceId || !window.crypto || !window.crypto.subtle || !window.TextEncoder) { done(); return; }
        plugin.requestDeviceId(function (result) {
            if (!result || typeof result.deviceId !== 'string' || !result.deviceId) { done(); return; }
            var material = absolute('../') + '\n' + result.deviceId;
            window.crypto.subtle.digest('SHA-256', new window.TextEncoder().encode(material)).then(function (buffer) {
                deviceHash = Array.prototype.map.call(new Uint8Array(buffer), function (n) {
                    return ('0' + n.toString(16)).slice(-2);
                }).join('');
                done();
            }, done);
        });
    }
    function openWeb() {
        var sent = false;
        function finish() {
            if (sent) { return; }
            sent = true;
            launchWeb();
        }
        window.setTimeout(finish, 1500);
        identify(finish);
    }
    function api(action, body, done, retried) {
        var xhr = new XMLHttpRequest();
        body.action = action;
        xhr.open('POST', '../api/index.php', true);
        xhr.timeout = action==='playback' ? 65000 : 35000;
        xhr.setRequestHeader('Content-Type', 'application/json');
        if (csrf) { xhr.setRequestHeader('X-CSRF-Token', csrf); }
        xhr.onload = function () {
            var result;
            try { result = JSON.parse(xhr.responseText); } catch (e) {}
            if (result && result.ok && xhr.status >= 200 && xhr.status < 300) {
                if (result.data && result.data.csrf) { csrf = result.data.csrf; }
                done(null, result.data);
            } else if (!retried && action!=='boot' && result && result.reason==='csrf') {
                var owner=profile && profile.accountKey || '';
                api('boot',{},function(err,b){
                    if(err){done(err);return;}
                    if((b.accountKey||'')!==owner || (!b.authenticated && action!=='login')){
                        done('Entre novamente para continuar.');return;
                    }
                    api(action,body,done,true);
                });
            } else {
                done(result && result.error || 'O portal não respondeu. Confira a conexão e tente novamente.');
            }
        };
        xhr.onerror = xhr.ontimeout = function () { done('Tempo esgotado ou conexão indisponível.'); };
        xhr.send(JSON.stringify(body));
    }
    function request(route) { return 'content:request:interaction:' + route; }
    function button(title, action, icon) {
        return {title: clean(title), action: action, icon: icon || 'chevron-right'};
    }
    function command(title, name, value, icon) {
        var item = button(title, 'interaction:commit', icon);
        item.data = {command: name, value: value};
        return item;
    }
    function screen(title, items) {
        var result = {
            cache: false, reuse: false, restore: true, type: 'list', headline: clean(title),
            template: {type: 'separate', layout: '0,0,4,2', color: 'msx-glass'}, items: items
        };
        var background = profile && profile.branding && profile.branding.homeBackground;
        if (secureURL(background)) { result.background = background; }
        return result;
    }
    function errorPage(message) {
        var page = screen('Não foi possível continuar', [
            button('Tentar de novo', 'reload:content', 'refresh'),
            command('Abrir interface do WebPlayer', 'web', '', 'open-in-browser'),
            button('Voltar', 'back', 'arrow-back')
        ]);
        page.hint = clean(message);
        page.items.unshift({type:'space', layout:'0,0,12,1', text:clean(message)});
        return page;
    }
    function routed(title, name, args) {
        var parts = [name].concat((args || []).map(function (v) {
            return encodeURIComponent(String(v == null ? '' : v));
        }));
        return button(title, request(parts.join('/')));
    }
    var localFallback={};
    function localKey(){return profile && profile.authenticated && profile.accountKey ? 'max-msx-native:'+profile.accountKey : '';}
    function collection(name){
        var key=localKey();if(!key)return [];
        try{return JSON.parse(localStorage.getItem(key+':'+name))||localFallback[key+':'+name]||[];}catch(e){return localFallback[key+':'+name]||[];}
    }
    function updateCollection(name,item,keep){
        var key=localKey();if(!key)return;
        var list=collection(name).filter(function(r){return r.kind!==item.kind || r.id!==item.id;});
        if(keep)list.unshift(item);
        list=list.slice(0,120);localFallback[key+':'+name]=list;
        try{localStorage.setItem(key+':'+name,JSON.stringify(list));}catch(e){}
    }
    function libraryTile(item){
        var tile=item.kind==='movie'||item.kind==='series' ? routed(item.name,'details',[item.kind,item.id,item.extension]) : mediaTile(item.name,item.kind,item.id,item.extension);
        if(secureURL(item.image)){tile.image=item.image;delete tile.icon;tile.imageFiller='width-center';}
        return tile;
    }
    function favoriteCommand(item){
        var exists=collection('favorites').some(function(r){return r.id===item.id && r.kind===item.kind;});
        var tile=command(exists?'Remover dos favoritos':'Adicionar aos favoritos','favorite',item,'favorite');
        tile.data.keep=!exists;return tile;
    }
    function mediaTile(title, kind, id, extension) {
        var route = ['stream', kind, id, extension || ''].map(encodeURIComponent).join('/');
        var tile = button(title, 'video:resolve:request:interaction:' + route, kind === 'live' ? 'live-tv' : 'play-arrow');
        tile.playerLabel = clean(title);
        tile.properties={'control:type':'extended','control:timeout':'5','info:headline':clean(title)};
        if (kind !== 'live' && profile && profile.accountKey) {
            tile.properties['resume:key']='max.'+profile.accountKey+'.'+kind+'.'+id;
            var marker=[profile.accountKey,kind,id,extension||'mp4',clean(title)].map(encodeURIComponent).join('/');
            tile.properties['trigger:10']='execute:request:interaction:watch/keep/'+marker;
            tile.properties['trigger:end']='execute:request:interaction:watch/end/'+marker;
        }
        if (kind === 'live') {
            if (window.MediaSource && !document.createElement('video').canPlayType('video/mp2t') && /^[0-9]+$/.test(id)) {
                tile.action='video:plugin:'+absolute('live.html')+'#'+id;
            }
            tile.options = {items: [
                {type:'button', layout:'0,0,6,1', label:'Programação', action:request('epg/' + encodeURIComponent(id))},
                {type:'button', layout:'0,1,6,1', label:'Tentar MPEG-TS', action:'video:resolve:request:interaction:stream/live/' + encodeURIComponent(id) + '/ts'}
            ]};
        }
        return tile;
    }
    function home(done) {
        var params = {};
        if (changedCode) { params.code = form.code; }
        if (deviceHash) { params.msxDeviceId = deviceHash; }
        api('boot', params, function (err, data) {
            if (err) {
                var failure = errorPage(err);
                if (changedCode) { failure.items.push(routed('Alterar código de revenda', 'edit', ['code'])); }
                done(failure); return;
            }
            profile = data;
            form.code = data.code || '';
            var brand = data.branding && data.branding.appName || 'Zyveron Flix';
            var items = [];
            var servers = data.servers || [];
            if (data.authenticated) {
                Object.keys(kinds).forEach(function (kind) { var tile=routed(kinds[kind], 'categories', [kind]);tile.icon={live:'live-tv',movie:'movie',series:'video-library'}[kind];items.push(tile); });
                items.push(routed('Favoritos','library',['favorites']));
                items[items.length-1].icon='favorite';
                items.push(routed('Continuar assistindo','library',['watch']));
                items[items.length-1].icon='history';
                items.push(routed('Configurações','settings'));items[items.length-1].icon='settings';
                items.push(command('Sair da conta', 'logout', '', 'exit-to-app'));
            } else {
                form.serverId = servers.some(function (s) {return String(s.id) === String(form.serverId);})
                    ? form.serverId : String(data.preferredServerId || (servers.length ? servers[0].id : ''));
                if (data.panelMode === 'myplayer') { items.push(routed('Revenda · ' + (form.code || 'padrão'), 'edit', ['code'])); }
                var selected = servers.filter(function (s) { return String(s.id) === String(form.serverId); })[0];
                if (servers.length) { items.push(routed('Servidor · ' + (selected ? selected.name : 'selecionar'), 'servers')); }
                items.push(routed('Usuário · ' + (form.username || 'digitar'), 'edit', ['username']));
                items.push(routed('Senha · ' + (form.password ? 'preenchida' : 'digitar'), 'edit', ['password']));
                items.push(command('Entrar', 'login', '', 'lock-open'));
                items.push(command('Lembrar acesso · ' + (remember ? 'sim' : 'não'), 'remember', '', 'save'));
            }
            items.push(command('Interface completa', 'web', '', 'open-in-browser'));
            if(!data.authenticated){done(screen(brand,items));return;}
            dashboard(brand,items,done);
        });
    }
    var spotlight=null;
    function dashboard(brand,items,done) {
        var owner=localKey(), fallback=screen(brand,items), sent=false;
        function show(entry){
            if(sent)return;sent=true;
            if(!entry || localKey()!==owner){done(fallback);return;}
            var hero=routed(clean(entry.name),'details',['movie',entry.id,entry.extension]);
            delete hero.icon;hero.type='default';hero.layout='0,1,8,4';hero.titleHeader='Em destaque';
            hero.image=entry.backdrop||entry.image;hero.imageFiller='width-center';hero.selection={headline:clean(entry.name)};
            var cells=items.map(function(item,index){
                item.type='button';item.label='{ico:'+item.icon+'} '+item.title;
                delete item.title;delete item.icon;
                item.layout=index<3?(index*4)+',0,4,1':index<6?'8,'+(index-2)+',4,1':((index-6)*6)+',5,6,1';
                return item;
            });
            var page={cache:false,restore:true,type:'pages',headline:brand,pages:[{items:cells.concat([hero])}]};
            if(secureURL(entry.backdrop))page.background=entry.backdrop;
            done(page);
        }
        if(spotlight && spotlight.owner===owner && Date.now()-spotlight.date<300000){show(spotlight.item);return;}
        var timer=setTimeout(function(){show(null);},2500);
        api('categories',{kind:'movie'},function(err,cats){
            if(err||!cats||!cats.length || owner!==localKey()){clearTimeout(timer);show(null);return;}
            api('catalog',{kind:'movie',categoryId:cats[0].id,sort:'recent',limit:1},function(err,catalog){
                var item=!err && catalog && catalog.items && catalog.items[0];
                if(item && (secureURL(item.image)||secureURL(item.backdrop)) && owner===localKey())spotlight={owner:owner,date:Date.now(),item:item};
                clearTimeout(timer);show(spotlight && spotlight.owner===owner?spotlight.item:null);
            });
        });
    }
    function keyboard(field) {
        editing = field;
        var alphabets = ['abcdefghijklmnopqrstuvwxyz0123456789', 'ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789',
            '!@#$%&*()-_=+.,:;/?\\|[]{}<>~^\'"`áàãâéêíóôõúçÁÀÃÂÉÊÍÓÔÕÚÇ'];
        var letters = alphabets[keyboardMode];
        var visible = field === 'password' ? new Array(Math.min(form[field].length, 32) + 1).join('•') : clean(form[field]);
        var items = [];
        function key(label, keyCommand, value, layout) {
            items.push({type: 'button', label: label, layout: layout, action: 'interaction:commit',
                data: {command: keyCommand, value: value}});
        }
        for (var i = 0; i < letters.length; i++) {
            var ch = letters.charAt(i);
            key(ch, 'type', ch, (i % 12) + ',' + Math.floor(i / 12) + ',1,1');
        }
        var row = Math.ceil(letters.length / 12);
        key('abc / ABC / #', 'mode', '', '0,' + row + ',3,1');
        key('Espaço', 'type', ' ', '3,' + row + ',2,1');
        key('Apagar', 'delete', '', '5,' + row + ',3,1');
        key('Concluir', 'done', '', '8,' + row + ',4,1');
        return {cache:false, type:'pages', headline:labels[field] + '  ' + visible, pages:[{items:items}]};
    }
    function categoryList(kind, offset, done) {
        api('categories', {kind:kind}, function (err, categories) {
            if (err) { done(errorPage(err)); return; }
            var items = [routed('Todos', 'catalog', [kind, '', 0]), routed('Pesquisar', 'search', [kind])];
            categories.slice(offset, offset + pageSize).forEach(function (item) {
                items.push(routed(item.name, 'catalog', [kind, item.id, 0]));
            });
            if (offset + pageSize < categories.length) {items.push(routed('Mais categorias', 'categories', [kind, offset + pageSize]));}
            done(screen(kinds[kind], items));
        });
    }
    function catalog(kind, category, offset, query, done) {
        var params = {kind:kind, offset:offset, limit:pageSize, query:query};
        if (category) { params.categoryId = category; }
        api('catalog', params, function (err, data) {
            if (err) { done(errorPage(err)); return; }
            var items = [];
            (data.items || []).forEach(function (entry) {
                var item;
                if (kind === 'live') {
                    item = mediaTile(entry.name, kind, entry.id, entry.extension);
                } else {
                    item = routed(entry.name, 'details', [kind, entry.id, entry.extension]);
                }
                var current={kind:kind,id:String(entry.id),name:clean(entry.name),extension:entry.extension||'',image:secureURL(entry.image)?entry.image:''};
                var fav=favoriteCommand(current);
                if(!item.options)item.options={items:[]};
                item.options.items.push({type:'button',layout:'0,'+item.options.items.length+',8,1',label:fav.title,icon:'favorite',action:fav.action,data:fav.data});
                item.selection={headline:clean(entry.name)};
                if(secureURL(entry.backdrop))item.selection.background=entry.backdrop;
                if (current.image) { item.image=current.image;delete item.icon;item.imageFiller=kind==='live'?'auto':'width-center'; }
                else if(kind!=='live'){item.icon=kind==='movie'?'movie':'video-library';}
                items.push(item);
            });
            if (offset + pageSize < data.total) {
                items.push(routed('Próxima página', 'catalog', [kind, category, offset + pageSize, query]));
            }
            if (!items.length) { items.push(button('Nenhum título encontrado · Voltar', 'back')); }
            var page=screen(query ? 'Resultados · ' + query : kinds[kind],items);
            page.template.layout=kind==='live'?'0,0,4,2':'0,0,2,3';
            if(data.stale)page.hint='Último catálogo disponível';
            done(page);
        });
    }
    function details(kind, id, extension, season, offset, done) {
        api('details', {kind:kind, id:id}, function (err, data) {
            if (err && kind === 'movie') {
                done(screen('Filme', [mediaTile('Reproduzir', kind, id, extension)])); return;
            }
            if (err) { done(errorPage(err)); return; }
            var title = data.item || {};
            var items = [];
            if (kind === 'movie') {
                items.push(mediaTile(title.name || 'Reproduzir', kind, id, title.extension || extension));
            } else {
                (data.seasons || []).forEach(function (s) {
                    if (season === undefined) { items.push(routed('Temporada ' + s.number, 'season', [id, s.number, 0])); }
                    else if (String(s.number) === season) {
                        (s.episodes || []).slice(offset, offset + pageSize).forEach(function (ep) {
                            items.push(mediaTile('E' + ep.number + ' · ' + ep.name, 'episode', ep.id, ep.extension));
                        });
                        if (offset + pageSize < s.episodes.length) {
                            items.push(routed('Mais episódios', 'season', [id, season, offset + pageSize]));
                        }
                    }
                });
            }
            if (!items.length) { items.push(button('Nenhum episódio disponível · Voltar', 'back')); }
            if(season===undefined)items.push(favoriteCommand({kind:kind,id:String(id),name:clean(title.name||kinds[kind]),extension:title.extension||extension||'',image:secureURL(title.image)?title.image:''}));
            if (title.plot) {items.push({type:'space', layout:'0,0,12,2', text:clean(title.plot)});}
            done(screen(title.name || kinds[kind], items));
        });
    }
    function route(raw, unused, done) {
        var args;
        try { args = String(raw).split('/').map(decodeURIComponent); }
        catch (e) { done(errorPage('Página inválida.')); return; }
        switch (args[0]) {
        case 'home': home(done); return;
        case 'library':
            var name=args[1]==='watch'?'watch':'favorites';
            var entries=collection(name).map(libraryTile);
            if(!entries.length)entries.push(button(name==='watch'?'Nenhum vídeo em andamento · Voltar':'Nenhum favorito · Voltar','back','arrow-back'));
            done(screen(name==='watch'?'Continuar assistindo':'Favoritos',entries));return;
        case 'watch':
            if(profile && args[2]===profile.accountKey && /^(movie|episode)$/.test(args[3]) && /^\d+$/.test(args[4])){
                updateCollection('watch',{kind:args[3],id:args[4],extension:args[5],name:clean(args[6])},args[1]==='keep');
            }
            done({action:'none'});return;
        case 'settings':
            done(screen('Configurações',[
                {type:'space',layout:'0,0,12,1',text:'Servidor · '+clean(profile && profile.serverName)},
                command('Interface completa','web','','open-in-browser'),command('Sair da conta','logout','','exit-to-app'),button('Voltar','back','arrow-back')
            ]));return;
        case 'servers':
            done(screen('Escolha o servidor', (profile && profile.servers || []).map(function (s) {
                return command(s.name, 'server', String(s.id), 'dns');
            }))); return;
        case 'edit':
            if (Object.prototype.hasOwnProperty.call(labels, args[1])) { done(keyboard(args[1])); return; }
            break;
        case 'search': searchKind = args[1]; done(keyboard('query')); return;
        case 'categories': categoryList(args[1], Number(args[2]) || 0, done); return;
        case 'catalog': catalog(args[1], args[2], Number(args[3]) || 0, args[4] || '', done); return;
        case 'details': details(args[1], args[2], args[3], undefined, 0, done); return;
        case 'season': details('series', args[1], '', args[2], Number(args[3]) || 0, done); return;
        case 'epg':
            api('epg', {id:args[1]}, function (err, rows) {
                if (err) { done(errorPage(err)); return; }
                var items = (rows || []).map(function (p) {
                    function hour(value){var d=new Date(value*1000);return ('0'+d.getHours()).slice(-2)+':'+('0'+d.getMinutes()).slice(-2);}
                    var when=(p.now?'Agora · ':'')+(p.start?hour(p.start)+(p.end?'–'+hour(p.end):'')+' · ':'');
                    return button(when + p.title, 'info:' + clean(p.description || p.title), p.now ? 'live-tv' : 'schedule');
                });
                if (!items.length) { items.push(button('Programação indisponível · Voltar', 'back')); }
                done(screen('Programação', items));
            }); return;
        case 'stream':
            api('playback', {kind:args[1], id:args[2], extension:args[3]}, function (err, result) {
                if (err || !result || !secureURL(result.url)) {
                    done({response:{status:503,message:clean(err || 'A origem precisa disponibilizar vídeo por HTTPS.')}});
                    return;
                }
                done({url:result.url});
            }); return;
        }
        done(errorPage('Página indisponível.'));
    }
    function act(envelope) {
        var msg = envelope && envelope.data || {};
        var action = msg.command;
        if(action==='favorite'){
            var item=msg.value;
            if(profile && profile.authenticated && item && /^(live|movie|series|episode)$/.test(item.kind) && /^\d+$/.test(item.id)){
                updateCollection('favorites',item,!!msg.keep);plugin.executeAction('reload:content');
            }
            return;
        }
        if (action === 'web') { openWeb(); return; }
        if (action === 'remember') { remember = !remember; plugin.executeAction('reload:content'); return; }
        if (action === 'mode' || action === 'type' || action === 'delete') {
            if (action === 'mode') { keyboardMode = (keyboardMode + 1) % 3; }
            if (action === 'type' && typeof msg.value === 'string' && msg.value.length === 1 && form[editing].length < 160) {
                form[editing] += msg.value;
            }
            if (action === 'delete') { form[editing] = form[editing].slice(0,-1); }
            plugin.executeAction('reload:content'); return;
        }
        if (action === 'server' || action === 'done') {
            if (action === 'server') { form.serverId = String(msg.value); }
            if (action === 'done' && editing === 'code') { changedCode = true; form.serverId = ''; }
            keyboardMode = 0;
            if (action === 'done' && editing === 'query') {
                plugin.executeAction(request('catalog/' + searchKind + '//0/' + encodeURIComponent(form.query)));
            } else {
                plugin.executeAction('[back|reload:content]');
            }
            return;
        }
        if (['login','logout'].indexOf(action) < 0 || busy) { return; }
        if (action === 'login' && (!form.username || !form.password)) {
            plugin.executeAction('warn:Preencha o usuário e a senha.'); return;
        }
        var body = {};
        if (action === 'login') {
            body = {username:form.username, password:form.password, code:form.code, serverId:form.serverId, remember:remember};
        }
        busy = true;
        plugin.startLoading();
        api(action, body, function (err) {
            busy = false; plugin.stopLoading();
            if (err) {
                plugin.executeAction('warn:' + clean(err));
                return;
            }
            form.password = '';
            if (action === 'logout') { profile = null; form.username = ''; remember = false; }
            plugin.executeAction('reload:content');
        });
    }
    TVXPluginTools.onReady(function () {
        plugin.setupHandler({ready:identify, handleRequest:route, handleData:act});
        plugin.init();
    });
}());
