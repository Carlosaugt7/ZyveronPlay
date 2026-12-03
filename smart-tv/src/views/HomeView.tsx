import React, { useState, useEffect, useMemo, useRef, useCallback } from 'react';
import { XtreamClient } from '../lib/xtream';
import { AdultContentHelper } from '../lib/adultContent';
import { fetchSportsAgenda, fetchWeatherInfo } from '../lib/smartFilters';
import { XtreamVod, XtreamSeries, DeviceActivation, SportMatchItem, WeatherInfo } from '../types';
import {
  Tv,
  Film,
  RefreshCw,
  Settings,
  Wifi,
  User,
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
  const [sportsMatches, setSportsMatches] = useState<SportMatchItem[]>([]);
  const [sportTickerIdx, setSportTickerIdx] = useState<number>(0);

  const network = useNetworkQuality();
  const hasMultiplePlaylists = Boolean(device?.playlists && device.playlists.length > 1);

  // Mapa de foco:
  // Grid 2x3 esquerda: 0 (TV ao Vivo), 1 (Filmes), 2 (Séries), 3 (Esportes), 4 (Novelas), 5 (Músicas)
  // Carrossel Filmes: 10..19 | Carrossel Séries: 20..29
  // Barra inferior direita: 33 (Contas), 31 (Ajustes), 30 (Recarregar)
  // Barra topo direita: 40 (Configurações), 41 (Conta), 42 (Sair)
  const [focusedId, setFocusedId] = useState<number>(0);
  const [showExitConfirmModal, setShowExitConfirmModal] = useState<boolean>(false);
  const [exitModalBtnIdx, setExitModalBtnIdx] = useState<number>(0);
  const activeCarouselRef = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    if (activeCarouselRef.current && ((focusedId >= 10 && focusedId <= 19) || (focusedId >= 20 && focusedId <= 29))) {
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

        // Atualiza contagens completas em background
        Promise.allSettled([
          client.getLiveStreams(),
          client.getVodStreams(),
          client.getSeries()
        ]).then(([liveRes, allVodRes, allSeriesRes]) => {
          if (!isMounted) return;
          if (liveRes.status === 'fulfilled' && Array.isArray(liveRes.value) && liveRes.value.length > 0) {
            setLiveCount(liveRes.value.length);
            localStorage.setItem('zyveron_live_count', String(liveRes.value.length));
          }
          if (allVodRes.status === 'fulfilled' && Array.isArray(allVodRes.value) && allVodRes.value.length > 0) {
            setVodCount(allVodRes.value.length);
            localStorage.setItem('zyveron_vod_count', String(allVodRes.value.length));
            if (featuredVods.length === 0) {
              const top = deduplicateVods(allVodRes.value, 10);
              setFeaturedVods(top);
              try { localStorage.setItem('zyveron_featured_vods', JSON.stringify(top)); } catch {}
            }
          }
          if (allSeriesRes.status === 'fulfilled' && Array.isArray(allSeriesRes.value) && allSeriesRes.value.length > 0) {
            setSeriesCount(allSeriesRes.value.length);
            localStorage.setItem('zyveron_series_count', String(allSeriesRes.value.length));
            if (featuredSeries.length === 0) {
              const top = deduplicateSeries(allSeriesRes.value, 10);
              setFeaturedSeries(top);
              try { localStorage.setItem('zyveron_featured_series', JSON.stringify(top)); } catch {}
            }
          }
        });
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
    setIsSyncing(true);
    setSyncFeedback(null);
    onSyncContent();

    try {
      const [streams, vods, seriesList, agenda] = await Promise.all([
        client.getLiveStreams().catch(() => null),
        client.getVodStreams().catch(() => null),
        client.getSeries().catch(() => null),
        fetchSportsAgenda().catch(() => [])
      ]);

      if (streams) {
        setLiveCount(streams.length);
        localStorage.setItem('zyveron_live_count', String(streams.length));
      }
      if (vods) {
        setVodCount(vods.length);
        localStorage.setItem('zyveron_vod_count', String(vods.length));
        const topVods = deduplicateVods(vods, 10);
        setFeaturedVods(topVods);
        try { localStorage.setItem('zyveron_featured_vods', JSON.stringify(topVods)); } catch {}
      }
      if (seriesList) {
        setSeriesCount(seriesList.length);
        localStorage.setItem('zyveron_series_count', String(seriesList.length));
        const topSeries = deduplicateSeries(seriesList, 10);
        setFeaturedSeries(topSeries);
        try { localStorage.setItem('zyveron_featured_series', JSON.stringify(topSeries)); } catch {}
      }
      if (agenda && agenda.length > 0) {
        setSportsMatches(agenda.slice(0, 15));
      }

      setSyncFeedback('Atualizado!');
    } catch {
      setSyncFeedback('Sincronizado!');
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
    else if (id === 31 || id === 40) onNavigate('settings');
    else if (id === 33 || id === 41) {
      if (hasMultiplePlaylists) {
        onSwitchPlaylist?.(device?.activePlaylistIndex === 0 ? 1 : 0);
      } else {
        onNavigate('settings');
      }
    } else if (id === 42) {
      setShowExitConfirmModal(true);
      setExitModalBtnIdx(1);
    } else if (id >= 10 && id <= 19) {
      const idx = id - 10;
      if (featuredVods[idx]) onNavigate('vod', { streamId: featuredVods[idx].stream_id });
    } else if (id >= 20 && id <= 29) {
      const idx = id - 20;
      if (featuredSeries[idx]) onNavigate('series', { streamId: featuredSeries[idx].series_id });
    }
  }, [onNavigate, featuredVods, featuredSeries, device, onSwitchPlaylist, hasMultiplePlaylists]);

  useSpatialNav({
    onUp: () => {
      if (showExitConfirmModal) return;
      setFocusedId((prev) => {
        if (prev === 2) return 0;
        if (prev === 3) return 1;
        if (prev === 4) return 2;
        if (prev === 5) return 3;
        if (prev === 0 || prev === 1) return 40;
        if (prev >= 10 && prev <= 19) return 40;
        if (prev >= 20 && prev <= 29) return Math.min(10 + Math.max(0, featuredVods.length - 1), prev - 10);
        if (prev === 33 || prev === 31 || prev === 30) {
          return featuredSeries.length > 0 ? 20 : 5;
        }
        return prev;
      });
    },
    onDown: () => {
      if (showExitConfirmModal) return;
      setFocusedId((prev) => {
        if (prev === 40 || prev === 41 || prev === 42) return 1;
        if (prev === 0) return 2;
        if (prev === 1) return 3;
        if (prev === 2) return 4;
        if (prev === 3) return 5;
        if (prev === 4 || prev === 5) return 33;
        if (prev >= 10 && prev <= 19) {
          return featuredSeries.length > 0 ? Math.min(20 + featuredSeries.length - 1, prev + 10) : 33;
        }
        if (prev >= 20 && prev <= 29) return 31;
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
        if (prev === 42) return 41;
        if (prev === 41) return 40;
        if (prev === 30) return 31;
        if (prev === 31) return 33;
        if (prev === 33) return 5;
        if (prev >= 10 && prev <= 19) return prev === 10 ? 1 : prev - 1;
        if (prev >= 20 && prev <= 29) return prev === 20 ? 3 : prev - 1;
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
        if (prev === 40) return 41;
        if (prev === 41) return 42;
        if (prev === 1) return featuredVods.length > 0 ? 10 : 33;
        if (prev === 3) return featuredSeries.length > 0 ? 20 : 33;
        if (prev === 5) return 33;
        if (prev === 33) return 31;
        if (prev === 31) return 30;
        if (prev >= 10 && prev < 19 && prev - 10 < featuredVods.length - 1) return prev + 1;
        if (prev >= 20 && prev < 29 && prev - 20 < featuredSeries.length - 1) return prev + 1;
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
  }, [focusedId, featuredVods, featuredSeries, triggerAction, showExitConfirmModal, exitModalBtnIdx]);

  return (
    <div
      className="w-full h-full min-h-screen text-white flex flex-col justify-between p-2.5 sm:p-4 md:p-6 select-none overflow-y-auto overflow-x-hidden custom-scrollbar"
      style={{
        background:
          'radial-gradient(circle at 15% 20%, rgba(14, 165, 233, 0.18), transparent 40%), radial-gradient(circle at 85% 25%, rgba(139, 92, 246, 0.22), transparent 45%), linear-gradient(135deg, #060b1f 0%, #0b1236 50%, #090e26 100%)'
      }}
    >
      {/* 1. CABEÇALHO UNIFICADO (Logo Esq | Saudação Centro | Relógio + Wi-Fi + Clima + Config/Conta/Sair Dir) */}
      <header className="w-full flex flex-wrap items-center justify-between gap-2 shrink-0 mb-2 md:mb-3">
        {/* Logo Oficial Zyveron Play */}
        <div className="flex items-center gap-2.5">
          <div className="w-9 h-9 sm:w-11 sm:h-11 rounded-xl bg-gradient-to-br from-cyan-400/25 to-emerald-400/20 border border-cyan-400/40 flex items-center justify-center shadow-lg shadow-cyan-950/50">
            <svg viewBox="0 0 36 36" className="w-6 h-6 sm:w-7 sm:h-7">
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
            <span className="text-base sm:text-xl font-black tracking-wider text-white leading-none">ZYVERON</span>
            <span className="text-[9px] sm:text-[10px] font-bold tracking-[0.35em] text-sky-300 mt-0.5">— PLAY —</span>
          </div>
        </div>

        {/* Saudação Central */}
        <div className="text-center hidden sm:block">
          <h1 className="text-base md:text-2xl font-black text-white tracking-tight">Olá, {greeting}!</h1>
          <p className="text-[11px] md:text-xs text-slate-300">
            Escolha uma seção abaixo para começar a assistir Zyveron Play
          </p>
        </div>

        {/* Status + Atalhos à Direita */}
        <div className="flex flex-col items-end gap-1">
          <div className="flex items-center gap-2.5 text-xs sm:text-sm font-bold text-slate-100">
            <span className="font-mono text-sm sm:text-base">{currentTime || '--:--'}</span>
            <Wifi className={`w-4 h-4 ${network.iconColor}`} />
            <span className="text-slate-200 font-semibold">
              {weather.iconEmoji} {weather.tempLabel}
            </span>
          </div>

          <div className="flex items-center gap-1.5 text-[11px]">
            <button
              type="button"
              onClick={() => triggerAction(40)}
              onMouseEnter={() => setFocusedId(40)}
              className={`px-2 py-0.5 rounded-lg flex items-center gap-1 transition cursor-pointer ${
                focusedId === 40 ? 'bg-sky-400 text-black font-bold ring-2 ring-white' : 'text-slate-300 hover:text-white hover:bg-white/10'
              }`}
            >
              <Settings className="w-3 h-3 text-emerald-400" />
              <span>Configurações</span>
            </button>
            <button
              type="button"
              onClick={() => triggerAction(41)}
              onMouseEnter={() => setFocusedId(41)}
              className={`px-2 py-0.5 rounded-lg flex items-center gap-1 transition cursor-pointer ${
                focusedId === 41 ? 'bg-sky-400 text-black font-bold ring-2 ring-white' : 'text-slate-300 hover:text-white hover:bg-white/10'
              }`}
            >
              <User className="w-3 h-3" />
              <span>{hasMultiplePlaylists ? `Lista ${(device?.activePlaylistIndex ?? 0) + 1}/2` : 'Conta'}</span>
            </button>
            <button
              type="button"
              onClick={() => triggerAction(42)}
              onMouseEnter={() => setFocusedId(42)}
              className={`px-2 py-0.5 rounded-lg flex items-center gap-1 transition cursor-pointer ${
                focusedId === 42 ? 'bg-rose-500 text-white font-bold ring-2 ring-white' : 'text-slate-300 hover:text-rose-300 hover:bg-white/10'
              }`}
            >
              <LogOut className="w-3 h-3" />
              <span>Sair</span>
            </button>
          </div>
        </div>
      </header>

      {/* 2. CORPO PRINCIPAL: ESQUERDA GRID 2x3 | DIREITA DESTAQUES + AÇÕES */}
      <main className="w-full flex-1 min-h-0 grid grid-cols-12 gap-3 md:gap-5 items-stretch">
        {/* COLUNA ESQUERDA: GRID 2x3 (TV ao Vivo, Filmes, Séries, Esportes, Novelas, Músicas) */}
        <div className="col-span-12 md:col-span-5 grid grid-cols-2 grid-rows-3 gap-2.5 sm:gap-3.5 min-h-[340px]">
          {/* 0. TV AO VIVO */}
          <button
            type="button"
            onClick={() => triggerAction(0)}
            onMouseEnter={() => setFocusedId(0)}
            className={`group rounded-2xl p-3 flex flex-col items-center justify-center text-center transition-all duration-200 cursor-pointer relative overflow-hidden ${
              focusedId === 0
                ? 'scale-[1.03] border-2 border-white ring-4 ring-sky-400/60 bg-gradient-to-b from-[#173068] to-[#0d193d] shadow-2xl shadow-sky-500/40'
                : 'border border-sky-400/50 bg-gradient-to-b from-[#121e4a]/90 to-[#0b1332]/95 hover:border-sky-300 shadow-[0_0_20px_rgba(56,189,248,0.18)]'
            }`}
          >
            <div className="absolute top-0 inset-x-6 h-[2px] bg-gradient-to-r from-transparent via-cyan-300 to-transparent opacity-90" />
            <div className="mb-1.5 text-sky-300">
              <svg viewBox="0 0 48 48" className="w-10 h-10 sm:w-11 sm:h-11 drop-shadow-[0_0_10px_rgba(56,189,248,0.6)]">
                <path d="M12 16C12 24 19 31 27 31" stroke="#E2E8F0" strokeWidth="3.5" fill="none" strokeLinecap="round" />
                <path d="M15 11C12 18 22 28 31 27L15 11Z" fill="#CBD5E1" />
                <line x1="21" y1="20" x2="31" y2="10" stroke="#38BDF8" strokeWidth="2.5" strokeLinecap="round" />
                <circle cx="32" cy="9" r="2.5" fill="#38BDF8" />
                <path d="M16 39H28L23 31H21L16 39Z" fill="#94A3B8" />
              </svg>
            </div>
            <h3 className="text-sm sm:text-base md:text-lg font-black text-white leading-tight">TV ao Vivo</h3>
            <p className="text-[11px] sm:text-xs text-slate-300 font-semibold mt-0.5">
              {liveCount > 0 ? `${liveCount} canais` : isLoading ? 'Carregando...' : 'Grade completa'}
            </p>
          </button>

          {/* 1. FILMES */}
          <button
            type="button"
            onClick={() => triggerAction(1)}
            onMouseEnter={() => setFocusedId(1)}
            className={`group rounded-2xl p-3 flex flex-col items-center justify-center text-center transition-all duration-200 cursor-pointer relative overflow-hidden ${
              focusedId === 1
                ? 'scale-[1.03] border-2 border-white ring-4 ring-violet-400/60 bg-gradient-to-b from-[#2b1f63] to-[#11153a] shadow-2xl shadow-violet-500/40'
                : 'border border-violet-400/50 bg-gradient-to-b from-[#171b48]/90 to-[#0e1233]/95 hover:border-violet-300 shadow-[0_0_20px_rgba(167,139,250,0.18)]'
            }`}
          >
            <div className="absolute top-0 inset-x-6 h-[2px] bg-gradient-to-r from-transparent via-violet-300 to-transparent opacity-90" />
            <div className="mb-1.5">
              <Film className="w-10 h-10 sm:w-11 sm:h-11 text-slate-200 drop-shadow-[0_0_10px_rgba(167,139,250,0.6)]" />
            </div>
            <h3 className="text-sm sm:text-base md:text-lg font-black text-white leading-tight">Filmes</h3>
            <p className="text-[11px] sm:text-xs text-slate-300 font-semibold mt-0.5">
              {vodCount > 0 ? `${vodCount} filmes` : 'Catálogo VOD'}
            </p>
          </button>

          {/* 2. SÉRIES */}
          <button
            type="button"
            onClick={() => triggerAction(2)}
            onMouseEnter={() => setFocusedId(2)}
            className={`group rounded-2xl p-3 flex flex-col items-center justify-center text-center transition-all duration-200 cursor-pointer relative overflow-hidden ${
              focusedId === 2
                ? 'scale-[1.03] border-2 border-white ring-4 ring-sky-400/60 bg-gradient-to-b from-[#17305c] to-[#0d1736] shadow-2xl shadow-sky-500/35'
                : 'border border-sky-400/40 bg-gradient-to-b from-[#121c44]/90 to-[#0b1230]/95 hover:border-sky-300'
            }`}
          >
            <div className="mb-1.5">
              <Tv className="w-10 h-10 sm:w-11 sm:h-11 text-sky-300 drop-shadow-[0_0_10px_rgba(56,189,248,0.5)]" />
            </div>
            <h3 className="text-sm sm:text-base md:text-lg font-black text-white leading-tight">Séries</h3>
            <p className="text-[11px] sm:text-xs text-slate-300 font-semibold mt-0.5">
              {seriesCount > 0 ? `${seriesCount} séries` : 'Temporadas'}
            </p>
          </button>

          {/* 3. ESPORTES (Agenda e Resultados rotativa + Ao Vivo) */}
          <button
            type="button"
            onClick={() => triggerAction(3)}
            onMouseEnter={() => setFocusedId(3)}
            className={`group rounded-2xl p-3 flex flex-col items-center justify-center text-center transition-all duration-200 cursor-pointer relative overflow-hidden ${
              focusedId === 3
                ? 'scale-[1.03] border-2 border-white ring-4 ring-emerald-400/60 bg-gradient-to-b from-[#10382e] to-[#0b1f24] shadow-2xl shadow-emerald-500/40'
                : 'border border-emerald-400/50 bg-gradient-to-b from-[#0e2636]/90 to-[#0a1829]/95 hover:border-emerald-300 shadow-[0_0_20px_rgba(52,211,153,0.16)]'
            }`}
          >
            {currentFeaturedMatch?.isLive && (
              <span className="absolute top-1.5 right-2 inline-flex items-center gap-1 px-1.5 py-0.5 rounded-full bg-emerald-400 text-black text-[9px] font-black">
                <Radio className="w-2.5 h-2.5 animate-pulse" /> AO VIVO
              </span>
            )}
            <div className="mb-1">
              <svg viewBox="0 0 48 48" className="w-10 h-10 sm:w-11 sm:h-11 drop-shadow-[0_0_10px_rgba(52,211,153,0.5)]">
                <circle cx="24" cy="24" r="16" fill="#F8FAFC" stroke="#334155" strokeWidth="2" />
                <polygon points="24,15 30,20 28,28 20,28 18,20" fill="#0F172A" />
                <line x1="24" y1="8" x2="24" y2="15" stroke="#0F172A" strokeWidth="2" />
                <line x1="39" y1="20" x2="30" y2="20" stroke="#0F172A" strokeWidth="2" />
                <line x1="9" y1="20" x2="18" y2="20" stroke="#0F172A" strokeWidth="2" />
                <line x1="33" y1="36" x2="28" y2="28" stroke="#0F172A" strokeWidth="2" />
                <line x1="15" y1="36" x2="20" y2="28" stroke="#0F172A" strokeWidth="2" />
              </svg>
            </div>
            <h3 className="text-sm sm:text-base md:text-lg font-black text-white leading-tight">Esportes</h3>
            {currentFeaturedMatch ? (
              <p className="text-[10.5px] sm:text-xs text-emerald-300 font-bold mt-0.5 truncate max-w-full px-1">
                {currentFeaturedMatch.isLive || currentFeaturedMatch.isFinished
                  ? `${currentFeaturedMatch.time_casa} ${currentFeaturedMatch.placar_casa}-${currentFeaturedMatch.placar_fora} ${currentFeaturedMatch.time_fora}`
                  : `${currentFeaturedMatch.time_casa} x ${currentFeaturedMatch.time_fora} • ${currentFeaturedMatch.horario}`}
              </p>
            ) : (
              <p className="text-[11px] sm:text-xs text-emerald-300 font-semibold mt-0.5">Agenda e Resultados</p>
            )}
          </button>

          {/* 4. NOVELAS */}
          <button
            type="button"
            onClick={() => triggerAction(4)}
            onMouseEnter={() => setFocusedId(4)}
            className={`group rounded-2xl p-3 flex flex-col items-center justify-center text-center transition-all duration-200 cursor-pointer relative overflow-hidden ${
              focusedId === 4
                ? 'scale-[1.03] border-2 border-white ring-4 ring-fuchsia-400/60 bg-gradient-to-b from-[#3d1757] to-[#1a103b] shadow-2xl shadow-fuchsia-500/40'
                : 'border border-fuchsia-400/55 bg-gradient-to-b from-[#20144b]/90 to-[#120e33]/95 hover:border-fuchsia-300 shadow-[0_0_20px_rgba(217,70,239,0.2)]'
            }`}
          >
            <div className="absolute bottom-0 inset-x-6 h-[2px] bg-gradient-to-r from-transparent via-fuchsia-400 to-transparent opacity-90" />
            <div className="mb-1.5">
              {/* Ícone Máscaras Teatrais de Novelas */}
              <svg viewBox="0 0 56 48" className="w-11 h-10 sm:w-12 sm:h-11 drop-shadow-[0_0_10px_rgba(232,121,249,0.55)]">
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
            <h3 className="text-sm sm:text-base md:text-lg font-black text-white leading-tight">Novelas</h3>
            <p className="text-[11px] sm:text-xs text-slate-300 font-semibold mt-0.5">Sucessos e dramas</p>
          </button>

          {/* 5. MÚSICAS (Ícone exclusivo neon substitui o card inferior direito) */}
          <button
            type="button"
            onClick={() => triggerAction(5)}
            onMouseEnter={() => setFocusedId(5)}
            className={`group rounded-2xl p-3 flex flex-col items-center justify-center text-center transition-all duration-200 cursor-pointer relative overflow-hidden ${
              focusedId === 5
                ? 'scale-[1.03] border-2 border-white ring-4 ring-rose-400/60 bg-gradient-to-b from-[#4a1632] to-[#1a1230] shadow-2xl shadow-rose-500/40'
                : 'border border-rose-400/55 bg-gradient-to-b from-[#2a1232]/90 to-[#140e29]/95 hover:border-rose-300 shadow-[0_0_20px_rgba(244,63,94,0.18)]'
            }`}
          >
            <div className="absolute bottom-0 inset-x-6 h-[2px] bg-gradient-to-r from-transparent via-amber-400 to-transparent opacity-90" />
            <div className="mb-1.5">
              {/* Ícone Exclusivo Músicas (Fone + Nota Musical Neon) */}
              <svg viewBox="0 0 52 48" className="w-11 h-10 sm:w-12 sm:h-11 drop-shadow-[0_0_12px_rgba(251,191,36,0.5)]">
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
            <h3 className="text-sm sm:text-base md:text-lg font-black text-white leading-tight">Músicas</h3>
            <p className="text-[11px] sm:text-xs text-slate-300 font-semibold mt-0.5">Canais, lives e shows</p>
          </button>
        </div>

        {/* COLUNA DIREITA: FILMES EM DESTAQUE + SÉRIES EM DESTAQUE + BOTÕES INFERIORES */}
        <div className="col-span-12 md:col-span-7 flex flex-col justify-between gap-2.5 min-h-0">
          {/* 1. FILMES EM DESTAQUE */}
          <section className="flex flex-col min-h-0">
            <div className="flex items-center justify-between mb-1.5">
              <div className="flex items-center gap-2">
                <span className="text-xs sm:text-sm font-black tracking-wider text-slate-100 uppercase flex items-center gap-1.5">
                  🎬 FILMES EM DESTAQUE
                </span>
              </div>
              <button
                type="button"
                onClick={() => triggerAction(1)}
                className="text-xs font-bold text-slate-300 hover:text-white flex items-center gap-1 cursor-pointer"
              >
                <span>Ver catálogo</span>
                <ArrowRight className="w-3.5 h-3.5" />
              </button>
            </div>

            <div className="flex items-center gap-2.5 sm:gap-3.5 overflow-x-auto no-scrollbar py-1">
              {featuredVods.length > 0 ? (
                featuredVods.slice(0, 10).map((vod, idx) => {
                  const targetId = 10 + idx;
                  const isItemFocused = focusedId === targetId;
                  return (
                    <button
                      key={`vod-${vod.stream_id}-${idx}`}
                      type="button"
                      ref={isItemFocused ? activeCarouselRef : null}
                      onClick={() => onNavigate('vod', { streamId: vod.stream_id })}
                      onMouseEnter={() => setFocusedId(targetId)}
                      className={`shrink-0 w-28 sm:w-32 md:w-36 lg:w-40 aspect-[2/3] rounded-2xl overflow-hidden relative transition-all duration-200 cursor-pointer focus:outline-none ${
                        isItemFocused
                          ? 'scale-[1.04] border-2 border-white shadow-2xl shadow-sky-500/45 ring-4 ring-sky-400 z-10'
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
                        <div className="w-full h-full bg-slate-800 flex items-center justify-center text-3xl">🎬</div>
                      )}
                      <div className="absolute inset-x-0 bottom-0 bg-gradient-to-t from-black via-black/80 to-transparent p-2 text-left">
                        <p className="text-xs font-bold text-white truncate">{vod.name}</p>
                        {vod.rating && (
                          <p className="text-[10px] text-amber-400 font-bold mt-0.5">★ {vod.rating}</p>
                        )}
                      </div>
                    </button>
                  );
                })
              ) : (
                <div className="w-full h-40 rounded-2xl border border-slate-800/80 bg-slate-900/40 flex items-center justify-center text-slate-400 text-xs">
                  {isLoading ? 'Carregando lançamentos...' : 'Acesse Filmes no menu ao lado.'}
                </div>
              )}
            </div>
          </section>

          {/* 2. SÉRIES EM DESTAQUE */}
          <section className="flex flex-col min-h-0">
            <div className="flex items-center justify-between mb-1.5">
              <div className="flex items-center gap-2">
                <span className="text-xs sm:text-sm font-black tracking-wider text-slate-100 uppercase flex items-center gap-1.5">
                  📺 SÉRIES EM DESTAQUE
                </span>
              </div>
              <button
                type="button"
                onClick={() => triggerAction(2)}
                className="text-xs font-bold text-slate-300 hover:text-white flex items-center gap-1 cursor-pointer"
              >
                <span>Ver catálogo</span>
                <ArrowRight className="w-3.5 h-3.5" />
              </button>
            </div>

            <div className="flex items-center gap-2.5 sm:gap-3.5 overflow-x-auto no-scrollbar py-1">
              {featuredSeries.length > 0 ? (
                featuredSeries.slice(0, 10).map((series, idx) => {
                  const targetId = 20 + idx;
                  const isItemFocused = focusedId === targetId;
                  return (
                    <button
                      key={`series-${series.series_id}-${idx}`}
                      type="button"
                      ref={isItemFocused ? activeCarouselRef : null}
                      onClick={() => onNavigate('series', { streamId: series.series_id })}
                      onMouseEnter={() => setFocusedId(targetId)}
                      className={`shrink-0 w-28 sm:w-32 md:w-36 lg:w-40 aspect-[2/3] rounded-2xl overflow-hidden relative transition-all duration-200 cursor-pointer focus:outline-none ${
                        isItemFocused
                          ? 'scale-[1.04] border-2 border-white shadow-2xl shadow-sky-500/45 ring-4 ring-sky-400 z-10'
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
                        <div className="w-full h-full bg-slate-800 flex items-center justify-center text-3xl">📺</div>
                      )}
                      <div className="absolute inset-x-0 bottom-0 bg-gradient-to-t from-black via-black/80 to-transparent p-2 text-left">
                        <p className="text-xs font-bold text-white truncate">{series.name}</p>
                        {series.rating && (
                          <p className="text-[10px] text-amber-400 font-bold mt-0.5">★ {series.rating}</p>
                        )}
                      </div>
                    </button>
                  );
                })
              ) : (
                <div className="w-full h-40 rounded-2xl border border-slate-800/80 bg-slate-900/40 flex items-center justify-center text-slate-400 text-xs">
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
