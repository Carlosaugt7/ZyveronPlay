import { 
  ServerDocument, 
  ServerStatus,
  UserDocument, 
  DeviceDocument, 
  CreditLogDocument, 
  NotificationDocument,
  UserRole,
  ResellerTier,
  RESELLER_TIERS,
  RESELLER_TIER_ORDER
} from "@/types";
import { FirestoreSync } from "./firestoreSync";

// Dados Iniciais Limpos para Produção
const INITIAL_SERVERS: ServerDocument[] = [];

const INITIAL_USERS: UserDocument[] = [
  {
    uid: "usr-admin-master",
    name: "Administrador Zyveron",
    email: "admin@zyveronplay.com",
    role: "superadmin",
    parentId: null,
    credits: 99999,
    status: "active",
    createdAt: "2026-01-01T00:00:00.000Z",
    updatedAt: new Date().toISOString(),
  }
];

const INITIAL_DEVICES: DeviceDocument[] = [];
const INITIAL_LOGS: CreditLogDocument[] = [];
const INITIAL_NOTIFICATIONS: NotificationDocument[] = [];

function normalizeDnsUrl(url: string): string {
  let clean = (url || "").trim();
  if (!clean) return "";
  if (!/^https?:\/\//i.test(clean)) {
    clean = "http://" + clean;
  }
  try {
    const parsed = new URL(clean);
    let port = parsed.port ? `:${parsed.port}` : "";
    if (port === ":80" && parsed.protocol === "http:") port = "";
    if (port === ":443" && parsed.protocol === "https:") port = "";
    return `${parsed.protocol}//${parsed.hostname}${port}`;
  } catch {
    return clean.replace(/\/+$/, "");
  }
}

// Gerenciador em memória persistido no localStorage (Client-Side)
class LocalStore {
  private servers: ServerDocument[] = INITIAL_SERVERS;
  private users: UserDocument[] = INITIAL_USERS;
  private devices: DeviceDocument[] = INITIAL_DEVICES;
  private logs: CreditLogDocument[] = INITIAL_LOGS;
  private notifications: NotificationDocument[] = INITIAL_NOTIFICATIONS;
  private initialized = false;
  private listeners: Set<() => void> = new Set();
  private firestoreListening = false;

  subscribe(listener: () => void): () => void {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  }

  private notify() {
    this.listeners.forEach((fn) => {
      try { fn(); } catch (_) {}
    });
  }

  initFirestoreSync() {
    this.init();
    if (typeof window === "undefined" || this.firestoreListening) return;
    this.firestoreListening = true;

    // 1. Escuta Aparelhos (devices) do Cloud Firestore em tempo real
    FirestoreSync.subscribeToDevices((firestoreDevices) => {
      const fsMap = new Map<string, DeviceDocument>();
      firestoreDevices.forEach(d => {
        if (d.mac) fsMap.set(d.mac.trim().toUpperCase(), d);
      });

      // Mescla em memória com dados locais sem disparar writes em loop no Firestore
      this.devices.forEach(localDev => {
        const cleanMac = localDev.mac.trim().toUpperCase();
        if (!fsMap.has(cleanMac)) {
          fsMap.set(cleanMac, localDev);
        }
      });

      const merged = Array.from(fsMap.values());
      merged.sort((a, b) => new Date(b.updatedAt || b.createdAt || 0).getTime() - new Date(a.updatedAt || a.createdAt || 0).getTime());

      this.devices = merged;
      this.save();
      this.notify();
    });

    // 2. Escuta Servidores (servers) do Cloud Firestore em tempo real
    FirestoreSync.subscribeToServers((firestoreServers) => {
      const fsMap = new Map<string, ServerDocument>();
      firestoreServers.forEach(s => {
        if (s.id) fsMap.set(s.id, s);
      });

      this.servers.forEach(localSrv => {
        if (!fsMap.has(localSrv.id)) {
          fsMap.set(localSrv.id, localSrv);
        }
      });

      this.servers = Array.from(fsMap.values());
      this.save();
      this.notify();
    });

    // 3. Escuta Usuários e Revendas (users) do Cloud Firestore em tempo real
    FirestoreSync.subscribeToUsers((firestoreUsers) => {
      const fsMap = new Map<string, UserDocument>();
      firestoreUsers.forEach(u => {
        if (u.uid) {
          const isMasterAdmin =
            u.uid === "usr-admin-master" ||
            u.email?.trim().toLowerCase() === "admin@zyveronplay.com";
          if (isMasterAdmin) {
            u.role = "superadmin";
          }
          fsMap.set(u.uid, u);
        }
      });

      this.users.forEach(localUser => {
        if (!fsMap.has(localUser.uid)) {
          fsMap.set(localUser.uid, localUser);
        }
      });

      this.users = Array.from(fsMap.values());

      // Auto-reconciliação única para revendas que ativaram aparelhos antes do fix de persistência no Firestore
      const reconciledKey = "zyveron_credits_reconciled_v2";
      if (typeof window !== "undefined" && !localStorage.getItem(reconciledKey) && this.devices.length > 0) {
        this.users.forEach(u => {
          if (u.role !== "superadmin" && u.tierCredits && u.credits === u.tierCredits) {
            const directActiveDevs = this.devices.filter(d => d.resellerId === u.uid).length;
            if (directActiveDevs > 0) {
              const corrected = Math.max(0, u.tierCredits - directActiveDevs);
              if (corrected !== u.credits) {
                u.credits = corrected;
                u.updatedAt = new Date().toISOString();
                FirestoreSync.syncUserToFirestore(u);
              }
            }
          }
        });
        localStorage.setItem(reconciledKey, "true");
      }

      this.save();
      this.notify();
    });
  }

