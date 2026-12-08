package com.vortexmax.app.data

import android.content.Context
import android.util.Log
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class PlusPlaylistAccount(
    val listIndex: Int,
    val serverId: String,
    val serverName: String,
    val serverDns: String,
    val fallbackDns: List<String> = emptyList(),
    val username: String,
    val password: String,
    val expirationDate: String
)

sealed class PlusAuthState {
    object Loading : PlusAuthState()
    data class Unregistered(val mac: String, val deviceKey: String) : PlusAuthState()
    data class Blocked(val mac: String, val reason: String) : PlusAuthState()
    data class Expired(val mac: String, val expirationDate: String) : PlusAuthState()
    data class Active(
        val mac: String,
        val serverName: String,
        val serverDns: String,
        val fallbackDns: List<String>,
        val username: String,
        val password: String,
        val expirationDate: String,
        val playlists: List<PlusPlaylistAccount>,
        val activePlaylistIndex: Int
    ) : PlusAuthState()
}

object FirebaseDeviceService {

    private val firestore by lazy { FirebaseFirestore.getInstance() }
    private val _authState = MutableStateFlow<PlusAuthState>(PlusAuthState.Loading)
    val authState: StateFlow<PlusAuthState> = _authState.asStateFlow()

    private var deviceListener: ListenerRegistration? = null
    private var serverListener: ListenerRegistration? = null
    private var listeningMac: String = ""
    private var listeningServerId: String = ""
    private var lastSnapshotSignature: String = ""
    private var latestDeviceSnap: DocumentSnapshot? = null
    @Volatile private var listenerFailed: Boolean = false
    private val resolvedServerDns = java.util.concurrent.ConcurrentHashMap<String, String>()
    private const val HEARTBEAT_PREF = "zyveron_plus_hb"
    private const val HEARTBEAT_INTERVAL_MS = 12L * 60L * 60L * 1000L // 12 horas

