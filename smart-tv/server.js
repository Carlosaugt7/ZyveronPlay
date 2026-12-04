import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import zlib from 'node:zlib';
import { fileURLToPath } from 'node:url';

// Desabilita rejeição estrita de certificados TLS não confiáveis/auto-assinados de servidores IPTV
process.env.NODE_TLS_REJECT_UNAUTHORIZED = '0';

const PORT = parseInt(process.env.PORT || '80', 10);
const __dirname = path.dirname(fileURLToPath(import.meta.url));
const DIST = path.join(__dirname, 'dist');

const MIME_TYPES = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'application/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.svg': 'image/svg+xml',
  '.json': 'application/json; charset=utf-8',
  '.xml': 'application/xml; charset=utf-8',
  '.ico': 'image/x-icon',
  '.webp': 'image/webp'
};

// Caches em memória para Agenda ESPN e Clima (zero uso de Firebase)
let sportsAgendaCache = { expiresAt: 0, items: [] };
const weatherCache = new Map();
// Rastreia streams VOD/Série ativos por URL para abortar o Range anterior ao avançar/retroceder (evita max_connections=1)
const activeMediaByTarget = new Map();

const ESPN_LEAGUES = [
  { slug: 'bra.1', label: 'Brasileirão Série A' },
  { slug: 'bra.2', label: 'Brasileirão Série B' },
  { slug: 'bra.copa_do_brazil', label: 'Copa do Brasil' },
  { slug: 'conmebol.libertadores', label: 'Libertadores' },
  { slug: 'conmebol.sudamericana', label: 'Sul-Americana' },
  { slug: 'uefa.champions', label: 'Champions League' },
  { slug: 'eng.1', label: 'Premier League' },
  { slug: 'esp.1', label: 'LaLiga' },
  { slug: 'ita.1', label: 'Serie A Itália' },
  { slug: 'ger.1', label: 'Bundesliga' },
  { slug: 'fra.1', label: 'Ligue 1' }
];

function brDateKey(dateObj) {
  return new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Sao_Paulo' }).format(dateObj);
}

function brTimeStr(dateObj) {
  return new Intl.DateTimeFormat('pt-BR', {
    timeZone: 'America/Sao_Paulo',
    hour: '2-digit',
    minute: '2-digit'
  }).format(dateObj);
}

function espnDateParam(offsetDays) {
  const d = new Date(Date.now() + offsetDays * 86400000);
  return brDateKey(d).replace(/-/g, '');
}