  private init() {
    if (typeof window === "undefined" || this.initialized) return;
    try {
      // Purga dados mockados da versão anterior
      const storeVersion = localStorage.getItem("zyveron_store_version");
      if (storeVersion !== "prod_v2_clean") {
        localStorage.removeItem("zyveron_servers");
        localStorage.removeItem("zyveron_users");
        localStorage.removeItem("zyveron_devices");
        localStorage.removeItem("zyveron_logs");
        localStorage.removeItem("zyveron_notifications");
        localStorage.setItem("zyveron_store_version", "prod_v2_clean");
      }

      const s = localStorage.getItem("zyveron_servers");
      if (s) this.servers = JSON.parse(s);
      const u = localStorage.getItem("zyveron_users");
      if (u) {
        this.users = JSON.parse(u);
        this.users.forEach(usr => {
          if (
            usr.uid === "usr-admin-master" ||
            usr.email?.trim().toLowerCase() === "admin@zyveronplay.com"
          ) {
            usr.role = "superadmin";
          }
        });
      }
      const d = localStorage.getItem("zyveron_devices");
      if (d) this.devices = JSON.parse(d);
      const l = localStorage.getItem("zyveron_logs");
      if (l) this.logs = JSON.parse(l);
      const n = localStorage.getItem("zyveron_notifications");
      if (n) this.notifications = JSON.parse(n);
      this.initialized = true;
    } catch {
      // Ignora erro e mantém defaults
    }
  }

  private save() {
    if (typeof window === "undefined") return;
    try {
      localStorage.setItem("zyveron_servers", JSON.stringify(this.servers));
      localStorage.setItem("zyveron_users", JSON.stringify(this.users));
      localStorage.setItem("zyveron_devices", JSON.stringify(this.devices));
      localStorage.setItem("zyveron_logs", JSON.stringify(this.logs));
      localStorage.setItem("zyveron_notifications", JSON.stringify(this.notifications));
    } catch {
      // Ignora erro
    }
  }

  // --- SERVIDORES & DNS EM MASSA (ISOLAMENTO MULTI-TENANT POR CONTA) ---
  getServers(userRole?: UserRole, userId?: string): ServerDocument[] {
    this.init();
    const withCounts = this.servers.map(s => {
      const count = this.devices.filter(d => d.serverId === s.id || d.serverId2 === s.id).length;
      return {
        ...s,
        panelGroupId: s.panelGroupId || s.id,
        panelName: s.panelName || s.name,
        bladeName: s.bladeName || "Principal",
        bladeOrder: s.bladeOrder ?? 0,
        deviceCount: count,
      };
    });

    if (!userId) {
      return withCounts;
    }

    const isSuper =
      userRole === "superadmin" ||
      userId === "usr-admin-master";

    if (isSuper) {
      // O Administrador Mestre visualiza exclusivamente os servidores pertencentes a ele
      return withCounts.filter(
        s => !s.ownerId || s.ownerId === "usr-admin-master" || s.ownerRole === "superadmin"
      );
    }

    // Isolamento estrito por conta: Revenda Master e Sub-Revenda visualizam
    // exclusivamente os servidores e DNS cadastrados por elas mesmas
    return withCounts.filter(s => s.ownerId === userId);
  }

  updateServerDns(
    serverId: string,
    newDns: string,
    fallbacks?: string[],
    forceAllDevices: boolean = true
  ): { server: ServerDocument; updatedDevicesCount: number } {
    this.init();
    const srv = this.servers.find(s => s.id === serverId);
    if (!srv) throw new Error("Servidor não encontrado.");
    const oldPrimaryDns = normalizeDnsUrl(srv.activeDns);
    const cleanDns = normalizeDnsUrl(newDns);
    srv.activeDns = cleanDns;
    if (fallbacks) {
      srv.fallbackDns = fallbacks.filter(f => f.trim()).map(normalizeDnsUrl);
    }
    srv.updatedAt = new Date().toISOString();
    this.save();
    FirestoreSync.syncServerToFirestore(srv);

    // Atualiza todos os aparelhos vinculados a esta lâmina (Lista 1 e Lista 2)
    // Quando forceAllDevices = true (padrão), garante 100% de propagação evitando erro 404 na Lista 2
    let updatedDevicesCount = 0;
    this.devices.forEach(dev => {
      let changed = false;
      if (dev.serverId === serverId) {
        const cur1 = normalizeDnsUrl(dev.serverDns || "");
        if (forceAllDevices || !cur1 || cur1 === oldPrimaryDns) {
          dev.serverDns = cleanDns;
          dev.serverName = srv.name;
          changed = true;
        }
      }
      if (dev.serverId2 === serverId) {
        const cur2 = normalizeDnsUrl(dev.serverDns2 || "");
        if (forceAllDevices || !cur2 || cur2 === oldPrimaryDns) {
          dev.serverDns2 = cleanDns;
          dev.serverName2 = srv.name;
          changed = true;
        }
      }
      if (changed) {
        dev.updatedAt = new Date().toISOString();
        FirestoreSync.syncDeviceToFirestore(dev);
        updatedDevicesCount++;
      }
    });

    if (updatedDevicesCount > 0) {
      this.save();
      this.notify();
    }

    return { server: srv, updatedDevicesCount };
  }

