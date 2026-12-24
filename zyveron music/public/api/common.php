<?php
declare(strict_types=1);

define('ZYVERON_FIREBASE_PROJECT', getenv('ZYVERON_FIREBASE_PROJECT') ?: 'zyveronplay');
define('ZYVERON_FIREBASE_API_KEY', getenv('ZYVERON_FIREBASE_API_KEY') ?: 'AIzaSyD_keI8HrRiu2zmXXi0JybhBFBu7xn8cbw');

function sendCorsHeaders(): void {
    header('Access-Control-Allow-Origin: *');
    header('Access-Control-Allow-Methods: GET, POST, OPTIONS');
    header('Access-Control-Allow-Headers: Content-Type, X-Zyveron-Mac, X-Zyveron-Key');
    if (($_SERVER['REQUEST_METHOD'] ?? 'GET') === 'OPTIONS') {
        http_response_code(204);
        exit;
    }
}

function jsonOk(array $data, int $code = 200): void {
    http_response_code($code);
    header('Content-Type: application/json; charset=utf-8');
    echo json_encode(['ok' => true] + $data, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES);
    exit;
}

function jsonErr(int $code, string $message): void {
    http_response_code($code);
    header('Content-Type: application/json; charset=utf-8');
    echo json_encode(['ok' => false, 'error' => $message], JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES);
    exit;
}

function getCacheDb(): ?\PDO {
    static $db = null;
    if ($db instanceof \PDO) return $db;
    $dir = getenv('ZYVERON_PRIVATE_DIR') ?: '/data/zyveron-music';
    if (!is_dir($dir)) @mkdir($dir, 0775, true);
    try {
        $db = new \PDO('sqlite:' . rtrim($dir, '/') . '/cache.sqlite');
        $db->setAttribute(\PDO::ATTR_ERRMODE, \PDO::ERRMODE_EXCEPTION);
        $db->exec('CREATE TABLE IF NOT EXISTS kv_cache (k TEXT PRIMARY KEY, v TEXT NOT NULL, exp INTEGER NOT NULL)');
        return $db;
    } catch (\Throwable $e) {
        return null;
    }
}

function cacheGet(string $key) {
    $db = getCacheDb();
    if (!$db) return null;
    $stmt = $db->prepare('SELECT v, exp FROM kv_cache WHERE k = ?');
    $stmt->execute([$key]);
    $row = $stmt->fetch(\PDO::FETCH_ASSOC);
    if (!$row || (int)$row['exp'] < time()) return null;
    $decoded = json_decode((string)$row['v'], true);
    return $decoded;
}

function cacheSet(string $key, $value, int $ttlSeconds): void {
    $db = getCacheDb();
    if (!$db) return;
    $stmt = $db->prepare('INSERT OR REPLACE INTO kv_cache (k, v, exp) VALUES (?, ?, ?)');
    $stmt->execute([$key, json_encode($value, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES), time() + $ttlSeconds]);
}

function httpGetRaw(string $url, int $timeout = 10, array $headers = []): array {
    $ch = curl_init($url);
    $defaultHeaders = [
        'User-Agent: Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36',
        'Accept-Language: pt-BR,pt;q=0.9,en;q=0.8',
    ];
    curl_setopt_array($ch, [
        CURLOPT_RETURNTRANSFER => true,
        CURLOPT_FOLLOWLOCATION => true,
        CURLOPT_MAXREDIRS => 10,
        CURLOPT_CONNECTTIMEOUT => 5,
        CURLOPT_TIMEOUT => $timeout,
        CURLOPT_HTTPHEADER => array_merge($defaultHeaders, $headers),
        CURLOPT_SSL_VERIFYPEER => true,
    ]);
    $body = curl_exec($ch);
    $status = (int)curl_getinfo($ch, CURLINFO_RESPONSE_CODE);
    curl_close($ch);
    return [$status, is_string($body) ? $body : ''];
}

function httpGetJson(string $url, int $timeout = 10): ?array {
    [$status, $body] = httpGetRaw($url, $timeout, ['Accept: application/json']);
    if ($status < 200 || $status >= 300 || $body === '') return null;
    $data = json_decode($body, true);
    return is_array($data) ? $data : null;
}

function cleanMac(string $mac): string {
    $mac = strtoupper(trim(str_replace('-', ':', $mac)));
    if (!preg_match('/^([0-9A-F]{2}:){5}[0-9A-F]{2}$/D', $mac)) {
        jsonErr(422, 'Formato de MAC inválido. Use AA:BB:CC:DD:EE:FF.');
    }
    return $mac;
}

