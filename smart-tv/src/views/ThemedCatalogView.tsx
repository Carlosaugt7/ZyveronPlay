import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  ArrowLeft,
  Check,
  Clock,
  Drama,
  Heart,
  Loader2,
  Music,
  Play,
  Radio,
  Search,
  Tv,
  X
} from 'lucide-react';
import { XtreamClient } from '../lib/xtream';
import {
  isMusicCategoryMatch,
  isMusicMatch,
  isNovelaCategoryMatch,
  isNovelaMatch
} from '../lib/smartFilters';
import {
  getFavorites,
  getRecent,
  addRecent,
  toggleFavorite,
  getWatchedEpisodes,
  markEpisodeWatched,
  toggleEpisodeWatched
} from '../lib/storage';
import {
  XtreamCategory,
  XtreamEpisode,
  XtreamSeries,
  XtreamStream,
  XtreamVod
} from '../types';
import { Player } from '../components/Player';
import { TvSearchModal } from '../components/TvSearchModal';
import { useSpatialNav } from '../hooks/useSpatialNav';

interface ThemedCatalogViewProps {
  mode: 'novelas' | 'music';
  client: XtreamClient;
  onBackToHome: () => void;
  onFullScreenChange?: (full: boolean) => void;
  reloadKey?: number;
}

type UnifiedKind = 'series' | 'vod' | 'live';
type SourceTab = 'all' | 'series' | 'vod' | 'live';

interface UnifiedItem {
  key: string;
  kind: UnifiedKind;
  id: number;
  title: string;
  poster: string;
  categoryId: string;
  categoryName: string;
  ext: string;
  rating?: string;
}

interface CatEntry {
  id: string;
  label: string;
  count: number;
}

