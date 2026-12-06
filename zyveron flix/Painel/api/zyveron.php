<?php
declare(strict_types=1);
namespace MaxTv;

const ZYVERON_FIREBASE_PROJECT = 'zyveronplay';
const ZYVERON_FIREBASE_API_KEY = 'AIzaSyD_keI8HrRiu2zmXXi0JybhBFBu7xn8cbw';

function zyveronCleanMac(string $mac): string {
    $mac = strtoupper(trim(str_replace('-', ':', $mac)));
    if (!preg_match('/^([0-9A-F]{2}:){5}[0-9A-F]{2}$/D', $mac)) {
        reject(422, 'Formato de MAC inválido. Use AA:BB:CC:DD:EE:FF.');
    }
    return $mac;
}

function zyveronNormalizeDns(string $url): string {
    $url = trim($url);
    if ($url === '') return '';
    if (!preg_match('~^https?://~i', $url)) $url = 'http://' . $url;
    $p = parse_url($url);
    if (!$p || empty($p['host'])) return rtrim($url, '/');
    $scheme = strtolower($p['scheme'] ?? 'http');
    $port = isset($p['port']) ? ':' . (int)$p['port'] : '';
    if ($port === ':80' && $scheme === 'http') $port = '';
    if ($port === ':443' && $scheme === 'https') $port = '';
    return $scheme . '://' . strtolower($p['host']) . $port;
}

function zyveronDecodeValue(array $val) {
    if (array_key_exists('stringValue', $val)) return (string)$val['stringValue'];
    if (array_key_exists('integerValue', $val)) return (int)$val['integerValue'];
    if (array_key_exists('doubleValue', $val)) return (float)$val['doubleValue'];
    if (array_key_exists('booleanValue', $val)) return (bool)$val['booleanValue'];
    if (array_key_exists('nullValue', $val)) return null;
    if (isset($val['arrayValue']['values']) && is_array($val['arrayValue']['values'])) {
        return array_map(__NAMESPACE__ . '\\zyveronDecodeValue', $val['arrayValue']['values']);
    }
    if (isset($val['mapValue']['fields']) && is_array($val['mapValue']['fields'])) {
        $out = [];
        foreach ($val['mapValue']['fields'] as $k => $v) {
            if (is_array($v)) $out[$k] = zyveronDecodeValue($v);
        }
        return $out;
    }
    return '';
}

function zyveronFirestoreDoc(string $collection, string $docId): ?array {
    $url = 'https://firestore.googleapis.com/v1/projects/' . ZYVERON_FIREBASE_PROJECT
        . '/databases/(default)/documents/' . rawurlencode($collection) . '/' . rawurlencode($docId)
        . '?key=' . ZYVERON_FIREBASE_API_KEY;
    $host = 'firestore.googleapis.com';
    $ok = false;
    $status = 0;
    $body = '';
    for ($try = 0; $try < 2; $try++) {
        $ip = publicV4($host);
        $ch = curl_init($url);
        $body = '';
        curl_setopt_array($ch, [
            CURLOPT_HTTPHEADER => ['Accept: application/json'],
            CURLOPT_PROTOCOLS => CURLPROTO_HTTPS,
            CURLOPT_SSL_VERIFYPEER => true,
            CURLOPT_SSL_VERIFYHOST => 2,
            CURLOPT_FOLLOWLOCATION => false,
            CURLOPT_CONNECTTIMEOUT => 5,
            CURLOPT_TIMEOUT => 9,
            CURLOPT_RESOLVE => [$host . ':443:' . $ip],
            CURLOPT_PROXY => '',
            CURLOPT_WRITEFUNCTION => static function ($h, string $chunk) use (&$body): int {
                if (strlen($body) + strlen($chunk) > 262144) return 0;
                $body .= $chunk;
                return strlen($chunk);
            },
        ]);
        $ok = curl_exec($ch);
        $status = (int)curl_getinfo($ch, CURLINFO_RESPONSE_CODE);
        curl_close($ch);
        if ($status === 404) return null;
        if ($ok !== false && $status >= 200 && $status <= 299) break;
        if ($status >= 400 && $status < 500) break;
        usleep(250000);
    }
    if ($ok === false || $status < 200 || $status > 299) {
        reject(502, 'Não foi possível consultar o painel gestor Zyveron (' . $status . ').');
    }
    $raw = json_decode($body, true);
    if (!is_array($raw) || !isset($raw['fields']) || !is_array($raw['fields'])) return null;
    $out = [];
    foreach ($raw['fields'] as $k => $v) {
        if (is_array($v)) $out[$k] = zyveronDecodeValue($v);
    }
    return $out;
}