    fun normalizeUrl(rawUrl: String?): String {
        if (rawUrl.isNullOrBlank()) return ""
        var trimmed = rawUrl.trim().replace("\"", "").replace("'", "").trimEnd('/')
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed = "http://$trimmed"
        }
        val accidentalSuffixes = listOf("/player_api.php", "/get.php", "/xmltv.php")
        for (suffix in accidentalSuffixes) {
            val idx = trimmed.indexOf(suffix, ignoreCase = true)
            if (idx > 0) trimmed = trimmed.substring(0, idx)
        }
        return try {
            val uri = java.net.URI(trimmed)
            val scheme = (uri.scheme ?: "http").lowercase()
            val host = uri.host ?: return trimmed.trimEnd('/')
            val port = when {
                uri.port == 80 && scheme == "http" -> ""
                uri.port == 443 && scheme == "https" -> ""
                uri.port > 0 -> ":${uri.port}"
                else -> ""
            }
            "$scheme://$host$port"
        } catch (_: Exception) {
            trimmed.trimEnd('/')
        }
    }

    private fun extractDns(snapshot: DocumentSnapshot?, vararg keys: String): String {
        if (snapshot == null) return ""
        for (key in keys) {
            val v = snapshot.getString(key)?.trim()
            if (!v.isNullOrBlank()) {
                val n = normalizeUrl(v)
                if (n.isNotBlank()) return n
            }
        }
        return ""
    }

    suspend fun checkDeviceOnce(context: Context): PlusAuthState {
        val mac = DeviceIdentityHelper.getVirtualMac(context)
        val key = DeviceIdentityHelper.getDeviceKey(context)
        return try {
            val snap = firestore.collection("devices").document(mac).get().await()
            if (!snap.exists()) {
                val state = PlusAuthState.Unregistered(mac, key)
                _authState.value = state
                state
            } else {
                latestDeviceSnap = snap
                val state = parseSnapshotAndResolveServer(context, snap, mac, key)
                _authState.value = state
                state
            }
        } catch (e: Exception) {
            Log.w("FirebaseDeviceService", "Erro ao consultar Firestore: ${e.message}")
            // Se tiver sessão cacheada localmente, mantém ativa offline/resiliente
            val savedServer = SessionStore.serverUrl(context)
            val savedUser = SessionStore.username(context)
            val savedPass = SessionStore.password(context)
            if (savedServer.isNotBlank() && savedUser.isNotBlank() && savedPass.isNotBlank()) {
                val fallbackList = SessionStore.fallbackDns(context)
                val cachedPl = PlusPlaylistAccount(
                    listIndex = 1,
                    serverId = "",
                    serverName = SessionStore.serverName(context),
                    serverDns = savedServer,
                    fallbackDns = fallbackList,
                    username = savedUser,
                    password = savedPass,
                    expirationDate = SessionStore.expirationDate(context)
                )
                val state = PlusAuthState.Active(
                    mac = mac,
                    serverName = cachedPl.serverName,
                    serverDns = savedServer,
                    fallbackDns = fallbackList,
                    username = savedUser,
                    password = savedPass,
                    expirationDate = cachedPl.expirationDate,
                    playlists = listOf(cachedPl),
                    activePlaylistIndex = 0
                )
                _authState.value = state
                state
            } else {
                val state = PlusAuthState.Unregistered(mac, key)
                _authState.value = state
                state
            }
        }
    }

    fun startListening(context: Context) {
        val mac = DeviceIdentityHelper.getVirtualMac(context)
        val key = DeviceIdentityHelper.getDeviceKey(context)

        if (deviceListener != null && listeningMac == mac && !listenerFailed) {
            return
        }
        listeningMac = mac
        listenerFailed = false
        deviceListener?.remove()
        deviceListener = firestore.collection("devices").document(mac)
            .addSnapshotListener { snap, err ->
                if (err != null) {
                    Log.e("FirebaseDeviceService", "Erro listener MAC: ${err.message}")
                    listenerFailed = true
                    // Sem resposta do servidor (ex.: cota/rede): mostra MAC e chave em vez de ficar travado em "Consultando..."
                    if (_authState.value is PlusAuthState.Loading) {
                        _authState.value = PlusAuthState.Unregistered(mac, key)
                    }
                    return@addSnapshotListener
                }
                listenerFailed = false
                if (snap == null || !snap.exists()) {
                    // Snapshot vindo apenas do cache local pode estar vazio: aguarda a confirmação do servidor
                    // (evita expulsar o cliente para o login e voltar "entrando e saindo" do app)
                    if (snap != null && snap.metadata.isFromCache) {
                        if (_authState.value is PlusAuthState.Loading && SessionStore.serverUrl(context).isBlank()) {
                            _authState.value = PlusAuthState.Unregistered(mac, key)
                        }
                        return@addSnapshotListener
                    }
                    // Servidor confirmou que o aparelho não está (mais) cadastrado
                    lastSnapshotSignature = ""
                    SessionStore.clearSession(context)
                    _authState.value = PlusAuthState.Unregistered(mac, key)
                    return@addSnapshotListener
                }
                latestDeviceSnap = snap
                try {
                    processRealtimeSnapshot(context, snap, mac, key)
                } catch (t: Throwable) {
                    Log.e("FirebaseDeviceService", "Erro ao processar snapshot: ${t.message}", t)
                }
            }
    }

    private suspend fun parseSnapshotAndResolveServer(
        context: Context,
        snap: DocumentSnapshot,
        mac: String,
        key: String
    ): PlusAuthState {
        val status = snap.getString("status")?.trim() ?: "active"
        if (status == "blocked") {
            return PlusAuthState.Blocked(mac, "Acesso bloqueado pela administração.")
        }

        val playlists = buildPlaylists(snap)
        if (playlists.isEmpty()) {
            return PlusAuthState.Unregistered(mac, key)
        }

        val resolvedPlaylists = mutableListOf<PlusPlaylistAccount>()
        for (pl in playlists) {
            var updated = pl
            if (pl.serverId.isNotBlank()) {
                try {
                    val srvSnap = firestore.collection("servers").document(pl.serverId).get().await()
                    if (srvSnap.exists()) {
                        val srvName = srvSnap.getString("name")?.takeIf { it.isNotBlank() } ?: pl.serverName
                        val srvDns = extractDns(srvSnap, "activeDns", "serverDns", "dns", "url")
                        val fallbacks = ((srvSnap.get("fallbackDns") as? List<*>)
                            ?.mapNotNull { normalizeUrl(it?.toString()) }
                            ?.filter { it.isNotBlank() }) ?: emptyList()

                        updated = pl.copy(
                            serverName = srvName,
                            serverDns = if (srvDns.isNotBlank()) srvDns else pl.serverDns,
                            fallbackDns = fallbacks
                        )
                    }
                } catch (_: Exception) {}
            }
            if (updated.serverDns.isNotBlank()) {
                resolvedPlaylists.add(updated)
            }
        }

        if (resolvedPlaylists.isEmpty()) {
            return PlusAuthState.Unregistered(mac, key)
        }

        val idx = SessionStore.selectedPlaylistIndex(context).let { if (it in resolvedPlaylists.indices) it else 0 }
        val activePl = resolvedPlaylists[idx]

        if (isExpired(activePl.expirationDate)) {
            return PlusAuthState.Expired(mac, activePl.expirationDate)
        }

        val activeState = PlusAuthState.Active(
            mac = mac,
            serverName = activePl.serverName,
            serverDns = activePl.serverDns,
            fallbackDns = activePl.fallbackDns,
            username = activePl.username,
            password = activePl.password,
            expirationDate = activePl.expirationDate,
            playlists = resolvedPlaylists,
            activePlaylistIndex = idx
        )
        persistActiveToSession(context, activeState)
        // ZERO gravações automáticas no Firestore a partir da TV/celular (evita estourar cota Spark de 20k writes/dia)
        return activeState
    }

    private fun processRealtimeSnapshot(context: Context, snap: DocumentSnapshot, mac: String, key: String) {
        val status = snap.getString("status")?.trim() ?: "active"
        val playlists = buildPlaylists(snap)
        val idx = SessionStore.selectedPlaylistIndex(context).let { if (it in playlists.indices) it else 0 }
        val signature = buildString {
            append(status).append('|').append(idx).append('|')
            playlists.forEach { p ->
                append(p.serverId).append(':').append(p.serverDns).append(':').append(p.username).append(':').append(p.password).append(':').append(p.expirationDate).append('|')
            }
        }
        // Ignora snapshots disparados apenas por metadados/lastSeen para evitar loops e recargas
        if (signature == lastSnapshotSignature && _authState.value is PlusAuthState.Active) {
            return
        }
        lastSnapshotSignature = signature

        if (status == "blocked") {
            _authState.value = PlusAuthState.Blocked(mac, "Acesso bloqueado pela administração.")
            return
        }

        val validPlaylists = playlists
            .filter { it.serverDns.isNotBlank() || it.serverId.isNotBlank() }
            .map { p ->
                if (p.serverDns.isBlank() && p.serverId.isNotBlank()) p.copy(serverDns = resolvedServerDns[p.serverId].orEmpty()) else p
            }
        if (validPlaylists.isEmpty()) {
            _authState.value = PlusAuthState.Unregistered(mac, key)
            return
        }

        val safeIdx = idx.let { if (it in validPlaylists.indices) it else 0 }
        val activePl = validPlaylists[safeIdx]

        // Painel gravou apenas o serverId: resolve o DNS no cadastro do servidor antes de liberar o acesso
        if (activePl.serverDns.isBlank() && activePl.serverId.isNotBlank()) {
            lastSnapshotSignature = ""
            firestore.collection("servers").document(activePl.serverId).get()
                .addOnSuccessListener { srv ->
                    val dns = extractDns(srv, "activeDns", "serverDns", "dns", "url")
                    if (dns.isNotBlank()) {
                        resolvedServerDns[activePl.serverId] = dns
                        processRealtimeSnapshot(context, snap, mac, key)
                    }
                }
            return
        }

        if (isExpired(activePl.expirationDate)) {
            _authState.value = PlusAuthState.Expired(mac, activePl.expirationDate)
            return
        }

        val state = PlusAuthState.Active(
            mac = mac,
            serverName = activePl.serverName,
            serverDns = activePl.serverDns,
            fallbackDns = activePl.fallbackDns,
            username = activePl.username,
            password = activePl.password,
            expirationDate = activePl.expirationDate,
            playlists = validPlaylists,
            activePlaylistIndex = safeIdx
        )
        persistActiveToSession(context, state)
        _authState.value = state
        // NUNCA gravar heartbeat dentro do listener em tempo real (evita loop infinito no Firestore)

        if (activePl.serverId.isNotBlank()) {
            listenToServer(context, activePl.serverId, mac, validPlaylists, safeIdx)
        }
    }

    private fun listenToServer(
        context: Context,
        serverId: String,
        mac: String,
        playlists: List<PlusPlaylistAccount>,
        activeIdx: Int
    ) {
        if (listeningServerId == serverId && serverListener != null) return
        listeningServerId = serverId
        serverListener?.remove()

        serverListener = firestore.collection("servers").document(serverId)
            .addSnapshotListener { srvSnap, _ ->
                if (srvSnap == null || !srvSnap.exists()) return@addSnapshotListener
                val srvName = srvSnap.getString("name")?.takeIf { it.isNotBlank() }
                val srvDns = extractDns(srvSnap, "activeDns", "serverDns", "dns", "url")
                val fallbacks = ((srvSnap.get("fallbackDns") as? List<*>)
                    ?.mapNotNull { normalizeUrl(it?.toString()) }
                    ?.filter { it.isNotBlank() }) ?: emptyList()

                val cur = _authState.value
                if (cur is PlusAuthState.Active) {
                    val newDns = if (srvDns.isNotBlank()) srvDns else cur.serverDns
                    val newName = srvName ?: cur.serverName
                    val updatedList = cur.playlists.mapIndexed { i, p ->
                        if (i == activeIdx) p.copy(serverName = newName, serverDns = newDns, fallbackDns = fallbacks) else p
                    }
                    val updated = cur.copy(
                        serverName = newName,
                        serverDns = newDns,
                        fallbackDns = fallbacks,
                        playlists = updatedList
                    )
                    persistActiveToSession(context, updated)
                    _authState.value = updated
                }
            }
    }

    fun switchPlaylist(context: Context, index: Int) {
        SessionStore.saveSelectedPlaylistIndex(context, index)
        lastSnapshotSignature = ""
        listeningServerId = ""
        latestDeviceSnap?.let {
            processRealtimeSnapshot(
                context,
                it,
                DeviceIdentityHelper.getVirtualMac(context),
                DeviceIdentityHelper.getDeviceKey(context)
            )
        }
    }

    private fun buildPlaylists(snap: DocumentSnapshot): List<PlusPlaylistAccount> {
        val list = mutableListOf<PlusPlaylistAccount>()
        val u1 = snap.getString("username")?.trim() ?: ""
        val p1 = snap.getString("password")?.trim() ?: ""
        val dns1 = extractDns(snap, "serverDns", "activeDns", "dns", "url")
        val dns2 = extractDns(snap, "serverDns2", "activeDns2", "dns2", "url2")

        if (u1.isNotBlank()) {
            list.add(
                PlusPlaylistAccount(
                    listIndex = 1,
                    serverId = snap.getString("serverId")?.trim() ?: "",
                    serverName = snap.getString("serverName")?.trim()?.ifBlank { "Lista 1" } ?: "Lista 1",
                    serverDns = dns1.ifBlank { dns2 },
                    username = u1,
                    password = p1,
                    expirationDate = snap.getString("expirationDate")?.trim() ?: ""
                )
            )
        }

        val u2 = snap.getString("username2")?.trim() ?: ""
        val p2 = snap.getString("password2")?.trim() ?: ""
        if (u2.isNotBlank()) {
            list.add(
                PlusPlaylistAccount(
                    listIndex = 2,
                    serverId = snap.getString("serverId2")?.trim() ?: "",
                    serverName = snap.getString("serverName2")?.trim()?.ifBlank { "Lista 2" } ?: "Lista 2",
                    serverDns = dns2.ifBlank { dns1 },
                    username = u2,
                    password = p2,
                    expirationDate = snap.getString("expirationDate2")?.trim() ?: ""
                )
            )
        }

        return list.filter { it.serverDns.isNotBlank() || it.serverId.isNotBlank() }
    }

    private fun persistActiveToSession(context: Context, state: PlusAuthState.Active) {
        SessionStore.saveSession(
            context = context,
            serverUrl = state.serverDns,
            username = state.username,
            password = state.password,
            bearer = SessionStore.bearer(context),
            serverName = state.serverName,
            expirationDate = state.expirationDate,
            fallbackDns = state.fallbackDns
        )
    }

    // Mantido apenas como no-op seguro para preservar compatibilidade caso chamado externamente; APK não faz writes automáticos
    @Suppress("unused")
    private fun reportHeartbeatIfNeeded(context: Context, mac: String) {
        // Desativado propositalmente para manter 0 gravações automáticas por dispositivo/dia no Firestore.
    }

    fun stopListening() {
        deviceListener?.remove()
        deviceListener = null
        serverListener?.remove()
        serverListener = null
        listeningMac = ""
        listeningServerId = ""
        lastSnapshotSignature = ""
        listenerFailed = false
    }

    private fun isExpired(dateStr: String): Boolean {
        if (dateStr.isBlank()) return false
        val patterns = listOf("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'", "yyyy-MM-dd")
        for (pattern in patterns) {
            try {
                val fmt = SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                val d = fmt.parse(dateStr)
                if (d != null) return d.before(Date())
            } catch (_: Exception) {}
        }
        return false
    }
}