async function loadEspnAgendaItems() {
  const now = Date.now();
  if (sportsAgendaCache.items.length > 0 && now < sportsAgendaCache.expiresAt) {
    return sportsAgendaCache.items;
  }

  const todayKey = brDateKey(new Date());
  const tomorrowKey = brDateKey(new Date(now + 86400000));
  const datesRange = `${espnDateParam(-1)}-${espnDateParam(1)}`;

  const requests = ESPN_LEAGUES.map(async (lg) => {
    const fetchEvents = async (withDateRange) => {
      const url = withDateRange
        ? `https://site.api.espn.com/apis/site/v2/sports/soccer/${lg.slug}/scoreboard?dates=${datesRange}`
        : `https://site.api.espn.com/apis/site/v2/sports/soccer/${lg.slug}/scoreboard`;
      const r = await fetch(url, {
        headers: { 'User-Agent': 'Mozilla/5.0 ZyveronSmartTV/2.0', 'Accept': 'application/json' },
        signal: AbortSignal.timeout(8000)
      });
      if (!r.ok) return { events: [], data: null };
      const data = await r.json();
      const events = Array.isArray(data?.events) ? data.events : [];
      return { events, data };
    };

    try {
      // Consulta primeiro o scoreboard principal da rodada (mesmo padrão do APK Zyveron Plus)
      let { events, data } = await fetchEvents(false);
      if (events.length === 0) {
        ({ events, data } = await fetchEvents(true));
      }
      const leagueTitle = data?.leagues?.[0]?.shortName || data?.leagues?.[0]?.name || lg.label;

      return events.map((ev) => {
        const comp = ev?.competitions?.[0];
        const competitors = Array.isArray(comp?.competitors) ? comp.competitors : [];
        const home = competitors.find((c) => c.homeAway === 'home') || competitors[0];
        const away = competitors.find((c) => c.homeAway === 'away') || competitors[1];
        if (!home || !away) return null;

        const homeName = home?.team?.shortDisplayName || home?.team?.displayName || 'Casa';
        const awayName = away?.team?.shortDisplayName || away?.team?.displayName || 'Fora';
        const homeLogo = home?.team?.logo || '';
        const awayLogo = away?.team?.logo || '';
        const homeScore = home?.score != null ? String(home.score) : '0';
        const awayScore = away?.score != null ? String(away.score) : '0';

        const state = comp?.status?.type?.state || ev?.status?.type?.state || 'pre';
        const detail = comp?.status?.type?.shortDetail || ev?.status?.type?.shortDetail || '';
        const evDate = ev?.date ? new Date(ev.date) : new Date();
        const evDayKey = brDateKey(evDate);
        const evTime = brTimeStr(evDate);

        const broadcasts = Array.isArray(comp?.broadcasts)
          ? comp.broadcasts
              .flatMap((b) => (Array.isArray(b.names) ? b.names : b.media?.shortName ? [b.media.shortName] : []))
              .filter(Boolean)
          : [];
        const geoBroadcasts = Array.isArray(comp?.geoBroadcasts)
          ? comp.geoBroadcasts.map((g) => g?.media?.shortName).filter(Boolean)
          : [];
        const canais = Array.from(new Set([...broadcasts, ...geoBroadcasts])).join(', ');

        let horario = '';
        let dayGroup = 'today';
        if (state === 'in') {
          horario = `AO VIVO • ${homeScore} x ${awayScore}${detail ? ` (${detail})` : ''}`;
          dayGroup = 'live';
        } else if (state === 'post') {
          horario = `Encerrado • ${homeScore} x ${awayScore}`;
          dayGroup = evDayKey < todayKey ? 'yesterday' : 'finished';
        } else if (evDayKey === tomorrowKey) {
          horario = `Amanhã • ${evTime}`;
          dayGroup = 'tomorrow';
        } else if (evDayKey === todayKey) {
          horario = `Hoje • ${evTime}`;
          dayGroup = 'today';
        } else {
          horario = `${evDayKey.split('-').reverse().slice(0, 2).join('/')} • ${evTime}`;
          dayGroup = 'other';
        }

        return {
          id: String(ev.id || `${lg.slug}_${homeName}_${awayName}`),
          campeonato: leagueTitle,
          time_casa: homeName,
          time_fora: awayName,
          escudo_casa: homeLogo,
          escudo_fora: awayLogo,
          placar_casa: homeScore,
          placar_fora: awayScore,
          horario,
          statusState: state,
          dayGroup,
          isLive: state === 'in',
          isFinished: state === 'post',
          isTomorrow: evDayKey === tomorrowKey,
          canais,
          epochMs: evDate.getTime()
        };
      }).filter(Boolean);
    } catch {
      return [];
    }
  });

  const settled = await Promise.all(requests);
  const merged = settled.flat();

  // Ordena exatamente como PanelApi.kt do APK Zyveron Plus:
  // 0=AO VIVO, 1=Hoje pré-jogo, 2=Hoje encerrado, 3=Amanhã/Próximos, 4=Encerrados anteriores
  const rank = (m) => {
    if (m.isLive) return 0;
    if (!m.isFinished && m.dayGroup === 'today') return 1;
    if (m.isFinished && m.dayGroup === 'finished') return 2;
    if (!m.isFinished) return 3;
    return 4;
  };
  merged.sort((a, b) => rank(a) - rank(b) || a.epochMs - b.epochMs);

  // Deduplica por id e limita
  const seen = new Set();
  const unique = [];
  for (const m of merged) {
    if (!seen.has(m.id)) {
      seen.add(m.id);
      unique.push(m);
    }
  }

  if (unique.length > 0) {
    sportsAgendaCache = { expiresAt: now + 180000, items: unique.slice(0, 60) };
  }
  return unique.slice(0, 60);
}

