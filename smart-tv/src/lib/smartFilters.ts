import { AdultContentHelper } from './adultContent';
import { isInternationalCategory } from './categorySorter';
import { SportMatchItem, WeatherInfo, XtreamCategory, XtreamStream } from '../types';

// Restrito SOMENTE a Novelas (exclui explicitamente doramas, k-dramas, animes, filmes, etc.)
const NOVELA_BLOCKED_KEYWORDS = [
  'dorama', 'doramas', 'k-drama', 'kdrama', 'c-drama', 'cdrama', 'j-drama', 'jdrama',
  'thai', 'anime', 'desenho', 'infantil', 'kids', 'esport', 'futebol', 'ufc',
  'músic', 'musica', 'music', 'podcast', 'stand up'
];

// Restrito estritamente a canais musicais, shows e lives musicais
const MUSIC_CAT_BLOCKED = [
  'hbo', '24h', '24 h', '24 horas', '24hrs', '24 hrs', 'séries 24', 'series 24',
  'reality', 'talk show', 'game show', 'esport', 'futebol', 'luta', 'ufc',
  'infantil', 'kids', 'notíc', 'notic', 'jornal', 'novela', 'dorama', 'religios', 'cine ', 'filmes'
];

const MUSIC_CAT_KEYWORDS = [
  'music', 'músic', 'musica', 'shows', 'live show', 'lives musicais', 'concert',
  'acústico', 'acustico', 'mtv', 'multishow', 'canal bis', 'vh1', 'trace',
  'sertanej', 'pagode', 'samba', 'gospel', 'rádio', 'radio', 'karaok', 'clipe', 'music box', 'dvd'
];

const MUSIC_ITEM_STRONG_KEYWORDS = [
  'music', 'música', 'musica', 'mtv', 'multishow', 'canal bis', 'vh1', 'trace',
  'karaok', 'music box', 'sertanejo', 'pagode', 'acústico', 'acustico', 'rádio fm', 'radio fm',
  'live show', 'ao vivo show'
];

export function isNovelaCategoryMatch(catName: string): boolean {
  if (AdultContentHelper.isAdultCategory(catName)) return false;
  const c = (catName || '').toLowerCase();
  if (NOVELA_BLOCKED_KEYWORDS.some((kw) => c.includes(kw))) {
    return false;
  }
  return c.includes('novela');
}

export function isNovelaMatch(catName: string, itemName: string = ''): boolean {
  if (AdultContentHelper.isAdultCategory(catName) || AdultContentHelper.isAdultCategory(itemName)) {
    return false;
  }
  const c = (catName || '').toLowerCase();
  const n = (itemName || '').toLowerCase();
  if (NOVELA_BLOCKED_KEYWORDS.some((kw) => c.includes(kw) || n.includes(kw))) {
    return false;
  }
  // Exige correspondência explícita com novela / telenovela (cobre novelas turcas, mexicanas, brasileiras, 24h, etc.)
  return c.includes('novela') || n.includes('novela') || /\bcanal viva\b/i.test(n);
}

export function isMusicCategoryMatch(catName: string): boolean {
  if (AdultContentHelper.isAdultCategory(catName) || isInternationalCategory(catName)) {
    return false;
  }
  const c = (catName || '').toLowerCase();
  if (!c || c === 'live' || c === 'live tv' || c === 'tv ao vivo') return false;
  if (MUSIC_CAT_BLOCKED.some((kw) => c.includes(kw))) {
    return false;
  }
  return MUSIC_CAT_KEYWORDS.some((kw) => c.includes(kw));
}

export function isMusicMatch(catName: string, itemName: string = ''): boolean {
  if (AdultContentHelper.isAdultCategory(catName) || AdultContentHelper.isAdultCategory(itemName)) {
    return false;
  }
  if (isInternationalCategory(catName) || isInternationalCategory(itemName)) {
    return false;
  }
  const c = (catName || '').toLowerCase();
  const n = (itemName || '').toLowerCase();
  if (MUSIC_CAT_BLOCKED.some((kw) => c.includes(kw) || n.includes(kw))) {
    return false;
  }
  const cleanCat = c === 'live' || c === 'live tv' || c === 'tv ao vivo' ? '' : c;
  if (cleanCat && MUSIC_CAT_KEYWORDS.some((kw) => cleanCat.includes(kw))) {
    return true;
  }
  return MUSIC_ITEM_STRONG_KEYWORDS.some((kw) => n.includes(kw));
}

