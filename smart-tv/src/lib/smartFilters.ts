import { AdultContentHelper } from './adultContent';
import { isInternationalCategory } from './categorySorter';
import { SportMatchItem, WeatherInfo, XtreamCategory, XtreamStream } from '../types';

const NOVELA_KEYWORDS = [
  'novela', 'dorama', 'k-drama', 'kdrama', 'c-drama', 'cdrama',
  'reelshort', 'reel short', 'reelsshorts', 'reels short',
  'dramashort', 'drama curto', 'dramas curtos', 'drama shorts', 'short drama',
  'microdrama', 'minidrama', 'mini drama', 'mini serie', 'mini séries', 'minissérie', 'minisserie',
  'romance curto', 'turca', 'turcas', 'brasileira', 'mexicana', 'mexicanas',
  'televisa', 'telemundo', 'viva', 'globoplay novelas', 'tln'
];

const MUSIC_BLOCKED_KEYWORDS = [
  'hbo', '24h', '24 h', '24 horas', '24hrs', '24 hrs', 'séries 24', 'series 24'
];

const MUSIC_KEYWORDS = [
  'music', 'músic', 'musica', 'shows', 'live show', 'lives', 'concert',
  'acústico', 'acustico', 'mtv', 'multishow', 'canal bis', 'vh1',
  'trace', 'sertanej', 'pagode', 'samba', 'gospel', 'rádio', 'radio',
  'karaok', 'festival', 'clipe', 'music box'
];

export function isNovelaMatch(catName: string, itemName: string = ''): boolean {
  if (AdultContentHelper.isAdultCategory(catName) || AdultContentHelper.isAdultCategory(itemName)) {
    return false;
  }
  const c = (catName || '').toLowerCase();
  const n = (itemName || '').toLowerCase();
  return NOVELA_KEYWORDS.some((kw) => c.includes(kw) || n.includes(kw));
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
  if (MUSIC_BLOCKED_KEYWORDS.some((kw) => c.includes(kw) || n.includes(kw))) {
    return false;
  }
  const cleanCat = c === 'live' || c === 'live tv' || c === 'tv ao vivo' ? '' : c;
  return MUSIC_KEYWORDS.some((kw) => cleanCat.includes(kw) || n.includes(kw));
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

export async function fetchSportsAgenda(): Promise<SportMatchItem[]> {
  try {
    const base = resolveApiBase();
    const res = await fetch(`${base}/api/sports-agenda`);
    if (!res.ok) return [];
    const data = await res.json();
    return Array.isArray(data?.items) ? data.items : [];
  } catch {
    return [];
  }
}

export async function fetchWeatherInfo(): Promise<WeatherInfo> {
  try {
    const base = resolveApiBase();
    const res = await fetch(`${base}/api/weather`);
    if (!res.ok) return { tempLabel: '26°C', cityLabel: 'Brasil', iconEmoji: '⛅' };
    const data = await res.json();
    return {
      tempLabel: data?.tempLabel || '26°C',
      cityLabel: data?.cityLabel || 'Brasil',
      iconEmoji: data?.iconEmoji || '⛅'
    };
  } catch {
    return { tempLabel: '26°C', cityLabel: 'Brasil', iconEmoji: '⛅' };
  }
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
