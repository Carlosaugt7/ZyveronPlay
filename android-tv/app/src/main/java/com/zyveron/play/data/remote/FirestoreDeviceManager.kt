package com.zyveron.play.data.remote

import android.content.Context
import android.util.Log
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Source
import com.zyveron.play.util.DeviceIdentityHelper
import com.zyveron.play.util.NetworkSecurityHelper
import com.zyveron.play.util.UrlHelper
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

data class PlaylistAccount(
    val listIndex: Int, // 1 ou 2
    val serverId: String = "",
    val serverName: String,
    val serverDns: String,
    val username: String,
    val password: String,
    val expirationDate: String
)

data class DeviceSnapshotSignature(
    val status: String,
    val expDate: String,
    val serverId: String,
    val serverDns: String,
    val username: String,
    val password: String,
    val serverId2: String,
    val serverDns2: String,
    val username2: String,
    val password2: String,
    val expDate2: String,
    val selectedPlaylistIndex: Int
)

sealed class DeviceAuthState {
    object Loading : DeviceAuthState()
    data class Unregistered(val mac: String, val deviceKey: String) : DeviceAuthState()
    data class Blocked(val reason: String) : DeviceAuthState()
    data class Expired(val expirationDate: String) : DeviceAuthState()
    data class Active(
        val mac: String,
        val serverName: String = "Zyveron Server",
        val serverDns: String,
        val fallbackDns: List<String> = emptyList(),
        val username: String,
        val password: String,
        val expirationDate: String,
        val playlists: List<PlaylistAccount> = emptyList(),
        val activePlaylistIndex: Int = 0
    ) : DeviceAuthState()
}

data class TvBroadcastMessage(
    val id: String,
    val title: String,
    val message: String
)

private data class RawDevicePayload(
    val status: String,
    val expDateStr: String,
    val serverId: String,
    val serverName: String,
    val rawServerDns: String,
    val username: String,
    val password: String,
    val serverId2: String,
    val serverName2: String,
    val rawServerDns2: String,
    val username2: String,
    val password2: String,
    val expDateStr2: String,
    val resellerId: String
)

private data class ResolvedServerInfo(
    val name: String,
    val activeDns: String,
    val fallbackDns: List<String>
)

class FirestoreDeviceManager(private val context: Context) {

    companion object {
        private const val TAG = "FirestoreDeviceManager"
        private const val FIREBASE_PROJECT_ID = "zyveronplay"
        private const val FIREBASE_WEB_API_KEY = "AIzaSyD_keI8HrRiu2zmXXi0JybhBFBu7xn8cbw"
        private const val MIN_VALID_CLOCK_MS = 1704067200000L // 2024-01-01
        private const val MAX_VALID_CLOCK_MS = 2082758400000L // 2036-01-01
    }

    private val firestore = FirebaseFirestore.getInstance()
    private val restHttp by lazy {
        NetworkSecurityHelper.createUnsafeOkHttpClient(connectTimeoutSec = 12, readTimeoutSec = 15)
    }
    private val scope = CoroutineScope(Dispatchers.IO + CoroutineExceptionHandler { _, err ->
        Log.e(TAG, "Erro no escopo coroutines", err)
    })

    private val prefs = context.getSharedPreferences("zyveron_playlists", Context.MODE_PRIVATE)
    private var selectedPlaylistIndex = prefs.getInt("selected_playlist_idx", 0)
    private var latestPayload: RawDevicePayload? = null

    private val _authState = MutableStateFlow<DeviceAuthState>(DeviceAuthState.Loading)
    val authState: StateFlow<DeviceAuthState> = _authState.asStateFlow()

    private val _activeBroadcast = MutableStateFlow<TvBroadcastMessage?>(null)
    val activeBroadcast: StateFlow<TvBroadcastMessage?> = _activeBroadcast.asStateFlow()

    private var deviceListener: ListenerRegistration? = null
    private var serverListener: ListenerRegistration? = null
    private var notificationsListener: ListenerRegistration? = null

    @Volatile private var listenerFailed = false
    @Volatile private var isFallbackRunning = false
    @Volatile private var lastFallbackAttemptMs = 0L
    @Volatile private var consecutiveFallbackErrors = 0
    private var currentServerId: String = ""
    private var currentServerId2: String = ""
    private var currentResellerId: String = ""
    private var lastProcessedSignature: DeviceSnapshotSignature? = null
    private var listeningServerId: String = ""
    private val resolvedServersCache = ConcurrentHashMap<String, ResolvedServerInfo>()

    val virtualMac: String = DeviceIdentityHelper.getVirtualMac(context).trim().uppercase(Locale.US)
    val deviceKey: String = DeviceIdentityHelper.getDeviceKey(context).trim()