  updateServer(
    serverId: string,
    data: {
      name?: string;
      panelGroupId?: string;
      panelName?: string;
      bladeName?: string;
      bladeOrder?: number;
      activeDns?: string;
      fallbackDns?: string[];
      notes?: string;
      status?: ServerStatus;
    }
  ): ServerDocument {
    this.init();
    const srv = this.servers.find(s => s.id === serverId);
    if (!srv) throw new Error("Servidor não encontrado.");

    if (data.name !== undefined) srv.name = data.name.trim();
    if (data.panelGroupId !== undefined) srv.panelGroupId = data.panelGroupId;
    if (data.panelName !== undefined) srv.panelName = data.panelName.trim();
    if (data.bladeName !== undefined) srv.bladeName = data.bladeName.trim();
    if (data.bladeOrder !== undefined) srv.bladeOrder = data.bladeOrder;
    if (data.notes !== undefined) srv.notes = data.notes.trim();
    if (data.status !== undefined) srv.status = data.status;
    if (data.fallbackDns !== undefined) {
      srv.fallbackDns = data.fallbackDns.filter(f => f.trim()).map(normalizeDnsUrl);
    }

    if (data.activeDns !== undefined && data.activeDns.trim()) {
      const cleanDns = normalizeDnsUrl(data.activeDns);
      const oldPrimaryDns = normalizeDnsUrl(srv.activeDns);
      srv.activeDns = cleanDns;

      // Atualiza aparelhos vinculados (Lista 1 e Lista 2) quando a DNS primária ou nome mudam
      this.devices.forEach(dev => {
        let changed = false;
        if (dev.serverId === serverId) {
          const cur1 = normalizeDnsUrl(dev.serverDns || "");
          if (!cur1 || cur1 === oldPrimaryDns || cur1 !== cleanDns) {
            dev.serverDns = cleanDns;
            changed = true;
          }
          if (dev.serverName !== srv.name) {
            dev.serverName = srv.name;
            changed = true;
          }
        }
        if (dev.serverId2 === serverId) {
          const cur2 = normalizeDnsUrl(dev.serverDns2 || "");
          if (!cur2 || cur2 === oldPrimaryDns || cur2 !== cleanDns) {
            dev.serverDns2 = cleanDns;
            changed = true;
          }
          if (dev.serverName2 !== srv.name) {
            dev.serverName2 = srv.name;
            changed = true;
          }
        }
        if (changed) {
          dev.updatedAt = new Date().toISOString();
          FirestoreSync.syncDeviceToFirestore(dev);
        }
      });
    }

    srv.updatedAt = new Date().toISOString();
    this.save();
    FirestoreSync.syncServerToFirestore(srv);
    this.notify();
    return srv;
  }

  addServer(
    name: string,
    activeDns: string,
    fallbackDns: string[],
    notes: string = "",
    ownerUser?: { uid: string; name: string; role: UserRole },
    panelMeta?: { panelGroupId?: string; panelName?: string; bladeName?: string; bladeOrder?: number }
  ): ServerDocument {
    this.init();
    const cleanDns = normalizeDnsUrl(activeDns);
    const id = "srv-" + Math.random().toString(36).substring(2, 9);
    const newServer: ServerDocument = {
      id,
      name: name.trim(),
      panelGroupId: panelMeta?.panelGroupId || id,
      panelName: (panelMeta?.panelName || name).trim(),
      bladeName: (panelMeta?.bladeName || "Principal").trim(),
      bladeOrder: panelMeta?.bladeOrder ?? 0,
      activeDns: cleanDns,
      fallbackDns: fallbackDns.filter(f => f.trim()).map(normalizeDnsUrl),
      status: "active",
      notes: notes.trim(),
      deviceCount: 0,
      ownerId: ownerUser?.uid || "usr-admin-master",
      ownerName: ownerUser?.name || "Administrador",
      ownerRole: ownerUser?.role || "superadmin",
      createdAt: new Date().toISOString(),
      updatedAt: new Date().toISOString(),
    };
    this.servers.unshift(newServer);
    this.save();
    FirestoreSync.syncServerToFirestore(newServer);
    this.notify();
    return newServer;
  }

  addPanelWithBlades(
    panelName: string,
    blades: { bladeName: string; activeDns: string; contingencyDns?: string }[],
    notes: string = "",
    ownerUser?: { uid: string; name: string; role: UserRole }
  ): ServerDocument[] {
    this.init();
    const cleanPanelName = panelName.trim();
    const limitedBlades = blades.slice(0, 3).filter(b => b.activeDns.trim().length > 0);
    if (!cleanPanelName || limitedBlades.length === 0) {
      throw new Error("Informe o nome do painel e pelo menos 1 servidor com DNS principal.");
    }

    const panelGroupId = "pnl-" + Math.random().toString(36).substring(2, 9);
    const created: ServerDocument[] = [];

    limitedBlades.forEach((b, idx) => {
      const bName = b.bladeName.trim() || `Servidor ${idx + 1}`;
      const displayName = limitedBlades.length === 1 && bName === "Principal"
        ? cleanPanelName
        : `${cleanPanelName} • ${bName}`;
      const fallbacks = b.contingencyDns && b.contingencyDns.trim() ? [b.contingencyDns.trim()] : [];
      const srv = this.addServer(displayName, b.activeDns, fallbacks, notes, ownerUser, {
        panelGroupId,
        panelName: cleanPanelName,
        bladeName: bName,
        bladeOrder: idx,
      });
      created.push(srv);
    });

    return created;
  }

  updatePanelWithBlades(
    panelGroupId: string,
    panelName: string,
    blades: { id?: string; bladeName: string; activeDns: string; contingencyDns?: string }[],
    notes: string = "",
    status: ServerStatus = "active",
    ownerUser?: { uid: string; name: string; role: UserRole }
  ): ServerDocument[] {
    this.init();
    const cleanPanelName = panelName.trim();
    const limitedBlades = blades.slice(0, 3).filter(b => b.activeDns.trim().length > 0);
    if (!cleanPanelName || limitedBlades.length === 0) {
      throw new Error("O painel precisa ter um nome e ao menos 1 servidor válido.");
    }

    const existingBlades = this.servers.filter(s => (s.panelGroupId || s.id) === panelGroupId);
    const keptIds = new Set<string>();
    const result: ServerDocument[] = [];

    limitedBlades.forEach((b, idx) => {
      const bName = b.bladeName.trim() || `Servidor ${idx + 1}`;
      const displayName = limitedBlades.length === 1 && bName === "Principal"
        ? cleanPanelName
        : `${cleanPanelName} • ${bName}`;
      const fallbacks = b.contingencyDns && b.contingencyDns.trim() ? [b.contingencyDns.trim()] : [];

      if (b.id && existingBlades.some(eb => eb.id === b.id)) {
        keptIds.add(b.id);
        const updated = this.updateServer(b.id, {
          name: displayName,
          panelGroupId,
          panelName: cleanPanelName,
          bladeName: bName,
          bladeOrder: idx,
          activeDns: b.activeDns,
          fallbackDns: fallbacks,
          notes,
          status,
        });
        result.push(updated);
      } else {
        const refOwner = existingBlades[0]
          ? { uid: existingBlades[0].ownerId || "usr-admin-master", name: existingBlades[0].ownerName || "Administrador", role: existingBlades[0].ownerRole || "superadmin" as UserRole }
          : ownerUser;
        const created = this.addServer(displayName, b.activeDns, fallbacks, notes, refOwner, {
          panelGroupId,
          panelName: cleanPanelName,
          bladeName: bName,
          bladeOrder: idx,
        });
        if (status !== "active") {
          this.updateServer(created.id, { status });
        }
        keptIds.add(created.id);
        result.push(created);
      }
    });

    // Remove lâminas que foram excluídas da edição do painel
    existingBlades.forEach(eb => {
      if (!keptIds.has(eb.id)) {
        this.deleteServer(eb.id);
      }
    });

    return result;
  }