function resolveApiBase(): string {
  if (typeof window !== 'undefined') {
    const h = window.location.hostname;
    if (h === 'localhost' || h === '127.0.0.1' || window.location.host.includes('tvplay.loja-am.top')) {
      return '';
    }
    if (window.location.protocol === 'http:' || window.location.protocol === 'https:') {
      return '';
    }
  }
  return 'https://tvplay.loja-am.top';
}

const ESPN_LEAGUES_FALLBACK = [
  { slug: 'bra.1', label: 'Brasileirão Série A' },
  { slug: 'bra.2', label: 'Brasileirão Série B' },
  { slug: 'bra.copa_do_brazil', label: 'Copa do Brasil' },
  { slug: 'conmebol.libertadores', label: 'Copa Libertadores' },
  { slug: 'conmebol.sudamericana', label: 'Copa Sul-Americana' },
  { slug: 'uefa.champions', label: 'UEFA Champions League' },
  { slug: 'eng.1', label: 'English Premier League' },
  { slug: 'esp.1', label: 'Spanish LALIGA' },
  { slug: 'ita.1', label: 'Campeonato Italiano' },
  { slug: 'ger.1', label: 'Bundesliga' },
  { slug: 'fra.1', label: 'French Ligue 1' }
];

const SPORTS_CACHE_KEY = 'zyveron_sports_agenda_v2';
const SPORTS_CACHE_TTL_MS = 5 * 60 * 1000;
let memorySportsCache: { ts: number; items: SportMatchItem[] } | null = null;

function brDateKey(dateObj: Date): string {
  try {
    return new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Sao_Paulo' }).format(dateObj);
  } catch {
    return dateObj.toISOString().slice(0, 10);
  }
}

function brTimeStr(dateObj: Date): string {
  try {
    return new Intl.DateTimeFormat('pt-BR', {
      timeZone: 'America/Sao_Paulo',
      hour: '2-digit',
      minute: '2-digit'
    }).format(dateObj);
  } catch {
    return '00:00';
  }
}

function espnDateToken(offsetDays: number): string {
  const d = new Date(Date.now() + offsetDays * 86400000);
  return brDateKey(d).replace(/-/g, '');
}

