const CACHE_NAME = 'zyveron-music-shell-v13';
const SHELL_ASSETS = [
  '/assets/icon.svg',
  '/assets/icon-192.png',
  '/assets/icon-512.png',
  '/manifest.webmanifest'
];

self.addEventListener('install', (event) => {
  event.waitUntil(
    caches.open(CACHE_NAME)
      .then((cache) => cache.addAll(SHELL_ASSETS))
      .then(() => self.skipWaiting())
  );
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches.keys()
      .then((keys) => Promise.all(
        keys.filter((k) => k !== CACHE_NAME && k !== 'zyveron-music-offline')
          .map((k) => caches.delete(k))
      ))
      .then(() => self.clients.claim())
  );
});

async function serveOfflineTrackWithRange(request, trackId) {
  const cache = await caches.open('zyveron-music-offline');
  const cached = await cache.match('/offline-audio/' + encodeURIComponent(trackId));
  if (!cached) {
    const cleanUrl = new URL(request.url);
    cleanUrl.searchParams.delete('offline');
    return fetch(cleanUrl.toString());
  }
  const rangeHeader = request.headers.get('range');
  const contentType = cached.headers.get('Content-Type') || 'audio/mpeg';
  const buf = await cached.arrayBuffer();
  const total = buf.byteLength;

  if (!rangeHeader) {
    return new Response(buf, {
      status: 200,
      headers: {
        'Content-Type': contentType,
        'Content-Length': String(total),
        'Accept-Ranges': 'bytes'
      }
    });
  }

  const m = /bytes=(\d*)-(\d*)/.exec(rangeHeader);
  const start = m && m[1] ? parseInt(m[1], 10) : 0;
  const end = m && m[2] ? Math.min(total - 1, parseInt(m[2], 10)) : (total - 1);
  if (start >= total || start > end) {
    return new Response(null, {
      status: 416,
      headers: { 'Content-Range': `bytes */${total}` }
    });
  }
  const slice = buf.slice(start, end + 1);
  return new Response(slice, {
    status: 206,
    headers: {
      'Content-Type': contentType,
      'Content-Length': String(slice.byteLength),
      'Content-Range': `bytes ${start}-${end}/${total}`,
      'Accept-Ranges': 'bytes'
    }
  });
}

self.addEventListener('fetch', (event) => {
  if (event.request.method !== 'GET') return;

  let url;
  try {
    url = new URL(event.request.url);
  } catch (_) {
    return;
  }

  // Nunca intercepta requisições externas (capas Deezer, logos de rádios, APIs externas):
  // evita erros de CORS e "Failed to convert value to 'Response'" no Service Worker
  if (url.origin !== self.location.origin) {
    return;
  }

  // Apenas faixas explicitamente baixadas no Modo Offline são servidas pelo cache do SW;
  // streams online de Música e Rádio passam 100% direto pelo pipeline nativo do SO
  if (url.pathname.startsWith('/api/')) {
    if (
      url.pathname === '/api/music.php' &&
      url.searchParams.get('action') === 'stream' &&
      url.searchParams.get('offline') === '1' &&
      url.searchParams.get('id')
    ) {
      event.respondWith(serveOfflineTrackWithRange(event.request, url.searchParams.get('id')));
    }
    return;
  }

  if (url.pathname.endsWith('.apk')) {
    return;
  }

  event.respondWith(
    fetch(event.request)
      .then((resp) => {
        if (resp && resp.ok) {
          const copy = resp.clone();
          caches.open(CACHE_NAME).then((c) => c.put(event.request, copy)).catch(() => {});
        }
        return resp;
      })
      .catch(async () => {
        const cached = await caches.match(event.request);
        if (cached) return cached;
        if (event.request.destination === 'image' || url.pathname === '/favicon.ico') {
          const fallbackIcon = await caches.match('/assets/icon-192.png');
          if (fallbackIcon) return fallbackIcon;
        }
        return new Response('', { status: 504, statusText: 'Offline' });
      })
  );
});
