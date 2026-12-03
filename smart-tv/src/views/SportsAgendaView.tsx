import React, { useEffect, useMemo, useState } from 'react';
import { ArrowLeft, Calendar, Home, Loader2, Radio, RefreshCw, Tv } from 'lucide-react';
import { XtreamClient } from '../lib/xtream';
import { fetchSportsAgenda, findLiveChannelsForMatch, getCachedSportsAgenda } from '../lib/smartFilters';
import { SportMatchItem, XtreamStream } from '../types';
import { Player } from '../components/Player';
import { useSpatialNav } from '../hooks/useSpatialNav';

interface SportsAgendaViewProps {
  client: XtreamClient;
  onBackToHome: () => void;
  onFullScreenChange?: (full: boolean) => void;
}

type AgendaFilter = 'all' | 'live' | 'today' | 'tomorrow' | 'finished';

export const SportsAgendaView: React.FC<SportsAgendaViewProps> = ({
  client,
  onBackToHome,
  onFullScreenChange
}) => {
  const [matches, setMatches] = useState<SportMatchItem[]>(() => getCachedSportsAgenda());
  const [loading, setLoading] = useState(() => getCachedSportsAgenda().length === 0);
  const [refreshing, setRefreshing] = useState(false);
  const [filter, setFilter] = useState<AgendaFilter>('all');
  const [focusZone, setFocusZone] = useState<'header' | 'grid'>('grid');
  const [headerIdx, setHeaderIdx] = useState<number>(0); // 0=Voltar, 1=Atualizar, 2..6=Filtros
  const [selectedMatchIdx, setSelectedMatchIdx] = useState<number>(0);
  const [statusToast, setStatusToast] = useState<string | null>(null);

  // Player ativo quando usuário clica em jogo AO VIVO encontrado na lista
  const [playingPlaylist, setPlayingPlaylist] = useState<XtreamStream[]>([]);
  const [playingChannelIdx, setPlayingChannelIdx] = useState<number>(0);
  const [isPlayingLive, setIsPlayingLive] = useState(false);

  const showNotice = (msg: string) => {
    setStatusToast(msg);
    setTimeout(() => setStatusToast((prev) => (prev === msg ? null : prev)), 4000);
  };

  const loadAgenda = async (force = false) => {
    if (matches.length === 0) setLoading(true);
    setRefreshing(true);
    try {
      const items = await fetchSportsAgenda(force);
      if (items.length > 0) {
        setMatches(items);
      }
    } finally {
      setLoading(false);
      setRefreshing(false);
    }
  };

  useEffect(() => {
    loadAgenda(false);
  }, []);

  const filteredMatches = useMemo(() => {
    switch (filter) {
      case 'live':
        return matches.filter((m) => m.isLive);
      case 'today':
        return matches.filter((m) => m.isLive || (!m.isFinished && !m.isTomorrow));
      case 'tomorrow':
        return matches.filter((m) => m.isTomorrow);
      case 'finished':
        return matches.filter((m) => m.isFinished);
      default:
        return matches;
    }
  }, [matches, filter]);

  useEffect(() => {
    if (selectedMatchIdx >= filteredMatches.length) {
      setSelectedMatchIdx(Math.max(0, filteredMatches.length - 1));
    }
  }, [filteredMatches.length, selectedMatchIdx]);

  const handleMatchClick = async (match: SportMatchItem) => {
    if (!match.isLive) {
      if (match.isFinished) {
        showNotice(`🏁 Jogo encerrado: ${match.time_casa} ${match.placar_casa} x ${match.placar_fora} ${match.time_fora}`);
      } else {
        showNotice(`📅 Programado: ${match.time_casa} x ${match.time_fora} (${match.horario})`);
      }
      return;
    }

    showNotice(`📺 Buscando transmissão ao vivo de ${match.time_casa} x ${match.time_fora}...`);
    try {
      const [liveCats, liveStreams] = await Promise.all([
        client.getLiveCategories(),
        client.getLiveStreams()
      ]);
      const matched = findLiveChannelsForMatch(match, liveCats || [], liveStreams || []);
      if (matched.length > 0) {
        setPlayingPlaylist(matched);
        setPlayingChannelIdx(0);
        setIsPlayingLive(true);
        onFullScreenChange?.(true);
      } else {
        const hint = match.canais ? ` (${match.canais})` : '';
        showNotice(`⚠️ Transmissão ao vivo${hint} não localizada na sua lista IPTV.`);
      }
    } catch {
      showNotice('⚠️ Não foi possível consultar os canais ao vivo neste momento.');
    }
  };

  const headerButtons: { id: string; label: string; action: () => void }[] = [
    { id: 'back', label: 'Voltar', action: onBackToHome },
    { id: 'home', label: 'Home', action: onBackToHome },
    { id: 'refresh', label: 'Atualizar', action: () => loadAgenda(true) },
    { id: 'f_all', label: `Todos (${matches.length})`, action: () => setFilter('all') },
    { id: 'f_live', label: `Ao Vivo (${matches.filter((m) => m.isLive).length})`, action: () => setFilter('live') },
    { id: 'f_today', label: 'Hoje', action: () => setFilter('today') },
    { id: 'f_tomorrow', label: 'Amanhã', action: () => setFilter('tomorrow') },
    { id: 'f_finished', label: 'Encerrados', action: () => setFilter('finished') }
  ];

  useSpatialNav({
    disabled: isPlayingLive,
    onUp: () => {
      if (focusZone === 'grid') {
        if (selectedMatchIdx >= 3) {
          setSelectedMatchIdx((p) => p - 3);
        } else {
          setFocusZone('header');
        }
      }
    },
    onDown: () => {
      if (focusZone === 'header') {
        if (filteredMatches.length > 0) setFocusZone('grid');
      } else if (selectedMatchIdx + 3 < filteredMatches.length) {
        setSelectedMatchIdx((p) => p + 3);
      }
    },
    onLeft: () => {
      if (focusZone === 'header') {
        setHeaderIdx((p) => Math.max(0, p - 1));
      } else {
        setSelectedMatchIdx((p) => Math.max(0, p - 1));
      }
    },
    onRight: () => {
      if (focusZone === 'header') {
        setHeaderIdx((p) => Math.min(headerButtons.length - 1, p + 1));
      } else {
        setSelectedMatchIdx((p) => Math.min(filteredMatches.length - 1, p + 1));
      }
    },
    onSelect: () => {
      if (focusZone === 'header') {
        headerButtons[headerIdx]?.action();
      } else if (filteredMatches[selectedMatchIdx]) {
        handleMatchClick(filteredMatches[selectedMatchIdx]);
      }
    },
    onBack: onBackToHome
  }, [isPlayingLive, focusZone, headerIdx, selectedMatchIdx, filteredMatches, matches, filter]);

  if (isPlayingLive && playingPlaylist[playingChannelIdx]) {
    const activeCh = playingPlaylist[playingChannelIdx];
    const url = client.buildLiveHlsUrl(activeCh.stream_id);
    const tsFallback = client.buildLiveTsUrl(activeCh.stream_id);
    return (
      <Player
        streamUrl={url}
        fallbackUrl={tsFallback}
        title={activeCh.name}
        subtitle={`Transmissão Esportiva • Canal ${playingChannelIdx + 1}/${playingPlaylist.length}`}
        logoUrl={activeCh.stream_icon}
        isLive={true}
        isFullScreen={true}
        onChannelUp={() => setPlayingChannelIdx((p) => (p + 1) % playingPlaylist.length)}
        onChannelDown={() => setPlayingChannelIdx((p) => (p - 1 + playingPlaylist.length) % playingPlaylist.length)}
        onBack={() => {
          setIsPlayingLive(false);
          onFullScreenChange?.(false);
        }}
      />
    );
  }

  return (
    <div
      className="w-full h-full min-h-screen text-white flex flex-col p-4 sm:p-6 overflow-hidden select-none"
      style={{
        background:
          'radial-gradient(circle at 20% 10%, rgba(14, 165, 233, 0.14), transparent 45%), radial-gradient(circle at 80% 80%, rgba(56, 189, 248, 0.12), transparent 45%), linear-gradient(160deg, #040914 0%, #071226 55%, #040a18 100%)'
      }}
    >
      {/* Topo igual ao APK: "Agenda de Jogos (Hoje e Amanhã)" + Voltar + Home */}
      <header className="flex flex-wrap items-center justify-between gap-3 pb-3 shrink-0">
        <h1 className="text-xl sm:text-2xl md:text-3xl font-black tracking-tight text-sky-400">
          Agenda de Jogos (Hoje e Amanhã)
        </h1>

        <div className="flex items-center gap-2.5">
          {headerButtons.slice(0, 2).map((btn, idx) => {
            const isFocused = focusZone === 'header' && headerIdx === idx;
            const isHome = btn.id === 'home';
            return (
              <button
                key={btn.id}
                type="button"
                onClick={() => {
                  setFocusZone('header');
                  setHeaderIdx(idx);
                  btn.action();
                }}
                onMouseEnter={() => {
                  setFocusZone('header');
                  setHeaderIdx(idx);
                }}
                className={`px-4 py-2 rounded-xl text-xs sm:text-sm font-bold transition flex items-center gap-1.5 cursor-pointer ${
                  isFocused
                    ? 'bg-emerald-400 text-black ring-2 ring-white scale-105 shadow-lg'
                    : isHome
                    ? 'bg-sky-600 hover:bg-sky-500 text-white border border-sky-400'
                    : 'bg-[#1e293b] hover:bg-slate-700 text-white border border-slate-600/80'
                }`}
              >
                {btn.id === 'back' && <ArrowLeft className="w-3.5 h-3.5" />}
                {btn.id === 'home' && <Home className="w-3.5 h-3.5" />}
                <span>{btn.label}</span>
              </button>
            );
          })}
        </div>
      </header>

      {/* Filtros rápidos + Atualizar */}
      <div className="flex flex-wrap items-center gap-2 pb-3 border-b border-slate-800/80 shrink-0">
        {headerButtons.slice(2).map((btn, sliceIdx) => {
          const idx = sliceIdx + 2;
          const isFocused = focusZone === 'header' && headerIdx === idx;
          const isFilterSelected =
            (btn.id === 'f_all' && filter === 'all') ||
            (btn.id === 'f_live' && filter === 'live') ||
            (btn.id === 'f_today' && filter === 'today') ||
            (btn.id === 'f_tomorrow' && filter === 'tomorrow') ||
            (btn.id === 'f_finished' && filter === 'finished');
          return (
            <button
              key={btn.id}
              type="button"
              onClick={() => {
                setFocusZone('header');
                setHeaderIdx(idx);
                btn.action();
              }}
              onMouseEnter={() => {
                setFocusZone('header');
                setHeaderIdx(idx);
              }}
              className={`px-3 py-1.5 rounded-xl text-xs font-bold transition flex items-center gap-1.5 cursor-pointer ${
                isFocused
                  ? 'bg-emerald-400 text-black ring-2 ring-white scale-105 shadow-lg'
                  : isFilterSelected
                  ? 'bg-sky-500/25 text-sky-300 border border-sky-400/70'
                  : 'bg-[#0d182e] text-slate-300 border border-slate-700/80 hover:border-sky-400/50 hover:text-white'
              }`}
            >
              {btn.id === 'refresh' && <RefreshCw className={`w-3.5 h-3.5 ${refreshing ? 'animate-spin' : ''}`} />}
              <span>{btn.label}</span>
            </button>
          );
        })}
      </div>

      {/* Banner de Status/Aviso */}
      {statusToast && (
        <div className="mt-2.5 px-4 py-2 rounded-xl bg-sky-500/20 border border-sky-400/50 text-sky-200 text-xs sm:text-sm font-semibold flex items-center gap-2 shrink-0">
          <Tv className="w-4 h-4 text-sky-400 shrink-0" />
          <span>{statusToast}</span>
        </div>
      )}

      {/* Grid 3 colunas estilo APK Zyveron Plus */}
      <div className="flex-1 overflow-y-auto pt-3 custom-scrollbar">
        {loading ? (
          <div className="h-full flex flex-col items-center justify-center text-slate-300 gap-3">
            <Loader2 className="w-10 h-10 text-emerald-400 animate-spin" />
            <span className="text-sm font-medium">Carregando jogos ao vivo, encerrados e próximos confrontos...</span>
          </div>
        ) : filteredMatches.length === 0 ? (
          <div className="h-full flex flex-col items-center justify-center text-slate-400 gap-3">
            <Calendar className="w-10 h-10 text-slate-500" />
            <p className="text-sm font-semibold">Nenhum jogo encontrado para este filtro no momento.</p>
            <button
              type="button"
              onClick={() => {
                setFilter('all');
                loadAgenda(true);
              }}
              className="px-4 py-2 rounded-xl bg-sky-600 hover:bg-sky-500 text-white text-xs font-bold cursor-pointer"
            >
              Mostrar Todos / Atualizar Agenda
            </button>
          </div>
        ) : (
          <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-3.5 pb-6">
            {filteredMatches.map((m, idx) => {
              const isFocused = focusZone === 'grid' && selectedMatchIdx === idx;
              const statusText = m.isLive
                ? `AO VIVO • ${m.placar_casa} x ${m.placar_fora}`
                : m.isFinished
                ? `ENCERRADO • ${m.placar_casa} x ${m.placar_fora}`
                : m.horario;

              return (
                <button
                  key={m.id}
                  type="button"
                  onClick={() => {
                    setFocusZone('grid');
                    setSelectedMatchIdx(idx);
                    handleMatchClick(m);
                  }}
                  onMouseEnter={() => {
                    setFocusZone('grid');
                    setSelectedMatchIdx(idx);
                  }}
                  className={`rounded-2xl px-4 py-3.5 transition-all cursor-pointer flex flex-col justify-between gap-2.5 text-center ${
                    isFocused
                      ? 'bg-[#122447] border-2 border-white ring-2 ring-sky-400 scale-[1.02] shadow-2xl'
                      : m.isLive
                      ? 'bg-[#0a162d]/95 border border-emerald-400/55 hover:border-emerald-300 shadow-[0_0_20px_rgba(16,185,129,0.14)]'
                      : 'bg-[#091224]/95 border border-sky-400/25 hover:border-sky-400/70'
                  }`}
                >
                  {/* Linha superior: Campeonato • 📺 Canais */}
                  <div className="w-full flex items-center justify-center gap-1.5 text-[11px] sm:text-xs text-sky-300/90 font-medium truncate">
                    <span className="truncate">
                      {m.campeonato}
                      {m.canais ? ` • 📺 ${m.canais}` : ''}
                    </span>
                  </div>

                  {/* Linha central: [Escudo Casa] Time A x Time B [Escudo Fora] */}
                  <div className="w-full flex items-center justify-between gap-2 py-0.5">
                    {m.escudo_casa ? (
                      <img src={m.escudo_casa} alt={m.time_casa} className="w-8 h-8 sm:w-9 sm:h-9 object-contain shrink-0" />
                    ) : (
                      <div className="w-8 h-8 sm:w-9 sm:h-9 rounded-full bg-slate-800 flex items-center justify-center text-[10px] font-bold shrink-0">
                        {m.time_casa.slice(0, 2).toUpperCase()}
                      </div>
                    )}

                    <span className="text-xs sm:text-sm md:text-base font-black text-white truncate px-1 flex-1 text-center">
                      {m.time_casa} x {m.time_fora}
                    </span>

                    {m.escudo_fora ? (
                      <img src={m.escudo_fora} alt={m.time_fora} className="w-8 h-8 sm:w-9 sm:h-9 object-contain shrink-0" />
                    ) : (
                      <div className="w-8 h-8 sm:w-9 sm:h-9 rounded-full bg-slate-800 flex items-center justify-center text-[10px] font-bold shrink-0">
                        {m.time_fora.slice(0, 2).toUpperCase()}
                      </div>
                    )}
                  </div>

                  {/* Linha inferior em verde esmeralda igual ao APK */}
                  <div className="w-full flex items-center justify-center gap-2 text-xs sm:text-sm font-extrabold">
                    {m.isLive && <Radio className="w-3.5 h-3.5 text-emerald-400 animate-pulse shrink-0" />}
                    <span className={m.isFinished ? 'text-slate-300' : 'text-emerald-400'}>
                      {statusText}
                    </span>
                    {m.isLive && (
                      <span className="text-[10px] px-1.5 py-0.5 rounded bg-emerald-500/20 text-emerald-300 border border-emerald-400/40">
                        Assistir ›
                      </span>
                    )}
                  </div>
                </button>
              );
            })}
          </div>
        )}
      </div>
    </div>
  );
};