    fun switchPlaylist(index: Int) {
        selectedPlaylistIndex = index
        prefs.edit().putInt("selected_playlist_idx", index).apply()
        lastProcessedSignature = null
        listeningServerId = ""
        latestPayload?.let { processPayload(it) } ?: checkStatusNow()
    }

    fun reportWorkingDns(workingDns: String) {
        val clean = UrlHelper.normalizeUrl(workingDns)
        if (clean.isBlank()) return
        val current = _authState.value
        if (current is DeviceAuthState.Active && current.serverDns != clean) {
            val updatedPlaylists = current.playlists.mapIndexed { idx, pl ->
                if (idx == current.activePlaylistIndex) pl.copy(serverDns = clean) else pl
            }
            val updated = current.copy(serverDns = clean, playlists = updatedPlaylists)
            saveCachedActiveState(updated)
            _authState.value = updated
            Log.d(TAG, "Failover aplicado para DNS operacional: $clean")
        }
    }

    fun startListening() {
        Log.d(TAG, "Iniciando monitoramento para MAC: $virtualMac")
        loadCachedActiveState()
        attachDeviceListener()
        listenToBroadcastMessages()

        // Watchdog de boot para Mi Stick TV / Android TVs onde o canal gRPC do Firestore pode travar silenciosamente
        scope.launch {
            delay(3500L)
            if (_authState.value is DeviceAuthState.Loading || listenerFailed) {
                Log.w(TAG, "gRPC ainda sem resposta após 3.5s; acionando consulta direta de contingência.")
                checkStatusNow()
            }
        }
    }

    fun ensureListening() {
        if (deviceListener == null || listenerFailed) {
            attachDeviceListener()
        }
        if (_authState.value !is DeviceAuthState.Active) {
            checkStatusNow()
        }
    }

    private fun attachDeviceListener() {
        deviceListener?.remove()
        listenerFailed = false
        deviceListener = firestore.collection("devices").document(virtualMac)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.e(TAG, "Erro ao ouvir dispositivo via gRPC: ${error.message}", error)
                    listenerFailed = true
                    scope.launch { fetchAndProcessViaFallback(force = false) }
                    return@addSnapshotListener
                }

                listenerFailed = false
                if (snapshot == null || !snapshot.exists()) {
                    // Snapshot inicial vindo apenas do cache local offline pode estar vazio antes do servidor responder
                    if (snapshot != null && snapshot.metadata.isFromCache) {
                        scope.launch {
                            delay(2200L)
                            if (_authState.value is DeviceAuthState.Loading) {
                                fetchAndProcessViaFallback()
                            }
                        }
                        return@addSnapshotListener
                    }
                    clearCachedActiveState()
                    _authState.value = DeviceAuthState.Unregistered(virtualMac, deviceKey)
                    return@addSnapshotListener
                }