  deletePanelGroup(panelGroupId: string): void {
    this.init();
    const toRemove = this.servers.filter(s => (s.panelGroupId || s.id) === panelGroupId);
    toRemove.forEach(s => {
      FirestoreSync.removeServerFromFirestore(s.id);
    });
    this.servers = this.servers.filter(s => (s.panelGroupId || s.id) !== panelGroupId);
    this.save();
    this.notify();
  }

  deleteServer(serverId: string): void {
    this.init();
    this.servers = this.servers.filter(s => s.id !== serverId);
    this.save();
    FirestoreSync.removeServerFromFirestore(serverId);
    this.notify();
  }

  migrateDevicesServer(fromServerId: string, toServerId: string): number {
    this.init();
    const targetServer = this.servers.find(s => s.id === toServerId);
    if (!targetServer) throw new Error("Servidor destino não existe.");
    let count = 0;
    this.devices.forEach(dev => {
      let changed = false;
      if (dev.serverId === fromServerId) {
        dev.serverId = toServerId;
        dev.serverName = targetServer.name;
        dev.serverDns = targetServer.activeDns;
        dev.updatedAt = new Date().toISOString();
        changed = true;
      }
      if (dev.serverId2 === fromServerId) {
        dev.serverId2 = toServerId;
        dev.serverName2 = targetServer.name;
        dev.serverDns2 = targetServer.activeDns;
        dev.updatedAt = new Date().toISOString();
        changed = true;
      }
      if (changed) {
        FirestoreSync.syncDeviceToFirestore(dev);
        count++;
      }
    });
    if (count > 0) {
      this.save();
      this.notify();
    }
    return count;
  }

  // --- APARELHOS (MACS) & ATIVAÇÃO COM CRÉDITOS ---
  getDevices(userRole: UserRole, userId: string): DeviceDocument[] {
    this.init();
    const currentUser = this.users.find(u => u.uid === userId);
    const isSuper =
      userRole === "superadmin" ||
      currentUser?.role === "superadmin" ||
      currentUser?.uid === "usr-admin-master" ||
      currentUser?.email?.trim().toLowerCase() === "admin@zyveronplay.com";

    if (isSuper) {
      return [...this.devices];
    }
    // Revenda vê seus dispositivos e os dispositivos de suas sub-revendas
    const mySubUsers = this.users.filter(u => u.parentId === userId).map(u => u.uid);
    const allowedUserIds = [userId, ...mySubUsers];
    return this.devices.filter(d => allowedUserIds.includes(d.resellerId));
  }

  activateDevice(
    mac: string,
    deviceKey: string,
    serverId: string,
    username: string,
    password: string,
    months: number,
    resellerId: string,
    customNote: string = "",
    // Lista 2 (Opcional)
    serverId2?: string,
    username2?: string,
    password2?: string,
    months2?: number,
    chosenServerDns?: string,
    chosenServerDns2?: string,
    appMode: "iptv" | "music" = "iptv"
  ): DeviceDocument {
    this.init();
    const cleanMac = mac.trim().toUpperCase();
    const reseller = this.users.find(u => u.uid === resellerId);
    if (!reseller) throw new Error("Revendedor não encontrado.");

    // Checa se o revendedor tem créditos suficientes
    if (reseller.role !== "superadmin" && reseller.credits < months) {
      throw new Error(`Saldo insuficiente! Você tem ${reseller.credits} créditos e precisa de ${months}.`);
    }

    const isMusicMode = appMode === "music";
    const server = isMusicMode ? undefined : this.servers.find(s => s.id === serverId);
    const serverName = isMusicMode ? "Zyveron Music" : (server ? server.name : "Servidor Padrão");
    const serverDns = isMusicMode
      ? "https://music.loja-am.top"
      : (chosenServerDns && chosenServerDns.trim()
        ? normalizeDnsUrl(chosenServerDns)
        : (server ? normalizeDnsUrl(server.activeDns) : "http://localhost:8080"));

    // Calcula data de expiração (hoje + 30 dias * meses)
    const exp = new Date();
    exp.setDate(exp.getDate() + (30 * months));

    // Dados Lista 2 (se fornecida)
    let serverName2 = "";
    let serverDns2 = "";
    let exp2Str = "";
    if (serverId2 && username2) {
      const s2 = this.servers.find(s => s.id === serverId2);
      serverName2 = s2 ? s2.name : "Servidor 2";
      serverDns2 = chosenServerDns2 && chosenServerDns2.trim()
        ? normalizeDnsUrl(chosenServerDns2)
        : (s2 && s2.activeDns ? normalizeDnsUrl(s2.activeDns) : normalizeDnsUrl(serverDns));
      const exp2 = new Date();
      exp2.setDate(exp2.getDate() + (30 * (months2 || months)));
      exp2Str = exp2.toISOString();
    }

    // Deduz créditos
    if (reseller.role !== "superadmin") {
      reseller.credits -= months;
      reseller.updatedAt = new Date().toISOString();
      FirestoreSync.syncUserToFirestore(reseller);
    }

    // Registra log de crédito
    this.logs.unshift({
      id: "log-" + Math.random().toString(36).substring(2, 9),
      fromUserId: reseller.uid,
      fromUserName: reseller.name,
      toUserId: reseller.uid,
      toUserName: reseller.name,
      amount: -months,
      action: "activation",
      targetDeviceMac: cleanMac,
      note: `Ativação de ${months * 30} dias para o MAC ${cleanMac}`,
      timestamp: new Date().toISOString(),
    });

    // Cria ou atualiza o aparelho
    const existingIndex = this.devices.findIndex(d => d.mac === cleanMac);
    const deviceData: DeviceDocument = {
      id: cleanMac,
      mac: cleanMac,
      deviceKey: deviceKey.trim(),
      appMode,
      serverId: isMusicMode ? "zyveron-music" : serverId,
      serverName,
      serverDns,
      username: isMusicMode ? "zyveron_music" : username,
      password: isMusicMode ? "" : password,
      resellerId,
      resellerName: reseller.name,
      expirationDate: exp.toISOString(),
      status: "active",
      customNote,
      lastSeen: null,
      createdAt: new Date().toISOString(),
      updatedAt: new Date().toISOString(),
      // Lista 2
      serverId2: serverId2 || "",
      serverName2,
      serverDns2,
      username2: username2 || "",
      password2: password2 || "",
      expirationDate2: exp2Str,
    };

    if (existingIndex >= 0) {
      this.devices[existingIndex] = deviceData;
    } else {
      this.devices.unshift(deviceData);
    }

    this.save();
    FirestoreSync.syncDeviceToFirestore(deviceData);
    this.notify();
    return deviceData;
  }

