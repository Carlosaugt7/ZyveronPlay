import React, { useEffect, useRef, useState, useCallback } from 'react';
import Hls from 'hls.js';
import { Loader2, AlertCircle, ArrowLeft, Play, Pause, FastForward, Rewind, SkipBack, SkipForward, Sparkles, VolumeX } from 'lucide-react';
import { useSpatialNav } from '../hooks/useSpatialNav';

interface PlayerProps {
  streamUrl: string;
  fallbackUrl?: string;
  title: string;
  subtitle?: string;
  channelNum?: number;
  logoUrl?: string;
  isLive?: boolean;
  onBack?: () => void;
  onChannelUp?: () => void;
  onChannelDown?: () => void;
  onOpenChannelList?: () => void;
  isFullScreen?: boolean;
  disableSpatialNav?: boolean;
  // Suporte a Séries (Episódios & Auto-Play)
  onNextEpisode?: () => void;
  onPreviousEpisode?: () => void;
  hasNextEpisode?: boolean;
  hasPreviousEpisode?: boolean;
  autoPlayNext?: boolean;
  onToggleAutoPlayNext?: () => void;
  nextEpisodeTitle?: string;
}

function formatSeconds(sec: number): string {
  if (isNaN(sec) || sec < 0) return '00:00';
  const h = Math.floor(sec / 3600);
  const m = Math.floor((sec % 3600) / 60);
  const s = Math.floor(sec % 60);
  if (h > 0) {
    return `${String(h).padStart(2, '0')}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
  }
  return `${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
}

export const Player: React.FC<PlayerProps> = ({
  streamUrl,
  fallbackUrl,
  title,
  subtitle,
  channelNum,
  logoUrl,
  isLive,
  onBack,
  onChannelUp,
  onChannelDown,
  onOpenChannelList,
  isFullScreen = true,
  disableSpatialNav = false,
  onNextEpisode,
  onPreviousEpisode,
  hasNextEpisode = false,
  hasPreviousEpisode = false,
  autoPlayNext = true,
  onToggleAutoPlayNext,
  nextEpisodeTitle
}) => {
  const isActuallyLive = isLive !== undefined ? isLive : (channelNum !== undefined);

  const videoRef = useRef<HTMLVideoElement>(null);
  const hlsRef = useRef<Hls | null>(null);

  const [isLoading, setIsLoading] = useState(true);
  const [hasError, setHasError] = useState(false);
  const [errorMessage, setErrorMessage] = useState('');
  const [showOsd, setShowOsd] = useState(true);
  const [activeUrl, setActiveUrl] = useState(streamUrl);

  // VOD / Timeline State
  const [currentTime, setCurrentTime] = useState(0);
  const [duration, setDuration] = useState(0);
  const [isPaused, setIsPaused] = useState(false);
  const [seekFeedback, setSeekFeedback] = useState<string | null>(null);
  const seekFeedbackTimerRef = useRef<any>(null);
  const osdTimerRef = useRef<any>(null);
  const pendingResumeTimeRef = useRef<number>(0);
  const seekRetryCountRef = useRef<number>(0);

  // Autoplay Inteligente (Restrição Apple WebKit / iOS Safari em Mobile e Smart TVs)
  const [isMutedByAutoplay, setIsMutedByAutoplay] = useState<boolean>(false);

  const handleUnmute = useCallback(() => {
    const vid = videoRef.current;
    if (vid) {
      vid.muted = false;
      vid.volume = 1.0;
      setIsMutedByAutoplay(false);
    }
  }, []);

  const tryPlayWithAutoplayFallback = useCallback(async (vid: HTMLVideoElement) => {
    try {
      vid.muted = false;
      vid.volume = 1.0;
      await vid.play();
      setIsMutedByAutoplay(false);
    } catch (err: any) {
      console.warn('[Player] Autoplay com áudio bloqueado pelo navegador/Smart TV. Ativando fallback com áudio mutado:', err);
      try {
        vid.muted = true;
        await vid.play();
        setIsMutedByAutoplay(true);
      } catch (err2) {
        console.error('[Player] Falha ao reproduzir mesmo mutado:', err2);
      }
    }
  }, []);

  // Recuperação de Áudio Inteligente: Qualquer interação no controle remoto, teclado ou clique desmuta o áudio instantaneamente
  useEffect(() => {
    if (!isMutedByAutoplay) return;

    const onUserInteraction = () => {
      handleUnmute();
    };

    window.addEventListener('keydown', onUserInteraction, { capture: true });
    window.addEventListener('click', onUserInteraction, { capture: true });
    window.addEventListener('pointerdown', onUserInteraction, { capture: true });

    return () => {
      window.removeEventListener('keydown', onUserInteraction, { capture: true });
      window.removeEventListener('click', onUserInteraction, { capture: true });
      window.removeEventListener('pointerdown', onUserInteraction, { capture: true });
    };
  }, [isMutedByAutoplay, handleUnmute]);

  // Se transicionar para tela cheia, garante desmutar imediatamente com volume 100%
  useEffect(() => {
    if (isFullScreen) {
      handleUnmute();
    }
  }, [isFullScreen, handleUnmute]);

  // Foco espacial nos botões de controle OSD (0: Anterior, 1: Play/Pause, 2: Próximo, 3: Auto-Próximo)
  const [focusedButtonIndex, setFocusedButtonIndex] = useState<number | null>(null);
  const btnPrevRef = useRef<HTMLButtonElement>(null);
  const btnPlayRef = useRef<HTMLButtonElement>(null);
  const btnNextRef = useRef<HTMLButtonElement>(null);
  const btnAutoRef = useRef<HTMLButtonElement>(null);

  // Auto-play Contagem Regressiva para Próximo Episódio
  const [autoPlayCountdown, setAutoPlayCountdown] = useState<number | null>(null);
  const autoPlayTimerRef = useRef<any>(null);

  const cancelCountdown = useCallback(() => {
    if (autoPlayTimerRef.current) {
      clearInterval(autoPlayTimerRef.current);
      autoPlayTimerRef.current = null;
    }
    setAutoPlayCountdown(null);
  }, []);

  const startAutoPlayCountdown = useCallback(() => {
    if (!hasNextEpisode || !onNextEpisode) return;
    cancelCountdown();
    setAutoPlayCountdown(5);
    let remaining = 5;
    autoPlayTimerRef.current = setInterval(() => {
      remaining -= 1;
      if (remaining <= 0) {
        cancelCountdown();
        onNextEpisode();
      } else {
        setAutoPlayCountdown(remaining);
      }
    }, 1000);
  }, [hasNextEpisode, onNextEpisode, cancelCountdown]);

  const showOsdTemporarily = useCallback((ms = 4500) => {
    setShowOsd(true);
    if (osdTimerRef.current) clearTimeout(osdTimerRef.current);
    osdTimerRef.current = setTimeout(() => {
      setShowOsd(false);
      setFocusedButtonIndex(null);
    }, ms);
  }, []);

  const togglePlayPause = useCallback(() => {
    const video = videoRef.current;
    if (!video) return;
    if (video.paused) {
      if (isMutedByAutoplay) {
        video.muted = false;
        setIsMutedByAutoplay(false);
      }
      video.play().catch(() => {});
      setIsPaused(false);
    } else {
      video.pause();
      setIsPaused(true);
    }
    showOsdTemporarily();
  }, [showOsdTemporarily, isMutedByAutoplay]);

  const handleSeekTo = useCallback((targetSec: number) => {
    const video = videoRef.current;
    if (!video || !video.duration) return;
    const newTime = Math.max(0, Math.min(video.duration, targetSec));
    pendingResumeTimeRef.current = newTime;
    seekRetryCountRef.current = 0;
    video.currentTime = newTime;
    setCurrentTime(newTime);
    showOsdTemporarily();
  }, [showOsdTemporarily]);

  const handleSeek = useCallback((seconds: number) => {
    const video = videoRef.current;
    if (!video || !video.duration) return;

    const newTime = Math.max(0, Math.min(video.duration, video.currentTime + seconds));
    pendingResumeTimeRef.current = newTime;
    seekRetryCountRef.current = 0;
    video.currentTime = newTime;
    setCurrentTime(newTime);

    // Feedback visual (-15s / +15s)
    const label = seconds > 0 ? `+${seconds}s` : `${seconds}s`;
    setSeekFeedback(label);
    if (seekFeedbackTimerRef.current) clearTimeout(seekFeedbackTimerRef.current);
    seekFeedbackTimerRef.current = setTimeout(() => {
      setSeekFeedback(null);
    }, 1200);

    showOsdTemporarily();
  }, [showOsdTemporarily]);

  // Sincroniza foco real no botão OSD ativo
  useEffect(() => {
    if (focusedButtonIndex === 0) btnPrevRef.current?.focus();
    else if (focusedButtonIndex === 1) btnPlayRef.current?.focus();
    else if (focusedButtonIndex === 2) btnNextRef.current?.focus();
    else if (focusedButtonIndex === 3) btnAutoRef.current?.focus();
  }, [focusedButtonIndex]);

  // Hook D-Pad para Smart TV com prioridade máxima
  useSpatialNav({
    onUp: () => {
      if (isActuallyLive && onChannelUp) {
        onChannelUp();
      } else {
        if (focusedButtonIndex !== null) {
          // Sai do foco dos botões e volta para modo de busca do vídeo
          setFocusedButtonIndex(null);
          showOsdTemporarily(3500);
        } else {
          showOsdTemporarily(5000);
        }
      }
    },
    onDown: () => {
      if (isActuallyLive && onChannelDown) {
        onChannelDown();
      } else {
        showOsdTemporarily(8000);
        if (focusedButtonIndex === null) {
          // Ativa foco na barra de ações (inicia no Play/Pause ou no Próximo se disponível)
          setFocusedButtonIndex(hasNextEpisode ? 2 : 1);
        }
      }
    },
    onLeft: () => {
      if (isActuallyLive) {
        onOpenChannelList?.();
      } else {
        if (focusedButtonIndex !== null) {
          showOsdTemporarily(8000);
          setFocusedButtonIndex((prev) => Math.max(0, (prev ?? 1) - 1));
        } else {
          handleSeek(-15);
        }
      }
    },
    onRight: () => {
      if (isActuallyLive) {
        onOpenChannelList?.();
      } else {
        if (focusedButtonIndex !== null) {
          showOsdTemporarily(8000);
          const maxBtnIdx = onToggleAutoPlayNext ? 3 : 2;
          setFocusedButtonIndex((prev) => Math.min(maxBtnIdx, (prev ?? 1) + 1));
        } else {
          handleSeek(15);
        }
      }
    },
    onSelect: () => {
      if (autoPlayCountdown !== null) {
        cancelCountdown();
        onNextEpisode?.();
        return;
      }
      if (focusedButtonIndex !== null) {
        showOsdTemporarily(8000);
        if (focusedButtonIndex === 0) {
          if (hasPreviousEpisode && onPreviousEpisode) {
            onPreviousEpisode();
            setFocusedButtonIndex(null);
          }
        } else if (focusedButtonIndex === 1) {
          togglePlayPause();
        } else if (focusedButtonIndex === 2) {
          if (hasNextEpisode && onNextEpisode) {
            onNextEpisode();
            setFocusedButtonIndex(null);
          }
        } else if (focusedButtonIndex === 3) {
          if (onToggleAutoPlayNext) {
            onToggleAutoPlayNext();
          }
        }
        return;
      }
      if (!isActuallyLive) {
        togglePlayPause();
      } else {
        showOsdTemporarily();
      }
    },
    onPlayPause: () => {
      togglePlayPause();
    },
    onChannelUp: () => {
      if (hasNextEpisode && onNextEpisode) {
        onNextEpisode();
      } else if (onChannelUp) {
        onChannelUp();
      }
    },
    onChannelDown: () => {
      if (hasPreviousEpisode && onPreviousEpisode) {
        onPreviousEpisode();
      } else if (onChannelDown) {
        onChannelDown();
      }
    },
    onBlue: () => {
      if (hasNextEpisode && onNextEpisode) {
        onNextEpisode();
      }
    },
    onYellow: () => {
      if (hasPreviousEpisode && onPreviousEpisode) {
        onPreviousEpisode();
      }
    },
    onBack: () => {
      if (autoPlayCountdown !== null) {
        cancelCountdown();
        return;
      }
      if (focusedButtonIndex !== null) {
        setFocusedButtonIndex(null);
        setShowOsd(false);
        return;
      }
      if (onBack) {
        onBack();
      }
    },
    disabled: disableSpatialNav,
    priority: 30
  }, [
    isActuallyLive,
    onChannelUp,
    onChannelDown,
    onOpenChannelList,
    onBack,
    disableSpatialNav,
    isPaused,
    handleSeek,
    togglePlayPause,
    showOsdTemporarily,
    hasNextEpisode,
    hasPreviousEpisode,
    onNextEpisode,
    onPreviousEpisode,
    onToggleAutoPlayNext,
    focusedButtonIndex,
    onNextEpisode,
    onPreviousEpisode,
    autoPlayCountdown,
    cancelCountdown
  ]);

  // OSD inicial ao carregar
  useEffect(() => {
    showOsdTemporarily();
  }, [title, streamUrl, showOsdTemporarily]);

  // Troca de stream
  useEffect(() => {
    const video = videoRef.current;
    if (video) {
      video.pause();
      video.removeAttribute('src');
    }
    if (hlsRef.current) {
      hlsRef.current.destroy();
      hlsRef.current = null;
    }
    cancelCountdown();
    pendingResumeTimeRef.current = 0;
    seekRetryCountRef.current = 0;
    setActiveUrl(streamUrl);
  }, [streamUrl, cancelCountdown]);

  // Ciclo de carregamento do HLS / Vídeo
  useEffect(() => {
    const video = videoRef.current;
    if (!video || !activeUrl) return;

    setIsLoading(true);
    setHasError(false);

    // Proteção rigorosa contra bloqueio de Mixed Content em HTTPS (iOS Safari / Chrome Mobile)
    let playableUrl = activeUrl;
    const isHttpsOrigin = typeof window !== 'undefined' && window.location.protocol === 'https:';
    if (isHttpsOrigin && playableUrl.startsWith('http://') && !playableUrl.includes('/api/proxy')) {
      playableUrl = `https://tvplay.loja-am.top/api/proxy?url=${encodeURIComponent(playableUrl)}`;
    }

    const isHls = playableUrl.includes('.m3u8');
    const isNativeHlsSupported = video.canPlayType('application/vnd.apple.mpegurl') === 'probably' || video.canPlayType('application/vnd.apple.mpegurl') === 'maybe';

    // 1. Prioridade para Hls.js com MSE em Smart TVs e Navegadores modernos
    if (isHls && Hls.isSupported()) {
      const hls = new Hls({
        enableWorker: true,
        lowLatencyMode: false, // Desabilitado para garantir buffer contínuo sem pausas ou engasgos na TV
        backBufferLength: 30,
        maxBufferLength: 30,
        maxMaxBufferLength: 60,
        liveSyncDurationCount: 3,
        liveMaxLatencyDurationCount: 10,
        manifestLoadingTimeOut: 8000,
        levelLoadingTimeOut: 10000,
        fragLoadingTimeOut: 12000,
        manifestLoadingMaxRetry: 1,
        levelLoadingMaxRetry: 2,
        fragLoadingMaxRetry: 3,
        xhrSetup: (xhr) => {
          xhr.withCredentials = false;
          xhr.timeout = 14000;
        }
      });

      hlsRef.current = hls;
      hls.loadSource(playableUrl);
      hls.attachMedia(video);

      hls.on(Hls.Events.MANIFEST_PARSED, () => {
        clearWatchdog();
        setIsLoading(false);
        tryPlayWithAutoplayFallback(video);
      });

      hls.on(Hls.Events.ERROR, (_, data) => {
        if (data.fatal) {
          switch (data.type) {
            case Hls.ErrorTypes.NETWORK_ERROR:
              if (fallbackUrl && activeUrl !== fallbackUrl) {
                console.warn("[Player] HLS com falha de rede. Tentando stream TS alternativo...");
                setActiveUrl(fallbackUrl);
              } else if (!playableUrl.includes('/api/proxy') && !playableUrl.startsWith('data:') && !playableUrl.startsWith('blob:')) {
                console.warn("[Player] Tentando HLS via proxy seguro da VPS...");
                const proxyBase = 'https://tvplay.loja-am.top/api/proxy';
                const proxied = `${proxyBase}?url=${encodeURIComponent(activeUrl.replace(/^https:\/\//i, 'http://'))}`;
                setActiveUrl(proxied);
              } else {
                hls.destroy();
                setIsLoading(false);
                setHasError(true);
                setErrorMessage('Sinal temporariamente indisponível no servidor.');
              }
              break;
            case Hls.ErrorTypes.MEDIA_ERROR:
              hls.recoverMediaError();
              break;
            default:
              hls.destroy();
              setIsLoading(false);
              setHasError(true);
              setErrorMessage('Falha ao reproduzir o sinal deste canal/filme.');
              break;
          }
        }
      });
    } 
    // 2. Fallback nativo (Safari Apple HLS ou MP4 / TS direto)
    else if (isNativeHlsSupported || !isHls) {
      video.pause();
      video.removeAttribute('src');
      video.load();

      video.src = playableUrl;
      video.load();
      tryPlayWithAutoplayFallback(video);
    }

    const handleLoadStart = () => setIsLoading(true);
    const clearWatchdog = () => {
      if (loadWatchdog) {
        clearTimeout(loadWatchdog);
        loadWatchdog = null;
      }
    };
    let loadWatchdog: any = setTimeout(() => {
      if (fallbackUrl && activeUrl !== fallbackUrl) {
        console.warn('[Player] Timeout de carregamento HLS, tentando fallback TS...');
        setActiveUrl(fallbackUrl);
      } else {
        setIsLoading(false);
        setHasError(true);
        setErrorMessage('Tempo esgotado ao carregar o canal. Verifique a conexão ou selecione outro canal.');
      }
    }, 30000);
    const handleLoadedData = () => {
      clearWatchdog();
      setIsLoading(false);
    };
    const handlePlaying = () => {
      clearWatchdog();
      setIsLoading(false);
      setIsPaused(false);
    };
    const handlePause = () => setIsPaused(true);
    const handleWaiting = () => setIsLoading(true);
    const handleTimeUpdate = () => {
      if (video) {
        setCurrentTime(video.currentTime);
        if (video.currentTime > 1) {
          pendingResumeTimeRef.current = video.currentTime;
        }
        if (video.duration && !isNaN(video.duration)) {
          setDuration(video.duration);
        }
      }
    };
    const handleDurationChange = () => {
      if (video && video.duration && !isNaN(video.duration)) {
        setDuration(video.duration);
      }
    };
    const handleError = async () => {
      console.warn('[Player] Erro fatal no elemento de vídeo:', activeUrl);

      // Em Filmes/Séries/Novelas, se deu erro ao avançar/retroceder (Range/conexão simultânea), retoma do ponto salvo
      const resumeAt = Math.max(video.currentTime || 0, pendingResumeTimeRef.current || 0);
      if (!isActuallyLive && resumeAt > 1 && seekRetryCountRef.current < 2) {
        seekRetryCountRef.current += 1;
        setIsLoading(true);
        setHasError(false);
        setTimeout(() => {
          const vid = videoRef.current;
          if (!vid) return;
          const restorePosition = () => {
            try {
              if (resumeAt > 1 && (!vid.duration || resumeAt < vid.duration)) {
                vid.currentTime = resumeAt;
              }
            } catch {}
            tryPlayWithAutoplayFallback(vid);
          };
          vid.addEventListener('loadedmetadata', restorePosition, { once: true });
          vid.src = playableUrl;
          vid.load();
        }, 900);
        return;
      }

      // Se o servidor IPTV recusou Range definitivamente após tentar retomar, reinicia do início sem derrubar o filme
      if (!isActuallyLive && resumeAt > 1 && seekRetryCountRef.current === 2) {
        seekRetryCountRef.current = 3;
        pendingResumeTimeRef.current = 0;
        setIsLoading(true);
        setHasError(false);
        setSeekFeedback('Avanço bloqueado pelo servidor • Retomando');
        setTimeout(() => setSeekFeedback(null), 2500);
        setTimeout(() => {
          const vid = videoRef.current;
          if (!vid) return;
          vid.src = playableUrl;
          vid.load();
          tryPlayWithAutoplayFallback(vid);
        }, 500);
        return;
      }

      if (fallbackUrl && activeUrl !== fallbackUrl) {
        setActiveUrl(fallbackUrl);
        return;
      }

      // Diagnóstico rápido apenas para canais ao vivo (evita abrir HEAD extra durante erro de seek VOD)
      if (isActuallyLive) {
        try {
          const testRes = await fetch(playableUrl, { method: 'HEAD' });
          if (testRes.status === 403) {
            clearWatchdog();
            setIsLoading(false);
            setHasError(true);
            setErrorMessage('Limite de conexões simultâneas atingido (este acesso já está em uso em outro aparelho).');
            return;
          }
        } catch {}
      }

      if (!activeUrl.includes('/api/proxy') && !activeUrl.startsWith('data:') && !activeUrl.startsWith('blob:')) {
        console.warn('[Player] Tentando reprodução via proxy seguro da VPS...');
        const proxyBase = 'https://tvplay.loja-am.top/api/proxy';
        const proxied = `${proxyBase}?url=${encodeURIComponent(activeUrl.replace(/^https:\/\//i, 'http://'))}`;
        setActiveUrl(proxied);
      } else {
        clearWatchdog();
        setIsLoading(false);
        setHasError(true);
        setErrorMessage('Sinal temporariamente indisponível ou limite de conexões simultâneas atingido.');
      }
    };

    // Evento de Fim de Vídeo (Para Séries - Auto-Play do Próximo Episódio)
    const handleEnded = () => {
      console.log('[Player] Episódio finalizado');
      if (hasNextEpisode && onNextEpisode) {
        if (autoPlayNext) {
          startAutoPlayCountdown();
        } else {
          showOsdTemporarily();
        }
      }
    };

    video.addEventListener('loadstart', handleLoadStart);
    video.addEventListener('loadeddata', handleLoadedData);
    video.addEventListener('playing', handlePlaying);
    video.addEventListener('pause', handlePause);
    video.addEventListener('waiting', handleWaiting);
    video.addEventListener('timeupdate', handleTimeUpdate);
    video.addEventListener('durationchange', handleDurationChange);
    video.addEventListener('error', handleError);
    video.addEventListener('ended', handleEnded);

    return () => {
      clearWatchdog();
      video.removeEventListener('loadstart', handleLoadStart);
      video.removeEventListener('loadeddata', handleLoadedData);
      video.removeEventListener('playing', handlePlaying);
      video.removeEventListener('pause', handlePause);
      video.removeEventListener('waiting', handleWaiting);
      video.removeEventListener('timeupdate', handleTimeUpdate);
      video.removeEventListener('durationchange', handleDurationChange);
      video.removeEventListener('error', handleError);
      video.removeEventListener('ended', handleEnded);

      video.pause();
      if (hlsRef.current) {
        hlsRef.current.destroy();
        hlsRef.current = null;
      }
    };
  }, [activeUrl, fallbackUrl, isActuallyLive, hasNextEpisode, onNextEpisode, autoPlayNext, startAutoPlayCountdown, showOsdTemporarily]);

  return (
    <div 
      onClick={() => {
        if (isMutedByAutoplay) {
          handleUnmute();
        }
        showOsdTemporarily(6000);
      }}
      onTouchStart={() => {
        if (isMutedByAutoplay) {
          handleUnmute();
        }
        showOsdTemporarily(6000);
      }}
      className={`relative bg-black overflow-hidden flex items-center justify-center ${isFullScreen ? 'w-full h-full' : 'w-full h-full rounded-xl'}`}
    >
      <video
        ref={videoRef}
        className="w-full h-full object-contain bg-black"
        autoPlay
        playsInline
        preload="auto"
        crossOrigin="anonymous"
        style={{
          transform: 'translate3d(0, 0, 0)',
          backfaceVisibility: 'hidden',
          WebkitBackfaceVisibility: 'hidden'
        }}
      />

      {/* Botão Flutuante Voltar (Touch e Mobile Friendly no topo esquerdo) */}
      {onBack && isFullScreen && (
        <button
          type="button"
          onClick={(e) => {
            e.stopPropagation();
            onBack();
          }}
          className={`absolute top-4 left-4 z-40 px-3.5 py-2 rounded-xl bg-black/80 hover:bg-black text-white font-bold text-xs sm:text-sm flex items-center gap-2 border border-white/20 shadow-2xl backdrop-blur-md cursor-pointer transition select-none safe-area-padding ${
            showOsd ? 'opacity-100 pointer-events-auto' : 'opacity-40 hover:opacity-100 pointer-events-auto'
          }`}
          title="Voltar ao Catálogo [VOLTAR]"
        >
          <ArrowLeft className="w-4 h-4 text-emerald-400" />
          <span>Voltar</span>
        </button>
      )}

      {/* Botão Flutuante de Desmutar (Autoplay Inteligente para iPhone / iOS WebKit) */}
      {isMutedByAutoplay && (
        <button
          type="button"
          onClick={(e) => {
            e.stopPropagation();
            handleUnmute();
          }}
          className="absolute top-6 right-6 z-40 bg-emerald-500 hover:bg-emerald-400 active:scale-95 text-black font-black px-4 py-2.5 rounded-full flex items-center gap-2.5 shadow-2xl shadow-emerald-500/30 animate-bounce cursor-pointer border border-emerald-300 transition-transform select-none"
          title="Toque para Ativar o Áudio"
        >
          <VolumeX className="w-5 h-5 text-black" />
          <span className="text-xs sm:text-sm font-black tracking-wide">Toque para Ativar o Áudio</span>
        </button>
      )}

      {/* Loading Overlay */}
      {isLoading && !hasError && (
        <div className="absolute inset-0 flex flex-col items-center justify-center bg-black/40 backdrop-blur-xs z-10">
          <Loader2 className="w-16 h-16 text-emerald-400 animate-spin mb-3" />
          <span className="text-white text-lg font-medium drop-shadow">Carregando transmissão...</span>
        </div>
      )}

      {/* Feedback de Avanço / Retrocesso (+15s / -15s) */}
      {seekFeedback && (
        <div className="absolute inset-0 flex items-center justify-center z-25 pointer-events-none">
          <div className="px-6 py-4 rounded-2xl bg-black/80 border border-sky-400/50 backdrop-blur-md flex items-center gap-3 text-sky-400 shadow-2xl animate-pulse">
            {seekFeedback.startsWith('+') ? <FastForward className="w-8 h-8" /> : <Rewind className="w-8 h-8" />}
            <span className="text-2xl font-black font-mono tracking-wider">{seekFeedback}</span>
          </div>
        </div>
      )}

      {/* Feedback de Pausado */}
      {isPaused && !isLoading && !seekFeedback && autoPlayCountdown === null && (
        <div className="absolute inset-0 flex items-center justify-center z-25 pointer-events-none">
          <div className="w-20 h-20 rounded-full bg-black/75 border border-white/20 backdrop-blur-md flex items-center justify-center text-white shadow-2xl">
            <Pause className="w-10 h-10" />
          </div>
        </div>
      )}

      {/* Overlay de Contagem Regressiva para o Próximo Episódio */}
      {autoPlayCountdown !== null && hasNextEpisode && (
        <div className="absolute inset-0 bg-black/90 backdrop-blur-md z-40 flex flex-col items-center justify-center p-6 text-center animate-in fade-in duration-200">
          <div className="bg-[#121722] border-2 border-emerald-500/80 p-8 rounded-3xl max-w-lg w-full shadow-2xl flex flex-col items-center">
            <div className="flex items-center gap-2 text-xs font-black uppercase tracking-widest text-emerald-400 bg-emerald-500/20 px-4 py-1.5 rounded-full mb-3 border border-emerald-500/40">
              <Sparkles className="w-4 h-4" />
              <span>PRÓXIMO EPISÓDIO</span>
            </div>
            
            <h3 className="text-2xl md:text-3xl font-black text-white mb-2 leading-tight">
              {nextEpisodeTitle || 'Próximo Episódio'}
            </h3>
            
            <p className="text-slate-300 text-sm md:text-base mb-6">
              Iniciando automaticamente em{' '}
              <span className="font-mono font-black text-emerald-400 text-2xl mx-1">
                {autoPlayCountdown}s
              </span>
              ...
            </p>
            
            <div className="flex items-center gap-4 w-full">
              <button
                type="button"
                onClick={() => {
                  cancelCountdown();
                  onNextEpisode?.();
                }}
                className="flex-1 py-4 px-6 bg-emerald-500 hover:bg-emerald-400 text-black font-black text-base rounded-2xl shadow-xl transition flex items-center justify-center gap-2.5 cursor-pointer ring-4 ring-emerald-300 scale-102"
              >
                <Play className="w-5 h-5 fill-black" />
                <span>Assistir Agora [OK]</span>
              </button>
              <button
                type="button"
                onClick={cancelCountdown}
                className="py-4 px-6 bg-slate-800 hover:bg-slate-700 text-slate-200 font-bold text-base rounded-2xl border border-slate-700 transition cursor-pointer"
              >
                Cancelar
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Error Overlay */}
      {hasError && (
        <div className="absolute inset-0 flex flex-col items-center justify-center bg-black/85 z-20 p-8 text-center">
          <AlertCircle className="w-20 h-20 text-red-500 mb-4" />
          <h3 className="text-2xl font-bold text-white mb-2">Canal ou Mídia Indisponível</h3>
          <p className="text-slate-300 max-w-lg mb-6 text-sm leading-relaxed">{errorMessage}</p>
          {onBack && (
            <button
              onClick={onBack}
              className="px-6 py-3 bg-emerald-600 hover:bg-emerald-500 text-white rounded-lg font-semibold flex items-center gap-2 cursor-pointer shadow-lg"
            >
              <ArrowLeft className="w-5 h-5" /> Voltar ao Catálogo [VOLTAR]
            </button>
          )}
        </div>
      )}

      {/* OSD (On-Screen Display de TV) - Exibido apenas em Modo Tela Cheia */}
      {showOsd && !hasError && isFullScreen && (
        <div className="absolute inset-x-0 bottom-0 p-6 md:p-8 bg-gradient-to-t from-black/95 via-black/80 to-transparent z-15 flex flex-col gap-3 transition-opacity duration-300">
          
          {/* Informações Superiores do OSD + Botão Voltar Visível */}
          <div className="flex items-end justify-between">
            <div className="flex items-center gap-4">
              {/* Botão Físico/Visual de Voltar */}
              {onBack && (
                <button
                  type="button"
                  onClick={onBack}
                  className="px-4 py-2.5 bg-black/80 hover:bg-slate-800 border border-slate-700/80 text-white rounded-2xl font-bold text-sm flex items-center gap-2 shadow-2xl transition cursor-pointer hover:scale-105"
                  title="Voltar ao Catálogo [VOLTAR]"
                >
                  <ArrowLeft className="w-5 h-5 text-emerald-400" />
                  <span>Voltar</span>
                </button>
              )}

              {logoUrl && (
                <img
                  src={logoUrl}
                  alt={title}
                  className="w-16 h-16 md:w-20 md:h-20 object-contain rounded-xl bg-slate-900/80 p-1 border border-slate-700/50 shrink-0"
                  onError={(e) => { (e.target as HTMLElement).style.display = 'none'; }}
                />
              )}
              <div>
                <div className="flex items-center gap-2.5 mb-1">
                  {channelNum !== undefined && (
                    <span className="px-3 py-1 bg-emerald-500 text-black font-extrabold text-base md:text-lg rounded-md">
                      CH {channelNum}
                    </span>
                  )}
                  <span className={`px-2.5 py-0.5 text-xs font-bold uppercase tracking-wider rounded border ${
                    isActuallyLive 
                      ? 'bg-emerald-500/20 text-emerald-400 border-emerald-500/30' 
                      : 'bg-sky-500/20 text-sky-400 border-sky-500/30'
                  }`}>
                    {isActuallyLive ? 'AO VIVO • HLS' : onNextEpisode !== undefined ? 'SÉRIE • EPISÓDIO' : 'FILME • VOD'}
                  </span>
                  {subtitle && (
                    <span className="text-xs text-slate-300 font-medium">
                      {subtitle}
                    </span>
                  )}
                </div>
                <h2 className="text-xl md:text-2xl font-black text-white tracking-wide drop-shadow">
                  {title}
                </h2>
              </div>
            </div>

            {/* Dicas de Controle Remoto no canto inferior direito */}
            <div className="hidden md:flex flex-col items-end text-xs text-slate-400 font-medium">
              {isActuallyLive ? (
                <span>[▲▼] Trocar Canal • [◀▶] Lista de Canais • [VOLTAR] Sair</span>
              ) : onNextEpisode !== undefined ? (
                <div className="flex flex-col items-end gap-1">
                  <span className="text-white font-bold bg-slate-900/80 px-2.5 py-1 rounded-lg border border-slate-700">
                    {focusedButtonIndex !== null 
                      ? 'Navegando nos Botões: [◀▶] Mudar • [OK] Clicar • [▲] Voltar ao Vídeo'
                      : '[▼ Baixo] Acessar Botões Anterior / Próximo • [◀▶] -15s / +15s'}
                  </span>
                  <span className="text-emerald-400 text-[11px] font-mono">
                    Atalhos no Controle: [Amarelo: Anterior] • [Azul: Próximo]
                  </span>
                </div>
              ) : (
                <span>[◀▶] -15s / +15s • [OK] Pausar • [VOLTAR] Sair</span>
              )}
            </div>
          </div>

          {/* Barra de Progresso / Timeline (Exibida para Filmes e Séries - VOD, clicável para avançar/retroceder) */}
          {!isActuallyLive && duration > 0 && (
            <div className="w-full space-y-1.5 pt-2">
              <div
                onClick={(e) => {
                  e.stopPropagation();
                  const rect = e.currentTarget.getBoundingClientRect();
                  const ratio = Math.max(0, Math.min(1, (e.clientX - rect.left) / rect.width));
                  handleSeekTo(ratio * duration);
                }}
                className="w-full bg-slate-800/80 h-3 rounded-full overflow-hidden border border-slate-700/60 relative cursor-pointer hover:h-4 transition-all"
                title="Clique na barra para avançar ou retroceder"
              >
                <div
                  className="bg-gradient-to-r from-sky-500 to-emerald-400 h-full rounded-full transition-all duration-150 relative"
                  style={{ width: `${Math.min(100, (currentTime / duration) * 100)}%` }}
                >
                  <div className="absolute right-0 top-1/2 -translate-y-1/2 w-3.5 h-3.5 rounded-full bg-white shadow-lg border-2 border-emerald-500" />
                </div>
              </div>
              <div className="flex items-center justify-between text-xs font-mono font-bold text-slate-300 px-0.5">
                <span className="text-emerald-400">{formatSeconds(currentTime)}</span>
                <span className="text-slate-400">{formatSeconds(duration)}</span>
              </div>
            </div>
          )}

          {/* Barra de Ações de Episódio em Séries (Botões Anterior, Play/Pause, Próximo e Auto-Próximo) */}
          {onNextEpisode !== undefined && (
            <div className="flex flex-wrap items-center justify-between gap-3 pt-2 border-t border-slate-800/80">
              <div className="flex items-center gap-3">
                {/* Botão Episódio Anterior */}
                <button
                  ref={btnPrevRef}
                  type="button"
                  disabled={!hasPreviousEpisode}
                  onClick={onPreviousEpisode}
                  className={`px-4 py-2.5 rounded-xl font-black text-sm flex items-center gap-2 transition cursor-pointer select-none ${
                    focusedButtonIndex === 0
                      ? 'bg-emerald-400 text-black font-black scale-108 ring-4 ring-emerald-300 shadow-2xl z-20'
                      : hasPreviousEpisode
                      ? 'bg-slate-800/90 hover:bg-slate-700 text-slate-200 border border-slate-600 hover:text-white shadow'
                      : 'bg-slate-900/60 text-slate-600 border border-slate-800/60 cursor-not-allowed opacity-40'
                  }`}
                  title="Episódio Anterior [Amarelo ou Botão ◀]"
                >
                  <SkipBack className="w-4 h-4" />
                  <span>Episódio Anterior</span>
                </button>

                {/* Botão Play / Pause */}
                <button
                  ref={btnPlayRef}
                  type="button"
                  onClick={togglePlayPause}
                  className={`px-5 py-2.5 rounded-xl font-black text-sm flex items-center gap-2 transition cursor-pointer select-none ${
                    focusedButtonIndex === 1
                      ? 'bg-emerald-400 text-black font-black scale-108 ring-4 ring-emerald-300 shadow-2xl z-20'
                      : 'bg-slate-800 hover:bg-slate-700 text-white border border-slate-600'
                  }`}
                >
                  {isPaused ? <Play className="w-4 h-4 fill-current" /> : <Pause className="w-4 h-4" />}
                  <span>{isPaused ? 'Reproduzir' : 'Pausar'}</span>
                </button>

                {/* Botão Próximo Episódio */}
                <button
                  ref={btnNextRef}
                  type="button"
                  disabled={!hasNextEpisode}
                  onClick={onNextEpisode}
                  className={`px-5 py-2.5 rounded-xl font-black text-sm flex items-center gap-2 transition cursor-pointer select-none ${
                    focusedButtonIndex === 2
                      ? 'bg-emerald-400 text-black font-black scale-108 ring-4 ring-emerald-300 shadow-2xl z-20'
                      : hasNextEpisode
                      ? 'bg-emerald-600/90 hover:bg-emerald-500 text-white shadow-lg shadow-emerald-950/40 ring-2 ring-emerald-400'
                      : 'bg-slate-900/60 text-slate-600 border border-slate-800/60 cursor-not-allowed opacity-40'
                  }`}
                  title="Próximo Episódio [Azul ou Botão ▶]"
                >
                  <span>Próximo Episódio</span>
                  <SkipForward className="w-4 h-4" />
                </button>
              </div>

              {/* Botão Toggle Próximo Automático */}
              {onToggleAutoPlayNext && (
                <button
                  ref={btnAutoRef}
                  type="button"
                  onClick={onToggleAutoPlayNext}
                  className={`px-3.5 py-2.5 rounded-xl text-xs font-black border transition cursor-pointer flex items-center gap-2 select-none ${
                    focusedButtonIndex === 3
                      ? 'bg-emerald-400 text-black font-black scale-108 ring-4 ring-emerald-300 shadow-2xl z-20'
                      : autoPlayNext
                      ? 'bg-emerald-500/20 text-emerald-300 border-emerald-500/50 shadow-sm'
                      : 'bg-slate-800/80 text-slate-400 border-slate-700'
                  }`}
                  title="Ativar/desativar passagem automática para o próximo episódio"
                >
                  <span className={`w-2.5 h-2.5 rounded-full ${autoPlayNext ? (focusedButtonIndex === 3 ? 'bg-black' : 'bg-emerald-400') : 'bg-slate-600'}`} />
                  <span>Auto-Próximo: {autoPlayNext ? 'ATIVADO' : 'DESATIVADO'}</span>
                </button>
              )}
            </div>
          )}

        </div>
      )}
    </div>
  );
};