                val payload = snapshotToPayload(snapshot)
                latestPayload = payload
                processPayload(payload)
            }
    }

    private fun extractDns(snapshot: DocumentSnapshot?, vararg keys: String): String {
        if (snapshot == null) return ""
        for (key in keys) {
            val value = snapshot.getString(key)?.trim()
            if (!value.isNullOrBlank()) {
                val normalized = UrlHelper.normalizeUrl(value)
                if (normalized.isNotBlank()) return normalized
            }
        }
        return ""
    }

    private fun snapshotToPayload(snapshot: DocumentSnapshot): RawDevicePayload {
        return RawDevicePayload(
            status = snapshot.getString("status")?.trim() ?: "active",
            expDateStr = snapshot.getString("expirationDate")?.trim() ?: "",
            serverId = snapshot.getString("serverId")?.trim() ?: "",
            serverName = snapshot.getString("serverName")?.trim() ?: "Servidor 1",
            rawServerDns = extractDns(snapshot, "serverDns", "activeDns", "dns", "url", "server_dns", "serverUrl"),
            username = snapshot.getString("username")?.trim() ?: "",
            password = snapshot.getString("password")?.trim() ?: "",
            serverId2 = snapshot.getString("serverId2")?.trim() ?: "",
            serverName2 = snapshot.getString("serverName2")?.trim() ?: "Servidor 2",
            rawServerDns2 = extractDns(snapshot, "serverDns2", "activeDns2", "dns2", "url2", "server_dns2", "serverUrl2"),
            username2 = snapshot.getString("username2")?.trim() ?: "",
            password2 = snapshot.getString("password2")?.trim() ?: "",
            expDateStr2 = snapshot.getString("expirationDate2")?.trim() ?: "",
            resellerId = snapshot.getString("resellerId")?.trim() ?: ""
        )
    }

    private fun processPayload(payload: RawDevicePayload) {
        val cachedSrv1 = resolvedServersCache[payload.serverId]
        val cachedSrv2 = resolvedServersCache[payload.serverId2]

        val dns1Direct = payload.rawServerDns.ifBlank { cachedSrv1?.activeDns.orEmpty() }
        val dns2Direct = payload.rawServerDns2.ifBlank { cachedSrv2?.activeDns.orEmpty() }

        val effectiveDns1 = dns1Direct.ifBlank { dns2Direct }
        val effectiveDns2 = dns2Direct.ifBlank { dns1Direct }

        val effectiveName1 = cachedSrv1?.name?.takeIf { it.isNotBlank() }
            ?: payload.serverName.ifBlank { "Lista 1" }
        val effectiveName2 = cachedSrv2?.name?.takeIf { it.isNotBlank() }
            ?: payload.serverName2.ifBlank { "Lista 2" }

        val signature = DeviceSnapshotSignature(
            status = payload.status,
            expDate = payload.expDateStr,
            serverId = payload.serverId,
            serverDns = effectiveDns1,
            username = payload.username,
            password = payload.password,
            serverId2 = payload.serverId2,
            serverDns2 = effectiveDns2,
            username2 = payload.username2,
            password2 = payload.password2,
            expDate2 = payload.expDateStr2,
            selectedPlaylistIndex = selectedPlaylistIndex
        )

        if (signature == lastProcessedSignature && _authState.value is DeviceAuthState.Active) {
            return
        }
        lastProcessedSignature = signature

        currentServerId = payload.serverId
        currentServerId2 = payload.serverId2
        currentResellerId = payload.resellerId

        if (payload.status.equals("blocked", ignoreCase = true)) {
            _authState.value = DeviceAuthState.Blocked("Acesso bloqueado pela administração.")
            return
        }

        val playlists = mutableListOf<PlaylistAccount>()
        if (payload.username.isNotBlank() && (effectiveDns1.isNotBlank() || payload.serverId.isNotBlank())) {
            playlists.add(
                PlaylistAccount(
                    listIndex = 1,
                    serverId = payload.serverId,
                    serverName = effectiveName1,
                    serverDns = effectiveDns1,
                    username = payload.username,
                    password = payload.password,
                    expirationDate = payload.expDateStr
                )
            )
        }
        if (payload.username2.isNotBlank() && (effectiveDns2.isNotBlank() || payload.serverId2.isNotBlank())) {
            playlists.add(
                PlaylistAccount(
                    listIndex = 2,
                    serverId = payload.serverId2,
                    serverName = effectiveName2,
                    serverDns = effectiveDns2,
                    username = payload.username2,
                    password = payload.password2,
                    expirationDate = payload.expDateStr2
                )
            )
        }

        if (playlists.isEmpty()) {
            Log.w(TAG, "Aparelho $virtualMac sem credenciais válidas. Exibindo tela de ativação.")
            clearCachedActiveState()
            _authState.value = DeviceAuthState.Unregistered(virtualMac, deviceKey)
            return
        }

        val safeIndex = if (selectedPlaylistIndex in playlists.indices) selectedPlaylistIndex else 0
        val activeAccount = playlists[safeIndex]
        val targetServerId = activeAccount.serverId

        // Se o documento do aparelho tinha apenas serverId (sem serverDns preenchido), resolve o servidor antes de decidir!
        if (activeAccount.serverDns.isBlank() && targetServerId.isNotBlank()) {
            lastProcessedSignature = null
            scope.launch {
                val resolved = fetchServerInfoWithFallback(targetServerId)
                if (resolved != null && resolved.activeDns.isNotBlank()) {
                    resolvedServersCache[targetServerId] = resolved
                    processPayload(payload)
                } else {
                    Log.w(TAG, "Não foi possível resolver DNS para o servidor $targetServerId do MAC $virtualMac.")
                    if (_authState.value !is DeviceAuthState.Active) {
                        _authState.value = DeviceAuthState.Unregistered(virtualMac, deviceKey)
                    }
                }
            }
            return
        }

        if (activeAccount.serverDns.isBlank()) {
            clearCachedActiveState()
            _authState.value = DeviceAuthState.Unregistered(virtualMac, deviceKey)
            return
        }

        if (isExpired(activeAccount.expirationDate)) {
            _authState.value = DeviceAuthState.Expired(activeAccount.expirationDate)
            return
        }

        val initialFallbacks = resolvedServersCache[targetServerId]?.fallbackDns ?: emptyList()

        val activeState = DeviceAuthState.Active(
            mac = virtualMac,
            serverName = activeAccount.serverName,
            serverDns = activeAccount.serverDns,
            fallbackDns = initialFallbacks,
            username = activeAccount.username,
            password = activeAccount.password,
            expirationDate = activeAccount.expirationDate,
            playlists = playlists,
            activePlaylistIndex = safeIndex
        )
        saveCachedActiveState(activeState)

        val current = _authState.value
        val shouldEmitDirect = current !is DeviceAuthState.Active ||
                current.activePlaylistIndex != safeIndex ||
                current.username != activeAccount.username ||
                current.serverDns != activeAccount.serverDns ||
                current.fallbackDns != initialFallbacks ||
                current.playlists != playlists

        if (shouldEmitDirect) {
            _authState.value = activeState
        }

        if (targetServerId.isNotEmpty()) {
            listenToServer(
                targetServerId,
                activeAccount.serverName,
                activeAccount.username,
                activeAccount.password,
                activeAccount.expirationDate,
                playlists,
                safeIndex
            )
        }
    }

    private fun listenToServer(
        serverId: String,
        fallbackServerName: String,
        username: String,
        password: String,
        expDate: String,
        playlists: List<PlaylistAccount>,
        activePlaylistIndex: Int
    ) {
        resolvedServersCache[serverId]?.let { cachedInfo ->
            applyResolvedServerInfo(
                serverId,
                cachedInfo,
                fallbackServerName,
                username,
                password,
                expDate,
                playlists,
                activePlaylistIndex
            )
        }

        if (listeningServerId == serverId && serverListener != null) {
            return
        }
        listeningServerId = serverId
        serverListener?.remove()

        serverListener = firestore.collection("servers").document(serverId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w(TAG, "Erro gRPC ao ouvir servidor $serverId; tentando REST fallback.")
                    scope.launch {
                        fetchServerInfoViaRest(serverId)?.let { info ->
                            resolvedServersCache[serverId] = info
                            applyResolvedServerInfo(
                                serverId,
                                info,
                                fallbackServerName,
                                username,
                                password,
                                expDate,
                                playlists,
                                activePlaylistIndex
                            )
                        }
                    }
                    return@addSnapshotListener
                }
                if (snapshot != null && snapshot.exists()) {
                    val info = parseServerSnapshot(snapshot, fallbackServerName)
                    if (info.activeDns.isNotBlank()) {
                        resolvedServersCache[serverId] = info
                        applyResolvedServerInfo(
                            serverId,
                            info,
                            fallbackServerName,
                            username,
                            password,
                            expDate,
                            playlists,
                            activePlaylistIndex
                        )
                    }
                }
            }
    }

    private fun parseServerSnapshot(snapshot: DocumentSnapshot, fallbackName: String): ResolvedServerInfo {
        val name = snapshot.getString("name")?.trim()?.takeIf { it.isNotBlank() } ?: fallbackName
        val dns = extractDns(snapshot, "activeDns", "serverDns", "dns", "url", "server_dns", "serverUrl")
        @Suppress("UNCHECKED_CAST")
        val fallbacks = ((snapshot.get("fallbackDns") as? List<*>)
            ?.mapNotNull { it?.toString()?.trim() }
            ?.map { UrlHelper.normalizeUrl(it) }
            ?.filter { it.isNotBlank() }) ?: emptyList()
        return ResolvedServerInfo(name = name, activeDns = dns, fallbackDns = fallbacks)
    }

    private fun applyResolvedServerInfo(
        serverId: String,
        info: ResolvedServerInfo,
        fallbackServerName: String,
        username: String,
        password: String,
        expDate: String,
        playlists: List<PlaylistAccount>,
        activePlaylistIndex: Int
    ) {
        if (info.activeDns.isBlank()) return
        val activeServerName = info.name.ifBlank { fallbackServerName }
        val activeDns = info.activeDns
        val fallbackDns = info.fallbackDns

        val updatedPlaylists = playlists.mapIndexed { idx, pl ->
            if (idx == activePlaylistIndex || pl.serverId == serverId) {
                pl.copy(serverName = activeServerName, serverDns = activeDns)
            } else pl
        }

        val current = _authState.value
        if (current is DeviceAuthState.Active &&
            current.serverDns == activeDns &&
            current.fallbackDns == fallbackDns &&
            current.serverName == activeServerName &&
            current.username == username &&
            current.activePlaylistIndex == activePlaylistIndex &&
            current.playlists == updatedPlaylists
        ) {
            return
        }

        Log.d(TAG, "Servidor atualizado: $activeServerName [$activeDns] (fallbacks: ${fallbackDns.size})")
        val updatedState = DeviceAuthState.Active(
            mac = virtualMac,
            serverName = activeServerName,
            serverDns = activeDns,
            fallbackDns = fallbackDns,
            username = username,
            password = password,
            expirationDate = expDate,
            playlists = updatedPlaylists,
            activePlaylistIndex = activePlaylistIndex
        )
        saveCachedActiveState(updatedState)
        _authState.value = updatedState
    }

    private fun listenToBroadcastMessages() {
        notificationsListener?.remove()
        notificationsListener = firestore.collection("notifications")
            .whereEqualTo("active", true)
            .addSnapshotListener { snapshots, error ->
                if (error != null || snapshots == null) return@addSnapshotListener

                var matchingMessage: TvBroadcastMessage? = null
                val nowIso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date())

                for (doc in snapshots.documents) {
                    val expiresAt = doc.getString("expiresAt") ?: ""
                    if (expiresAt.isNotBlank() && expiresAt < nowIso) continue
                    if (isNotificationDismissed(doc.id)) continue

                    val targetType = doc.getString("targetType") ?: "all"
                    val targetId = doc.getString("targetId") ?: "all"
                    val title = doc.getString("title") ?: "Aviso"
                    val message = doc.getString("message") ?: ""

                    val isMatch = when (targetType) {
                        "all" -> true
                        "device" -> targetId.equals(virtualMac, ignoreCase = true)
                        "server" -> targetId.isNotBlank() && (targetId == currentServerId || targetId == currentServerId2)
                        "reseller" -> targetId.isNotBlank() && targetId == currentResellerId
                        else -> false
                    }

                    if (isMatch) {
                        matchingMessage = TvBroadcastMessage(
                            id = doc.id,
                            title = title,
                            message = message
                        )
                        break
                    }
                }
                _activeBroadcast.value = matchingMessage
            }
    }

    fun checkStatusNow(force: Boolean = true) {
        if (deviceListener == null || listenerFailed) {
            attachDeviceListener()
        }
        scope.launch {
            fetchAndProcessViaFallback(force = force)
        }
    }

    /**
     * Consulta resiliente em 2 camadas (com intervalo mínimo e limite de repetição para proteger a cota do Firestore):
     * 1) SDK Firestore forçando Source.SERVER (ignora cache local stale)
     * 2) Fallback HTTPS HTTP/1.1 direto na API REST v1 do Firestore (funciona em Mi Stick TV, TVs Android 7-14 e redes que bloqueiam gRPC/HTTP2 ou sem Play Services atualizado).
     */
    private suspend fun fetchAndProcessViaFallback(force: Boolean = false) {
        if (isFallbackRunning) return
        val now = System.currentTimeMillis()
        if (!force) {
            // Se já temos cache ativo válido ou estouramos o limite de falhas consecutivas, respeita backoff longo
            val minInterval = when {
                consecutiveFallbackErrors >= 3 -> 180_000L // 3 min após 3 falhas seguidas
                _authState.value is DeviceAuthState.Active -> 60_000L // 1 min se já está ativo em cache
                else -> 15_000L // 15s no carregamento inicial
            }
            if (now - lastFallbackAttemptMs < minInterval) {
                Log.d(TAG, "Fallback Firestore em cooldown (${(minInterval - (now - lastFallbackAttemptMs)) / 1000}s restantes).")
                return
            }
        }
        isFallbackRunning = true
        lastFallbackAttemptMs = now
        try {
            // Camada 1: SDK Firestore Source.SERVER
            try {
                val snap = firestore.collection("devices").document(virtualMac).get(Source.SERVER).await()
                if (snap != null && snap.exists()) {
                    consecutiveFallbackErrors = 0
                    val payload = snapshotToPayload(snap)
                    latestPayload = payload
                    lastProcessedSignature = null
                    processPayload(payload)
                    return
                } else if (snap != null && !snap.metadata.isFromCache) {
                    consecutiveFallbackErrors = 0
                    clearCachedActiveState()
                    _authState.value = DeviceAuthState.Unregistered(virtualMac, deviceKey)
                    return
                }
            } catch (sdkErr: Exception) {
                Log.w(TAG, "Consulta SDK Source.SERVER falhou (${sdkErr.message}); acionando fallback HTTP/1.1 REST.")
            }

            // Camada 2: API REST oficial do Cloud Firestore via OkHttp HTTP/1.1
            val restResult = fetchDevicePayloadViaRest(virtualMac)
            when {
                restResult.found && restResult.payload != null -> {
                    consecutiveFallbackErrors = 0
                    latestPayload = restResult.payload
                    lastProcessedSignature = null
                    processPayload(restResult.payload)
                }
                restResult.notFoundConfirmed -> {
                    consecutiveFallbackErrors = 0
                    clearCachedActiveState()
                    _authState.value = DeviceAuthState.Unregistered(virtualMac, deviceKey)
                }
                else -> {
                    consecutiveFallbackErrors++
                    // Erro de rede/cota: preserva sessão ativa em cache se existir, senão exibe tela de ativação
                    if (_authState.value is DeviceAuthState.Loading && !loadCachedActiveState()) {
                        _authState.value = DeviceAuthState.Unregistered(virtualMac, deviceKey)
                    }
                }
            }
        } finally {
            isFallbackRunning = false
        }
    }

    private data class RestDeviceResult(
        val found: Boolean,
        val notFoundConfirmed: Boolean,
        val payload: RawDevicePayload?
    )

    private fun fetchDevicePayloadViaRest(mac: String): RestDeviceResult {
        return try {
            val encodedMac = URLEncoder.encode(mac, "UTF-8").replace("+", "%20")
            val url = "https://firestore.googleapis.com/v1/projects/$FIREBASE_PROJECT_ID/databases/(default)/documents/devices/$encodedMac?key=$FIREBASE_WEB_API_KEY"
            val req = Request.Builder().url(url).get().build()
            restHttp.newCall(req).execute().use { resp ->
                if (resp.code == 404) {
                    return RestDeviceResult(found = false, notFoundConfirmed = true, payload = null)
                }
                if (!resp.isSuccessful) {
                    Log.w(TAG, "Firestore REST devices retornou HTTP ${resp.code}")
                    return RestDeviceResult(found = false, notFoundConfirmed = false, payload = null)
                }
                val bodyStr = resp.body?.string().orEmpty()
                if (bodyStr.isBlank()) {
                    return RestDeviceResult(found = false, notFoundConfirmed = false, payload = null)
                }
                val root = JSONObject(bodyStr)
                val fields = root.optJSONObject("fields")
                    ?: return RestDeviceResult(found = false, notFoundConfirmed = false, payload = null)

                fun str(vararg keys: String): String {
                    for (k in keys) {
                        val v = fields.optJSONObject(k)?.optString("stringValue", "")?.trim().orEmpty()
                        if (v.isNotBlank()) return v
                    }
                    return ""
                }

                fun dns(vararg keys: String): String {
                    for (k in keys) {
                        val raw = str(k)
                        if (raw.isNotBlank()) {
                            val norm = UrlHelper.normalizeUrl(raw)
                            if (norm.isNotBlank()) return norm
                        }
                    }
                    return ""
                }

                val payload = RawDevicePayload(
                    status = str("status").ifBlank { "active" },
                    expDateStr = str("expirationDate"),
                    serverId = str("serverId"),
                    serverName = str("serverName").ifBlank { "Servidor 1" },
                    rawServerDns = dns("serverDns", "activeDns", "dns", "url", "server_dns", "serverUrl"),
                    username = str("username"),
                    password = str("password"),
                    serverId2 = str("serverId2"),
                    serverName2 = str("serverName2").ifBlank { "Servidor 2" },
                    rawServerDns2 = dns("serverDns2", "activeDns2", "dns2", "url2", "server_dns2", "serverUrl2"),
                    username2 = str("username2"),
                    password2 = str("password2"),
                    expDateStr2 = str("expirationDate2"),
                    resellerId = str("resellerId")
                )
                RestDeviceResult(found = true, notFoundConfirmed = false, payload = payload)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Falha na consulta Firestore REST para $mac: ${e.message}")
            RestDeviceResult(found = false, notFoundConfirmed = false, payload = null)
        }
    }

    private suspend fun fetchServerInfoWithFallback(serverId: String): ResolvedServerInfo? {
        resolvedServersCache[serverId]?.let { if (it.activeDns.isNotBlank()) return it }
        try {
            val snap = firestore.collection("servers").document(serverId).get(Source.SERVER).await()
            if (snap != null && snap.exists()) {
                val info = parseServerSnapshot(snap, "Servidor")
                if (info.activeDns.isNotBlank()) return info
            }
        } catch (_: Exception) {}

        try {
            val snap = firestore.collection("servers").document(serverId).get().await()
            if (snap != null && snap.exists()) {
                val info = parseServerSnapshot(snap, "Servidor")
                if (info.activeDns.isNotBlank()) return info
            }
        } catch (_: Exception) {}

        return fetchServerInfoViaRest(serverId)
    }

    private fun fetchServerInfoViaRest(serverId: String): ResolvedServerInfo? {
        return try {
            val encodedId = URLEncoder.encode(serverId, "UTF-8").replace("+", "%20")
            val url = "https://firestore.googleapis.com/v1/projects/$FIREBASE_PROJECT_ID/databases/(default)/documents/servers/$encodedId?key=$FIREBASE_WEB_API_KEY"
            val req = Request.Builder().url(url).get().build()
            restHttp.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val bodyStr = resp.body?.string().orEmpty()
                if (bodyStr.isBlank()) return null
                val fields = JSONObject(bodyStr).optJSONObject("fields") ?: return null

                fun str(vararg keys: String): String {
                    for (k in keys) {
                        val v = fields.optJSONObject(k)?.optString("stringValue", "")?.trim().orEmpty()
                        if (v.isNotBlank()) return v
                    }
                    return ""
                }

                val name = str("name").ifBlank { "Servidor" }
                var activeDns = ""
                for (k in listOf("activeDns", "serverDns", "dns", "url", "server_dns", "serverUrl")) {
                    val candidate = UrlHelper.normalizeUrl(str(k))
                    if (candidate.isNotBlank()) {
                        activeDns = candidate
                        break
                    }
                }
                val fallbacks = mutableListOf<String>()
                val arrValues = fields.optJSONObject("fallbackDns")
                    ?.optJSONObject("arrayValue")
                    ?.optJSONArray("values")
                if (arrValues != null) {
                    for (i in 0 until arrValues.length()) {
                        val raw = arrValues.optJSONObject(i)?.optString("stringValue", "").orEmpty()
                        val norm = UrlHelper.normalizeUrl(raw)
                        if (norm.isNotBlank()) fallbacks.add(norm)
                    }
                }
                if (activeDns.isBlank()) null else ResolvedServerInfo(name, activeDns, fallbacks)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Falha ao consultar servidor $serverId via REST: ${e.message}")
            null
        }
    }

    fun disconnectDevice(onComplete: () -> Unit = {}) {
        try {
            stopListening()
            clearCachedActiveState()
            _authState.value = DeviceAuthState.Unregistered(virtualMac, deviceKey)
            onComplete()
        } catch (e: Exception) {
            Log.e(TAG, "Erro ao desconectar aparelho", e)
        }
    }

    fun dismissBroadcast(messageId: String? = null) {
        val targetId = messageId ?: _activeBroadcast.value?.id
        if (!targetId.isNullOrBlank()) {
            markNotificationAsDismissed(targetId)
        }
        _activeBroadcast.value = null
    }

    private fun isNotificationDismissed(id: String): Boolean {
        return try {
            val set = prefs.getStringSet("dismissed_notification_ids", emptySet()) ?: emptySet()
            set.contains(id)
        } catch (_: Exception) {
            false
        }
    }

    private fun markNotificationAsDismissed(id: String) {
        try {
            val set = prefs.getStringSet("dismissed_notification_ids", emptySet())?.toMutableSet() ?: mutableSetOf()
            set.add(id)
            prefs.edit().putStringSet("dismissed_notification_ids", set).apply()
            Log.d(TAG, "Aviso $id marcado como lido e salvo no armazenamento local.")
        } catch (e: Exception) {
            Log.e(TAG, "Erro ao salvar aviso como lido", e)
        }
    }

    fun stopListening() {
        deviceListener?.remove()
        deviceListener = null
        serverListener?.remove()
        serverListener = null
        notificationsListener?.remove()
        notificationsListener = null
        listeningServerId = ""
        lastProcessedSignature = null
        listenerFailed = false
    }

    private fun saveCachedActiveState(state: DeviceAuthState.Active) {
        try {
            val editor = prefs.edit()
                .putString("cached_server_name", state.serverName)
                .putString("cached_server_dns", state.serverDns)
                .putString("cached_username", state.username)
                .putString("cached_password", state.password)
                .putString("cached_exp_date", state.expirationDate)
                .putInt("cached_playlist_idx", state.activePlaylistIndex)
                .putStringSet("cached_fallback_dns", state.fallbackDns.toSet())

            val p2 = state.playlists.find { it.listIndex == 2 }
            if (p2 != null && p2.username.isNotBlank()) {
                editor.putString("cached_server_name2", p2.serverName)
                    .putString("cached_server_dns2", p2.serverDns)
                    .putString("cached_username2", p2.username)
                    .putString("cached_password2", p2.password)
                    .putString("cached_exp_date2", p2.expirationDate)
            } else {
                editor.remove("cached_server_name2")
                    .remove("cached_server_dns2")
                    .remove("cached_username2")
                    .remove("cached_password2")
                    .remove("cached_exp_date2")
            }
            editor.apply()
        } catch (e: Exception) {
            Log.e(TAG, "Erro ao salvar cache de autenticacao", e)
        }
    }

    private fun loadCachedActiveState(): Boolean {
        try {
            val serverDns = prefs.getString("cached_server_dns", "") ?: ""
            val username = prefs.getString("cached_username", "") ?: ""
            val password = prefs.getString("cached_password", "") ?: ""
            val serverName = prefs.getString("cached_server_name", "Lista Principal") ?: "Lista Principal"
            val expDate = prefs.getString("cached_exp_date", "") ?: ""
            val activeIdx = prefs.getInt("cached_playlist_idx", 0)
            val fallbacks = prefs.getStringSet("cached_fallback_dns", emptySet())?.toList() ?: emptyList()

            if (serverDns.isNotBlank() && username.isNotBlank()) {
                val p1 = PlaylistAccount(
                    listIndex = 1,
                    serverName = serverName,
                    serverDns = serverDns,
                    username = username,
                    password = password,
                    expirationDate = expDate
                )
                val playlists = mutableListOf(p1)

                val username2 = prefs.getString("cached_username2", "") ?: ""
                if (username2.isNotBlank()) {
                    val serverName2 = prefs.getString("cached_server_name2", "Lista 2") ?: "Lista 2"
                    val serverDns2 = prefs.getString("cached_server_dns2", serverDns) ?: serverDns
                    val password2 = prefs.getString("cached_password2", "") ?: ""
                    val expDate2 = prefs.getString("cached_exp_date2", "") ?: ""
                    playlists.add(
                        PlaylistAccount(
                            listIndex = 2,
                            serverName = serverName2,
                            serverDns = serverDns2,
                            username = username2,
                            password = password2,
                            expirationDate = expDate2
                        )
                    )
                }

                val safeIdx = if (activeIdx in playlists.indices) activeIdx else 0
                val activeAccount = playlists[safeIdx]

                _authState.value = DeviceAuthState.Active(
                    mac = virtualMac,
                    serverName = activeAccount.serverName,
                    serverDns = activeAccount.serverDns,
                    fallbackDns = fallbacks,
                    username = activeAccount.username,
                    password = activeAccount.password,
                    expirationDate = activeAccount.expirationDate,
                    playlists = playlists,
                    activePlaylistIndex = safeIdx
                )
                return true
            }
        } catch (e: Exception) {
            Log.e(TAG, "Erro ao carregar cache de autenticacao", e)
        }
        return false
    }

    private fun clearCachedActiveState() {
        try {
            prefs.edit()
                .remove("cached_server_name")
                .remove("cached_server_dns")
                .remove("cached_username")
                .remove("cached_password")
                .remove("cached_exp_date")
                .remove("cached_playlist_idx")
                .remove("cached_fallback_dns")
                .remove("cached_server_name2")
                .remove("cached_server_dns2")
                .remove("cached_username2")
                .remove("cached_password2")
                .remove("cached_exp_date2")
                .apply()
        } catch (_: Exception) {}
    }

    private fun isExpired(dateStr: String): Boolean {
        val clean = dateStr.trim()
        if (clean.isBlank()) return false

        // Protege contra relógio descalibrado de fábrica em Mi Stick TV / TV Box recém-ligados sem NTP sincronizado
        val nowMs = System.currentTimeMillis()
        if (nowMs < MIN_VALID_CLOCK_MS || nowMs > MAX_VALID_CLOCK_MS) {
            return false
        }

        val fullIsoPatterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss"
        )
        for (pattern in fullIsoPatterns) {
            try {
                val format = SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                val date = format.parse(clean)
                if (date != null) {
                    // Se o horário ISO for meia-noite exata (00:00:00), estende até o final do dia (evita bloquear 21h BRT da véspera)
                    val effectiveMs = if (clean.contains("T00:00:00")) {
                        date.time + (27L * 60L * 60L * 1000L) - 1000L
                    } else {
                        date.time
                    }
                    return effectiveMs < nowMs
                }
            } catch (_: Exception) {}
        }

        val dateOnlyPatterns = listOf("yyyy-MM-dd", "dd/MM/yyyy")
        for (pattern in dateOnlyPatterns) {
            try {
                val format = SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = TimeZone.getDefault()
                }
                val date = format.parse(clean)
                if (date != null) {
                    val endOfDayMs = date.time + (24L * 60L * 60L * 1000L) - 1000L
                    return endOfDayMs < nowMs
                }
            } catch (_: Exception) {}
        }
        return false
    }
}