function parseEspnEvents(data: any, fallbackLeague: string): SportMatchItem[] {
  const now = Date.now();
  const todayKey = brDateKey(new Date(now));
  const tomorrowKey = brDateKey(new Date(now + 86400000));
  const events = Array.isArray(data?.events) ? data.events : [];
  const leagueTitle = data?.leagues?.[0]?.shortName || data?.leagues?.[0]?.name || fallbackLeague;

  const out: SportMatchItem[] = [];
  for (const ev of events) {
    const comp = ev?.competitions?.[0];
    const competitors = Array.isArray(comp?.competitors) ? comp.competitors : [];
    const home = competitors.find((c: any) => c.homeAway === 'home') || competitors[0];
    const away = competitors.find((c: any) => c.homeAway === 'away') || competitors[1];
    if (!home || !away) continue;

    const homeName = home?.team?.shortDisplayName || home?.team?.displayName || 'Casa';
    const awayName = away?.team?.shortDisplayName || away?.team?.displayName || 'Fora';
    const homeLogo = home?.team?.logo || '';
    const awayLogo = away?.team?.logo || '';
    const homeScore = home?.score != null ? String(home.score) : '0';
    const awayScore = away?.score != null ? String(away.score) : '0';

    const state = (comp?.status?.type?.state || ev?.status?.type?.state || 'pre') as 'in' | 'pre' | 'post';
    const detail = comp?.status?.type?.shortDetail || ev?.status?.type?.shortDetail || '';
    const evDate = ev?.date ? new Date(ev.date) : new Date();
    const evDayKey = brDateKey(evDate);
    const evTime = brTimeStr(evDate);

    const broadcasts = Array.isArray(comp?.broadcasts)
      ? comp.broadcasts
          .flatMap((b: any) => (Array.isArray(b.names) ? b.names : b.media?.shortName ? [b.media.shortName] : []))
          .filter(Boolean)
      : [];
    const geoBroadcasts = Array.isArray(comp?.geoBroadcasts)
      ? comp.geoBroadcasts.map((g: any) => g?.media?.shortName).filter(Boolean)
      : [];
    const canais = Array.from(new Set([...broadcasts, ...geoBroadcasts])).join(', ');

    let horario = '';
    let dayGroup = 'today';
    const dayMonth = evDayKey.split('-').reverse().slice(0, 2).join('/');
    if (state === 'in') {
      horario = `AO VIVO • ${homeScore} x ${awayScore}`;
      dayGroup = 'live';
    } else if (state === 'post') {
      horario = `ENCERRADO • ${homeScore} x ${awayScore}`;
      dayGroup = evDayKey < todayKey ? 'yesterday' : 'finished';
    } else if (evDayKey === tomorrowKey) {
      horario = `Amanhã • ${evTime}`;
      dayGroup = 'tomorrow';
    } else if (evDayKey === todayKey) {
      horario = `Hoje • ${evTime}`;
      dayGroup = 'today';
    } else {
      horario = `${dayMonth} • ${evTime}`;
      dayGroup = 'other';
    }

    out.push({
      id: String(ev.id || `${fallbackLeague}_${homeName}_${awayName}`),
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
    });
  }
  return out;
}

async function fetchDirectEspnFallback(): Promise<SportMatchItem[]> {
  const datesParam = `${espnDateToken(-1)}-${espnDateToken(3)}`;
  const results = await Promise.allSettled(
    ESPN_LEAGUES_FALLBACK.map(async (lg) => {
      try {
        // Mesma estratégia direta do APK (scoreboard principal traz a rodada ativa, ex: Champions/Brasileirão/Premier)
        const res = await fetch(`https://site.api.espn.com/apis/site/v2/sports/soccer/${lg.slug}/scoreboard`);
        if (res.ok) {
          const parsed = parseEspnEvents(await res.json(), lg.label);
          if (parsed.length > 0) return parsed;
        }
        const resDates = await fetch(
          `https://site.api.espn.com/apis/site/v2/sports/soccer/${lg.slug}/scoreboard?dates=${datesParam}`
        );
        if (!resDates.ok) return [];
        return parseEspnEvents(await resDates.json(), lg.label);
      } catch {
        return [];
      }
    })
  );

  const merged: SportMatchItem[] = [];
  results.forEach((r) => {
    if (r.status === 'fulfilled' && Array.isArray(r.value)) {
      merged.push(...r.value);
    }
  });

  // Mesma prioridade do PanelApi.kt do APK Zyveron Plus: 0=AO VIVO, 1=Hoje pré, 2=Hoje encerrado, 3=Próximos, 4=Encerrados anteriores
  const rank = (m: SportMatchItem) => {
    if (m.isLive) return 0;
    if (!m.isFinished && m.dayGroup === 'today') return 1;
    if (m.isFinished && m.dayGroup === 'finished') return 2;
    if (!m.isFinished) return 3;
    return 4;
  };
  merged.sort((a, b) => rank(a) - rank(b) || a.epochMs - b.epochMs);

  const unique = new Map<string, SportMatchItem>();
  merged.forEach((m) => {
    if (!unique.has(m.id)) unique.set(m.id, m);
  });
  return Array.from(unique.values()).slice(0, 60);
}

