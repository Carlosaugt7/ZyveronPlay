(function () {
  'use strict';

  var app = document.getElementById('app');
  var audio = document.getElementById('zm-audio');
  var deferredInstallPrompt = null;
  var ytAudioPlayer = null;
  var ytAudioReady = false;
  var ytAudioTicker = null;
  var usingYtAudio = false;

  window.addEventListener('beforeinstallprompt', function (e) {
    e.preventDefault();
    deferredInstallPrompt = e;
  });

  function ensureYtApi(cb) {
    if (window.YT && window.YT.Player) { cb(); return; }
    var prev = window.onYouTubeIframeAPIReady;
    window.onYouTubeIframeAPIReady = function () {
      if (typeof prev === 'function') prev();
      cb();
    };
    if (!document.querySelector('script[src*="youtube.com/iframe_api"]')) {
      var s = document.createElement('script');
      s.src = 'https://www.youtube.com/iframe_api';
      document.head.appendChild(s);
    }
  }

  function stopYtAudio() {
    usingYtAudio = false;
    if (ytAudioTicker) { clearInterval(ytAudioTicker); ytAudioTicker = null; }
    if (ytAudioPlayer && ytAudioReady && typeof ytAudioPlayer.stopVideo === 'function') {
      try { ytAudioPlayer.stopVideo(); } catch (_) {}
    }
  }

  function playViaYtAudio(videoId) {
    try { audio.pause(); audio.removeAttribute('src'); } catch (_) {}
    usingYtAudio = true;
    state.playing = true;
    updateMiniState();
    ensureYtApi(function () {
      var host = document.getElementById('zm-yt-audio-host');
      if (!host) return;
      if (!ytAudioPlayer) {
        ytAudioPlayer = new window.YT.Player(host, {
          height: '1',
          width: '1',
          videoId: videoId,
          playerVars: { autoplay: 1, controls: 0, playsinline: 1, rel: 0 },
          events: {
            onReady: function (ev) {
              ytAudioReady = true;
              ev.target.playVideo();
            },
            onStateChange: function (ev) {
              if (!usingYtAudio) return;
              if (ev.data === 1) { state.playing = true; updateMiniState(); }
              else if (ev.data === 2) { state.playing = false; updateMiniState(); }
              else if (ev.data === 0) { handleTrackEnded(); }
            }
          }
        });
      } else if (ytAudioReady && typeof ytAudioPlayer.loadVideoById === 'function') {
        ytAudioPlayer.loadVideoById(videoId);
      }
      if (ytAudioTicker) clearInterval(ytAudioTicker);
      ytAudioTicker = setInterval(function () {
        if (!usingYtAudio || !ytAudioPlayer || !ytAudioReady) return;
        var cur = Number(ytAudioPlayer.getCurrentTime ? ytAudioPlayer.getCurrentTime() : 0);
        var dur = Number(ytAudioPlayer.getDuration ? ytAudioPlayer.getDuration() : 0);
        syncProgressUI(cur, dur);
      }, 450);
    });
  }

  function triggerInstallShortcut() {
    if (deferredInstallPrompt) {
      deferredInstallPrompt.prompt();
      deferredInstallPrompt.userChoice.then(function () {
        deferredInstallPrompt = null;
      }).catch(function () {});
      return;
    }
    var isIos = /iPad|iPhone|iPod/.test(navigator.userAgent);
    if (isIos) {
      alert('No iPhone/iPad: toque no ícone Compartilhar (quadrado com seta) no Safari e escolha "Adicionar à Tela de Início".');
    } else {
      alert('No menu do navegador (⋮), toque em "Instalar aplicativo" ou "Adicionar à tela inicial" para criar o atalho direto.');
    }
  }

  if ('serviceWorker' in navigator) {
    navigator.serviceWorker.register('/sw.js').then(function (reg) {
      reg.update().catch(function () {});
    }).catch(function () {});
  }

  function loadJson(key, fallback) {
    try {
      var raw = localStorage.getItem(key);
      return raw ? JSON.parse(raw) : fallback;
    } catch (_) {
      return fallback;
    }
  }

  function saveJson(key, val) {
    try { localStorage.setItem(key, JSON.stringify(val)); } catch (_) {}
  }

  function ensureIdentity() {
    var saved = loadJson('zm_identity', null);
    if (saved && saved.mac && saved.deviceKey) return saved;
    function hex() { return Math.floor(Math.random() * 256).toString(16).toUpperCase().padStart(2, '0'); }
    var mac = ['02', hex(), hex(), hex(), hex(), hex()].join(':');
    var key = String(Math.floor(100000 + Math.random() * 900000));
    var id = { mac: mac, deviceKey: key };
    saveJson('zm_identity', id);
    return id;
  }

  var identity = ensureIdentity();
  var state = {
    authenticated: false,
    device: null,
    tab: 'home',
    homeData: null,
    searchResults: null,
    searchQuery: '',
    genreTitle: '',
    genreTracks: [],
    ytVideos: [],
    radios: [],
    radioTag: '',
    radioQuery: '',
    artistData: null,
    albumData: null,
    favorites: loadJson('zm_favorites', []),
    playlists: loadJson('zm_playlists', [{ id: 'pl-1', name: 'Minhas Favoritas', tracks: [] }]),
    activePlaylistId: null,
    pickerTrack: null,
    offlineMeta: loadJson('zm_offline', []),
    queue: [],
    queueIdx: -1,
    currentTrack: null,
    playing: false,
    shuffle: false,
    repeatMode: 'all',
    fullPlayer: false,
    ytModalVideo: null,
    lyrics: [],
    plainLyrics: '',
    activeLyricIdx: -1
  };

  function api(url, opts) {
    return fetch(url, opts).then(function (r) {
      return r.json().then(function (data) {
        if (!r.ok || data.ok === false) {
          throw new Error((data && data.error) || 'Erro na requisição (' + r.status + ')');
        }
        return data;
      });
    });
  }

  function fmtTime(sec) {
    sec = Math.max(0, Math.floor(sec || 0));
    var m = Math.floor(sec / 60);
    var s = sec % 60;
    return m + ':' + String(s).padStart(2, '0');
  }

  function esc(str) {
    return String(str || '')
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }

  function parseLrc(lrcText) {
    if (!lrcText) return [];
    var lines = lrcText.split(/\r?\n/);
    var out = [];
    lines.forEach(function (line) {
      var m = line.match(/^\[(\d{2}):(\d{2})(?:\.(\d{2,3}))?\]\s*(.*)$/);
      if (!m) return;
      var min = parseInt(m[1], 10);
      var sec = parseInt(m[2], 10);
      var ms = m[3] ? parseInt(m[3].padEnd(3, '0'), 10) : 0;
      var text = m[4].trim();
      if (text) out.push({ time: min * 60 + sec + ms / 1000, text: text });
    });
    return out;
  }

  function isFav(track) {
    return state.favorites.some(function (t) { return t.id === track.id; });
  }

  function isOffline(track) {
    return state.offlineMeta.some(function (t) { return t.id === track.id; });
  }

  function toggleFav(track) {
    if (isFav(track)) {
      state.favorites = state.favorites.filter(function (t) { return t.id !== track.id; });
    } else {
      state.favorites.unshift(track);
    }
    saveJson('zm_favorites', state.favorites);
    render();
  }

  function addToPlaylist(track) {
    if (!state.playlists.length) {
      state.playlists = [{ id: 'pl-1', name: 'Minhas Favoritas', tracks: [] }];
      saveJson('zm_playlists', state.playlists);
    }
    if (state.playlists.length === 1) {
      addTrackToSpecificPlaylist(state.playlists[0].id, track);
      return;
    }
    state.pickerTrack = track;
    render();
  }

  function addTrackToSpecificPlaylist(playlistId, track) {
    var pl = state.playlists.filter(function (p) { return p.id === playlistId; })[0];
    if (!pl) return;
    if (!pl.tracks.some(function (t) { return t.id === track.id; })) {
      pl.tracks.unshift(track);
      saveJson('zm_playlists', state.playlists);
    }
    state.pickerTrack = null;
    render();
  }

  function removeFromPlaylist(playlistId, trackId) {
    var pl = state.playlists.filter(function (p) { return p.id === playlistId; })[0];
    if (!pl) return;
    pl.tracks = pl.tracks.filter(function (t) { return t.id !== trackId; });
    saveJson('zm_playlists', state.playlists);
    render();
  }

  function createPlaylist(name) {
    name = (name || '').trim();
    if (!name) return;
    var pl = { id: 'pl-' + Date.now(), name: name, tracks: [] };
    state.playlists.push(pl);
    state.activePlaylistId = pl.id;
    saveJson('zm_playlists', state.playlists);
    render();
  }

  function deletePlaylist(playlistId) {
    if (state.playlists.length <= 1) {
      state.playlists[0].tracks = [];
    } else {
      state.playlists = state.playlists.filter(function (p) { return p.id !== playlistId; });
      state.activePlaylistId = state.playlists[0].id;
    }
    saveJson('zm_playlists', state.playlists);
    render();
  }

  function importFavoritesToPlaylist(playlistId) {
    var pl = state.playlists.filter(function (p) { return p.id === playlistId; })[0];
    if (!pl) return;
    state.favorites.forEach(function (fav) {
      if (!pl.tracks.some(function (t) { return t.id === fav.id; })) {
        pl.tracks.push(fav);
      }
    });
    saveJson('zm_playlists', state.playlists);
    render();
  }

  function removeOffline(trackId) {
    state.offlineMeta = state.offlineMeta.filter(function (t) { return t.id !== trackId; });
    saveJson('zm_offline', state.offlineMeta);
    if ('caches' in window) {
      caches.open('zyveron-music-offline').then(function (c) {
        c.delete('/offline-audio/' + encodeURIComponent(trackId));
      }).catch(function () {});
    }
    render();
  }

  function streamUrlFor(track, download) {
    var qs = 'action=stream&title=' + encodeURIComponent(track.title)
      + '&artist=' + encodeURIComponent(track.artist)
      + '&duration=' + encodeURIComponent(track.duration || 0);
    if (download) qs += '&download=1';
    return '/api/music.php?' + qs;
  }

  function saveOffline(track) {
    if (!('caches' in window)) {
      window.open(streamUrlFor(track, true), '_blank');
      return;
    }
    var url = streamUrlFor(track, false);
    caches.open('zyveron-music-offline').then(function (cache) {
      return fetch(url).then(function (res) {
        if (!res.ok) throw new Error('Falha ao baixar faixa');
        return cache.put('/offline-audio/' + encodeURIComponent(track.id), res);
      });
    }).then(function () {
      if (!isOffline(track)) {
        state.offlineMeta.unshift(track);
        saveJson('zm_offline', state.offlineMeta);
      }
      render();
    }).catch(function (err) {
      alert(err.message || 'Erro ao salvar offline.');
    });
  }

  function tryClientDirectAudio(track, videoId) {
    var cleanTitle = String(track.title || '').replace(/\([^)]*\)|\[[^\]]*\]/g, '').trim();
    var audiusUrl = 'https://discoveryprovider.audius.co/v1/tracks/search?limit=6&query=' + encodeURIComponent((track.artist || '') + ' ' + cleanTitle);
    return fetch(audiusUrl).then(function (r) { return r.json(); }).then(function (d) {
      var rows = (d && d.data) || [];
      for (var i = 0; i < rows.length; i++) {
        var it = rows[i];
        if (!it || !it.is_streamable || !it.stream || !it.stream.url) continue;
        if (track.duration > 0 && it.duration > 0 && Math.abs(it.duration - track.duration) > 35) continue;
        var hay = ((it.title || '') + ' ' + ((it.user && it.user.name) || '')).toLowerCase();
        var tWord = cleanTitle.toLowerCase().split(/\s+/).filter(function (w) { return w.length >= 3; })[0];
        if (tWord && hay.indexOf(tWord) >= 0) return it.stream.url;
      }
      throw new Error('no-audius');
    }).catch(function () {
      if (!videoId) return '';
      var hosts = ['https://api.piped.private.coffee/streams/', 'https://pipedapi.adminforge.de/streams/'];
      function tryHost(idx) {
        if (idx >= hosts.length) return Promise.resolve('');
        return fetch(hosts[idx] + encodeURIComponent(videoId)).then(function (r) { return r.json(); }).then(function (d) {
          var list = (d && d.audioStreams) || [];
          for (var i = 0; i < list.length; i++) {
            if (list[i] && list[i].url) return list[i].url;
          }
          return tryHost(idx + 1);
        }).catch(function () { return tryHost(idx + 1); });
      }
      return tryHost(0);
    });
  }

  function playAudioDirectUrl(url, track) {
    stopYtAudio();
    audio.src = url;
    audio.play().catch(function () {});
    state.playing = true;
    updateBrowserMediaSession(track);
    render();
  }

  function playRadio(station) {
    stopYtAudio();
    state.queue = [];
    state.queueIdx = -1;
    state.lyrics = [];
    state.plainLyrics = '';
    state.activeLyricIdx = -1;
    var track = {
      id: 'rad_' + station.id,
      title: station.name,
      artist: (station.state ? station.state + ' • ' : '') + 'Rádio Ao Vivo',
      album: station.tags || 'Rádio Online',
      cover: station.favicon || '/assets/icon.svg',
      duration: 0,
      isRadio: true,
      streamUrl: '/api/music.php?action=radio_stream&url=' + encodeURIComponent(station.streamUrl)
    };
    state.currentTrack = track;
    audio.src = track.streamUrl;
    audio.play().catch(function () {});
    state.playing = true;
    updateBrowserMediaSession(track);
    render();
  }

  function playTrack(track, list) {
    if (track && track.isRadio && track.streamUrl) {
      playAudioDirectUrl(track.streamUrl, track);
      return;
    }
    if (Array.isArray(list) && list.length) {
      state.queue = list;
      state.queueIdx = list.findIndex(function (t) { return t.id === track.id; });
    }
    state.currentTrack = track;
    state.lyrics = [];
    state.plainLyrics = '';
    state.activeLyricIdx = -1;
    render();

    var offlineKey = '/offline-audio/' + encodeURIComponent(track.id);
    var offlineCheck = ('caches' in window)
      ? caches.open('zyveron-music-offline').then(function (c) { return c.match(offlineKey); })
      : Promise.resolve(null);

    offlineCheck.then(function (resp) {
      if (resp) {
        return resp.blob().then(function (b) {
          playAudioDirectUrl(URL.createObjectURL(b), track);
        });
      }
      return api('/api/music.php?action=resolve&title=' + encodeURIComponent(track.title) + '&artist=' + encodeURIComponent(track.artist) + '&duration=' + encodeURIComponent(track.duration || 0))
        .then(function (d) {
          if (!state.currentTrack || state.currentTrack.id !== track.id) return;
          if (d.hasStream && d.streamUrl) {
            playAudioDirectUrl(d.streamUrl, track);
            return;
          }
          return tryClientDirectAudio(track, d.videoId).then(function (clientUrl) {
            if (!state.currentTrack || state.currentTrack.id !== track.id) return;
            if (clientUrl) {
              playAudioDirectUrl(clientUrl, track);
            } else if (d.videoId) {
              updateBrowserMediaSession(track);
              playViaYtAudio(d.videoId);
              render();
            }
          });
        })
        .catch(function () {});
    });

    api('/api/music.php?action=lyrics&title=' + encodeURIComponent(track.title) + '&artist=' + encodeURIComponent(track.artist))
      .then(function (d) {
        if (!state.currentTrack || state.currentTrack.id !== track.id) return;
        state.lyrics = parseLrc(d.syncedLyrics || '');
        state.plainLyrics = d.plainLyrics || '';
        render();
      })
      .catch(function () {});
  }

  function toggleShuffle() {
    state.shuffle = !state.shuffle;
    render();
  }

  function cycleRepeat() {
    if (state.repeatMode === 'all') state.repeatMode = 'one';
    else if (state.repeatMode === 'one') state.repeatMode = 'off';
    else state.repeatMode = 'all';
    render();
  }

  function handleTrackEnded() {
    if (state.currentTrack && state.currentTrack.isRadio) return;
    if (state.repeatMode === 'one') {
      if (usingYtAudio && ytAudioPlayer && ytAudioReady) {
        ytAudioPlayer.seekTo(0, true);
        ytAudioPlayer.playVideo();
      } else {
        audio.currentTime = 0;
        audio.play().catch(function () {});
      }
      state.playing = true;
      updateMiniState();
      return;
    }
    playNext(true);
  }

  function playNext(fromEnded) {
    if (!state.queue.length) return;
    var next;
    if (state.shuffle && state.queue.length > 1) {
      do {
        next = Math.floor(Math.random() * state.queue.length);
      } while (next === state.queueIdx);
    } else {
      next = state.queueIdx + 1;
      if (next >= state.queue.length) {
        if (fromEnded === true && state.repeatMode === 'off') {
          state.playing = false;
          updateMiniState();
          return;
        }
        next = 0;
      }
    }
    state.queueIdx = next;
    playTrack(state.queue[next]);
  }

  function playPrev() {
    if (!state.queue.length) return;
    var prev = (state.queueIdx - 1 + state.queue.length) % state.queue.length;
    state.queueIdx = prev;
    playTrack(state.queue[prev]);
  }

  audio.addEventListener('ended', handleTrackEnded);
  audio.addEventListener('play', function () {
    state.playing = true;
    if ('mediaSession' in navigator) navigator.mediaSession.playbackState = 'playing';
    updateMiniState();
  });
  audio.addEventListener('pause', function () {
    state.playing = false;
    if ('mediaSession' in navigator) navigator.mediaSession.playbackState = 'paused';
    updateMiniState();
  });
  audio.addEventListener('error', function () {
    state.playing = false;
    updateMiniState();
  });

  function updateBrowserMediaSession(track) {
    if (!('mediaSession' in navigator) || !track) return;
    try {
      navigator.mediaSession.metadata = new MediaMetadata({
        title: track.title || 'Zyveron Music',
        artist: track.artist || '',
        album: track.album || 'Zyveron Music',
        artwork: track.cover ? [{ src: track.cover, sizes: '512x512', type: 'image/jpeg' }] : []
      });
      navigator.mediaSession.playbackState = 'playing';
      navigator.mediaSession.setActionHandler('play', function () { audio.play().catch(function () {}); });
      navigator.mediaSession.setActionHandler('pause', function () { audio.pause(); });
      navigator.mediaSession.setActionHandler('nexttrack', playNext);
      navigator.mediaSession.setActionHandler('previoustrack', playPrev);
    } catch (_) {}
  }
  function syncProgressUI(cur, dur) {
    var prog = document.getElementById('zm-seek');
    var curEl = document.getElementById('zm-cur-time');
    var durEl = document.getElementById('zm-dur-time');
    if (prog && dur > 0) {
      prog.max = Math.floor(dur);
      prog.value = Math.floor(cur);
    }
    if (curEl) curEl.textContent = fmtTime(cur);
    if (durEl && dur > 0) durEl.textContent = fmtTime(dur);

    if (state.lyrics.length) {
      var idx = -1;
      for (var i = 0; i < state.lyrics.length; i++) {
        if (cur >= state.lyrics[i].time) idx = i;
        else break;
      }
      if (idx !== state.activeLyricIdx) {
        state.activeLyricIdx = idx;
        var box = document.getElementById('zm-lyrics-box');
        if (box) {
          var nodes = box.querySelectorAll('.zm-lyric-line');
          nodes.forEach(function (n, k) {
            n.classList.toggle('active', k === idx);
          });
          if (idx >= 0 && nodes[idx]) {
            nodes[idx].scrollIntoView({ block: 'center', behavior: 'smooth' });
          }
        }
      }
    }
  }

  audio.addEventListener('timeupdate', function () {
    if (!usingYtAudio) syncProgressUI(audio.currentTime, audio.duration);
  });

  function updateMiniState() {
    var btns = document.querySelectorAll('.zm-play-toggle');
    btns.forEach(function (b) { b.textContent = state.playing ? '❚❚' : '▶'; });
  }

  function verifyAuth(force, msgEl) {
    return api('/api/auth.php', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ mac: identity.mac, deviceKey: identity.deviceKey, force: !!force })
    }).then(function (data) {
      state.authenticated = true;
      state.device = data.device;
      loadHome();
      render();
    }).catch(function (err) {
      if (msgEl) {
        msgEl.className = 'zm-gate-msg err';
        msgEl.textContent = err.message;
      }
      renderGate(err.message);
    });
  }

  function loadHome() {
    api('/api/music.php?action=home').then(function (d) {
      state.homeData = d;
      if (!state.ytVideos.length && d.youtubeFeatured) state.ytVideos = d.youtubeFeatured;
      render();
    }).catch(function () {});
  }

  function openArtist(id) {
    state.tab = 'artist';
    state.artistData = null;
    render();
    api('/api/music.php?action=artist&id=' + encodeURIComponent(id)).then(function (d) {
      state.artistData = d;
      render();
    }).catch(function () {});
  }

  function openAlbum(id) {
    state.tab = 'album';
    state.albumData = null;
    render();
    api('/api/music.php?action=album&id=' + encodeURIComponent(id)).then(function (d) {
      state.albumData = d;
      render();
    }).catch(function () {});
  }

  function loadRadios(tag, q) {
    state.radioTag = tag || '';
    state.radioQuery = q || '';
    state.radios = [];
    render();
    var url = '/api/music.php?action=radios&tag=' + encodeURIComponent(state.radioTag) + '&q=' + encodeURIComponent(state.radioQuery);
    api(url).then(function (d) {
      state.radios = d.radios || [];
      render();
    }).catch(function () {});
  }

  function openGenre(genre) {
    state.tab = 'genre';
    state.genreTitle = genre.title;
    state.genreTracks = [];
    render();
    api('/api/music.php?action=genre&q=' + encodeURIComponent(genre.query)).then(function (d) {
      state.genreTracks = d.tracks || [];
      render();
    }).catch(function () {});
  }

  function runSearch(q) {
    q = (q || '').trim();
    if (!q) return;
    state.searchQuery = q;
    state.tab = 'search';
    state.searchResults = null;
    render();
    api('/api/music.php?action=search&q=' + encodeURIComponent(q)).then(function (d) {
      state.searchResults = d;
      render();
    }).catch(function () {});
  }

  function renderGate(errorMessage) {
    app.innerHTML =
      '<div class="zm-gate">' +
        '<div class="zm-gate-card">' +
          '<div class="zm-brand-row">' +
            '<img src="/assets/icon.svg" alt="Zyveron Music">' +
            '<div class="zm-brand-title">Zyveron <span>Music</span></div>' +
          '</div>' +
          '<p class="zm-gate-sub">Envie o <strong>MAC</strong> e a <strong>Device Key</strong> abaixo para seu revendedor ativar no Painel Gestor Zyveron (modo <strong>Zyveron Music</strong>).</p>' +
          '<div class="zm-cred-box">' +
            '<div class="zm-field"><label>MAC Address</label><input id="zm-mac" value="' + esc(identity.mac) + '" maxlength="17"></div>' +
            '<div class="zm-field"><label>Device Key (6 dígitos)</label><input id="zm-key" value="' + esc(identity.deviceKey) + '" maxlength="6"></div>' +
          '</div>' +
          '<button id="zm-connect" class="zm-btn-primary">Já ativei / Conectar</button>' +
          '<div id="zm-gate-msg" class="zm-gate-msg ' + (errorMessage ? 'err' : '') + '">' + esc(errorMessage || '') + '</div>' +
        '</div>' +
      '</div>';

    document.getElementById('zm-connect').onclick = function () {
      identity.mac = document.getElementById('zm-mac').value.trim().toUpperCase();
      identity.deviceKey = document.getElementById('zm-key').value.trim();
      saveJson('zm_identity', identity);
      var msgEl = document.getElementById('zm-gate-msg');
      msgEl.className = 'zm-gate-msg';
      msgEl.textContent = 'Verificando ativação no painel...';
      verifyAuth(true, msgEl);
    };
  }

  function trackListHtml(tracks, listName) {
    if (!tracks || !tracks.length) return '<p style="color:var(--muted);font-size:13px;">Nenhuma música encontrada.</p>';
    return '<div class="zm-tracks">' + tracks.map(function (t, i) {
      var active = state.currentTrack && state.currentTrack.id === t.id ? ' playing' : '';
      var favCls = isFav(t) ? ' active' : '';
      var offCls = isOffline(t) ? ' saved' : '';
      return '<div class="zm-track' + active + '" data-list="' + esc(listName) + '" data-idx="' + i + '">' +
        '<img class="zm-track-cover" src="' + esc(t.cover || '/assets/icon.svg') + '" alt="">' +
        '<div class="zm-track-meta"><strong>' + esc(t.title) + '</strong><small>' + esc(t.artist) + (t.duration ? ' • ' + fmtTime(t.duration) : '') + '</small></div>' +
        '<div class="zm-track-actions">' +
          '<button class="zm-ico-btn zm-btn-fav' + favCls + '" title="Favoritar">♥</button>' +
          '<button class="zm-ico-btn zm-btn-off' + offCls + '" title="Baixar Offline">⬇</button>' +
          (listName === 'playlist' || listName === 'offline'
            ? '<button class="zm-ico-btn zm-btn-rem" title="Remover" style="color:#fda4af;">🗑</button>'
            : '<button class="zm-ico-btn zm-btn-pl" title="Adicionar à lista">＋</button>') +
        '</div>' +
      '</div>';
    }).join('') + '</div>';
  }

  function artistsRowHtml(artists) {
    if (!artists || !artists.length) return '';
    return '<div class="zm-hscroll">' + artists.map(function (a) {
      return '<button class="zm-artist-card" data-artist-id="' + esc(a.id) + '">' +
        '<img src="' + esc(a.picture || '/assets/icon.svg') + '" alt="">' +
        '<strong>' + esc(a.name) + '</strong>' +
      '</button>';
    }).join('') + '</div>';
  }

  function albumsGridHtml(albums) {
    if (!albums || !albums.length) return '';
    return '<div class="zm-albums-grid">' + albums.map(function (al) {
      return '<button class="zm-album-card" data-album-id="' + esc(al.id) + '">' +
        '<img src="' + esc(al.cover || '/assets/icon.svg') + '" alt="">' +
        '<strong>' + esc(al.title) + '</strong>' +
        '<small>' + esc(al.artist || al.releaseDate || '') + '</small>' +
      '</button>';
    }).join('') + '</div>';
  }

  function videoGridHtml(videos) {
    if (!videos || !videos.length) return '<p style="color:var(--muted);font-size:13px;">Carregando vídeos...</p>';
    return '<div class="zm-videos">' + videos.map(function (v) {
      return '<button class="zm-video-card" data-vid="' + esc(v.id) + '" data-vtitle="' + esc(v.title) + '">' +
        '<img src="' + esc(v.thumbnail) + '" alt="">' +
        '<div class="zm-video-info"><strong>' + esc(v.title) + '</strong><small>' + esc(v.channel) + (v.duration ? ' • ' + esc(v.duration) : '') + '</small></div>' +
      '</button>';
    }).join('') + '</div>';
  }

  function renderBody() {
    var h = state.homeData;
    if (state.tab === 'home') {
      if (!h) return '<p style="color:var(--muted);">Carregando catálogo Zyveron Music...</p>';
      var yt = (h.youtubeFeatured && h.youtubeFeatured[0]) || null;
      return '' +
        '<div class="zm-hero-grid">' +
          '<section class="zm-hero">' +
            '<div>' +
              '<h1>Música que inspira, vídeos que divertem!</h1>' +
              '<p>Ouça suas músicas favoritas sem anúncios, acompanhe as letras sincronizadas e baixe para ouvir offline.</p>' +
            '</div>' +
            '<div class="zm-hero-actions">' +
              '<button id="zm-hero-play" class="zm-cta">▶ Reproduzir Agora</button>' +
              '<button id="zm-hero-install" class="zm-cta-sec">📲 Criar Atalho no Celular</button>' +
            '</div>' +
          '</section>' +
          '<section class="zm-yt-feat">' +
            '<div class="zm-sec-head"><h2>▶ YouTube em Destaque</h2><button class="zm-link-btn" data-go="youtube">Ver todos ›</button></div>' +
            (yt ? (
              '<div class="zm-yt-thumb" data-vid="' + esc(yt.id) + '" data-vtitle="' + esc(yt.title) + '">' +
                '<img src="' + esc(yt.thumbnail) + '" alt="">' +
                '<div class="zm-yt-play">▶</div>' +
              '</div>' +
              '<strong style="font-size:13.5px;">' + esc(yt.title) + '</strong>' +
              '<small style="color:var(--muted);font-size:12px;">' + esc(yt.channel) + '</small>'
            ) : '<p style="color:var(--muted);font-size:13px;">Sem destaque disponível.</p>') +
          '</section>' +
        '</div>' +
        '<section>' +
          '<div class="zm-sec-head" style="margin-bottom:12px;"><h2>🎵 Gêneros & Em Alta</h2></div>' +
          '<div class="zm-genres">' + (h.genres || []).map(function (g) {
            return '<button class="zm-genre-card" data-genre="' + esc(g.id) + '" style="background:linear-gradient(135deg,' + esc(g.color) + '66, rgba(10,22,48,0.92));">' +
              '<strong>' + esc(g.title) + '</strong><span>Explorar faixas ›</span>' +
            '</button>';
          }).join('') + '</div>' +
        '</section>' +
        ((h.topArtists && h.topArtists.length) ? (
          '<section>' +
            '<div class="zm-sec-head" style="margin-bottom:12px;"><h2>🎤 Artistas & Discografias</h2></div>' +
            artistsRowHtml(h.topArtists) +
          '</section>'
        ) : '') +
        '<section>' +
          '<div class="zm-sec-head" style="margin-bottom:12px;"><h2>🔥 Músicas em Alta no Brasil</h2></div>' +
          trackListHtml(h.trending || [], 'trending') +
        '</section>';
    }

    if (state.tab === 'music') {
      var list = (h && h.trending) || [];
      return '<div class="zm-sec-head"><h2>🎵 Músicas em Alta</h2></div>' + trackListHtml(list, 'trending');
    }

    if (state.tab === 'genre') {
      return '<div class="zm-sec-head"><h2>🎵 ' + esc(state.genreTitle) + '</h2><button class="zm-link-btn" data-go="home">‹ Voltar</button></div>' +
        (state.genreTracks.length ? trackListHtml(state.genreTracks, 'genre') : '<p style="color:var(--muted);">Carregando faixas...</p>');
    }

    if (state.tab === 'youtube') {
      return '<div class="zm-sec-head"><h2>▶ Vídeos do YouTube (Sem Anúncios)</h2></div>' + videoGridHtml(state.ytVideos);
    }

    if (state.tab === 'radios') {
      var tags = [
        ['', 'Todas BR'],
        ['sertanejo', 'Sertanejo'],
        ['pop', 'Pop'],
        ['rock', 'Rock'],
        ['flashback', 'Flashback'],
        ['gospel', 'Gospel'],
        ['samba', 'Pagode/Samba'],
        ['news', 'Notícias']
      ];
      return '<div class="zm-sec-head"><h2>📻 Rádios Online (Brasil)</h2></div>' +
        '<div class="zm-pl-bar">' + tags.map(function (tg) {
          return '<button class="zm-pl-chip' + (state.radioTag === tg[0] ? ' active' : '') + '" data-rtag="' + esc(tg[0]) + '">' + esc(tg[1]) + '</button>';
        }).join('') + '</div>' +
        '<form id="zm-radio-form" class="zm-inline-form">' +
          '<input id="zm-radio-q" placeholder="Buscar rádio (ex: Antena 1, Jovem Pan, Nativa)..." value="' + esc(state.radioQuery) + '">' +
          '<button type="submit" class="zm-cta">Buscar Rádio</button>' +
        '</form>' +
        (state.radios.length
          ? '<div class="zm-tracks">' + state.radios.map(function (r, idx) {
              var playingRad = state.currentTrack && state.currentTrack.id === ('rad_' + r.id) ? ' playing' : '';
              return '<button class="zm-radio-card' + playingRad + '" data-ridx="' + idx + '">' +
                '<img src="' + esc(r.favicon || '/assets/icon.svg') + '" onerror="this.src=\'/assets/icon.svg\'" alt="">' +
                '<div style="min-width:0;flex:1;"><strong style="display:block;font-size:13.5px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">' + esc(r.name) + '</strong>' +
                '<small style="color:var(--muted);font-size:11.5px;">' + esc((r.state ? r.state + ' • ' : '') + (r.codec || 'MP3') + (r.bitrate ? ' ' + r.bitrate + 'kbps' : '')) + '</small></div>' +
                '<span class="zm-live-badge">AO VIVO</span>' +
              '</button>';
            }).join('') + '</div>'
          : '<p style="color:var(--muted);">Carregando estações de rádio...</p>');
    }

    if (state.tab === 'artist') {
      if (!state.artistData) return '<p style="color:var(--muted);">Carregando discografia...</p>';
      var art = state.artistData.artist || {};
      return '<div class="zm-sec-head"><h2>🎤 ' + esc(art.name || 'Artista') + '</h2><button class="zm-link-btn" data-go="home">‹ Voltar</button></div>' +
        '<div style="display:flex;align-items:center;gap:14px;">' +
          '<img src="' + esc(art.picture || '/assets/icon.svg') + '" style="width:76px;height:76px;border-radius:999px;object-fit:cover;border:2px solid var(--accent-bright);">' +
          '<div><strong style="font-size:18px;">' + esc(art.name) + '</strong><br><small style="color:var(--muted);">Discografia & Principais Faixas</small></div>' +
        '</div>' +
        '<h3 style="font-size:14px;color:var(--accent-bright);">Mais Tocadas</h3>' +
        trackListHtml(state.artistData.topTracks || [], 'artistTracks') +
        ((state.artistData.albums && state.artistData.albums.length)
          ? '<h3 style="font-size:14px;color:var(--accent-bright);margin-top:10px;">Álbuns e Singles</h3>' + albumsGridHtml(state.artistData.albums)
          : '');
    }

    if (state.tab === 'album') {
      if (!state.albumData) return '<p style="color:var(--muted);">Carregando álbum...</p>';
      var alb = state.albumData.album || {};
      return '<div class="zm-sec-head"><h2>💿 ' + esc(alb.title || 'Álbum') + '</h2><button class="zm-link-btn" data-go="home">‹ Voltar</button></div>' +
        '<div style="display:flex;align-items:center;gap:14px;">' +
          '<img src="' + esc(alb.cover || '/assets/icon.svg') + '" style="width:84px;height:84px;border-radius:14px;object-fit:cover;">' +
          '<div><strong style="font-size:17px;">' + esc(alb.title) + '</strong><br><small style="color:var(--muted);">' + esc((alb.artist || '') + (alb.releaseDate ? ' • ' + alb.releaseDate : '')) + '</small></div>' +
        '</div>' +
        trackListHtml(state.albumData.tracks || [], 'albumTracks');
    }

    if (state.tab === 'playlists') {
      if (!state.playlists.length) {
        state.playlists = [{ id: 'pl-1', name: 'Minhas Favoritas', tracks: [] }];
      }
      var activePl = state.playlists.filter(function (p) { return p.id === state.activePlaylistId; })[0] || state.playlists[0];
      state.activePlaylistId = activePl.id;
      return '' +
        '<div class="zm-sec-head"><h2>☰ Minhas Listas</h2></div>' +
        '<form id="zm-new-pl-form" class="zm-inline-form">' +
          '<input id="zm-new-pl-name" placeholder="Nome da nova lista (ex: Treino, Sertanejo)...">' +
          '<button type="submit" class="zm-cta">＋ Criar Lista</button>' +
        '</form>' +
        '<div class="zm-pl-bar">' +
          state.playlists.map(function (p) {
            return '<button class="zm-pl-chip' + (p.id === activePl.id ? ' active' : '') + '" data-pl-select="' + esc(p.id) + '">' + esc(p.name) + ' (' + p.tracks.length + ')</button>';
          }).join('') +
        '</div>' +
        '<div class="zm-pl-bar">' +
          '<button id="zm-import-favs" class="zm-cta-sec">♥ Importar Favoritos para esta lista</button>' +
          '<button id="zm-del-pl" class="zm-cta-sec" style="border-color:rgba(244,63,94,0.4);color:#fda4af;">🗑 Excluir/Limpar Lista</button>' +
        '</div>' +
        trackListHtml(activePl.tracks, 'playlist');
    }

    if (state.tab === 'favorites') {
      return '<div class="zm-sec-head"><h2>♥ Músicas Favoritas</h2></div>' + trackListHtml(state.favorites, 'favorites');
    }

    if (state.tab === 'offline') {
      return '<div class="zm-sec-head"><h2>✈ Modo Offline & Downloads</h2></div>' +
        '<p style="color:var(--muted);font-size:12.5px;">As músicas baixadas ficam salvas no cache do aplicativo para tocar mesmo sem internet.</p>' +
        trackListHtml(state.offlineMeta, 'offline');
    }

    if (state.tab === 'search') {
      if (!state.searchResults) return '<p style="color:var(--muted);">Buscando por "' + esc(state.searchQuery) + '"...</p>';
      return '<div class="zm-sec-head"><h2>🔍 Resultados para "' + esc(state.searchQuery) + '"</h2></div>' +
        ((state.searchResults.artists && state.searchResults.artists.length)
          ? '<h3 style="font-size:14px;color:var(--accent-bright);">Artistas</h3>' + artistsRowHtml(state.searchResults.artists)
          : '') +
        ((state.searchResults.albums && state.searchResults.albums.length)
          ? '<h3 style="font-size:14px;color:var(--accent-bright);margin-top:8px;">Álbuns</h3>' + albumsGridHtml(state.searchResults.albums)
          : '') +
        '<h3 style="font-size:14px;color:var(--accent-bright);margin-top:8px;">Músicas</h3>' +
        trackListHtml(state.searchResults.tracks || [], 'search') +
        '<h3 style="font-size:14px;color:var(--accent-bright);margin-top:12px;">Vídeos do YouTube</h3>' +
        videoGridHtml(state.searchResults.videos || []);
    }

    if (state.tab === 'settings') {
      var exp = state.device && state.device.expirationDate ? new Date(state.device.expirationDate).toLocaleDateString('pt-BR') : 'Ativo';
      return '<div class="zm-sec-head"><h2>⚙ Configurações & Aparelho</h2></div>' +
        '<div class="zm-cred-box" style="max-width:460px;">' +
          '<div><small style="color:var(--muted);">MAC do Aparelho:</small><br><strong>' + esc(identity.mac) + '</strong></div>' +
          '<div><small style="color:var(--muted);">Device Key:</small><br><strong>' + esc(identity.deviceKey) + '</strong></div>' +
          '<div><small style="color:var(--muted);">Validade no Painel:</small><br><strong>' + esc(exp) + '</strong></div>' +
          '<button id="zm-cfg-install" class="zm-btn-primary">📲 Criar Atalho no Celular (Android e iPhone)</button>' +
          '<button id="zm-logout" class="zm-btn-primary" style="background:rgba(244,63,94,0.2);border:1px solid rgba(244,63,94,0.4);">Trocar MAC / Chave</button>' +
        '</div>';
    }
    return '';
  }

  function render() {
    if (!state.authenticated) {
      renderGate('');
      return;
    }

    var now = new Date();
    var clock = now.toLocaleTimeString('pt-BR', { hour: '2-digit', minute: '2-digit' });
    var navItems = [
      ['home', '🏠 Início'],
      ['music', '🎵 Músicas'],
      ['radios', '📻 Rádios'],
      ['youtube', '▶ YouTube'],
      ['playlists', '☰ Minhas Listas'],
      ['favorites', '♥ Favoritos'],
      ['offline', '✈ Offline / Downloads'],
      ['settings', '⚙ Configurações']
    ];

    var html = '<div class="zm-shell">' +
      '<aside class="zm-sidebar">' +
        '<div class="zm-brand-row"><img src="/assets/icon.svg" alt=""><div class="zm-brand-title">Zyveron <span>Music</span></div></div>' +
        navItems.map(function (n, idx) {
          var sep = idx === 7 ? '<div class="zm-nav-sep"></div>' : '';
          return sep + '<button class="zm-nav-btn' + (state.tab === n[0] ? ' active' : '') + '" data-go="' + n[0] + '">' + n[1] + '</button>';
        }).join('') +
      '</aside>' +
      '<main class="zm-main">' +
        '<header class="zm-topbar">' +
          '<div class="zm-mobile-brand"><img src="/assets/icon.svg" alt="">Zyveron <span>Music</span></div>' +
          '<div class="zm-mobile-actions">' +
            '<button class="zm-pill" id="zm-top-install" type="button">📲 Atalho</button>' +
            '<button class="zm-pill" data-go="settings" type="button">⚙ Config</button>' +
          '</div>' +
          '<form id="zm-search-form" class="zm-search">' +
            '<span>🔍</span><input id="zm-search-in" placeholder="Buscar músicas, artistas, vídeos..." value="' + esc(state.searchQuery) + '">' +
          '</form>' +
          '<div class="zm-status-pills">' +
            '<span class="zm-pill">📶 Online</span>' +
            '<span class="zm-pill">🕒 ' + clock + '</span>' +
            '<button class="zm-pill" type="button" style="cursor:pointer;" data-go="settings">⚙ Config</button>' +
          '</div>' +
        '</header>' +
        '<div class="zm-content">' + renderBody() + '</div>' +
      '</main>' +
    '</div>';

    if (state.currentTrack) {
      html += '<div class="zm-mini-player">' +
        '<div class="zm-mini-info" id="zm-open-full">' +
          '<img src="' + esc(state.currentTrack.cover || '/assets/icon.svg') + '" alt="">' +
          '<div><strong>' + esc(state.currentTrack.title) + '</strong><small>' + esc(state.currentTrack.artist) + '</small></div>' +
        '</div>' +
        '<div class="zm-mini-controls">' +
          '<button class="zm-ico-btn zm-mode-btn' + (state.shuffle ? ' on' : '') + '" id="zm-shuffle" title="Aleatório">🔀</button>' +
          '<button class="zm-ico-btn" id="zm-prev">⏮</button>' +
          '<button class="zm-play-circle zm-play-toggle" id="zm-play">' + (state.playing ? '❚❚' : '▶') + '</button>' +
          '<button class="zm-ico-btn" id="zm-next">⏭</button>' +
          '<button class="zm-ico-btn zm-mode-btn' + (state.repeatMode !== 'off' ? ' on' : '') + '" id="zm-repeat" title="Repetir">' + (state.repeatMode === 'one' ? '🔂' : '🔁') + '</button>' +
        '</div>' +
      '</div>';
    }

    html += '<nav class="zm-bottom-nav">' +
      [['home', '🏠', 'Início'], ['music', '🎵', 'Músicas'], ['radios', '📻', 'Rádios'], ['youtube', '▶', 'YouTube'], ['playlists', '☰', 'Listas'], ['offline', '✈', 'Offline']].map(function (b) {
        return '<button class="zm-bnav-btn' + (state.tab === b[0] ? ' active' : '') + '" data-go="' + b[0] + '"><span>' + b[1] + '</span><span>' + b[2] + '</span></button>';
      }).join('') +
    '</nav>';

    if (state.fullPlayer && state.currentTrack) {
      var lyrHtml = state.lyrics.length
        ? state.lyrics.map(function (l, idx) {
            return '<div class="zm-lyric-line' + (idx === state.activeLyricIdx ? ' active' : '') + '">' + esc(l.text) + '</div>';
          }).join('')
        : (state.plainLyrics
            ? '<div style="white-space:pre-line;line-height:1.6;color:#cbd5e1;">' + esc(state.plainLyrics) + '</div>'
            : '<p style="color:var(--muted);">Letra não disponível para esta faixa.</p>');

      var repLabel = state.repeatMode === 'one' ? 'Repetir: Música Atual' : (state.repeatMode === 'all' ? 'Repetir: Todas' : 'Repetir: Desligado');
      var repIcon = state.repeatMode === 'one' ? '🔂' : '🔁';
      html += '<div class="zm-modal">' +
        '<div class="zm-modal-head">' +
          '<button id="zm-close-full" class="zm-pill">⌄ Minimizar</button>' +
          '<span style="font-size:12px;color:var(--muted);">EM REPRODUÇÃO</span>' +
          '<button id="zm-full-dl" class="zm-pill">⬇ Baixar Offline</button>' +
        '</div>' +
        '<div class="zm-now-grid">' +
          '<div>' +
            '<img class="zm-now-art" src="' + esc(state.currentTrack.cover || '/assets/icon.svg') + '" alt="">' +
            '<h2 style="margin-top:16px;font-size:22px;">' + esc(state.currentTrack.title) + '</h2>' +
            '<p style="color:var(--muted);margin-top:4px;">' + esc(state.currentTrack.artist) + '</p>' +
            '<div class="zm-progress-row"><span id="zm-cur-time">' + fmtTime(audio.currentTime) + '</span><input id="zm-seek" type="range" min="0" max="' + Math.floor(audio.duration || 100) + '" value="' + Math.floor(audio.currentTime || 0) + '"><span id="zm-dur-time">' + fmtTime(audio.duration || state.currentTrack.duration) + '</span></div>' +
            '<div style="display:flex;align-items:center;justify-content:center;gap:14px;">' +
              '<button class="zm-ico-btn zm-mode-btn' + (state.shuffle ? ' on' : '') + '" id="zm-f-shuffle" title="Tocar aleatoriamente" style="font-size:19px;">🔀</button>' +
              '<button class="zm-ico-btn" id="zm-f-prev" style="font-size:22px;">⏮</button>' +
              '<button class="zm-play-circle zm-play-toggle" id="zm-f-play" style="width:54px;height:54px;font-size:20px;">' + (state.playing ? '❚❚' : '▶') + '</button>' +
              '<button class="zm-ico-btn" id="zm-f-next" style="font-size:22px;">⏭</button>' +
              '<button class="zm-ico-btn zm-mode-btn' + (state.repeatMode !== 'off' ? ' on' : '') + '" id="zm-f-repeat" title="' + esc(repLabel) + '" style="font-size:19px;">' + repIcon + '</button>' +
            '</div>' +
            '<div style="display:flex;justify-content:center;gap:10px;margin-top:10px;">' +
              '<button class="zm-pill' + (state.shuffle ? ' zm-pill-on' : '') + '" id="zm-f-shuffle-pill" type="button">🔀 ' + (state.shuffle ? 'Aleatório: Ligado' : 'Aleatório: Off') + '</button>' +
              '<button class="zm-pill' + (state.repeatMode !== 'off' ? ' zm-pill-on' : '') + '" id="zm-f-repeat-pill" type="button">' + repIcon + ' ' + esc(repLabel) + '</button>' +
            '</div>' +
          '</div>' +
          '<div class="zm-lyrics-box" id="zm-lyrics-box">' + lyrHtml + '</div>' +
        '</div>' +
      '</div>';
    }

    if (state.ytModalVideo) {
      var isLand = window.innerWidth > window.innerHeight && window.innerWidth <= 1024;
      html += '<div id="zm-yt-modal" class="zm-modal zm-yt-modal' + (isLand ? ' is-landscape' : '') + '">' +
        '<div class="zm-modal-head">' +
          '<strong style="font-size:13px;max-width:58%;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">' + esc(state.ytModalVideo.title) + '</strong>' +
          '<div style="display:flex;gap:8px;">' +
            '<button id="zm-full-yt" class="zm-pill">⛶ Tela Cheia</button>' +
            '<button id="zm-close-yt" class="zm-pill">✕ Fechar</button>' +
          '</div>' +
        '</div>' +
        '<div class="zm-yt-modal-box">' +
          '<iframe id="zm-yt-iframe" class="zm-yt-frame" src="https://www.youtube.com/embed/' + encodeURIComponent(state.ytModalVideo.id) + '?autoplay=1&rel=0&playsinline=0" allow="autoplay; fullscreen; encrypted-media; picture-in-picture" allowfullscreen></iframe>' +
        '</div>' +
      '</div>';
    }

    if (state.pickerTrack) {
      html += '<div class="zm-picker-backdrop" id="zm-picker-bg">' +
        '<div class="zm-picker-card">' +
          '<div class="zm-sec-head"><h2>Adicionar à Lista</h2><button id="zm-picker-close" class="zm-pill">✕</button></div>' +
          '<p style="font-size:12.5px;color:var(--muted);">Escolha a lista para <strong>' + esc(state.pickerTrack.title) + '</strong>:</p>' +
          state.playlists.map(function (p) {
            return '<button class="zm-btn-primary" data-pick-pl="' + esc(p.id) + '">' + esc(p.name) + ' (' + p.tracks.length + ')</button>';
          }).join('') +
        '</div>' +
      '</div>';
    }

    app.innerHTML = html;
    bindEvents();
  }

  function getListByName(name) {
    if (name === 'trending') return (state.homeData && state.homeData.trending) || [];
    if (name === 'genre') return state.genreTracks;
    if (name === 'playlist') {
      var activePl = state.playlists.filter(function (p) { return p.id === state.activePlaylistId; })[0] || state.playlists[0];
      return (activePl && activePl.tracks) || [];
    }
    if (name === 'favorites') return state.favorites;
    if (name === 'offline') return state.offlineMeta;
    if (name === 'artistTracks') return (state.artistData && state.artistData.topTracks) || [];
    if (name === 'albumTracks') return (state.albumData && state.albumData.tracks) || [];
    if (name === 'search') return (state.searchResults && state.searchResults.tracks) || [];
    return [];
  }

  function syncYtOrientation() {
    var modal = document.getElementById('zm-yt-modal');
    if (!modal) return;
    var isLand = window.innerWidth > window.innerHeight && window.innerWidth <= 1024;
    modal.classList.toggle('is-landscape', isLand);
  }
  window.addEventListener('resize', syncYtOrientation);
  window.addEventListener('orientationchange', function () { setTimeout(syncYtOrientation, 120); });

  function bindEvents() {
    document.querySelectorAll('[data-go]').forEach(function (el) {
      el.onclick = function () {
        state.tab = el.getAttribute('data-go');
        if (state.tab === 'radios' && !state.radios.length) {
          loadRadios('', '');
          return;
        }
        render();
      };
    });

    document.querySelectorAll('[data-artist-id]').forEach(function (el) {
      el.onclick = function () { openArtist(el.getAttribute('data-artist-id')); };
    });
    document.querySelectorAll('[data-album-id]').forEach(function (el) {
      el.onclick = function () { openAlbum(el.getAttribute('data-album-id')); };
    });
    document.querySelectorAll('[data-rtag]').forEach(function (el) {
      el.onclick = function () { loadRadios(el.getAttribute('data-rtag'), state.radioQuery); };
    });
    var radForm = document.getElementById('zm-radio-form');
    if (radForm) {
      radForm.onsubmit = function (e) {
        e.preventDefault();
        loadRadios(state.radioTag, document.getElementById('zm-radio-q').value);
      };
    }
    document.querySelectorAll('[data-ridx]').forEach(function (el) {
      el.onclick = function () {
        var r = state.radios[parseInt(el.getAttribute('data-ridx'), 10)];
        if (r) playRadio(r);
      };
    });

    var sForm = document.getElementById('zm-search-form');
    if (sForm) {
      sForm.onsubmit = function (e) {
        e.preventDefault();
        runSearch(document.getElementById('zm-search-in').value);
      };
    }

    var heroBtn = document.getElementById('zm-hero-play');
    if (heroBtn && state.homeData && state.homeData.trending && state.homeData.trending.length) {
      heroBtn.onclick = function () { playTrack(state.homeData.trending[0], state.homeData.trending); };
    }
    var heroInst = document.getElementById('zm-hero-install');
    if (heroInst) heroInst.onclick = triggerInstallShortcut;
    var topInst = document.getElementById('zm-top-install');
    if (topInst) topInst.onclick = triggerInstallShortcut;
    var cfgInst = document.getElementById('zm-cfg-install');
    if (cfgInst) cfgInst.onclick = triggerInstallShortcut;

    document.querySelectorAll('[data-genre]').forEach(function (btn) {
      btn.onclick = function () {
        var gid = btn.getAttribute('data-genre');
        var g = (state.homeData.genres || []).filter(function (x) { return x.id === gid; })[0];
        if (g) openGenre(g);
      };
    });

    document.querySelectorAll('.zm-track').forEach(function (row) {
      var listName = row.getAttribute('data-list');
      var list = getListByName(listName);
      var idx = parseInt(row.getAttribute('data-idx'), 10);
      var track = list[idx];
      if (!track) return;
      row.querySelector('.zm-track-cover').onclick = function () { playTrack(track, list); };
      row.querySelector('.zm-track-meta').onclick = function () { playTrack(track, list); };
      row.querySelector('.zm-btn-fav').onclick = function (e) { e.stopPropagation(); toggleFav(track); };
      row.querySelector('.zm-btn-off').onclick = function (e) { e.stopPropagation(); saveOffline(track); };
      var plBtn = row.querySelector('.zm-btn-pl');
      if (plBtn) plBtn.onclick = function (e) { e.stopPropagation(); addToPlaylist(track); };
      var remBtn = row.querySelector('.zm-btn-rem');
      if (remBtn) {
        remBtn.onclick = function (e) {
          e.stopPropagation();
          if (listName === 'playlist') removeFromPlaylist(state.activePlaylistId, track.id);
          else if (listName === 'offline') removeOffline(track.id);
        };
      }
    });

    var newPlForm = document.getElementById('zm-new-pl-form');
    if (newPlForm) {
      newPlForm.onsubmit = function (e) {
        e.preventDefault();
        var inp = document.getElementById('zm-new-pl-name');
        createPlaylist(inp.value);
      };
    }

    document.querySelectorAll('[data-pl-select]').forEach(function (btn) {
      btn.onclick = function () {
        state.activePlaylistId = btn.getAttribute('data-pl-select');
        render();
      };
    });

    var impBtn = document.getElementById('zm-import-favs');
    if (impBtn) impBtn.onclick = function () { importFavoritesToPlaylist(state.activePlaylistId); };

    var delPlBtn = document.getElementById('zm-del-pl');
    if (delPlBtn) delPlBtn.onclick = function () { deletePlaylist(state.activePlaylistId); };

    var pickClose = document.getElementById('zm-picker-close');
    if (pickClose) pickClose.onclick = function () { state.pickerTrack = null; render(); };

    document.querySelectorAll('[data-pick-pl]').forEach(function (btn) {
      btn.onclick = function () {
        if (state.pickerTrack) addTrackToSpecificPlaylist(btn.getAttribute('data-pick-pl'), state.pickerTrack);
      };
    });

    document.querySelectorAll('[data-vid]').forEach(function (el) {
      el.onclick = function () {
        state.ytModalVideo = { id: el.getAttribute('data-vid'), title: el.getAttribute('data-vtitle') || 'YouTube' };
        render();
      };
    });

    var openFull = document.getElementById('zm-open-full');
    if (openFull) openFull.onclick = function () { state.fullPlayer = true; render(); };
    var closeFull = document.getElementById('zm-close-full');
    if (closeFull) closeFull.onclick = function () { state.fullPlayer = false; render(); };

    var togglePlay = function () {
      if (usingYtAudio && ytAudioPlayer && ytAudioReady) {
        if (state.playing) ytAudioPlayer.pauseVideo();
        else ytAudioPlayer.playVideo();
        return;
      }
      if (audio.paused) audio.play().catch(function () {});
      else audio.pause();
    };
    ['zm-play', 'zm-f-play'].forEach(function (id) {
      var b = document.getElementById(id);
      if (b) b.onclick = togglePlay;
    });
    ['zm-next', 'zm-f-next'].forEach(function (id) {
      var b = document.getElementById(id);
      if (b) b.onclick = function () { playNext(false); };
    });
    ['zm-prev', 'zm-f-prev'].forEach(function (id) {
      var b = document.getElementById(id);
      if (b) b.onclick = playPrev;
    });
    ['zm-shuffle', 'zm-f-shuffle', 'zm-f-shuffle-pill'].forEach(function (id) {
      var b = document.getElementById(id);
      if (b) b.onclick = toggleShuffle;
    });
    ['zm-repeat', 'zm-f-repeat', 'zm-f-repeat-pill'].forEach(function (id) {
      var b = document.getElementById(id);
      if (b) b.onclick = cycleRepeat;
    });

    var seek = document.getElementById('zm-seek');
    if (seek) seek.oninput = function () {
      if (usingYtAudio && ytAudioPlayer && ytAudioReady) {
        ytAudioPlayer.seekTo(Number(seek.value), true);
      } else {
        audio.currentTime = Number(seek.value);
      }
    };

    var dlFull = document.getElementById('zm-full-dl');
    if (dlFull && state.currentTrack) dlFull.onclick = function () { saveOffline(state.currentTrack); };

    var fullYt = document.getElementById('zm-full-yt');
    if (fullYt) {
      fullYt.onclick = function () {
        var modal = document.getElementById('zm-yt-modal');
        var frame = document.getElementById('zm-yt-iframe');
        var target = frame || modal;
        if (target && target.requestFullscreen) {
          target.requestFullscreen().then(function () {
            if (screen.orientation && screen.orientation.lock) {
              screen.orientation.lock('landscape').catch(function () {});
            }
          }).catch(function () {});
        } else if (modal) {
          modal.classList.toggle('is-landscape');
        }
      };
    }

    var closeYt = document.getElementById('zm-close-yt');
    if (closeYt) closeYt.onclick = function () {
      if (document.fullscreenElement && document.exitFullscreen) {
        document.exitFullscreen().catch(function () {});
      }
      state.ytModalVideo = null;
      render();
    };

    var logout = document.getElementById('zm-logout');
    if (logout) {
      logout.onclick = function () {
        state.authenticated = false;
        renderGate('');
      };
    }
  }

  verifyAuth(false, null);
})();