  renewDevice(mac: string, months: number, actingUserId: string): DeviceDocument {
    this.init();
    const cleanMac = mac.trim().toUpperCase();
    const dev = this.devices.find(d => d.mac === cleanMac);
    if (!dev) throw new Error("Dispositivo não encontrado.");

    const actingUser = this.users.find(u => u.uid === actingUserId);
    if (!actingUser) throw new Error("Usuário não autorizado.");

    if (actingUser.role !== "superadmin" && actingUser.credits < months) {
      throw new Error(`Saldo insuficiente! Você tem ${actingUser.credits} créditos e precisa de ${months}.`);
    }

    // Deduz créditos
    if (actingUser.role !== "superadmin") {
      actingUser.credits -= months;
      actingUser.updatedAt = new Date().toISOString();
      FirestoreSync.syncUserToFirestore(actingUser);
    }

    // Calcula nova data: se já estiver vencido, começa de hoje; se ainda ativo, adiciona aos dias restantes
    const currentExp = new Date(dev.expirationDate);
    const now = new Date();
    const baseDate = currentExp > now ? currentExp : now;
    baseDate.setDate(baseDate.getDate() + (30 * months));

    dev.expirationDate = baseDate.toISOString();
    dev.status = "active";
    dev.updatedAt = new Date().toISOString();

    // Log de auditoria
    this.logs.unshift({
      id: "log-" + Math.random().toString(36).substring(2, 9),
      fromUserId: actingUser.uid,
      fromUserName: actingUser.name,
      toUserId: actingUser.uid,
      toUserName: actingUser.name,
      amount: -months,
      action: "renewal",
      targetDeviceMac: cleanMac,
      note: `Renovação de +${months * 30} dias para o MAC ${cleanMac}`,
      timestamp: new Date().toISOString(),
    });

    this.save();
    FirestoreSync.syncDeviceToFirestore(dev);
    this.notify();
    return dev;
  }

  toggleDeviceStatus(mac: string): DeviceDocument {
    this.init();
    const dev = this.devices.find(d => d.mac === mac);
    if (!dev) throw new Error("Aparelho não encontrado.");
    dev.status = dev.status === "active" ? "blocked" : "active";
    dev.updatedAt = new Date().toISOString();
    this.save();
    FirestoreSync.updateDeviceStatus(dev.mac, dev.status);
    return dev;
  }

  updateDevice(
    oldMac: string,
    newMac: string,
    newDeviceKey: string,
    newExpirationDate: string,
    newServerId?: string,
    newServerName?: string,
    newServerDns?: string,
    newUsername?: string,
    newPassword?: string,
    newServerId2?: string,
    newServerName2?: string,
    newServerDns2?: string,
    newUsername2?: string,
    newPassword2?: string,
    newExpirationDate2?: string,
    newCustomNote?: string
  ): DeviceDocument {
    this.init();
    const cleanOldMac = oldMac.trim().toUpperCase();
    const cleanNewMac = newMac.trim().toUpperCase();
    const devIndex = this.devices.findIndex(d => d.mac.trim().toUpperCase() === cleanOldMac);
    if (devIndex === -1) throw new Error(`Aparelho não encontrado para o MAC ${cleanOldMac}.`);

    const dev = { ...this.devices[devIndex] };

    // Se o endereço MAC foi alterado, remove o documento antigo do Firestore
    if (cleanNewMac !== cleanOldMac) {
      const exists = this.devices.some(d => d.mac.trim().toUpperCase() === cleanNewMac && d.mac.trim().toUpperCase() !== cleanOldMac);
      if (exists) throw new Error(`Já existe outro aparelho cadastrado com o MAC ${cleanNewMac}`);
      FirestoreSync.removeDeviceFromFirestore(cleanOldMac);
    }

    const isExpired = new Date(newExpirationDate) < new Date();
    const updatedStatus = dev.status === "blocked" ? "blocked" : (isExpired ? "expired" : "active");

    dev.id = cleanNewMac;
    dev.mac = cleanNewMac;
    dev.deviceKey = newDeviceKey.trim();
    dev.expirationDate = new Date(newExpirationDate).toISOString();
    dev.status = updatedStatus;
    dev.updatedAt = new Date().toISOString();

    if (newCustomNote !== undefined) {
      dev.customNote = newCustomNote.trim();
    }

    if (newServerId !== undefined && newServerId.trim() !== "") {
      dev.serverId = newServerId;
    }
    if (newServerName !== undefined && newServerName.trim() !== "") {
      dev.serverName = newServerName;
    }
    if (newServerDns !== undefined && newServerDns.trim() !== "") {
      dev.serverDns = normalizeDnsUrl(newServerDns);
    }
    if (newUsername !== undefined && newUsername.trim() !== "") {
      dev.username = newUsername.trim();
    }
    if (newPassword !== undefined && newPassword.trim() !== "") {
      dev.password = newPassword.trim();
    }

    // Lista 2
    if (newServerId2 !== undefined) {
      dev.serverId2 = newServerId2;
    }
    if (newServerName2 !== undefined) {
      dev.serverName2 = newServerName2;
    }
    if (newServerDns2 !== undefined) {
      const clean2 = newServerDns2 ? normalizeDnsUrl(newServerDns2) : "";
      dev.serverDns2 = clean2 || dev.serverDns2 || dev.serverDns || "";
    }
    if (newUsername2 !== undefined) {
      dev.username2 = newUsername2.trim();
    }
    if (newPassword2 !== undefined) {
      dev.password2 = newPassword2.trim();
    }
    if (newExpirationDate2 !== undefined) {
      dev.expirationDate2 = newExpirationDate2 ? new Date(newExpirationDate2).toISOString() : "";
    }

    this.devices[devIndex] = dev;
    this.save();
    FirestoreSync.syncDeviceToFirestore(dev);
    this.notify();
    return dev;
  }

