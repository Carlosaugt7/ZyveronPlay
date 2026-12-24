(function () {
  'use strict';

  // Polyfills leves para Android WebView e iPhone Safari antigos
  if (!String.prototype.padStart) {
    String.prototype.padStart = function (len, fill) {
      var s = String(this);
      var pad = String(fill === undefined ? ' ' : fill);
      while (s.length < len) s = pad + s;
      return s.slice(-Math.max(len, s.length));
    };
  }
  if (!Array.prototype.findIndex) {
    Array.prototype.findIndex = function (pred) {
      for (var i = 0; i < this.length; i++) {
        if (pred(this[i], i, this)) return i;
      }
      return -1;
    };
  }

  var isLegacyIos = /iPad|iPhone|iPod/.test(navigator.userAgent) && !window.MSStream;
  var isMobileDevice = /Android|iPad|iPhone|iPod|Mobile/i.test(navigator.userAgent);
  var SILENT_WAV = 'data:audio/wav;base64,UklGRigAAABXQVZFZm10IBIAAAABAAEARKwAAIhYAQACABAAAABkYXRhAgAAAAEA';
  var toastTimer = null;
  function showToast(msg) {
    var el = document.getElementById('zm-toast');
    if (!el) {
      el = document.createElement('div');
      el.id = 'zm-toast';
      el.setAttribute('role', 'status');
      document.body.appendChild(el);
    }
    el.textContent = msg;
    el.className = 'visible';
    if (toastTimer) clearTimeout(toastTimer);
    toastTimer = setTimeout(function () { el.className = ''; }, 4200);
  }

  var app = document.getElementById('app');
  var audio = document.getElementById('zm-audio');
  var lyricsCache = {};
  var preloadTimer = null;
  var preloadAbortCtrl = null;
  var sleepTimeoutId = null;
  var deferredInstallPrompt = null;

  // Controle de sessão de áudio em 2º plano / tela bloqueada (Músicas, Rádios, Podcasts e Vídeos!)
  var userPaused = false;
  var lastHiddenTs = 0;
  var autoResumeCount = 0;
  var consecutiveTrackErrors = 0;
  var triedFreshForId = '';
  var radioReconnectTimer = null;
  var radioWatchdogTimer = null;
  var radioReconnectAttempts = 0;
  var radioLastAdvanceTs = 0;
  var radioLastCurrentTime = -1;
  var lastPositionStateTs = 0;
  var playbackRequestId = 0;
  var startupTimer = null;
  var audioHasStarted = false;
  var fallbackRequestId = 0;

  function cancelPendingPreload() {
    if (preloadTimer) {
      clearTimeout(preloadTimer);
      preloadTimer = null;
    }
    if (preloadAbortCtrl) {
      try { preloadAbortCtrl.abort(); } catch (_) {}
      preloadAbortCtrl = null;
    }
  }

  function clearStartupTimer() {
    if (startupTimer) {
      clearTimeout(startupTimer);
      startupTimer = null;
    }
  }

  function isCurrentPlayback(requestId, track) {
    return requestId === playbackRequestId && state.currentTrack && track && state.currentTrack.id === track.id;
  }

  function clearRadioTimers() {
    if (radioReconnectTimer) {
      clearTimeout(radioReconnectTimer);
      radioReconnectTimer = null;
    }
    if (radioWatchdogTimer) {
      clearInterval(radioWatchdogTimer);
      radioWatchdogTimer = null;
    }
  }

  function startRadioWatchdog() {
    if (radioWatchdogTimer) return;
    radioWatchdogTimer = setInterval(function () {
      var cur = state.currentTrack;
      if (!cur || !cur.isRadio || userPaused || (state.ytModalVideo && !state.ytModalVideo.handedToBg)) {
        if (radioWatchdogTimer) {
          clearInterval(radioWatchdogTimer);
          radioWatchdogTimer = null;
        }
        return;
      }
      if (!audio.paused && audioHasStarted) {
        var ct = Number(audio.currentTime || 0);
        if (ct !== radioLastCurrentTime) {
          radioLastCurrentTime = ct;
          radioLastAdvanceTs = Date.now();
        } else if (radioLastAdvanceTs > 0 && (Date.now() - radioLastAdvanceTs) > 20000 && navigator.onLine !== false) {
          radioLastAdvanceTs = Date.now();
          scheduleRadioReconnect();
        }
      }
    }, 5000);
  }

  window.addEventListener('beforeinstallprompt', function (e) {
    e.preventDefault();
    deferredInstallPrompt = e;
  });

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
    navigator.serviceWorker.addEventListener('controllerchange', function () {
      if (!window.__zmSwReloaded) {
        window.__zmSwReloaded = true;
        try { if (!state.playing) window.location.reload(); } catch (_) {}
      }
    });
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
    ytQuery: '',
    ytLoading: false,
    ytError: '',
    radios: [],
    radiosLoading: false,
    radioTag: '',
    radioQuery: '',
    radioState: '',
    favRadios: loadJson('zm_fav_radios', []),
    podcasts: [],
    podcastsLoading: false,
    podcastQuery: '',
    activePodcast: null,
    podcastEpisodes: [],
    episodesLoading: false,
    episodesError: '',
    artistData: null,
    albumData: null,
    favorites: loadJson('zm_favorites', []),
    recentTracks: loadJson('zm_recent', []),
    playlists: loadJson('zm_playlists', [{ id: 'pl-1', name: 'Minhas Favoritas', tracks: [] }]),
    activePlaylistId: null,
    pickerTrack: null,
    sleepModal: false,
    sleepUntil: 0,
    sleepEndOfTrack: false,
    offlineMeta: loadJson('zm_offline', []),
    queue: [],
    queueIdx: -1,
    currentTrack: null,
    playing: false,
    loadingAudio: false,
    shuffle: false,
    repeatMode: 'all',
    fullPlayer: false,
    playerPanelTab: 'lyrics',
    ytModalVideo: null,
    ytForceFull: false,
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

  function sanitizeImageUrl(url, fallback) {
    var fb = fallback || '/assets/icon.svg';
    var s = String(url || '').trim();
    if (!s) return fb;
    if (s.indexOf('/') === 0) return s;
    if (/^http:\/\//i.test(s)) s = 'https://' + s.slice(7);
    if (!/^https:\/\//i.test(s)) return fb;
    if (/facebook\.com\/photo|\.html?(\?|$)|\.php\?/i.test(s)) return fb;
    return s;
  }

  function radioIconUrl(url, fallback) {
    var fb = fallback || '/assets/icon.svg';
    var s = String(url || '').trim();
    if (!s) return fb;
    if (s.indexOf('/api/music.php?action=radio_icon') === 0 || s.indexOf('/assets/') === 0) return s;
    if (/^http:\/\//i.test(s)) s = 'https://' + s.slice(7);
    if (!/^https:\/\//i.test(s) || /facebook\.com\/photo|\.html?(\?|$)/i.test(s)) return fb;
    return '/api/music.php?action=radio_icon&u=' + encodeURIComponent(s);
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
    var qs = 'action=stream&id=' + encodeURIComponent((track && track.id) || '')
      + '&title=' + encodeURIComponent((track && track.title) || '')
      + '&artist=' + encodeURIComponent((track && track.artist) || '')
      + '&duration=' + encodeURIComponent((track && track.duration) || 0);
    if (track && track.videoId) qs += '&videoId=' + encodeURIComponent(track.videoId);
    if (download) qs += '&download=1';
    else if (track && isOffline(track)) qs += '&offline=1';
    return '/api/music.php?' + qs;
  }

  function saveOffline(track) {
    if (!('caches' in window)) {
      var a = document.createElement('a');
      a.href = streamUrlFor(track, true);
      a.download = ((track && track.title) || 'musica') + '.mp3';
      document.body.appendChild(a);
      a.click();
      document.body.removeChild(a);
      return;
    }
    showToast('⬇ Preparando download offline de "' + (track.title || 'faixa') + '"...');
    var url = streamUrlFor(track, false);
    caches.open('zyveron-music-offline').then(function (cache) {
      return fetch(url).then(function (res) {
        var ct = String(res.headers.get('Content-Type') || '').toLowerCase();
        if (!res.ok || ct.indexOf('audio/') !== 0) throw new Error('Áudio indisponível para salvar offline no momento.');
        return cache.put('/offline-audio/' + encodeURIComponent(track.id), res);
      });
    }).then(function () {
      if (!isOffline(track)) {
        state.offlineMeta.unshift(track);
        saveJson('zm_offline', state.offlineMeta);
      }
      showToast('✓ Salva para ouvir offline!');
      render();
    }).catch(function (err) {
      showToast((err && err.message) || 'Erro ao salvar offline.');
    });
  }

  function playAudioDirectUrl(url, track) {
    clearRadioTimers();
    clearStartupTimer();
    userPaused = false;
    autoResumeCount = 0;
    audioHasStarted = false;
    var requestId = ++playbackRequestId;
    var playPromise = null;
    state.playing = false;
    state.loadingAudio = true;
    updateMiniState();

    if (!url || String(url).trim() === '') {
      state.loadingAudio = false;
      state.playing = false;
      updateMiniState();
      showToast('A faixa não tem URL de áudio. Escolha outra música.');
      return;
    }

    try {
      audio.pause();
      audio.removeAttribute('src');
      audio.src = url;
      audio.load();
      playPromise = audio.play();
      if (playPromise && typeof playPromise.then === 'function') {
        playPromise.then(function () {
          if (isCurrentPlayback(requestId, track)) {
            audioHasStarted = true;
            clearStartupTimer();
            fallbackRequestId = 0;
            state.loadingAudio = false;
            state.playing = true;
            updateMiniState();
          }
        }).catch(function (err) {
          if (!isCurrentPlayback(requestId, track)) return;
          if (err && err.name === 'AbortError') return;
          clearStartupTimer();
          if (track && track.isRadio && !track.usingProxy && track.proxyUrl) {
            track.usingProxy = true;
            track.streamUrl = track.proxyUrl;
            playAudioDirectUrl(track.proxyUrl, track);
            return;
          }
          state.loadingAudio = false;
          state.playing = false;
          updateMiniState();
          if (err && err.name === 'NotAllowedError') {
            showToast('Toque em ▶ para liberar o áudio neste aparelho.');
          } else if (track && track.isPodcast && !track.usingProxy && track.proxyUrl) {
            track.usingProxy = true;
            track.streamUrl = track.proxyUrl;
            playAudioDirectUrl(track.proxyUrl, track);
          } else if (track && track.isRadio) {
            scheduleRadioReconnect();
          } else {
            handleAudioStartFailure(track, requestId, 'Não foi possível iniciar esta faixa.');
          }
        });
      } else if (playPromise && typeof playPromise.catch === 'function') {
        playPromise.catch(function (err) {
          if (!isCurrentPlayback(requestId, track) || (err && err.name === 'AbortError')) return;
          state.loadingAudio = false;
          if (err && err.name === 'NotAllowedError') {
            showToast('Toque em ▶ para liberar o áudio neste aparelho.');
            return;
          }
          handleAudioStartFailure(track, requestId, 'Não foi possível iniciar esta faixa.');
        });
      }
    } catch (err) {
      state.loadingAudio = false;
      if (isCurrentPlayback(requestId, track)) {
        handleAudioStartFailure(track, requestId, 'Não foi possível iniciar esta faixa.');
      }
    }

    var waitLimit = (track && track.isRadio && !track.usingProxy) ? 7000 : 25000;
    startupTimer = setTimeout(function () {
      if (!isCurrentPlayback(requestId, track) || audioHasStarted || userPaused) return;
      if (track && (track.isRadio || track.isPodcast)) {
        if (!track.usingProxy && track.proxyUrl) {
          track.usingProxy = true;
          track.streamUrl = track.proxyUrl;
          playAudioDirectUrl(track.proxyUrl, track);
        } else if (track.isRadio) {
          scheduleRadioReconnect();
        } else {
          state.loadingAudio = false;
          state.playing = false;
          updateMiniState();
          showToast('O episódio não iniciou. Toque em ▶ para tentar novamente.');
        }
        return;
      }
      // If neither the play() promise nor the `playing` event confirms startup,
      // recover even when the browser reports HAVE_CURRENT_DATA but is stalled.
      // readyState >= 2 alone does not mean audio output has actually started.
      state.loadingAudio = false;
      updateMiniState();
      handleAudioStartFailure(track, requestId, 'A faixa demorou para iniciar.');
    }, waitLimit);

    updateBrowserMediaSession(track);
    render();
  }

  function handleAudioStartFailure(track, requestId, message) {
    if (!isCurrentPlayback(requestId, track) || userPaused || (track && track.isRadio)) return;
    clearStartupTimer();
    state.playing = false;
    updateMiniState();
    // Reuse the existing one-time fresh URL and client-side fallbacks.
    if (fallbackRequestId !== requestId) {
      fallbackRequestId = requestId;
      if (audio.error) {
        audio.dispatchEvent(new Event('error'));
      } else {
        // A silent timeout is treated like an HTMLMediaElement load error.
        var retryError = new Event('error');
        audio.dispatchEvent(retryError);
      }
      return;
    }
    showToast(message + ' Toque em ▶ para tentar novamente.');
  }

  function retryCurrentTrackFromGesture() {
    var track = state.currentTrack;
    if (!track) return;
    if (track.isRadio || track.isPodcast) {
      playAudioDirectUrl(track.streamUrl, track);
      return;
    }
    playAudioDirectUrl(streamUrlFor(track, false) + '&_retry=' + Date.now(), track);
  }

  function pushRecent(track) {
    if (!track || track.isRadio || track.isPodcast) return;
    state.recentTracks = [track].concat(state.recentTracks.filter(function (t) { return t.id !== track.id; })).slice(0, 25);
    saveJson('zm_recent', state.recentTracks);
  }

  function isFavRadio(id) {
    return state.favRadios.some(function (r) { return r.id === id; });
  }

  function toggleFavRadio(station) {
    if (isFavRadio(station.id)) {
      state.favRadios = state.favRadios.filter(function (r) { return r.id !== station.id; });
    } else {
      state.favRadios.unshift(station);
    }
    saveJson('zm_fav_radios', state.favRadios);
    render();
  }

  var activeRadioList = [];
  var activeRadioIdx = -1;

  function playRadio(station, stationList, stationIdx) {
    if (Array.isArray(stationList) && stationList.length) {
      activeRadioList = stationList;
      activeRadioIdx = typeof stationIdx === 'number' ? stationIdx : stationList.indexOf(station);
    }
    radioReconnectAttempts = 0;
    radioLastAdvanceTs = Date.now();
    radioLastCurrentTime = -1;
    state.queue = [];
    state.queueIdx = -1;
    state.lyrics = [];
    state.plainLyrics = '';
    state.activeLyricIdx = -1;
    var rawStream = String(station.streamUrl || '').trim();
    var proxyUrl = '/api/music.php?action=radio_stream&url=' + encodeURIComponent(rawStream);
    var isHttpsDirect = /^https:\/\//i.test(rawStream);
    var track = {
      id: 'rad_' + station.id,
      title: station.name,
      artist: (station.state ? station.state + ' • ' : '') + 'Rádio Ao Vivo',
      album: station.tags || 'Rádio Online',
      cover: radioIconUrl(station.favicon, '/assets/icon-512.png'),
      duration: 0,
      isRadio: true,
      directUrl: isHttpsDirect ? rawStream : '',
      proxyUrl: proxyUrl,
      usingProxy: !isHttpsDirect,
      streamUrl: isHttpsDirect ? rawStream : proxyUrl
    };
    state.currentTrack = track;
    playAudioDirectUrl(track.streamUrl, track);
  }

  function stepRadioStation(delta) {
    var list = activeRadioList && activeRadioList.length ? activeRadioList : (state.radios.length ? state.radios : state.favRadios);
    if (!list || !list.length) return;
    var nextIdx = ((activeRadioIdx >= 0 ? activeRadioIdx : 0) + delta + list.length) % list.length;
    activeRadioIdx = nextIdx;
    playRadio(list[nextIdx], list, nextIdx);
  }

  function scheduleRadioReconnect() {
    var cur = state.currentTrack;
    if (!cur || !cur.isRadio || userPaused || (state.ytModalVideo && !state.ytModalVideo.handedToBg)) return;
    clearRadioTimers();
    if (!cur.usingProxy && cur.proxyUrl) {
      cur.usingProxy = true;
      cur.streamUrl = cur.proxyUrl;
      playAudioDirectUrl(cur.proxyUrl, cur);
      return;
    }
    if (radioReconnectAttempts >= 6) return;
    var delays = [1200, 2400, 4000, 6000, 8000, 10000];
    var waitMs = delays[radioReconnectAttempts] || 6000;
    radioReconnectAttempts++;
    radioReconnectTimer = setTimeout(function () {
      if (!state.currentTrack || !state.currentTrack.isRadio || userPaused || (state.ytModalVideo && !state.ytModalVideo.handedToBg)) return;
      var base = state.currentTrack.usingProxy ? state.currentTrack.proxyUrl : (state.currentTrack.directUrl || state.currentTrack.proxyUrl);
      var sep = base.indexOf('?') >= 0 ? '&' : '?';
      playAudioDirectUrl(base + sep + '_reconnect=' + Date.now(), state.currentTrack);
    }, waitMs);
  }

  function playPodcastEpisode(ep, podcast) {
    state.queue = [];
    state.queueIdx = -1;
    state.lyrics = [];
    state.plainLyrics = ep.pubDate ? 'Publicado em ' + ep.pubDate : '';
    state.activeLyricIdx = -1;
    var rawEpUrl = String(ep.audioUrl || '').trim();
    var epStream = /^https:\/\//i.test(rawEpUrl)
      ? rawEpUrl
      : ('/api/music.php?action=radio_stream&url=' + encodeURIComponent(rawEpUrl));
    var track = {
      id: ep.id,
      title: ep.title,
      artist: (podcast && podcast.title) || 'Podcast',
      album: (podcast && podcast.author) || 'Podcast',
      cover: (podcast && podcast.cover) || '/assets/icon-512.png',
      duration: 0,
      isPodcast: true,
      proxyUrl: '/api/music.php?action=radio_stream&url=' + encodeURIComponent(rawEpUrl),
      usingProxy: !/^https:\/\//i.test(rawEpUrl),
      streamUrl: epStream
    };
    state.currentTrack = track;
    playAudioDirectUrl(track.streamUrl, track);
  }

  function warmNextTrackOnServer(track, signal) {
    if (!track || track.isRadio || track.isPodcast || track.isYoutubeBg) return Promise.resolve();
    var url = '/api/music.php?action=warm&title=' + encodeURIComponent(track.title)
      + '&artist=' + encodeURIComponent(track.artist)
      + '&duration=' + encodeURIComponent(track.duration || 0);
    return fetch(url, signal ? { signal: signal } : undefined).catch(function () {});
  }

  function fetchLyricsSmart(track, signal) {
    if (lyricsCache[track.id]) return Promise.resolve(lyricsCache[track.id]);
    var url = '/api/music.php?action=lyrics&title=' + encodeURIComponent(track.title)
      + '&artist=' + encodeURIComponent(track.artist);
    return api(url, signal ? { signal: signal } : undefined).then(function (d) {
      lyricsCache[track.id] = d;
      return d;
    });
  }

  function preloadNextTrack() {
    cancelPendingPreload();
    if (!state.queue.length || state.queue.length < 2) return;
    preloadTimer = setTimeout(function () {
      var nextIdx = (state.queueIdx + 1) % state.queue.length;
      var nextTrack = state.queue[nextIdx];
      if (!nextTrack || nextTrack.isRadio || nextTrack.isPodcast || nextTrack.isYoutubeBg) return;
      preloadAbortCtrl = typeof AbortController !== 'undefined' ? new AbortController() : null;
      var sig = preloadAbortCtrl ? preloadAbortCtrl.signal : null;
      warmNextTrackOnServer(nextTrack, sig);
      fetchLyricsSmart(nextTrack, sig).catch(function () {});
    }, 2200);
  }

  function playTrack(track, list) {
    if (!track) return;
    cancelPendingPreload();
    if ((track.isRadio || track.isPodcast) && track.streamUrl) {
      state.currentTrack = track;
      playAudioDirectUrl(track.streamUrl, track);
      return;
    }
    pushRecent(track);
    if (Array.isArray(list) && list.length) {
      state.queue = list;
      state.queueIdx = list.findIndex(function (t) { return t.id === track.id; });
    }
    state.currentTrack = track;
    triedFreshForId = '';
    consecutiveTrackErrors = 0;
    var cachedLyr = lyricsCache[track.id];
    state.lyrics = cachedLyr ? parseLrc(cachedLyr.syncedLyrics || '') : [];
    state.plainLyrics = cachedLyr ? (cachedLyr.plainLyrics || '') : '';
    state.activeLyricIdx = -1;

    // Reprodução 100% SÍNCRONA via <audio> nativo: mantém a sessão de áudio ativa no iOS e Android mesmo com tela bloqueada!
    // Se a faixa foi salva Offline, o Service Worker (sw.js) intercepta /api/music.php?action=stream&id=... e entrega do cache local!
    playAudioDirectUrl(streamUrlFor(track, false), track);
    preloadNextTrack();

    if (!cachedLyr) {
      fetchLyricsSmart(track).then(function (d) {
        if (!state.currentTrack || state.currentTrack.id !== track.id) return;
        state.lyrics = parseLrc(d.syncedLyrics || '');
        state.plainLyrics = d.plainLyrics || '';
        render();
      }).catch(function () {});
    }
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

  function pauseAllPlayback() {
    userPaused = true;
    playbackRequestId++;
    cancelPendingPreload();
    clearRadioTimers();
    clearStartupTimer();
    try {
      audio.pause();
      if (!audioHasStarted) {
        audio.removeAttribute('src');
        audio.load();
      }
    } catch (_) {}
    state.loadingAudio = false;
    state.playing = false;
    if ('mediaSession' in navigator) {
      try { navigator.mediaSession.playbackState = 'paused'; } catch (_) {}
    }
    updateMiniState();
  }

  function unlockAudioElementFromGesture() {
    try {
      audio.src = SILENT_WAV;
      var p = audio.play();
      if (p && p.then) {
        p.then(function () {
          if (!state.currentTrack || (state.ytModalVideo && !state.ytModalVideo.handedToBg)) {
            try { audio.pause(); } catch (_) {}
          }
        }).catch(function () {});
      }
    } catch (_) {}
  }

  function playYoutubeVideoAsBackgroundAudio(video, keepModalOpen) {
    if (!video || !video.id) return;
    var ifr = document.getElementById('zm-yt-iframe');
    if (ifr) {
      try {
        if (ifr.contentWindow) {
          ifr.contentWindow.postMessage('{"event":"command","func":"pauseVideo","args":""}', '*');
        }
      } catch (_) {}
      ifr.src = 'about:blank';
    }
    var bgTrack = {
      id: 'ytbg_' + video.id,
      videoId: video.id,
      title: video.title || 'Vídeo YouTube',
      artist: 'YouTube • Áudio em 2º Plano',
      album: 'Zyveron Music Video',
      cover: 'https://i.ytimg.com/vi/' + video.id + '/hqdefault.jpg',
      duration: 0,
      isYoutubeBg: true
    };
    if (keepModalOpen && state.ytModalVideo) {
      state.ytModalVideo.handedToBg = true;
    } else {
      state.ytForceFull = false;
      state.ytModalVideo = null;
    }
    state.queue = [];
    state.queueIdx = -1;
    state.lyrics = [];
    state.plainLyrics = '';
    state.activeLyricIdx = -1;
    state.currentTrack = bgTrack;
    triedFreshForId = '';
    consecutiveTrackErrors = 0;
    playAudioDirectUrl(streamUrlFor(bgTrack, false), bgTrack);
  }

  document.addEventListener('visibilitychange', function () {
    if (document.hidden) {
      lastHiddenTs = Date.now();
      // Em celulares/tablets, transfere automaticamente o áudio do vídeo aberto para o player nativo de 2º plano ao bloquear a tela!
      // Em computadores, o iframe do YouTube já continua tocando normalmente em outra aba sem eco.
      if (state.ytModalVideo && !state.ytModalVideo.handedToBg) {
        if (isMobileDevice) {
          playYoutubeVideoAsBackgroundAudio(state.ytModalVideo, true);
        }
        return;
      }
      if (state.currentTrack && !userPaused) {
        if ('mediaSession' in navigator) {
          try { navigator.mediaSession.playbackState = 'playing'; } catch (_) {}
        }
        if (audio.paused && !audio.ended) {
          audio.play().catch(function () {});
        }
      }
    } else {
      if (state.ytModalVideo && state.ytModalVideo.handedToBg) {
        render();
      } else if (state.currentTrack && !userPaused && audio.paused && !audio.ended) {
        audio.play().catch(function () {});
      }
    }
  });

  window.addEventListener('online', function () {
    if (state.currentTrack && state.currentTrack.isRadio && !userPaused && !state.ytModalVideo && audio.paused) {
      radioReconnectAttempts = 0;
      scheduleRadioReconnect();
    }
  });

  function clearSleepTimeout() {
    if (sleepTimeoutId) {
      clearTimeout(sleepTimeoutId);
      sleepTimeoutId = null;
    }
  }

  function setSleepTimer(minutes) {
    state.sleepModal = false;
    clearSleepTimeout();
    if (minutes === 'end') {
      state.sleepUntil = 0;
      state.sleepEndOfTrack = true;
    } else if (Number(minutes) > 0) {
      state.sleepEndOfTrack = false;
      var ms = Number(minutes) * 60000;
      state.sleepUntil = Date.now() + ms;
      sleepTimeoutId = setTimeout(function () {
        state.sleepUntil = 0;
        sleepTimeoutId = null;
        pauseAllPlayback();
        render();
      }, ms);
    } else {
      state.sleepUntil = 0;
      state.sleepEndOfTrack = false;
    }
    render();
  }

  function sleepLabel() {
    if (state.sleepEndOfTrack) return '🌙 Fim da faixa';
    if (state.sleepUntil > Date.now()) {
      var mins = Math.max(1, Math.ceil((state.sleepUntil - Date.now()) / 60000));
      return '🌙 ' + mins + 'm';
    }
    return '🌙 Timer';
  }

  function sharePlaylist(pl) {
    if (!pl) return;
    var payload = { n: pl.name, t: pl.tracks.slice(0, 60) };
    var encoded = btoa(unescape(encodeURIComponent(JSON.stringify(payload))));
    var shareUrl = window.location.origin + '/?pl=' + encodeURIComponent(encoded);
    if (navigator.share) {
      navigator.share({ title: 'Playlist: ' + pl.name, text: 'Ouça minha lista "' + pl.name + '" no Zyveron Music!', url: shareUrl }).catch(function () {});
      return;
    }
    if (navigator.clipboard && navigator.clipboard.writeText) {
      navigator.clipboard.writeText(shareUrl).then(function () {
        alert('Link da lista "' + pl.name + '" copiado! Envie para quem quiser importar.');
      }).catch(function () {
        prompt('Copie o link da lista:', shareUrl);
      });
    } else {
      prompt('Copie o link da lista:', shareUrl);
    }
  }

  function importPlaylistFromText(raw) {
    raw = (raw || '').trim();
    if (!raw) return;
    try {
      var code = raw;
      if (raw.indexOf('pl=') >= 0) {
        var u = new URL(raw);
        code = u.searchParams.get('pl') || '';
      }
      var parsed = JSON.parse(decodeURIComponent(escape(atob(code))));
      if (parsed && parsed.n && Array.isArray(parsed.t)) {
        var pl = { id: 'pl-' + Date.now(), name: String(parsed.n).slice(0, 50), tracks: parsed.t };
        state.playlists.push(pl);
        state.activePlaylistId = pl.id;
        saveJson('zm_playlists', state.playlists);
        alert('Lista "' + pl.name + '" importada com ' + pl.tracks.length + ' faixas!');
        state.tab = 'playlists';
        render();
        return;
      }
    } catch (_) {}
    alert('Link ou código de playlist inválido.');
  }

  function checkSharedUrlImport() {
    try {
      var sp = new URLSearchParams(window.location.search);
      var plParam = sp.get('pl');
      if (plParam) {
        importPlaylistFromText('https://x/?pl=' + encodeURIComponent(plParam));
        window.history.replaceState({}, '', '/');
      }
    } catch (_) {}
  }

  function handleTrackEnded() {
    if (state.currentTrack && state.currentTrack.isRadio) {
      if (!userPaused) scheduleRadioReconnect();
      return;
    }
    if (!audioHasStarted && state.currentTrack && !state.currentTrack.isPodcast) return;
    if (state.sleepEndOfTrack) {
      state.sleepEndOfTrack = false;
      pauseAllPlayback();
      render();
      return;
    }
    if (state.repeatMode === 'one') {
      userPaused = false;
      audio.currentTime = 0;
      audio.play().catch(function () {});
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
  audio.addEventListener('playing', function () {
    audioHasStarted = true;
    clearStartupTimer();
    fallbackRequestId = 0;
    state.loadingAudio = false;
    state.playing = true;
    autoResumeCount = 0;
    consecutiveTrackErrors = 0;
    radioReconnectAttempts = 0;
    radioLastAdvanceTs = Date.now();
    if (state.currentTrack && state.currentTrack.isRadio) {
      startRadioWatchdog();
    }
    if ('mediaSession' in navigator) {
      try { navigator.mediaSession.playbackState = 'playing'; } catch (_) {}
    }
    updateMiniState();
  });
  audio.addEventListener('play', function () {
    state.playing = true;
    if ('mediaSession' in navigator) {
      try { navigator.mediaSession.playbackState = 'playing'; } catch (_) {}
    }
    updateMiniState();
  });
  audio.addEventListener('pause', function () {
    // Impede pausa espúria disparada por navegadores mobile no momento da transição para tela bloqueada / 2º plano
    if (!userPaused && !audio.ended && !state.ytModalVideo && state.currentTrack) {
      var justBackgrounded = document.hidden || (Date.now() - lastHiddenTs < 2000);
      if (justBackgrounded && autoResumeCount < 2) {
        autoResumeCount++;
        setTimeout(function () {
          if (!userPaused && state.currentTrack && !state.ytModalVideo && audio.paused && !audio.ended) {
            audio.play().catch(function () {});
          }
        }, 90);
        return;
      }
    }
    if (userPaused) {
      state.loadingAudio = false;
    }
    state.playing = false;
    if ('mediaSession' in navigator) {
      try { navigator.mediaSession.playbackState = 'paused'; } catch (_) {}
    }
    updateMiniState();
  });
  audio.addEventListener('stalled', function () {
    if (state.currentTrack && state.currentTrack.isRadio && !userPaused && !(state.ytModalVideo && !state.ytModalVideo.handedToBg)) {
      radioLastAdvanceTs = Date.now() - 14000;
    }
  });
  audio.addEventListener('error', function () {
    var cur = state.currentTrack;
    var requestId = playbackRequestId;
    clearStartupTimer();
    state.loadingAudio = false;
    if (!cur || userPaused || (state.ytModalVideo && !state.ytModalVideo.handedToBg)) {
      state.playing = false;
      updateMiniState();
      return;
    }
    if (cur.isRadio) {
      scheduleRadioReconnect();
      return;
    }
    if (cur.isPodcast && !cur.usingProxy && cur.proxyUrl) {
      cur.usingProxy = true;
      cur.streamUrl = cur.proxyUrl;
      playAudioDirectUrl(cur.proxyUrl, cur);
      return;
    }
    // Se a música já tocava e o link expirou no meio, renova 1 vez no servidor
    if (!isOffline(cur) && triedFreshForId !== cur.id && Number(audio.currentTime || 0) > 1) {
      triedFreshForId = cur.id;
      playAudioDirectUrl(streamUrlFor(cur, false) + '&fresh=1&_t=' + Date.now(), cur);
      return;
    }
    state.playing = false;
    updateMiniState();
    if (state.queue.length > 1 && consecutiveTrackErrors < 1) {
      consecutiveTrackErrors++;
      showToast('"' + (cur.title || 'Faixa') + '" indisponível no momento, indo para a próxima...');
      setTimeout(function () {
        if (isCurrentPlayback(requestId, cur) && !userPaused) playNext(true);
      }, 600);
      return;
    }
    showToast('Não foi possível tocar esta faixa agora. Toque em ▶ para tentar de novo ou escolha outra.');
  });

  function resolveAbsoluteUrl(src) {
    if (!src) return window.location.origin + '/assets/icon-512.png';
    try { return new URL(src, window.location.origin).href; } catch (_) { return src; }
  }

  function guessImageMime(url) {
    var low = String(url || '').toLowerCase();
    if (low.indexOf('.png') >= 0) return 'image/png';
    if (low.indexOf('.webp') >= 0) return 'image/webp';
    if (low.indexOf('.svg') >= 0) return 'image/svg+xml';
    return 'image/jpeg';
  }

  function updateBrowserMediaSession(track) {
    if (!('mediaSession' in navigator) || !track) return;
    try {
      var artList = [];
      if (track.cover && String(track.cover).indexOf('.svg') < 0) {
        var absCover = resolveAbsoluteUrl(track.cover);
        artList.push({ src: absCover, sizes: '512x512', type: guessImageMime(absCover) });
      }
      artList.push({ src: resolveAbsoluteUrl('/assets/icon-512.png'), sizes: '512x512', type: 'image/png' });
      artList.push({ src: resolveAbsoluteUrl('/assets/icon-192.png'), sizes: '192x192', type: 'image/png' });

      navigator.mediaSession.metadata = new MediaMetadata({
        title: track.title || 'Zyveron Music',
        artist: track.artist || 'Zyveron Music',
        album: track.album || (track.isRadio ? 'Rádio Ao Vivo' : 'Zyveron Music'),
        artwork: artList
      });
      navigator.mediaSession.playbackState = 'playing';
      navigator.mediaSession.setActionHandler('play', function () {
        userPaused = false;
        if (state.currentTrack && state.currentTrack.isRadio && (audio.error || !audio.src)) {
          radioReconnectAttempts = 0;
          scheduleRadioReconnect();
          return;
        }
        if (!audio.src || audio.error || !audioHasStarted) {
          retryCurrentTrackFromGesture();
          return;
        }
        var playPromise = audio.play();
        if (playPromise && playPromise.catch) {
          playPromise.catch(function () {
            if (!userPaused) retryCurrentTrackFromGesture();
          });
        }
      });
      navigator.mediaSession.setActionHandler('pause', function () {
        userPaused = true;
        clearRadioTimers();
        audio.pause();
      });
      try {
        navigator.mediaSession.setActionHandler('stop', function () {
          pauseAllPlayback();
        });
      } catch (_) {}
      navigator.mediaSession.setActionHandler('nexttrack', function () {
        if (state.currentTrack && state.currentTrack.isRadio) stepRadioStation(1);
        else playNext(false);
      });
      navigator.mediaSession.setActionHandler('previoustrack', function () {
        if (state.currentTrack && state.currentTrack.isRadio) stepRadioStation(-1);
        else playPrev();
      });
      try {
        if (track.isRadio) {
          navigator.mediaSession.setActionHandler('seekto', null);
          if (typeof navigator.mediaSession.setPositionState === 'function') {
            navigator.mediaSession.setPositionState(null);
          }
        } else {
          navigator.mediaSession.setActionHandler('seekto', function (details) {
            if (details && typeof details.seekTime === 'number' && isFinite(details.seekTime)) {
              audio.currentTime = Math.max(0, details.seekTime);
            }
          });
        }
      } catch (_) {}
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
    var cur = Number(audio.currentTime || 0);
    var dur = Number(audio.duration || 0);
    syncProgressUI(cur, isFinite(dur) ? dur : 0);
    if (state.currentTrack && !state.currentTrack.isRadio && isFinite(dur) && dur > 0) {
      var nowTs = Date.now();
      if (nowTs - lastPositionStateTs > 2500 && 'mediaSession' in navigator && typeof navigator.mediaSession.setPositionState === 'function') {
        lastPositionStateTs = nowTs;
        try {
          navigator.mediaSession.setPositionState({
            duration: dur,
            playbackRate: audio.playbackRate || 1,
            position: Math.min(dur, Math.max(0, cur))
          });
        } catch (_) {}
      }
    }
  });

  function playButtonIcon() {
    if (state.loadingAudio) return '⏹';
    return state.playing ? '❚❚' : '▶';
  }

  function updateMiniState() {
    var icon = playButtonIcon();
    var btns = document.querySelectorAll('.zm-play-toggle');
    btns.forEach(function (b) {
      b.textContent = icon;
      b.title = state.loadingAudio ? 'Parar carregamento' : (state.playing ? 'Pausar' : 'Reproduzir');
    });
    var sub = document.getElementById('zm-mini-sub');
    if (sub && state.currentTrack) {
      sub.textContent = state.loadingAudio ? ('Carregando áudio... (toque em ⏹ para parar) • ' + (state.currentTrack.artist || '')) : (state.currentTrack.artist || '');
    }
  }

  function verifyAuth(force, msgEl) {
    return api('/api/auth.php', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ mac: identity.mac, deviceKey: identity.deviceKey, force: !!force })
    }).then(function (data) {
      state.authenticated = true;
      state.device = data.device;
      checkSharedUrlImport();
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
      if (!state.ytVideos.length && d.youtubeFeatured && d.youtubeFeatured.length) {
        state.ytVideos = d.youtubeFeatured;
      }
      render();
    }).catch(function () {});
  }

  function loadYoutubeVideos(q) {
    state.ytQuery = typeof q === 'string' ? q.trim() : '';
    state.ytLoading = true;
    state.ytError = '';
    render();
    var effectiveQ = state.ytQuery || 'videoclipes musicas mais tocadas brasil';
    api('/api/music.php?action=youtube&q=' + encodeURIComponent(effectiveQ)).then(function (d) {
      state.ytVideos = d.videos || [];
      state.ytLoading = false;
      render();
    }).catch(function (err) {
      state.ytLoading = false;
      state.ytError = (err && err.message) || 'Não foi possível carregar os vídeos agora.';
      render();
    });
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

  function loadRadios(tag, q, stateFilter) {
    state.radioTag = tag || '';
    state.radioQuery = (q || '').trim();
    if (typeof stateFilter === 'string') state.radioState = stateFilter;
    state.radios = [];
    state.radiosLoading = true;
    render();
    var url = '/api/music.php?action=radios&tag=' + encodeURIComponent(state.radioTag)
      + '&q=' + encodeURIComponent(state.radioQuery)
      + '&state=' + encodeURIComponent(state.radioState || '');
    api(url).then(function (d) {
      state.radios = d.radios || [];
      state.radiosLoading = false;
      render();
    }).catch(function () {
      state.radiosLoading = false;
      render();
    });
  }

  function loadPodcasts(q) {
    state.podcastQuery = (q || '').trim();
    state.podcasts = [];
    state.podcastsLoading = true;
    state.activePodcast = null;
    render();
    api('/api/music.php?action=podcasts&q=' + encodeURIComponent(state.podcastQuery)).then(function (d) {
      state.podcasts = d.podcasts || [];
      state.podcastsLoading = false;
      render();
    }).catch(function () {
      state.podcastsLoading = false;
      render();
    });
  }

  function openPodcast(podcast) {
    state.activePodcast = podcast;
    state.podcastEpisodes = [];
    state.episodesLoading = true;
    state.episodesError = '';
    render();
    api('/api/music.php?action=podcast_episodes&feedUrl=' + encodeURIComponent(podcast.feedUrl)).then(function (d) {
      state.podcastEpisodes = d.episodes || [];
      state.episodesLoading = false;
      render();
    }).catch(function (err) {
      state.episodesLoading = false;
      state.episodesError = (err && err.message) || 'Não foi possível carregar os episódios deste podcast.';
      render();
    });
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

  function clearGlobalSearch() {
    state.searchQuery = '';
    state.searchResults = null;
    if (state.tab === 'search') {
      state.tab = 'home';
    }
    render();
  }

  function runSearch(q) {
    q = (q || '').trim();
    if (!q) {
      clearGlobalSearch();
      return;
    }
    state.searchQuery = q;
    state.tab = 'search';
    state.searchResults = null;
    render();
    api('/api/music.php?action=search&q=' + encodeURIComponent(q)).then(function (d) {
      state.searchResults = d;
      render();
    }).catch(function () {
      state.searchResults = { tracks: [], videos: [], artists: [], albums: [] };
      render();
    });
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
        '<img class="zm-track-cover" src="' + esc(sanitizeImageUrl(t.cover)) + '" referrerpolicy="no-referrer" onerror="this.onerror=null;this.src=\'/assets/icon.svg\'" alt="">' +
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
        '<img src="' + esc(sanitizeImageUrl(a.picture)) + '" referrerpolicy="no-referrer" onerror="this.onerror=null;this.src=\'/assets/icon.svg\'" alt="">' +
        '<strong>' + esc(a.name) + '</strong>' +
      '</button>';
    }).join('') + '</div>';
  }

  function albumsGridHtml(albums) {
    if (!albums || !albums.length) return '';
    return '<div class="zm-albums-grid">' + albums.map(function (al) {
      return '<button class="zm-album-card" data-album-id="' + esc(al.id) + '">' +
        '<img src="' + esc(sanitizeImageUrl(al.cover)) + '" referrerpolicy="no-referrer" onerror="this.onerror=null;this.src=\'/assets/icon.svg\'" alt="">' +
        '<strong>' + esc(al.title) + '</strong>' +
        '<small>' + esc(al.artist || al.releaseDate || '') + '</small>' +
      '</button>';
    }).join('') + '</div>';
  }

  function videoGridHtml(videos, isLoading) {
    if (isLoading) return '<p style="color:var(--muted);font-size:13px;">Carregando vídeos...</p>';
    if (!videos || !videos.length) {
      return '<div style="display:flex;flex-direction:column;align-items:flex-start;gap:10px;">' +
        '<p style="color:var(--muted);font-size:13px;">Nenhum vídeo encontrado no momento.</p>' +
        '<button type="button" class="zm-cta-sec" id="zm-yt-reload">🔄 Recarregar Vídeos</button>' +
      '</div>';
    }
    return '<div class="zm-videos">' + videos.map(function (v) {
      return '<button class="zm-video-card" data-vid="' + esc(v.id) + '" data-vtitle="' + esc(v.title) + '">' +
        '<img src="' + esc(sanitizeImageUrl(v.thumbnail)) + '" referrerpolicy="no-referrer" onerror="this.onerror=null;this.src=\'/assets/icon.svg\'" alt="">' +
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
              '<button id="zm-hero-pod" class="zm-cta-sec" data-go="podcasts">🎙 Podcasts</button>' +
              '<button id="zm-hero-install" class="zm-cta-sec">📲 Criar Atalho</button>' +
            '</div>' +
          '</section>' +
          '<section class="zm-yt-feat">' +
            '<div class="zm-sec-head"><h2>▶ YouTube em Destaque</h2><button class="zm-link-btn" data-go="youtube">Ver todos ›</button></div>' +
            (yt ? (
              '<div class="zm-yt-thumb" data-vid="' + esc(yt.id) + '" data-vtitle="' + esc(yt.title) + '">' +
                '<img src="' + esc(sanitizeImageUrl(yt.thumbnail)) + '" referrerpolicy="no-referrer" onerror="this.onerror=null;this.src=\'/assets/icon.svg\'" alt="">' +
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
      var ytChips = [
        ['', '🔥 Em Alta'],
        ['shows ao vivo musica brasil', '🎤 Shows Ao Vivo'],
        ['sertanejo clipe oficial', '🤠 Sertanejo'],
        ['pop rock internacional hits clipe', '🎸 Pop & Internacional'],
        ['flashback anos 80 90 clipes', '🕺 Anos 80 & 90'],
        ['louvores gospel clipe oficial', '🙏 Gospel']
      ];
      return '<div class="zm-sec-head"><h2>▶ Vídeos do YouTube (Sem Anúncios)</h2></div>' +
        '<div class="zm-pl-bar">' + ytChips.map(function (c) {
          return '<button class="zm-pl-chip' + (state.ytQuery === c[0] ? ' active' : '') + '" data-ytchip="' + esc(c[0]) + '">' + esc(c[1]) + '</button>';
        }).join('') + '</div>' +
        '<form id="zm-yt-form" class="zm-inline-form">' +
          '<input id="zm-yt-q" placeholder="Buscar clipe ou show no YouTube..." value="' + esc(state.ytQuery) + '">' +
          '<button type="submit" class="zm-cta">Buscar Vídeo</button>' +
          (state.ytQuery ? '<button type="button" id="zm-yt-clear" class="zm-cta-sec">✕ Limpar</button>' : '') +
        '</form>' +
        (state.ytError ? '<p style="color:#fda4af;font-size:13px;">' + esc(state.ytError) + '</p>' : '') +
        videoGridHtml(state.ytVideos, state.ytLoading);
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
      var ufs = ['', 'Amazonas', 'Bahia', 'Ceará', 'Distrito Federal', 'Goiás', 'Maranhão', 'Minas Gerais', 'Pará', 'Paraná', 'Pernambuco', 'Rio de Janeiro', 'Rio Grande do Sul', 'Santa Catarina', 'São Paulo'];
      function radioCardHtml(r, idx, listKey) {
        var playingRad = state.currentTrack && state.currentTrack.id === ('rad_' + r.id) ? ' playing' : '';
        var favOn = isFavRadio(r.id);
        return '<div class="zm-radio-card' + playingRad + '">' +
          '<img src="' + esc(radioIconUrl(r.favicon)) + '" onerror="this.onerror=null;this.src=\'/assets/icon.svg\'" alt="" data-rplay="' + esc(listKey) + ':' + idx + '" style="cursor:pointer;">' +
          '<div style="min-width:0;flex:1;cursor:pointer;" data-rplay="' + esc(listKey) + ':' + idx + '">' +
            '<strong style="display:block;font-size:13.5px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">' + esc(r.name) + '</strong>' +
            '<small style="color:var(--muted);font-size:11.5px;">' + esc((r.state ? r.state + ' • ' : '') + (r.codec || 'MP3') + (r.bitrate ? ' ' + r.bitrate + 'kbps' : '')) + '</small>' +
          '</div>' +
          '<button class="zm-ico-btn' + (favOn ? ' active' : '') + '" data-rfav="' + esc(listKey) + ':' + idx + '" title="Favoritar Rádio">♥</button>' +
          '<span class="zm-live-badge" data-rplay="' + esc(listKey) + ':' + idx + '" style="cursor:pointer;">AO VIVO</span>' +
        '</div>';
      }
      return '<div class="zm-sec-head"><h2>📻 Rádios Online (Brasil)</h2></div>' +
        (state.favRadios.length ? (
          '<h3 style="font-size:13.5px;color:#fb7185;">♥ Rádios Favoritas</h3>' +
          '<div class="zm-tracks">' + state.favRadios.map(function (r, idx) { return radioCardHtml(r, idx, 'fav'); }).join('') + '</div>'
        ) : '') +
        '<div class="zm-pl-bar">' + tags.map(function (tg) {
          return '<button class="zm-pl-chip' + (state.radioTag === tg[0] ? ' active' : '') + '" data-rtag="' + esc(tg[0]) + '">' + esc(tg[1]) + '</button>';
        }).join('') + '</div>' +
        '<form id="zm-radio-form" class="zm-inline-form">' +
          '<input id="zm-radio-q" placeholder="Buscar rádio (ex: Antena 1, Jovem Pan, Nativa)..." value="' + esc(state.radioQuery) + '">' +
          '<select id="zm-radio-state" class="zm-select">' +
            ufs.map(function (uf) {
              return '<option value="' + esc(uf) + '"' + (state.radioState === uf ? ' selected' : '') + '>' + (uf || 'Todos os Estados') + '</option>';
            }).join('') +
          '</select>' +
          '<button type="submit" class="zm-cta">Buscar</button>' +
          ((state.radioQuery || state.radioState || state.radioTag) ? '<button type="button" id="zm-radio-clear" class="zm-cta-sec">✕ Limpar</button>' : '') +
        '</form>' +
        (state.radiosLoading
          ? '<p style="color:var(--muted);">Carregando estações de rádio...</p>'
          : (state.radios.length
              ? '<div class="zm-tracks">' + state.radios.map(function (r, idx) { return radioCardHtml(r, idx, 'main'); }).join('') + '</div>'
              : '<p style="color:var(--muted);">Nenhuma estação encontrada para este filtro.</p>'));
    }

    if (state.tab === 'podcasts') {
      if (state.activePodcast) {
        var pod = state.activePodcast;
        return '<div class="zm-sec-head"><h2>🎙 ' + esc(pod.title) + '</h2><button class="zm-link-btn" id="zm-pod-back">‹ Voltar aos Podcasts</button></div>' +
          '<div style="display:flex;align-items:center;gap:14px;">' +
            '<img src="' + esc(pod.cover || '/assets/icon.svg') + '" style="width:76px;height:76px;border-radius:14px;object-fit:cover;">' +
            '<div><strong style="font-size:16px;">' + esc(pod.title) + '</strong><br><small style="color:var(--muted);">' + esc(pod.author) + '</small></div>' +
          '</div>' +
          (state.episodesLoading
            ? '<p style="color:var(--muted);">Carregando episódios...</p>'
            : (state.podcastEpisodes.length
                ? '<div class="zm-tracks">' + state.podcastEpisodes.map(function (ep, idx) {
                    var playingEp = state.currentTrack && state.currentTrack.id === ep.id ? ' playing' : '';
                    return '<button class="zm-radio-card' + playingEp + '" data-ep-idx="' + idx + '">' +
                      '<img src="' + esc(sanitizeImageUrl(pod.cover)) + '" referrerpolicy="no-referrer" onerror="this.onerror=null;this.src=\'/assets/icon.svg\'" alt="">' +
                      '<div style="min-width:0;flex:1;"><strong style="display:block;font-size:13.5px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">' + esc(ep.title) + '</strong>' +
                      '<small style="color:var(--muted);font-size:11.5px;">' + esc(ep.pubDate || 'Episódio completo') + '</small></div>' +
                      '<span class="zm-pill">▶ Ouvir</span>' +
                    '</button>';
                  }).join('') + '</div>'
                : '<p style="color:var(--muted);">' + esc(state.episodesError || 'Nenhum episódio disponível neste feed.') + '</p>'));
      }
      return '<div class="zm-sec-head"><h2>🎙 Podcasts do Brasil</h2></div>' +
        '<form id="zm-pod-form" class="zm-inline-form">' +
          '<input id="zm-pod-q" placeholder="Buscar podcast (ex: Flow, Podpah, Café da Manhã)..." value="' + esc(state.podcastQuery) + '">' +
          '<button type="submit" class="zm-cta">Buscar Podcast</button>' +
          (state.podcastQuery ? '<button type="button" id="zm-pod-clear" class="zm-cta-sec">✕ Limpar</button>' : '') +
        '</form>' +
        (state.podcastsLoading
          ? '<p style="color:var(--muted);">Carregando podcasts...</p>'
          : (state.podcasts.length
              ? '<div class="zm-albums-grid">' + state.podcasts.map(function (p, idx) {
                  return '<button class="zm-album-card" data-pod-idx="' + idx + '">' +
                    '<img src="' + esc(sanitizeImageUrl(p.cover)) + '" referrerpolicy="no-referrer" onerror="this.onerror=null;this.src=\'/assets/icon.svg\'" alt="">' +
                    '<strong>' + esc(p.title) + '</strong>' +
                    '<small>' + esc(p.author) + '</small>' +
                  '</button>';
                }).join('') + '</div>'
              : '<p style="color:var(--muted);">Nenhum podcast encontrado.</p>'));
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
          '<button id="zm-import-favs" class="zm-cta-sec">♥ Importar Favoritos</button>' +
          '<button id="zm-share-pl" class="zm-cta-sec">🔗 Compartilhar Lista</button>' +
          '<button id="zm-import-pl" class="zm-cta-sec">📥 Importar Link</button>' +
          '<button id="zm-del-pl" class="zm-cta-sec" style="border-color:rgba(244,63,94,0.4);color:#fda4af;">🗑 Excluir/Limpar</button>' +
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
      if (!state.searchResults) {
        return '<div class="zm-sec-head"><h2>🔍 Buscando por "' + esc(state.searchQuery) + '"...</h2><button type="button" class="zm-link-btn" id="zm-clear-search-page">✕ Limpar pesquisa</button></div>' +
          '<p style="color:var(--muted);">Procurando músicas, artistas, álbuns e vídeos...</p>';
      }
      return '<div class="zm-sec-head"><h2>🔍 Resultados para "' + esc(state.searchQuery) + '"</h2><button type="button" class="zm-cta-sec" id="zm-clear-search-page">✕ Limpar pesquisa</button></div>' +
        ((state.searchResults.artists && state.searchResults.artists.length)
          ? '<h3 style="font-size:14px;color:var(--accent-bright);">Artistas</h3>' + artistsRowHtml(state.searchResults.artists)
          : '') +
        ((state.searchResults.albums && state.searchResults.albums.length)
          ? '<h3 style="font-size:14px;color:var(--accent-bright);margin-top:8px;">Álbuns</h3>' + albumsGridHtml(state.searchResults.albums)
          : '') +
        '<h3 style="font-size:14px;color:var(--accent-bright);margin-top:8px;">Músicas</h3>' +
        trackListHtml(state.searchResults.tracks || [], 'search') +
        '<h3 style="font-size:14px;color:var(--accent-bright);margin-top:12px;">Vídeos do YouTube</h3>' +
        videoGridHtml(state.searchResults.videos || [], false);
    }

    if (state.tab === 'settings') {
      var exp = state.device && state.device.expirationDate ? new Date(state.device.expirationDate).toLocaleDateString('pt-BR') : 'Ativo';
      return '<div class="zm-sec-head"><h2>⚙ Configurações & Aparelho</h2></div>' +
        '<div class="zm-cred-box" style="max-width:460px;">' +
          '<div><small style="color:var(--muted);">MAC do Aparelho:</small><br><strong>' + esc(identity.mac) + '</strong></div>' +
          '<div><small style="color:var(--muted);">Device Key:</small><br><strong>' + esc(identity.deviceKey) + '</strong></div>' +
          '<div><small style="color:var(--muted);">Validade no Painel:</small><br><strong>' + esc(exp) + '</strong></div>' +
          '<button id="zm-cfg-sleep" class="zm-cta-sec" style="width:100%;justify-content:center;">' + sleepLabel() + ' (Temporizador para Dormir)</button>' +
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
      ['podcasts', '🎙 Podcasts'],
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
          var sep = idx === 8 ? '<div class="zm-nav-sep"></div>' : '';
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
            '<span>🔍</span><input id="zm-search-in" placeholder="Buscar músicas, artistas, vídeos..." autocomplete="off" value="' + esc(state.searchQuery) + '">' +
            '<button type="button" id="zm-search-clear" class="zm-search-clear" title="Limpar pesquisa" style="' + (state.searchQuery ? '' : 'display:none;') + '">✕</button>' +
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
      var miniSub = state.loadingAudio ? ('Carregando áudio... (toque em ⏹ para parar) • ' + (state.currentTrack.artist || '')) : (state.currentTrack.artist || '');
      html += '<div class="zm-mini-player">' +
        '<div class="zm-mini-info" id="zm-open-full">' +
          '<img src="' + esc(sanitizeImageUrl(state.currentTrack.cover)) + '" referrerpolicy="no-referrer" onerror="this.onerror=null;this.src=\'/assets/icon.svg\'" alt="">' +
          '<div><strong>' + esc(state.currentTrack.title) + '</strong><small id="zm-mini-sub">' + esc(miniSub) + '</small></div>' +
        '</div>' +
        '<div class="zm-mini-controls">' +
          '<button class="zm-ico-btn zm-mode-btn' + (state.shuffle ? ' on' : '') + '" id="zm-shuffle" title="Aleatório">🔀</button>' +
          '<button class="zm-ico-btn" id="zm-prev">⏮</button>' +
          '<button class="zm-play-circle zm-play-toggle" id="zm-play">' + playButtonIcon() + '</button>' +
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

      var panelHtml = lyrHtml;
      if (state.playerPanelTab === 'queue') {
        panelHtml = state.queue.length
          ? state.queue.map(function (qt, qi) {
              var curQ = qi === state.queueIdx ? ' active' : '';
              return '<button class="zm-radio-card' + (qi === state.queueIdx ? ' playing' : '') + '" data-qidx="' + qi + '" style="margin-bottom:6px;">' +
                '<img src="' + esc(qt.cover || '/assets/icon.svg') + '" style="width:40px;height:40px;" alt="">' +
                '<div style="min-width:0;flex:1;"><strong class="' + curQ + '" style="font-size:13px;display:block;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">' + esc(qt.title) + '</strong>' +
                '<small style="color:var(--muted);font-size:11px;">' + esc(qt.artist) + '</small></div>' +
              '</button>';
            }).join('')
          : '<p style="color:var(--muted);">Fila vazia no momento.</p>';
      } else if (state.playerPanelTab === 'recent') {
        panelHtml = state.recentTracks.length
          ? state.recentTracks.map(function (rt, ri) {
              return '<button class="zm-radio-card" data-recidx="' + ri + '" style="margin-bottom:6px;">' +
                '<img src="' + esc(rt.cover || '/assets/icon.svg') + '" style="width:40px;height:40px;" alt="">' +
                '<div style="min-width:0;flex:1;"><strong style="font-size:13px;display:block;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">' + esc(rt.title) + '</strong>' +
                '<small style="color:var(--muted);font-size:11px;">' + esc(rt.artist) + '</small></div>' +
              '</button>';
            }).join('')
          : '<p style="color:var(--muted);">Nenhuma música recente ainda.</p>';
      }

      var repLabel = state.repeatMode === 'one' ? 'Repetir: Atual' : (state.repeatMode === 'all' ? 'Repetir: Todas' : 'Repetir: Off');
      var repIcon = state.repeatMode === 'one' ? '🔂' : '🔁';
      var favActive = isFav(state.currentTrack);
      var offActive = isOffline(state.currentTrack);
      var coverArt = state.currentTrack.cover || '/assets/icon.svg';

      html += '<div class="zm-modal">' +
        '<div class="zm-now-bg" style="background-image:url(\'' + esc(coverArt) + '\');"></div>' +
        '<div class="zm-modal-head">' +
          '<button id="zm-close-full" class="zm-pill" type="button">⌄ Voltar</button>' +
          '<button id="zm-full-sleep" class="zm-pill" type="button">' + sleepLabel() + '</button>' +
          '<button id="zm-full-dl" class="zm-pill" type="button">' + (offActive ? '✓ Offline' : '⬇ Baixar') + '</button>' +
        '</div>' +
        '<div class="zm-now-grid">' +
          '<div>' +
            '<img class="zm-now-art" src="' + esc(coverArt) + '" alt="">' +
            '<h2 style="margin-top:12px;font-size:20px;text-align:center;">' + esc(state.currentTrack.title) + '</h2>' +
            '<p style="color:var(--muted);margin-top:3px;text-align:center;font-size:13px;">' + esc(state.currentTrack.artist) + '</p>' +
            '<div class="zm-progress-row"><span id="zm-cur-time">' + fmtTime(audio.currentTime) + '</span><input id="zm-seek" type="range" min="0" max="' + Math.floor(audio.duration || 100) + '" value="' + Math.floor(audio.currentTime || 0) + '"><span id="zm-dur-time">' + fmtTime(audio.duration || state.currentTrack.duration) + '</span></div>' +
            '<div style="display:flex;align-items:center;justify-content:center;gap:14px;">' +
              '<button class="zm-ico-btn zm-mode-btn' + (state.shuffle ? ' on' : '') + '" id="zm-f-shuffle" title="Tocar aleatoriamente" style="font-size:19px;">🔀</button>' +
              '<button class="zm-ico-btn" id="zm-f-prev" style="font-size:22px;">⏮</button>' +
              '<button class="zm-play-circle zm-play-toggle" id="zm-f-play" style="width:54px;height:54px;font-size:20px;">' + playButtonIcon() + '</button>' +
              '<button class="zm-ico-btn" id="zm-f-next" style="font-size:22px;">⏭</button>' +
              '<button class="zm-ico-btn zm-mode-btn' + (state.repeatMode !== 'off' ? ' on' : '') + '" id="zm-f-repeat" title="' + esc(repLabel) + '" style="font-size:19px;">' + repIcon + '</button>' +
            '</div>' +
            '<div class="zm-now-actions">' +
              '<button class="zm-pill' + (favActive ? ' zm-pill-on' : '') + '" id="zm-f-fav" type="button">' + (favActive ? '♥ Favorita' : '♡ Favoritar') + '</button>' +
              '<button class="zm-pill" id="zm-f-pl" type="button">＋ Lista</button>' +
              '<button class="zm-pill' + (state.shuffle ? ' zm-pill-on' : '') + '" id="zm-f-shuffle-pill" type="button">🔀 ' + (state.shuffle ? 'Aleatório' : 'Ordem') + '</button>' +
              '<button class="zm-pill' + (state.repeatMode !== 'off' ? ' zm-pill-on' : '') + '" id="zm-f-repeat-pill" type="button">' + repIcon + ' ' + esc(repLabel) + '</button>' +
            '</div>' +
          '</div>' +
          '<div>' +
            '<div class="zm-panel-tabs">' +
              '<button class="zm-pl-chip' + (state.playerPanelTab === 'lyrics' ? ' active' : '') + '" data-ptab="lyrics">Letra</button>' +
              '<button class="zm-pl-chip' + (state.playerPanelTab === 'queue' ? ' active' : '') + '" data-ptab="queue">A Seguir (' + state.queue.length + ')</button>' +
              '<button class="zm-pl-chip' + (state.playerPanelTab === 'recent' ? ' active' : '') + '" data-ptab="recent">Recentes</button>' +
            '</div>' +
            '<div class="zm-lyrics-box" id="zm-lyrics-box">' + panelHtml + '</div>' +
          '</div>' +
        '</div>' +
      '</div>';
    }

    if (state.ytModalVideo) {
      var isLand = state.ytForceFull || (window.innerWidth > window.innerHeight && window.innerWidth <= 1024);
      html += '<div id="zm-yt-modal" class="zm-modal zm-yt-modal' + (isLand ? ' is-landscape' : '') + '">' +
        '<div class="zm-modal-head">' +
          '<button id="zm-close-yt" class="zm-pill" type="button">‹ Voltar</button>' +
          '<strong style="font-size:12.5px;max-width:34%;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">' + esc(state.ytModalVideo.title) + '</strong>' +
          '<div style="display:flex;align-items:center;gap:6px;">' +
            '<button id="zm-bg-yt" class="zm-pill" type="button" title="Continuar ouvindo em 2º plano ou com tela bloqueada">🎧 2º Plano</button>' +
            '<button id="zm-full-yt" class="zm-pill" type="button">' + (state.ytForceFull ? '✕ Sair' : '⛶ Tela Cheia') + '</button>' +
          '</div>' +
        '</div>' +
        '<div class="zm-yt-modal-box">' +
          (state.ytModalVideo.handedToBg
            ? '<div style="display:flex;flex-direction:column;align-items:center;justify-content:center;gap:14px;padding:32px;text-align:center;height:100%;">' +
                '<p style="color:#6ee7b7;font-size:14px;font-weight:700;">🎧 Tocando o áudio deste vídeo em 2º plano!</p>' +
                '<p style="color:var(--muted);font-size:13px;max-width:340px;">Você pode bloquear a tela ou fechar este quadro para continuar ouvindo no player inferior.</p>' +
                '<div style="display:flex;gap:10px;flex-wrap:wrap;justify-content:center;">' +
                  '<button id="zm-resume-yt" class="zm-cta" type="button">🎬 Voltar ao Vídeo</button>' +
                  '<button id="zm-keep-bg-yt" class="zm-cta-sec" type="button">🎧 Continuar Só no Áudio</button>' +
                '</div>' +
              '</div>'
            : '<iframe id="zm-yt-iframe" class="zm-yt-frame" src="https://www.youtube.com/embed/' + encodeURIComponent(state.ytModalVideo.id) + '?autoplay=1&rel=0&playsinline=1&enablejsapi=1&origin=' + encodeURIComponent(window.location.origin) + '" allow="autoplay; fullscreen; encrypted-media; picture-in-picture"></iframe>'
          ) +
        '</div>' +
      '</div>';
    }

    if (state.sleepModal) {
      html += '<div class="zm-picker-backdrop" id="zm-sleep-bg">' +
        '<div class="zm-picker-card">' +
          '<div class="zm-sec-head"><h2>🌙 Temporizador para Dormir</h2><button id="zm-sleep-close" class="zm-pill">✕</button></div>' +
          '<button class="zm-cta-sec" data-sleep="15">15 minutos</button>' +
          '<button class="zm-cta-sec" data-sleep="30">30 minutos</button>' +
          '<button class="zm-cta-sec" data-sleep="45">45 minutos</button>' +
          '<button class="zm-cta-sec" data-sleep="60">1 hora</button>' +
          '<button class="zm-cta-sec" data-sleep="end">Ao fim da faixa atual</button>' +
          '<button class="zm-btn-primary" data-sleep="0" style="background:rgba(244,63,94,0.25);">Desativar Temporizador</button>' +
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
    var isLand = state.ytForceFull || (window.innerWidth > window.innerHeight && window.innerWidth <= 1024);
    modal.classList.toggle('is-landscape', isLand);
  }
  window.addEventListener('resize', syncYtOrientation);
  window.addEventListener('orientationchange', function () { setTimeout(syncYtOrientation, 120); });

  function bindEvents() {
    document.querySelectorAll('[data-go]').forEach(function (el) {
      el.onclick = function () {
        var nextTab = el.getAttribute('data-go');
        state.tab = nextTab;
        if (nextTab !== 'search') {
          state.searchQuery = '';
          state.searchResults = null;
        }
        if (state.tab === 'youtube' && !state.ytVideos.length && !state.ytLoading) {
          loadYoutubeVideos(state.ytQuery);
          return;
        }
        if (state.tab === 'radios' && !state.radios.length && !state.radiosLoading) {
          loadRadios(state.radioTag, state.radioQuery, state.radioState);
          return;
        }
        if (state.tab === 'podcasts' && !state.podcasts.length && !state.podcastsLoading) {
          loadPodcasts('');
          return;
        }
        render();
      };
    });

    document.querySelectorAll('[data-ytchip]').forEach(function (el) {
      el.onclick = function () {
        loadYoutubeVideos(el.getAttribute('data-ytchip') || '');
      };
    });
    var ytForm = document.getElementById('zm-yt-form');
    if (ytForm) {
      ytForm.onsubmit = function (e) {
        e.preventDefault();
        var yq = document.getElementById('zm-yt-q');
        loadYoutubeVideos(yq ? yq.value : '');
      };
    }
    var ytClear = document.getElementById('zm-yt-clear');
    if (ytClear) {
      ytClear.onclick = function () { loadYoutubeVideos(''); };
    }
    var ytReload = document.getElementById('zm-yt-reload');
    if (ytReload) {
      ytReload.onclick = function () { loadYoutubeVideos(state.ytQuery); };
    }

    document.querySelectorAll('[data-artist-id]').forEach(function (el) {
      el.onclick = function () { openArtist(el.getAttribute('data-artist-id')); };
    });
    document.querySelectorAll('[data-album-id]').forEach(function (el) {
      el.onclick = function () { openAlbum(el.getAttribute('data-album-id')); };
    });
    document.querySelectorAll('[data-rtag]').forEach(function (el) {
      el.onclick = function () { loadRadios(el.getAttribute('data-rtag'), state.radioQuery, state.radioState); };
    });
    var radForm = document.getElementById('zm-radio-form');
    if (radForm) {
      radForm.onsubmit = function (e) {
        e.preventDefault();
        var uf = document.getElementById('zm-radio-state');
        loadRadios(state.radioTag, document.getElementById('zm-radio-q').value, uf ? uf.value : '');
      };
    }
    var radUf = document.getElementById('zm-radio-state');
    if (radUf) {
      radUf.onchange = function () {
        var qEl = document.getElementById('zm-radio-q');
        loadRadios(state.radioTag, qEl ? qEl.value : '', radUf.value);
      };
    }
    document.querySelectorAll('[data-rplay]').forEach(function (el) {
      el.onclick = function () {
        var parts = el.getAttribute('data-rplay').split(':');
        var list = parts[0] === 'fav' ? state.favRadios : state.radios;
        var rIdx = parseInt(parts[1], 10);
        var r = list[rIdx];
        if (r) playRadio(r, list, rIdx);
      };
    });
    document.querySelectorAll('[data-rfav]').forEach(function (el) {
      el.onclick = function (e) {
        e.stopPropagation();
        var parts = el.getAttribute('data-rfav').split(':');
        var list = parts[0] === 'fav' ? state.favRadios : state.radios;
        var r = list[parseInt(parts[1], 10)];
        if (r) toggleFavRadio(r);
      };
    });

    var radClear = document.getElementById('zm-radio-clear');
    if (radClear) {
      radClear.onclick = function () {
        loadRadios('', '', '');
      };
    }

    var podForm = document.getElementById('zm-pod-form');
    if (podForm) {
      podForm.onsubmit = function (e) {
        e.preventDefault();
        loadPodcasts(document.getElementById('zm-pod-q').value);
      };
    }
    var podClear = document.getElementById('zm-pod-clear');
    if (podClear) {
      podClear.onclick = function () {
        loadPodcasts('');
      };
    }
    document.querySelectorAll('[data-pod-idx]').forEach(function (el) {
      el.onclick = function () {
        var p = state.podcasts[parseInt(el.getAttribute('data-pod-idx'), 10)];
        if (p) openPodcast(p);
      };
    });
    var podBack = document.getElementById('zm-pod-back');
    if (podBack) podBack.onclick = function () { state.activePodcast = null; render(); };
    document.querySelectorAll('[data-ep-idx]').forEach(function (el) {
      el.onclick = function () {
        var ep = state.podcastEpisodes[parseInt(el.getAttribute('data-ep-idx'), 10)];
        if (ep) playPodcastEpisode(ep, state.activePodcast);
      };
    });

    var sForm = document.getElementById('zm-search-form');
    var sInput = document.getElementById('zm-search-in');
    var sClear = document.getElementById('zm-search-clear');
    if (sInput && sClear) {
      sInput.oninput = function () {
        sClear.style.display = sInput.value.trim() || state.searchQuery ? '' : 'none';
      };
    }
    if (sClear) {
      sClear.onclick = function () {
        if (sInput) sInput.value = '';
        clearGlobalSearch();
      };
    }
    var clearSearchPageBtn = document.getElementById('zm-clear-search-page');
    if (clearSearchPageBtn) {
      clearSearchPageBtn.onclick = clearGlobalSearch;
    }
    if (sForm) {
      sForm.onsubmit = function (e) {
        e.preventDefault();
        runSearch(sInput ? sInput.value : '');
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

    var sharePlBtn = document.getElementById('zm-share-pl');
    if (sharePlBtn) {
      sharePlBtn.onclick = function () {
        var pl = state.playlists.filter(function (p) { return p.id === state.activePlaylistId; })[0];
        if (pl) sharePlaylist(pl);
      };
    }

    var importPlBtn = document.getElementById('zm-import-pl');
    if (importPlBtn) {
      importPlBtn.onclick = function () {
        var raw = prompt('Cole o link ou código da lista compartilhada:');
        if (raw) importPlaylistFromText(raw);
      };
    }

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
        pauseAllPlayback();
        if (isMobileDevice) unlockAudioElementFromGesture();
        state.ytModalVideo = { id: el.getAttribute('data-vid'), title: el.getAttribute('data-vtitle') || 'YouTube', handedToBg: false };
        render();
      };
    });

    var bgYt = document.getElementById('zm-bg-yt');
    if (bgYt) {
      bgYt.onclick = function () {
        if (state.ytModalVideo) {
          showToast('🎧 Continuando áudio do vídeo em 2º plano...');
          playYoutubeVideoAsBackgroundAudio(state.ytModalVideo, false);
        }
      };
    }

    var keepBgYt = document.getElementById('zm-keep-bg-yt');
    if (keepBgYt) {
      keepBgYt.onclick = function () {
        state.ytForceFull = false;
        state.ytModalVideo = null;
        render();
      };
    }

    var resumeYt = document.getElementById('zm-resume-yt');
    if (resumeYt) {
      resumeYt.onclick = function () {
        if (state.ytModalVideo) {
          pauseAllPlayback();
          state.ytModalVideo.handedToBg = false;
          render();
        }
      };
    }

    var openFull = document.getElementById('zm-open-full');
    if (openFull) openFull.onclick = function () { state.fullPlayer = true; render(); };
    var closeFull = document.getElementById('zm-close-full');
    if (closeFull) closeFull.onclick = function () { state.fullPlayer = false; render(); };

    var togglePlay = function () {
      // Se estiver carregando (⏹) ou tocando (❚❚), um clique interrompe/pausa IMEDIATAMENTE!
      if (state.loadingAudio || (!audio.paused && state.playing)) {
        pauseAllPlayback();
        render();
        return;
      }
      userPaused = false;
      if (state.currentTrack && state.currentTrack.isRadio && (audio.error || !audio.src)) {
        radioReconnectAttempts = 0;
        scheduleRadioReconnect();
        return;
      }
      if (!audio.src || audio.error || !audioHasStarted) {
        retryCurrentTrackFromGesture();
        return;
      }
      try {
        var playPromise = audio.play();
        if (playPromise && typeof playPromise.catch === 'function') {
          playPromise.catch(function () {
            if (!userPaused) retryCurrentTrackFromGesture();
          });
        }
      } catch (_) {
        retryCurrentTrackFromGesture();
      }
    };
    ['zm-play', 'zm-f-play'].forEach(function (id) {
      var b = document.getElementById(id);
      if (b) b.onclick = togglePlay;
    });
    ['zm-next', 'zm-f-next'].forEach(function (id) {
      var b = document.getElementById(id);
      if (b) b.onclick = function () {
        if (state.currentTrack && state.currentTrack.isRadio) stepRadioStation(1);
        else playNext(false);
      };
    });
    ['zm-prev', 'zm-f-prev'].forEach(function (id) {
      var b = document.getElementById(id);
      if (b) b.onclick = function () {
        if (state.currentTrack && state.currentTrack.isRadio) stepRadioStation(-1);
        else playPrev();
      };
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
      if (state.currentTrack && state.currentTrack.isRadio) return;
      audio.currentTime = Number(seek.value);
    };

    var dlFull = document.getElementById('zm-full-dl');
    if (dlFull && state.currentTrack) dlFull.onclick = function () { saveOffline(state.currentTrack); };

    var fFav = document.getElementById('zm-f-fav');
    if (fFav && state.currentTrack) fFav.onclick = function () { toggleFav(state.currentTrack); };
    var fPl = document.getElementById('zm-f-pl');
    if (fPl && state.currentTrack) fPl.onclick = function () { addToPlaylist(state.currentTrack); };

    ['zm-full-sleep', 'zm-cfg-sleep'].forEach(function (id) {
      var b = document.getElementById(id);
      if (b) b.onclick = function () { state.sleepModal = true; render(); };
    });
    var slClose = document.getElementById('zm-sleep-close');
    if (slClose) slClose.onclick = function () { state.sleepModal = false; render(); };
    document.querySelectorAll('[data-sleep]').forEach(function (b) {
      b.onclick = function () { setSleepTimer(b.getAttribute('data-sleep')); };
    });

    document.querySelectorAll('[data-ptab]').forEach(function (b) {
      b.onclick = function () { state.playerPanelTab = b.getAttribute('data-ptab'); render(); };
    });
    document.querySelectorAll('[data-qidx]').forEach(function (b) {
      b.onclick = function () {
        var qi = parseInt(b.getAttribute('data-qidx'), 10);
        if (state.queue[qi]) { state.queueIdx = qi; playTrack(state.queue[qi]); }
      };
    });
    document.querySelectorAll('[data-recidx]').forEach(function (b) {
      b.onclick = function () {
        var rt = state.recentTracks[parseInt(b.getAttribute('data-recidx'), 10)];
        if (rt) playTrack(rt, state.recentTracks);
      };
    });

    var fullYt = document.getElementById('zm-full-yt');
    if (fullYt) {
      fullYt.onclick = function () {
        state.ytForceFull = !state.ytForceFull;
        if (state.ytForceFull && screen.orientation && screen.orientation.lock) {
          screen.orientation.lock('landscape').catch(function () {});
        } else if (!state.ytForceFull && screen.orientation && screen.orientation.unlock) {
          try { screen.orientation.unlock(); } catch (_) {}
        }
        render();
      };
    }

    var closeYt = document.getElementById('zm-close-yt');
    if (closeYt) closeYt.onclick = function () {
      state.ytForceFull = false;
      if (screen.orientation && screen.orientation.unlock) {
        try { screen.orientation.unlock(); } catch (_) {}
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