export function getCachedSportsAgenda(): SportMatchItem[] {
  if (memorySportsCache && memorySportsCache.items.length > 0) {
    return memorySportsCache.items;
  }
  try {
    const raw = localStorage.getItem(SPORTS_CACHE_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    if (Array.isArray(parsed?.items) && parsed.items.length > 0) {
      return parsed.items;
    }
  } catch {}
  return [];
}

function saveSportsCache(items: SportMatchItem[]): void {
  if (!items || items.length === 0) return;
  memorySportsCache = { ts: Date.now(), items };
  try {
    localStorage.setItem(SPORTS_CACHE_KEY, JSON.stringify({ ts: Date.now(), items }));
  } catch {}
}

export async function fetchSportsAgenda(forceRefresh = false): Promise<SportMatchItem[]> {
  if (!forceRefresh && memorySportsCache && Date.now() - memorySportsCache.ts < SPORTS_CACHE_TTL_MS && memorySportsCache.items.length > 0) {
    return memorySportsCache.items;
  }

  try {
    const base = resolveApiBase();
    const res = await fetch(`${base}/api/sports-agenda`);
    const ct = res.headers.get('content-type') || '';
    if (res.ok && ct.includes('application/json')) {
      const data = await res.json();
      if (Array.isArray(data?.items) && data.items.length > 0) {
        saveSportsCache(data.items);
        return data.items;
      }
    }
  } catch {}

  const direct = await fetchDirectEspnFallback();
  if (direct.length > 0) {
    saveSportsCache(direct);
    return direct;
  }
  return getCachedSportsAgenda();
}

export async function fetchWeatherInfo(): Promise<WeatherInfo> {
  try {
    const base = resolveApiBase();
    const res = await fetch(`${base}/api/weather`);
    const ct = res.headers.get('content-type') || '';
    if (res.ok && ct.includes('application/json')) {
      const data = await res.json();
      if (data?.tempLabel) {
        return {
          tempLabel: data.tempLabel,
          cityLabel: data.cityLabel || 'Brasil',
          iconEmoji: data.iconEmoji || '⛅'
        };
      }
    }
  } catch {}
  return { tempLabel: '26°C', cityLabel: 'Brasil', iconEmoji: '⛅' };
}

export function findLiveChannelsForMatch(
  match: SportMatchItem,
  liveCategories: XtreamCategory[],
  liveChannels: XtreamStream[]
): XtreamStream[] {
  const blockedCatIds = new Set(
    liveCategories.filter((c) => AdultContentHelper.isAdultCategory(c.category_name)).map((c) => c.category_id)
  );
  const safeChannels = liveChannels.filter(
    (ch) => !blockedCatIds.has(ch.category_id) && !AdultContentHelper.isAdultCategory(ch.name)
  );
  if (safeChannels.length === 0) return [];

  const hintText = [match.canais, match.campeonato, match.time_casa, match.time_fora]
    .filter(Boolean)
    .join(' ')
    .toLowerCase();

  const broadcastTokens = [
    'premiere', 'sportv', 'espn', 'globo', 'cazé', 'caze', 'band', 'sbt', 'record',
    'tnt', 'space', 'max', 'paramount', 'prime', 'dazn', 'fox', 'nosso futebol', 'goat',
    'combate', 'ufc', 'disney', 'nbc'
  ].filter((t) => hintText.includes(t));

  if (broadcastTokens.length > 0) {
    const numbered: XtreamStream[] = [];
    for (const token of broadcastTokens) {
      const m = hintText.match(new RegExp(`${token}\\s*(\\d)`));
      if (m && m[1]) {
        const num = m[1];
        safeChannels.forEach((ch) => {
          const low = ch.name.toLowerCase();
          if (low.includes(token) && low.includes(num)) {
            numbered.push(ch);
          }
        });
      }
    }
    if (numbered.length > 0) {
      return Array.from(new Map(numbered.map((c) => [c.stream_id, c])).values());
    }

    const byToken = safeChannels.filter((ch) => {
      const low = ch.name.toLowerCase();
      return broadcastTokens.some((t) => low.includes(t));
    });
    if (byToken.length > 0) return byToken;
  }

  const teamTokens = [match.time_casa, match.time_fora]
    .map((t) => (t || '').trim().toLowerCase())
    .filter((t) => t.length >= 4);

  if (teamTokens.length > 0) {
    const byTeam = safeChannels.filter((ch) => {
      const low = ch.name.toLowerCase();
      return teamTokens.some((t) => low.includes(t));
    });
    if (byTeam.length > 0) return byTeam;
  }

  return [];
}