  deleteDevice(mac: string) {
    this.init();
    this.devices = this.devices.filter(d => d.mac !== mac);
    this.save();
    FirestoreSync.removeDeviceFromFirestore(mac);
    this.notify();
  }

  // --- REVENDAS & CRÉDITOS ---
  getUsers(userRole: UserRole, userId: string): UserDocument[] {
    this.init();
    const currentUser = this.users.find(u => u.uid === userId);
    const isSuper =
      userRole === "superadmin" ||
      currentUser?.role === "superadmin" ||
      currentUser?.uid === "usr-admin-master" ||
      currentUser?.email?.trim().toLowerCase() === "admin@zyveronplay.com";

    if (isSuper) {
      return [...this.users];
    }
    // Revenda vê apenas suas sub-revendas
    return this.users.filter(u => u.parentId === userId);
  }

  transferCredits(fromUserId: string, toUserId: string, amount: number, note: string) {
    this.init();
    if (amount <= 0) throw new Error("Quantidade deve ser maior que zero.");
    const fromUser = this.users.find(u => u.uid === fromUserId);
    const toUser = this.users.find(u => u.uid === toUserId);
    if (!fromUser || !toUser) throw new Error("Usuários não encontrados.");

    if (fromUser.role !== "superadmin" && fromUser.credits < amount) {
      throw new Error(`Saldo insuficiente! Saldo atual: ${fromUser.credits}.`);
    }

    if (fromUser.role !== "superadmin") {
      fromUser.credits -= amount;
      fromUser.updatedAt = new Date().toISOString();
      FirestoreSync.syncUserToFirestore(fromUser);
    }
    toUser.credits += amount;
    toUser.updatedAt = new Date().toISOString();
    FirestoreSync.syncUserToFirestore(toUser);

    this.logs.unshift({
      id: "log-" + Math.random().toString(36).substring(2, 9),
      fromUserId: fromUser.uid,
      fromUserName: fromUser.name,
      toUserId: toUser.uid,
      toUserName: toUser.name,
      amount,
      action: "transfer",
      note: note || `Transferência de ${amount} créditos`,
      timestamp: new Date().toISOString(),
    });

    this.save();
    this.notify();
  }

  async createReseller(
    name: string,
    email: string,
    role: UserRole = "reseller",
    parentId: string,
    tier: ResellerTier = "iniciante",
    password?: string
  ): Promise<UserDocument> {
    this.init();
    const cleanEmail = email.trim().toLowerCase();
    const existing = this.users.find(u => u.email.toLowerCase() === cleanEmail);
    if (existing) {
      throw new Error(`Já existe uma revenda cadastrada com o e-mail "${cleanEmail}".`);
    }

    const parent = this.users.find(u => u.uid === parentId);
    if (!parent) throw new Error("Usuário pai não encontrado.");

    const tierConfig = RESELLER_TIERS[tier] || RESELLER_TIERS.iniciante;
    const tierCredits = tierConfig.credits;

    // Trava Hierárquica: Uma revenda só pode criar sub-revendas com modo <= ao seu próprio modo
    if (parent.role === "reseller") {
      const parentTier = parent.tier || "iniciante";
      const parentTierIdx = RESELLER_TIER_ORDER.indexOf(parentTier);
      const childTierIdx = RESELLER_TIER_ORDER.indexOf(tier);
      if (childTierIdx > parentTierIdx) {
        throw new Error(
          `Limite hierárquico: Sua conta está no modo "${RESELLER_TIERS[parentTier]?.name || parentTier}" e não pode cadastrar uma conta com modo superior ("${tierConfig.name}").`
        );
      }
    }

    if (parent.role !== "superadmin" && parent.credits < tierCredits) {
      throw new Error(`Saldo insuficiente para ativar o modo ${tierConfig.name} (${tierCredits} créditos). Saldo atual: ${parent.credits}.`);
    }

    if (parent.role !== "superadmin" && tierCredits > 0) {
      parent.credits -= tierCredits;
      parent.updatedAt = new Date().toISOString();
      FirestoreSync.syncUserToFirestore(parent);
    }

    // Hash da senha se fornecida
    let passwordHash = '';
    if (password && password.trim() !== '') {
      try {
        // Importa dinamicamente para evitar erro no servidor
        const { hashPassword } = await import('./auth');
        passwordHash = await hashPassword(password.trim());
      } catch (err) {
        console.error('[Store] Erro ao fazer hash da senha:', err);
        passwordHash = password.trim();
      }
    }

    // Validade de 30 dias para o ciclo
    const cycleExpiresAt = new Date(Date.now() + 30 * 24 * 60 * 60 * 1000).toISOString();

    const newUser: UserDocument = {
      uid: "usr-" + Math.random().toString(36).substring(2, 9),
      name: name.trim(),
      email: cleanEmail,
      password: passwordHash,
      passwordVersion: passwordHash && passwordHash.startsWith('$2') ? 2 : undefined,
      role,
      tier,
      tierCredits,
      cycleExpiresAt,
      parentId,
      credits: tierCredits,
      status: "active",
      createdAt: new Date().toISOString(),
      updatedAt: new Date().toISOString(),
    };

    this.users.push(newUser);

    if (tierCredits > 0) {
      this.logs.unshift({
        id: "log-" + Math.random().toString(36).substring(2, 9),
        fromUserId: parent.uid,
        fromUserName: parent.name,
        toUserId: newUser.uid,
        toUserName: newUser.name,
        amount: tierCredits,
        action: "transfer",
        tier,
        note: `Ativação do modo "${tierConfig.name}" com cota de ${tierCredits} créditos (Ciclo 30 dias)`,
        timestamp: new Date().toISOString(),
      });
    }

    this.save();
    FirestoreSync.syncUserToFirestore(newUser);
    this.notify();
    return newUser;
  }