function decodeFirestoreVal(array $val) {
    if (array_key_exists('stringValue', $val)) return (string)$val['stringValue'];
    if (array_key_exists('integerValue', $val)) return (int)$val['integerValue'];
    if (array_key_exists('doubleValue', $val)) return (float)$val['doubleValue'];
    if (array_key_exists('booleanValue', $val)) return (bool)$val['booleanValue'];
    if (array_key_exists('nullValue', $val)) return null;
    if (isset($val['arrayValue']['values']) && is_array($val['arrayValue']['values'])) {
        return array_map(__FUNCTION__, $val['arrayValue']['values']);
    }
    if (isset($val['mapValue']['fields']) && is_array($val['mapValue']['fields'])) {
        $out = [];
        foreach ($val['mapValue']['fields'] as $k => $v) {
            if (is_array($v)) $out[$k] = decodeFirestoreVal($v);
        }
        return $out;
    }
    return '';
}

function isExpiredDate(string $exp): bool {
    $exp = trim($exp);
    if ($exp === '') return false;
    if (preg_match('/^\d{4}-\d{2}-\d{2}$/', $exp)) {
        $ts = strtotime($exp . ' 23:59:59');
        return $ts !== false && $ts < time();
    }
    if (preg_match('/^(\d{2})\/(\d{2})\/(\d{4})$/', $exp, $m)) {
        $ts = strtotime($m[3] . '-' . $m[2] . '-' . $m[1] . ' 23:59:59');
        return $ts !== false && $ts < time();
    }
    $ts = strtotime($exp);
    return $ts !== false && $ts < time();
}

function verifyZyveronDevice(string $mac, string $deviceKey, bool $allowCache = true): array {
    $mac = cleanMac($mac);
    $deviceKey = trim($deviceKey);
    if ($deviceKey === '') {
        jsonErr(422, 'Informe a Device Key (Chave) exibida na tela.');
    }

    $cacheKey = 'auth:' . $mac . ':' . hash('sha256', $deviceKey);
    if ($allowCache) {
        $cached = cacheGet($cacheKey);
        if (is_array($cached) && !empty($cached['active'])) {
            return $cached;
        }
    }

    $url = 'https://firestore.googleapis.com/v1/projects/' . ZYVERON_FIREBASE_PROJECT
        . '/databases/(default)/documents/devices/' . rawurlencode($mac)
        . '?key=' . ZYVERON_FIREBASE_API_KEY;

    [$status, $body] = httpGetRaw($url, 9, ['Accept: application/json']);
    if ($status === 404) {
        jsonErr(404, 'Aparelho não ativado no Painel Gestor Zyveron. Envie o MAC e a Chave para seu revendedor.');
    }
    if ($status < 200 || $status >= 300 || $body === '') {
        jsonErr(502, 'Painel gestor indisponível no momento (' . $status . '). Tente novamente.');
    }

    $raw = json_decode($body, true);
    if (!is_array($raw) || empty($raw['fields']) || !is_array($raw['fields'])) {
        jsonErr(404, 'Aparelho não encontrado no Painel Gestor.');
    }

    $doc = [];
    foreach ($raw['fields'] as $k => $v) {
        if (is_array($v)) $doc[$k] = decodeFirestoreVal($v);
    }

    $storedKey = trim((string)($doc['deviceKey'] ?? ''));
    if ($storedKey !== '' && !hash_equals($storedKey, $deviceKey)) {
        jsonErr(403, 'Chave (Device Key) incorreta para este MAC.');
    }

    $devStatus = strtolower(trim((string)($doc['status'] ?? 'active')));
    if ($devStatus === 'blocked') {
        jsonErr(403, 'Este aparelho está bloqueado no Painel Gestor.');
    }

    $exp = trim((string)($doc['expirationDate'] ?? ''));
    if ($devStatus === 'expired' || isExpiredDate($exp)) {
        jsonErr(403, 'Assinatura vencida. Renove com seu revendedor.');
    }

    $result = [
        'active' => true,
        'mac' => $mac,
        'deviceKey' => $storedKey ?: $deviceKey,
        'appMode' => (string)($doc['appMode'] ?? 'iptv'),
        'expirationDate' => $exp,
        'note' => (string)($doc['customNote'] ?? ''),
    ];
    cacheSet($cacheKey, $result, 600);
    return $result;
}
