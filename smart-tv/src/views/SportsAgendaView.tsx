import React, { useEffect, useMemo, useState } from 'react';
import { ArrowLeft, Calendar, Loader2, Radio, RefreshCw, Trophy, Tv } from 'lucide-react';
import { XtreamClient } from '../lib/xtream';
import { fetchSportsAgenda, findLiveChannelsForMatch } from '../lib/smartFilters';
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
  const [matches, setMatches] = useState<SportMatchItem[]>([]);
  const [loading, setLoading] = useState(true);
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

  const loadAgenda = async () => {
    setLoading(true);
    const items = await fetchSportsAgenda();
    setMatches(items);
    setLoading(false);
  };

  useEffect(() => {
    loadAgenda();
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
    { id: 'refresh', label: 'Atualizar', action: loadAgenda },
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
    <div className="w-full h-full min-h-screen bg-gradient-to-br from-[#070b1a] via-[#0d1633] to-[#081024] text-white flex flex-col p-3 sm:p-5 overflow-hidden select-none">
      {/* Header */}
      <header className="flex flex-wrap items-center justify-between gap-2 pb-3 border-b border-slate-800/80 shrink-0">
        <div className="flex items-center gap-3">
          <div className="w-10 h-10 rounded-xl bg-emerald-500/15 border border-emerald-400/40 flex items-center justify-center text-emerald-400">
            <Trophy className="w-5 h-5" />
          </div>
          <div>
            <h1 className="text-lg sm:text-xl font-black tracking-wide">Agenda e Resultados</h1>
            <p className="text-[11px] sm:text-xs text-slate-300">
              Clique em um jogo <span className="text-emerald-400 font-bold">AO VIVO</span> para abrir a transmissão; jogos encerrados e de amanhã exibem placar e horário.
            </p>
          </div>
        </div>

        <div className="flex flex-wrap items-center gap-1.5 sm:gap-2">
          {headerButtons.map((btn, idx) => {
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
                    ? 'bg-sky-500/25 text-sky-300 border border-sky-400/60'
                    : 'bg-slate-800/90 text-slate-200 border border-slate-700 hover:bg-slate-700'
                }`}
              >
                {btn.id === 'back' && <ArrowLeft className="w-3.5 h-3.5" />}
                {btn.id === 'refresh' && <RefreshCw className={`w-3.5 h-3.5 ${loading ? 'animate-spin' : ''}`} />}
                <span>{btn.label}</span>
              </button>
            );
          })}
        </div>
      </header>

      {/* Banner de Status/Aviso */}
      {statusToast && (
        <div className="mt-2.5 px-4 py-2 rounded-xl bg-sky-500/20 border border-sky-400/50 text-sky-200 text-xs sm:text-sm font-semibold flex items-center gap-2 shrink-0">
          <Tv className="w-4 h-4 text-sky-400 shrink-0" />
          <span>{statusToast}</span>
        </div>
      )}

      {/* Grid de Partidas */}
      <div className="flex-1 overflow-y-auto pt-3 custom-scrollbar">
        {loading ? (
          <div className="h-full flex flex-col items-center justify-center text-slate-300 gap-3">
            <Loader2 className="w-10 h-10 text-emerald-400 animate-spin" />
            <span className="text-sm font-medium">Carregando jogos ao vivo, encerrados e de amanhã...</span>
          </div>
        ) : filteredMatches.length === 0 ? (
          <div className="h-full flex flex-col items-center justify-center text-slate-400 gap-2">
            <Calendar className="w-10 h-10 text-slate-500" />
            <p className="text-sm font-semibold">Nenhum jogo encontrado para este filtro no momento.</p>
          </div>
        ) : (
          <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-3 pb-4">
            {filteredMatches.map((m, idx) => {
              const isFocused = focusZone === 'grid' && selectedMatchIdx === idx;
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
                  className={`rounded-2xl p-3.5 text-left transition-all cursor-pointer flex flex-col justify-between gap-2.5 ${
                    isFocused
                      ? 'bg-gradient-to-br from-[#16294b] to-[#0f1d38] border-2 border-white ring-2 ring-emerald-400 scale-[1.02] shadow-2xl'
                      : m.isLive
                      ? 'bg-[#101c34]/95 border border-emerald-500/40 hover:border-emerald-400'
                      : 'bg-[#11172a]/90 border border-slate-700/70 hover:border-slate-500'
                  }`}
                >
                  <div className="flex items-center justify-between gap-2">
                    <span className="text-[11px] font-bold text-sky-300 truncate">{m.campeonato}</span>
                    {m.isLive ? (
                      <span className="inline-flex items-center gap-1 px-2 py-0.5 rounded-full bg-emerald-500 text-black text-[10px] font-black shrink-0">
                        <Radio className="w-3 h-3 animate-pulse" /> AO VIVO
                      </span>
                    ) : m.isFinished ? (
                      <span className="px-2 py-0.5 rounded-full bg-slate-700/80 text-slate-300 text-[10px] font-bold shrink-0">
                        ENCERRADO
                      </span>
                    ) : (
                      <span className="px-2 py-0.5 rounded-full bg-amber-500/20 text-amber-300 border border-amber-500/30 text-[10px] font-bold shrink-0">
                        {m.isTomorrow ? 'AMANHÃ' : 'HOJE'}
                      </span>
                    )}
                  </div>

                  <div className="flex items-center justify-between gap-2 py-1">
                    <div className="flex flex-col items-center w-2/5 text-center gap-1">
                      {m.escudo_casa ? (
                        <img src={m.escudo_casa} alt={m.time_casa} className="w-9 h-9 object-contain" />
                      ) : (
                        <div className="w-9 h-9 rounded-full bg-slate-800 flex items-center justify-center text-xs font-bold">
                          {m.time_casa.slice(0, 2).toUpperCase()}
                        </div>
                      )}
                      <span className="text-xs font-bold text-white truncate w-full">{m.time_casa}</span>
                    </div>

                    <div className="flex flex-col items-center justify-center">
                      <span className="text-lg sm:text-xl font-black text-white font-mono">
                        {m.isLive || m.isFinished ? `${m.placar_casa} - ${m.placar_fora}` : 'VS'}
                      </span>
                      <span className="text-[10px] text-slate-300 font-semibold text-center">{m.horario}</span>
                    </div>

                    <div className="flex flex-col items-center w-2/5 text-center gap-1">
                      {m.escudo_fora ? (
                        <img src={m.escudo_fora} alt={m.time_fora} className="w-9 h-9 object-contain" />
                      ) : (
                        <div className="w-9 h-9 rounded-full bg-slate-800 flex items-center justify-center text-xs font-bold">
                          {m.time_fora.slice(0, 2).toUpperCase()}
                        </div>
                      )}
                      <span className="text-xs font-bold text-white truncate w-full">{m.time_fora}</span>
                    </div>
                  </div>

                  <div className="flex items-center justify-between pt-1.5 border-t border-slate-800/80 text-[10.5px]">
                    <span className="text-slate-300 truncate">
                      {m.canais ? `📺 ${m.canais}` : m.isLive ? '📺 Transmissão ao vivo' : 'Horário de Brasília'}
                    </span>
                    {m.isLive && (
                      <span className="text-emerald-400 font-bold shrink-0">Assistir [OK] ›</span>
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