  renewResellerTier(resellerUid: string, executorUid: string): UserDocument {
    this.init();
    const reseller = this.users.find(u => u.uid === resellerUid);
    if (!reseller) throw new Error("Revenda não encontrada.");

    const executor = this.users.find(u => u.uid === executorUid);
    if (!executor) throw new Error("Executor não encontrado.");

    const tier = reseller.tier || "iniciante";
    const tierConfig = RESELLER_TIERS[tier] || RESELLER_TIERS.iniciante;
    const targetQuota = tierConfig.credits;
    const currentCredits = reseller.credits || 0;

    // Opção A: Padrão Franquia - restaura exatamente para o teto da cota
    const creditsToInject = Math.max(0, targetQuota - currentCredits);

    if (executor.role !== "superadmin" && creditsToInject > 0) {
      if (executor.credits < creditsToInject) {
        throw new Error(
          `Saldo insuficiente para renovar a franquia da revenda. Necessário: ${creditsToInject} créditos, seu saldo: ${executor.credits}.`
        );
      }
      executor.credits -= creditsToInject;
      executor.updatedAt = new Date().toISOString();
      FirestoreSync.syncUserToFirestore(executor);
    }

    // Restaura para a cota da franquia
    reseller.credits = targetQuota;
    reseller.tier = tier;
    reseller.tierCredits = targetQuota;

    // Prorroga o ciclo de 30 dias a partir de agora (ou soma 30 dias se ainda não tiver vencido)
    const now = Date.now();
    const currentExp = reseller.cycleExpiresAt ? new Date(reseller.cycleExpiresAt).getTime() : 0;
    const baseTime = currentExp > now ? currentExp : now;
    reseller.cycleExpiresAt = new Date(baseTime + 30 * 24 * 60 * 60 * 1000).toISOString();
    reseller.updatedAt = new Date().toISOString();

    // Log de auditoria
    this.logs.unshift({
      id: "log-" + Math.random().toString(36).substring(2, 9),
      fromUserId: executor.uid,
      fromUserName: executor.name,
      toUserId: reseller.uid,
      toUserName: reseller.name,
      amount: creditsToInject,
      action: "cycle_renewal",
      tier,
      note: `Renovação de Modo Franquia (${tierConfig.name}): saldo restaurado para ${targetQuota} créditos (+30 dias de validade)`,
      timestamp: new Date().toISOString(),
    });

    this.save();
    FirestoreSync.syncUserToFirestore(reseller);
    this.notify();
    return reseller;
  }

  migrateResellerTier(resellerUid: string, newTier: ResellerTier, executorUid: string): UserDocument {
    this.init();
    const reseller = this.users.find(u => u.uid === resellerUid);
    if (!reseller) throw new Error("Revenda não encontrada.");

    const executor = this.users.find(u => u.uid === executorUid);
    if (!executor) throw new Error("Executor não encontrado.");

    const oldTier = reseller.tier || "iniciante";
    const oldConfig = RESELLER_TIERS[oldTier] || RESELLER_TIERS.iniciante;
    const newConfig = RESELLER_TIERS[newTier];
    if (!newConfig) throw new Error("Novo modo inválido.");

    // Trava Hierárquica se executor for revenda
    if (executor.role === "reseller") {
      const execTier = executor.tier || "iniciante";
      const execTierIdx = RESELLER_TIER_ORDER.indexOf(execTier);
      const newTierIdx = RESELLER_TIER_ORDER.indexOf(newTier);
      if (newTierIdx > execTierIdx) {
        throw new Error(
          `Limite hierárquico: Seu modo atual é "${RESELLER_TIERS[execTier]?.name || execTier}" e você não pode promover uma sub-revenda para "${newConfig.name}".`
        );
      }
    }

    const currentCredits = reseller.credits || 0;
    const creditsToInject = Math.max(0, newConfig.credits - currentCredits);

    if (executor.role !== "superadmin" && creditsToInject > 0) {
      if (executor.credits < creditsToInject) {
        throw new Error(
          `Saldo insuficiente para upgrade de modo. Necessário: ${creditsToInject} créditos, seu saldo: ${executor.credits}.`
        );
      }
      executor.credits -= creditsToInject;
      executor.updatedAt = new Date().toISOString();
      FirestoreSync.syncUserToFirestore(executor);
    }

    reseller.tier = newTier;
    reseller.tierCredits = newConfig.credits;
    reseller.credits = newConfig.credits;
    reseller.cycleExpiresAt = new Date(Date.now() + 30 * 24 * 60 * 60 * 1000).toISOString();
    reseller.updatedAt = new Date().toISOString();

    this.logs.unshift({
      id: "log-" + Math.random().toString(36).substring(2, 9),
      fromUserId: executor.uid,
      fromUserName: executor.name,
      toUserId: reseller.uid,
      toUserName: reseller.name,
      amount: creditsToInject,
      action: "tier_migration",
      tier: newTier,
      note: `Migração de Modo: ${oldConfig.name} -> ${newConfig.name} (Cota ajustada para ${newConfig.credits} créditos, ciclo renovado por 30 dias)`,
      timestamp: new Date().toISOString(),
    });

    this.save();
    FirestoreSync.syncUserToFirestore(reseller);
    this.notify();
    return reseller;
  }