async function fetchWeatherByIp(clientIp) {
  const key = clientIp || 'default';
  const cached = weatherCache.get(key);
  if (cached && Date.now() - cached.expiresAt < 1800000) {
    return cached.data;
  }
  try {
    const geoUrl = clientIp
      ? `http://ip-api.com/json/${encodeURIComponent(clientIp)}?fields=status,city,region,lat,lon`
      : `http://ip-api.com/json/?fields=status,city,region,lat,lon`;
    const gRes = await fetch(geoUrl, { signal: AbortSignal.timeout(4000) });
    const geo = await gRes.json();
    if (geo && geo.status === 'success' && typeof geo.lat === 'number' && typeof geo.lon === 'number') {
      const wRes = await fetch(
        `https://api.open-meteo.com/v1/forecast?latitude=${geo.lat}&longitude=${geo.lon}&current_weather=true`,
        { signal: AbortSignal.timeout(4000) }
      );
      const wJson = await wRes.json();
      const temp = Math.round(wJson?.current_weather?.temperature ?? 26);
      const code = Number(wJson?.current_weather?.weathercode ?? 1);
      const emoji = code >= 95 ? '⛈️' : code >= 51 ? '🌧️' : code >= 2 ? '⛅' : '☀️';
      const data = {
        tempLabel: `${temp}°C`,
        cityLabel: geo.city ? `${geo.city}` : 'Brasil',
        iconEmoji: emoji
      };
      weatherCache.set(key, { expiresAt: Date.now() + 1800000, data });
      return data;
    }
  } catch {}
  return { tempLabel: '26°C', cityLabel: 'Brasil', iconEmoji: '⛅' };
}