export const ThemedCatalogView: React.FC<ThemedCatalogViewProps> = ({
  mode,
  client,
  onBackToHome,
  onFullScreenChange,
  reloadKey = 0
}) => {
  const isNovelas = mode === 'novelas';
  const [loading, setLoading] = useState(true);
  // Espelha exatamente o APK Zyveron Plus:
  // - Novelas inicia em 'Novelas (Séries)' (VodActivity)
  // - Músicas inicia direto em Canais Ao Vivo (LiveTvActivity filter="music")
  const [sourceTab, setSourceTab] = useState<SourceTab>(() => (isNovelas ? 'series' : 'live'));
  const [allItems, setAllItems] = useState<UnifiedItem[]>([]);
  const [rawCategories, setRawCategories] = useState<{
    series: XtreamCategory[];
    vod: XtreamCategory[];
    live: XtreamCategory[];
  }>({ series: [], vod: [], live: [] });
  const [selectedCatId, setSelectedCatId] = useState<string>('__all__');
  const [searchQuery, setSearchQuery] = useState<string>('');
  const [isSearchOpen, setIsSearchOpen] = useState(false);

  // Foco para TV: 'tabs' | 'cats' | 'grid'
  const [focusZone, setFocusZone] = useState<'tabs' | 'cats' | 'grid'>('cats');
  const [tabFocusIdx, setTabFocusIdx] = useState<number>(0);
  const [catFocusIdx, setCatFocusIdx] = useState<number>(0);
  const [gridFocusIdx, setGridFocusIdx] = useState<number>(0);

  // Versão de favoritos/recentes reativa
  const [favTick, setFavTick] = useState(0);

  // Modal de episódios para Séries
  const [selectedSeries, setSelectedSeries] = useState<UnifiedItem | null>(null);
  const [seriesEpisodes, setSeriesEpisodes] = useState<XtreamEpisode[]>([]);
  const [loadingEpisodes, setLoadingEpisodes] = useState(false);
  const [selectedSeason, setSelectedSeason] = useState<number>(1);
  const [epFocusIdx, setEpFocusIdx] = useState<number>(0);
  const [watchedEpIds, setWatchedEpIds] = useState<string[]>([]);
  const activeEpBtnRef = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    if (selectedSeries && activeEpBtnRef.current) {
      try {
        activeEpBtnRef.current.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
      } catch {}
    }
  }, [epFocusIdx, selectedSeries]);

  // Player ativo
  const [playingItem, setPlayingItem] = useState<{
    kind: UnifiedKind;
    title: string;
    subtitle: string;
    url: string;
    fallbackUrl?: string;
    logo?: string;
    liveList?: XtreamStream[];
    liveIndex?: number;
    episodeIndex?: number;
  } | null>(null);

  useEffect(() => {
    setSourceTab(isNovelas ? 'series' : 'live');
    setSelectedCatId('__all__');
    setSearchQuery('');
    setCatFocusIdx(0);
    setGridFocusIdx(0);
  }, [isNovelas]);

  useEffect(() => {
    let active = true;
    const loadCatalog = async () => {
      setLoading(true);
      try {
        // Músicas no APK Zyveron Plus carrega APENAS Live TV (LiveTvActivity filter="music"), evitando categorias de filmes/séries
        const [
          liveCatsRes,
          liveStreamsRes,
          vodCatsRes,
          vodStreamsRes,
          seriesCatsRes,
          seriesRes
        ] = await Promise.all([
          client.getLiveCategories().catch(() => [] as XtreamCategory[]),
          client.getLiveStreams().catch(() => [] as XtreamStream[]),
          isNovelas ? client.getVodCategories().catch(() => [] as XtreamCategory[]) : Promise.resolve([] as XtreamCategory[]),
          isNovelas ? client.getVodStreams().catch(() => [] as XtreamVod[]) : Promise.resolve([] as XtreamVod[]),
          isNovelas ? client.getSeriesCategories().catch(() => [] as XtreamCategory[]) : Promise.resolve([] as XtreamCategory[]),
          isNovelas ? client.getSeries().catch(() => [] as XtreamSeries[]) : Promise.resolve([] as XtreamSeries[])
        ]);

        if (!active) return;

        const matcher = isNovelas ? isNovelaMatch : isMusicMatch;

        const liveCatMap = new Map(liveCatsRes.map((c) => [c.category_id, c.category_name]));
        const vodCatMap = new Map(vodCatsRes.map((c) => [c.category_id, c.category_name]));
        const seriesCatMap = new Map(seriesCatsRes.map((c) => [c.category_id, c.category_name]));

        setRawCategories({
          series: seriesCatsRes,
          vod: vodCatsRes,
          live: liveCatsRes
        });

        const list: UnifiedItem[] = [];

        if (isNovelas) {
          seriesRes.forEach((s) => {
            const cname = seriesCatMap.get(s.category_id) || '';
            if (matcher(cname, s.name)) {
              list.push({
                key: `series-${s.series_id}`,
                kind: 'series',
                id: s.series_id,
                title: s.name,
                poster: s.cover,
                categoryId: `series:${s.category_id}`,
                categoryName: cname || 'Novelas',
                ext: 'mp4',
                rating: s.rating
              });
            }
          });

          vodStreamsRes.forEach((v) => {
            const cname = vodCatMap.get(v.category_id) || '';
            if (matcher(cname, v.name)) {
              list.push({
                key: `vod-${v.stream_id}`,
                kind: 'vod',
                id: v.stream_id,
                title: v.name,
                poster: v.stream_icon,
                categoryId: `vod:${v.category_id}`,
                categoryName: cname || 'Novelas (VOD)',
                ext: v.container_extension || 'mp4',
                rating: v.rating
              });
            }
          });
        }

        liveStreamsRes.forEach((l) => {
          const cname = liveCatMap.get(l.category_id) || '';
          if (matcher(cname, l.name)) {
            list.push({
              key: `live-${l.stream_id}`,
              kind: 'live',
              id: l.stream_id,
              title: l.name,
              poster: l.stream_icon,
              categoryId: `live:${l.category_id}`,
              categoryName: cname || (isNovelas ? 'Canais de Novela' : 'Músicas e Shows'),
              ext: 'm3u8'
            });
          }
        });

        setAllItems(list);
      } finally {
        if (active) setLoading(false);
      }
    };

    loadCatalog();
    return () => {
      active = false;
    };
  }, [client, isNovelas, reloadKey]);

  const tabOptions: { id: SourceTab; label: string }[] = useMemo(() => {
    if (isNovelas) {
      return [
        { id: 'series', label: 'Novelas (Séries)' },
        { id: 'vod', label: 'Novelas (VOD)' },
        { id: 'live', label: 'Canais de Novela' }
      ];
    }
    // Em Músicas (igual LiveTvActivity filter="music"), exibe direto os Canais de Música sem abas extras
    return [];
  }, [isNovelas]);

  const tabItems = useMemo(() => {
    if (!isNovelas) return allItems.filter((it) => it.kind === 'live');
    return allItems.filter((it) => it.kind === sourceTab);
  }, [allItems, sourceTab, isNovelas]);

  const favSets = useMemo(() => {
    void favTick;
    return {
      live: new Set(getFavorites('live')),
      vod: new Set(getFavorites('vod')),
      series: new Set(getFavorites('series'))
    };
  }, [favTick]);

  const recentSets = useMemo(() => {
    void favTick;
    return {
      vod: getRecent('vod'),
      series: getRecent('series')
    };
  }, [favTick]);

  const isItemFav = (item: UnifiedItem): boolean => favSets[item.kind].has(item.id);

  const continueItems = useMemo(() => {
    const map = new Map<string, UnifiedItem>();
    allItems.forEach((it) => map.set(it.key, it));
    const out: UnifiedItem[] = [];
    recentSets.series.forEach((sid) => {
      const hit = map.get(`series-${sid}`);
      if (hit) out.push(hit);
    });
    recentSets.vod.forEach((vid) => {
      const hit = map.get(`vod-${vid}`);
      if (hit) out.push(hit);
    });
    return out;
  }, [allItems, recentSets]);

  const categories = useMemo<CatEntry[]>(() => {
    const favCount = tabItems.filter((it) => favSets[it.kind].has(it.id)).length;
    const catCountMap = new Map<string, number>();
    tabItems.forEach((it) => {
      catCountMap.set(it.categoryId, (catCountMap.get(it.categoryId) || 0) + 1);
    });

    // Mesma lógica do VodActivity / LiveTvActivity no APK Zyveron Plus:
    // só lista categorias cujo PRÓPRIO nome pertence ao módulo (sem arrastar pastas genéricas de filmes/canais!)
    let dynamicCats: CatEntry[] = [];
    if (isNovelas) {
      const activeKind = sourceTab === 'vod' || sourceTab === 'live' ? sourceTab : 'series';
      const sourceCats = rawCategories[activeKind];
      const matchedCats = sourceCats.filter((c) => isNovelaCategoryMatch(c.category_name));
      dynamicCats = matchedCats
        .map((c) => {
          const cid = `${activeKind}:${c.category_id}`;
          return { id: cid, label: c.category_name, count: catCountMap.get(cid) || 0 };
        })
        .filter((c) => c.count > 0);
    } else {
      const strictMusicCats = rawCategories.live.filter((c) => isMusicCategoryMatch(c.category_name));
      if (strictMusicCats.length > 0) {
        dynamicCats = strictMusicCats
          .map((c) => {
            const cid = `live:${c.category_id}`;
            return { id: cid, label: c.category_name, count: catCountMap.get(cid) || 0 };
          })
          .filter((c) => c.count > 0);
      } else {
        // Fallback só caso o provedor não possua nenhuma pasta nomeada Música/Shows/Rádio
        const seen = new Map<string, CatEntry>();
        tabItems.forEach((it) => {
          const cur = seen.get(it.categoryId);
          if (cur) cur.count += 1;
          else seen.set(it.categoryId, { id: it.categoryId, label: it.categoryName, count: 1 });
        });
        dynamicCats = Array.from(seen.values());
      }
    }

    const allLabel = !isNovelas
      ? 'Todas as Músicas e Shows'
      : sourceTab === 'live'
      ? 'Todos os Canais de Novela'
      : sourceTab === 'vod'
      ? 'Todas Novelas (VOD)'
      : 'Todas as Novelas';

    const baseList: CatEntry[] = [
      { id: '__all__', label: allLabel, count: tabItems.length },
      { id: '__fav__', label: '⭐ Favoritos', count: favCount }
    ];

    if (isNovelas && sourceTab !== 'live') {
      baseList.push({ id: '__continue__', label: '⏱ Continuar Assistindo', count: continueItems.length });
    }

    return [...baseList, ...dynamicCats];
  }, [tabItems, favSets, continueItems.length, isNovelas, sourceTab, rawCategories]);

  const displayedItems = useMemo(() => {
    const q = searchQuery.trim().toLowerCase();
    // Pesquisa global em todas as categorias desta pasta
    if (q) {
      return allItems.filter((it) => it.title.toLowerCase().includes(q) || it.categoryName.toLowerCase().includes(q)).slice(0, 240);
    }
    if (selectedCatId === '__fav__') {
      return tabItems.filter((it) => favSets[it.kind].has(it.id)).slice(0, 240);
    }
    if (selectedCatId === '__continue__') {
      return continueItems.slice(0, 120);
    }
    if (selectedCatId === '__all__') {
      return tabItems.slice(0, 240);
    }
    return tabItems.filter((it) => it.categoryId === selectedCatId).slice(0, 240);
  }, [searchQuery, allItems, tabItems, selectedCatId, favSets, continueItems]);

  const handleToggleFav = (item: UnifiedItem) => {
    toggleFavorite(item.id, item.kind);
    setFavTick((t) => t + 1);
  };

  const openSeriesDetails = async (item: UnifiedItem) => {
    setSelectedSeries(item);
    setWatchedEpIds(getWatchedEpisodes(item.id));
    setSeriesEpisodes([]);
    setLoadingEpisodes(true);
    setEpFocusIdx(0);
    try {
      const info = await client.getSeriesInfo(item.id);
      const allEps: XtreamEpisode[] = [];
      if (info?.episodes && typeof info.episodes === 'object') {
        const sortedKeys = Object.keys(info.episodes).sort((a, b) => Number(a) - Number(b));
        sortedKeys.forEach((seasonKey) => {
          const eps = info.episodes[seasonKey];
          if (Array.isArray(eps)) {
            eps.forEach((ep) => allEps.push({ ...ep, _seasonNum: Number(seasonKey) || 1 } as any));
          }
        });
      }
      setSeriesEpisodes(allEps);
      const firstSeason = (allEps[0] as any)?._seasonNum || 1;
      setSelectedSeason(firstSeason);
    } catch {
      setSeriesEpisodes([]);
    } finally {
      setLoadingEpisodes(false);
    }
  };

  const playSeriesEpisode = (seriesItem: UnifiedItem, epIdx: number) => {
    const ep = seriesEpisodes[epIdx];
    if (!ep) return;
    addRecent(seriesItem.id, 'series');
    setWatchedEpIds(markEpisodeWatched(seriesItem.id, ep.id));
    setFavTick((t) => t + 1);
    const sNum = (ep as any)._seasonNum || selectedSeason;
    setPlayingItem({
      kind: 'series',
      title: `${seriesItem.title} • T${sNum} Ep ${ep.episode_num}`,
      subtitle: ep.title || `Episódio ${ep.episode_num}`,
      url: client.buildEpisodeUrl(ep.id, ep.container_extension || 'mp4'),
      logo: seriesItem.poster,
      episodeIndex: epIdx
    });
    onFullScreenChange?.(true);
  };

  const handleOpenItem = (item: UnifiedItem) => {
    if (item.kind === 'series') {
      openSeriesDetails(item);
      return;
    }
    if (item.kind === 'vod') {
      addRecent(item.id, 'vod');
      setFavTick((t) => t + 1);
      setPlayingItem({
        kind: 'vod',
        title: item.title,
        subtitle: item.categoryName,
        url: client.buildVodUrl(item.id, item.ext || 'mp4'),
        logo: item.poster
      });
      onFullScreenChange?.(true);
      return;
    }
    const liveSiblings: XtreamStream[] = displayedItems
      .filter((x) => x.kind === 'live')
      .map((x) => ({
        stream_id: x.id,
        name: x.title,
        stream_type: 'live',
        stream_icon: x.poster,
        category_id: x.categoryId.replace('live:', '')
      }));
    const idx = Math.max(0, liveSiblings.findIndex((c) => c.stream_id === item.id));
    setPlayingItem({
      kind: 'live',
      title: item.title,
      subtitle: item.categoryName,
      url: client.buildLiveHlsUrl(item.id),
      fallbackUrl: client.buildLiveTsUrl(item.id),
      logo: item.poster,
      liveList: liveSiblings,
      liveIndex: idx
    });
    onFullScreenChange?.(true);
  };

  const seasonsAvailable = useMemo(() => {
    const nums = Array.from(new Set(seriesEpisodes.map((ep: any) => Number(ep._seasonNum) || 1)));
    return nums.sort((a, b) => a - b);
  }, [seriesEpisodes]);

  const seasonEpisodes = useMemo(() => {
    return seriesEpisodes.filter((ep: any) => (Number(ep._seasonNum) || 1) === selectedSeason);
  }, [seriesEpisodes, selectedSeason]);

  const topHeaderActionsCount = tabOptions.length + 2; // Voltar + tabs + Pesquisar

  useSpatialNav({
    disabled: Boolean(playingItem) || isSearchOpen,
    priority: 15,
    onUp: () => {
      if (selectedSeries) {
        setEpFocusIdx((p) => Math.max(0, p - 1));
        return;
      }
      if (focusZone === 'cats') {
        if (catFocusIdx > 0) setCatFocusIdx((p) => p - 1);
        else setFocusZone('tabs');
      } else if (focusZone === 'grid') {
        if (gridFocusIdx >= 4) setGridFocusIdx((p) => p - 4);
        else setFocusZone('tabs');
      }
    },
    onDown: () => {
      if (selectedSeries) {
        setEpFocusIdx((p) => Math.min(Math.max(0, seasonEpisodes.length - 1), p + 1));
        return;
      }
      if (focusZone === 'tabs') {
        setFocusZone('cats');
      } else if (focusZone === 'cats') {
        if (catFocusIdx + 1 < categories.length) setCatFocusIdx((p) => p + 1);
      } else if (focusZone === 'grid') {
        if (gridFocusIdx + 4 < displayedItems.length) setGridFocusIdx((p) => p + 4);
      }
    },
    onLeft: () => {
      if (selectedSeries) {
        if (seasonsAvailable.length > 1) {
          const curIdx = seasonsAvailable.indexOf(selectedSeason);
          if (curIdx > 0) {
            setSelectedSeason(seasonsAvailable[curIdx - 1]);
            setEpFocusIdx(0);
          }
        }
        return;
      }
      if (focusZone === 'tabs') {
        setTabFocusIdx((p) => Math.max(0, p - 1));
      } else if (focusZone === 'grid') {
        if (gridFocusIdx % 4 === 0) setFocusZone('cats');
        else setGridFocusIdx((p) => Math.max(0, p - 1));
      }
    },
    onRight: () => {
      if (selectedSeries) {
        if (seasonsAvailable.length > 1) {
          const curIdx = seasonsAvailable.indexOf(selectedSeason);
          if (curIdx >= 0 && curIdx < seasonsAvailable.length - 1) {
            setSelectedSeason(seasonsAvailable[curIdx + 1]);
            setEpFocusIdx(0);
          }
        }
        return;
      }
      if (focusZone === 'tabs') {
        setTabFocusIdx((p) => Math.min(topHeaderActionsCount - 1, p + 1));
      } else if (focusZone === 'cats') {
        if (displayedItems.length > 0) {
          setGridFocusIdx(0);
          setFocusZone('grid');
        }
      } else if (focusZone === 'grid') {
        if (gridFocusIdx + 1 < displayedItems.length) setGridFocusIdx((p) => p + 1);
      }
    },
    onSelect: () => {
      if (selectedSeries) {
        const ep = seasonEpisodes[epFocusIdx];
        if (ep) {
          const globalIdx = seriesEpisodes.indexOf(ep);
          playSeriesEpisode(selectedSeries, globalIdx);
        }
        return;
      }
      if (focusZone === 'tabs') {
        if (tabFocusIdx === 0) {
          onBackToHome();
        } else if (tabFocusIdx === topHeaderActionsCount - 1) {
          setIsSearchOpen(true);
        } else {
          const opt = tabOptions[tabFocusIdx - 1];
          if (opt) {
            setSourceTab(opt.id);
            setSelectedCatId('__all__');
            setCatFocusIdx(0);
          }
        }
      } else if (focusZone === 'cats') {
        const cat = categories[catFocusIdx];
        if (cat) {
          setSelectedCatId(cat.id);
          setSearchQuery('');
          setGridFocusIdx(0);
          setFocusZone('grid');
        }
      } else if (focusZone === 'grid') {
        const item = displayedItems[gridFocusIdx];
        if (item) handleOpenItem(item);
      }
    },
    onLongSelect: () => {
      if (selectedSeries) {
        const ep = seasonEpisodes[epFocusIdx];
        if (ep) setWatchedEpIds(toggleEpisodeWatched(selectedSeries.id, ep.id));
        return;
      }
      if (focusZone === 'grid' && displayedItems[gridFocusIdx]) {
        handleToggleFav(displayedItems[gridFocusIdx]);
      }
    },
    onBack: () => {
      if (selectedSeries) {
        setSelectedSeries(null);
        return;
      }
      onBackToHome();
    }
  }, [
    playingItem,
    isSearchOpen,
    selectedSeries,
    epFocusIdx,
    seasonEpisodes,
    seasonsAvailable,
    selectedSeason,
    seriesEpisodes,
    focusZone,
    tabFocusIdx,
    catFocusIdx,
    gridFocusIdx,
    categories,
    displayedItems,
    tabOptions
  ]);

  if (playingItem) {
    if (playingItem.kind === 'live' && playingItem.liveList && playingItem.liveList.length > 0) {
      const list = playingItem.liveList;
      const curIdx = playingItem.liveIndex ?? 0;
      const ch = list[curIdx] || list[0];
      return (
        <Player
          streamUrl={client.buildLiveHlsUrl(ch.stream_id)}
          fallbackUrl={client.buildLiveTsUrl(ch.stream_id)}
          title={ch.name}
          subtitle={isNovelas ? 'Novelas 24h' : 'Músicas & Shows'}
          logoUrl={ch.stream_icon}
          isLive={true}
          isFullScreen={true}
          onChannelUp={() => {
            const next = (curIdx + 1) % list.length;
            setPlayingItem({ ...playingItem, liveIndex: next, title: list[next].name });
          }}
          onChannelDown={() => {
            const prev = (curIdx - 1 + list.length) % list.length;
            setPlayingItem({ ...playingItem, liveIndex: prev, title: list[prev].name });
          }}
          onBack={() => {
            setPlayingItem(null);
            onFullScreenChange?.(false);
          }}
        />
      );
    }

    const epIdx = playingItem.episodeIndex ?? -1;
    const hasNextEp = playingItem.kind === 'series' && epIdx >= 0 && epIdx + 1 < seriesEpisodes.length;
    const hasPrevEp = playingItem.kind === 'series' && epIdx > 0;
    const curSeries = selectedSeries;

    return (
      <Player
        streamUrl={playingItem.url}
        fallbackUrl={playingItem.fallbackUrl}
        title={playingItem.title}
        subtitle={playingItem.subtitle}
        logoUrl={playingItem.logo}
        isLive={false}
        isFullScreen={true}
        hasNextEpisode={hasNextEp}
        hasPreviousEpisode={hasPrevEp}
        onNextEpisode={
          hasNextEp && curSeries
            ? () => playSeriesEpisode(curSeries, epIdx + 1)
            : undefined
        }
        onPreviousEpisode={
          hasPrevEp && curSeries
            ? () => playSeriesEpisode(curSeries, epIdx - 1)
            : undefined
        }
        onBack={() => {
          setPlayingItem(null);
          onFullScreenChange?.(false);
        }}
      />
    );
  }

  return (
    <div className="w-full h-full min-h-screen bg-gradient-to-br from-[#070b1a] via-[#10132e] to-[#081024] text-white flex flex-col p-3 sm:p-5 overflow-hidden select-none">
      {/* Header + Abas */}
      <header className="flex flex-wrap items-center justify-between gap-2 pb-3 border-b border-slate-800/80 shrink-0">
        <div className="flex items-center gap-3">
          <div
            className={`w-10 h-10 rounded-xl flex items-center justify-center border ${
              isNovelas
                ? 'bg-fuchsia-500/15 border-fuchsia-400/50 text-fuchsia-300'
                : 'bg-cyan-500/15 border-cyan-400/50 text-cyan-300'
            }`}
          >
            {isNovelas ? <Drama className="w-5 h-5" /> : <Music className="w-5 h-5" />}
          </div>
          <div>
            <h1 className="text-xl sm:text-2xl md:text-3xl font-black tracking-wide">
              {isNovelas ? 'Novelas' : 'Música, Shows & Lives'}
            </h1>
            <p className="text-xs sm:text-sm text-slate-300">
              {isNovelas
                ? 'Apenas Novelas organizadas por categoria • Segure OK para favoritar'
                : 'Apenas canais de música, shows e lives • Segure OK para favoritar'}
            </p>
          </div>
        </div>

        <div className="flex flex-wrap items-center gap-1.5 sm:gap-2">
          <button
            type="button"
            onClick={onBackToHome}
            onMouseEnter={() => {
              setFocusZone('tabs');
              setTabFocusIdx(0);
            }}
            className={`px-3.5 py-2 rounded-xl text-sm sm:text-base font-bold flex items-center gap-1.5 cursor-pointer transition ${
              focusZone === 'tabs' && tabFocusIdx === 0
                ? 'bg-sky-400 text-black ring-2 ring-white scale-105'
                : 'bg-slate-800 text-slate-200 border border-slate-700 hover:bg-slate-700'
            }`}
          >
            <ArrowLeft className="w-4 h-4" />
            <span>Voltar</span>
          </button>

          {tabOptions.map((opt, idx) => {
            const focused = focusZone === 'tabs' && tabFocusIdx === idx + 1;
            const active = sourceTab === opt.id;
            return (
              <button
                key={opt.id}
                type="button"
                onClick={() => {
                  setSourceTab(opt.id);
                  setSelectedCatId('__all__');
                  setCatFocusIdx(0);
                }}
                onMouseEnter={() => {
                  setFocusZone('tabs');
                  setTabFocusIdx(idx + 1);
                }}
                className={`px-3.5 py-2 rounded-xl text-sm sm:text-base font-bold cursor-pointer transition ${
                  focused
                    ? 'bg-emerald-400 text-black ring-2 ring-white scale-105'
                    : active
                    ? isNovelas
                      ? 'bg-fuchsia-500/30 text-fuchsia-200 border border-fuchsia-400/60'
                      : 'bg-cyan-500/30 text-cyan-200 border border-cyan-400/60'
                    : 'bg-slate-800/80 text-slate-300 border border-slate-700 hover:bg-slate-700'
                }`}
              >
                {opt.label}
              </button>
            );
          })}

          <button
            type="button"
            onClick={() => setIsSearchOpen(true)}
            onMouseEnter={() => {
              setFocusZone('tabs');
              setTabFocusIdx(topHeaderActionsCount - 1);
            }}
            className={`px-3.5 py-2 rounded-xl text-sm sm:text-base font-bold flex items-center gap-1.5 cursor-pointer transition ${
              focusZone === 'tabs' && tabFocusIdx === topHeaderActionsCount - 1
                ? 'bg-amber-400 text-black ring-2 ring-white scale-105'
                : searchQuery
                ? 'bg-amber-500/30 text-amber-200 border border-amber-400'
                : 'bg-slate-800 text-slate-200 border border-slate-700 hover:bg-slate-700'
            }`}
          >
            <Search className="w-4 h-4" />
            <span>{searchQuery ? `Busca: "${searchQuery}"` : 'Pesquisar'}</span>
          </button>

          {searchQuery && (
            <button
              type="button"
              onClick={() => setSearchQuery('')}
              className="px-2 py-1.5 rounded-xl bg-rose-600/80 hover:bg-rose-500 text-white text-xs font-bold cursor-pointer"
              title="Limpar pesquisa"
            >
              <X className="w-3.5 h-3.5" />
            </button>
          )}
        </div>
      </header>

      {/* Corpo: Categorias à esquerda + Grid à direita */}
      <div className="flex-1 min-h-0 flex flex-col md:flex-row gap-3.5 pt-3 overflow-hidden">
        {/* Lista de Categorias com fonte ampliada para leitura a 2-3m */}
        <aside className="w-full md:w-72 lg:w-80 xl:w-96 h-40 md:h-full overflow-y-auto bg-[#0c1124]/90 border border-slate-800 rounded-2xl p-2.5 space-y-1.5 shrink-0 custom-scrollbar">
          {categories.map((cat, idx) => {
            const focused = focusZone === 'cats' && catFocusIdx === idx;
            const selected = selectedCatId === cat.id && !searchQuery;
            return (
              <button
                key={cat.id}
                type="button"
                onClick={() => {
                  setFocusZone('cats');
                  setCatFocusIdx(idx);
                  setSelectedCatId(cat.id);
                  setSearchQuery('');
                  setGridFocusIdx(0);
                }}
                onMouseEnter={() => {
                  setFocusZone('cats');
                  setCatFocusIdx(idx);
                }}
                className={`w-full px-3.5 py-2.5 md:px-4 md:py-3 rounded-xl text-left text-sm sm:text-base md:text-lg lg:text-[19px] font-black flex items-center justify-between gap-2 transition cursor-pointer ${
                  focused
                    ? 'bg-sky-500 text-black ring-2 ring-white'
                    : selected
                    ? 'bg-sky-500/25 text-sky-200 border border-sky-400/50'
                    : 'text-slate-200 hover:bg-slate-800/80'
                }`}
              >
                <span className="truncate">{cat.label}</span>
                <span className={`text-xs sm:text-sm font-mono px-2 py-0.5 rounded-lg shrink-0 ${focused ? 'bg-black/20 text-black' : 'bg-slate-800 text-slate-300'}`}>
                  {cat.count}
                </span>
              </button>
            );
          })}
        </aside>

        {/* Grid de Cards */}
        <section className="flex-1 min-h-0 overflow-y-auto custom-scrollbar pr-1">
          {loading ? (
            <div className="h-full flex flex-col items-center justify-center text-slate-300 gap-3">
              <Loader2 className="w-10 h-10 text-sky-400 animate-spin" />
              <span className="text-sm font-semibold">
                {isNovelas ? 'Organizando Novelas...' : 'Organizando Canais de Música, Lives e Shows...'}
              </span>
            </div>
          ) : displayedItems.length === 0 ? (
            <div className="h-full flex flex-col items-center justify-center text-slate-400 gap-2 text-center p-6">
              {isNovelas ? <Drama className="w-10 h-10 text-fuchsia-400/60" /> : <Music className="w-10 h-10 text-cyan-400/60" />}
              <p className="text-sm font-semibold">Nenhum título encontrado nesta seleção.</p>
              {selectedCatId === '__fav__' && (
                <p className="text-xs text-slate-500">Clique no coração ★ ou segure OK sobre um item para adicioná-lo aos Favoritos.</p>
              )}
            </div>
          ) : (
            <div
              className={
                isNovelas && sourceTab !== 'live'
                  ? 'grid grid-cols-2 sm:grid-cols-3 md:grid-cols-4 lg:grid-cols-5 gap-3.5 pb-4'
                  : 'grid grid-cols-2 sm:grid-cols-3 lg:grid-cols-4 gap-3.5 pb-4'
              }
            >
              {displayedItems.map((item, idx) => {
                const focused = focusZone === 'grid' && gridFocusIdx === idx;
                const fav = isItemFav(item);
                const isPoster = item.kind !== 'live';
                return (
                  <div
                    key={item.key}
                    onMouseEnter={() => {
                      setFocusZone('grid');
                      setGridFocusIdx(idx);
                    }}
                    className={`rounded-2xl overflow-hidden flex flex-col transition-all relative group ${
                      focused
                        ? 'bg-[#172546] border-2 border-white ring-2 ring-sky-400 scale-[1.02] shadow-2xl'
                        : 'bg-[#10172b]/95 border border-slate-800 hover:border-slate-600'
                    }`}
                  >
                    <button
                      type="button"
                      onClick={() => handleOpenItem(item)}
                      className="text-left flex-1 flex flex-col cursor-pointer"
                    >
                      <div
                        className={`w-full relative overflow-hidden ${
                          isPoster ? 'aspect-[2/3] bg-slate-950' : 'aspect-[16/10] bg-slate-950/90 flex items-center justify-center p-3'
                        }`}
                      >
                        {item.poster ? (
                          <img
                            src={item.poster}
                            alt={item.title}
                            className={
                              isPoster
                                ? 'w-full h-full object-contain bg-slate-950'
                                : 'max-w-full max-h-full object-contain'
                            }
                            loading="lazy"
                            onError={(e) => {
                              (e.target as HTMLElement).style.display = 'none';
                            }}
                          />
                        ) : (
                          <div className="w-full h-full flex items-center justify-center text-slate-600">
                            {item.kind === 'live' ? <Radio className="w-10 h-10" /> : <Tv className="w-10 h-10" />}
                          </div>
                        )}
                        <span className="absolute top-2 left-2 px-2 py-0.5 rounded-md bg-black/80 text-[11px] font-bold text-sky-300 border border-white/10">
                          {item.kind === 'live' ? 'AO VIVO' : item.kind === 'series' ? 'SÉRIE' : 'VOD'}
                        </span>
                      </div>
                      <div className="p-3 flex-1 flex flex-col justify-between">
                        <p className="text-sm sm:text-base font-bold text-white line-clamp-2 leading-snug">
                          {fav ? `★ ${item.title}` : item.title}
                        </p>
                        <span className="text-xs text-slate-400 truncate mt-1">{item.categoryName}</span>
                      </div>
                    </button>

                    <button
                      type="button"
                      onClick={(e) => {
                        e.stopPropagation();
                        handleToggleFav(item);
                      }}
                      title={fav ? 'Remover dos Favoritos' : 'Adicionar aos Favoritos'}
                      className={`absolute top-2 right-2 p-1.5 rounded-lg transition cursor-pointer ${
                        fav
                          ? 'bg-amber-400 text-black shadow-lg'
                          : 'bg-black/65 text-slate-200 hover:bg-amber-400 hover:text-black'
                      }`}
                    >
                      <Heart className={`w-3.5 h-3.5 ${fav ? 'fill-current' : ''}`} />
                    </button>
                  </div>
                );
              })}
            </div>
          )}
        </section>
      </div>

      {/* Modal de Episódios (para Novelas) */}
      {selectedSeries && (
        <div
          className="fixed inset-0 z-50 bg-black/85 backdrop-blur-md flex items-center justify-center p-4"
          onClick={() => setSelectedSeries(null)}
        >
          <div
            className="bg-[#0e1529] border border-slate-700 rounded-3xl w-full max-w-2xl max-h-[85vh] flex flex-col overflow-hidden shadow-2xl"
            onClick={(e) => e.stopPropagation()}
          >
            <div className="p-4 border-b border-slate-800 flex items-center justify-between gap-3">
              <div className="flex items-center gap-3 min-w-0">
                {selectedSeries.poster && (
                  <img src={selectedSeries.poster} alt={selectedSeries.title} className="w-12 h-16 rounded-xl object-cover shrink-0" />
                )}
                <div className="min-w-0">
                  <h2 className="text-base sm:text-lg font-black text-white truncate">{selectedSeries.title}</h2>
                  <p className="text-xs text-slate-400 truncate">{selectedSeries.categoryName}</p>
                </div>
              </div>
              <button
                type="button"
                onClick={() => setSelectedSeries(null)}
                className="p-2 rounded-xl bg-slate-800 hover:bg-rose-600 text-white cursor-pointer"
              >
                <X className="w-4 h-4" />
              </button>
            </div>

            {seasonsAvailable.length > 1 && (
              <div className="px-4 py-2 border-b border-slate-800 flex items-center gap-2 overflow-x-auto no-scrollbar">
                {seasonsAvailable.map((s) => (
                  <button
                    key={s}
                    type="button"
                    onClick={() => {
                      setSelectedSeason(s);
                      setEpFocusIdx(0);
                    }}
                    className={`px-3 py-1 rounded-lg text-xs font-bold shrink-0 cursor-pointer ${
                      selectedSeason === s ? 'bg-sky-500 text-black' : 'bg-slate-800 text-slate-300'
                    }`}
                  >
                    Temporada {s}
                  </button>
                ))}
              </div>
            )}

            <div className="flex-1 overflow-y-auto p-4 space-y-2 custom-scrollbar">
              {loadingEpisodes ? (
                <div className="py-10 flex items-center justify-center gap-2 text-slate-300">
                  <Loader2 className="w-5 h-5 animate-spin text-sky-400" />
                  <span className="text-sm">Carregando episódios...</span>
                </div>
              ) : seasonEpisodes.length === 0 ? (
                <p className="text-sm text-slate-400 text-center py-8">Nenhum episódio disponível.</p>
              ) : (
                seasonEpisodes.map((ep, idx) => {
                  const globalIdx = seriesEpisodes.indexOf(ep);
                  const isFocused = epFocusIdx === idx;
                  const isWatched = watchedEpIds.includes(String(ep.id));
                  return (
                    <button
                      key={`${ep.id}-${idx}`}
                      type="button"
                      ref={isFocused ? activeEpBtnRef : null}
                      onClick={() => playSeriesEpisode(selectedSeries, globalIdx)}
                      onMouseEnter={() => setEpFocusIdx(idx)}
                      className={`w-full px-4 py-3 rounded-xl flex items-center justify-between gap-3 text-left transition cursor-pointer ${
                        isFocused
                          ? 'bg-sky-400 text-black font-black ring-2 ring-white'
                          : isWatched
                          ? 'bg-[#122624]/85 hover:bg-[#17312e] border border-emerald-500/40 text-white'
                          : 'bg-slate-800/75 hover:bg-slate-800 text-white'
                      }`}
                    >
                      <div className="flex items-center gap-2.5 min-w-0 flex-1">
                        {isWatched && (
                          <span className={`w-6 h-6 rounded-full flex items-center justify-center shrink-0 ${
                            isFocused ? 'bg-black text-emerald-300' : 'bg-emerald-500 text-black'
                          }`}>
                            <Check className="w-3.5 h-3.5" />
                          </span>
                        )}
                        <span className="text-sm sm:text-base font-bold truncate">
                          Ep {ep.episode_num} • {ep.title || `Episódio ${ep.episode_num}`}
                        </span>
                      </div>
                      <div className="flex items-center gap-2 shrink-0">
                        <span
                          role="button"
                          onClick={(e) => {
                            e.stopPropagation();
                            setWatchedEpIds(toggleEpisodeWatched(selectedSeries.id, ep.id));
                          }}
                          className={`px-2.5 py-1 rounded-lg text-xs font-bold cursor-pointer ${
                            isFocused
                              ? 'bg-black/20 text-black'
                              : isWatched
                              ? 'bg-emerald-500/25 text-emerald-300 border border-emerald-400/40'
                              : 'bg-slate-700/80 text-slate-300 hover:bg-slate-700'
                          }`}
                        >
                          {isWatched ? '✓ Visto' : 'Marcar Visto'}
                        </span>
                        <Play className="w-4 h-4 shrink-0" />
                      </div>
                    </button>
                  );
                })
              )}
            </div>
          </div>
        </div>
      )}

      {/* Modal de Pesquisa com teclado virtual para TV */}
      <TvSearchModal
        isOpen={isSearchOpen}
        title={isNovelas ? 'Pesquisar Novelas' : 'Pesquisar Músicas, Lives & Shows'}
        initialQuery={searchQuery}
        totalResultsCount={displayedItems.length}
        onSearch={(q) => {
          setSearchQuery(q);
          setIsSearchOpen(false);
          setGridFocusIdx(0);
          setFocusZone('grid');
        }}
        onClose={() => setIsSearchOpen(false)}
      />
    </div>
  );
};