  updateReseller(
    uid: string,
    data: {
      name?: string;
      email?: string;
      password?: string;
      role?: UserRole;
      tier?: ResellerTier;
      tierCredits?: number;
      cycleExpiresAt?: string | null;
      credits?: number;
      status?: "active" | "blocked";
    }
  ): UserDocument {
    this.init();
    const userIndex = this.users.findIndex(u => u.uid === uid);
    if (userIndex === -1) throw new Error("Revenda não encontrada.");

    const existing = this.users[userIndex];

    if (data.email && data.email.trim().toLowerCase() !== existing.email.toLowerCase()) {
      const emailConflict = this.users.some(
        u => u.uid !== uid && u.email.toLowerCase() === data.email!.trim().toLowerCase()
      );
      if (emailConflict) {
        throw new Error(`Já existe outra conta com o e-mail "${data.email}".`);
      }
      existing.email = data.email.trim().toLowerCase();
    }

    if (data.name !== undefined && data.name.trim()) {
      existing.name = data.name.trim();
    }

    if (data.password !== undefined) {
      existing.password = data.password.trim();
    }

    if (data.role !== undefined) {
      existing.role = data.role;
    }

    if (data.tier !== undefined) {
      existing.tier = data.tier;
      existing.tierCredits = RESELLER_TIERS[data.tier]?.credits || existing.tierCredits || 10;
    }

    if (data.tierCredits !== undefined) {
      existing.tierCredits = data.tierCredits;
    }

    if (data.cycleExpiresAt !== undefined) {
      existing.cycleExpiresAt = data.cycleExpiresAt;
    }

    if (data.credits !== undefined && !isNaN(data.credits)) {
      existing.credits = Math.max(0, data.credits);
    }

    if (data.status !== undefined) {
      existing.status = data.status;
    }

    existing.updatedAt = new Date().toISOString();
    this.users[userIndex] = existing;
    this.save();
    FirestoreSync.syncUserToFirestore(existing);
    this.notify();
    return existing;
  }

  updateUser(user: UserDocument): UserDocument {
    this.init();
    const userIndex = this.users.findIndex(u => u.uid === user.uid);
    if (userIndex !== -1) {
      user.updatedAt = new Date().toISOString();
      this.users[userIndex] = { ...user };
      this.save();
      FirestoreSync.syncUserToFirestore(user);
      this.notify();
    }
    return user;
  }

  toggleResellerStatus(uid: string): UserDocument {
    this.init();
    const user = this.users.find(u => u.uid === uid);
    if (!user) throw new Error("Revenda não encontrada.");
    user.status = user.status === "active" ? "blocked" : "active";
    user.updatedAt = new Date().toISOString();
    this.save();
    FirestoreSync.syncUserToFirestore(user);
    this.notify();
    return user;
  }

  deleteReseller(uid: string): void {
    this.init();
    this.users = this.users.filter(u => u.uid !== uid);
    this.save();
    FirestoreSync.deleteUserFromFirestore(uid);
    this.notify();
  }

  getResellerStats(uid: string): {
    activeDevices: number;
    totalDevices: number;
    expiredDevices: number;
    blockedDevices: number;
    directActiveDevices: number;
    subActiveDevices: number;
    subTotalDevices: number;
    subResellersCount: number;
  } {
    this.init();
    const now = new Date();
    
    // Identifica sub-revendas deste revendedor
    const subResellers = this.users.filter(u => u.parentId === uid);
    const subUids = subResellers.map(u => u.uid);

    let directActive = 0;
    let directExpired = 0;
    let directBlocked = 0;
    let directTotal = 0;

    let subActive = 0;
    let subExpired = 0;
    let subBlocked = 0;
    let subTotal = 0;

    this.devices.forEach(d => {
      const isExpired = new Date(d.expirationDate) < now || d.status === "expired";
      const isBlocked = d.status === "blocked";

      if (d.resellerId === uid) {
        directTotal++;
        if (isBlocked) directBlocked++;
        else if (isExpired) directExpired++;
        else directActive++;
      } else if (subUids.includes(d.resellerId)) {
        subTotal++;
        if (isBlocked) subBlocked++;
        else if (isExpired) subExpired++;
        else subActive++;
      }
    });

    return {
      activeDevices: directActive + subActive,
      totalDevices: directTotal + subTotal,
      expiredDevices: directExpired + subExpired,
      blockedDevices: directBlocked + subBlocked,
      directActiveDevices: directActive,
      subActiveDevices: subActive,
      subTotalDevices: subTotal,
      subResellersCount: subResellers.length
    };
  }

  getCreditLogs(userRole?: UserRole, userId?: string): CreditLogDocument[] {
    this.init();
    if (!userRole || userRole === "superadmin" || userId === "usr-admin-master") {
      return [...this.logs];
    }
    // Revenda e Sub-revenda visualizam apenas transações onde foram origem ou destino
    return this.logs.filter(l => l.fromUserId === userId || l.toUserId === userId);
  }

  // --- MENSAGENS PARA A TV ---
  getNotifications(): NotificationDocument[] {
    this.init();
    return [...this.notifications];
  }

  sendNotification(
    targetType: "all" | "reseller" | "device" | "server",
    targetId: string,
    title: string,
    message: string,
    hoursDuration: number = 24,
    targetName?: string
  ): NotificationDocument {
    this.init();
    const exp = new Date();
    exp.setHours(exp.getHours() + hoursDuration);

    const newNotif: NotificationDocument = {
      id: "notif-" + Math.random().toString(36).substring(2, 9),
      targetType,
      targetId,
      targetName: targetName || "",
      title,
      message,
      active: true,
      createdAt: new Date().toISOString(),
      expiresAt: exp.toISOString(),
    };

    this.notifications.unshift(newNotif);
    this.save();
    FirestoreSync.syncNotificationToFirestore(newNotif);
    this.notify();
    return newNotif;
  }

  deleteNotification(id: string) {
    this.init();
    this.notifications = this.notifications.filter(n => n.id !== id);
    this.save();
    FirestoreSync.deleteNotificationFromFirestore(id);
  }
}

export const store = new LocalStore();

