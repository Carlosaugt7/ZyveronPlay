"use client";

import React, { useState, useEffect, useMemo } from "react";
import { Navbar } from "@/components/Navbar";
import { useAuth } from "@/context/AuthContext";
import { store } from "@/lib/store";
import { ServerDocument, ServerStatus } from "@/types";
import {
  Server,
  Plus,
  Zap,
  ArrowRightLeft,
  CheckCircle2,
  Radio,
  Tv,
  Trash2,
  Pencil,
  ShieldCheck,
  Layers
} from "lucide-react";

// Paleta de cores suaves e distintas para os cards de Painéis & Servidores (Sem roxo/violeta)
const SERVER_CARD_THEMES = [
  {
    name: "sky",
    cardBg: "bg-gradient-to-br from-[#0c1929] via-[#0d1f33] to-[#080d14]",
    border: "border-sky-500/25 hover:border-sky-400/50",
    shadow: "shadow-lg shadow-sky-950/30 hover:shadow-sky-900/40",
    iconBg: "bg-sky-500/15 border-sky-500/30 text-sky-400 shadow-sm shadow-sky-500/20",
    dnsBox: "bg-[#071320]/80 border-sky-500/20 text-sky-300",
    dnsLabel: "text-sky-300/70",
    contingencyBadge: "bg-sky-500/10 text-sky-300 border-sky-500/20",
    badge: "bg-sky-500/15 text-sky-300 border-sky-500/30",
    glow: "from-sky-500/10 to-transparent",
    accentBtn: "bg-sky-500/15 hover:bg-sky-500/25 text-sky-300 border-sky-500/35 hover:shadow-sky-950/50",
  },
  {
    name: "emerald",
    cardBg: "bg-gradient-to-br from-[#0a1e1b] via-[#0d2723] to-[#080d14]",
    border: "border-emerald-500/25 hover:border-emerald-400/50",
    shadow: "shadow-lg shadow-emerald-950/30 hover:shadow-emerald-900/40",
    iconBg: "bg-emerald-500/15 border-emerald-500/30 text-emerald-400 shadow-sm shadow-emerald-500/20",
    dnsBox: "bg-[#071714]/80 border-emerald-500/20 text-emerald-300",
    dnsLabel: "text-emerald-300/70",
    contingencyBadge: "bg-emerald-500/10 text-emerald-300 border-emerald-500/20",
    badge: "bg-emerald-500/15 text-emerald-300 border-emerald-500/30",
    glow: "from-emerald-500/10 to-transparent",
    accentBtn: "bg-emerald-500/15 hover:bg-emerald-500/25 text-emerald-300 border-emerald-500/35 hover:shadow-emerald-950/50",
  },
  {
    name: "amber",
    cardBg: "bg-gradient-to-br from-[#1c160a] via-[#241d0e] to-[#080d14]",
    border: "border-amber-500/25 hover:border-amber-400/50",
    shadow: "shadow-lg shadow-amber-950/30 hover:shadow-amber-900/40",
    iconBg: "bg-amber-500/15 border-amber-500/30 text-amber-400 shadow-sm shadow-amber-500/20",
    dnsBox: "bg-[#181308]/80 border-amber-500/20 text-amber-300",
    dnsLabel: "text-amber-300/70",
    contingencyBadge: "bg-amber-500/10 text-amber-300 border-amber-500/20",
    badge: "bg-amber-500/15 text-amber-300 border-amber-500/30",
    glow: "from-amber-500/10 to-transparent",
    accentBtn: "bg-amber-500/15 hover:bg-amber-500/25 text-amber-300 border-amber-500/35 hover:shadow-amber-950/50",
  },
  {
    name: "cyan",
    cardBg: "bg-gradient-to-br from-[#091b22] via-[#0c242e] to-[#080d14]",
    border: "border-cyan-500/25 hover:border-cyan-400/50",
    shadow: "shadow-lg shadow-cyan-950/30 hover:shadow-cyan-900/40",
    iconBg: "bg-cyan-500/15 border-cyan-500/30 text-cyan-400 shadow-sm shadow-cyan-500/20",
    dnsBox: "bg-[#07161c]/80 border-cyan-500/20 text-cyan-300",
    dnsLabel: "text-cyan-300/70",
    contingencyBadge: "bg-cyan-500/10 text-cyan-300 border-cyan-500/20",
    badge: "bg-cyan-500/15 text-cyan-300 border-cyan-500/30",
    glow: "from-cyan-500/10 to-transparent",
    accentBtn: "bg-cyan-500/15 hover:bg-cyan-500/25 text-cyan-300 border-cyan-500/35 hover:shadow-cyan-950/50",
  },
  {
    name: "teal",
    cardBg: "bg-gradient-to-br from-[#091b19] via-[#0c2623] to-[#080d14]",
    border: "border-teal-500/25 hover:border-teal-400/50",
    shadow: "shadow-lg shadow-teal-950/30 hover:shadow-teal-900/40",
    iconBg: "bg-teal-500/15 border-teal-500/30 text-teal-400 shadow-sm shadow-teal-500/20",
    dnsBox: "bg-[#071614]/80 border-teal-500/20 text-teal-300",
    dnsLabel: "text-teal-300/70",
    contingencyBadge: "bg-teal-500/10 text-teal-300 border-teal-500/20",
    badge: "bg-teal-500/15 text-teal-300 border-teal-500/30",
    glow: "from-teal-500/10 to-transparent",
    accentBtn: "bg-teal-500/15 hover:bg-teal-500/25 text-teal-300 border-teal-500/35 hover:shadow-teal-950/50",
  },
  {
    name: "rose",
    cardBg: "bg-gradient-to-br from-[#1c0c14] via-[#26101c] to-[#080d14]",
    border: "border-rose-500/25 hover:border-rose-400/50",
    shadow: "shadow-lg shadow-rose-950/30 hover:shadow-rose-900/40",
    iconBg: "bg-rose-500/15 border-rose-500/30 text-rose-400 shadow-sm shadow-rose-500/20",
    dnsBox: "bg-[#180911]/80 border-rose-500/20 text-rose-300",
    dnsLabel: "text-rose-300/70",
    contingencyBadge: "bg-rose-500/10 text-rose-300 border-rose-500/20",
    badge: "bg-rose-500/15 text-rose-300 border-rose-500/30",
    glow: "from-rose-500/10 to-transparent",
    accentBtn: "bg-rose-500/15 hover:bg-rose-500/25 text-rose-300 border-rose-500/35 hover:shadow-rose-950/50",
  }
];