function zyveronIsExpired(string $exp): bool {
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

function zyveronRegisterServer(\PDO $db, string $id, string $name, string $url): void {
    $db->exec('CREATE TABLE IF NOT EXISTS zyveron_servers (id TEXT PRIMARY KEY, name TEXT NOT NULL, url TEXT NOT NULL, updated INTEGER NOT NULL)');
    $db->prepare('INSERT OR REPLACE INTO zyveron_servers(id,name,url,updated) VALUES(?,?,?,?)')
        ->execute([$id, $name, $url, time()]);
}

function zyveronApplyServers(array $cfg, \PDO $db): array {
    $has = $db->query("SELECT 1 FROM sqlite_master WHERE type='table' AND name='zyveron_servers'")->fetchColumn();
    if (!$has) return $cfg;
    $rows = $db->query('SELECT id,name,url FROM zyveron_servers ORDER BY updated DESC LIMIT 40')->fetchAll(\PDO::FETCH_ASSOC);
    foreach ($rows as $row) {
        $url = (string)$row['url'];
        $id = (string)$row['id'];
        $host = strtolower((string)parse_url($url, PHP_URL_HOST));
        $port = parse_url($url, PHP_URL_PORT);
        if ($host === '') continue;
        $cfg['relay_hosts'][] = $host;
        if ($port) $cfg['relay_ports'] = array_unique(array_merge($cfg['relay_ports'] ?? [80, 443], [(int)$port]));
        if (strpos($url, 'http://') === 0) {
            $cfg['http_metadata_origins'][$id] = $url;
            $cfg['http_metadata_origins']['retry:' . $id] = $url;
        }
        if (isset($cfg['tenant_config']['servers'])) {
            $exists = false;
            foreach ($cfg['tenant_config']['servers'] as $s) {
                if ((string)$s['id'] === $id) { $exists = true; break; }
            }
            if (!$exists) {
                $cfg['tenant_config']['servers'][] = [
                    'id' => $id,
                    'name' => (string)$row['name'],
                    'url' => $url,
                    'priority' => 1,
                    'enabled' => true,
                    'http' => strpos($url, 'http://') === 0,
                    'retry_http' => true,
                ];
            }
        }
    }
    $cfg['relay_hosts'] = array_values(array_unique($cfg['relay_hosts'] ?? []));
    return $cfg;
}

function zyveronResolveDevice(\PDO $db, string $mac, string $deviceKey = '', bool $requireKeyMatch = false, int $playlistIndex = 0): array {
    $mac = zyveronCleanMac($mac);
    $doc = zyveronFirestoreDoc('devices', $mac);
    if (!$doc) {
        reject(404, 'Aparelho não ativado no Painel Gestor Zyveron. Envie o MAC e a Chave para seu revendedor.');
    }
    $storedKey = trim((string)($doc['deviceKey'] ?? ''));
    if ($requireKeyMatch && $storedKey !== '' && $deviceKey !== '' && !hash_equals($storedKey, trim($deviceKey))) {
        reject(403, 'Chave (Key) incorreta para este MAC.');
    }
    $status = strtolower(trim((string)($doc['status'] ?? 'active')));
    if ($status === 'blocked') {
        reject(403, 'Este aparelho está bloqueado no Painel Gestor.');
    }
    $exp = trim((string)($doc['expirationDate'] ?? ''));
    if ($status === 'expired' || zyveronIsExpired($exp)) {
        reject(403, 'Assinatura vencida. Renove com seu revendedor.');
    }

    $useSecond = $playlistIndex === 1 && !empty($doc['username2']) && !empty($doc['password2']);
    $username = trim((string)($useSecond ? ($doc['username2'] ?? '') : ($doc['username'] ?? '')));
    $password = trim((string)($useSecond ? ($doc['password2'] ?? '') : ($doc['password'] ?? '')));
    $serverId = trim((string)($useSecond ? ($doc['serverId2'] ?? '') : ($doc['serverId'] ?? '')));
    $serverName = trim((string)($useSecond ? ($doc['serverName2'] ?? 'Lista 2') : ($doc['serverName'] ?? 'Lista 1')));
    $rawDns = trim((string)($useSecond
        ? ($doc['serverDns2'] ?? $doc['activeDns2'] ?? $doc['dns2'] ?? $doc['url2'] ?? '')
        : ($doc['serverDns'] ?? $doc['activeDns'] ?? $doc['dns'] ?? $doc['serverUrl'] ?? '')));

    if ($serverId !== '' && ($rawDns === '' || $serverName === 'Lista 1' || $serverName === 'Lista 2')) {
        $srv = cached($db, 'zyv_srv:' . $serverId, 300, static function () use ($serverId) {
            return zyveronFirestoreDoc('servers', $serverId) ?? [];
        });
        if ($srv) {
            if (!empty($srv['name'])) $serverName = trim((string)$srv['name']);
            if ($rawDns === '') {
                $rawDns = trim((string)($srv['activeDns'] ?? $srv['serverDns'] ?? $srv['dns'] ?? $srv['serverUrl'] ?? ''));
            }
        }
    }

    $dns = zyveronNormalizeDns($rawDns);
    if ($username === '' || $password === '' || $dns === '') {
        reject(422, 'Aparelho cadastrado, mas sem usuário, senha ou servidor vinculado no Painel Gestor.');
    }
    $sid = 'zyv_' . ($serverId !== '' ? preg_replace('/[^a-zA-Z0-9_-]/', '', $serverId) : substr(hash('sha256', $dns), 0, 10));
    zyveronRegisterServer($db, $sid, $serverName ?: 'Servidor Zyveron', $dns);

    return [
        'mac' => $mac,
        'deviceKey' => $storedKey ?: $deviceKey,
        'serverId' => $sid,
        'serverName' => $serverName ?: 'Servidor Zyveron',
        'serverDns' => $dns,
        'username' => $username,
        'password' => $password,
        'expirationDate' => $exp,
        'hasPlaylist2' => !empty($doc['username2']) && !empty($doc['password2']),
    ];
}
