import React, { useState, useEffect, useMemo, useRef, useCallback } from 'react';
import { XtreamClient } from '../lib/xtream';
import { AdultContentHelper } from '../lib/adultContent';
import { fetchSportsAgenda, fetchWeatherInfo, getCachedSportsAgenda } from '../lib/smartFilters';
import { XtreamVod, XtreamSeries, DeviceActivation, SportMatchItem, WeatherInfo } from '../types';
import {
  Tv,
  Film,
  RefreshCw,
  Wifi,
  LogOut,
  X,
  ArrowRight,
  Radio
} from 'lucide-react';
import { useNetworkQuality } from '../hooks/useNetworkQuality';
import { useSpatialNav } from '../hooks/useSpatialNav';
import { executeExitApp } from '../lib/exitApp';
import { MainSection } from '../components/NavigationBar';

interface HomeViewProps {
  client: XtreamClient;
  device: DeviceActivation | null;
  onNavigate: (section: MainSection, extra?: { categoryId?: string; streamId?: number }) => void;
  onSyncContent: () => void;
  reloadKey?: number;
  onSwitchPlaylist?: (index: number) => void;
}

function cleanTitle(rawName: string): string {
  if (!rawName) return '';
  return rawName
    .toLowerCase()
    .replace(/[\[\(][^\]\)]*[\]\)]/g, ' ')
    .replace(/\b(4k|fhd|hd|sd|1080p|720p|2160p|hevc|x264|x265|dublado|legendado|dual|leg|dub|nacional|web-?dl|bluray)\b/gi, ' ')
    .replace(/[^a-z0-9]/gi, '')
    .trim();
}

export function deduplicateVods(vods: XtreamVod[], limit = 10): XtreamVod[] {
  if (!vods || !Array.isArray(vods)) return [];
  const result: XtreamVod[] = [];
  const seenIds = new Set<number>();
  const seenTitles = new Set<string>();

  for (const item of vods) {
    if (!item || !item.stream_id || seenIds.has(item.stream_id)) continue;
    if (AdultContentHelper.isAdultCategory(item.name || '')) continue;

    const clean = cleanTitle(item.name || '');
    const titleKey = clean.length >= 2 ? clean : (item.name || '').toLowerCase().trim();
    if (titleKey && seenTitles.has(titleKey)) continue;

    seenIds.add(item.stream_id);
    if (titleKey) seenTitles.add(titleKey);
    result.push(item);

    if (result.length >= limit) break;
  }

  return result;
}

export function deduplicateSeries(seriesList: XtreamSeries[], limit = 10): XtreamSeries[] {
  if (!seriesList || !Array.isArray(seriesList)) return [];
  const result: XtreamSeries[] = [];
  const seenIds = new Set<number>();
  const seenTitles = new Set<string>();

  for (const item of seriesList) {
    if (!item || !item.series_id || seenIds.has(item.series_id)) continue;
    if (AdultContentHelper.isAdultCategory(item.name || '')) continue;

    const clean = cleanTitle(item.name || '');
    const titleKey = clean.length >= 2 ? clean : (item.name || '').toLowerCase().trim();
    if (titleKey && seenTitles.has(titleKey)) continue;

    seenIds.add(item.series_id);
    if (titleKey) seenTitles.add(titleKey);
    result.push(item);

    if (result.length >= limit) break;
  }

  return result;
}