interface BladeDraft {
  id?: string;
  bladeName: string;
  activeDns: string;
  contingencyDns: string;
}

interface PanelGroup {
  panelGroupId: string;
  panelName: string;
  status: ServerStatus;
  notes: string;
  ownerRole?: string;
  ownerName?: string;
  ownerId?: string;
  totalDevices: number;
  blades: ServerDocument[];
}

export default function ServersPage() {
  const { user } = useAuth();
  const [servers, setServers] = useState<ServerDocument[]>([]);

  // Modal Novo Painel (com até 3 servidores/lâminas)
  const [isAddModalOpen, setIsAddModalOpen] = useState(false);
  const [panelNameInput, setPanelNameInput] = useState("");
  const [notesInput, setNotesInput] = useState("");
  const [addBlades, setAddBlades] = useState<BladeDraft[]>([
    { bladeName: "One", activeDns: "", contingencyDns: "" }
  ]);

  // Modal Editar Painel (e suas lâminas até 3)
  const [isEditModalOpen, setIsEditModalOpen] = useState(false);
  const [editingPanelGroupId, setEditingPanelGroupId] = useState("");
  const [editPanelNameInput, setEditPanelNameInput] = useState("");
  const [editNotesInput, setEditNotesInput] = useState("");
  const [editStatusInput, setEditStatusInput] = useState<ServerStatus>("active");
  const [editBlades, setEditBlades] = useState<BladeDraft[]>([]);

  // Modal Troca em Massa de DNS (por Lâmina)
  const [isDnsModalOpen, setIsDnsModalOpen] = useState(false);
  const [selectedServer, setSelectedServer] = useState<ServerDocument | null>(null);
  const [newDnsInput, setNewDnsInput] = useState("");
  const [forceAllDevicesInput, setForceAllDevicesInput] = useState(true);
  const [dnsSuccessMsg, setDnsSuccessMsg] = useState("");

  // Modal Migração em Lote entre Servidores/Lâminas
  const [isMigrateModalOpen, setIsMigrateModalOpen] = useState(false);
  const [sourceServerId, setSourceServerId] = useState("");
  const [targetServerId, setTargetServerId] = useState("");

  const loadData = () => {
    if (!user) return;
    const s = store.getServers(user.role, user.uid);
    setServers(s);
  };

  useEffect(() => {
    loadData();
    const unsubscribe = store.subscribe(() => {
      loadData();
    });
    return () => unsubscribe();
  }, [user]);

  // Agrupa servidores por Painel (compatível 100% com servidores legados)
  const panelGroups: PanelGroup[] = useMemo(() => {
    const map = new Map<string, PanelGroup>();
    servers.forEach((srv) => {
      const groupId = srv.panelGroupId || srv.id;
      const pName = srv.panelName || srv.name;
      if (!map.has(groupId)) {
        map.set(groupId, {
          panelGroupId: groupId,
          panelName: pName,
          status: srv.status || "active",
          notes: srv.notes || "",
          ownerRole: srv.ownerRole,
          ownerName: srv.ownerName,
          ownerId: srv.ownerId,
          totalDevices: 0,
          blades: [],
        });
      }
      const group = map.get(groupId)!;
      group.blades.push(srv);
      group.totalDevices += srv.deviceCount || 0;
    });

    // Ordena as lâminas dentro de cada painel
    const list = Array.from(map.values());
    list.forEach((g) => {
      g.blades.sort((a, b) => (a.bladeOrder ?? 0) - (b.bladeOrder ?? 0));
    });
    return list;
  }, [servers]);

  // Handlers de Novo Painel
  const handleAddBladeField = () => {
    if (addBlades.length >= 3) return;
    setAddBlades([...addBlades, { bladeName: `Servidor ${addBlades.length + 1}`, activeDns: "", contingencyDns: "" }]);
  };

  const handleRemoveAddBladeField = (idx: number) => {
    if (addBlades.length <= 1) return;
    setAddBlades(addBlades.filter((_, i) => i !== idx));
  };

  const handleCreatePanel = (e: React.FormEvent) => {
    e.preventDefault();
    if (!panelNameInput.trim() || !user) return;
    try {
      store.addPanelWithBlades(panelNameInput, addBlades, notesInput, {
        uid: user.uid,
        name: user.name,
        role: user.role,
      });
      setIsAddModalOpen(false);
      setPanelNameInput("");
      setNotesInput("");
      setAddBlades([{ bladeName: "One", activeDns: "", contingencyDns: "" }]);
      loadData();
    } catch (err: any) {
      alert(err.message || "Erro ao cadastrar painel.");
    }
  };

  // Handlers de Edição de Painel
  const handleOpenEditPanel = (group: PanelGroup) => {
    setEditingPanelGroupId(group.panelGroupId);
    setEditPanelNameInput(group.panelName);
    setEditNotesInput(group.notes);
    setEditStatusInput(group.status);
    setEditBlades(
      group.blades.slice(0, 3).map((b, idx) => ({
        id: b.id,
        bladeName: b.bladeName || (group.blades.length === 1 ? "Principal" : `Servidor ${idx + 1}`),
        activeDns: b.activeDns,
        contingencyDns: b.fallbackDns?.[0] || "",
      }))
    );
    setIsEditModalOpen(true);
  };

  const handleAddEditBladeField = () => {
    if (editBlades.length >= 3) return;
    setEditBlades([...editBlades, { bladeName: `Servidor ${editBlades.length + 1}`, activeDns: "", contingencyDns: "" }]);
  };

  const handleRemoveEditBladeField = (idx: number) => {
    if (editBlades.length <= 1) return;
    setEditBlades(editBlades.filter((_, i) => i !== idx));
  };

  const handleSaveEditPanel = (e: React.FormEvent) => {
    e.preventDefault();
    if (!editingPanelGroupId || !editPanelNameInput.trim() || !user) return;
    try {
      store.updatePanelWithBlades(
        editingPanelGroupId,
        editPanelNameInput,
        editBlades,
        editNotesInput,
        editStatusInput,
        { uid: user.uid, name: user.name, role: user.role }
      );
      setIsEditModalOpen(false);
      setEditingPanelGroupId("");
      loadData();
    } catch (err: any) {
      alert(err.message || "Erro ao salvar alterações do painel.");
    }
  };

  const handleDeletePanel = (group: PanelGroup) => {
    if (
      confirm(
        `Deseja realmente excluir o painel "${group.panelName}" e suas ${group.blades.length} lâmina(s)/servidor(es)?`
      )
    ) {
      try {
        store.deletePanelGroup(group.panelGroupId);
        loadData();
      } catch (err: any) {
        alert(err.message || "Erro ao excluir painel.");
      }
    }
  };

  // Handlers de Troca Rápida de DNS (por Lâmina)
  const handleOpenDnsModal = (srv: ServerDocument) => {
    setSelectedServer(srv);
    setNewDnsInput(srv.activeDns);
    setForceAllDevicesInput(true);
    setDnsSuccessMsg("");
    setIsDnsModalOpen(true);
  };

  const handleUpdateDns = (e: React.FormEvent) => {
    e.preventDefault();
    if (!selectedServer || !newDnsInput.trim()) return;
    try {
      const result = store.updateServerDns(
        selectedServer.id,
        newDnsInput.trim(),
        undefined,
        forceAllDevicesInput
      );
      setDnsSuccessMsg(
        `DNS de "${selectedServer.name}" atualizado! ${result.updatedDevicesCount} aparelho(s) (Lista 1 e Lista 2) sincronizados automaticamente.`
      );
      loadData();
      setTimeout(() => {
        setIsDnsModalOpen(false);
      }, 1800);
    } catch (err: any) {
      alert(err.message || "Erro ao atualizar DNS");
    }
  };

  const handleMigrate = (e: React.FormEvent) => {
    e.preventDefault();
    if (!sourceServerId || !targetServerId || sourceServerId === targetServerId) {
      alert("Selecione duas lâminas/servidores diferentes para a migração.");
      return;
    }
    const count = store.migrateDevicesServer(sourceServerId, targetServerId);
    alert(`${count} telas migradas com sucesso para o novo servidor!`);
    setIsMigrateModalOpen(false);
    loadData();
  };

  const totalScreens = servers.reduce((acc, s) => acc + (s.deviceCount || 0), 0);
  const activeServersCount = servers.filter((s) => (s.status || "active") === "active").length;
  const totalContingencies = servers.reduce((acc, s) => acc + (s.fallbackDns?.filter(Boolean).length || 0), 0);

  return (
    <>
      <Navbar
        title="Painéis, Servidores & Troca de DNS"
        subtitle="Gerencie cada Painel com até 3 lâminas/servidores e rotas principal + contingência"
        onRefresh={loadData}
      />

      <main className="p-8 space-y-6 flex-1">
        {/* Banner Explicativo de Engenharia */}
        <div className="p-5 rounded-2xl bg-[#0f1724] border border-sky-800/40 flex flex-col md:flex-row items-start md:items-center justify-between gap-4">
          <div className="flex items-center gap-3.5">
            <div className="w-10 h-10 rounded-xl bg-sky-500/10 border border-sky-500/30 flex items-center justify-center text-sky-400">
              <Zap className="w-5 h-5" />
            </div>
            <div>
              <h3 className="text-sm font-bold text-white">
                Estrutura por Painel (Lâminas & Contingência Automática)
              </h3>
              <p className="text-xs text-zinc-300 max-w-2xl mt-0.5">
                Cadastre o Painel (ex: Azonix Play) com até 3 servidores/lâminas (ex: One, Best), cada um com sua DNS Principal e DNS de Contingência. Ao trocar a DNS de uma lâmina, todos os aparelhos vinculados na Lista 1 e Lista 2 atualizam em tempo real.
              </p>
            </div>
          </div>
          <div className="flex items-center gap-2 shrink-0">
            <button
              onClick={() => {
                if (servers.length >= 2) {
                  setSourceServerId(servers[0].id);
                  setTargetServerId(servers[1].id);
                  setIsMigrateModalOpen(true);
                } else {
                  alert("Cadastre ao menos 2 servidores/lâminas para usar a migração em lote.");
                }
              }}
              className="px-3.5 py-2 rounded-xl bg-zinc-900 hover:bg-zinc-800 text-zinc-200 border border-zinc-700 font-medium text-xs transition flex items-center gap-1.5"
            >
              <ArrowRightLeft className="w-3.5 h-3.5 text-sky-400" /> Migrar Telas em Lote
            </button>
            <button
              onClick={() => setIsAddModalOpen(true)}
              className="px-4 py-2 rounded-xl bg-emerald-500 hover:bg-emerald-400 text-zinc-950 font-bold text-xs tracking-tight transition flex items-center gap-1.5 shadow-lg shadow-emerald-950"
            >
              <Plus className="w-4 h-4" /> Novo Painel
            </button>
          </div>
        </div>

        {/* Métricas Resumidas */}
        <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-4">
          <div className="p-5 rounded-2xl bg-gradient-to-br from-[#0c1826] to-[#0a1017] border border-sky-500/20 hover:border-sky-500/40 transition-all duration-300 shadow-lg shadow-sky-950/20">
            <div className="flex items-center justify-between">
              <span className="text-xs font-medium text-sky-200/80">Painéis Cadastrados</span>
              <div className="w-8 h-8 rounded-lg bg-sky-500/10 border border-sky-500/30 flex items-center justify-center text-sky-400">
                <Layers className="w-4 h-4" />
              </div>
            </div>
            <p className="text-2xl font-bold text-white mt-3">{panelGroups.length}</p>
            <p className="text-[11px] text-zinc-400 mt-1">{servers.length} lâmina(s)/servidor(es) no total</p>
          </div>

          <div className="p-5 rounded-2xl bg-gradient-to-br from-[#0a1e1b] to-[#0a1017] border border-emerald-500/20 hover:border-emerald-500/40 transition-all duration-300 shadow-lg shadow-emerald-950/20">
            <div className="flex items-center justify-between">
              <span className="text-xs font-medium text-emerald-200/80">Servidores Ativos</span>
              <div className="w-8 h-8 rounded-lg bg-emerald-500/10 border border-emerald-500/30 flex items-center justify-center text-emerald-400">
                <Radio className="w-4 h-4" />
              </div>
            </div>
            <p className="text-2xl font-bold text-emerald-400 mt-3">{activeServersCount}</p>
            <p className="text-[11px] text-zinc-400 mt-1">100% operacionais na rede</p>
          </div>

          <div className="p-5 rounded-2xl bg-gradient-to-br from-[#1c160a] to-[#0a1017] border border-amber-500/20 hover:border-amber-500/40 transition-all duration-300 shadow-lg shadow-amber-950/20">
            <div className="flex items-center justify-between">
              <span className="text-xs font-medium text-amber-200/80">Telas Conectadas</span>
              <div className="w-8 h-8 rounded-lg bg-amber-500/10 border border-amber-500/30 flex items-center justify-center text-amber-400">
                <Tv className="w-4 h-4" />
              </div>
            </div>
            <p className="text-2xl font-bold text-white mt-3">{totalScreens}</p>
            <p className="text-[11px] text-zinc-400 mt-1">Vínculos em Lista 1 e Lista 2</p>
          </div>

          <div className="p-5 rounded-2xl bg-gradient-to-br from-[#091b22] to-[#0a1017] border border-cyan-500/20 hover:border-cyan-500/40 transition-all duration-300 shadow-lg shadow-cyan-950/20">
            <div className="flex items-center justify-between">
              <span className="text-xs font-medium text-cyan-200/80">DNS de Contingência</span>
              <div className="w-8 h-8 rounded-lg bg-cyan-500/10 border border-cyan-500/30 flex items-center justify-center text-cyan-400">
                <ShieldCheck className="w-4 h-4" />
              </div>
            </div>
            <p className="text-2xl font-bold text-cyan-400 mt-3">{totalContingencies}</p>
            <p className="text-[11px] text-zinc-400 mt-1">Rotas reservas prontas para failover</p>
          </div>
        </div>

        {/* Lista de Cards de Painéis */}
        {panelGroups.length === 0 ? (
          <div className="p-8 rounded-2xl bg-[#0c121a] border border-zinc-800/80 text-center space-y-3">
            <div className="w-12 h-12 rounded-xl bg-zinc-800/80 border border-zinc-700 flex items-center justify-center text-zinc-400 mx-auto">
              <Server className="w-6 h-6" />
            </div>
            <h4 className="text-sm font-bold text-white">Nenhum Painel Cadastrado</h4>
            <p className="text-xs text-zinc-400 max-w-md mx-auto">
              Cadastre seu primeiro Painel (ex: Azonix Play) com até 3 lâminas de servidores e suas DNS principal e contingência.
            </p>
            <button
              onClick={() => setIsAddModalOpen(true)}
              className="px-4 py-2 rounded-xl bg-emerald-500 hover:bg-emerald-400 text-zinc-950 font-bold text-xs tracking-tight transition inline-flex items-center gap-1.5 shadow-lg shadow-emerald-950"
            >
              <Plus className="w-4 h-4" /> Cadastrar Meu Primeiro Painel
            </button>
          </div>
        ) : (
          <div className="grid grid-cols-1 lg:grid-cols-2 xl:grid-cols-3 gap-5">
            {panelGroups.map((group, idx) => {
              const theme = SERVER_CARD_THEMES[idx % SERVER_CARD_THEMES.length];
              return (
                <div
                  key={group.panelGroupId}
                  className={`group relative overflow-hidden p-5 rounded-2xl ${theme.cardBg} border ${theme.border} ${theme.shadow} transition-all duration-300 hover:-translate-y-0.5 hover:shadow-xl flex flex-col justify-between space-y-4`}
                >
                  <div className={`absolute -top-12 -right-12 w-32 h-32 rounded-full bg-gradient-to-br ${theme.glow} blur-2xl pointer-events-none opacity-60 group-hover:opacity-100 transition-opacity duration-300`} />

                  <div className="relative z-10 space-y-4">
                    {/* Header do Painel */}
                    <div className="flex items-start justify-between gap-2">
                      <div className="flex items-center gap-2.5">
                        <div className={`w-10 h-10 rounded-xl ${theme.iconBg} flex items-center justify-center shrink-0`}>
                          <Layers className="w-5 h-5" />
                        </div>
                        <div>
                          <div className="flex items-center gap-2">
                            <span className="text-[10px] uppercase tracking-wider font-bold text-zinc-400">
                              Painel
                            </span>
                            <span className="text-[10px] px-1.5 py-0.5 rounded bg-zinc-900/80 border border-zinc-700/80 text-zinc-300 font-semibold">
                              {group.blades.length}/3 Lâminas
                            </span>
                          </div>
                          <h4 className="text-base font-extrabold text-white tracking-tight">
                            {group.panelName}
                          </h4>
                          {user?.role === "superadmin" && (
                            <span className="inline-block mt-0.5 text-[9px] bg-zinc-900/90 text-sky-400 border border-zinc-700/80 px-1.5 py-0.2 rounded font-medium">
                              {group.ownerRole === "superadmin" ? "Admin Master" : `Revenda: ${group.ownerName || group.ownerId}`}
                            </span>
                          )}
                        </div>
                      </div>
                      <span className={`flex items-center gap-1 text-[10px] ${theme.badge} px-2.5 py-0.5 rounded-full font-semibold shadow-sm shrink-0`}>
                        <Radio className="w-2.5 h-2.5 animate-pulse" /> {group.status === "maintenance" ? "Manutenção" : group.status === "inactive" ? "Inativo" : "Ativo"}
                      </span>
                    </div>

                    {group.notes && (
                      <p className="text-xs text-zinc-300 line-clamp-2">{group.notes}</p>
                    )}

                    {/* Lista das Lâminas/Servidores (1 a 3) */}
                    <div className="space-y-2.5">
                      {group.blades.map((blade, bIdx) => (
                        <div
                          key={blade.id}
                          className={`p-3 rounded-xl ${theme.dnsBox} border space-y-2 shadow-inner`}
                        >
                          <div className="flex items-center justify-between gap-2">
                            <div className="flex items-center gap-2 min-w-0">
                              <span className="text-[10px] font-bold px-1.5 py-0.5 rounded bg-black/30 text-white border border-white/10">
                                #{bIdx + 1}
                              </span>
                              <span className="text-xs font-bold text-white truncate">
                                {blade.bladeName || blade.name}
                              </span>
                              <span className="text-[10px] text-zinc-400 shrink-0">
                                ({blade.deviceCount ?? 0} telas)
                              </span>
                            </div>
                            <button
                              onClick={() => handleOpenDnsModal(blade)}
                              className={`px-2 py-1 rounded-lg ${theme.accentBtn} border text-[10px] font-bold transition flex items-center gap-1 shrink-0`}
                              title="Trocar DNS desta lâmina"
                            >
                              <Zap className="w-3 h-3" /> Trocar DNS
                            </button>
                          </div>

                          <div className="space-y-1 text-[11px]">
                            <div className="flex items-center justify-between gap-2">
                              <span className="text-[10px] font-semibold uppercase text-emerald-400 shrink-0">
                                Principal:
                              </span>
                              <span className="font-mono text-white font-semibold truncate select-all">
                                {blade.activeDns}
                              </span>
                            </div>
                            <div className="flex items-center justify-between gap-2">
                              <span className="text-[10px] font-semibold uppercase text-cyan-400/80 shrink-0">
                                Contingência:
                              </span>
                              <span className="font-mono text-zinc-300 truncate select-all">
                                {blade.fallbackDns?.[0] || <span className="text-zinc-500 italic">Não configurada</span>}
                              </span>
                            </div>
                          </div>
                        </div>
                      ))}
                    </div>
                  </div>

                  {/* Rodapé do Card do Painel */}
                  <div className="relative z-10 pt-3 border-t border-zinc-800/80 flex items-center justify-between">
                    <div className="flex items-center gap-1.5 text-xs text-zinc-300 font-medium">
                      <Tv className="w-3.5 h-3.5 text-zinc-400" />
                      <span><strong className="text-white">{group.totalDevices}</strong> telas vinculadas</span>
                    </div>

                    <div className="flex items-center gap-1.5">
                      <button
                        onClick={() => handleOpenEditPanel(group)}
                        className="px-2.5 py-1.5 rounded-lg bg-zinc-800/90 hover:bg-zinc-700 text-zinc-200 border border-zinc-700/80 text-xs font-medium transition flex items-center gap-1 shadow-sm"
                        title="Editar painel e servidores"
                      >
                        <Pencil className="w-3.5 h-3.5 text-zinc-400" /> Editar Painel
                      </button>
                      <button
                        onClick={() => handleDeletePanel(group)}
                        title="Excluir painel"
                        className="p-1.5 rounded-lg bg-zinc-800/90 hover:bg-rose-950/40 text-zinc-400 hover:text-rose-400 border border-zinc-700/80 text-xs transition shadow-sm"
                      >
                        <Trash2 className="w-3.5 h-3.5" />
                      </button>
                    </div>
                  </div>
                </div>
              );
            })}
          </div>
        )}

        {/* Modal: Troca de DNS em Massa por Lâmina */}
        {isDnsModalOpen && selectedServer && (
          <div className="fixed inset-0 z-50 bg-black/80 backdrop-blur-sm flex items-center justify-center p-2 sm:p-4 overflow-y-auto">
            <div className="w-full max-w-lg bg-[#0f1722] border border-zinc-800 rounded-2xl shadow-2xl my-auto max-h-[92vh] flex flex-col overflow-hidden">
              <div className="flex items-center justify-between border-b border-zinc-800 px-5 py-4 shrink-0 bg-[#0f1722]">
                <div className="flex items-center gap-2.5">
                  <div className="w-8 h-8 rounded-lg bg-sky-500/10 border border-sky-500/30 flex items-center justify-center text-sky-400 shrink-0">
                    <Zap className="w-4 h-4" />
                  </div>
                  <div>
                    <h3 className="text-sm font-bold text-white">
                      Trocar DNS: {selectedServer.name}
                    </h3>
                    <p className="text-[11px] text-zinc-300">
                      Afetará {selectedServer.deviceCount ?? 0} vínculo(s) em Lista 1 e Lista 2
                    </p>
                  </div>
                </div>
                <button
                  onClick={() => setIsDnsModalOpen(false)}
                  className="text-zinc-400 hover:text-white text-sm"
                >
                  ✕
                </button>
              </div>

              {dnsSuccessMsg ? (
                <div className="p-5">
                  <div className="p-4 rounded-xl bg-emerald-500/10 border border-emerald-500/30 text-emerald-400 text-xs font-medium flex items-center gap-2">
                    <CheckCircle2 className="w-5 h-5 flex-shrink-0" />
                    <span>{dnsSuccessMsg}</span>
                  </div>
                </div>
              ) : (
                <form onSubmit={handleUpdateDns} className="overflow-y-auto flex-1 p-5 space-y-4 text-xs">
                  <div>
                    <label className="block text-zinc-300 font-medium mb-1">
                      DNS Principal Atual
                    </label>
                    <input
                      type="text"
                      value={selectedServer.activeDns}
                      disabled
                      className="w-full bg-zinc-900/60 border border-zinc-800 rounded-xl px-3 py-2 text-zinc-400 font-mono"
                    />
                  </div>

                  {selectedServer.fallbackDns && selectedServer.fallbackDns.length > 0 && (
                    <div>
                      <label className="block text-zinc-300 font-medium mb-1">
                        Usar DNS de Contingência desta Lâmina:
                      </label>
                      <select
                        onChange={(e) => {
                          if (e.target.value) setNewDnsInput(e.target.value);
                        }}
                        defaultValue=""
                        className="w-full bg-zinc-900 border border-zinc-700 rounded-xl px-3 py-2 text-white font-mono text-xs focus:outline-none focus:border-sky-500"
                      >
                        <option value="">-- Selecione a contingência para promover --</option>
                        {selectedServer.fallbackDns.map((fb, idx) => (
                          <option key={idx} value={fb}>
                            Contingência {idx + 1}: {fb}
                          </option>
                        ))}
                      </select>
                    </div>
                  )}

                  <div>
                    <label className="block text-zinc-300 font-medium mb-1">
                      Novo Endereço de DNS Principal *
                    </label>
                    <input
                      type="text"
                      placeholder="http://novo-dns.servidor.com:8080"
                      value={newDnsInput}
                      onChange={(e) => setNewDnsInput(e.target.value)}
                      className="w-full bg-zinc-900 border border-zinc-700 rounded-xl px-3 py-2 text-white font-mono focus:outline-none focus:border-sky-500"
                      required
                    />
                  </div>

                  <label className="flex items-center gap-2 cursor-pointer p-3 rounded-xl bg-emerald-500/10 border border-emerald-500/20 text-emerald-300 text-[11px]">
                    <input
                      type="checkbox"
                      checked={forceAllDevicesInput}
                      onChange={(e) => setForceAllDevicesInput(e.target.checked)}
                      className="rounded bg-zinc-900 border-zinc-700 text-emerald-500 focus:ring-0"
                    />
                    <span>
                      <strong>Propagar para 100% dos aparelhos</strong> vinculados a esta lâmina (Lista 1 e Lista 2), evitando erro 404 por rotas antigas.
                    </span>
                  </label>

                  <div className="pt-3 border-t border-zinc-800 flex items-center justify-end gap-2 shrink-0 bg-[#0f1722]">
                    <button
                      type="button"
                      onClick={() => setIsDnsModalOpen(false)}
                      className="px-4 py-2 rounded-xl bg-zinc-800 hover:bg-zinc-700 text-zinc-300 font-medium transition"
                    >
                      Cancelar
                    </button>
                    <button
                      type="submit"
                      className="px-5 py-2 rounded-xl bg-sky-600 hover:bg-sky-500 text-white font-bold tracking-tight transition flex items-center gap-1.5 shadow-lg shadow-sky-950"
                    >
                      <Zap className="w-3.5 h-3.5" /> Atualizar DNS Agora
                    </button>
                  </div>
                </form>
              )}
            </div>
          </div>
        )}

        {/* Modal: Novo Painel com até 3 Lâminas/Servidores */}
        {isAddModalOpen && (
          <div className="fixed inset-0 z-50 bg-black/80 backdrop-blur-sm flex items-center justify-center p-2 sm:p-4 overflow-y-auto">
            <div className="w-full max-w-2xl bg-[#0f1722] border border-zinc-800 rounded-2xl shadow-2xl my-auto max-h-[92vh] flex flex-col overflow-hidden">
              <div className="flex items-center justify-between border-b border-zinc-800 px-5 py-4 shrink-0 bg-[#0f1722]">
                <div className="flex items-center gap-2.5">
                  <div className="w-8 h-8 rounded-lg bg-emerald-500/10 border border-emerald-500/30 flex items-center justify-center text-emerald-400 shrink-0">
                    <Layers className="w-4 h-4" />
                  </div>
                  <div>
                    <h3 className="text-sm font-bold text-white">Cadastrar Novo Painel</h3>
                    <p className="text-[11px] text-zinc-300">Adicione o nome do painel e até 3 servidores/lâminas</p>
                  </div>
                </div>
                <button
                  onClick={() => setIsAddModalOpen(false)}
                  className="text-zinc-400 hover:text-white text-sm"
                >
                  ✕
                </button>
              </div>

              <form onSubmit={handleCreatePanel} className="overflow-y-auto flex-1 p-5 space-y-4 text-xs">
                <div className="grid grid-cols-1 md:grid-cols-2 gap-3">
                  <div>
                    <label className="block text-zinc-300 font-medium mb-1">
                      Nome do Painel *
                    </label>
                    <input
                      type="text"
                      placeholder="Ex: Azonix Play"
                      value={panelNameInput}
                      onChange={(e) => setPanelNameInput(e.target.value)}
                      className="w-full bg-zinc-900 border border-zinc-700 rounded-xl px-3 py-2 text-white focus:outline-none focus:border-emerald-500"
                      required
                    />
                  </div>
                  <div>
                    <label className="block text-zinc-300 font-medium mb-1">
                      Observações Internas
                    </label>
                    <input
                      type="text"
                      placeholder="Ex: Painel principal com 3 lâminas"
                      value={notesInput}
                      onChange={(e) => setNotesInput(e.target.value)}
                      className="w-full bg-zinc-900 border border-zinc-700 rounded-xl px-3 py-2 text-white focus:outline-none focus:border-emerald-500"
                    />
                  </div>
                </div>

                <div className="flex items-center justify-between pt-2 border-t border-zinc-800">
                  <span className="font-bold text-emerald-400">
                    Servidores / Lâminas do Painel ({addBlades.length}/3)
                  </span>
                  {addBlades.length < 3 && (
                    <button
                      type="button"
                      onClick={handleAddBladeField}
                      className="px-3 py-1 rounded-lg bg-emerald-500/15 hover:bg-emerald-500/25 text-emerald-300 border border-emerald-500/30 font-semibold flex items-center gap-1 transition"
                    >
                      <Plus className="w-3.5 h-3.5" /> Adicionar Lâmina
                    </button>
                  )}
                </div>

                <div className="space-y-3">
                  {addBlades.map((blade, idx) => (
                    <div key={idx} className="p-3.5 rounded-xl bg-zinc-950/70 border border-zinc-800 space-y-3">
                      <div className="flex items-center justify-between">
                        <span className="font-bold text-white">Servidor / Lâmina #{idx + 1}</span>
                        {addBlades.length > 1 && (
                          <button
                            type="button"
                            onClick={() => handleRemoveAddBladeField(idx)}
                            className="text-rose-400 hover:text-rose-300 text-[11px] flex items-center gap-1"
                          >
                            <Trash2 className="w-3 h-3" /> Remover
                          </button>
                        )}
                      </div>

                      <div className="grid grid-cols-1 md:grid-cols-3 gap-2.5">
                        <div>
                          <label className="block text-zinc-400 mb-1">Nome da Lâmina *</label>
                          <input
                            type="text"
                            placeholder="Ex: One, Best"
                            value={blade.bladeName}
                            onChange={(e) => {
                              const copy = [...addBlades];
                              copy[idx].bladeName = e.target.value;
                              setAddBlades(copy);
                            }}
                            className="w-full bg-zinc-900 border border-zinc-700 rounded-xl px-3 py-2 text-white focus:outline-none focus:border-emerald-500"
                            required
                          />
                        </div>
                        <div>
                          <label className="block text-zinc-400 mb-1">DNS 1 (Principal) *</label>
                          <input
                            type="text"
                            placeholder="http://dns1.com:80"
                            value={blade.activeDns}
                            onChange={(e) => {
                              const copy = [...addBlades];
                              copy[idx].activeDns = e.target.value;
                              setAddBlades(copy);
                            }}
                            className="w-full bg-zinc-900 border border-zinc-700 rounded-xl px-3 py-2 text-white font-mono focus:outline-none focus:border-emerald-500"
                            required
                          />
                        </div>
                        <div>
                          <label className="block text-zinc-400 mb-1">DNS 2 (Contingência)</label>
                          <input
                            type="text"
                            placeholder="http://dns2.com:80"
                            value={blade.contingencyDns}
                            onChange={(e) => {
                              const copy = [...addBlades];
                              copy[idx].contingencyDns = e.target.value;
                              setAddBlades(copy);
                            }}
                            className="w-full bg-zinc-900 border border-zinc-700 rounded-xl px-3 py-2 text-white font-mono focus:outline-none focus:border-emerald-500"
                          />
                        </div>
                      </div>
                    </div>
                  ))}
                </div>

                <div className="pt-3 border-t border-zinc-800 flex items-center justify-end gap-2 shrink-0 bg-[#0f1722]">
                  <button
                    type="button"
                    onClick={() => setIsAddModalOpen(false)}
                    className="px-4 py-2 rounded-xl bg-zinc-800 hover:bg-zinc-700 text-zinc-300 font-medium transition"
                  >
                    Cancelar
                  </button>
                  <button
                    type="submit"
                    className="px-5 py-2 rounded-xl bg-emerald-500 hover:bg-emerald-400 text-zinc-950 font-bold tracking-tight transition shadow-lg shadow-emerald-950"
                  >
                    Salvar Painel
                  </button>
                </div>
              </form>
            </div>
          </div>
        )}

        {/* Modal: Editar Painel e Lâminas (até 3) */}
        {isEditModalOpen && (
          <div className="fixed inset-0 z-50 bg-black/80 backdrop-blur-sm flex items-center justify-center p-2 sm:p-4 overflow-y-auto">
            <div className="w-full max-w-2xl bg-[#0f1722] border border-zinc-800 rounded-2xl shadow-2xl my-auto max-h-[92vh] flex flex-col overflow-hidden">
              <div className="flex items-center justify-between border-b border-zinc-800 px-5 py-4 shrink-0 bg-[#0f1722]">
                <div className="flex items-center gap-2.5">
                  <div className="w-8 h-8 rounded-lg bg-sky-500/10 border border-sky-500/30 flex items-center justify-center text-sky-400 shrink-0">
                    <Pencil className="w-4 h-4" />
                  </div>
                  <div>
                    <h3 className="text-sm font-bold text-white">Editar Painel: {editPanelNameInput}</h3>
                    <p className="text-[11px] text-zinc-300">Configure até 3 servidores e suas respectivas DNS principal/contingência</p>
                  </div>
                </div>
                <button
                  onClick={() => setIsEditModalOpen(false)}
                  className="text-zinc-400 hover:text-white text-sm"
                >
                  ✕
                </button>
              </div>

              <form onSubmit={handleSaveEditPanel} className="overflow-y-auto flex-1 p-5 space-y-4 text-xs">
                <div className="grid grid-cols-1 md:grid-cols-3 gap-3">
                  <div>
                    <label className="block text-zinc-300 font-medium mb-1">
                      Nome do Painel *
                    </label>
                    <input
                      type="text"
                      value={editPanelNameInput}
                      onChange={(e) => setEditPanelNameInput(e.target.value)}
                      className="w-full bg-zinc-900 border border-zinc-700 rounded-xl px-3 py-2 text-white focus:outline-none focus:border-sky-500"
                      required
                    />
                  </div>
                  <div>
                    <label className="block text-zinc-300 font-medium mb-1">
                      Status Operacional
                    </label>
                    <select
                      value={editStatusInput}
                      onChange={(e) => setEditStatusInput(e.target.value as ServerStatus)}
                      className="w-full bg-zinc-900 border border-zinc-700 rounded-xl px-3 py-2 text-white focus:outline-none focus:border-sky-500"
                    >
                      <option value="active">Ativo</option>
                      <option value="maintenance">Manutenção</option>
                      <option value="inactive">Inativo</option>
                    </select>
                  </div>
                  <div>
                    <label className="block text-zinc-300 font-medium mb-1">
                      Observações
                    </label>
                    <input
                      type="text"
                      value={editNotesInput}
                      onChange={(e) => setEditNotesInput(e.target.value)}
                      className="w-full bg-zinc-900 border border-zinc-700 rounded-xl px-3 py-2 text-white focus:outline-none focus:border-sky-500"
                    />
                  </div>
                </div>

                <div className="flex items-center justify-between pt-2 border-t border-zinc-800">
                  <span className="font-bold text-sky-400">
                    Servidores / Lâminas do Painel ({editBlades.length}/3)
                  </span>
                  {editBlades.length < 3 && (
                    <button
                      type="button"
                      onClick={handleAddEditBladeField}
                      className="px-3 py-1 rounded-lg bg-sky-500/15 hover:bg-sky-500/25 text-sky-300 border border-sky-500/30 font-semibold flex items-center gap-1 transition"
                    >
                      <Plus className="w-3.5 h-3.5" /> Adicionar Lâmina
                    </button>
                  )}
                </div>

                <div className="space-y-3">
                  {editBlades.map((blade, idx) => (
                    <div key={blade.id || idx} className="p-3.5 rounded-xl bg-zinc-950/70 border border-zinc-800 space-y-3">
                      <div className="flex items-center justify-between">
                        <span className="font-bold text-white">
                          Servidor / Lâmina #{idx + 1}
                          {blade.id && <span className="ml-2 text-[10px] font-mono text-zinc-500">({blade.id})</span>}
                        </span>
                        {editBlades.length > 1 && (
                          <button
                            type="button"
                            onClick={() => handleRemoveEditBladeField(idx)}
                            className="text-rose-400 hover:text-rose-300 text-[11px] flex items-center gap-1"
                          >
                            <Trash2 className="w-3 h-3" /> Remover
                          </button>
                        )}
                      </div>

                      <div className="grid grid-cols-1 md:grid-cols-3 gap-2.5">
                        <div>
                          <label className="block text-zinc-400 mb-1">Nome da Lâmina *</label>
                          <input
                            type="text"
                            value={blade.bladeName}
                            onChange={(e) => {
                              const copy = [...editBlades];
                              copy[idx].bladeName = e.target.value;
                              setEditBlades(copy);
                            }}
                            className="w-full bg-zinc-900 border border-zinc-700 rounded-xl px-3 py-2 text-white focus:outline-none focus:border-sky-500"
                            required
                          />
                        </div>
                        <div>
                          <label className="block text-zinc-400 mb-1">DNS 1 (Principal) *</label>
                          <input
                            type="text"
                            value={blade.activeDns}
                            onChange={(e) => {
                              const copy = [...editBlades];
                              copy[idx].activeDns = e.target.value;
                              setEditBlades(copy);
                            }}
                            className="w-full bg-zinc-900 border border-zinc-700 rounded-xl px-3 py-2 text-white font-mono focus:outline-none focus:border-sky-500"
                            required
                          />
                        </div>
                        <div>
                          <label className="block text-zinc-400 mb-1">DNS 2 (Contingência)</label>
                          <input
                            type="text"
                            placeholder="http://backup.com:80"
                            value={blade.contingencyDns}
                            onChange={(e) => {
                              const copy = [...editBlades];
                              copy[idx].contingencyDns = e.target.value;
                              setEditBlades(copy);
                            }}
                            className="w-full bg-zinc-900 border border-zinc-700 rounded-xl px-3 py-2 text-white font-mono focus:outline-none focus:border-sky-500"
                          />
                        </div>
                      </div>
                    </div>
                  ))}
                </div>

                <div className="pt-3 border-t border-zinc-800 flex items-center justify-end gap-2 shrink-0 bg-[#0f1722]">
                  <button
                    type="button"
                    onClick={() => setIsEditModalOpen(false)}
                    className="px-4 py-2 rounded-xl bg-zinc-800 hover:bg-zinc-700 text-zinc-300 font-medium transition"
                  >
                    Cancelar
                  </button>
                  <button
                    type="submit"
                    className="px-5 py-2 rounded-xl bg-sky-600 hover:bg-sky-500 text-white font-bold tracking-tight transition shadow-lg shadow-sky-950"
                  >
                    Salvar Painel
                  </button>
                </div>
              </form>
            </div>
          </div>
        )}

        {/* Modal: Migrar Telas em Lote */}
        {isMigrateModalOpen && (
          <div className="fixed inset-0 z-50 bg-black/80 backdrop-blur-sm flex items-center justify-center p-2 sm:p-4 overflow-y-auto">
            <div className="w-full max-w-md bg-[#0f1722] border border-zinc-800 rounded-2xl shadow-2xl my-auto max-h-[92vh] flex flex-col overflow-hidden">
              <div className="flex items-center justify-between border-b border-zinc-800 px-5 py-4 shrink-0 bg-[#0f1722]">
                <div className="flex items-center gap-2.5">
                  <div className="w-8 h-8 rounded-lg bg-sky-500/10 border border-sky-500/30 flex items-center justify-center text-sky-400 shrink-0">
                    <ArrowRightLeft className="w-4 h-4" />
                  </div>
                  <div>
                    <h3 className="text-sm font-bold text-white">Migração de Telas em Lote</h3>
                    <p className="text-[11px] text-zinc-300">Transfira clientes entre lâminas/servidores</p>
                  </div>
                </div>
                <button
                  onClick={() => setIsMigrateModalOpen(false)}
                  className="text-zinc-400 hover:text-white text-sm"
                >
                  ✕
                </button>
              </div>

              <form onSubmit={handleMigrate} className="overflow-y-auto flex-1 p-5 space-y-4 text-xs">
                <div>
                  <label className="block text-zinc-300 font-medium mb-1">
                    Servidor / Lâmina de Origem (Mover de)
                  </label>
                  <select
                    value={sourceServerId}
                    onChange={(e) => setSourceServerId(e.target.value)}
                    className="w-full bg-zinc-900 border border-zinc-700 rounded-xl px-3 py-2 text-white focus:outline-none focus:border-sky-500"
                  >
                    {servers.map((s) => (
                      <option key={s.id} value={s.id}>
                        {s.name} ({s.deviceCount} telas)
                      </option>
                    ))}
                  </select>
                </div>

                <div>
                  <label className="block text-zinc-300 font-medium mb-1">
                    Servidor / Lâmina de Destino (Mover para)
                  </label>
                  <select
                    value={targetServerId}
                    onChange={(e) => setTargetServerId(e.target.value)}
                    className="w-full bg-zinc-900 border border-zinc-700 rounded-xl px-3 py-2 text-white focus:outline-none focus:border-sky-500"
                  >
                    {servers.map((s) => (
                      <option key={s.id} value={s.id}>
                        {s.name} ({s.deviceCount} telas)
                      </option>
                    ))}
                  </select>
                </div>

                <div className="pt-3 border-t border-zinc-800 flex items-center justify-end gap-2 shrink-0 bg-[#0f1722]">
                  <button
                    type="button"
                    onClick={() => setIsMigrateModalOpen(false)}
                    className="px-4 py-2 rounded-xl bg-zinc-800 hover:bg-zinc-700 text-zinc-300 font-medium transition"
                  >
                    Cancelar
                  </button>
                  <button
                    type="submit"
                    className="px-5 py-2 rounded-xl bg-sky-600 hover:bg-sky-500 text-white font-bold tracking-tight transition"
                  >
                    Confirmar Migração
                  </button>
                </div>
              </form>
            </div>
          </div>
        )}
      </main>
    </>
  );
}