const server = http.createServer(async (req, res) => {
  // CORS universal para Smart TVs e navegadores
  res.setHeader('Access-Control-Allow-Origin', '*');
  res.setHeader('Access-Control-Allow-Methods', 'GET, POST, OPTIONS, HEAD');
  res.setHeader('Access-Control-Allow-Headers', '*');

  if (req.method === 'OPTIONS') {
    res.writeHead(204);
    res.end();
    return;
  }

  const parsedUrl = new URL(req.url, `http://${req.headers.host || 'localhost'}`);

  // 1. PROXY ENDPOINT (/api/proxy?url=...)
  if (parsedUrl.pathname === '/api/proxy') {
    const target = parsedUrl.searchParams.get('url');
    if (!target) {
      res.writeHead(400, { 'Content-Type': 'text/plain' });
      res.end('Missing url parameter');
      return;
    }

    try {
      // Extrai e sanitiza IP do cliente
      let rawIp = req.headers['cf-connecting-ip'] || req.headers['x-real-ip'] || req.headers['x-forwarded-for'] || req.socket.remoteAddress || '';
      if (typeof rawIp === 'string' && rawIp.includes(',')) {
        rawIp = rawIp.split(',')[0].trim();
      }
      // Painéis Xtream Codes / IPTV crasham (500) ou bloqueiam (403) com endereços IPv6 em X-Forwarded-For
      const isIpv4 = typeof rawIp === 'string' && /^(\d{1,3}\.){3}\d{1,3}$/.test(rawIp.trim());
      const clientIp = isIpv4 ? rawIp.trim() : '';

      // Provedores IPTV / CDN utilizam Cloudflare para bloquear User-Agents de navegadores comuns em streams ao vivo.
      // O User-Agent 'IPTVSmartersPro' é universalmente aceito pelas CDNs e balanceadores de carga IPTV.
      const isMediaTarget = target.includes('/live/') || target.includes('/movie/') || target.includes('/series/') || target.includes('.m3u8') || target.includes('.ts');
      const defaultUserAgent = isMediaTarget
        ? 'IPTVSmartersPro'
        : 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36';

      const upstreamHeaders = {
        'User-Agent': defaultUserAgent,
        'Accept': '*/*', // Aceita streams de vídeo, m3u8, ts, json sem disparar HTTP 406
        'Accept-Language': 'pt-BR,pt;q=0.9,en-US;q=0.8,en;q=0.7',
        'Connection': 'keep-alive'
      };

      if (clientIp) {
        upstreamHeaders['X-Forwarded-For'] = clientIp;
        upstreamHeaders['X-Real-IP'] = clientIp;
      }

      if (req.headers.range) {
        upstreamHeaders['Range'] = req.headers.range;
      }

      // Se for novo Range/seek em Filme, Série ou Novela já aberto, encerra a leitura anterior antes de abrir a nova
      const isVodSeekTarget = (target.includes('/movie/') || target.includes('/series/')) && req.method !== 'HEAD';
      if (isVodSeekTarget && req.headers.range && activeMediaByTarget.has(target)) {
        try { activeMediaByTarget.get(target)(); } catch {}
        activeMediaByTarget.delete(target);
        await new Promise((r) => setTimeout(r, 150));
      }

      // Controle de cancelamento quando o cliente fechar a conexão antes do fim da resposta
      let clientClosed = false;
      let upstreamAbort = new AbortController();
      let activeReader = null;
      const cleanupOnClose = () => {
        if (clientClosed) return;
        clientClosed = true;
        if (isVodSeekTarget && activeMediaByTarget.get(target) === cleanupOnClose) {
          activeMediaByTarget.delete(target);
        }
        try { upstreamAbort.abort(); } catch {}
        if (activeReader) {
          try { activeReader.cancel(); } catch {}
        }
      };
      if (isVodSeekTarget) {
        activeMediaByTarget.set(target, cleanupOnClose);
      }
      // Usa apenas res.on('close') verificando !res.writableEnded para evitar abortos prematuros atrás de proxies HTTP/2
      res.on('close', () => {
        if (!res.writableEnded) {
          cleanupOnClose();
        } else if (isVodSeekTarget && activeMediaByTarget.get(target) === cleanupOnClose) {
          activeMediaByTarget.delete(target);
        }
      });

      const fetchWithHeaderTimeout = async (ua, headerTimeoutMs) => {
        const ctrl = new AbortController();
        upstreamAbort = ctrl;
        const timer = setTimeout(() => {
          try { ctrl.abort(); } catch {}
        }, headerTimeoutMs);
        try {
          return await fetch(target, {
            method: req.method === 'HEAD' ? 'HEAD' : 'GET',
            headers: { ...upstreamHeaders, 'User-Agent': ua },
            redirect: 'follow',
            signal: ctrl.signal
          });
        } finally {
          clearTimeout(timer);
        }
      };

      // Timeout apenas para receber headers HTTP (55s para listas PHP gigantes; 20s para mídia)
      const headerTimeoutMs = isMediaTarget ? 20000 : 55000;
      let upstreamRes;
      try {
        upstreamRes = await fetchWithHeaderTimeout(defaultUserAgent, headerTimeoutMs);
      } catch (fetchErr) {
        if (clientClosed) return;
        const altUa = defaultUserAgent === 'IPTVSmartersPro'
          ? 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36'
          : 'IPTVSmartersPro';
        upstreamRes = await fetchWithHeaderTimeout(altUa, headerTimeoutMs);
      }

      if (clientClosed) return;

      // Em seeks (Range) rápidos de VOD/Séries, alguns CDNs retornam 403/503 enquanto liberam o slot anterior: aguarda e tenta até 2x
      if (isVodSeekTarget && (upstreamRes.status === 403 || upstreamRes.status === 429 || upstreamRes.status === 503)) {
        for (const waitMs of [450, 900]) {
          try { await upstreamRes.body?.cancel(); } catch {}
          await new Promise((r) => setTimeout(r, waitMs));
          if (clientClosed) return;
          try {
            const retrySeekRes = await fetchWithHeaderTimeout(defaultUserAgent, 20000);
            upstreamRes = retrySeekRes;
            if (retrySeekRes.ok || retrySeekRes.status < 400) break;
          } catch (_) {}
        }
      }

      // Se o servidor IPTV respondeu 403 Forbidden para o User-Agent Chrome, tenta novamente como IPTVSmartersPro
      if (upstreamRes.status === 403 && defaultUserAgent !== 'IPTVSmartersPro') {
        try {
          const retryRes = await fetchWithHeaderTimeout('IPTVSmartersPro', 15000);
          if (retryRes.ok || retryRes.status < 400) {
            upstreamRes = retryRes;
          }
        } catch (_) {}
      }

      if (clientClosed) return;

      const rawContentType = upstreamRes.headers.get('content-type') || 'application/octet-stream';
      const isM3u8 = target.includes('.m3u8') || rawContentType.includes('mpegurl') || rawContentType.includes('application/x-mpegURL');

      // Se for manifesto HLS (.m3u8), reescreve links absolutos e relativos para o proxy seguro HTTPS
      if (isM3u8 && upstreamRes.status === 200) {
        const text = await upstreamRes.text();
        if (clientClosed) return;

        const rawProto = String(req.headers['x-forwarded-proto'] || 'https').split(',')[0].trim().toLowerCase();
        const proto = rawProto === 'http' ? 'http' : 'https';
        const host = req.headers.host || 'tvplay.loja-am.top';
        const proxyPrefix = `${proto}://${host}/api/proxy?url=`;

        const finalUrlObj = new URL(upstreamRes.url || target);
        const finalOrigin = finalUrlObj.origin;
        const finalPath = finalUrlObj.pathname;
        const finalDir = finalPath.substring(0, finalPath.lastIndexOf('/') + 1);
        const finalBase = finalOrigin + finalDir;

        const lines = text.split(/\r?\n/);
        const rewrittenLines = lines.map((line) => {
          const trimmed = line.trim();
          if (!trimmed) return line;

          // Se for chave de criptografia HLS (#EXT-X-KEY)
          if (trimmed.startsWith('#EXT-X-KEY:') && trimmed.includes('URI=')) {
            return line.replace(/URI="([^"]+)"/, (_, uri) => {
              let fullUri = uri;
              if (!fullUri.startsWith('http://') && !fullUri.startsWith('https://')) {
                fullUri = fullUri.startsWith('/') ? (finalOrigin + fullUri) : (finalBase + fullUri);
              }
              return `URI="${proxyPrefix}${encodeURIComponent(fullUri)}"`;
            });
          }

          // Se for outra tag ou comentário HLS
          if (trimmed.startsWith('#')) {
            return line;
          }

          // É segmento .ts, fMP4 ou sub-playlist m3u8
          let fullUrl = trimmed;
          if (!fullUrl.startsWith('http://') && !fullUrl.startsWith('https://')) {
            fullUrl = fullUrl.startsWith('/') ? (finalOrigin + fullUrl) : (finalBase + fullUrl);
          }

          return `${proxyPrefix}${encodeURIComponent(fullUrl)}`;
        });

        res.writeHead(200, {
          'Content-Type': 'application/vnd.apple.mpegurl',
          'Access-Control-Allow-Origin': '*',
          'Access-Control-Allow-Methods': 'GET, POST, OPTIONS, HEAD',
          'Cache-Control': 'no-cache'
        });
        res.end(rewrittenLines.join('\n'));
        return;
      }

      let contentType = rawContentType;
      if (target.includes('.mp4')) {
        contentType = 'video/mp4';
      } else if (target.includes('.ts')) {
        contentType = 'video/mp2t';
      } else if (target.includes('.m3u8')) {
        contentType = 'application/vnd.apple.mpegurl';
      }

      const contentLength = upstreamRes.headers.get('content-length');
      const acceptRanges = upstreamRes.headers.get('accept-ranges');
      const contentRange = upstreamRes.headers.get('content-range');

      const headers = {
        'Content-Type': contentType,
        'Access-Control-Allow-Origin': '*',
        'Access-Control-Allow-Methods': 'GET, POST, OPTIONS, HEAD',
        'Cache-Control': 'no-cache'
      };

      // Não repassa Content-Length se a resposta tiver sido descompactada (evita mismatch de tamanho em listagens)
      if (contentLength && !upstreamRes.headers.get('content-encoding')) headers['Content-Length'] = contentLength;
      if (acceptRanges || isVodSeekTarget) headers['Accept-Ranges'] = acceptRanges || 'bytes';
      if (contentRange) headers['Content-Range'] = contentRange;

      res.writeHead(upstreamRes.status, headers);

      if (upstreamRes.body && req.method !== 'HEAD') {
        activeReader = upstreamRes.body.getReader();
        while (!clientClosed) {
          const { done, value } = await activeReader.read();
          if (done || clientClosed) break;
          res.write(value);
        }
        if (clientClosed) {
          try { await activeReader.cancel(); } catch {}
        }
      }
      if (!res.writableEnded) res.end();
    } catch (err) {
      console.error(`[Proxy Error] Falha ao consultar ${target}:`, err.message);
      if (!res.headersSent) {
        res.writeHead(502, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ error: 'Proxy failed', message: err.message }));
      } else {
        res.end();
      }
    }
    return;
  }

  // 1B. ENDPOINT AGENDA ESPORTIVA (ESPN com cache em memória)
  if (parsedUrl.pathname === '/api/sports-agenda') {
    try {
      const items = await loadEspnAgendaItems();
      res.writeHead(200, {
        'Content-Type': 'application/json; charset=utf-8',
        'Access-Control-Allow-Origin': '*',
        'Cache-Control': 'public, max-age=120'
      });
      res.end(JSON.stringify({ ok: true, items }));
    } catch (err) {
      res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' });
      res.end(JSON.stringify({ ok: false, items: [], error: err.message }));
    }
    return;
  }

  // 1C. ENDPOINT CLIMA POR IP
  if (parsedUrl.pathname === '/api/weather') {
    try {
      let rawIp = req.headers['cf-connecting-ip'] || req.headers['x-real-ip'] || req.headers['x-forwarded-for'] || req.socket.remoteAddress || '';
      if (typeof rawIp === 'string' && rawIp.includes(',')) rawIp = rawIp.split(',')[0].trim();
      const cleanIp = /^(\d{1,3}\.){3}\d{1,3}$/.test(rawIp.trim()) ? rawIp.trim() : '';
      const info = await fetchWeatherByIp(cleanIp);
      res.writeHead(200, {
        'Content-Type': 'application/json; charset=utf-8',
        'Access-Control-Allow-Origin': '*',
        'Cache-Control': 'public, max-age=900'
      });
      res.end(JSON.stringify(info));
    } catch {
      res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' });
      res.end(JSON.stringify({ tempLabel: '26°C', cityLabel: 'Brasil', iconEmoji: '⛅' }));
    }
    return;
  }

  // 2. ARQUIVOS ESTÁTICOS DO CLIENTE (dist/)
  let requestedPath = path.normalize(parsedUrl.pathname).replace(/^(\.\.[\/\\])+/, '');
  let filePath = path.join(DIST, requestedPath);

  // Fallback SPA para index.html se não for arquivo físico existente
  if (requestedPath === '/' || !fs.existsSync(filePath) || fs.statSync(filePath).isDirectory()) {
    filePath = path.join(DIST, 'index.html');
  }

  const ext = path.extname(filePath).toLowerCase();
  const contentType = MIME_TYPES[ext] || 'application/octet-stream';
  const isHtml = ext === '.html';

  fs.readFile(filePath, (err, data) => {
    if (err) {
      res.writeHead(404, { 'Content-Type': 'text/plain' });
      res.end('File Not Found');
      return;
    }

    const acceptEncoding = req.headers['accept-encoding'] || '';
    const shouldGzip = !isHtml && (contentType.includes('text') || contentType.includes('javascript') || contentType.includes('json'));

    if (shouldGzip && acceptEncoding.includes('gzip')) {
      zlib.gzip(data, (gzipErr, compressed) => {
        if (gzipErr) {
          res.writeHead(200, { 'Content-Type': contentType });
          res.end(data);
        } else {
          res.writeHead(200, {
            'Content-Type': contentType,
            'Content-Encoding': 'gzip',
            'Cache-Control': 'public, max-age=31536000, immutable'
          });
          res.end(compressed);
        }
      });
    } else {
      res.writeHead(200, {
        'Content-Type': contentType,
        'Cache-Control': isHtml ? 'no-cache' : 'public, max-age=31536000'
      });
      res.end(data);
    }
  });
});

server.listen(PORT, '0.0.0.0', () => {
  console.log(`Zyveron Smart TV Server running on port ${PORT}`);
});