export const HomeView: React.FC<HomeViewProps> = ({
  client,
  device,
  onNavigate,
  onSyncContent,
  reloadKey = 0,
  onSwitchPlaylist
}) => {
  const [liveCount, setLiveCount] = useState<number>(() => {
    const cached = localStorage.getItem('zyveron_live_count');
    return cached ? parseInt(cached, 10) : 0;
  });
  const [vodCount, setVodCount] = useState<number>(() => {
    const cached = localStorage.getItem('zyveron_vod_count');
    return cached ? parseInt(cached, 10) : 0;
  });
  const [seriesCount, setSeriesCount] = useState<number>(() => {
    const cached = localStorage.getItem('zyveron_series_count');
    return cached ? parseInt(cached, 10) : 0;
  });

  const [featuredVods, setFeaturedVods] = useState<XtreamVod[]>(() => {
    try {
      const cached = localStorage.getItem('zyveron_featured_vods');
      return cached ? deduplicateVods(JSON.parse(cached), 10) : [];
    } catch {
      return [];
    }
  });
  const [featuredSeries, setFeaturedSeries] = useState<XtreamSeries[]>(() => {
    try {
      const cached = localStorage.getItem('zyveron_featured_series');
      return cached ? deduplicateSeries(JSON.parse(cached), 10) : [];
    } catch {
      return [];
    }
  });

  const [isLoading, setIsLoading] = useState<boolean>(liveCount === 0 && vodCount === 0);
  const [isSyncing, setIsSyncing] = useState<boolean>(false);
  const [syncFeedback, setSyncFeedback] = useState<string | null>(null);
  const [currentTime, setCurrentTime] = useState<string>('');
  const [weather, setWeather] = useState<WeatherInfo>({ tempLabel: '26°C', cityLabel: 'Brasil', iconEmoji: '⛅' });
  const [sportsMatches, setSportsMatches] = useState<SportMatchItem[]>(() => getCachedSportsAgenda().slice(0, 15));
  const [sportTickerIdx, setSportTickerIdx] = useState<number>(0);

  const network = useNetworkQuality();
  const hasMultiplePlaylists = Boolean(device?.playlists && device.playlists.length > 1);

  // Mapa de foco:
  // Grid 2x3 esquerda: 0 (TV ao Vivo), 1 (Filmes), 2 (Séries), 3 (Esportes), 4 (Novelas), 5 (Músicas)
  // Grid Filmes: 10..13 | Grid Séries: 20..23
  // Barra inferior direita: 33 (Contas), 31 (Ajustes), 30 (Recarregar)
  // Barra topo direita: 42 (Sair)
  const [focusedId, setFocusedId] = useState<number>(0);
  const [showExitConfirmModal, setShowExitConfirmModal] = useState<boolean>(false);
  const [exitModalBtnIdx, setExitModalBtnIdx] = useState<number>(0);
  const activeCarouselRef = useRef<HTMLButtonElement>(null);

  const visibleVods = useMemo(() => featuredVods.slice(0, 4), [featuredVods]);
  const visibleSeries = useMemo(() => featuredSeries.slice(0, 4), [featuredSeries]);

  useEffect(() => {
    if (activeCarouselRef.current && ((focusedId >= 10 && focusedId <= 13) || (focusedId >= 20 && focusedId <= 23))) {
      activeCarouselRef.current.scrollIntoView({ inline: 'center', block: 'nearest', behavior: 'smooth' });
    }
  }, [focusedId]);

  useEffect(() => {
    const updateTime = () => {
      const now = new Date();
      const hours = String(now.getHours()).padStart(2, '0');
      const minutes = String(now.getMinutes()).padStart(2, '0');
      setCurrentTime(`${hours}:${minutes}`);
    };
    updateTime();
    const interval = setInterval(updateTime, 10000);
    return () => clearInterval(interval);
  }, []);

  const greeting = useMemo(() => {
    const hour = new Date().getHours();
    if (hour >= 5 && hour < 12) return 'Bom dia';
    if (hour >= 12 && hour < 18) return 'Boa tarde';
    return 'Boa noite';
  }, []);

  // Clima real por IP + Agenda de Esportes ESPN (via endpoints locais/server.js sem gastar Firebase)
  useEffect(() => {
    let mounted = true;
    fetchWeatherInfo().then((w) => {
      if (mounted) setWeather(w);
    });
    fetchSportsAgenda().then((items) => {
      if (mounted && items.length > 0) {
        setSportsMatches(items.slice(0, 15));
      }
    });
    return () => {
      mounted = false;
    };
  }, [reloadKey]);

  // Rotação automática do jogo em destaque dentro do card Esportes (a cada 5s)
  useEffect(() => {
    if (sportsMatches.length <= 1) return;
    const t = setInterval(() => {
      setSportTickerIdx((prev) => (prev + 1) % sportsMatches.length);
    }, 5000);
    return () => clearInterval(t);
  }, [sportsMatches.length]);

  const currentFeaturedMatch = sportsMatches[sportTickerIdx] || null;

  useEffect(() => {
    let isMounted = true;
    if (featuredVods.length === 0 && featuredSeries.length === 0) {
      setIsLoading(true);
    }

    const loadData = async () => {
      try {
        const [vodCatsSettled, seriesCatsSettled] = await Promise.allSettled([
          client.getVodCategories(),
          client.getSeriesCategories()
        ]);

        const vodCats = vodCatsSettled.status === 'fulfilled' ? vodCatsSettled.value : [];
        const seriesCats = seriesCatsSettled.status === 'fulfilled' ? seriesCatsSettled.value : [];

        const safeVodCats = vodCats.filter((c) => !AdultContentHelper.isAdultCategory(c.category_name));
        const safeSeriesCats = seriesCats.filter((c) => !AdultContentHelper.isAdultCategory(c.category_name));

        const targetVodCat = safeVodCats.length > 0
          ? safeVodCats.find((c) => /lançamento|cinema|novidade|estreia|2026|2025/i.test(c.category_name)) || safeVodCats[0]
          : null;

        const targetSeriesCat = safeSeriesCats.length > 0
          ? safeSeriesCats.find((c) => /lançamento|novidade|destaque|netflix|globo|hbo/i.test(c.category_name)) || safeSeriesCats[0]
          : null;

        const [vodStreamsSettled, seriesStreamsSettled] = await Promise.allSettled([
          targetVodCat ? client.getVodStreams(targetVodCat.category_id) : Promise.resolve([]),
          targetSeriesCat ? client.getSeries(targetSeriesCat.category_id) : Promise.resolve([])
        ]);

        if (isMounted && vodStreamsSettled.status === 'fulfilled' && vodStreamsSettled.value.length > 0) {
          const topVods = deduplicateVods(vodStreamsSettled.value, 10);
          if (topVods.length > 0) {
            setFeaturedVods(topVods);
            try { localStorage.setItem('zyveron_featured_vods', JSON.stringify(topVods)); } catch {}
          }
        }

        if (isMounted && seriesStreamsSettled.status === 'fulfilled' && seriesStreamsSettled.value.length > 0) {
          const topSeries = deduplicateSeries(seriesStreamsSettled.value, 10);
          if (topSeries.length > 0) {
            setFeaturedSeries(topSeries);
            try { localStorage.setItem('zyveron_featured_series', JSON.stringify(topSeries)); } catch {}
          }
        }

        if (isMounted) setIsLoading(false);

        // Só baixa as listas completas (30-50 MB) em background se o cache de contagens ainda estiver vazio
        // ou após reloadKey explícito; evita saturar a conexão IPTV quando o usuário entra direto nos canais
        const hasCachedCounts =
          Number(localStorage.getItem('zyveron_live_count') || '0') > 0 &&
          Number(localStorage.getItem('zyveron_vod_count') || '0') > 0 &&
          Number(localStorage.getItem('zyveron_series_count') || '0') > 0;

        if (!hasCachedCounts || reloadKey > 0) {
          (async () => {
            try {
              await new Promise((r) => setTimeout(r, 1200));
              if (!isMounted) return;

              const liveRes = await client.getLiveStreams().catch(() => null);
              if (!isMounted) return;
              if (Array.isArray(liveRes) && liveRes.length > 0) {
                setLiveCount(liveRes.length);
                try { localStorage.setItem('zyveron_live_count', String(liveRes.length)); } catch {}
              }

              const allVodRes = await client.getVodStreams().catch(() => null);
              if (!isMounted) return;
              if (Array.isArray(allVodRes) && allVodRes.length > 0) {
                setVodCount(allVodRes.length);
                try { localStorage.setItem('zyveron_vod_count', String(allVodRes.length)); } catch {}
                setFeaturedVods((prev) => {
                  if (prev.length > 0) return prev;
                  const top = deduplicateVods(allVodRes, 10);
                  try { localStorage.setItem('zyveron_featured_vods', JSON.stringify(top)); } catch {}
                  return top;
                });
              }

              const allSeriesRes = await client.getSeries().catch(() => null);
              if (!isMounted) return;
              if (Array.isArray(allSeriesRes) && allSeriesRes.length > 0) {
                setSeriesCount(allSeriesRes.length);
                try { localStorage.setItem('zyveron_series_count', String(allSeriesRes.length)); } catch {}
                setFeaturedSeries((prev) => {
                  if (prev.length > 0) return prev;
                  const top = deduplicateSeries(allSeriesRes, 10);
                  try { localStorage.setItem('zyveron_featured_series', JSON.stringify(top)); } catch {}
                  return top;
                });
              }
            } catch {}
          })();
        }
      } catch (err) {
        console.warn('[HomeView] Erro ao processar dados do catálogo:', err);
      } finally {
        if (isMounted) setIsLoading(false);
      }
    };

    loadData();
    return () => {
      isMounted = false;
    };
  }, [client, reloadKey]);

  const handleSyncCatalog = async () => {
    if (isSyncing) return;
    setIsSyncing(true);
    setSyncFeedback('Sincronizando...');
    // Limpa somente cache da Xtream localmente sem disparar reload duplo nem reconexão Firebase
    client.clearCache();

    let updatedAny = false;
    try {
      // 1. Atualiza Clima + Esportes + Destaques rapidamente (~1s)
      const [weatherRes, agendaRes, vodCats, seriesCats] = await Promise.all([
        fetchWeatherInfo().catch(() => null),
        fetchSportsAgenda(true).catch(() => []),
        client.getVodCategories().catch(() => []),
        client.getSeriesCategories().catch(() => [])
      ]);

      if (weatherRes) setWeather(weatherRes);
      if (Array.isArray(agendaRes) && agendaRes.length > 0) {
        setSportsMatches(agendaRes.slice(0, 15));
        updatedAny = true;
      }

      const safeVodCats = (vodCats || []).filter((c) => !AdultContentHelper.isAdultCategory(c.category_name));
      const targetVodCat = safeVodCats.find((c) => /lançamento|cinema|novidade|estreia|2026|2025/i.test(c.category_name)) || safeVodCats[0];
      if (targetVodCat) {
        const catVods = await client.getVodStreams(targetVodCat.category_id).catch(() => []);
        if (Array.isArray(catVods) && catVods.length > 0) {
          const topVods = deduplicateVods(catVods, 10);
          if (topVods.length > 0) {
            setFeaturedVods(topVods);
            try { localStorage.setItem('zyveron_featured_vods', JSON.stringify(topVods)); } catch {}
            updatedAny = true;
          }
        }
      }

      const safeSeriesCats = (seriesCats || []).filter((c) => !AdultContentHelper.isAdultCategory(c.category_name));
      const targetSeriesCat = safeSeriesCats.find((c) => /lançamento|novidade|destaque|netflix|globo|hbo/i.test(c.category_name)) || safeSeriesCats[0];
      if (targetSeriesCat) {
        const catSeries = await client.getSeries(targetSeriesCat.category_id).catch(() => []);
        if (Array.isArray(catSeries) && catSeries.length > 0) {
          const topSeries = deduplicateSeries(catSeries, 10);
          if (topSeries.length > 0) {
            setFeaturedSeries(topSeries);
            try { localStorage.setItem('zyveron_featured_series', JSON.stringify(topSeries)); } catch {}
            updatedAny = true;
          }
        }
      }

      // 2. Contagens completas sequenciais (só sobrescreve se retornar dados válidos > 0)
      const streams = await client.getLiveStreams().catch(() => null);
      if (Array.isArray(streams) && streams.length > 0) {
        setLiveCount(streams.length);
        try { localStorage.setItem('zyveron_live_count', String(streams.length)); } catch {}
        updatedAny = true;
      }

      const vods = await client.getVodStreams().catch(() => null);
      if (Array.isArray(vods) && vods.length > 0) {
        setVodCount(vods.length);
        try { localStorage.setItem('zyveron_vod_count', String(vods.length)); } catch {}
        updatedAny = true;
      }

      const seriesList = await client.getSeries().catch(() => null);
      if (Array.isArray(seriesList) && seriesList.length > 0) {
        setSeriesCount(seriesList.length);
        try { localStorage.setItem('zyveron_series_count', String(seriesList.length)); } catch {}
        updatedAny = true;
      }

      setSyncFeedback(updatedAny ? 'Atualizado!' : 'Sem alterações');
    } catch {
      setSyncFeedback(updatedAny ? 'Atualizado!' : 'Tente novamente');
    } finally {
      setIsSyncing(false);
      setTimeout(() => setSyncFeedback(null), 3500);
    }
  };

  const triggerAction = useCallback((id: number) => {
    if (id === 0) onNavigate('live');
    else if (id === 1) onNavigate('vod');
    else if (id === 2) onNavigate('series');
    else if (id === 3) onNavigate('sports');
    else if (id === 4) onNavigate('novelas');
    else if (id === 5) onNavigate('music');
    else if (id === 30) handleSyncCatalog();
    else if (id === 31) onNavigate('settings');
    else if (id === 33) {
      if (hasMultiplePlaylists) {
        onSwitchPlaylist?.(device?.activePlaylistIndex === 0 ? 1 : 0);
      } else {
        onNavigate('settings');
      }
    } else if (id === 42) {
      setShowExitConfirmModal(true);
      setExitModalBtnIdx(1);
    } else if (id >= 10 && id <= 13) {
      const idx = id - 10;
      if (visibleVods[idx]) onNavigate('vod', { streamId: visibleVods[idx].stream_id });
    } else if (id >= 20 && id <= 23) {
      const idx = id - 20;
      if (visibleSeries[idx]) onNavigate('series', { streamId: visibleSeries[idx].series_id });
    }
  }, [onNavigate, visibleVods, visibleSeries, device, onSwitchPlaylist, hasMultiplePlaylists]);

  useSpatialNav({
    onUp: () => {
      if (showExitConfirmModal) return;
      setFocusedId((prev) => {
        if (prev === 2) return 0;
        if (prev === 3) return 1;
        if (prev === 4) return 2;
        if (prev === 5) return 3;
        if (prev === 0 || prev === 1) return 42;
        if (prev >= 10 && prev <= 13) return 42;
        if (prev >= 20 && prev <= 23) return Math.min(10 + Math.max(0, visibleVods.length - 1), prev - 10);
        if (prev === 33 || prev === 31 || prev === 30) {
          return visibleSeries.length > 0 ? 20 : 5;
        }
        return prev;
      });
    },
    onDown: () => {
      if (showExitConfirmModal) return;
      setFocusedId((prev) => {
        if (prev === 42) return 1;
        if (prev === 0) return 2;
        if (prev === 1) return 3;
        if (prev === 2) return 4;
        if (prev === 3) return 5;
        if (prev === 4 || prev === 5) return 33;
        if (prev >= 10 && prev <= 13) {
          return visibleSeries.length > 0 ? Math.min(20 + visibleSeries.length - 1, prev + 10) : 33;
        }
        if (prev >= 20 && prev <= 23) return 31;
        return prev;
      });
    },
    onLeft: () => {
      if (showExitConfirmModal) {
        setExitModalBtnIdx(0);
        return;
      }
      setFocusedId((prev) => {
        if (prev === 1) return 0;
        if (prev === 3) return 2;
        if (prev === 5) return 4;
        if (prev === 30) return 31;
        if (prev === 31) return 33;
        if (prev === 33) return 5;
        if (prev >= 10 && prev <= 13) return prev === 10 ? 1 : prev - 1;
        if (prev >= 20 && prev <= 23) return prev === 20 ? 3 : prev - 1;
        return prev;
      });
    },
    onRight: () => {
      if (showExitConfirmModal) {
        setExitModalBtnIdx(1);
        return;
      }
      setFocusedId((prev) => {
        if (prev === 0) return 1;
        if (prev === 2) return 3;
        if (prev === 4) return 5;
        if (prev === 1) return visibleVods.length > 0 ? 10 : 33;
        if (prev === 3) return visibleSeries.length > 0 ? 20 : 33;
        if (prev === 5) return 33;
        if (prev === 33) return 31;
        if (prev === 31) return 30;
        if (prev >= 10 && prev < 13 && prev - 10 < visibleVods.length - 1) return prev + 1;
        if (prev >= 20 && prev < 23 && prev - 20 < visibleSeries.length - 1) return prev + 1;
        return prev;
      });
    },
    onSelect: () => {
      if (showExitConfirmModal) {
        if (exitModalBtnIdx === 1) executeExitApp();
        else setShowExitConfirmModal(false);
        return;
      }
      triggerAction(focusedId);
    },
    onBack: () => {
      if (showExitConfirmModal) {
        executeExitApp();
        return;
      }
      setShowExitConfirmModal(true);
      setExitModalBtnIdx(0);
    },
    priority: 0
  }, [focusedId, visibleVods, visibleSeries, triggerAction, showExitConfirmModal, exitModalBtnIdx]);

  return (
    <div
      className="w-full min-h-screen md:h-screen text-white flex flex-col justify-between p-3 sm:p-5 md:p-6 select-none overflow-y-auto md:overflow-hidden overflow-x-hidden custom-scrollbar"
      style={{
        background:
          'radial-gradient(circle at 15% 20%, rgba(14, 165, 233, 0.18), transparent 40%), radial-gradient(circle at 85% 25%, rgba(139, 92, 246, 0.22), transparent 45%), linear-gradient(135deg, #060b1f 0%, #0b1236 50%, #090e26 100%)'
      }}
    >
      {/* 1. CABEÇALHO UNIFICADO (Logo Esq | Saudação Centro | Relógio + Wi-Fi + Clima + Sair Dir) */}
      <header className="w-full flex flex-wrap items-center justify-between gap-3 shrink-0 mb-3 md:mb-4">
        {/* Logo Oficial Zyveron Play */}
        <div className="flex items-center gap-3">
          <div className="w-10 h-10 sm:w-12 sm:h-12 rounded-xl bg-gradient-to-br from-cyan-400/25 to-emerald-400/20 border border-cyan-400/40 flex items-center justify-center shadow-lg shadow-cyan-950/50">
            <svg viewBox="0 0 36 36" className="w-6 h-6 sm:w-8 sm:h-8">
              <defs>
                <linearGradient id="zyvLogoGrad" x1="0" y1="0" x2="1" y2="1">
                  <stop offset="0%" stopColor="#38BDF8" />
                  <stop offset="100%" stopColor="#34D399" />
                </linearGradient>
              </defs>
              <path
                d="M10 7.5C10 6.1 11.5 5.3 12.7 6L28.2 16.5C29.3 17.2 29.3 18.8 28.2 19.5L12.7 30C11.5 30.7 10 29.9 10 28.5V7.5Z"
                fill="none"
                stroke="url(#zyvLogoGrad)"
                strokeWidth="3.2"
                strokeLinejoin="round"
              />
              <path d="M15 13L23 18L15 23V13Z" fill="url(#zyvLogoGrad)" />
            </svg>
          </div>
          <div className="flex flex-col">
            <span className="text-lg sm:text-2xl font-black tracking-wider text-white leading-none">ZYVERON</span>
            <span className="text-[10px] sm:text-xs font-bold tracking-[0.35em] text-sky-300 mt-0.5">— PLAY —</span>
          </div>
        </div>

        {/* Saudação Central */}
        <div className="text-center hidden sm:block">
          <h1 className="text-xl md:text-3xl font-black text-white tracking-tight">Olá, {greeting}!</h1>
          <p className="text-xs md:text-sm text-slate-300">
            Escolha uma seção abaixo para começar a assistir Zyveron Play
          </p>
        </div>

        {/* Status + Botão Sair ampliados à Direita */}
        <div className="flex items-center gap-3 sm:gap-5">
          <span className="font-mono text-lg sm:text-2xl md:text-3xl font-black text-white tracking-tight">
            {currentTime || '--:--'}
          </span>
          <Wifi className={`w-6 h-6 sm:w-7 sm:h-7 ${network.iconColor}`} />
          <span className="text-base sm:text-xl md:text-2xl font-bold text-slate-100 flex items-center gap-1.5">
            <span>{weather.iconEmoji}</span>
            <span>{weather.tempLabel}</span>
          </span>
          <button
            type="button"
            onClick={() => triggerAction(42)}
            onMouseEnter={() => setFocusedId(42)}
            className={`px-3.5 py-2 rounded-xl flex items-center gap-2 text-sm sm:text-base md:text-lg font-bold transition cursor-pointer ${
              focusedId === 42
                ? 'bg-rose-500 text-white ring-2 ring-white shadow-lg shadow-rose-500/40'
                : 'bg-white/10 text-slate-100 hover:bg-rose-500/25 hover:text-rose-200 border border-white/15'
            }`}
          >
            <LogOut className="w-5 h-5 sm:w-6 sm:h-6" />
            <span>Sair</span>
          </button>
        </div>
      </header>

      {/* 2. CORPO PRINCIPAL: ESQUERDA GRID 2x3 | DIREITA DESTAQUES + AÇÕES */}
      <main className="w-full flex-1 min-h-0 grid grid-cols-12 gap-4 md:gap-6 items-stretch">
        {/* COLUNA ESQUERDA: GRID 2x3 (TV ao Vivo, Filmes, Séries, Esportes, Novelas, Músicas) */}
        <div className="col-span-12 md:col-span-5 grid grid-cols-2 grid-rows-3 gap-3 sm:gap-4 h-full min-h-[420px]">
          {/* 0. TV AO VIVO */}
          <button
            type="button"
            onClick={() => triggerAction(0)}
            onMouseEnter={() => setFocusedId(0)}
            className={`group rounded-2xl p-4 sm:p-5 flex flex-col items-center justify-center text-center transition-all duration-200 cursor-pointer relative overflow-hidden ${
              focusedId === 0
                ? 'scale-[1.03] border-2 border-white ring-4 ring-sky-400/60 bg-[#0d193d] shadow-2xl shadow-sky-500/40'
                : 'border border-sky-400/50 bg-[#0b1332] hover:border-sky-300 shadow-[0_0_20px_rgba(56,189,248,0.18)]'
            }`}
          >
            <img
              src="./cards/bg-live.jpg"
              alt=""
              aria-hidden="true"
              className="absolute inset-0 w-full h-full object-cover opacity-55 group-hover:opacity-70 transition-opacity pointer-events-none"
            />
            <div className="absolute inset-0 bg-gradient-to-t from-[#060d24]/95 via-[#091433]/70 to-[#0a183b]/45 pointer-events-none" />
            <div className="absolute top-0 inset-x-6 h-[2px] bg-gradient-to-r from-transparent via-cyan-300 to-transparent opacity-90 z-10" />
            <div className="relative z-10 flex flex-col items-center">
              <div className="mb-2 text-sky-300">
                <svg viewBox="0 0 48 48" className="w-12 h-12 sm:w-14 sm:h-14 lg:w-16 lg:h-16 drop-shadow-[0_2px_10px_rgba(0,0,0,0.85)]">
                  <path d="M12 16C12 24 19 31 27 31" stroke="#E2E8F0" strokeWidth="3.5" fill="none" strokeLinecap="round" />
                  <path d="M15 11C12 18 22 28 31 27L15 11Z" fill="#CBD5E1" />
                  <line x1="21" y1="20" x2="31" y2="10" stroke="#38BDF8" strokeWidth="2.5" strokeLinecap="round" />
                  <circle cx="32" cy="9" r="2.5" fill="#38BDF8" />
                  <path d="M16 39H28L23 31H21L16 39Z" fill="#94A3B8" />
                </svg>
              </div>
              <h3 className="text-xl sm:text-2xl md:text-[28px] lg:text-[32px] xl:text-[34px] font-black text-white leading-tight drop-shadow-[0_2px_8px_rgba(0,0,0,0.95)]">
                TV ao Vivo
              </h3>
              <p className="text-sm sm:text-base md:text-lg text-slate-100 font-bold mt-1 drop-shadow-[0_1px_6px_rgba(0,0,0,0.95)]">
                {liveCount > 0 ? `${liveCount} canais` : isLoading ? 'Carregando...' : 'Grade completa'}
              </p>
            </div>
          </button>

          {/* 1. FILMES */}
          <button
            type="button"
            onClick={() => triggerAction(1)}
            onMouseEnter={() => setFocusedId(1)}
            className={`group rounded-2xl p-4 sm:p-5 flex flex-col items-center justify-center text-center transition-all duration-200 cursor-pointer relative overflow-hidden ${
              focusedId === 1
                ? 'scale-[1.03] border-2 border-white ring-4 ring-violet-400/60 bg-[#11153a] shadow-2xl shadow-violet-500/40'
                : 'border border-violet-400/50 bg-[#0e1233] hover:border-violet-300 shadow-[0_0_20px_rgba(167,139,250,0.18)]'
            }`}
          >
            <img
              src="./cards/bg-movies.jpg"
              alt=""
              aria-hidden="true"
              className="absolute inset-0 w-full h-full object-cover opacity-55 group-hover:opacity-70 transition-opacity pointer-events-none"
            />
            <div className="absolute inset-0 bg-gradient-to-t from-[#080a22]/95 via-[#0e1133]/70 to-[#141740]/45 pointer-events-none" />
            <div className="absolute top-0 inset-x-6 h-[2px] bg-gradient-to-r from-transparent via-violet-300 to-transparent opacity-90 z-10" />
            <div className="relative z-10 flex flex-col items-center">
              <div className="mb-2">
                <Film className="w-12 h-12 sm:w-14 sm:h-14 lg:w-16 lg:h-16 text-white drop-shadow-[0_2px_10px_rgba(0,0,0,0.9)]" />
              </div>
              <h3 className="text-xl sm:text-2xl md:text-[28px] lg:text-[32px] xl:text-[34px] font-black text-white leading-tight drop-shadow-[0_2px_8px_rgba(0,0,0,0.95)]">
                Filmes
              </h3>
              <p className="text-sm sm:text-base md:text-lg text-slate-100 font-bold mt-1 drop-shadow-[0_1px_6px_rgba(0,0,0,0.95)]">
                {vodCount > 0 ? `${vodCount} filmes` : 'Catálogo VOD'}
              </p>
            </div>
          </button>

          {/* 2. SÉRIES */}
          <button
            type="button"
            onClick={() => triggerAction(2)}
            onMouseEnter={() => setFocusedId(2)}
            className={`group rounded-2xl p-4 sm:p-5 flex flex-col items-center justify-center text-center transition-all duration-200 cursor-pointer relative overflow-hidden ${
              focusedId === 2
                ? 'scale-[1.03] border-2 border-white ring-4 ring-sky-400/60 bg-[#0d1736] shadow-2xl shadow-sky-500/35'
                : 'border border-sky-400/40 bg-[#0b1230] hover:border-sky-300'
            }`}
          >
            <img
              src="./cards/bg-series.jpg"
              alt=""
              aria-hidden="true"
              className="absolute inset-0 w-full h-full object-cover opacity-55 group-hover:opacity-70 transition-opacity pointer-events-none"
            />
            <div className="absolute inset-0 bg-gradient-to-t from-[#070d24]/95 via-[#0a1333]/70 to-[#0e1a40]/45 pointer-events-none" />
            <div className="relative z-10 flex flex-col items-center">
              <div className="mb-2">
                <Tv className="w-12 h-12 sm:w-14 sm:h-14 lg:w-16 lg:h-16 text-sky-300 drop-shadow-[0_2px_10px_rgba(0,0,0,0.9)]" />
              </div>
              <h3 className="text-xl sm:text-2xl md:text-[28px] lg:text-[32px] xl:text-[34px] font-black text-white leading-tight drop-shadow-[0_2px_8px_rgba(0,0,0,0.95)]">
                Séries
              </h3>
              <p className="text-sm sm:text-base md:text-lg text-slate-100 font-bold mt-1 drop-shadow-[0_1px_6px_rgba(0,0,0,0.95)]">
                {seriesCount > 0 ? `${seriesCount} séries` : 'Temporadas'}
              </p>
            </div>
          </button>

          {/* 3. ESPORTES — Carrossel Agenda e Resultados igual ao APK (sem background de foto) */}
          <button
            type="button"
            onClick={() => triggerAction(3)}
            onMouseEnter={() => setFocusedId(3)}
            className={`group rounded-2xl p-2.5 sm:p-3 flex flex-col justify-between text-center transition-all duration-200 cursor-pointer relative overflow-hidden ${
              focusedId === 3
                ? 'scale-[1.03] border-2 border-white ring-4 ring-sky-400/70 bg-gradient-to-b from-[#0c2345] to-[#081329] shadow-2xl shadow-sky-500/40'
                : 'border border-sky-400/50 bg-gradient-to-b from-[#0b1b36] to-[#071124] hover:border-sky-300 shadow-[0_0_20px_rgba(14,165,233,0.18)]'
            }`}
          >
            {/* Topo: ⚽ Liga (pos/total) */}
            <div className="w-full flex items-center justify-center gap-1.5 text-sm sm:text-base md:text-[17px] font-black text-slate-100 truncate px-1">
              <span className="truncate">
                ⚽ {currentFeaturedMatch ? `${currentFeaturedMatch.campeonato} (${sportTickerIdx + 1}/${sportsMatches.length})` : 'Agenda e Resultados'}
              </span>
              {currentFeaturedMatch?.isLive && (
                <span className="inline-flex items-center gap-0.5 px-2 py-0.5 rounded-full bg-emerald-400 text-black text-xs font-black shrink-0">
                  <Radio className="w-3 h-3 animate-pulse" /> VIVO
                </span>
              )}
            </div>

            {/* Centro: [Escudo Casa]  VS / Placar + Pill Verde  [Escudo Fora] */}
            {currentFeaturedMatch ? (
              <div className="w-full flex items-center justify-between gap-1.5 my-1 px-1">
                <div className="flex flex-col items-center w-[28%] min-w-0 gap-1">
                  {currentFeaturedMatch.escudo_casa ? (
                    <img
                      src={currentFeaturedMatch.escudo_casa}
                      alt={currentFeaturedMatch.time_casa}
                      className="w-10 h-10 sm:w-12 sm:h-12 object-contain drop-shadow"
                    />
                  ) : (
                    <div className="w-10 h-10 sm:w-12 sm:h-12 rounded-full bg-slate-800 flex items-center justify-center text-xs sm:text-sm font-bold">
                      {currentFeaturedMatch.time_casa.slice(0, 2).toUpperCase()}
                    </div>
                  )}
                  <span className="text-sm sm:text-base md:text-lg font-black text-white uppercase truncate w-full">
                    {currentFeaturedMatch.time_casa}
                  </span>
                </div>

                <div className="flex flex-col items-center justify-center flex-1 min-w-0">
                  <span className="text-2xl sm:text-3xl font-black text-white leading-none tracking-wide">
                    {currentFeaturedMatch.isLive || currentFeaturedMatch.isFinished
                      ? `${currentFeaturedMatch.placar_casa} - ${currentFeaturedMatch.placar_fora}`
                      : 'VS'}
                  </span>
                  <span
                    className={`mt-1.5 px-3 py-1 rounded-full text-xs sm:text-sm md:text-[15px] font-black whitespace-nowrap ${
                      currentFeaturedMatch.isLive
                        ? 'bg-emerald-500 text-black'
                        : currentFeaturedMatch.isFinished
                        ? 'bg-slate-600 text-white'
                        : 'bg-emerald-500 text-white'
                    }`}
                  >
                    {currentFeaturedMatch.isLive
                      ? 'AO VIVO'
                      : currentFeaturedMatch.isFinished
                      ? 'ENCERRADO'
                      : currentFeaturedMatch.horario}
                  </span>
                  <span className="text-xs sm:text-sm md:text-[15px] text-sky-300 font-bold truncate max-w-full mt-1">
                    {currentFeaturedMatch.canais ? `📺 ${currentFeaturedMatch.canais}` : 'Ver Agenda ›'}
                  </span>
                </div>

                <div className="flex flex-col items-center w-[28%] min-w-0 gap-1">
                  {currentFeaturedMatch.escudo_fora ? (
                    <img
                      src={currentFeaturedMatch.escudo_fora}
                      alt={currentFeaturedMatch.time_fora}
                      className="w-10 h-10 sm:w-12 sm:h-12 object-contain drop-shadow"
                    />
                  ) : (
                    <div className="w-10 h-10 sm:w-12 sm:h-12 rounded-full bg-slate-800 flex items-center justify-center text-xs sm:text-sm font-bold">
                      {currentFeaturedMatch.time_fora.slice(0, 2).toUpperCase()}
                    </div>
                  )}
                  <span className="text-sm sm:text-base md:text-lg font-black text-white uppercase truncate w-full">
                    {currentFeaturedMatch.time_fora}
                  </span>
                </div>
              </div>
            ) : (
              <div className="flex flex-col items-center justify-center py-2">
                <span className="text-2xl sm:text-3xl font-black text-white">Esportes</span>
                <span className="text-sm sm:text-base text-emerald-300 font-semibold mt-0.5">Carregando agenda...</span>
              </div>
            )}

            {/* Rodapé azul estilo botão APK */}
            <div className="w-full py-1.5 sm:py-2 rounded-xl bg-sky-600/90 group-hover:bg-sky-500 text-white text-sm sm:text-base md:text-[17px] font-black tracking-wide transition-colors">
              VER AGENDA COMPLETA ›
            </div>
          </button>

          {/* 4. NOVELAS */}
          <button
            type="button"
            onClick={() => triggerAction(4)}
            onMouseEnter={() => setFocusedId(4)}
            className={`group rounded-2xl p-4 sm:p-5 flex flex-col items-center justify-center text-center transition-all duration-200 cursor-pointer relative overflow-hidden ${
              focusedId === 4
                ? 'scale-[1.03] border-2 border-white ring-4 ring-fuchsia-400/60 bg-[#1a103b] shadow-2xl shadow-fuchsia-500/40'
                : 'border border-fuchsia-400/55 bg-[#120e33] hover:border-fuchsia-300 shadow-[0_0_20px_rgba(217,70,239,0.2)]'
            }`}
          >
            <img
              src="./cards/bg-novelas.jpg"
              alt=""
              aria-hidden="true"
              className="absolute inset-0 w-full h-full object-cover opacity-55 group-hover:opacity-70 transition-opacity pointer-events-none"
            />
            <div className="absolute inset-0 bg-gradient-to-t from-[#0e0826]/95 via-[#180f38]/70 to-[#231247]/45 pointer-events-none" />
            <div className="absolute bottom-0 inset-x-6 h-[2px] bg-gradient-to-r from-transparent via-fuchsia-400 to-transparent opacity-90 z-10" />
            <div className="relative z-10 flex flex-col items-center">
              <div className="mb-2">
                {/* Ícone Máscaras Teatrais de Novelas */}
                <svg viewBox="0 0 56 48" className="w-14 h-12 sm:w-16 sm:h-14 lg:w-[72px] lg:h-16 drop-shadow-[0_2px_10px_rgba(0,0,0,0.9)]">
                  <path
                    d="M8 10C15 7 25 7 31 10V23C31 32 24 38 19.5 39.5C15 38 8 32 8 23V10Z"
                    fill="#38BDF8"
                    stroke="#0284C7"
                    strokeWidth="1.5"
                  />
                  <circle cx="15.5" cy="19" r="2" fill="#0F172A" />
                  <circle cx="23.5" cy="19" r="2" fill="#0F172A" />
                  <path d="M15 27C17 30 22 30 24 27" stroke="#0F172A" strokeWidth="2.2" fill="none" strokeLinecap="round" />
                  <path
                    d="M25 14C32 11 42 11 48 14V27C48 36 41 42 36.5 43.5C32 42 25 36 25 27V14Z"
                    fill="#FB7185"
                    stroke="#E11D48"
                    strokeWidth="1.5"
                  />
                  <circle cx="32.5" cy="23" r="2" fill="#4C0519" />
                  <circle cx="40.5" cy="23" r="2" fill="#4C0519" />
                  <path d="M32 32C34 29.5 39 29.5 41 32" stroke="#4C0519" strokeWidth="2.2" fill="none" strokeLinecap="round" />
                </svg>
              </div>
              <h3 className="text-xl sm:text-2xl md:text-[28px] lg:text-[32px] xl:text-[34px] font-black text-white leading-tight drop-shadow-[0_2px_8px_rgba(0,0,0,0.95)]">
                Novelas
              </h3>
              <p className="text-sm sm:text-base md:text-lg text-slate-100 font-bold mt-1 drop-shadow-[0_1px_6px_rgba(0,0,0,0.95)]">
                Somente novelas
              </p>
            </div>
          </button>

          {/* 5. MÚSICAS */}
          <button
            type="button"
            onClick={() => triggerAction(5)}
            onMouseEnter={() => setFocusedId(5)}
            className={`group rounded-2xl p-4 sm:p-5 flex flex-col items-center justify-center text-center transition-all duration-200 cursor-pointer relative overflow-hidden ${
              focusedId === 5
                ? 'scale-[1.03] border-2 border-white ring-4 ring-rose-400/60 bg-[#1a1230] shadow-2xl shadow-rose-500/40'
                : 'border border-rose-400/55 bg-[#140e29] hover:border-rose-300 shadow-[0_0_20px_rgba(244,63,94,0.18)]'
            }`}
          >
            <img
              src="./cards/bg-music.jpg"
              alt=""
              aria-hidden="true"
              className="absolute inset-0 w-full h-full object-cover opacity-55 group-hover:opacity-70 transition-opacity pointer-events-none"
            />
            <div className="absolute inset-0 bg-gradient-to-t from-[#0d081c]/95 via-[#170f2e]/70 to-[#261233]/45 pointer-events-none" />
            <div className="absolute bottom-0 inset-x-6 h-[2px] bg-gradient-to-r from-transparent via-amber-400 to-transparent opacity-90 z-10" />
            <div className="relative z-10 flex flex-col items-center">
              <div className="mb-2">
                {/* Ícone Exclusivo Músicas (Fone + Nota Musical Neon) */}
                <svg viewBox="0 0 52 48" className="w-14 h-12 sm:w-16 sm:h-14 lg:w-[72px] lg:h-16 drop-shadow-[0_2px_10px_rgba(0,0,0,0.9)]">
                  <defs>
                    <linearGradient id="zyvMusicGrad" x1="0" y1="0" x2="1" y2="1">
                      <stop offset="0%" stopColor="#F43F5E" />
                      <stop offset="50%" stopColor="#F59E0B" />
                      <stop offset="100%" stopColor="#38BDF8" />
                    </linearGradient>
                  </defs>
                  <path
                    d="M10 27V23C10 14.2 17.2 7 26 7C34.8 7 42 14.2 42 23V27"
                    fill="none"
                    stroke="url(#zyvMusicGrad)"
                    strokeWidth="3.2"
                    strokeLinecap="round"
                  />
                  <rect x="6" y="24" width="7" height="13" rx="3.5" fill="#38BDF8" />
                  <rect x="39" y="24" width="7" height="13" rx="3.5" fill="#F43F5E" />
                  <path d="M23 32V18L33 15.5V29.5" stroke="#FDE68A" strokeWidth="2.8" fill="none" strokeLinecap="round" strokeLinejoin="round" />
                  <circle cx="20.5" cy="32.5" r="3.2" fill="#F59E0B" />
                  <circle cx="30.5" cy="30" r="3.2" fill="#F59E0B" />
                </svg>
              </div>
              <h3 className="text-xl sm:text-2xl md:text-[28px] lg:text-[32px] xl:text-[34px] font-black text-white leading-tight drop-shadow-[0_2px_8px_rgba(0,0,0,0.95)]">
                Músicas
              </h3>
              <p className="text-sm sm:text-base md:text-lg text-slate-100 font-bold mt-1 drop-shadow-[0_1px_6px_rgba(0,0,0,0.95)]">
                Canais, lives e shows
              </p>
            </div>
          </button>
        </div>

        {/* COLUNA DIREITA: FILMES EM DESTAQUE (4) + SÉRIES EM DESTAQUE (4) + BOTÕES INFERIORES */}
        <div className="col-span-12 md:col-span-7 flex flex-col justify-between gap-3 sm:gap-4 h-full min-h-0">
          {/* 1. FILMES EM DESTAQUE */}
          <section className="flex-1 flex flex-col min-h-0">
            <div className="flex items-center justify-between mb-2 shrink-0">
              <div className="flex items-center gap-2">
                <span className="text-sm sm:text-base md:text-lg font-black tracking-wider text-slate-100 uppercase flex items-center gap-2">
                  🎬 FILMES EM DESTAQUE
                </span>
              </div>
              <button
                type="button"
                onClick={() => triggerAction(1)}
                className="text-xs sm:text-sm font-bold text-slate-300 hover:text-white flex items-center gap-1 cursor-pointer"
              >
                <span>Ver catálogo</span>
                <ArrowRight className="w-4 h-4" />
              </button>
            </div>

            <div className="grid grid-cols-2 sm:grid-cols-4 gap-3 sm:gap-4 flex-1 min-h-0">
              {visibleVods.length > 0 ? (
                visibleVods.map((vod, idx) => {
                  const targetId = 10 + idx;
                  const isItemFocused = focusedId === targetId;
                  return (
                    <button
                      key={`vod-${vod.stream_id}-${idx}`}
                      type="button"
                      ref={isItemFocused ? activeCarouselRef : null}
                      onClick={() => onNavigate('vod', { streamId: vod.stream_id })}
                      onMouseEnter={() => setFocusedId(targetId)}
                      className={`w-full h-full min-h-[165px] md:min-h-0 rounded-2xl overflow-hidden relative transition-all duration-200 cursor-pointer focus:outline-none ${
                        isItemFocused
                          ? 'scale-[1.03] border-2 border-white shadow-2xl shadow-sky-500/45 ring-4 ring-sky-400 z-10'
                          : 'border border-white/15 bg-slate-900/80 hover:border-slate-400'
                      }`}
                    >
                      {vod.stream_icon ? (
                        <img
                          src={vod.stream_icon}
                          alt={vod.name}
                          className="w-full h-full object-cover"
                          loading="lazy"
                          onError={(e) => { (e.target as HTMLElement).style.display = 'none'; }}
                        />
                      ) : (
                        <div className="w-full h-full bg-slate-800 flex items-center justify-center text-4xl">🎬</div>
                      )}
                      <div className="absolute inset-x-0 bottom-0 bg-gradient-to-t from-black via-black/85 to-transparent p-2.5 text-left">
                        <p className="text-xs sm:text-sm font-bold text-white truncate">{vod.name}</p>
                        {vod.rating && (
                          <p className="text-[11px] sm:text-xs text-amber-400 font-bold mt-0.5">★ {vod.rating}</p>
                        )}
                      </div>
                    </button>
                  );
                })
              ) : (
                <div className="col-span-4 w-full h-full min-h-[165px] rounded-2xl border border-slate-800/80 bg-slate-900/40 flex items-center justify-center text-slate-400 text-sm">
                  {isLoading ? 'Carregando lançamentos...' : 'Acesse Filmes no menu ao lado.'}
                </div>
              )}
            </div>
          </section>

          {/* 2. SÉRIES EM DESTAQUE */}
          <section className="flex-1 flex flex-col min-h-0">
            <div className="flex items-center justify-between mb-2 shrink-0">
              <div className="flex items-center gap-2">
                <span className="text-sm sm:text-base md:text-lg font-black tracking-wider text-slate-100 uppercase flex items-center gap-2">
                  📺 SÉRIES EM DESTAQUE
                </span>
              </div>
              <button
                type="button"
                onClick={() => triggerAction(2)}
                className="text-xs sm:text-sm font-bold text-slate-300 hover:text-white flex items-center gap-1 cursor-pointer"
              >
                <span>Ver catálogo</span>
                <ArrowRight className="w-4 h-4" />
              </button>
            </div>

            <div className="grid grid-cols-2 sm:grid-cols-4 gap-3 sm:gap-4 flex-1 min-h-0">
              {visibleSeries.length > 0 ? (
                visibleSeries.map((series, idx) => {
                  const targetId = 20 + idx;
                  const isItemFocused = focusedId === targetId;
                  return (
                    <button
                      key={`series-${series.series_id}-${idx}`}
                      type="button"
                      ref={isItemFocused ? activeCarouselRef : null}
                      onClick={() => onNavigate('series', { streamId: series.series_id })}
                      onMouseEnter={() => setFocusedId(targetId)}
                      className={`w-full h-full min-h-[165px] md:min-h-0 rounded-2xl overflow-hidden relative transition-all duration-200 cursor-pointer focus:outline-none ${
                        isItemFocused
                          ? 'scale-[1.03] border-2 border-white shadow-2xl shadow-sky-500/45 ring-4 ring-sky-400 z-10'
                          : 'border border-white/15 bg-slate-900/80 hover:border-slate-400'
                      }`}
                    >
                      {series.cover ? (
                        <img
                          src={series.cover}
                          alt={series.name}
                          className="w-full h-full object-cover"
                          loading="lazy"
                          onError={(e) => { (e.target as HTMLElement).style.display = 'none'; }}
                        />
                      ) : (
                        <div className="w-full h-full bg-slate-800 flex items-center justify-center text-4xl">📺</div>
                      )}
                      <div className="absolute inset-x-0 bottom-0 bg-gradient-to-t from-black via-black/85 to-transparent p-2.5 text-left">
                        <p className="text-xs sm:text-sm font-bold text-white truncate">{series.name}</p>
                        {series.rating && (
                          <p className="text-[11px] sm:text-xs text-amber-400 font-bold mt-0.5">★ {series.rating}</p>
                        )}
                      </div>
                    </button>
                  );
                })
              ) : (
                <div className="col-span-4 w-full h-full min-h-[165px] rounded-2xl border border-slate-800/80 bg-slate-900/40 flex items-center justify-center text-slate-400 text-sm">
                  {isLoading ? 'Carregando séries...' : 'Acesse Séries no menu ao lado.'}
                </div>
              )}
            </div>
          </section>

          {/* 3. PÍLULAS INFERIORES DIREITA: Contas | Ajustes | Recarregar */}
          <div className="flex flex-wrap items-center justify-between gap-2 pt-1">
            <span className="text-[10px] text-slate-400 font-mono hidden sm:inline">
              MAC: {device?.mac || '--:--:--:--:--:--'} • {device?.serverName || 'Zyveron Server'}
            </span>

            <div className="flex items-center gap-2 sm:gap-3 ml-auto">
              <button
                type="button"
                onClick={() => triggerAction(33)}
                onMouseEnter={() => setFocusedId(33)}
                className={`px-5 py-2 rounded-full text-xs sm:text-sm font-bold transition cursor-pointer ${
                  focusedId === 33
                    ? 'bg-sky-400 text-black ring-2 ring-white scale-105 shadow-lg'
                    : 'bg-[#1b223a]/90 text-slate-200 border border-slate-600/70 hover:bg-[#242e4f]'
                }`}
              >
                {hasMultiplePlaylists
                  ? `Contas (Lista ${(device?.activePlaylistIndex ?? 0) + 1}/2)`
                  : 'Contas'}
              </button>

              <button
                type="button"
                onClick={() => triggerAction(31)}
                onMouseEnter={() => setFocusedId(31)}
                className={`px-5 py-2 rounded-full text-xs sm:text-sm font-bold transition cursor-pointer ${
                  focusedId === 31
                    ? 'bg-sky-400 text-black ring-2 ring-white scale-105 shadow-lg'
                    : 'bg-[#1b223a]/90 text-slate-200 border border-slate-600/70 hover:bg-[#242e4f]'
                }`}
              >
                Ajustes
              </button>

              <button
                type="button"
                onClick={() => triggerAction(30)}
                onMouseEnter={() => setFocusedId(30)}
                className={`px-5 py-2 rounded-full text-xs sm:text-sm font-bold flex items-center gap-1.5 transition cursor-pointer ${
                  focusedId === 30
                    ? 'bg-emerald-400 text-black ring-2 ring-white scale-105 shadow-lg'
                    : 'bg-[#1b223a]/90 text-slate-200 border border-slate-600/70 hover:bg-[#242e4f]'
                }`}
              >
                {isSyncing && <RefreshCw className="w-3.5 h-3.5 animate-spin" />}
                <span>{isSyncing ? 'Recarregando...' : syncFeedback || 'Recarregar'}</span>
              </button>
            </div>
          </div>
        </div>
      </main>

      {/* MODAL DE CONFIRMAÇÃO DE SAÍDA */}
      {showExitConfirmModal && (
        <div
          className="fixed inset-0 z-[10005] bg-black/85 backdrop-blur-md flex items-center justify-center p-4 select-none"
          onClick={() => setShowExitConfirmModal(false)}
        >
          <div
            className="bg-[#121722] border-2 border-slate-700/80 rounded-3xl p-6 sm:p-8 w-full max-w-md shadow-2xl flex flex-col items-center relative"
            onClick={(e) => e.stopPropagation()}
          >
            <button
              type="button"
              onClick={() => setShowExitConfirmModal(false)}
              className="absolute top-4 right-4 p-2 text-slate-400 hover:text-white rounded-xl hover:bg-slate-800 transition cursor-pointer"
            >
              <X className="w-5 h-5" />
            </button>

            <div className="w-16 h-16 rounded-2xl bg-rose-500/15 border border-rose-500/40 flex items-center justify-center text-rose-400 mb-4">
              <LogOut className="w-8 h-8" />
            </div>

            <h3 className="text-xl sm:text-2xl font-black text-white text-center mb-2">Sair do Aplicativo?</h3>
            <p className="text-sm text-slate-300 text-center mb-6 max-w-xs">
              Deseja realmente sair do aplicativo Zyveron Play?
            </p>

            <div className="grid grid-cols-2 gap-3 w-full">
              <button
                type="button"
                onClick={() => setShowExitConfirmModal(false)}
                onMouseEnter={() => setExitModalBtnIdx(0)}
                className={`py-3.5 px-4 rounded-xl font-black text-sm transition cursor-pointer ${
                  exitModalBtnIdx === 0
                    ? 'bg-slate-200 text-black scale-105 ring-4 ring-slate-400'
                    : 'bg-slate-800 hover:bg-slate-700 text-slate-300 border border-slate-700'
                }`}
              >
                Continuar
              </button>

              <button
                type="button"
                onClick={() => {
                  setShowExitConfirmModal(false);
                  executeExitApp();
                }}
                onMouseEnter={() => setExitModalBtnIdx(1)}
                className={`py-3.5 px-4 rounded-xl font-black text-sm transition cursor-pointer flex items-center justify-center gap-2 ${
                  exitModalBtnIdx === 1
                    ? 'bg-rose-500 text-white scale-105 ring-4 ring-rose-300'
                    : 'bg-rose-950/40 text-rose-300 border border-rose-500/40'
                }`}
              >
                <LogOut className="w-4 h-4" />
                <span>Sim, Sair</span>
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
};
